package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.ServerLimits;
import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.AclRule;
import com.ratchetrelay.client.admin.AclTable;
import com.ratchetrelay.client.admin.DropImpact;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.internal.protocol.AclFrames;
import com.ratchetrelay.client.messaging.TransactionId;
import com.ratchetrelay.client.internal.protocol.ServerHello;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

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
        ServerLimits create(long maxMessageBytes, long maxFrameBytes, long transactionMaxBytes,
                            long transactionMaxMessages, Duration transactionTimeout);
    }

    /** Makes a {@link TopicInfo}. */
    @FunctionalInterface
    public interface TopicInfoFactory {
        TopicInfo create(String name, long id, int partitions, long maxMessageBytes, long segmentBytes,
                         Retention retention, long messageCount, boolean encrypted, long settingsVersion,
                         long extensionVersion, List<String> extensions);
    }

    /** Makes a {@link DropImpact}. */
    @FunctionalInterface
    public interface DropImpactFactory {
        DropImpact create(long topicId, int partitions, long messageCount, long bytes, long aclRules,
                          long activeConsumers, long cursors, long stagedTransactions, long preparedTransactions,
                          String droppedGroup, long droppedGroupBytes);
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
                throw new IllegalStateException(owner.getSimpleName() + " factory is already registered");
            }
        }

        T get() {
            T v = value.get();
            if (v == null) {
                initialize(owner);
                v = value.get();
                if (v == null) {
                    throw new IllegalStateException(owner.getName() + " did not register its factory");
                }
            }
            return v;
        }
    }

    private static final Slot<ServerLimitsFactory> SERVER_LIMITS = new Slot<>(ServerLimits.class);
    private static final Slot<TopicInfoFactory> TOPIC_INFO = new Slot<>(TopicInfo.class);
    private static final Slot<DropImpactFactory> DROP_IMPACT = new Slot<>(DropImpact.class);
    private static final Slot<AclRuleFactory> ACL_RULE = new Slot<>(AclRule.class);
    private static final Slot<AclTableFactory> ACL_TABLE = new Slot<>(AclTable.class);
    private static final Slot<AclChangeReader> ACL_CHANGE = new Slot<>(AclChange.class);
    private static final Slot<TransactionIdCodec> TRANSACTION_ID = new Slot<>(TransactionId.class);

    private Values() {
    }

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

    /** Called by {@link DropImpact} when its class is initialized. */
    public static void registerDropImpact(DropImpactFactory factory) {
        DROP_IMPACT.register(factory);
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

    /**
     * The limits of a server hello.
     *
     * @param hello the hello
     * @return the limits
     */
    public static ServerLimits serverLimits(ServerHello hello) {
        return SERVER_LIMITS.get().create(hello.maxMessageBytes(), hello.maxFrameBytes(), hello.transactionMaxBytes(),
            hello.transactionMaxMessages(), Duration.ofMillis(hello.transactionTimeoutMillis()));
    }

    static TopicInfoFactory topicInfo() {
        return TOPIC_INFO.get();
    }

    static DropImpactFactory dropImpact() {
        return DROP_IMPACT.get();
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

    private static void initialize(Class<?> c) {
        try {
            Class.forName(c.getName(), true, c.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
