package com.bdp.cluster.connectivity;

import com.bdp.common.exception.BdpException;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Collection;

/**
 * Shared X.509 PEM certificate parser producing in-memory {@link KeyStore}, {@link SSLContext},
 * and PKCS12 binary bytes for {@link DorisJdbcFactory} and {@link FlinkEndpointResolver}.
 */
public final class PemSslContextHelper {

    private PemSslContextHelper() {
    }

    public static KeyStore buildTrustStoreFromPem(String truststorePem, char[] storePassword) {
        if (truststorePem == null || truststorePem.isBlank() || !truststorePem.contains("BEGIN CERTIFICATE")) {
            throw new BdpException(
                    "INVALID_TRUSTSTORE_PEM",
                    "truststorePem does not contain any valid PEM X.509 CERTIFICATE blocks",
                    400
            );
        }
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            Collection<? extends Certificate> certs = cf.generateCertificates(
                    new ByteArrayInputStream(truststorePem.trim().getBytes(StandardCharsets.UTF_8))
            );
            if (certs == null || certs.isEmpty()) {
                throw new BdpException(
                        "INVALID_TRUSTSTORE_PEM",
                        "Parsed zero X.509 certificates from truststorePem",
                        400
                );
            }
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(null, storePassword);
            int idx = 0;
            for (Certificate cert : certs) {
                ks.setCertificateEntry("bdp-ca-" + idx++, cert);
            }
            return ks;
        } catch (BdpException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BdpException(
                    "INVALID_TRUSTSTORE_PEM",
                    "Failed parsing PEM X.509 truststore certificates: " + ex.getMessage(),
                    400
            );
        }
    }

    public static byte[] toPkcs12Bytes(String truststorePem, char[] storePassword) {
        KeyStore ks = buildTrustStoreFromPem(truststorePem, storePassword);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ks.store(out, storePassword);
            return out.toByteArray();
        } catch (Exception ex) {
            throw new BdpException(
                    "TRUSTSTORE_PKCS12_BUILD_FAILED",
                    "Failed serializing temporary PKCS12 truststore: " + ex.getMessage(),
                    500
            );
        }
    }

    public static SSLContext buildSslContextFromPem(String truststorePem) {
        KeyStore ks = buildTrustStoreFromPem(truststorePem, new char[0]);
        try {
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, tmf.getTrustManagers(), new SecureRandom());
            return sslContext;
        } catch (Exception ex) {
            throw new BdpException(
                    "SSL_CONTEXT_INIT_FAILED",
                    "Failed initializing TLS SSLContext from truststorePem: " + ex.getMessage(),
                    500
            );
        }
    }
}
