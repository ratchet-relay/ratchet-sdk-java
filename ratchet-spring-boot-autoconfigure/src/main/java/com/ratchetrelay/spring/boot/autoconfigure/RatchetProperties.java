package com.ratchetrelay.spring.boot.autoconfigure;

import com.ratchetrelay.client.messaging.SubscribeStart;
import com.ratchetrelay.spring.listener.AckMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * Configuration of Ratchet, under {@code ratchet.*}: the client settings at the top, then {@code ssl}, {@code consumer},
 * {@code listener}, {@code template} and {@code admin}.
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

    private final Consumer consumer = new Consumer();

    private final Listener listener = new Listener();

    private final Template template = new Template();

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

    public Consumer getConsumer() {
        return consumer;
    }

    public Listener getListener() {
        return listener;
    }

    public Template getTemplate() {
        return template;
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

    /** The subscriptions of listener containers: their batch sizes and where they start. */
    public static class Consumer {

        /** Most messages in one batch, 1 to 4096. Unset: the server's default. */
        private Integer batchMaxMessages;

        /** Most bytes in one batch; a larger message comes alone. Unset: the server's default. */
        private DataSize batchMaxBytes;

        /**
         * Where a subscription starts when its name has no usable place (a new name, or one whose
         * next message retention deleted): resume, earliest or latest. A usable place resumes
         * whatever the start. Unset: resume.
         */
        private SubscribeStart start;

        public Integer getBatchMaxMessages() {
            return batchMaxMessages;
        }

        public void setBatchMaxMessages(Integer batchMaxMessages) {
            this.batchMaxMessages = batchMaxMessages;
        }

        public DataSize getBatchMaxBytes() {
            return batchMaxBytes;
        }

        public void setBatchMaxBytes(DataSize batchMaxBytes) {
            this.batchMaxBytes = batchMaxBytes;
        }

        public SubscribeStart getStart() {
            return start;
        }

        public void setStart(SubscribeStart start) {
            this.start = start;
        }
    }

    /** The listener containers of @RatchetListener methods. */
    public static class Listener {

        /** Whether a listener is called for one delivery or a whole batch. */
        public enum Type {

            /** One call per delivery. */
            SINGLE,

            /** One call per batch, with a List. */
            BATCH
        }

        /** Listener type of @RatchetListener methods that do not set batch. */
        private Type type = Type.SINGLE;

        /** When the container acks: batch (once every delivery is handled) or manual (batch listeners only). */
        private AckMode ackMode = AckMode.BATCH;

        /** Whether the containers start with the application. */
        private boolean autoStartup = true;

        /** How long a stop waits for the deliveries in hand before it interrupts them. */
        private Duration shutdownTimeout = Duration.ofSeconds(30);

        /**
         * How many deliveries of a batch a single listener handles at once. Above 1, order within a
         * batch is lost and the next batch waits for the slowest delivery.
         * It does not add consumers: a subscription has one active consumer.
         */
        private int deliveryConcurrency = 1;

        /**
         * Whether each delivery to a single listener is a Micrometer observation (needs an
         * ObservationRegistry bean). Batch listeners are not observed.
         */
        private boolean observationEnabled;

        public Type getType() {
            return type;
        }

        public void setType(Type type) {
            this.type = type;
        }

        public AckMode getAckMode() {
            return ackMode;
        }

        public void setAckMode(AckMode ackMode) {
            this.ackMode = ackMode;
        }

        public boolean isAutoStartup() {
            return autoStartup;
        }

        public void setAutoStartup(boolean autoStartup) {
            this.autoStartup = autoStartup;
        }

        public Duration getShutdownTimeout() {
            return shutdownTimeout;
        }

        public void setShutdownTimeout(Duration shutdownTimeout) {
            this.shutdownTimeout = shutdownTimeout;
        }

        public int getDeliveryConcurrency() {
            return deliveryConcurrency;
        }

        public void setDeliveryConcurrency(int deliveryConcurrency) {
            this.deliveryConcurrency = deliveryConcurrency;
        }

        public boolean isObservationEnabled() {
            return observationEnabled;
        }

        public void setObservationEnabled(boolean observationEnabled) {
            this.observationEnabled = observationEnabled;
        }
    }

    /** The RatchetTemplate. */
    public static class Template {

        /** Topic of the template's sendDefault. Unset: sendDefault throws. */
        private String defaultTopic;

        /** Whether each send is a Micrometer observation (needs an ObservationRegistry bean). */
        private boolean observationEnabled;

        public String getDefaultTopic() {
            return defaultTopic;
        }

        public void setDefaultTopic(String defaultTopic) {
            this.defaultTopic = defaultTopic;
        }

        public boolean isObservationEnabled() {
            return observationEnabled;
        }

        public void setObservationEnabled(boolean observationEnabled) {
            this.observationEnabled = observationEnabled;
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
