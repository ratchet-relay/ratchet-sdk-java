package com.ratchetrelay.client.internal.net;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.exception.TlsException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * The check of the server certificate after the TLS chain check. The default takes a SPIFFE ID
 * whose path starts with {@code /node/}: the server keeps that name space for nodes, so a client
 * certificate from the same CA cannot pose as a server. A pattern names the ID exactly, or ends in
 * {@code *} to name a prefix ({@code spiffe://example.org/node/*} also pins the trust domain).
 */
public final class ServerIdentity {

    private static final String SPIFFE = "spiffe://";
    private static final String NODE_PATH = "/node/";

    /** The longest SPIFFE ID the SPIFFE specification allows. */
    private static final int SPIFFE_MAX = 2048;

    /** The subjectAltName type of a URI (RFC 5280). */
    private static final int SAN_URI = 6;

    private static final ServerIdentity ANY_NODE = new ServerIdentity(null);

    /** Null for the default check. */
    private final String pattern;

    private ServerIdentity(String pattern) {
        this.pattern = pattern;
    }

    /**
     * The default: any SPIFFE ID with a path under {@code /node/}.
     *
     * @return the check
     */
    public static ServerIdentity anyNode() {
        return ANY_NODE;
    }

    /**
     * A pattern: an exact SPIFFE ID, or a prefix that ends in {@code *}.
     *
     * @param pattern the pattern
     * @return the check
     * @throws IllegalArgumentException when it is not a SPIFFE ID with a path, or has a {@code *}
     *                                  that is not the last character
     */
    public static ServerIdentity pattern(String pattern) {
        Objects.requireNonNull(pattern, "pattern");

        if (!pattern.startsWith(SPIFFE) || pattern.length() > SPIFFE_MAX) {
            throw new IllegalArgumentException(
                    "server identity must be a SPIFFE ID (spiffe://domain/path): " + pattern);
        }

        int star = pattern.indexOf('*');

        if (star >= 0 && star != pattern.length() - 1) {
            throw new IllegalArgumentException(
                    "'*' may only end a server identity pattern: " + pattern);
        }

        int slash = pattern.indexOf('/', SPIFFE.length());

        if (slash <= SPIFFE.length()) {
            throw new IllegalArgumentException(
                    "server identity needs a trust domain and a path: " + pattern);
        }

        return new ServerIdentity(pattern);
    }

    /**
     * Checks the leaf certificate of a server.
     *
     * @param cert    the server certificate, already checked against the CA
     * @param address the address that was dialled, for the message
     * @throws TlsException when no URI name of the certificate matches
     */
    public void check(X509Certificate cert, NodeAddress address) {
        List<String> uris = uriNames(cert);

        for (String uri : uris) {
            if (matches(uri)) {
                return;
            }
        }

        throw new TlsException(
                "server "
                        + address
                        + " has the identity "
                        + (uris.isEmpty() ? "(no URI name)" : uris)
                        + ", which does not match "
                        + this);
    }

    boolean matches(String uri) {
        if (pattern == null) {
            return isNodeId(uri);
        }

        if (pattern.endsWith("*")) {
            return uri.startsWith(pattern.substring(0, pattern.length() - 1));
        }

        return uri.equals(pattern);
    }

    /**
     * A plain string check, not {@link java.net.URI}: an IPv6 node is named
     * {@code spiffe://domain/node/[::1]:7443}, and {@code URI} refuses brackets in a path.
     */
    private static boolean isNodeId(String uri) {
        if (!uri.startsWith(SPIFFE)) {
            return false;
        }

        int slash = uri.indexOf('/', SPIFFE.length());
        return slash > SPIFFE.length()
                && uri.startsWith(NODE_PATH, slash)
                && uri.length() > slash + NODE_PATH.length();
    }

    private static List<String> uriNames(X509Certificate cert) {
        Collection<List<?>> names;

        try {
            names = cert.getSubjectAlternativeNames();
        } catch (CertificateParsingException e) {
            throw new TlsException(
                    "cannot read the names of the server certificate: " + e.getMessage(), e);
        }

        if (names == null) {
            return Collections.emptyList();
        }

        List<String> out = new ArrayList<>();

        for (List<?> name : names) {
            if (name.size() >= 2
                    && Integer.valueOf(SAN_URI).equals(name.get(0))
                    && name.get(1) instanceof String) {
                out.add((String) name.get(1));
            }
        }

        return out;
    }

    @Override
    public String toString() {
        return pattern == null ? "spiffe://*/node/*" : pattern;
    }
}
