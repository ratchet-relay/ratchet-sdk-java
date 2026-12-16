package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.ServerLimits;
import com.ratchetrelay.client.TlsConfig;
import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.AclRule;
import com.ratchetrelay.client.admin.AclTable;
import com.ratchetrelay.client.admin.DeleteImpact;
import com.ratchetrelay.client.admin.ExtensionChange;
import com.ratchetrelay.client.admin.ExtensionImpact;
import com.ratchetrelay.client.admin.ExtensionReply;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.SampledMessage;
import com.ratchetrelay.client.admin.TopicChange;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicSetting;
import com.ratchetrelay.client.admin.UpdateImpact;
import com.ratchetrelay.client.cluster.ClusterHealth;
import com.ratchetrelay.client.cluster.ClusterSettings;
import com.ratchetrelay.client.cluster.DataGroupInfo;
import com.ratchetrelay.client.cluster.HealthReason;
import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.cluster.NodeHealth;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.cluster.SettingResult;
import com.ratchetrelay.client.extension.protobuf.ProtobufSchema;
import com.ratchetrelay.client.extension.protobuf.SchemaState;
import com.ratchetrelay.client.extension.protobuf.SchemaVersion;
import com.ratchetrelay.client.internal.protocol.AclFrames;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.SeekPosition;
import com.ratchetrelay.client.messaging.TransactionId;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;
import javax.net.ssl.SSLContext;

/**
 * Makes the public value classes, whose constructors are not public, and reads the parts of public
 * classes that are not public. Each public class registers its factory or reader here in its static
 * initializer (the bridge pattern of the JDK's own internals), so the public API gets no constructor.
 * A factory can be registered only once.
 */
public final class Values {

    /** Makes a {@link ServerLimits}. */
    @FunctionalInterface
    public interface ServerLimitsFactory {
        ServerLimits create(
                long maxMessageBytes,
                long maxFrameBytes,
                long transactionMaxBytes,
                long transactionMaxMessages,
                Duration transactionTimeout);
    }

    /** Makes a {@link TopicInfo}. */
    @FunctionalInterface
    public interface TopicInfoFactory {
        TopicInfo create(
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
                List<String> extensions);
    }

    /** Makes a {@link DeleteImpact}. */
    @FunctionalInterface
    public interface DeleteImpactFactory {
        DeleteImpact create(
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
                boolean measured);
    }

    /** Makes an {@link AclRule}. */
    @FunctionalInterface
    public interface AclRuleFactory {
        AclRule create(String principalPattern, String topicPattern, Set<AclAction> actions);
    }

    /** Makes an {@link AclTable}. */
    @FunctionalInterface
    public interface AclTableFactory {
        AclTable create(long version, List<AclRule> rules);
    }

    /** Reads what an {@link AclChange} sends. */
    public interface AclChangeReader {
        long expectedVersion(AclChange change);

        List<AclFrames.Row> rows(AclChange change);
    }

    /** Reads what a {@link TopicChange} sends. */
    public interface TopicChangeReader {
        String name(TopicChange change);

        long expectedVersion(TopicChange change);

        /** The {@code TopicAlter} mask bits. */
        int mask(TopicChange change);

        /** 0 for ever. */
        long retentionMs(TopicChange change);

        long maxMessageBytes(TopicChange change);

        long segmentBytes(TopicChange change);
    }

    /** Makes an {@link UpdateImpact}. */
    @FunctionalInterface
    public interface UpdateImpactFactory {
        UpdateImpact create(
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
                boolean measured);
    }

    /** Reads what an {@link ExtensionChange} sends. */
    public interface ExtensionChangeReader {
        String name(ExtensionChange change);

        long expectedVersion(ExtensionChange change);

        List<String> enable(ExtensionChange change);

        List<String> disable(ExtensionChange change);
    }

    /** Makes an {@link ExtensionImpact}. */
    @FunctionalInterface
    public interface ExtensionImpactFactory {
        ExtensionImpact create(
                long topicId, long extensionVersion, long added, long removed, long enabledCount);
    }

