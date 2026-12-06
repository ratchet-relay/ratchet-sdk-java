package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.AclBits;
import com.ratchetrelay.client.internal.impl.Values;
import com.ratchetrelay.client.internal.protocol.AclFrames;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.Protocol;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * A change of the ACL table: up to 64 rows, applied all or none by {@link Acls#change(AclChange)}.
 * Built from a snapshot of the table; the server refuses it once the table has changed since. The
 * SDK never splits a change. Immutable: each method returns a new change.
 *
 * <pre>{@code
 * AclChange change = AclChange.from(admin.acls().list())
 *     .grant("spiffe://example.org/app/orders", "orders.*", AclAction.PUBLISH, AclAction.CONSUME)
 *     .revoke("spiffe://example.org/app/old", "orders.*", AclAction.PUBLISH);
 * long version = admin.acls().change(change);
 * }</pre>
 */
public final class AclChange {

    static {
        Values.registerAclChange(
                new Values.AclChangeReader() {
                    @Override
                    public long expectedVersion(AclChange change) {
                        return change.expectedVersion;
                    }

                    @Override
                    public List<AclFrames.Row> rows(AclChange change) {
                        return change.rows;
                    }
                });
    }

    private final long expectedVersion;
    private final List<AclFrames.Row> rows;

    private AclChange(long expectedVersion, List<AclFrames.Row> rows) {
        this.expectedVersion = expectedVersion;
        this.rows = rows;
    }

    /**
     * Starts an empty change based on a snapshot of the table.
     *
     * @param table the table as read with {@link Acls#list()} or {@link Acls#list(String)}
     * @return a change with no row
     */
    public static AclChange from(AclTable table) {
        Objects.requireNonNull(table, "table");
        return new AclChange(table.version(), Collections.emptyList());
    }

    /**
     * Adds actions to the rule with these exact patterns, or adds the rule.
     *
     * @param principal a principal pattern: a SPIFFE ID, or a prefix that ends in {@code *}
     * @param topic     a topic pattern: a topic name, or a prefix that ends in {@code *}
     * @param actions   one or more actions
     * @return a new change with the row added
     * @throws IllegalArgumentException when a pattern breaks the rules or no action is given
     * @throws IllegalStateException    when the change already has 64 rows
     */
    public AclChange grant(String principal, String topic, AclAction... actions) {
        return with(Protocol.ACL_OP_ADD, principal, topic, actions);
    }

    /**
     * Removes actions from the rule with these exact patterns; the rule goes when it has no action
     * left. The server refuses the change with {@code NOT_FOUND} when no such rule exists.
     *
     * @param principal the principal pattern of the rule
     * @param topic     the topic pattern of the rule
     * @param actions   one or more actions
     * @return a new change with the row added
     * @throws IllegalArgumentException when a pattern breaks the rules or no action is given
     * @throws IllegalStateException    when the change already has 64 rows
     */
    public AclChange revoke(String principal, String topic, AclAction... actions) {
        return with(Protocol.ACL_OP_REMOVE, principal, topic, actions);
    }

    /**
     * Removes every rule whose principal pattern is exactly this text. The server refuses the change
     * with {@code NOT_FOUND} when there is none.
     *
     * @param principal the principal pattern
     * @return a new change with the row added
     * @throws IllegalArgumentException when the pattern breaks the rules
     * @throws IllegalStateException    when the change already has 64 rows
     */
    public AclChange removePrincipal(String principal) {
        Names.principalPattern(principal);
        return append(new AclFrames.Row(Protocol.ACL_OP_REMOVE_PRINCIPAL, 0, principal, ""));
    }

    private AclChange with(int op, String principal, String topic, AclAction... actions) {
        Names.principalPattern(principal);
        Names.topicPattern(topic);
        Objects.requireNonNull(actions, "actions");

        if (actions.length == 0) {
            throw new IllegalArgumentException("name at least one action");
        }

        EnumSet<AclAction> set = EnumSet.noneOf(AclAction.class);

        for (AclAction a : actions) {
            set.add(Objects.requireNonNull(a, "action"));
        }

        return append(new AclFrames.Row(op, AclBits.toBits(set), principal, topic));
    }

    private AclChange append(AclFrames.Row row) {
        if (rows.size() == Protocol.ACL_BATCH_MAX) {
            throw new IllegalStateException(
                    "an ACL change holds at most "
                            + Protocol.ACL_BATCH_MAX
                            + " rows, applied all or none; the SDK does not split it: apply this change and build another");
        }

        List<AclFrames.Row> next = new ArrayList<>(rows.size() + 1);
        next.addAll(rows);
        next.add(row);
        return new AclChange(expectedVersion, Collections.unmodifiableList(next));
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("AclChange{from version ").append(expectedVersion);

        for (AclFrames.Row r : rows) {
            sb.append(", ");

            switch (r.op()) {
                case Protocol.ACL_OP_ADD:
                    sb.append("grant ");
                    break;
                case Protocol.ACL_OP_REMOVE:
                    sb.append("revoke ");
                    break;
                default:
                    sb.append("remove principal ").append(r.principal());
                    continue;
            }

            sb.append(r.principal())
                    .append(' ')
                    .append(AclBits.fromBits(r.actions()))
                    .append(' ')
                    .append(r.topic());
        }

        return sb.append('}').toString();
    }
}
