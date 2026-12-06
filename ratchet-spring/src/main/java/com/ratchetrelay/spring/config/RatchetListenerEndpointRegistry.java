package com.ratchetrelay.spring.config;

import com.ratchetrelay.spring.listener.DefaultRatchetListenerContainer;
import com.ratchetrelay.spring.listener.RatchetListenerContainer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.log.LogAccessor;

/**
 * Holds the listener containers of the {@code @RatchetListener} methods and runs them with the
 * context.
 *
 * <p>A {@link SmartLifecycle} in a late phase: the containers start after the context is refreshed
 * (those whose auto startup is on) and stop before the {@code RatchetClient} bean closes. They stop
 * side by side, each within its shutdown timeout. {@code getListenerContainer(id).stop()} and
 * {@code start()} pause and resume one listener.
 */
public class RatchetListenerEndpointRegistry implements SmartLifecycle {

    /** The lifecycle phase: late start, early stop. */
    static final int PHASE = Integer.MAX_VALUE - 100;

    private static final LogAccessor LOG = new LogAccessor(RatchetListenerEndpointRegistry.class);

    private final Map<String, RatchetListenerContainer> containers = new LinkedHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();
    private volatile boolean running;

    /** An empty registry. */
    public RatchetListenerEndpointRegistry() {}

    /**
     * Makes the container of an endpoint with a factory and keeps it. When the registry runs already,
     * the container starts at once if its auto startup is on.
     *
     * @param endpoint the endpoint
     * @param factory  the factory
     * @return the container
     * @throws IllegalStateException when a container has the same id, or the factory cannot make it
     */
    public RatchetListenerContainer registerListenerContainer(
            RatchetListenerEndpoint endpoint, RatchetListenerContainerFactory factory) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(factory, "factory");
        DefaultRatchetListenerContainer container = factory.createListenerContainer(endpoint);
        lock.lock();

        try {
            String id = container.getListenerId();

            if (containers.containsKey(id)) {
                throw new IllegalStateException(
                        "Two @RatchetListener containers have the id "
                                + id
                                + ": give one an id (or another subscription)");
            }

            containers.put(id, container);

            if (running && container.isAutoStartup()) {
                container.start();
            }
        } finally {
            lock.unlock();
        }

        return container;
    }

    /**
     * The container with an id.
     *
     * @param id the id
     * @return the container, or empty when none has the id
     */
    public Optional<RatchetListenerContainer> getListenerContainer(String id) {
        lock.lock();

        try {
            return Optional.ofNullable(containers.get(id));
        } finally {
            lock.unlock();
        }
    }

    /**
     * Every container, in the order they were registered.
     *
     * @return a copy
     */
    public Collection<RatchetListenerContainer> getListenerContainers() {
        lock.lock();

        try {
            return List.copyOf(containers.values());
        } finally {
            lock.unlock();
        }
    }

    /**
     * The ids of every container.
     *
     * @return a copy, in the order they were registered
     */
    public Set<String> getListenerContainerIds() {
        lock.lock();

        try {
            return new LinkedHashSet<>(containers.keySet());
        } finally {
            lock.unlock();
        }
    }

    /** Starts every container whose auto startup is on. */
    @Override
    public void start() {
        lock.lock();

        try {
            running = true;

            for (RatchetListenerContainer container : containers.values()) {
                if (autoStartup(container)) {
                    container.start();
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /** Stops every container, side by side, and waits for them. */
    @Override
    public void stop() {
        List<RatchetListenerContainer> toStop;
        lock.lock();

        try {
            running = false;
            toStop = new ArrayList<>(containers.values());
        } finally {
            lock.unlock();
        }

        List<Thread> threads = new ArrayList<>();

        for (RatchetListenerContainer container : toStop) {
            if (container.isRunning()) {
                Thread thread =
                        new Thread(
                                () -> stopQuietly(container),
                                "ratchet-stop-" + container.getListenerId());
                thread.start();
                threads.add(thread);
            }
        }

        for (Thread thread : threads) {
            try {
                thread.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void stopQuietly(RatchetListenerContainer container) {
        try {
            container.stop();
        } catch (RuntimeException e) {
            LOG.warn(e, () -> "Could not stop listener " + container.getListenerId());
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }

    private static boolean autoStartup(RatchetListenerContainer container) {
        return !(container instanceof DefaultRatchetListenerContainer)
                || ((DefaultRatchetListenerContainer) container).isAutoStartup();
    }
}
