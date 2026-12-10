package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Objects;
import java.util.Optional;

/**
 * What deleting a topic removed, or would remove for {@link Topics#previewDelete(String)}. The counts are
 * measured on the serving node just before the delete. A delete is served by the cluster leader; when it
 * does not run the topic's group, it cannot read the group's files, and {@link #isMeasured()} is false:
 * then the topic id, partitions, ACL rules and deleted group are given, and the other counts are 0.
 */
public final class DeleteImpact {

    static {
        Values.registerDeleteImpact(DeleteImpact::new);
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
    private final String deletedGroup;
    private final long deletedGroupBytes;
    private final boolean measured;

    private DeleteImpact(
            long topicId,
            int partitions,
            long messageCount,
            long bytes,
            long aclRules,
            long activeConsumers,
            long cursors,
            long stagedTransactions,
            long preparedTransactions,
            String deletedGroup,
            long deletedGroupBytes,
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
        this.deletedGroup = deletedGroup;
        this.deletedGroupBytes = deletedGroupBytes;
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
     * The messages the topic held. 0, not measured, when {@link #isMeasured()} is false.
     *
     * @return the count
     */
    public long messageCount() {
        return messageCount;
    }

    /**
     * The size of the topic's files. 0, not measured, when {@link #isMeasured()} is false.
     *
     * @return the size in bytes
     */
    public long bytes() {
        return bytes;
    }

    /**
     * The ACL rules whose topic pattern is exactly the topic name. The delete removes them; rules with
     * a pattern that ends in {@code *} stay.
     *
     * @return the count
     */
    public long aclRules() {
        return aclRules;
    }

    /**
     * The subscriptions of the topic that had an owner: a consumer holding the active role. 0, not
     * measured, when {@link #isMeasured()} is false.
     *
     * @return the count
     */
    public long activeConsumers() {
        return activeConsumers;
    }

    /**
     * The subscription cursors of the topic. 0, not measured, when {@link #isMeasured()} is false.
     *
     * @return the count
     */
    public long cursors() {
        return cursors;
    }

    /**
     * The open transactions with messages staged for the topic. 0, not measured, when {@link
     * #isMeasured()} is false.
     *
     * @return the count
     */
    public long stagedTransactions() {
        return stagedTransactions;
    }

    /**
     * The prepared transactions that hold messages for the topic. 0, not measured, when {@link
     * #isMeasured()} is false.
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
    public Optional<String> deletedGroup() {
        return deletedGroup.isEmpty() ? Optional.empty() : Optional.of(deletedGroup);
    }

    /**
     * The size of all files of {@link #deletedGroup()} on the serving node. 0, not measured, when
     * {@link #isMeasured()} is false.
     *
     * @return the size in bytes, 0 when the group stays
     */
    public long deletedGroupBytes() {
        return deletedGroupBytes;
    }

    /**
     * Whether the serving node read the counts. False when it does not run the topic's group: then
     * {@link #messageCount()}, {@link #bytes()}, {@link #activeConsumers()}, {@link #cursors()},
     * {@link #stagedTransactions()}, {@link #preparedTransactions()} and {@link
     * #deletedGroupBytes()} are 0, not measured. Always true for a preview, which the group's leader
     * answers.
     *
     * @return true when the counts were measured
     */
    public boolean isMeasured() {
        return measured;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof DeleteImpact)) {
            return false;
        }

        DeleteImpact other = (DeleteImpact) o;
        return topicId == other.topicId
                && partitions == other.partitions
                && messageCount == other.messageCount
                && bytes == other.bytes
                && aclRules == other.aclRules
                && activeConsumers == other.activeConsumers
                && cursors == other.cursors
                && stagedTransactions == other.stagedTransactions
                && preparedTransactions == other.preparedTransactions
                && deletedGroupBytes == other.deletedGroupBytes
                && measured == other.measured
                && deletedGroup.equals(other.deletedGroup);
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
                deletedGroup,
                deletedGroupBytes,
                measured);
    }

    @Override
    public String toString() {
        return "DeleteImpact{topicId="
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
                + ", deletedGroup="
                + deletedGroup
                + ", deletedGroupBytes="
                + deletedGroupBytes
                + ", measured="
                + measured
                + "}";
    }
}