    /** Makes a {@link SampledMessage}. */
    @FunctionalInterface
    public interface SampledMessageFactory {
        /** {@code value} null when it was left out. */
        SampledMessage create(
                long sequence,
                Instant commitTime,
                MessageId messageId,
                byte[] value,
                Map<String, byte[]> headers,
                long valueSize,
                long schemaVersion);
    }

    /** Makes an {@link ExtensionReply}. */
    @FunctionalInterface
    public interface ExtensionReplyFactory {
        ExtensionReply create(long code, String text, byte[] body);
    }

    /** Makes a {@link SchemaVersion}. */
    @FunctionalInterface
    public interface SchemaVersionFactory {
        SchemaVersion create(long version, SchemaState state);
    }

    /** Makes a {@link ProtobufSchema}. */
    @FunctionalInterface
    public interface ProtobufSchemaFactory {
        /** {@code files} unmodifiable, in order. */
        ProtobufSchema create(
                long version, SchemaState state, String rootMessage, Map<String, String> files);
    }

    /** Makes a {@link IncomingMessage}. */
    @FunctionalInterface
    public interface DeliveryFactory {
        /** {@code value} and {@code headers} kept as given. */
        IncomingMessage create(
                long sequence,
                Instant commitTime,
                MessageId messageId,
                byte[] value,
                Map<String, byte[]> headers,
                long schemaVersion,
                boolean redelivered,
                boolean transactionStart,
                boolean transactionEnd);
    }

    /** Makes a {@link Batch}. */
    @FunctionalInterface
    public interface BatchFactory {
        /**
         * {@code deliveries} unmodifiable, not empty; {@code ackTo} gets the sequence to ack: the
         * last one on {@link Batch#ack()}, the given one on {@link Batch#ackTo(long)}.
         */
        Batch create(List<IncomingMessage> deliveries, LongConsumer ackTo);
    }

    /** Reads a {@link SeekPosition}: the kind and value of the {@code SEEK} frame. */
    public interface SeekPositionReader {
        int kind(SeekPosition position);

        long value(SeekPosition position);
    }

    /** Makes a {@link NodeHealth}. */
    @FunctionalInterface
    public interface NodeHealthFactory {
        /** {@code reasons} unmodifiable. */
        NodeHealth create(HealthState state, Set<HealthReason> reasons, long unknownReasonBits);
    }

    /** Makes a {@link NodeInfo}. */
    @FunctionalInterface
    public interface NodeInfoFactory {
        /** {@code healthReportAge} null for no report. */
        NodeInfo create(
                int id,
                NodeAddress address,
                boolean voting,
                boolean readOnly,
                boolean answeringNode,
                NodeHealth health,
                Duration healthReportAge);
    }

    /** Makes a {@link DataGroupInfo}. */
    @FunctionalInterface
    public interface DataGroupInfoFactory {
        /**
         * {@code leader} and {@code zoneFilter} null for none; lists unmodifiable;
         * {@code membersNotOpen} holds elements of {@code members}.
         */
        DataGroupInfo create(
                String name,
                NodeInfo leader,
                List<NodeInfo> members,
                List<NodeInfo> membersNotOpen,
                long topicCount,
                long txlogBytes,
                String zoneFilter,
                List<String> tagFilters,
                boolean clusterGroup,
                boolean defaultGroup,
                boolean degraded,
                boolean hosted,
                boolean leaderTransferRunning);
    }

    /** Reads the {@link SSLContext} of a {@link TlsConfig}, for classes outside its package. */
    @FunctionalInterface
    public interface TlsConfigReader {
        SSLContext sslContext(TlsConfig tls);
    }

    /** Makes a {@link ClusterSettings}. */
    @FunctionalInterface
    public interface ClusterSettingsFactory {
        ClusterSettings create(
                long maxFrameBytes, int maxInflightAppends, int minVoters, int maxGroups);
    }

