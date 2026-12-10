package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Objects;
import java.util.Set;

/**
 * What a settings change did, or would do for {@link Topics#previewUpdate(TopicChange)}. Each setting
 * has its value before and after; a setting the change leaves alone has the same value in both. A
 * change is served by the cluster leader; when it does not run the topic's group, it cannot read the
 * group's files, and {@link #isMeasured()} is false: then the removed counts are 0.
 */
public final class UpdateImpact {

    static {
        Values.registerUpdateImpact(UpdateImpact::new);
    }

    private final long topicId;
    private final long settingsVersion;
    private final Set<TopicSetting> changed;
    private final Set<TopicSetting> reductions;
    private final Retention oldRetention;
    private final Retention newRetention;
    private final long oldMaxMessageBytes;
    private final long newMaxMessageBytes;
    private final long oldSegmentBytes;
    private final long newSegmentBytes;
    private final long removedFiles;
    private final long removedBytes;
    private final long removedMessages;
    private final boolean measured;

    private UpdateImpact(
            long topicId,
            long settingsVersion,
            Set<TopicSetting> changed,
            Set<TopicSetting> reductions,
            Retention oldRetention,
            Retention newRetention,
            long oldMaxMessageBytes,
            long newMaxMessageBytes,
            long oldSegmentBytes,
            long newSegmentBytes,
            long removedFiles,
            long removedBytes,
            long removedMessages,
            boolean measured) {
        this.topicId = topicId;
        this.settingsVersion = settingsVersion;
        this.changed = changed;
        this.reductions = reductions;
        this.oldRetention = oldRetention;
        this.newRetention = newRetention;
        this.oldMaxMessageBytes = oldMaxMessageBytes;
        this.newMaxMessageBytes = newMaxMessageBytes;
        this.oldSegmentBytes = oldSegmentBytes;
        this.newSegmentBytes = newSegmentBytes;
        this.removedFiles = removedFiles;
        this.removedBytes = removedBytes;
        this.removedMessages = removedMessages;
        this.measured = measured;
    }

    /**
     * The id of the topic.
     *
     * @return the topic id
     */
    public long topicId() {
        return topicId;
    }

    /**
     * The settings version after the change; for a preview, the current one.
     *
     * @return the version
     */
    public long settingsVersion() {
        return settingsVersion;
    }

    /**
     * The settings whose value changes.
     *
     * @return the settings, empty when the change sets every value to what it already was
     */
    public Set<TopicSetting> changed() {
        return changed;
    }

    /**
     * The settings whose change is a reduction: a finite retention after for ever or a shorter one,
     * a smaller max message, a smaller segment. Always a subset of {@link #changed()}.
     *
     * @return the settings
     */
    public Set<TopicSetting> reductions() {
        return reductions;
    }

    /**
     * The retention before the change.
     *
     * @return a duration or {@link Retention#forever()}
     */
    public Retention oldRetention() {
        return oldRetention;
    }

    /**
     * The retention after the change.
     *
     * @return a duration or {@link Retention#forever()}
     */
    public Retention newRetention() {
        return newRetention;
    }

    /**
     * The max message bytes before the change.
     *
     * @return the size in bytes
     */
    public long oldMaxMessageBytes() {
        return oldMaxMessageBytes;
    }

    /**
     * The max message bytes after the change.
     *
     * @return the size in bytes
     */
    public long newMaxMessageBytes() {
        return newMaxMessageBytes;
    }

    /**
     * The segment bytes before the change.
     *
     * @return the size in bytes
     */
    public long oldSegmentBytes() {
        return oldSegmentBytes;
    }

    /**
     * The segment bytes after the change.
     *
     * @return the size in bytes
     */
    public long newSegmentBytes() {
        return newSegmentBytes;
    }

    /**
     * The segment files that a retention pass would remove under the new retention, measured on the
     * serving node. 0 unless the retention is cut, and 0, not measured, when {@link #isMeasured()} is
     * false.
     *
     * @return the count
     */
    public long removedFiles() {
        return removedFiles;
    }

    /**
     * The bytes of {@link #removedFiles()}. 0, not measured, when {@link #isMeasured()} is false.
     *
     * @return the size in bytes
     */
    public long removedBytes() {
        return removedBytes;
    }

    /**
     * The messages in {@link #removedFiles()}. 0, not measured, when {@link #isMeasured()} is false.
     *
     * @return the count
     */
    public long removedMessages() {
        return removedMessages;
    }

    /**
     * Whether the serving node read the topic's files. False when it does not run the topic's
     * group: then {@link #removedFiles()}, {@link #removedBytes()} and {@link #removedMessages()} are
     * 0, not measured. Always true for a preview, which the group's leader answers.
     *
     * @return true when the removed counts were measured
     */
    public boolean isMeasured() {
        return measured;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof UpdateImpact)) {
            return false;
        }

        UpdateImpact other = (UpdateImpact) o;
        return topicId == other.topicId
                && settingsVersion == other.settingsVersion
                && changed.equals(other.changed)
                && reductions.equals(other.reductions)
                && oldRetention.equals(other.oldRetention)
                && newRetention.equals(other.newRetention)
                && oldMaxMessageBytes == other.oldMaxMessageBytes
                && newMaxMessageBytes == other.newMaxMessageBytes
                && oldSegmentBytes == other.oldSegmentBytes
                && newSegmentBytes == other.newSegmentBytes
                && removedFiles == other.removedFiles
                && removedBytes == other.removedBytes
                && removedMessages == other.removedMessages
                && measured == other.measured;
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                topicId,
                settingsVersion,
                changed,
                reductions,
                oldRetention,
                newRetention,
                oldMaxMessageBytes,
                newMaxMessageBytes,
                oldSegmentBytes,
                newSegmentBytes,
                removedFiles,
                removedBytes,
                removedMessages,
                measured);
    }

    @Override
    public String toString() {
        return "UpdateImpact{topicId="
                + topicId
                + ", settingsVersion="
                + settingsVersion
                + ", changed="
                + changed
                + ", reductions="
                + reductions
                + ", retention="
                + oldRetention
                + "->"
                + newRetention
                + ", maxMessageBytes="
                + oldMaxMessageBytes
                + "->"
                + newMaxMessageBytes
                + ", segmentBytes="
                + oldSegmentBytes
                + "->"
                + newSegmentBytes
                + ", removedFiles="
                + removedFiles
                + ", removedBytes="
                + removedBytes
                + ", removedMessages="
                + removedMessages
                + ", measured="
                + measured
                + "}";
    }
}
