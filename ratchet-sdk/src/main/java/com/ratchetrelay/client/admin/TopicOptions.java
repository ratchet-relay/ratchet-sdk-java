package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.Protocol;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The settings of a new topic. Every setting left unset takes the server default. Made by
 * {@link #builder()}, or {@link #defaults()} for no setting at all.
 *
 * <pre>{@code
 * TopicOptions options = TopicOptions.builder()
 *     .partitions(3)
 *     .retention(Retention.of(Duration.ofDays(7)))
 *     .group("orders")
 *     .build();
 * }</pre>
 */
public final class TopicOptions {

    private static final TopicOptions DEFAULTS = new Builder().build();
    private static final long MAX_MESSAGE_LIMIT = 0xFFFF_FFFFL;

    private final int partitions;
    private final long maxMessageBytes;
    private final long segmentBytes;
    private final Retention retention;
    private final Encryption encryption;
    private final String group;
    private final boolean createsGroup;
    private final List<String> extensions;

    private TopicOptions(Builder b) {
        this.partitions = b.partitions;
        this.maxMessageBytes = b.maxMessageBytes;
        this.segmentBytes = b.segmentBytes;
        this.retention = b.retention;
        this.encryption = b.encryption;
        this.group = b.group;
        this.createsGroup = b.createsGroup;
        this.extensions = Collections.unmodifiableList(new ArrayList<>(b.extensions));
    }

    /**
     * Starts a builder.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * No setting: the server default for each.
     *
     * @return the default options
     */
    public static TopicOptions defaults() {
        return DEFAULTS;
    }

    /**
     * The partitions.
     *
     * @return the count, or 0 for the server default
     */
    public int partitions() {
        return partitions;
    }

    /**
     * The largest message.
     *
     * @return the size in bytes, or 0 for the server default
     */
    public long maxMessageBytes() {
        return maxMessageBytes;
    }

    /**
     * The size of a log segment file.
     *
     * @return the size in bytes, or 0 for the server default
     */
    public long segmentBytes() {
        return segmentBytes;
    }

    /**
     * The retention.
     *
     * @return the retention, {@link Retention#serverDefault()} when unset
     */
    public Retention retention() {
        return retention;
    }

    /**
     * The encryption at rest.
     *
     * @return the encryption, {@link Encryption#SERVER_DEFAULT} when unset
     */
    public Encryption encryption() {
        return encryption;
    }

    /**
     * The data group the topic joins, or makes when {@link #createsGroup()}.
     *
     * @return the group name, or empty for the default group
     */
    public Optional<String> group() {
        return Optional.ofNullable(group);
    }

    /**
     * Tells whether the create makes the data group.
     *
     * @return {@code true} when set with {@link Builder#createGroup(String)}
     */
    public boolean createsGroup() {
        return createsGroup;
    }

    /**
     * The extensions to enable.
     *
     * @return the extension names, unmodifiable
     */
    public List<String> extensions() {
        return extensions;
    }

    @Override
    public String toString() {
        return "TopicOptions{partitions="
                + partitions
                + ", maxMessageBytes="
                + maxMessageBytes
                + ", segmentBytes="
                + segmentBytes
                + ", retention="
                + retention
                + ", encryption="
                + encryption
                + ", group="
                + group
                + ", createsGroup="
                + createsGroup
                + ", extensions="
                + extensions
                + "}";
    }

    /**
     * Builds {@link TopicOptions}. Not thread-safe.
     */
    public static final class Builder {

        private int partitions;
        private long maxMessageBytes;
        private long segmentBytes;
        private Retention retention = Retention.serverDefault();
        private Encryption encryption = Encryption.SERVER_DEFAULT;
        private String group;
        private boolean createsGroup;
        private List<String> extensions = Collections.emptyList();

        private Builder() {}

        /**
         * Sets the partitions.
         *
         * @param partitions 1 or more
         * @return this builder
         */
        public Builder partitions(int partitions) {
            if (partitions < 1) {
                throw new IllegalArgumentException("partitions must be 1 or more: " + partitions);
            }

            this.partitions = partitions;
            return this;
        }

        /**
         * Sets the largest message. The server caps it at its own limit.
         *
         * @param bytes 1 to 4294967295
         * @return this builder
         */
        public Builder maxMessageBytes(long bytes) {
            if (bytes < 1 || bytes > MAX_MESSAGE_LIMIT) {
                throw new IllegalArgumentException(
                        "maxMessageBytes must be 1 to " + MAX_MESSAGE_LIMIT + ": " + bytes);
            }

            this.maxMessageBytes = bytes;
            return this;
        }

        /**
         * Sets the size of a log segment file. The server refuses a size below its
         * {@code segment_bytes_min}.
         *
         * @param bytes 1 or more
         * @return this builder
         */
        public Builder segmentBytes(long bytes) {
            if (bytes < 1) {
                throw new IllegalArgumentException("segmentBytes must be 1 or more: " + bytes);
            }

            this.segmentBytes = bytes;
            return this;
        }

        /**
         * Sets the retention.
         *
         * @param retention the retention
         * @return this builder
         */
        public Builder retention(Retention retention) {
            this.retention = Objects.requireNonNull(retention, "retention");
            return this;
        }

        /**
         * Sets the encryption at rest.
         *
         * @param encryption the encryption
         * @return this builder
         */
        public Builder encryption(Encryption encryption) {
            this.encryption = Objects.requireNonNull(encryption, "encryption");
            return this;
        }

        /**
         * Puts the topic in a data group that exists. Unset: the default group.
         *
         * @param name the group name (the topic name rule)
         * @return this builder
         * @throws IllegalStateException when {@link #createGroup(String)} was called
         */
        public Builder group(String name) {
            setGroup(name, false);
            return this;
        }

        /**
         * Makes a new data group with the topic. The server refuses a name that is taken, and a new
         * group when the cluster has {@code max_groups} groups.
         *
         * @param name the group name (the topic name rule)
         * @return this builder
         * @throws IllegalStateException when {@link #group(String)} was called
         */
        public Builder createGroup(String name) {
            setGroup(name, true);
            return this;
        }

        private void setGroup(String name, boolean create) {
            Names.topicName("group name", name);

            if (group != null && createsGroup != create) {
                throw new IllegalStateException(
                        "set either group(name) or createGroup(name), not both");
            }

            this.group = name;
            this.createsGroup = create;
        }

        /**
         * Sets the extensions to enable. Every node must have them loaded. Replaces an earlier call.
         *
         * @param names at most 8 names, each lowercase letters, digits and {@code _}, none twice
         * @return this builder
         */
        public Builder extensions(String... names) {
            Objects.requireNonNull(names, "names");

            if (names.length > Protocol.EXTS_MAX) {
                throw new IllegalArgumentException(
                        "at most " + Protocol.EXTS_MAX + " extensions, not " + names.length);
            }

            Set<String> seen = new HashSet<>();
            List<String> list = new ArrayList<>(names.length);

            for (String n : names) {
                Names.extensionName(n);

                if (!seen.add(n)) {
                    throw new IllegalArgumentException("extension '" + n + "' is named twice");
                }

                list.add(n);
            }

            this.extensions = list;
            return this;
        }

        /**
         * Builds the options.
         *
         * @return the options
         */
        public TopicOptions build() {
            return new TopicOptions(this);
        }
    }
}