    /** Makes a {@link SettingResult}. */
    @FunctionalInterface
    public interface SettingResultFactory {
        SettingResult create(boolean restartRequired);
    }

    /** Makes a {@link ClusterHealth}. */
    @FunctionalInterface
    public interface ClusterHealthFactory {
        /** {@code nodes} unmodifiable. */
        ClusterHealth create(HealthState worstState, List<NodeInfo> nodes);
    }

    /** Makes a {@link TransactionId} from its 12 wire bytes and reads them back. */
    public interface TransactionIdCodec {
        /** Copies the array; throws {@link IllegalArgumentException} for an id that is not valid. */
        TransactionId fromWire(byte[] id);

        /** A copy of the 12 bytes. */
        byte[] toWire(TransactionId id);
    }

    /** One registered factory, filled by the static initializer of its owner. */
    private static final class Slot<T> {
        private final Class<?> owner;
        private final AtomicReference<T> value = new AtomicReference<>();

        Slot(Class<?> owner) {
            this.owner = owner;
        }

        void register(T factory) {
            if (!value.compareAndSet(null, factory)) {
                throw new IllegalStateException(
                        owner.getSimpleName() + " factory is already registered");
            }
        }

        T get() {
            T v = value.get();

            if (v == null) {
                initialize(owner);
                v = value.get();

                if (v == null) {
                    throw new IllegalStateException(
                            owner.getName() + " did not register its factory");
                }
            }

            return v;
        }
    }

    private static final Slot<ServerLimitsFactory> SERVER_LIMITS = new Slot<>(ServerLimits.class);
    private static final Slot<TopicInfoFactory> TOPIC_INFO = new Slot<>(TopicInfo.class);
    private static final Slot<DeleteImpactFactory> DELETE_IMPACT = new Slot<>(DeleteImpact.class);
    private static final Slot<AclRuleFactory> ACL_RULE = new Slot<>(AclRule.class);
    private static final Slot<AclTableFactory> ACL_TABLE = new Slot<>(AclTable.class);
    private static final Slot<AclChangeReader> ACL_CHANGE = new Slot<>(AclChange.class);
    private static final Slot<TransactionIdCodec> TRANSACTION_ID = new Slot<>(TransactionId.class);
    private static final Slot<TopicChangeReader> TOPIC_CHANGE = new Slot<>(TopicChange.class);
    private static final Slot<UpdateImpactFactory> UPDATE_IMPACT = new Slot<>(UpdateImpact.class);
    private static final Slot<ExtensionChangeReader> EXTENSION_CHANGE =
            new Slot<>(ExtensionChange.class);
    private static final Slot<ExtensionImpactFactory> EXTENSION_IMPACT =
            new Slot<>(ExtensionImpact.class);
    private static final Slot<SampledMessageFactory> SAMPLED_MESSAGE =
            new Slot<>(SampledMessage.class);
    private static final Slot<ExtensionReplyFactory> EXTENSION_REPLY =
            new Slot<>(ExtensionReply.class);
    private static final Slot<SchemaVersionFactory> SCHEMA_VERSION =
            new Slot<>(SchemaVersion.class);
    private static final Slot<ProtobufSchemaFactory> PROTOBUF_SCHEMA =
            new Slot<>(ProtobufSchema.class);

    private static final Slot<DeliveryFactory> DELIVERY = new Slot<>(IncomingMessage.class);
    private static final Slot<BatchFactory> BATCH = new Slot<>(Batch.class);
    private static final Slot<SeekPositionReader> SEEK_POSITION = new Slot<>(SeekPosition.class);

    private static final Slot<NodeHealthFactory> NODE_HEALTH = new Slot<>(NodeHealth.class);
    private static final Slot<NodeInfoFactory> NODE_INFO = new Slot<>(NodeInfo.class);
    private static final Slot<DataGroupInfoFactory> DATA_GROUP_INFO =
            new Slot<>(DataGroupInfo.class);
    private static final Slot<ClusterSettingsFactory> CLUSTER_SETTINGS =
            new Slot<>(ClusterSettings.class);
    private static final Slot<ClusterHealthFactory> CLUSTER_HEALTH =
            new Slot<>(ClusterHealth.class);
    private static final Slot<SettingResultFactory> SETTING_RESULT =
            new Slot<>(SettingResult.class);
    private static final Slot<TlsConfigReader> TLS_CONFIG = new Slot<>(TlsConfig.class);

