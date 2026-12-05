package com.ratchetrelay.spring.boot.autoconfigure;

import java.util.List;
import org.springframework.boot.autoconfigure.service.connection.ConnectionDetails;
import org.springframework.boot.ssl.SslBundle;

/**
 * Where and how to connect to Ratchet, as Spring Boot's {@code KafkaConnectionDetails}. The default
 * reads {@code ratchet.nodes} and {@code ratchet.ssl.bundle}; a bean of this type replaces it, as a
 * Testcontainers or Docker Compose service connection will.
 */
public interface RatchetConnectionDetails extends ConnectionDetails {

    /**
     * The node addresses to connect to at start.
     *
     * @return host:port addresses, at least one
     */
    List<String> getNodes();

    /**
     * The client certificate, its key and the trusted CA. Ratchet always uses TLS.
     *
     * @return the bundle
     */
    SslBundle getSslBundle();
}
