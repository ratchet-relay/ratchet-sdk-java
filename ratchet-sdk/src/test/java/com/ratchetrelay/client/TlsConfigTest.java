package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.exception.TlsException;
import com.ratchetrelay.client.internal.net.TestTls;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class TlsConfigTest {

    private static Path f(String name) {
        return TestTls.file(name);
    }

    @Test
    void readsWhatRrCertgenMakes() {
        TlsConfig config = TlsConfig.fromPem(f("client.pem"), f("client.key"), f("nodes-ca.pem"));
        assertNotNull(config.sslContext());
        assertEquals("TLSv1.3", config.sslContext().getProtocol());
    }

    @Test
    void refusesOtherKeyFormatsWithAHint() {
        TlsException sec1 =
                assertThrows(
                        TlsException.class,
                        () ->
                                TlsConfig.fromPem(
                                        f("client.pem"), f("client-sec1.key"), f("nodes-ca.pem")));
        assertTrue(sec1.getMessage().contains("not PKCS#8"), sec1.getMessage());
        assertTrue(sec1.getMessage().contains("openssl pkcs8 -topk8 -nocrypt"), sec1.getMessage());
        assertFalse(sec1.isRetryable());

        TlsException encrypted =
                assertThrows(
                        TlsException.class,
                        () ->
                                TlsConfig.fromPem(
                                        f("client.pem"),
                                        f("client-encrypted.key"),
                                        f("nodes-ca.pem")));
        assertTrue(encrypted.getMessage().contains("encrypted"), encrypted.getMessage());
    }

    @Test
    void refusesAKeyOfAnotherCertificate() {
        TlsException e =
                assertThrows(
                        TlsException.class,
                        () -> TlsConfig.fromPem(f("client.pem"), f("node.key"), f("nodes-ca.pem")));
        assertTrue(e.getMessage().contains("does not belong"), e.getMessage());
    }

    @Test
    void refusesMissingAndWrongFiles() {
        assertThrows(
                TlsException.class,
                () ->
                        TlsConfig.fromPem(
                                f("client.pem"),
                                f("client.key"),
                                f("client.pem").resolveSibling("missing.pem")));
        assertThrows(
                TlsException.class,
                () -> TlsConfig.fromPem(f("client.key"), f("client.key"), f("nodes-ca.pem")));
        assertThrows(
                TlsException.class,
                () -> TlsConfig.fromPem(f("client.pem"), f("client.pem"), f("nodes-ca.pem")));
    }
}
