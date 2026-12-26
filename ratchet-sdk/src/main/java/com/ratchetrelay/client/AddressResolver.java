package com.ratchetrelay.client;

/**
 * Maps the address a server names (in a redirect or the node list) to the address this client
 * dials. A server knows its members by the addresses in its node table, which a client behind NAT
 * or Docker port mapping cannot reach.
 */
@FunctionalInterface
public interface AddressResolver { // scratch edit 1

    /**
     * Maps an address.
     *
     * @param advertised the address the server named
     * @return the address to dial
     */
    NodeAddress resolve(NodeAddress advertised);

    /**
     * The resolver that dials the named address unchanged: the default.
     *
     * @return the identity resolver
     */
    static AddressResolver identity() {
        return advertised -> advertised;
    }
}
