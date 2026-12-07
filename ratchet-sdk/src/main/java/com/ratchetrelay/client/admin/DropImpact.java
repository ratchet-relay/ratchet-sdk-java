package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Objects;
import java.util.Optional;

/**
 * What a topic drop removed, or would remove for {@link Topics#previewDrop(String)}. The counts are
 * measured on the serving node just before the drop. A drop is served by the cluster leader; when it
 * does not run the topic's group, it cannot read the group's files, and {@link #measured()} is false:
 * then the topic id, partitions, ACL rules and dropped group are given, and the other counts are 0.
 */
public final class DropImpact {

    static {
        Values.registerDropImpact(DropImpact::new);
    }

    private final long topicId;
    private final int partitions;
    private final long messageCount;
    private final long bytes;
    private final long aclRules;
    private final long activeConsumers;
    private final long cursors;
    private final long stagedTransactions;
    private final long preparedTransactions;
    private final String droppedGroup;
    private final long droppedGroupBytes;
    private final boolean measured;

    private DropImpact(
            long topicId,
            int partitions,
            long messageCount,
            long bytes,
            long aclRules,
            long activeConsumers,
            long cursors,
            long stagedTransactions,
            long preparedTransactions,
            String droppedGroup,
            long droppedGroupBytes,
            boolean measured) {
        this.topicId = topicId;
        this.partitions = partitions;
        this.messageCount = messageCount;
        this.bytes = bytes;
        this.aclRules = aclRules;
        this.activeConsumers = activeConsumers;
        this.cursors = cursors;
        this.stagedTransactions = stagedTransactions;
        this.preparedTransactions = preparedTransactions;
        this.droppedGroup = droppedGroup;
        this.droppedGroupBytes = droppedGroupBytes;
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
     * The partitions of the topic.
     *
     * @return the count
     */
    public int partitions() {
        return partitions;
    }

    /**
     * The messages the topic held. 0, not measured, when {@link #measured()} is false.
     *
     * @return the count
     */
    public long messageCount() {
        return messageCount;
    }

    /**
     * The size of the topic's files. 0, not measured, when {@link #measured()} is false.
     *
     * @return the size in bytes
     */
    public long bytes() {
        return bytes;
    }

    /**
     * The ACL rules whose topic pattern is exactly the topic name. The drop removes them; rules with
     * a pattern that ends in {@code *} stay.
     *
     * @return the count
     */
    public long aclRules() {
        return aclRules;
    }

    /**
     * The subscriptions of the topic that had an owner: a consumer holding the active role. 0, not
     * measured, when {@link #measured()} is false.
     *
     * @return the count
     */
    public long activeConsumers() {
        return activeConsumers;
    }

    /**
     * The subscription cursors of the topic. 0, not measured, when {@link #measured()} is false.
     *
     * @return the count
     */
    public long cursors() {
        return cursors;
    }

    /**
     * The open transactions with messages staged for the topic. 0, not measured, when {@link
     * #measured()} is false.
     *
     * @return the count
     */
    public long stagedTransactions() {
        return stagedTransactions;
    }

    /**
     * The prepared transactions that hold messages for the topic. 0, not measured, when {@link
     * #measured()} is false.
     *
     * @return the count
     */
    public long preparedTransactions() {
        return preparedTransactions;
    }

    /**
     * The data group that goes with the topic, because the topic was its last one.
     *
     * @return the group name, or empty when the group stays
     */
    public Optional<String> droppedGroup() {
        return droppedGroup.isEmpty() ? Optional.empty() : Optional.of(droppedGroup);
    }

    /**
     * The size of all files of {@link #droppedGroup()} on the serving node. 0, not measured, when
     * {@link #measured()} is false.
     *
     * @return the size in bytes, 0 when the group stays
     */
    public long droppedGroupBytes() {
        return droppedGroupBytes;
    }

    /**
     * Whether the serving node read the counts. False when it does not run the topic's group: then
     * {@link #messageCount()}, {@link #bytes()}, {@link #activeConsumers()}, {@link #cursors()},
     * {@link #stagedTransactions()}, {@link #preparedTransactions()} and {@link
     * #droppedGroupBytes()} are 0, not measured. Always true for a preview, which the group's leader
     * answers.
     *
     * @return true when the counts were measured
     */
    public boolean measured() {
        return measured;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof DropImpact)) {
            return false;
        }

        DropImpact other = (DropImpact) o;
        return topicId == other.topicId
                && partitions == other.partitions
                && messageCount == other.messageCount
                && bytes == other.bytes
                && aclRules == other.aclRules
                && activeConsumers == other.activeConsumers
                && cursors == other.cursors
                && stagedTransactions == other.stagedTransactions
                && preparedTransactions == other.preparedTransactions
                && droppedGroupBytes == other.droppedGroupBytes
                && measured == other.measured
                && droppedGroup.equals(other.droppedGroup);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                topicId,
                partitions,
                messageCount,
                bytes,
                aclRules,
                activeConsumers,
                cursors,
                stagedTransactions,
                preparedTransactions,
                droppedGroup,
                droppedGroupBytes,
                measured);
    }

    @Override
    public String toString() {
        return "DropImpact{topicId="
                + topicId
                + ", partitions="
                + partitions
                + ", messageCount="
                + messageCount
                + ", bytes="
                + bytes
                + ", aclRules="
                + aclRules
                + ", activeConsumers="
                + activeConsumers
                + ", cursors="
                + cursors
                + ", stagedTransactions="
                + stagedTransactions
                + ", preparedTransactions="
                + preparedTransactions
                + ", droppedGroup="
                + droppedGroup
                + ", droppedGroupBytes="
                + droppedGroupBytes
                + ", measured="
                + measured
                + "}";
    }
}
