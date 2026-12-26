package com.ratchetrelay.client;

import java.util.Objects;

/**
 * The address of a node: a host and a TCP port. An IPv6 host is kept without brackets; its text form
 * puts them back ({@code [::1]:7443}).
 */
public final class NodeAddress { // scratch edit 2

    private final String host;
    private final int port;

    private NodeAddress(String host, int port) {
        this.host = host;
        this.port = port;
    }

    /**
     * Makes an address.
     *
     * @param host a host name or an IP address; an IPv6 address may have brackets
     * @param port the port, 1 to 65535
     * @return the address
     * @throws IllegalArgumentException for an empty host or a port out of range
     */
    public static NodeAddress of(String host, int port) {
        Objects.requireNonNull(host, "host");
        String h = host;

        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);

            if (h.indexOf(':') < 0) {
                throw new IllegalArgumentException("brackets are for an IPv6 address: " + host);
            }
        }

        if (h.isEmpty()) {
            throw new IllegalArgumentException("empty host");
        }

        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);

            if (c <= ' ' || c == '[' || c == ']' || c == '/' || c >= 0x7F) {
                throw new IllegalArgumentException(
                        "host has a character that is not allowed: " + host);
            }
        }

        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("port must be 1 to 65535: " + port);
        }

        return new NodeAddress(h, port);
    }

    /**
     * Parses {@code host:port}, or {@code [ipv6]:port} for an IPv6 address.
     *
     * @param hostPort the text
     * @return the address
     * @throws IllegalArgumentException for text that is not an address
     */
    public static NodeAddress parse(String hostPort) {
        Objects.requireNonNull(hostPort, "hostPort");
        String host;
        String port;

        if (hostPort.startsWith("[")) {
            int close = hostPort.indexOf("]:");

            if (close < 0) {
                throw new IllegalArgumentException("expected [ipv6]:port: " + hostPort);
            }

            host = hostPort.substring(0, close + 1);
            port = hostPort.substring(close + 2);
        } else {
            int colon = hostPort.lastIndexOf(':');

            if (colon < 0) {
                throw new IllegalArgumentException("expected host:port: " + hostPort);
            }

            host = hostPort.substring(0, colon);

            if (host.indexOf(':') >= 0) {
                throw new IllegalArgumentException(
                        "put an IPv6 address in brackets, [ipv6]:port: " + hostPort);
            }

            port = hostPort.substring(colon + 1);
        }

        if (port.isEmpty()
                || port.length() > 5
                || !port.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new IllegalArgumentException("port is not a number from 1 to 65535: " + hostPort);
        }

        return of(host, Integer.parseInt(port));
    }

    /**
     * The host, without brackets.
     *
     * @return the host
     */
    public String host() {
        return host;
    }

    /**
     * The port.
     *
     * @return the port, 1 to 65535
     */
    public int port() {
        return port;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof NodeAddress)) {
            return false;
        }

        NodeAddress other = (NodeAddress) o;
        return port == other.port && host.equals(other.host);
    }

    @Override
    public int hashCode() {
        return host.hashCode() * 31 + port;
    }

    /**
     * The text form: {@code host:port}, or {@code [ipv6]:port}.
     *
     * @return the address as text
     */
    @Override
    public String toString() {
        return host.indexOf(':') >= 0 ? "[" + host + "]:" + port : host + ":" + port;
    }
}
