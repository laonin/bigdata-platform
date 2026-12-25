package com.bdp.feature;

import com.bdp.feature.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.*;
import org.junit.jupiter.api.*;
import org.springframework.mock.env.MockEnvironment;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class BackfillExecutorTest {
    static Path directory, certificate, keyFile;
    static KeyStore keys;
    static SSLContext serverContext;
    static final ObjectMapper MAPPER = new ObjectMapper();
    @BeforeAll static void certificates() throws Exception {
        directory = Files.createTempDirectory(Files.createDirectories(Path.of("target")), "worker-test-");
        Path store = directory.resolve("server.p12");
        String keytool = Path.of(System.getProperty("java.home"),"bin",isWindows()?"keytool.exe":"keytool").toString();
        ProcessBuilder keygen = new ProcessBuilder(keytool,"-genkeypair","-alias","server","-keyalg","RSA","-keysize","2048",
                "-dname","CN=localhost","-ext","SAN=dns:localhost,ip:127.0.0.1","-validity","2",
                "-storetype","PKCS12","-keystore",store.toString(),"-storepass:env","TEST_STORE_PASSWORD","-keypass:env","TEST_STORE_PASSWORD")
                .redirectErrorStream(true).redirectOutput(directory.resolve("keytool.log").toFile());
        keygen.environment().put("TEST_STORE_PASSWORD","test-password");
        Process process = keygen.start();
        assertTrue(process.waitFor(30,TimeUnit.SECONDS)); assertEquals(0,process.exitValue());
        keys = KeyStore.getInstance("PKCS12");
        try(var in=Files.newInputStream(store)){keys.load(in,"test-password".toCharArray());}
        certificate=directory.resolve("ca.pem");keyFile=directory.resolve("key.pem");
        Files.writeString(certificate,pem("CERTIFICATE",keys.getCertificate("server").getEncoded()));
        Files.writeString(keyFile,pem("PRIVATE KEY",keys.getKey("server","test-password".toCharArray()).getEncoded()));
        KeyManagerFactory kmf=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());kmf.init(keys,"test-password".toCharArray());
        TrustManagerFactory tmf=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tmf.init(keys);
        serverContext=SSLContext.getInstance("TLS");serverContext.init(kmf.getKeyManagers(),tmf.getTrustManagers(),null);
    }
    static boolean isWindows(){return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");}
    static String pem(String type,byte[] bytes){return "-----BEGIN "+type+"-----\n"+Base64.getMimeEncoder(64,new byte[]{'\n'}).encodeToString(bytes)+"\n-----END "+type+"-----\n";}
    @Test void productionModeRejectsLocalHttpAndMissingWorker() {
        assertThrows(IllegalStateException.class,()->new LocalDevSubprocessBackfillExecutor(false,MAPPER,"python3","runner.py",1));
        assertThrows(IllegalStateException.class,()->new IsolatedWorkerBackfillExecutor(MAPPER,"http://localhost:8443","secret","","","","",1));
        var config=new BackfillExecutorConfiguration();
        assertThrows(IllegalStateException.class,()->config.backfillExecutor(new MockEnvironment(),MAPPER));
        assertThrows(IllegalStateException.class,()->config.backfillExecutor(new MockEnvironment().withProperty("bdp.backfill.mode","LOCAL_DEV_SUBPROCESS"),MAPPER));
    }
    @Test void mtlsAndExactRawBodyHmacInteroperate() throws Exception {
        HttpsServer server=HttpsServer.create(new InetSocketAddress("localhost",0),0);
        AtomicBoolean verified=new AtomicBoolean();
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext){
            public void configure(HttpsParameters p){var params=serverContext.getDefaultSSLParameters();params.setNeedClientAuth(true);p.setSSLParameters(params);}
        });
        server.createContext("/api/v1/worker/backfill",exchange->{
            try {
                byte[] body=exchange.getRequestBody().readAllBytes();
                String ts=exchange.getRequestHeaders().getFirst("X-BDP-Worker-Timestamp");
                String nonce=exchange.getRequestHeaders().getFirst("X-BDP-Worker-Nonce");
                Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec("test-secret".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
                mac.update((ts+"."+nonce+".").getBytes(StandardCharsets.UTF_8));
                assertEquals(HexFormat.of().formatHex(mac.doFinal(body)),exchange.getRequestHeaders().getFirst("X-BDP-Worker-Signature"));
                assertNotNull(((HttpsExchange)exchange).getSSLSession().getPeerPrincipal());
                assertTrue(((HttpsExchange)exchange).getSSLSession().getProtocol().startsWith("TLSv1."));
                assertEquals("print('??')",MAPPER.readTree(body).path("pythonScript").asText());
                assertEquals(2, MAPPER.readTree(body).path("featureVersion").intValue());
                verified.set(true);byte[] response="{\"status\":\"READY\",\"dry_run\":false,\"rows_written\":3}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,response.length);exchange.getResponseBody().write(response);
            } catch(Exception ex){throw new RuntimeException(ex);} finally{exchange.close();}
        });
        server.start();
        try {
            String url="https://localhost:"+server.getAddress().getPort();
            var executor=new IsolatedWorkerBackfillExecutor(MAPPER,url,"test-secret",certificate.toString(),"",certificate.toString(),keyFile.toString(),5);
            assertEquals("READY",executor.execute(Map.of("featureVersion",2,"pythonScript","print('??')","templateDigest",ScriptDigestHelper.sha256Normalized("print('??')"))).get("status"));
            assertTrue(verified.get());
            var missingClient=new IsolatedWorkerBackfillExecutor(MAPPER,url,"test-secret","",Files.readString(certificate),"","",2);
            assertThrows(Exception.class,()->missingClient.execute(payload()));
        } finally {server.stop(0);}
    }
    @Test void digestMatchesPythonUnicodeStripAndLineNormalization() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",ScriptDigestHelper.sha256Normalized("\u00a0\u0085\r\nabc\r\u3000"));
        assertEquals(ScriptDigestHelper.sha256Normalized("a\nb"),ScriptDigestHelper.sha256Normalized("\r a\r\nb\r\n"));
        assertNotEquals(ScriptDigestHelper.sha256Normalized("a b"),ScriptDigestHelper.sha256Normalized("a  b"));
    }
    private Map<String,Object> payload() {
        Map<String,Object> p=new HashMap<>();p.put("pythonScript","# template");p.put("templateDigest",ScriptDigestHelper.sha256Normalized("# template"));p.put("cutoffTs",1);p.put("dorisHost","127.0.0.1");p.put("dorisPort",1);p.put("dorisUser","test");p.put("dorisPassword","test-secret");p.put("dryRun",false);return p;
    }
    private String python(){return isWindows()?"python":"python3";}
    @Test void subprocessHasOnlyWhitelistAndPasswordNeverOnCommandLine() throws Exception {
        var filtered=LocalDevSubprocessBackfillExecutor.childEnvironment(Map.of("PATH","bin","BDP_MASTER_KEY","hidden","BDP_MYSQL_PASSWORD","hidden","OTHER","hidden"),"doris");
        assertFalse(filtered.containsKey("BDP_MASTER_KEY"));assertFalse(filtered.containsKey("BDP_MYSQL_PASSWORD"));
        assertTrue(LocalDevSubprocessBackfillExecutor.ENV_WHITELIST.containsAll(filtered.keySet()));
        Path runner=directory.resolve("env_runner.py");
        Files.writeString(runner,"import os,sys,json\nprint(json.dumps({'status':'READY','env':dict(os.environ),'args':sys.argv}))\n");
        var executor=new LocalDevSubprocessBackfillExecutor(true,MAPPER,python(),runner.toString(),10);
        var result=executor.execute(payload());
        Map<?,?> env=(Map<?,?>)result.get("env");
        assertTrue(LocalDevSubprocessBackfillExecutor.ENV_WHITELIST.containsAll(env.keySet()),env.keySet().toString());
        assertEquals("test-secret",env.get("BDP_DORIS_PASSWORD"));
        assertFalse(result.get("args").toString().contains("test-secret")); assertFalse(result.get("args").toString().contains("--doris-password"));
        assertEquals("python3",LocalDevSubprocessBackfillExecutor.resolveExecutable("python3"));
    }
    @Test void hungProcessAndDescendantAreKilledWithoutWaitingForEof() throws Exception {
        Path pid=directory.resolve("child.pid"), runner=directory.resolve("hung_runner.py");
        Files.writeString(runner,"import subprocess,sys,time,pathlib\np=subprocess.Popen([sys.executable,'-c','import time; time.sleep(90)'])\npathlib.Path("+MAPPER.writeValueAsString(pid.toAbsolutePath().toString())+").write_text(str(p.pid))\nprint('running',flush=True)\ntime.sleep(90)\n");
        var executor=new LocalDevSubprocessBackfillExecutor(true,MAPPER,python(),runner.toString(),2);
        assertTimeoutPreemptively(Duration.ofSeconds(8),()->assertEquals("FAILED",executor.execute(payload()).get("status")));
        assertTrue(Files.exists(pid));long child=Long.parseLong(Files.readString(pid));
        for(int i=0;i<20&&ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false);i++)Thread.sleep(50);
        assertFalse(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false));
    }
    @Test void realRunnerReturnsFailedForUnreachableDoris() throws Exception {
        Path runner=Path.of("..","offline-backfill-runner","backfill_runner.py");
        if(!Files.exists(runner))runner=Path.of("offline-backfill-runner","backfill_runner.py");
        var executor=new LocalDevSubprocessBackfillExecutor(true,MAPPER,python(),runner.toString(),10);
        Map<String,Object> payload=payload();
        payload.put("pythonScript","CONFIG_HEADER = {}\ndef build_baseline_sql(cutoff_ts):\n    return 'SELECT 1'\ndef execute_and_write_target(doris_cursor, cutoff_ts, dry_run=False):\n    return {'status':'READY','dry_run':dry_run}\n");
        payload.put("templateDigest",ScriptDigestHelper.sha256Normalized((String)payload.get("pythonScript")));
        assertEquals("FAILED",executor.execute(payload).get("status"));
    }

    @Test void localExecutorRejectsMissingOrMismatchedDigestBeforeStartingProcess() {
        var local = new LocalDevSubprocessBackfillExecutor(true,MAPPER,python(),"missing",5);
        var input = payload();
        input.remove("templateDigest");
        var denied = assertThrows(com.bdp.common.exception.BdpException.class, () -> local.execute(input));
        assertEquals(403,denied.getHttpStatus());
        input.put("allowCustomScript",true);
        assertEquals(403,assertThrows(com.bdp.common.exception.BdpException.class,() -> local.execute(input)).getHttpStatus());
        input.remove("allowCustomScript");
        input.put("templateDigest",ScriptDigestHelper.sha256Normalized("different"));
        assertEquals("CUSTOM_SCRIPT_REQUIRES_ADMIN",assertThrows(com.bdp.common.exception.BdpException.class,
                () -> local.execute(input)).getErrorCode());
    }

    @Test void tlsWorkerAuthorizationIsPreservedWithoutRemoteErrorText() throws Exception {
        HttpsServer server = HttpsServer.create(new InetSocketAddress("localhost",0),0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext));
        server.createContext("/api/v1/worker/backfill", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response = "{\"errorCode\":\"CUSTOM_SCRIPT_REQUIRES_ADMIN\",\"error\":\"private-marker\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(403,response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            var client = new IsolatedWorkerBackfillExecutor(MAPPER,"https://localhost:"+server.getAddress().getPort(),
                    "test-secret",certificate.toString(),"","","",5);
            var denied = assertThrows(com.bdp.common.exception.BdpException.class,() -> client.execute(payload()));
            assertEquals(403,denied.getHttpStatus());
            assertEquals("CUSTOM_SCRIPT_REQUIRES_ADMIN",denied.getErrorCode());
            assertFalse(denied.getMessage().contains("private-marker"));
        } finally { server.stop(0); }
    }
}
