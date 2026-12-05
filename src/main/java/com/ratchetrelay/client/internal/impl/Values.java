package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.ServerLimits;
import com.ratchetrelay.client.internal.protocol.ServerHello;

import java.time.Duration;

/**
 * Makes the public value classes, whose constructors are not public. Each value class registers its
 * factory here in its static initializer (the bridge pattern of the JDK's own internals), so the
 * public API gets no constructor. A factory can be registered only once.
 */
public final class Values {

    /** Makes a {@link ServerLimits}. */
    @FunctionalInterface
    public interface ServerLimitsFactory {
        ServerLimits create(long maxMessageBytes, long maxFrameBytes, long transactionMaxBytes,
                            long transactionMaxMessages, Duration transactionTimeout);
    }

    private static volatile ServerLimitsFactory serverLimits;

    private Values() {
    }

    /**
     * Called by {@link ServerLimits} when its class is initialized.
     *
     * @param factory the factory
     * @throws IllegalStateException on a second call
     */
    public static synchronized void registerServerLimits(ServerLimitsFactory factory) {
        if (serverLimits != null) {
            throw new IllegalStateException("ServerLimits factory is already registered");
        }
        serverLimits = factory;
    }

    /**
     * The limits of a server hello.
     *
     * @param hello the hello
     * @return the limits
     */
    public static ServerLimits serverLimits(ServerHello hello) {
        ServerLimitsFactory f = serverLimits;
        if (f == null) {
            initialize(ServerLimits.class);
            f = serverLimits;
        }
        return f.create(hello.maxMessageBytes(), hello.maxFrameBytes(), hello.transactionMaxBytes(),
            hello.transactionMaxMessages(), Duration.ofMillis(hello.transactionTimeoutMillis()));
    }

    private static void initialize(Class<?> c) {
        try {
            Class.forName(c.getName(), true, c.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