    private Values() {}

    /**
     * Called by {@link ServerLimits} when its class is initialized.
     *
     * @param factory the factory
     * @throws IllegalStateException on a second call
     */
    public static void registerServerLimits(ServerLimitsFactory factory) {
        SERVER_LIMITS.register(factory);
    }

    /** Called by {@link TopicInfo} when its class is initialized. */
    public static void registerTopicInfo(TopicInfoFactory factory) {
        TOPIC_INFO.register(factory);
    }

    /** Called by {@link DeleteImpact} when its class is initialized. */
    public static void registerDeleteImpact(DeleteImpactFactory factory) {
        DELETE_IMPACT.register(factory);
    }

    /** Called by {@link AclRule} when its class is initialized. */
    public static void registerAclRule(AclRuleFactory factory) {
        ACL_RULE.register(factory);
    }

    /** Called by {@link AclTable} when its class is initialized. */
    public static void registerAclTable(AclTableFactory factory) {
        ACL_TABLE.register(factory);
    }

    /** Called by {@link AclChange} when its class is initialized. */
    public static void registerAclChange(AclChangeReader reader) {
        ACL_CHANGE.register(reader);
    }

    /** Called by {@link TransactionId} when its class is initialized. */
    public static void registerTransactionId(TransactionIdCodec codec) {
        TRANSACTION_ID.register(codec);
    }

    /** Called by {@link TopicChange} when its class is initialized. */
    public static void registerTopicChange(TopicChangeReader reader) {
        TOPIC_CHANGE.register(reader);
    }

    /** Called by {@link UpdateImpact} when its class is initialized. */
    public static void registerUpdateImpact(UpdateImpactFactory factory) {
        UPDATE_IMPACT.register(factory);
    }

    /** Called by {@link ExtensionChange} when its class is initialized. */
    public static void registerExtensionChange(ExtensionChangeReader reader) {
        EXTENSION_CHANGE.register(reader);
    }

    /** Called by {@link ExtensionImpact} when its class is initialized. */
    public static void registerExtensionImpact(ExtensionImpactFactory factory) {
        EXTENSION_IMPACT.register(factory);
    }

    /** Called by {@link SampledMessage} when its class is initialized. */
    public static void registerSampledMessage(SampledMessageFactory factory) {
        SAMPLED_MESSAGE.register(factory);
    }

    /** Called by {@link ExtensionReply} when its class is initialized. */
    public static void registerExtensionReply(ExtensionReplyFactory factory) {
        EXTENSION_REPLY.register(factory);
    }

    /** Called by {@link SchemaVersion} when its class is initialized. */
    public static void registerSchemaVersion(SchemaVersionFactory factory) {
        SCHEMA_VERSION.register(factory);
    }

    /** Called by {@link ProtobufSchema} when its class is initialized. */
    public static void registerProtobufSchema(ProtobufSchemaFactory factory) {
        PROTOBUF_SCHEMA.register(factory);
    }

    /** Called by {@link IncomingMessage} when its class is initialized. */
    public static void registerDelivery(DeliveryFactory factory) {
        DELIVERY.register(factory);
    }

    /** Called by {@link Batch} when its class is initialized. */
    public static void registerBatch(BatchFactory factory) {
        BATCH.register(factory);
    }

    /** Called by {@link SeekPosition} when its class is initialized. */
    public static void registerSeekPosition(SeekPositionReader reader) {
        SEEK_POSITION.register(reader);
    }

    /** Called by {@link NodeHealth} when its class is initialized. */
    public static void registerNodeHealth(NodeHealthFactory factory) {
        NODE_HEALTH.register(factory);
    }

