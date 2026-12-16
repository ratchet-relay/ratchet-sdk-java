package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.ExtensionChange;
import com.ratchetrelay.client.admin.ExtensionImpact;
import com.ratchetrelay.client.admin.ExtensionReply;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.SampledMessage;
import com.ratchetrelay.client.admin.TopicChange;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.admin.TopicSetting;
import com.ratchetrelay.client.admin.UpdateImpact;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ExtensionCommandException;
import com.ratchetrelay.client.exception.RejectedException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.StaleVersionException;
import com.ratchetrelay.client.extension.protobuf.ProtobufSchema;
import com.ratchetrelay.client.extension.protobuf.ProtobufSchemas;
import com.ratchetrelay.client.extension.protobuf.SchemaState;
import com.ratchetrelay.client.extension.protobuf.SchemaVersion;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Slice 4 end to end against a real {@code rrd} with {@code rr_protobuf} loaded: topic alter,
 * extension changes, samples, extension ops and the schema calls, and a publish that the extension
 * rejects.
 */
@RequiresRrd(protobuf = true)
@Timeout(60)
class ExtensionIT {

    private static final String ORDER_PROTO =
            "syntax = \"proto3\";\n"
                    + "package shop.v1;\n"
                    + "import \"money.proto\";\n"
                    + "message Order {\n"
                    + "  string id = 1;\n"
                    + "  Money total = 2;\n"
                    + "}\n";
    private static final String MONEY_PROTO =
            "syntax = \"proto3\";\n"
                    + "package shop.v1;\n"
                    + "message Money {\n"
                    + "  int64 cents = 1;\n"
                    + "}\n";

    /** An Order with id "a": field 1, wire type 2, length 1. */
    private static final byte[] VALID = {0x0A, 0x01, 'a'};

    /** Field 1 as a varint: the wrong wire type for a string. */
    private static final byte[] INVALID = {0x08, 0x01};

    private static LocalRrd rrd;
    private static RatchetClient client;

    @BeforeAll
    static void start() throws Exception {
        rrd = LocalRrd.start(LocalRrd.withProtobuf());
        client =
                RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build();
        client.admin()
                .acls()
                .change(
                        AclChange.from(client.admin().acls().list())
                                .grant(
                                        LocalRrd.CLIENT_ID,
                                        "sdk-ext.*",
                                        AclAction.PUBLISH,
                                        AclAction.CONSUME));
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

    private static TopicInfo topic(String name, TopicOptions options) {
        return client.admin().topics().create("sdk-ext." + name, options);
    }

    private static Map<String, String> files() {
        Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put("order.proto", ORDER_PROTO);
        files.put("money.proto", MONEY_PROTO);
        return files;
    }

    private static void publish(String topic, byte[] value) {
        try (Session s = client.openSession()) {
            s.begin();
            s.publish(topic, OutgoingMessage.of(MessageId.random(), value));
            s.commit();
        }
    }

    @Test
    void alterPreviewsAndAppliesAReduction() {
        TopicInfo t =
                topic(
                        "alter",
                        TopicOptions.builder().retention(Retention.of(Duration.ofDays(1))).build());
        TopicChange change =
                TopicChange.from(t)
                        .retention(Retention.of(Duration.ofHours(1)))
                        .maxMessageBytes(t.maxMessageBytes() / 2);

        UpdateImpact preview = client.admin().topics().previewUpdate(change);
        assertEquals(
                EnumSet.of(TopicSetting.RETENTION, TopicSetting.MAX_MESSAGE_BYTES),
                preview.changed());
        assertEquals(preview.changed(), preview.reductions());
        assertEquals(Optional.of(Duration.ofDays(1)), preview.oldRetention().duration());
        assertEquals(Optional.of(Duration.ofHours(1)), preview.newRetention().duration());
        assertEquals(t.settingsVersion(), preview.settingsVersion());
        assertTrue(preview.isMeasured(), "one node runs every group");
        assertEquals(t, client.admin().topics().get(t.name()).get(), "a preview changes nothing");

        UpdateImpact done = client.admin().topics().update(change);
        assertEquals(preview.changed(), done.changed());
        assertTrue(done.isMeasured(), "the retention cut was measured: one node runs every group");
        TopicInfo after = client.admin().topics().get(t.name()).get();
        assertEquals(Optional.of(Duration.ofHours(1)), after.retention().duration());
        assertEquals(t.maxMessageBytes() / 2, after.maxMessageBytes());
        assertEquals(done.settingsVersion(), after.settingsVersion());
        assertTrue(after.settingsVersion() > t.settingsVersion());

        // The same change again was built from the old snapshot.
        assertThrows(StaleVersionException.class, () -> client.admin().topics().update(change));

        UpdateImpact forever =
                client.admin()
                        .topics()
                        .update(TopicChange.from(after).retention(Retention.forever()));
        assertTrue(forever.newRetention().isForever());
        assertTrue(forever.reductions().isEmpty());
        assertTrue(client.admin().topics().get(t.name()).get().retention().isForever());
    }

    @Test
    void sampleReadsOneMessage() {
        TopicInfo t = topic("sample", TopicOptions.defaults());
        assertFalse(client.admin().topics().sample(t.name()).isPresent());

        Instant before = Instant.now().minusSeconds(5);
        publish(t.name(), "hello".getBytes(StandardCharsets.UTF_8));
        SampledMessage m = client.admin().topics().sample(t.name()).get();
        assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), m.value().get());
        assertEquals(5L, m.valueSize());
        assertEquals(0L, m.schemaVersion());
        assertTrue(m.commitTime().isAfter(before), m.commitTime().toString());

