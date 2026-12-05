package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.admin.TopicOptions;
import java.util.Objects;

/**
 * A topic the application needs, declared as a bean: {@link RatchetAdmin} creates it at start when it
 * is missing, as Spring for Apache Kafka's {@code KafkaAdmin} does with {@code NewTopic} beans. An
 * existing topic is never altered or dropped.
 *
 * <pre>{@code
 * @Bean
 * RatchetTopic orders() {
 *     return RatchetTopic.of("orders", TopicOptions.builder().partitions(8).build());
 * }
 * }</pre>
 */
public final class RatchetTopic {

    private final String name;
    private final TopicOptions options;

    private RatchetTopic(String name, TopicOptions options) {
        this.name = name;
        this.options = options;
    }

    /**
     * A topic with the server's defaults.
     *
     * @param name the topic name
     * @return the declaration
     * @throws IllegalArgumentException if the name is empty
     */
    public static RatchetTopic of(String name) {
        return of(name, TopicOptions.defaults());
    }

    /**
     * A topic with the given options.
     *
     * @param name the topic name
     * @param options the options used when the topic is created
     * @return the declaration
     * @throws IllegalArgumentException if the name is empty
     */
    public static RatchetTopic of(String name, TopicOptions options) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(options, "options");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("a topic name must not be empty");
        }
        return new RatchetTopic(name, options);
    }

    /** The topic name. */
    public String name() {
        return name;
    }

    /** The options used when the topic is created. */
    public TopicOptions options() {
        return options;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof RatchetTopic)) {
            return false;
        }
        RatchetTopic other = (RatchetTopic) o;
        return name.equals(other.name) && sameOptions(options, other.options);
    }

    /** {@link TopicOptions} has no {@code equals}: compare what it holds. */
    static boolean sameOptions(TopicOptions a, TopicOptions b) {
        return a.partitions() == b.partitions()
            && a.maxMessageBytes() == b.maxMessageBytes()
            && a.segmentBytes() == b.segmentBytes()
            && a.retention().equals(b.retention())
            && a.encryption() == b.encryption()
            && a.group().equals(b.group())
            && a.createsGroup() == b.createsGroup()
            && a.extensions().equals(b.extensions());
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }

    @Override
    public String toString() {
        return "RatchetTopic[" + name + ", " + options + "]";
    }
}
