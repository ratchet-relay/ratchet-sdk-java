package com.ratchetrelay.client.internal.net;

import com.ratchetrelay.client.exception.TlsException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;

/**
 * Reads PEM certificates and unencrypted PKCS#8 keys with the JDK alone.
 */
public final class Pem {

    private static final String KEY_BEGIN = "-----BEGIN PRIVATE KEY-----";
    private static final String KEY_END = "-----END PRIVATE KEY-----";

    /** Key algorithms tried in order: rr_certgen makes EC keys. */
    private static final String[] KEY_ALGORITHMS = {"EC", "RSA", "Ed25519"};

    private Pem() {}

    /**
     * Reads every certificate in a PEM file.
     *
     * @param pem  the file content
     * @param name the file name, for messages
     * @return the certificates, at least one
     * @throws TlsException when the file holds no certificate or a bad one
     */
    public static List<X509Certificate> certificates(byte[] pem, String name) {
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            Collection<? extends Certificate> all =
                    cf.generateCertificates(new ByteArrayInputStream(pem));
            List<X509Certificate> out = new ArrayList<>();

            for (Certificate c : all) {
                out.add((X509Certificate) c);
            }

            if (out.isEmpty()) {
                throw new TlsException(name + " holds no certificate");
            }

            return out;
        } catch (CertificateException e) {
            throw new TlsException(name + " is not a PEM certificate file: " + e.getMessage(), e);
        }
    }

    /**
     * Reads an unencrypted PKCS#8 private key.
     *
     * @param pem  the file content
     * @param name the file name, for messages
     * @return the key
     * @throws TlsException for another format, with a hint to convert it
     */
    public static PrivateKey privateKey(byte[] pem, String name) {
        String text = new String(pem, StandardCharsets.US_ASCII);
        int begin = text.indexOf(KEY_BEGIN);
        int end = text.indexOf(KEY_END);

        if (begin < 0 || end < begin) {
            String hint = "";

            if (text.contains("ENCRYPTED PRIVATE KEY")) {
                hint = ": the key is encrypted";
            } else if (text.contains("EC PRIVATE KEY") || text.contains("RSA PRIVATE KEY")) {
                hint = ": the key is not PKCS#8";
            }

            throw new TlsException(
                    name
                            + " holds no unencrypted PKCS#8 key (BEGIN PRIVATE KEY)"
                            + hint
                            + ". Convert it with: openssl pkcs8 -topk8 -nocrypt -in OLD -out NEW");
        }

        byte[] der;

        try {
            der = Base64.getMimeDecoder().decode(text.substring(begin + KEY_BEGIN.length(), end));
        } catch (IllegalArgumentException e) {
            throw new TlsException(name + ": the key is not valid base64", e);
        }

        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(der);

        for (String algorithm : KEY_ALGORITHMS) {
            try {
                return KeyFactory.getInstance(algorithm).generatePrivate(spec);
            } catch (GeneralSecurityException e) {
                // Try the next algorithm.
            }
        }

        throw new TlsException(name + ": the key is not an EC, RSA or Ed25519 PKCS#8 key");
    }

    /**
     * Checks that a key belongs to a certificate, by signing a test text and checking the signature.
     *
     * @param key      the private key
     * @param cert     the certificate
     * @param keyName  the key file name, for messages
     * @param certName the certificate file name, for messages
     * @throws TlsException when they do not belong together
     */
    public static void checkPair(
            PrivateKey key, X509Certificate cert, String keyName, String certName) {
        String algorithm;

        switch (key.getAlgorithm()) {
            case "EC":
                algorithm = "SHA256withECDSA";
                break;
            case "RSA":
                algorithm = "SHA256withRSA";
                break;
            default:
                algorithm = key.getAlgorithm();
                break;
        }

        byte[] text = "ratchet key check".getBytes(StandardCharsets.US_ASCII);
        boolean match;

        try {
            Signature signer = Signature.getInstance(algorithm);
            signer.initSign(key);
            signer.update(text);
            byte[] signature = signer.sign();
            Signature verifier = Signature.getInstance(algorithm);
            verifier.initVerify(cert.getPublicKey());
            verifier.update(text);
            match = verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            match = false;
        }

        if (!match) {
            throw new TlsException(
                    "the key " + keyName + " does not belong to the certificate " + certName);
        }
    }
}
