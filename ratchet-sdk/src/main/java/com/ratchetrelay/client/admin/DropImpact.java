package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Objects;
import java.util.Optional;

/**
 * What a topic drop removed, or would remove for {@link Topics#previewDrop(String)}. The counts are
 * measured on the serving node just before the drop.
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
            long droppedGroupBytes) {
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
     * The messages the topic held.
     *
     * @return the count
     */
    public long messageCount() {
        return messageCount;
    }

    /**
     * The size of the topic's files.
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
     * The subscriptions of the topic that had an owner: a consumer holding the active role.
     *
     * @return the count
     */
    public long activeConsumers() {
        return activeConsumers;
    }

    /**
     * The subscription cursors of the topic.
     *
     * @return the count
     */
    public long cursors() {
        return cursors;
    }

    /**
     * The open transactions with messages staged for the topic.
     *
     * @return the count
     */
    public long stagedTransactions() {
        return stagedTransactions;
    }

    /**
     * The prepared transactions that hold messages for the topic.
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
     * The size of all files of {@link #droppedGroup()} on the serving node.
     *
     * @return the size in bytes, 0 when the group stays
     */
    public long droppedGroupBytes() {
        return droppedGroupBytes;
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
                droppedGroupBytes);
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
                + "}";
    }
}
