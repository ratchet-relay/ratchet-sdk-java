package com.ratchetrelay.spring.boot.autoconfigure;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration of Ratchet, under {@code ratchet.*}. The groups follow Spring Boot's
 * {@code spring.kafka.*}: the client settings at the top, then {@code ssl} and {@code admin}. The
 * {@code consumer}, {@code listener} and {@code template} groups come with the listener containers
 * and the template.
 *
 * <p>A client setting left unset keeps the SDK's default.
 */
@ConfigurationProperties("ratchet")
public class RatchetProperties {

    /**
     * Addresses of Ratchet nodes to connect to at start, as host:port (IPv6 as [::1]:7443). One is
     * enough: any node answers and redirects reach the others; more help when a node is down at start.
     */
    private List<String> nodes = new ArrayList<>();

    /**
     * Pattern the server's SPIFFE ID must match, such as spiffe://example.org/node/*. Unset: any
     * identity whose path starts with /node/, from a certificate the trusted CA signed.
     */
    private String serverIdentity;

    /** Timeout of a connect, TLS handshake included. Unset: the SDK's default, 10 seconds. */
    private Duration connectTimeout;

    /** Timeout of a whole request, redirects included. Unset: the SDK's default, 30 seconds. */
    private Duration requestTimeout;

    /** Most redirects a request follows. Unset: the SDK's default, 5. */
    private Integer maxRedirects;

    /**
     * Whether the application's start fails when no Ratchet node answers the first connect (bounded by
     * the connect timeout). Off: the failure is logged at ERROR, the application starts, and Ratchet
     * calls try to connect again. Settings that are wrong on their face stop the start either way. Not
     * to be confused with ratchet.admin.fail-fast, which is about the topics of RatchetTopic beans.
     */
    private boolean failFast;

    /**
     * Addresses to dial in place of the addresses nodes advertise (in redirects and the node list),
     * for clients behind NAT or Docker port mapping. An address that is not listed is dialed as
     * advertised. Keep the brackets so the key keeps its colon; in a .properties file escape the colon
     * (ratchet.address-map[node1\:7443]=localhost:17443), in YAML quote the key ("[node1:7443]").
     */
    private Map<String, String> addressMap = new LinkedHashMap<>();

    private final Ssl ssl = new Ssl();

    private final Admin admin = new Admin();

    public List<String> getNodes() {
        return nodes;
    }

    public void setNodes(List<String> nodes) {
        this.nodes = nodes;
    }

    public String getServerIdentity() {
        return serverIdentity;
    }

    public void setServerIdentity(String serverIdentity) {
        this.serverIdentity = serverIdentity;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public void setRequestTimeout(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    public Integer getMaxRedirects() {
        return maxRedirects;
    }

    public void setMaxRedirects(Integer maxRedirects) {
        this.maxRedirects = maxRedirects;
    }

    public boolean isFailFast() {
        return failFast;
    }

    public void setFailFast(boolean failFast) {
        this.failFast = failFast;
    }

    public Map<String, String> getAddressMap() {
        return addressMap;
    }

    public void setAddressMap(Map<String, String> addressMap) {
        this.addressMap = addressMap;
    }

    public Ssl getSsl() {
        return ssl;
    }

    public Admin getAdmin() {
        return admin;
    }

    /** TLS of the client, which Ratchet always uses. */
    public static class Ssl {

        /**
         * Name of the SSL bundle (spring.ssl.bundle.*) with the client certificate, its key and the
         * CA that signed the servers' certificates. Required.
         */
        private String bundle;

        public String getBundle() {
            return bundle;
        }

        public void setBundle(String bundle) {
            this.bundle = bundle;
        }
    }

    /** Topic administration at start, for RatchetTopic beans. */
    public static class Admin {

        /** Whether to create the missing topics of RatchetTopic beans at start. */
        private boolean autoCreate = true;

        /** Whether a topic that cannot be read or created stops the start; else it is logged. */
        private boolean failFast;

        public boolean isAutoCreate() {
            return autoCreate;
        }

        public void setAutoCreate(boolean autoCreate) {
            this.autoCreate = autoCreate;
        }

        public boolean isFailFast() {
            return failFast;
        }

        public void setFailFast(boolean failFast) {
            this.failFast = failFast;
        }
    }
}
