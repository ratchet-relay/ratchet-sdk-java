package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.List;
import java.util.Objects;

/**
 * A topic as one node saw it when it answered.
 */
public final class TopicInfo {

    static {
        Values.registerTopicInfo(TopicInfo::new);
    }

    private final String name;
    private final long id;
    private final int partitions;
    private final long maxMessageBytes;
    private final long segmentBytes;
    private final Retention retention;
    private final long messageCount;
    private final boolean encrypted;
    private final long settingsVersion;
    private final long extensionVersion;
    private final String group;
    private final List<String> extensions;

    private TopicInfo(
            String name,
            long id,
            int partitions,
            long maxMessageBytes,
            long segmentBytes,
            Retention retention,
            long messageCount,
            boolean encrypted,
            long settingsVersion,
            long extensionVersion,
            String group,
            List<String> extensions) {
        this.name = name;
        this.id = id;
        this.partitions = partitions;
        this.maxMessageBytes = maxMessageBytes;
        this.segmentBytes = segmentBytes;
        this.retention = retention;
        this.messageCount = messageCount;
        this.encrypted = encrypted;
        this.settingsVersion = settingsVersion;
        this.extensionVersion = extensionVersion;
        this.group = group;
        this.extensions = extensions;
    }

    /**
     * The name.
     *
     * @return the topic name
     */
    public String name() {
        return name;
    }

    /**
     * The id the cluster gave the topic. A topic made again after a delete gets a new id.
     *
     * @return the id, 1 to 4294967295
     */
    public long id() {
        return id;
    }

    /**
     * The partitions.
     *
     * @return the count
     */
    public int partitions() {
        return partitions;
    }

    /**
     * The largest message the topic takes.
     *
     * @return the size in bytes
     */
    public long maxMessageBytes() {
        return maxMessageBytes;
    }

    /**
     * The size of a log segment file.
     *
     * @return the size in bytes
     */
    public long segmentBytes() {
        return segmentBytes;
    }

    /**
     * The retention in force: a time or {@link Retention#forever()}, never
     * {@link Retention#serverDefault()}.
     *
     * @return the retention
     */
    public Retention retention() {
        return retention;
    }

    /**
     * The messages the topic held when the node answered. A snapshot: it changes with every publish
     * and every retention pass. A node that does not run the topic's data group holds none of its
     * messages and lists it with 0.
     *
     * @return the count
     */
    public long messageCount() {
        return messageCount;
    }

    /**
     * Tells whether the topic's files are encrypted at rest.
     *
     * @return {@code true} when encrypted
     */
    public boolean isEncrypted() {
        return encrypted;
    }

    /**
     * The version of the settings: 1 at create, one more after each change. A change built from this
     * snapshot is refused once the version moved.
     *
     * @return the version
     */
    public long settingsVersion() {
        return settingsVersion;
    }

    /**
     * The version of the enabled extensions, counted like {@link #settingsVersion()}.
     *
     * @return the version
     */
    public long extensionVersion() {
        return extensionVersion;
    }

    /**
     * The enabled extensions.
     *
     * @return the extension names, unmodifiable
     */
    public List<String> extensions() {
        return extensions;
    }

    /**
     * The data group that holds the topic: {@code default} for the default group, else the name it
     * was made with ({@link TopicOptions.Builder#newGroup(String)}). Empty only in the rare case
     * where the answering node has no name for the group yet.
     *
     * @return the group name
     */
    public String group() {
        return group;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof TopicInfo)) {
            return false;
        }

        TopicInfo other = (TopicInfo) o;
        return id == other.id
                && partitions == other.partitions
                && maxMessageBytes == other.maxMessageBytes
                && segmentBytes == other.segmentBytes
                && messageCount == other.messageCount
                && encrypted == other.encrypted
                && settingsVersion == other.settingsVersion
                && extensionVersion == other.extensionVersion
                && name.equals(other.name)
                && retention.equals(other.retention)
                && group.equals(other.group)
                && extensions.equals(other.extensions);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                name,
                id,
                partitions,
                maxMessageBytes,
                segmentBytes,
                retention,
                messageCount,
                encrypted,
                settingsVersion,
                extensionVersion,
                group,
                extensions);
    }

    @Override
    public String toString() {
        return "TopicInfo{name="
                + name
                + ", id="
                + id
                + ", partitions="
                + partitions
                + ", maxMessageBytes="
                + maxMessageBytes
                + ", segmentBytes="
                + segmentBytes
                + ", retention="
                + retention
                + ", messageCount="
                + messageCount
                + ", encrypted="
                + encrypted
                + ", settingsVersion="
                + settingsVersion
                + ", extensionVersion="
                + extensionVersion
                + ", group="
                + group
                + ", extensions="
                + extensions
                + "}";
    }
}
