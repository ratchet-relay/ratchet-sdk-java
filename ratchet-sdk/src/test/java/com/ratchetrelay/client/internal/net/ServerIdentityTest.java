package com.ratchetrelay.client.internal.net;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ServerIdentityTest {

    @Test
    void defaultTakesSpiffeIdsUnderNode() {
        ServerIdentity d = ServerIdentity.anyNode();
        assertTrue(d.matches("spiffe://example.org/node/10.0.0.1:7443"));
        assertTrue(d.matches("spiffe://other.org/node/[::1]:7443"));
        assertFalse(d.matches("spiffe://example.org/node/"));
        assertFalse(d.matches("spiffe://example.org/nodes/x"));
        assertFalse(d.matches("spiffe://example.org/service/node/x"));
        assertFalse(d.matches("spiffe://example.org/rr/node/1"));
        assertFalse(d.matches("https://example.org/node/x"));
        assertFalse(d.matches("spiffe:///node/x"));
    }

    @Test
    void patternIsExactOrAPrefix() {
        ServerIdentity exact = ServerIdentity.pattern("spiffe://example.org/node/a:1");
        assertTrue(exact.matches("spiffe://example.org/node/a:1"));
        assertFalse(exact.matches("spiffe://example.org/node/a:10"));
        ServerIdentity prefix = ServerIdentity.pattern("spiffe://example.org/node/*");
        assertTrue(prefix.matches("spiffe://example.org/node/a:1"));
        assertFalse(prefix.matches("spiffe://other.org/node/a:1"));
    }

    @Test
    void badPatternsAreRefused() {
        assertThrows(
                IllegalArgumentException.class, () -> ServerIdentity.pattern("example.org/node/*"));
        assertThrows(
                IllegalArgumentException.class,
                () -> ServerIdentity.pattern("spiffe://example.org/*/x"));
        assertThrows(
                IllegalArgumentException.class,
                () -> ServerIdentity.pattern("spiffe://example.org"));
        assertThrows(
                IllegalArgumentException.class, () -> ServerIdentity.pattern("spiffe:///node/x"));
    }
}
