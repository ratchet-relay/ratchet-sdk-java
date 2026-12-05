package com.ratchetrelay.spring.boot.autoconfigure;

import com.ratchetrelay.client.RatchetClient;

/**
 * Changes the builder of the auto-configured {@link RatchetClient} after the properties are applied,
 * for what they do not cover, such as an {@code AddressResolver} of the application's own. Customizers
 * run in {@code @Order} order.
 */
@FunctionalInterface
public interface RatchetClientBuilderCustomizer {

    /**
     * Customizes the builder.
     *
     * @param builder the builder, with the properties applied
     */
    void customize(RatchetClient.Builder builder);
}
