package com.ratchetrelay.client;

import com.ratchetrelay.client.exception.TlsException;
import com.ratchetrelay.client.internal.impl.Values;
import com.ratchetrelay.client.internal.net.Pem;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Objects;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * The TLS material of a client: its certificate and key, and the CA that signs the server
 * certificates. The client always uses TLS 1.3 and always sends its certificate.
 */
public final class TlsConfig {

    static {
        Values.registerTlsConfig(TlsConfig::sslContext);
    }

    private final SSLContext context;

    private TlsConfig(SSLContext context) {
        this.context = context;
    }

    /**
     * Reads PEM files: what {@code rr_certgen} makes.
     *
     * @param cert the client certificate, optionally followed by its intermediate CAs
     * @param key  the client key: unencrypted PKCS#8 ({@code BEGIN PRIVATE KEY}), EC P-256 from
     *             {@code rr_certgen}
     * @param ca   the CA certificates that sign the server certificates
     * @return the configuration
     * @throws TlsException when a file cannot be read or holds something else
     */
    public static TlsConfig fromPem(Path cert, Path key, Path ca) {
        Objects.requireNonNull(cert, "cert");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(ca, "ca");
        List<X509Certificate> chain = Pem.certificates(read(cert), cert.toString());
        PrivateKey privateKey = Pem.privateKey(read(key), key.toString());
        Pem.checkPair(privateKey, chain.get(0), key.toString(), cert.toString());
        List<X509Certificate> roots = Pem.certificates(read(ca), ca.toString());

        try {
            KeyStore keys = KeyStore.getInstance("PKCS12");
            keys.load(null, null);
            char[] password = new char[0];
            keys.setKeyEntry("client", privateKey, password, chain.toArray(new X509Certificate[0]));
            KeyStore trust = KeyStore.getInstance("PKCS12");
            trust.load(null, null);

            for (int i = 0; i < roots.size(); i++) {
                trust.setCertificateEntry("ca-" + i, roots.get(i));
            }

            return fromKeyStore(keys, password, trust);
        } catch (GeneralSecurityException | IOException e) {
            throw new TlsException(
                    "cannot use the key of "
                            + key
                            + " with the certificate of "
                            + cert
                            + ": "
                            + e.getMessage(),
                    e);
        }
    }

    /**
     * Uses key stores.
     *
     * @param keys     holds the client key and certificate chain
     * @param password the password of the key in {@code keys}
     * @param trust    holds the CA certificates that sign the server certificates
     * @return the configuration
     * @throws TlsException when the stores cannot be used
     */
    public static TlsConfig fromKeyStore(KeyStore keys, char[] password, KeyStore trust) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(password, "password");
        Objects.requireNonNull(trust, "trust");

        try {
            KeyManagerFactory kmf =
                    KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keys, password);
            TrustManagerFactory tmf =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(trust);
            SSLContext context = SSLContext.getInstance("TLSv1.3");
            context.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
            return new TlsConfig(context);
        } catch (GeneralSecurityException e) {
            throw new TlsException("cannot use the key stores: " + e.getMessage(), e);
        }
    }

    /**
     * Uses a context the application made. It must have the client key and trust the server CA. The
     * client still allows only TLS 1.3 and still checks the server identity.
     *
     * @param context the context
     * @return the configuration
     */
    public static TlsConfig fromSslContext(SSLContext context) {
        return new TlsConfig(Objects.requireNonNull(context, "context"));
    }

    SSLContext sslContext() {
        return context;
    }

    private static byte[] read(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new TlsException("cannot read " + file + ": " + e, e);
        }
    }
}