        // The budget counts the empty header block (2 bytes) and the value: 4 leaves the value out.
        SampledMessage small = client.admin().topics().sample(t.name(), 4).get();
        assertFalse(small.value().isPresent());
        assertEquals(5L, small.valueSize());
        assertEquals(m.messageId(), small.messageId());
        ServerException tooSmall =
                assertThrows(
                        ServerException.class, () -> client.admin().topics().sample(t.name(), 1));
        assertEquals(ErrorCode.LIMIT, tooSmall.errorCode());

        ServerException unknown =
                assertThrows(
                        ServerException.class,
                        () -> client.admin().topics().sample("sdk-ext.none"));
        assertEquals(ErrorCode.UNKNOWN_TOPIC, unknown.errorCode());
    }

    @Test
    void protobufSchemasAndRejectedPublishes() {
        TopicInfo t = topic("pb", TopicOptions.defaults());
        String name = t.name();
        ProtobufSchemas pb = client.admin().extensions().protobuf();

        // Not enabled yet: the op is unknown for this topic.
        ServerException notEnabled = assertThrows(ServerException.class, () -> pb.list(name));
        assertEquals(ErrorCode.EXT_UNKNOWN_OP, notEnabled.errorCode());

        ExtensionChange enable = ExtensionChange.from(t).enable("rr_protobuf");
        ExtensionImpact preview = client.admin().topics().previewExtensions(enable);
        assertEquals(1L, preview.added());
        assertEquals(
                Collections.<String>emptyList(),
                client.admin().topics().get(name).get().extensions());
        ExtensionImpact impact = client.admin().topics().changeExtensions(enable);
        assertEquals(1L, impact.added());
        assertEquals(1L, impact.enabledCount());
        TopicInfo enabled = client.admin().topics().get(name).get();
        assertEquals(Collections.singletonList("rr_protobuf"), enabled.extensions());
        assertEquals(impact.extensionVersion(), enabled.extensionVersion());
        assertThrows(
                StaleVersionException.class,
                () -> client.admin().topics().changeExtensions(enable));

        assertEquals(Collections.<SchemaVersion>emptyList(), pb.list(name));
        assertFalse(pb.get(name).isPresent());
        RejectedException noSchema =
                assertThrows(RejectedException.class, () -> publish(name, VALID));
        assertEquals("rr_protobuf", noSchema.extension());

        long v1 = pb.register(name, "shop.v1.Order", files());
        assertEquals(1L, v1);
        ProtobufSchema shown = pb.get(name).get();
        assertEquals(v1, shown.version());
        assertEquals(SchemaState.ACTIVE, shown.state());
        assertEquals("shop.v1.Order", shown.rootMessage());
        assertEquals(files(), shown.files());

        publish(name, VALID);
        assertEquals(v1, client.admin().topics().sample(name).get().schemaVersion());
        RejectedException rejected =
                assertThrows(RejectedException.class, () -> publish(name, INVALID));
        assertEquals("rr_protobuf", rejected.extension());
        assertTrue(rejected.code() > 0);

        ExtensionCommandException broken =
                assertThrows(
                        ExtensionCommandException.class,
                        () ->
                                pb.register(
                                        name,
                                        "shop.v1.Order",
                                        Collections.singletonMap("order.proto", "message {")));
        assertEquals(ProtobufSchemas.CODE_REFUSED, broken.code());
        assertFalse(broken.isRetryable());

        long v2 = pb.register(name, "shop.v1.Order", files());
        pb.deprecate(name, v1);
        pb.deprecate(name, v1);
        List<SchemaVersion> versions = pb.list(name);
        assertEquals(2, versions.size());
        assertEquals(SchemaState.DEPRECATED, versions.get(0).state());
        assertEquals(SchemaState.ACTIVE, versions.get(1).state());
        assertEquals(v2, pb.get(name).get().version());

        ExtensionCommandException notRetired =
                assertThrows(ExtensionCommandException.class, () -> pb.purge(name, v1));
        assertEquals(ProtobufSchemas.CODE_REFUSED, notRetired.code());
        pb.retire(name, v1);
        ExtensionCommandException restore =
                assertThrows(ExtensionCommandException.class, () -> pb.deprecate(name, v1));
        assertEquals(ProtobufSchemas.CODE_REFUSED, restore.code());
        pb.purge(name, v1);
        assertFalse(pb.get(name, v1).isPresent());
        assertEquals(SchemaState.RETIRED, pb.list(name).get(0).state());
        ExtensionCommandException none =
                assertThrows(ExtensionCommandException.class, () -> pb.retire(name, 99));
        assertEquals(ProtobufSchemas.CODE_NO_VERSION, none.code());

        // The generic call answers with the code instead of throwing.
        ExtensionReply reply =
                client.admin()
                        .extensions()
                        .call("rr_protobuf", "show", name, new byte[] {99, 0, 0, 0});
        assertEquals(ProtobufSchemas.CODE_NO_VERSION, reply.code());
        assertFalse(reply.text().isEmpty());

        ExtensionImpact off =
                client.admin()
                        .topics()
                        .changeExtensions(
                                ExtensionChange.from(client.admin().topics().get(name).get())
                                        .disable("rr_protobuf"));
        assertEquals(1L, off.removed());
        assertEquals(0L, off.enabledCount());
        publish(name, INVALID);
    }
}
