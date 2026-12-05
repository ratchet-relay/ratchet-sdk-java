package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class NodeAddressTest {

    @Test
    void parsesHostsAndIpv6() {
        NodeAddress a = NodeAddress.parse("node1.example.org:7443");
        assertEquals("node1.example.org", a.host());
        assertEquals(7443, a.port());
        assertEquals("node1.example.org:7443", a.toString());

        NodeAddress v6 = NodeAddress.parse("[::1]:7443");
        assertEquals("::1", v6.host());
        assertEquals("[::1]:7443", v6.toString());
        assertEquals(v6, NodeAddress.of("[::1]", 7443));
        assertEquals(v6, NodeAddress.of("::1", 7443));
        assertEquals(v6.hashCode(), NodeAddress.of("::1", 7443).hashCode());
    }

    @Test
    void aLongHostIsAllowed() {
        // A load balancer name may pass the 63 bytes of a DNS label.
        String host = "a".repeat(63) + "." + "b".repeat(63) + ".example.org";
        assertEquals(host, NodeAddress.of(host, 1).host());
    }

    @Test
    void refusesBadText() {
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse("host"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse("host:"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse(":7443"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse("host:0"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse("host:65536"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse("host:-1"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse("host:+80"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse("::1:7443"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse("[::1]7443"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse("[host]:7443"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.parse("ho st:7443"));
        assertThrows(IllegalArgumentException.class, () -> NodeAddress.of("", 7443));
    }
}
