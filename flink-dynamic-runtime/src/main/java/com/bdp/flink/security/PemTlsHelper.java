package com.bdp.flink.security;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Collection;

/**
 * Pure-JDK helper building {@link SSLContext} and {@link SSLSocketFactory} instances from inline
 * X.509 PEM certificate chains or local PEM files without mutating JVM-global truststores.
 */
public final class PemTlsHelper {

    private PemTlsHelper() {
    }

    public static SSLContext buildSslContextFromPemFile(Path pemFile) {
        if (pemFile == null) {
            throw new IllegalArgumentException("pemFile must not be null");
        }
        try {
            String pem = Files.readString(pemFile, StandardCharsets.UTF_8);
            return buildSslContextFromPem(pem);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed reading PEM CA certificate file: " + pemFile, ex);
        }
    }

    public static SSLContext buildSslContextFromPem(String pemCertificates) {
        if (pemCertificates == null || pemCertificates.isBlank()) {
            throw new IllegalArgumentException("pemCertificates must not be blank");
        }
        if (!pemCertificates.contains("BEGIN CERTIFICATE")) {
            throw new IllegalArgumentException("PEM truststore content does not contain any X.509 CERTIFICATE block");
        }
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            Collection<? extends Certificate> certs = cf.generateCertificates(
                    new ByteArrayInputStream(pemCertificates.trim().getBytes(StandardCharsets.UTF_8)));
            if (certs == null || certs.isEmpty()) {
                throw new IllegalArgumentException("No X.509 certificates parsed from PEM truststore");
            }

            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            int idx = 0;
            for (Certificate cert : certs) {
                ks.setCertificateEntry("bdp-ca-" + (idx++), cert);
            }

            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);

            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, tmf.getTrustManagers(), new SecureRandom());
            return sslContext;
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed building SSLContext from PEM certificates", ex);
        }
    }

    public static SSLSocketFactory buildSslSocketFactoryFromPem(String pemCertificates) {
        return buildSslContextFromPem(pemCertificates).getSocketFactory();
    }
}
