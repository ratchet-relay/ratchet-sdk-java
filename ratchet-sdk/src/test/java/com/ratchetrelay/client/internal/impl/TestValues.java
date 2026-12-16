package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.admin.AclRule;
import com.ratchetrelay.client.admin.AclTable;
import com.ratchetrelay.client.admin.DeleteImpact;
import com.ratchetrelay.client.admin.ExtensionChange;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.TopicChange;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicSetting;
import com.ratchetrelay.client.admin.UpdateImpact;
import com.ratchetrelay.client.internal.protocol.HeaderMap;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.SeekPosition;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;

/** Lets tests make value classes that have no public constructor. */
public final class TestValues {

    private TestValues() {}

    public static AclTable aclTable(long version, List<AclRule> rules) {
        return Values.aclTable().create(version, rules);
    }

    /** A topic with settings version and extension version as given, and fixed other fields. */
    public static TopicInfo topic(String name, long settingsVersion, long extensionVersion) {
        return Values.topicInfo()
                .create(
                        name,
                        3,
                        2,
                        1048576,
                        64L << 20,
                        Retention.of(Duration.ofDays(1)),
                        0,
                        false,
                        settingsVersion,
                        extensionVersion,
                        "default",
                        Collections.<String>emptyList());
    }

    /** A drop of a topic with fixed fields, its counts measured or not. */
    public static DeleteImpact deleteImpact(boolean measured) {
        return Values.deleteImpact().create(3, 2, 0, 0, 1, 0, 0, 0, 0, "orders", 0, measured);
    }

    /** A retention cut with fixed fields, its removed counts measured or not. */
    public static UpdateImpact updateImpact(boolean measured) {
        return Values.updateImpact()
                .create(
                        3,
                        5,
                        EnumSet.of(TopicSetting.RETENTION),
                        EnumSet.of(TopicSetting.RETENTION),
                        Retention.forever(),
                        Retention.of(Duration.ofHours(1)),
                        1048576,
                        1048576,
                        64L << 20,
                        64L << 20,
                        0,
                        0,
                        0,
                        measured);
    }

    public static String name(TopicChange c) {
        return Values.topicChange().name(c);
    }

    public static long expectedVersion(TopicChange c) {
        return Values.topicChange().expectedVersion(c);
    }

    public static int mask(TopicChange c) {
        return Values.topicChange().mask(c);
    }

    public static long retentionMs(TopicChange c) {
        return Values.topicChange().retentionMs(c);
    }

    public static long maxMessageBytes(TopicChange c) {
        return Values.topicChange().maxMessageBytes(c);
    }

    public static long segmentBytes(TopicChange c) {
        return Values.topicChange().segmentBytes(c);
    }

    public static long expectedVersion(ExtensionChange c) {
        return Values.extensionChange().expectedVersion(c);
    }

    public static List<String> enable(ExtensionChange c) {
        return Values.extensionChange().enable(c);
    }

    public static List<String> disable(ExtensionChange c) {
        return Values.extensionChange().disable(c);
    }

    public static IncomingMessage delivery(
            long sequence,
            Instant commitTime,
            MessageId id,
            byte[] value,
            long schemaVersion,
            boolean redelivered,
            boolean transactionStart,
            boolean transactionEnd) {
        return delivery(
                sequence,
                commitTime,
                id,
                value,
                HeaderMap.EMPTY,
                schemaVersion,
                redelivered,
                transactionStart,
                transactionEnd);
    }

    /** {@code headers} kept as given, unchecked. */
    public static IncomingMessage delivery(
            long sequence,
            Instant commitTime,
            MessageId id,
            byte[] value,
            Map<String, byte[]> headers,
            long schemaVersion,
            boolean redelivered,
            boolean transactionStart,
            boolean transactionEnd) {
        return Values.delivery()
                .create(
                        sequence,
                        commitTime,
                        id,
                        value,
                        headers,
                        schemaVersion,
                        redelivered,
                        transactionStart,
                        transactionEnd);
    }

    /** {@code ackTo} gets the sequence of each ack. */
    public static Batch batch(List<IncomingMessage> deliveries, LongConsumer ackTo) {
        return Values.batch().create(deliveries, ackTo);
    }

    /** The kind byte of the SEEK frame. */
    public static int kind(SeekPosition p) {
        return Values.seekPosition().kind(p);
    }

    /** The value field of the SEEK frame. */
    public static long value(SeekPosition p) {
        return Values.seekPosition().value(p);
    }
}
