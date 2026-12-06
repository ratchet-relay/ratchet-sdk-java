package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.AclRule;
import com.ratchetrelay.client.admin.AclTable;
import com.ratchetrelay.client.admin.Acls;
import com.ratchetrelay.client.exception.ListChangedException;
import com.ratchetrelay.client.internal.protocol.AclFrames;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.routing.Router;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * {@link Acls} over the ACL frames. A list is read one rule per request, all from one node; a pass
 * whose table version or count moves under it starts again, at most
 * {@link TopicsImpl#LIST_ATTEMPTS} times (as {@code rrc_acl_list} does), then
 * {@link ListChangedException}.
 */
final class AclsImpl implements Acls {

    private final Router router;

    AclsImpl(Router router) {
        this.router = router;
    }

    @Override
    public AclTable list() {
        return read("", "list the ACL rules");
    }

    @Override
    public AclTable list(String principal) {
        Names.principalPattern(principal);
        return read(principal, "list the ACL rules of '" + principal + "'");
    }

    @Override
    public long change(AclChange change) {
        Objects.requireNonNull(change, "change");
        Values.AclChangeReader reader = Values.aclChange();
        List<AclFrames.Row> rows = reader.rows(change);

        if (rows.isEmpty()) {
            throw new IllegalArgumentException("the ACL change has no row");
        }

        long expected = reader.expectedVersion(change);
        Router.Reply reply =
                router.call(
                        Router.Route.CLUSTER_LEADER,
                        "change the ACL table",
                        FrameType.ACL_CHANGE,
                        id -> AclFrames.encodeChange(id, expected, rows),
                        FrameType.ACL_OK);
        return AclFrames.decodeOkVersion(reply.body());
    }

    private AclTable read(String principal, String what) {
        for (int attempt = 0; attempt < TopicsImpl.LIST_ATTEMPTS; attempt++) {
            AclTable table = pass(principal, what);

            if (table != null) {
                return table;
            }
        }

        throw new ListChangedException(
                "gave up after "
                        + TopicsImpl.LIST_ATTEMPTS
                        + " attempts to "
                        + what
                        + ": the ACL table changed during each one");
    }

    /** One pass, all from one node. Null when the table moved under it. */
    private AclTable pass(String principal, String what) {
        Router.Reply first =
                router.call(
                        Router.Route.ANY,
                        what,
                        FrameType.ACL_LIST,
                        id -> AclFrames.encodeList(id, 0, principal),
                        FrameType.ACL_RULE);
        NodeAddress node = first.node();
        AclFrames.Rule r = AclFrames.Rule.decode(first.body());
        long version = r.version();
        long total = r.total();
        List<AclRule> rules = new ArrayList<>((int) Math.min(total, 1024));

        for (long i = 0; i < total; i++) {
            if (i > 0) {
                long index = i;
                r =
                        AclFrames.Rule.decode(
                                router.callNode(
                                                node,
                                                what,
                                                FrameType.ACL_LIST,
                                                id -> AclFrames.encodeList(id, index, principal),
                                                FrameType.ACL_RULE)
                                        .body());
            }

            if (r.version() != version || r.total() != total) {
                return null;
            }

            if (r.index() != i || r.actions() == 0) {
                throw TopicsImpl.protocolError(
                        node,
                        "answered rule index "
                                + i
                                + " with index "
                                + r.index()
                                + " and actions "
                                + r.actions());
            }

            rules.add(
                    Values.aclRule()
                            .create(r.principal(), r.topic(), AclBits.fromBits(r.actions())));
        }

        return Values.aclTable().create(version, Collections.unmodifiableList(rules));
    }
}
