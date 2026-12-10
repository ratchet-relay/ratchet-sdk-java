package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.admin.Encryption;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.admin.Topics;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.ServerException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.core.log.LogAccessor;

/**
 * Creates the {@link RatchetTopic} beans of the application context that are missing, once every
 * singleton is made.
 *
 * <p>A topic that exists is never altered or dropped. When its settings differ from those its bean
 * asks for, a WARNING names the differences; settings a bean leaves at the server default, and the
 * data group, are not compared. Creating topics needs {@code admin} on them.
 *
 * <p>When a topic cannot be read or created, the failure is logged at ERROR and the start goes on,
 * unless {@link #setFailFast(boolean) fail fast} is on: then the exception of the first failure stops
 * the start. A topic another instance created in the meantime ({@code TOPIC_EXISTS}) is no failure.
 */
public class RatchetAdmin implements ApplicationContextAware, SmartInitializingSingleton {

    private static final LogAccessor LOG = new LogAccessor(RatchetAdmin.class);

    private final RatchetClient client;
    private ApplicationContext applicationContext;
    private boolean autoCreate = true;
    private boolean failFast;

    /**
     * An admin that works through the given client.
     *
     * @param client the client, which the admin does not close
     */
    public RatchetAdmin(RatchetClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    /**
     * Whether to create the missing topics when the context starts. Default {@code true}. With
     * {@code false}, {@link #initialize()} does it when called.
     *
     * @param autoCreate {@code false} to leave topics alone at start
     */
    public void setAutoCreate(boolean autoCreate) {
        this.autoCreate = autoCreate;
    }

    /**
     * Whether a topic that cannot be read or created stops the start. Default {@code false}: the
     * failure is logged at ERROR.
     *
     * @param failFast {@code true} to throw the failure
     */
    public void setFailFast(boolean failFast) {
        this.failFast = failFast;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (autoCreate) {
            initialize();
        }
    }

    /**
     * Creates the missing topics of the {@link RatchetTopic} beans and checks the others.
     *
     * @return {@code true} when every topic was read or created
     * @throws RatchetException with fail fast on, the first failure
     * @throws IllegalStateException if two beans declare one topic with other options
     */
    public final boolean initialize() {
        Collection<RatchetTopic> topics = declaredTopics();

        if (topics.isEmpty()) {
            return true;
        }

        Topics admin = client.admin().topics();
        RatchetException first = null;

        for (RatchetTopic topic : topics) {
            try {
                createOrCheck(admin, topic);
            } catch (RatchetException e) {
                LOG.error(e, () -> "Could not create or read the topic " + topic.name());

                if (first == null) {
                    first = e;
                }
            }
        }

        if (first != null && failFast) {
            throw first;
        }

        return first == null;
    }

    /**
     * Reads topics by name.
     *
     * @param names the topic names
     * @return the topics found, in the order of the names; a missing topic has no entry
     * @throws RatchetException if the server cannot be asked
     */
    public Map<String, TopicInfo> describeTopics(String... names) {
        Topics admin = client.admin().topics();
        Map<String, TopicInfo> found = new LinkedHashMap<>();

        for (String name : names) {
            Optional<TopicInfo> info = admin.get(name);

            if (info.isPresent()) {
                found.put(name, info.get());
            }
        }

        return found;
    }

    private Collection<RatchetTopic> declaredTopics() {
        if (applicationContext == null) {
            return List.of();
        }

        Map<String, RatchetTopic> byName = new LinkedHashMap<>();

        for (RatchetTopic topic :
                applicationContext.getBeansOfType(RatchetTopic.class, false, false).values()) {
            RatchetTopic before = byName.putIfAbsent(topic.name(), topic);

            if (before != null && !before.equals(topic)) {
                throw new IllegalStateException(
                        "two RatchetTopic beans declare the topic "
                                + topic.name()
                                + " with other options: "
                                + before
                                + " and "
                                + topic);
            }
        }

        return byName.values();
    }

    private void createOrCheck(Topics admin, RatchetTopic topic) {
        Optional<TopicInfo> existing = admin.get(topic.name());

        if (existing.isPresent()) {
            check(topic, existing.get());
            return;
        }

        try {
            admin.create(topic.name(), topic.options());
            LOG.info(() -> "Created the topic " + topic.name());
        } catch (ServerException e) {
            if (e.errorCode() != ErrorCode.TOPIC_EXISTS) {
                throw e;
            }

            Optional<TopicInfo> raced = admin.get(topic.name());

            if (raced.isPresent()) {
                check(topic, raced.get());
            }
        }
    }

    /** Logs the settings in which an existing topic differs from its bean. */
    private static void check(RatchetTopic topic, TopicInfo info) {
        List<String> differences = differences(topic.options(), info);

        if (!differences.isEmpty()) {
            LOG.warn(() ->
                    "The topic "
                            + topic.name()
                            + " exists with other settings than its RatchetTopic bean"
                            + " (RatchetAdmin never alters a topic): "
                            + String.join(", ", differences));
        }
    }

    static List<String> differences(TopicOptions wanted, TopicInfo info) {
        List<String> out = new ArrayList<>();

        if (wanted.partitions() != 0 && wanted.partitions() != info.partitions()) {
            out.add("partitions " + info.partitions() + " (bean " + wanted.partitions() + ")");
        }

        if (wanted.maxMessageBytes() != 0 && wanted.maxMessageBytes() != info.maxMessageBytes()) {
            out.add(
                    "maxMessageBytes "
                            + info.maxMessageBytes()
                            + " (bean "
                            + wanted.maxMessageBytes()
                            + ")");
        }

        if (wanted.segmentBytes() != 0 && wanted.segmentBytes() != info.segmentBytes()) {
            out.add(
                    "segmentBytes "
                            + info.segmentBytes()
                            + " (bean "
                            + wanted.segmentBytes()
                            + ")");
        }

        if (!wanted.retention().isServerDefault() && !wanted.retention().equals(info.retention())) {
            out.add("retention " + info.retention() + " (bean " + wanted.retention() + ")");
        }

        if (wanted.encryption() != Encryption.SERVER_DEFAULT
                && (wanted.encryption() == Encryption.ON) != info.isEncrypted()) {
            out.add("encrypted " + info.isEncrypted() + " (bean " + wanted.encryption() + ")");
        }

        if (!wanted.extensions().isEmpty()
                && !new HashSet<>(wanted.extensions()).equals(new HashSet<>(info.extensions()))) {
            out.add("extensions " + info.extensions() + " (bean " + wanted.extensions() + ")");
        }

        return out;
    }
}
