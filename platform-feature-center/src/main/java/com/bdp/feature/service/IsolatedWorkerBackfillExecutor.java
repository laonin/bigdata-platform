package com.bdp.feature.service;

import com.bdp.cluster.connectivity.PemSslContextHelper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.*;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.*;
import java.util.*;

/** 同步特徵回補與非同步工作通道共用相同的憑證驗證、HMAC 及禁止轉址策略。 */
public class IsolatedWorkerBackfillExecutor implements BackfillExecutor {
    private final ObjectMapper mapper;
    private FeatureActorContext actor;

    @org.springframework.beans.factory.annotation.Autowired
    void setActor(FeatureActorContext actor) { this.actor = actor; }

    private final URI endpoint;
    private final boolean mutualTls;
    private final String secret;
    private final HttpClient client;
    private final long timeout;
    public IsolatedWorkerBackfillExecutor(ObjectMapper mapper, String url, String secret,
            String caPath, String caPem, String certPath, String keyPath, long timeoutSeconds) {
        if (url == null || url.isBlank()) throw new IllegalStateException("bdp.backfill.worker.url is required");
        URI uri;
        try { uri = URI.create(url); }
        catch (IllegalArgumentException ex) { throw new IllegalStateException("Invalid backfill worker URL"); }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null)
            throw new IllegalStateException("Backfill worker URL must use HTTPS with server certificate verification");
        if (secret == null || secret.isBlank()) throw new IllegalStateException("Worker shared secret is required");
        mutualTls = certPath != null && !certPath.isBlank() && keyPath != null && !keyPath.isBlank();
        this.mapper = mapper; this.secret = secret; this.timeout = Math.max(1, timeoutSeconds);
        endpoint = URI.create(url.replaceAll("/+$", "") + "/api/v1/worker/backfill");
        try {
            String pem = caPem == null || caPem.isBlank() ? Files.readString(Path.of(caPath)) : caPem;
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(PemSslContextHelper.buildTrustStoreFromPem(pem, new char[0]));
            KeyManager[] managers = null;
            if (!certPath.isBlank() || !keyPath.isBlank()) {
                if (certPath.isBlank() || keyPath.isBlank()) throw new IllegalArgumentException("Both mTLS certificate and key are required");
                var chain = CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(Files.readAllBytes(Path.of(certPath))));
                String keyPem = Files.readString(Path.of(keyPath));
                if (!keyPem.contains("-----BEGIN PRIVATE KEY-----")) throw new IllegalArgumentException("mTLS key must be PKCS#8 PEM");
                byte[] encoded = Base64.getMimeDecoder().decode(keyPem.replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", ""));
                PrivateKey key = null;
                for (String algorithm : List.of("RSA", "EC", "Ed25519")) {
                    try { key = KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(encoded)); break; }
                    catch (GeneralSecurityException unsupported) {
                        // PKCS#8 標頭不區分演算法，依序嘗試支援的提供者，全部失敗則拒絕啟動。
                        continue;
                    }
                }
                if (key == null) throw new IllegalArgumentException("Unsupported mTLS private key");
                KeyStore ks = KeyStore.getInstance("PKCS12"); ks.load(null, new char[0]);
                ks.setKeyEntry("client", key, new char[0], chain.toArray(java.security.cert.Certificate[]::new));
                KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                kmf.init(ks, new char[0]); managers = kmf.getKeyManagers();
            }
            SSLContext ssl = SSLContext.getInstance("TLS"); ssl.init(managers, tmf.getTrustManagers(), new SecureRandom());
            SSLParameters parameters = new SSLParameters(); parameters.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            client = HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .sslContext(ssl).sslParameters(parameters)
                    .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(this.timeout)).build();
        } catch (Exception ex) { throw new IllegalStateException("Invalid backfill worker TLS configuration"); }
    }
    /** 依既有協定簽署實際送出的原始位元組，避免 JSON 序列化差異。 */
    public static String signature(String secret, String timestamp, String nonce, byte[] body) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((timestamp + "." + nonce + ".").getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }
    /**
     * 對固定離線路徑送出簽署過的請求。未啟用用戶端憑證不得借用一般 HTTPS 通道。
     *
     * @param payload 不含來源憑證的離線操作
     * @return 經雙向 TLS 認證的回應，呼叫方須先檢查狀態碼再解析內容
     * @throws java.io.IOException 連線、序列化或驗證失敗，呼叫方不得直接記錄例外內容
     * @throws GeneralSecurityException 無法簽署請求或對端未索取憑證
     * @throws InterruptedException 呼叫取消，外層須恢復中斷狀態
     */
    public HttpResponse<String> sendOffline(Map<String, Object> payload)
            throws java.io.IOException, GeneralSecurityException, InterruptedException {
        if (!mutualTls) throw new GeneralSecurityException("Worker mTLS required");
        var response = send(endpoint.resolve("offline"), mapper.writeValueAsBytes(payload));
        if (response.sslSession().map(SSLSession::getLocalCertificates).filter(c -> c.length > 0).isEmpty()) {
            throw new GeneralSecurityException("Worker mTLS required");
        }
        return response;
    }

    private HttpResponse<String> send(URI target, byte[] body)
            throws java.io.IOException, GeneralSecurityException, InterruptedException {
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString();
        var request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(timeout + 5))
                .header("Content-Type", "application/json")
                .header("X-BDP-Worker-Timestamp", timestamp).header("X-BDP-Worker-Nonce", nonce)
                .header("X-BDP-Worker-Signature", signature(secret, timestamp, nonce, body))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Override
    public String mode() {
        return "ISOLATED_WORKER";
    }

    @Override
    public Map<String, Object> execute(Map<String, Object> payload) throws Exception {
        ScriptAuthorization.checkPayload(payload, actor);
        Map<String, Object> requestPayload = new LinkedHashMap<>(payload);
        var version = BackfillExecutor.featureVersion(payload);
        if (version != null) requestPayload.put("featureVersion", version);
        requestPayload.put("timeoutSeconds", timeout);
        var response = send(endpoint, mapper.writeValueAsBytes(requestPayload));
        if (response.statusCode() == 403) {
            try {
                if ("CUSTOM_SCRIPT_REQUIRES_ADMIN".equals(mapper.readTree(response.body()).path("errorCode").asText()))
                    throw ScriptAuthorization.denied();
            } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                // An unstructured denial must not expose the response body.
            }
            throw new com.bdp.common.exception.BdpException("WORKER_FORBIDDEN", "Worker rejected authorization", 403);
        }
        if (response.statusCode() != 200) return Map.of("status", "FAILED", "error", "Worker returned HTTP " + response.statusCode());
        return mapper.readValue(response.body(), new TypeReference<>() {});
    }
}