    /** Called by {@link NodeInfo} when its class is initialized. */
    public static void registerNodeInfo(NodeInfoFactory factory) {
        NODE_INFO.register(factory);
    }

    /** Called by {@link DataGroupInfo} when its class is initialized. */
    public static void registerDataGroupInfo(DataGroupInfoFactory factory) {
        DATA_GROUP_INFO.register(factory);
    }

    /** Called by {@link ClusterSettings} when its class is initialized. */
    public static void registerClusterSettings(ClusterSettingsFactory factory) {
        CLUSTER_SETTINGS.register(factory);
    }

    /** Called by {@link TlsConfig} when its class is initialized. */
    public static void registerTlsConfig(TlsConfigReader reader) {
        TLS_CONFIG.register(reader);
    }

    /** Called by {@link ClusterHealth} when its class is initialized. */
    public static void registerClusterHealth(ClusterHealthFactory factory) {
        CLUSTER_HEALTH.register(factory);
    }

    /** Called by {@link SettingResult} when its class is initialized. */
    public static void registerSettingResult(SettingResultFactory factory) {
        SETTING_RESULT.register(factory);
    }

    /**
     * The limits of a server hello.
     *
     * @param hello the hello
     * @return the limits
     */
    public static ServerLimits serverLimits(ServerHello hello) {
        return SERVER_LIMITS
                .get()
                .create(
                        hello.maxMessageBytes(),
                        hello.maxFrameBytes(),
                        hello.transactionMaxBytes(),
                        hello.transactionMaxMessages(),
                        Duration.ofMillis(hello.transactionTimeoutMillis()));
    }

    static TopicInfoFactory topicInfo() {
        return TOPIC_INFO.get();
    }

    static DeleteImpactFactory deleteImpact() {
        return DELETE_IMPACT.get();
    }

    static AclRuleFactory aclRule() {
        return ACL_RULE.get();
    }

    static AclTableFactory aclTable() {
        return ACL_TABLE.get();
    }

    static AclChangeReader aclChange() {
        return ACL_CHANGE.get();
    }

    static TransactionIdCodec transactionId() {
        return TRANSACTION_ID.get();
    }

    static TopicChangeReader topicChange() {
        return TOPIC_CHANGE.get();
    }

    static UpdateImpactFactory updateImpact() {
        return UPDATE_IMPACT.get();
    }

    static ExtensionChangeReader extensionChange() {
        return EXTENSION_CHANGE.get();
    }

    static ExtensionImpactFactory extensionImpact() {
        return EXTENSION_IMPACT.get();
    }

    static SampledMessageFactory sampledMessage() {
        return SAMPLED_MESSAGE.get();
    }

    static ExtensionReplyFactory extensionReply() {
        return EXTENSION_REPLY.get();
    }

    static SchemaVersionFactory schemaVersion() {
        return SCHEMA_VERSION.get();
    }

    static ProtobufSchemaFactory protobufSchema() {
        return PROTOBUF_SCHEMA.get();
    }

    static DeliveryFactory delivery() {
        return DELIVERY.get();
    }

    static BatchFactory batch() {
        return BATCH.get();
    }

    static NodeHealthFactory nodeHealth() {
        return NODE_HEALTH.get();
    }

    static NodeInfoFactory nodeInfo() {
        return NODE_INFO.get();
    }

    static DataGroupInfoFactory dataGroupInfo() {
        return DATA_GROUP_INFO.get();
    }

    static ClusterSettingsFactory clusterSettings() {
        return CLUSTER_SETTINGS.get();
    }

    static TlsConfigReader tlsConfig() {
        return TLS_CONFIG.get();
    }

    static ClusterHealthFactory clusterHealth() {
        return CLUSTER_HEALTH.get();
    }

    static SettingResultFactory settingResult() {
        return SETTING_RESULT.get();
    }

    static SeekPositionReader seekPosition() {
        return SEEK_POSITION.get();
    }

    private static void initialize(Class<?> c) {
        try {
            Class.forName(c.getName(), true, c.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
