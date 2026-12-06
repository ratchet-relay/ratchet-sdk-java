package com.ratchetrelay.client.internal.net;

import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.List;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * The fixtures in src/test/resources/certs, made by src/test/certs/make-test-certs.sh.
 */
public final class TestTls {

    private TestTls() {}

    /**
     * The path of a fixture file.
     *
     * @param name the file name
     * @return its path
     */
    public static Path file(String name) {
        URL url = TestTls.class.getResource("/certs/" + name);

        if (url == null) {
            throw new IllegalStateException("no fixture certs/" + name);
        }

        try {
            return Paths.get(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A TLS 1.3 context.
     *
     * @param leaf the base name of the certificate and key (name.pem, name.key)
     * @param ca   the base name of the CA to trust (ca.pem)
     * @return the context
     */
    public static SSLContext context(String leaf, String ca) {
        return context(leaf, ca, "TLSv1.3");
    }

    /**
     * A context of a protocol.
     *
     * @param leaf     the base name of the certificate and key
     * @param ca       the base name of the CA to trust
     * @param protocol the SSLContext protocol
     * @return the context
     */
    public static SSLContext context(String leaf, String ca, String protocol) {
        try {
            Path certFile = file(leaf + ".pem");
            List<X509Certificate> chain =
                    Pem.certificates(Files.readAllBytes(certFile), certFile.toString());
            Path keyFile = file(leaf + ".key");
            PrivateKey key = Pem.privateKey(Files.readAllBytes(keyFile), keyFile.toString());
            KeyStore keys = KeyStore.getInstance("PKCS12");
            keys.load(null, null);
            keys.setKeyEntry("leaf", key, new char[0], chain.toArray(new X509Certificate[0]));
            KeyStore trust = KeyStore.getInstance("PKCS12");
            trust.load(null, null);
            Path caFile = file(ca + ".pem");
            trust.setCertificateEntry(
                    "ca", Pem.certificates(Files.readAllBytes(caFile), caFile.toString()).get(0));
            KeyManagerFactory kmf =
                    KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keys, new char[0]);
            TrustManagerFactory tmf =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(trust);
            SSLContext context = SSLContext.getInstance(protocol);
            context.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
            return context;
        } catch (Exception e) {
            throw new IllegalStateException("cannot load the fixture " + leaf + " / " + ca, e);
        }
    }
}
