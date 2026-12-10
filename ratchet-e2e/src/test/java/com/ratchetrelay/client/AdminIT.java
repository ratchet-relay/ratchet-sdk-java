package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.AclRule;
import com.ratchetrelay.client.admin.AclTable;
import com.ratchetrelay.client.admin.Acls;
import com.ratchetrelay.client.admin.DeleteImpact;
import com.ratchetrelay.client.admin.Encryption;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.admin.Topics;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.StaleVersionException;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Slice 2 end to end: topics and ACL rules against a real {@code rrd}. The client is the bootstrap
 * admin; no test grants full admin ({@code admin} on {@code *}), which would end the bootstrap. A
 * second trusted client ({@link LocalRrd#PEER_ID}) checks what a client without full admin sees.
 */
@RequiresRrd
@Timeout(60)
class AdminIT {

    private static final String OTHER = "spiffe://example.org/sdk/other";
    private static final String THIRD = "spiffe://example.org/sdk/third";

    private static LocalRrd rrd;
    private static RatchetClient client;

    @BeforeAll
    static void start() throws Exception {
        rrd = LocalRrd.start();
        client =
                RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build();
    }

    @AfterAll
    static void stop() throws Exception {
        if (client != null) {
            client.close();
        }

        if (rrd != null) {
            rrd.close();
        }
    }

    private static List<String> names(List<TopicInfo> topics) {
        List<String> out = new ArrayList<>();

        for (TopicInfo t : topics) {
            out.add(t.name());
        }

        return out;
    }

    @Test
    void createGetListAndDrop() {
        Topics topics = client.admin().topics();
        TopicInfo t =
                topics.create(
                        "sdk-it.orders",
                        TopicOptions.builder()
                                .partitions(2)
                                .retention(Retention.of(Duration.ofDays(1)))
                                .encryption(Encryption.OFF)
                                .build());
        assertEquals("sdk-it.orders", t.name());
        assertTrue(t.id() > 0);
        assertEquals(2, t.partitions());
        assertEquals(Retention.of(Duration.ofDays(1)), t.retention());
        assertFalse(t.isEncrypted());
        assertEquals(0L, t.messageCount());
        assertEquals(1L, t.settingsVersion());
        assertEquals("default", t.group());
        assertTrue(t.maxMessageBytes() > 0 && t.segmentBytes() > 0, t.toString());

        assertEquals(Optional.of(t), topics.get("sdk-it.orders"));
        TopicInfo forever =
                topics.create(
                        "sdk-it.audit",
                        TopicOptions.builder().retention(Retention.forever()).build());
        assertTrue(forever.retention().isForever());
        TopicInfo defaults = topics.create("sdk-it-other", TopicOptions.defaults());
        assertFalse(defaults.retention().isServerDefault());

        List<String> prefixed = names(topics.list("sdk-it.*"));
        assertEquals(List.of("sdk-it.orders", "sdk-it.audit"), prefixed);
        assertTrue(
                names(topics.list())
                        .containsAll(List.of("sdk-it.orders", "sdk-it.audit", "sdk-it-other")));
        assertEquals(List.of("sdk-it-other"), names(topics.list("sdk-it-other")));

        ServerException exists =
                assertThrows(
                        ServerException.class,
                        () -> topics.create("sdk-it.orders", TopicOptions.defaults()));
        assertEquals(ErrorCode.TOPIC_EXISTS, exists.errorCode());

        DeleteImpact preview = topics.previewDelete("sdk-it.orders");
        assertEquals(t.id(), preview.topicId());
        assertEquals(2, preview.partitions());
        assertTrue(preview.isMeasured(), "one node runs every group");
        assertTrue(topics.get("sdk-it.orders").isPresent(), "a preview changes nothing");

        DeleteImpact dropped = topics.delete("sdk-it.orders");
        assertEquals(t.id(), dropped.topicId());
        assertTrue(dropped.isMeasured(), "one node runs every group");
        assertFalse(dropped.deletedGroup().isPresent());
        assertFalse(topics.get("sdk-it.orders").isPresent());
        ServerException gone =
                assertThrows(ServerException.class, () -> topics.delete("sdk-it.orders"));
        assertEquals(ErrorCode.UNKNOWN_TOPIC, gone.errorCode());

        topics.delete("sdk-it.audit");
        topics.delete("sdk-it-other");
    }

    @Test
    void aNewGroupGoesWithItsLastTopic() {
        Topics topics = client.admin().topics();
        TopicInfo made =
                topics.create(
                        "sdk-it-grouped", TopicOptions.builder().newGroup("sdk-it-group").build());
        assertEquals("sdk-it-group", made.group());
        TopicInfo joined =
                topics.create(
                        "sdk-it-grouped2", TopicOptions.builder().group("sdk-it-group").build());
        assertEquals("sdk-it-group", joined.group());
        assertEquals(
                List.of("sdk-it-group", "sdk-it-group"),
                List.of(
                        topics.get("sdk-it-grouped").orElseThrow().group(),
                        topics.list("sdk-it-grouped2").get(0).group()));
        assertFalse(topics.delete("sdk-it-grouped2").deletedGroup().isPresent());

        DeleteImpact preview = topics.previewDelete("sdk-it-grouped");
        assertEquals(Optional.of("sdk-it-group"), preview.deletedGroup());
        DeleteImpact dropped = topics.delete("sdk-it-grouped");
        assertEquals(Optional.of("sdk-it-group"), dropped.deletedGroup());
        assertTrue(dropped.isMeasured(), "one node runs every group");
    }

    @Test
    void aclRules() {
        AclTable before = client.admin().acls().list();
        long version =
                client.admin()
                        .acls()
                        .change(
                                AclChange.from(before)
                                        .grant(
                                                LocalRrd.CLIENT_ID,
                                                "sdk-it-acl.*",
                                                AclAction.PUBLISH,
                                                AclAction.CONSUME)
                                        .grant(OTHER, "sdk-it-acl.a", AclAction.CONSUME)
                                        .grant(OTHER, "sdk-it-acl.b", AclAction.MONITOR));
        assertTrue(version > before.version());

        AclTable all = client.admin().acls().list();
        assertEquals(version, all.version());
        assertEquals(before.rules().size() + 3, all.rules().size());

        AclTable other = client.admin().acls().list(OTHER);
        assertEquals(version, other.version());
        assertEquals(2, other.rules().size());
        AclRule a = other.rules().get(0);
        assertEquals(OTHER, a.principalPattern());
        assertEquals("sdk-it-acl.a", a.topicPattern());
        assertEquals(EnumSet.of(AclAction.CONSUME), a.actions());

        // A change built from the old snapshot is refused.
        AclChange stale = AclChange.from(before).grant(OTHER, "x", AclAction.CONSUME);
        assertThrows(StaleVersionException.class, () -> client.admin().acls().change(stale));

        // Revoke one action, then remove the principal.
        long v2 =
                client.admin()
                        .acls()
                        .change(
                                AclChange.from(all)
                                        .revoke(
                                                LocalRrd.CLIENT_ID,
                                                "sdk-it-acl.*",
                                                AclAction.CONSUME));
        AclTable mine = client.admin().acls().list(LocalRrd.CLIENT_ID);
        assertEquals(EnumSet.of(AclAction.PUBLISH), mine.rules().get(0).actions());
        long v3 = client.admin().acls().change(AclChange.from(mine).removePrincipal(OTHER));
        assertTrue(v3 > v2);
        assertTrue(client.admin().acls().list(OTHER).rules().isEmpty());

        ServerException none =
                assertThrows(
                        ServerException.class,
                        () ->
                                client.admin()
                                        .acls()
                                        .change(
                                                AclChange.from(client.admin().acls().list())
                                                        .revoke(
                                                                OTHER,
                                                                "sdk-it-acl.a",
                                                                AclAction.CONSUME)));
        assertEquals(ErrorCode.NOT_FOUND, none.errorCode());

        client.admin()
                .acls()
                .change(
                        AclChange.from(client.admin().acls().list())
                                .removePrincipal(LocalRrd.CLIENT_ID));
    }

    @Test
    void aClientWithoutFullAdminSeesItsOwnRulesAndThoseItAdministers() {
        Acls acls = client.admin().acls();
        acls.change(
                AclChange.from(acls.list())
                        .grant(LocalRrd.PEER_ID, "sdk-it-scope.a", AclAction.CONSUME)
                        .grant(THIRD, "sdk-it-scope.x.y", AclAction.CONSUME)
                        .grant(THIRD, "sdk-it-scope.z", AclAction.PUBLISH)
                        .grant(THIRD, "sdk-it-scope2.q", AclAction.CONSUME)
                        .grant(THIRD, "sdk-it-scope*", AclAction.CONSUME)
                        .grant(THIRD, "*", AclAction.MONITOR));

        try (RatchetClient peer =
                RatchetClient.builder().node(rrd.address().toString()).tls(rrd.peerTls()).build()) {
            Acls peerAcls = peer.admin().acls();

            // No admin anywhere: only the rule whose principal pattern matches the peer.
            AclTable own = peerAcls.list();
            assertEquals(
                    List.of(rule(LocalRrd.PEER_ID, "sdk-it-scope.a", AclAction.CONSUME)),
                    rules(own));
            assertEquals(acls.list().version(), own.version());
            assertTrue(peerAcls.list(THIRD).rules().isEmpty());
            ServerException denied =
                    assertThrows(
                            ServerException.class,
                            () ->
                                    peerAcls.change(
                                            AclChange.from(own)
                                                    .grant(
                                                            LocalRrd.PEER_ID,
                                                            "x",
                                                            AclAction.CONSUME)));
            assertEquals(ErrorCode.DENIED, denied.errorCode());

            // Admin on sdk-it-scope.*: also the rules of others inside that pattern, in table
            // order.
            long version =
                    acls.change(
                            AclChange.from(acls.list())
                                    .grant(LocalRrd.PEER_ID, "sdk-it-scope.*", AclAction.ADMIN));
            AclTable scoped = peerAcls.list();
            assertEquals(version, scoped.version());
            assertEquals(
                    List.of(
                            rule(LocalRrd.PEER_ID, "sdk-it-scope.a", AclAction.CONSUME),
                            rule(THIRD, "sdk-it-scope.x.y", AclAction.CONSUME),
                            rule(THIRD, "sdk-it-scope.z", AclAction.PUBLISH),
                            rule(LocalRrd.PEER_ID, "sdk-it-scope.*", AclAction.ADMIN)),
                    rules(scoped));

            // The principal filter narrows what the peer may see; it never widens it.
            assertEquals(
                    List.of(
                            rule(THIRD, "sdk-it-scope.x.y", AclAction.CONSUME),
                            rule(THIRD, "sdk-it-scope.z", AclAction.PUBLISH)),
                    rules(peerAcls.list(THIRD)));
            assertEquals(5, acls.list(THIRD).rules().size());
        } finally {
            acls.change(
                    AclChange.from(acls.list())
                            .removePrincipal(LocalRrd.PEER_ID)
                            .removePrincipal(THIRD));
        }
    }

    private static String rule(String principal, String topic, AclAction action) {
        return principal + " " + topic + " " + EnumSet.of(action);
    }

    private static List<String> rules(AclTable table) {
        List<String> out = new ArrayList<>();

        for (AclRule r : table.rules()) {
            out.add(r.principalPattern() + " " + r.topicPattern() + " " + r.actions());
        }

        return out;
    }
}
