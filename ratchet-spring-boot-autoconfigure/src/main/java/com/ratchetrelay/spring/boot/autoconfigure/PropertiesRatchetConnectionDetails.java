package com.ratchetrelay.spring.boot.autoconfigure;

import java.util.List;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;

/** {@link RatchetConnectionDetails} from {@link RatchetProperties}. */
final class PropertiesRatchetConnectionDetails implements RatchetConnectionDetails {

    private final RatchetProperties properties;
    private final SslBundles sslBundles;

    PropertiesRatchetConnectionDetails(RatchetProperties properties, SslBundles sslBundles) {
        this.properties = properties;
        this.sslBundles = sslBundles;
    }

    @Override
    public List<String> getNodes() {
        return properties.getNodes();
    }

    @Override
    public SslBundle getSslBundle() {
        String name = properties.getSsl().getBundle();

        if (name == null || name.isEmpty()) {
            throw new IllegalStateException(
                    "ratchet.ssl.bundle is not set: Ratchet always uses TLS; name an SSL bundle"
                            + " (spring.ssl.bundle.*) with the client certificate, its key and the servers' CA");
        }

        if (sslBundles == null) {
            throw new IllegalStateException(
                    "ratchet.ssl.bundle is set, but no SslBundles bean exists"
                            + " (is SslAutoConfiguration excluded?)");
        }

        return sslBundles.getBundle(name);
    }
}
