package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.admin.ExtensionChange;
import com.ratchetrelay.client.admin.ExtensionImpact;
import com.ratchetrelay.client.admin.ExtensionReply;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.SampledMessage;
import com.ratchetrelay.client.admin.TopicChange;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicSetting;
import com.ratchetrelay.client.admin.UpdateImpact;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ExtensionCommandException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.StaleVersionException;
import com.ratchetrelay.client.extension.protobuf.ProtobufSchema;
import com.ratchetrelay.client.extension.protobuf.ProtobufSchemas;
import com.ratchetrelay.client.extension.protobuf.SchemaState;
import com.ratchetrelay.client.extension.protobuf.SchemaVersion;
import com.ratchetrelay.client.internal.impl.TestValues;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.ClientProtocol1;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.ExtCommand;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.ProtobufBodies;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.Sample;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.TopicAlter;
import com.ratchetrelay.client.internal.protocol.TopicExt;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import com.ratchetrelay.client.messaging.MessageId;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Topic alter, extension change, sample and extension ops against fake servers.
 */
@Timeout(30)
class ExtensionAdminTest {

    private static final ServerHello HELLO =
            new ServerHello(1, 0, 9L, 1048576L, 8454144L, 0xFFFFFFFFL, 1000L, 30000L, 16L);
    private static final TopicInfo ORDERS = TestValues.topic("orders", 4, 2);

    private static FakeServer server(FakeServer.Script script) throws IOException {
        return new FakeServer(TestTls.context("node", "clients-ca"), script);
    }

    private static RatchetClient client(FakeServer server) {
        return RatchetClient.builder()
                .node(server.address().toString())
                .tls(
                        TlsConfig.fromPem(
                                TestTls.file("client.pem"),
                                TestTls.file("client.key"),
                                TestTls.file("nodes-ca.pem")))
                .build();
    }

    private static void hello(FakeServer.Peer p) throws IOException {
        assertEquals(FrameType.CLIENT_HELLO, p.read().type);
        p.send(FrameType.SERVER_HELLO, HELLO.encode());
    }

    private static FakeServer.Peer.Frame expect(FakeServer.Peer p, int type) throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.name(type), FrameType.name(f.type));
        return f;
    }

    private static byte[] error(int id, ErrorCode code) {
        return new ErrorFrame(id, WireErrorCodes.toWire(code)).encode();
    }

    /** Answers one rr_protobuf op, checking its name and body. */
    private static void op(
            FakeServer.Peer p, String op, byte[] body, long code, String text, byte[] reply)
            throws IOException {
        ExtCommand.Request r = ExtCommand.decodeRequest(expect(p, FrameType.EXT_COMMAND).body);
        assertEquals("rr_protobuf", r.extension());
        assertEquals(op, r.op());
        assertEquals("orders", r.topic());
        assertArrayEquals(body, r.body(), op);
        p.send(FrameType.EXT_COMMAND_OK, new ExtCommand(r.requestId(), code, text, reply).encode());
    }

    @Test
    void alterSendsTheChangeAndReadsTheImpact() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            FakeServer.Peer.Frame f = expect(p, FrameType.TOPIC_ALTER);
                            TopicAlter.Request r = TopicAlter.decodeRequest(f.body);
                            assertTrue(r.confirmReduction());
                            assertFalse(r.dryRun());
                            assertEquals(TopicAlter.RETENTION | TopicAlter.SEGMENT, r.mask());
                            assertEquals(4L, r.expectedVersion());
                            assertEquals(0L, r.maxMessageBytes());
                            assertEquals(1L << 20, r.segmentBytes());
                            assertEquals(Duration.ofHours(1).toMillis(), r.retentionMs());
                            assertEquals("orders", r.name());
                            p.send(
                                    FrameType.TOPIC_ALTER_OK,
                                    new TopicAlter(
                                                    Protocol.requestId(f.body),
                                                    false,
                                                    false,
                                                    9,
                                                    3,
                                                    5,
                                                    TopicAlter.RETENTION | TopicAlter.SEGMENT,
                                                    TopicAlter.RETENTION | TopicAlter.SEGMENT,
                                                    0,
                                                    Duration.ofHours(1).toMillis(),
                                                    1048576,
                                                    1048576,
                                                    64L << 20,
                                                    1L << 20,
                                                    2,
                                                    4096,
                                                    77)
                                            .encode());

                            FakeServer.Peer.Frame dry = expect(p, FrameType.TOPIC_ALTER);
                            TopicAlter.Request d = TopicAlter.decodeRequest(dry.body);
                            assertTrue(d.dryRun());
                            assertTrue(d.confirmReduction());
                            assertEquals(0L, d.retentionMs()); // for ever
                            p.send(
                                    FrameType.TOPIC_ALTER_OK,
                                    new TopicAlter(
                                                    Protocol.requestId(dry.body),
                                                    true,
                                                    false,
                                                    0,
                                                    3,
                                                    4,
                                                    0,
                                                    0,
                                                    0,
                                                    0,
                                                    1048576,
                                                    1048576,
                                                    64L << 20,
                                                    64L << 20,
                                                    0,
                                                    0,
                                                    0)
                                            .encode());

                            p.send(
                                    FrameType.ERROR,
                                    error(
                                            Protocol.requestId(
                                                    expect(p, FrameType.TOPIC_ALTER).body),
                                            ErrorCode.TOPIC_VERSION));

                            // A dry-run reply to a real change is a protocol error.
                            FakeServer.Peer.Frame wrong = expect(p, FrameType.TOPIC_ALTER);
                            p.send(
                                    FrameType.TOPIC_ALTER_OK,
                                    new TopicAlter(
                                                    Protocol.requestId(wrong.body),
                                                    true,
                                                    false,
                                                    0,
                                                    3,
                                                    4,
                                                    0,
                                                    0,
                                                    0,
                                                    0,
                                                    1,
                                                    1,
                                                    1,
                                                    1,
                                                    0,
                                                    0,
                                                    0)
                                            .encode());
                        });
                RatchetClient client = client(server)) {
            TopicChange change =
                    TopicChange.from(ORDERS)
                            .retention(Retention.of(Duration.ofHours(1)))
                            .segmentBytes(1L << 20);
            UpdateImpact impact = client.admin().topics().update(change);
            assertEquals(3L, impact.topicId());
            assertEquals(5L, impact.settingsVersion());
            assertEquals(
                    EnumSet.of(TopicSetting.RETENTION, TopicSetting.SEGMENT_BYTES),
                    impact.changed());
            assertEquals(impact.changed(), impact.reductions());
            assertTrue(impact.oldRetention().isForever());
            assertEquals(Optional.of(Duration.ofHours(1)), impact.newRetention().duration());
            assertEquals(64L << 20, impact.oldSegmentBytes());
            assertEquals(1L << 20, impact.newSegmentBytes());
            assertEquals(2L, impact.removedFiles());
            assertEquals(4096L, impact.removedBytes());
            assertEquals(77L, impact.removedMessages());
            assertTrue(impact.isMeasured());

            UpdateImpact preview =
                    client.admin()
                            .topics()
                            .previewUpdate(TopicChange.from(ORDERS).retention(Retention.forever()));
            assertTrue(preview.changed().isEmpty());
            assertTrue(preview.isMeasured());

            assertThrows(StaleVersionException.class, () -> client.admin().topics().update(change));
            assertThrows(ConnectionException.class, () -> client.admin().topics().update(change));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.admin().topics().update(TopicChange.from(ORDERS)));
        }
    }

    @Test
    @ClientProtocol1
    void anAlterByALeaderThatDoesNotRunTheGroupIsNotMeasured() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            FakeServer.Peer.Frame f = expect(p, FrameType.TOPIC_ALTER);
                            p.send(
                                    FrameType.TOPIC_ALTER_OK,
                                    new TopicAlter(
                                                    Protocol.requestId(f.body),
                                                    false,
                                                    true,
                                                    9,
                                                    3,
                                                    5,
                                                    TopicAlter.RETENTION,
                                                    TopicAlter.RETENTION,
                                                    0,
                                                    Duration.ofHours(1).toMillis(),
                                                    1048576,
                                                    1048576,
                                                    64L << 20,
                                                    64L << 20,
                                                    0,
                                                    0,
                                                    0)
                                            .encode());
                        });
                RatchetClient client = client(server)) {
            UpdateImpact impact =
                    client.admin()
                            .topics()
                            .update(
                                    TopicChange.from(ORDERS)
                                            .retention(Retention.of(Duration.ofHours(1))));
            assertFalse(impact.isMeasured());
            assertEquals(3L, impact.topicId());
            assertEquals(EnumSet.of(TopicSetting.RETENTION), impact.changed());
            assertEquals(Optional.of(Duration.ofHours(1)), impact.newRetention().duration());
            assertEquals(0L, impact.removedFiles());
            assertEquals(0L, impact.removedBytes());
            assertEquals(0L, impact.removedMessages());
            assertTrue(impact.toString().contains("measured=false"), impact.toString());
        }
    }

    @Test
    void extensionChangeSendsTheNamesAndReadsTheImpact() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            FakeServer.Peer.Frame f = expect(p, FrameType.TOPIC_EXT);
                            TopicExt.Request r = TopicExt.decodeRequest(f.body);
                            assertFalse(r.dryRun());
                            assertEquals(2L, r.expectedVersion());
                            assertEquals("orders", r.name());
                            assertEquals(Collections.singletonList("rr_protobuf"), r.enable());
                            assertEquals(Collections.singletonList("old"), r.disable());
                            p.send(
                                    FrameType.TOPIC_EXT_OK,
                                    new TopicExt(
                                                    Protocol.requestId(f.body),
                                                    false,
                                                    12,
                                                    3,
                                                    3,
                                                    1,
                                                    1,
                                                    1)
                                            .encode());

                            FakeServer.Peer.Frame dry = expect(p, FrameType.TOPIC_EXT);
                            assertTrue(TopicExt.decodeRequest(dry.body).dryRun());
                            p.send(
                                    FrameType.TOPIC_EXT_OK,
                                    new TopicExt(
                                                    Protocol.requestId(dry.body),
                                                    true,
                                                    0,
                                                    3,
                                                    2,
                                                    0,
                                                    0,
                                                    1)
                                            .encode());

                            p.send(
                                    FrameType.ERROR,
                                    error(
                                            Protocol.requestId(expect(p, FrameType.TOPIC_EXT).body),
                                            ErrorCode.EXT_MISSING));
                        });
                RatchetClient client = client(server)) {
            ExtensionChange change =
                    ExtensionChange.from(ORDERS).enable("rr_protobuf").disable("old");
            ExtensionImpact impact = client.admin().topics().changeExtensions(change);
            assertEquals(3L, impact.topicId());
            assertEquals(3L, impact.extensionVersion());
            assertEquals(1L, impact.added());
            assertEquals(1L, impact.removed());
            assertEquals(1L, impact.enabledCount());

            ExtensionImpact preview = client.admin().topics().previewExtensions(change);
            assertEquals(2L, preview.extensionVersion());

            ServerException missing =
                    assertThrows(
                            ServerException.class,
                            () -> client.admin().topics().changeExtensions(change));
            assertEquals(ErrorCode.EXT_MISSING, missing.errorCode());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.admin().topics().changeExtensions(ExtensionChange.from(ORDERS)));
        }
    }

    @Test
    void sampleReadsAMessageAnOmittedValueAndNoMessage() throws Exception {
        byte[] id = MessageId.random().toBytes();

        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            FakeServer.Peer.Frame f = expect(p, FrameType.SAMPLE);
                            assertEquals(0, Sample.decodeRequest(f.body).budgetBytes());
                            p.send(
                                    FrameType.SAMPLE_OK,
                                    new Sample(
                                                    Protocol.requestId(f.body),
                                                    false,
                                                    41,
                                                    1733400000123456L,
                                                    3,
                                                    2,
                                                    id,
                                                    new byte[] {1, 2, 3})
                                            .encode());

                            FakeServer.Peer.Frame budget = expect(p, FrameType.SAMPLE);
                            assertEquals(100, Sample.decodeRequest(budget.body).budgetBytes());
                            p.send(
                                    FrameType.SAMPLE_OK,
                                    new Sample(
                                                    Protocol.requestId(budget.body),
                                                    true,
                                                    42,
                                                    5,
                                                    70000,
                                                    0,
                                                    id,
                                                    Collections.singletonMap(
                                                            "Trace", new byte[] {4}),
                                                    new byte[0])
                                            .encode());

                            FakeServer.Peer.Frame none = expect(p, FrameType.SAMPLE);
                            p.send(
                                    FrameType.SAMPLE_OK,
                                    new Sample(
                                                    Protocol.requestId(none.body),
                                                    false,
                                                    0,
                                                    0,
                                                    0,
                                                    0,
                                                    null,
                                                    null)
                                            .encode());

                            FakeServer.Peer.Frame zero = expect(p, FrameType.SAMPLE);
                            p.send(
                                    FrameType.SAMPLE_OK,
                                    new Sample(
                                                    Protocol.requestId(zero.body),
                                                    false,
                                                    1,
                                                    1,
                                                    0,
                                                    0,
                                                    new byte[16],
                                                    new byte[0])
                                            .encode());
                        });
                RatchetClient client = client(server)) {
            SampledMessage m =
                    client.admin().topics().sample("orders").orElseThrow(AssertionError::new);
            assertEquals(41L, m.sequence());
            assertEquals(Instant.parse("2024-12-05T12:00:00.123456Z"), m.commitTime());
            assertEquals(MessageId.fromBytes(id), m.messageId());
            assertArrayEquals(new byte[] {1, 2, 3}, m.value().orElseThrow(AssertionError::new));
            assertEquals(3L, m.valueSize());
            assertEquals(2L, m.schemaVersion());
            assertTrue(m.headers().isEmpty());

            SampledMessage omitted =
                    client.admin().topics().sample("orders", 100).orElseThrow(AssertionError::new);
            assertFalse(omitted.value().isPresent());
            assertEquals(70000L, omitted.valueSize());
            assertArrayEquals(
                    new byte[] {4}, omitted.headers().get("trace"), "also with the value omitted");
            assertTrue(omitted.toString().contains("headers=1"), omitted.toString());

            assertFalse(client.admin().topics().sample("orders").isPresent());
            // An all-zero id is not a valid message id: a protocol error.
            assertThrows(ConnectionException.class, () -> client.admin().topics().sample("orders"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.admin().topics().sample("orders", 0));
        }
    }

    @Test
    void genericCallsReturnTheCodeAndRefusalsThrow() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            ExtCommand.Request r =
                                    ExtCommand.decodeRequest(expect(p, FrameType.EXT_COMMAND).body);
                            assertEquals("audit", r.extension());
                            assertEquals("stats", r.op());
                            assertEquals("orders", r.topic());
                            assertArrayEquals(new byte[] {9}, r.body());
                            p.send(
                                    FrameType.EXT_COMMAND_OK,
                                    new ExtCommand(r.requestId(), 0, "", new byte[] {7, 7})
                                            .encode());

                            ExtCommand.Request g =
                                    ExtCommand.decodeRequest(expect(p, FrameType.EXT_COMMAND).body);
                            assertEquals("", g.topic());
                            p.send(
                                    FrameType.EXT_COMMAND_OK,
                                    new ExtCommand(g.requestId(), 0x80000001L, "busy", new byte[0])
                                            .encode());

                            p.send(
                                    FrameType.ERROR,
                                    error(
                                            Protocol.requestId(
                                                    expect(p, FrameType.EXT_COMMAND).body),
                                            ErrorCode.EXT_UNKNOWN_OP));
                        });
                RatchetClient client = client(server)) {
            ExtensionReply ok =
                    client.admin().extensions().call("audit", "stats", "orders", new byte[] {9});
            assertEquals(0L, ok.code());
            assertArrayEquals(new byte[] {7, 7}, ok.body());

            ExtensionReply failed =
                    client.admin().extensions().callGlobal("audit", "stats", new byte[0]);
            assertEquals(0x80000001L, failed.code());
            assertEquals("busy", failed.text());
            assertEquals(0, failed.body().length);

            ServerException unknown =
                    assertThrows(
                            ServerException.class,
                            () ->
                                    client.admin()
                                            .extensions()
                                            .call("audit", "nope", "orders", new byte[0]));
            assertEquals(ErrorCode.EXT_UNKNOWN_OP, unknown.errorCode());

            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            client.admin()
                                    .extensions()
                                    .call("Audit", "stats", "orders", new byte[0]));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.admin().extensions().callGlobal("audit", "st-ats", new byte[0]));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            client.admin()
                                    .extensions()
                                    .callGlobal(
                                            "audit", "stats", new byte[ExtCommand.BODY_MAX + 1]));
        }
    }

    @Test
    void protobufSchemas(@TempDir Path dir) throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("order.proto", "syntax = \"proto3\";\n");
        files.put("money.proto", "syntax = \"proto3\";\n");
        Files.write(
                dir.resolve("order.proto"),
                files.get("order.proto").getBytes(StandardCharsets.UTF_8));
        Files.write(
                dir.resolve("money.proto"),
                files.get("money.proto").getBytes(StandardCharsets.UTF_8));
        byte[] bundle = ProtobufBodies.bundle("shop.v1.Order", files);
        byte[] show = new byte[8 + bundle.length];
        show[0] = 3;
        show[4] = 1;
        System.arraycopy(bundle, 0, show, 8, bundle.length);

        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            op(p, "register", bundle, 0, "", new byte[] {3, 0, 0, 0});
                            op(p, "register", bundle, 0, "", new byte[] {4, 0, 0, 0});
                            op(
                                    p,
                                    "list",
                                    new byte[0],
                                    0,
                                    "",
                                    new byte[] {
                                        2, 0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0, 3, 0, 0, 0, 1, 0, 0, 0
                                    });
                            op(p, "show", new byte[] {0, 0, 0, 0}, 0, "", show);
                            op(
                                    p,
                                    "show",
                                    new byte[] {9, 0, 0, 0},
                                    ProtobufSchemas.CODE_NO_VERSION,
                                    "no such version",
                                    new byte[0]);
                            op(p, "deprecate", new byte[] {3, 0, 0, 0}, 0, "", new byte[0]);
                            op(
                                    p,
                                    "retire",
                                    new byte[] {3, 0, 0, 0},
                                    ProtobufSchemas.CODE_CONFLICT,
                                    "retry",
                                    new byte[0]);
                            op(
                                    p,
                                    "purge",
                                    new byte[] {3, 0, 0, 0},
                                    ProtobufSchemas.CODE_REFUSED,
                                    "only a retired version",
                                    new byte[0]);
                            op(p, "show", new byte[] {3, 0, 0, 0}, 0, "", show);
                            op(p, "list", new byte[0], 0, "", new byte[] {1, 0, 0, 0});
                        });
                RatchetClient client = client(server)) {
            ProtobufSchemas pb = client.admin().extensions().protobuf();
            assertEquals(3L, pb.register("orders", "shop.v1.Order", files));
            assertEquals(
                    4L,
                    pb.register(
                            "orders",
                            "shop.v1.Order",
                            Arrays.asList(dir.resolve("order.proto"), dir.resolve("money.proto"))));
            List<SchemaVersion> versions = pb.list("orders");
            assertEquals(2, versions.size());
            assertEquals(1L, versions.get(0).version());
            assertEquals(SchemaState.RETIRED, versions.get(0).state());
            assertEquals(SchemaState.DEPRECATED, versions.get(1).state());

            ProtobufSchema newest = pb.get("orders").orElseThrow(AssertionError::new);
            assertEquals(3L, newest.version());
            assertEquals(SchemaState.DEPRECATED, newest.state());
            assertEquals("shop.v1.Order", newest.rootMessage());
            assertEquals(files, newest.files());
            assertFalse(pb.get("orders", 9).isPresent());

            pb.deprecate("orders", 3);
            ExtensionCommandException conflict =
                    assertThrows(ExtensionCommandException.class, () -> pb.retire("orders", 3));
            assertEquals(ProtobufSchemas.CODE_CONFLICT, conflict.code());
            assertEquals("retire", conflict.op());
            assertEquals("rr_protobuf", conflict.extension());
            assertTrue(conflict.isRetryable());
            ExtensionCommandException refused =
                    assertThrows(ExtensionCommandException.class, () -> pb.purge("orders", 3));
            assertFalse(refused.isRetryable());
            assertTrue(
                    refused.getMessage().contains("only a retired version"), refused.getMessage());

            // show of version 3 answered as version 3, then a list whose count does not match its
            // bytes.
            assertTrue(pb.get("orders", 3).isPresent());
            assertThrows(ConnectionException.class, () -> pb.list("orders"));

            assertThrows(IllegalArgumentException.class, () -> pb.get("orders", 0));
            assertThrows(
                    IllegalArgumentException.class, () -> pb.deprecate("orders", 0x100000000L));
            assertThrows(IllegalArgumentException.class, () -> pb.register("orders", "", files));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> pb.register("orders", "a.B", new LinkedHashMap<String, String>()));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            pb.register(
                                    "orders",
                                    "a.B",
                                    Arrays.asList(
                                            dir.resolve("order.proto"),
                                            dir.resolve("order.proto"))));
            assertThrows(
                    java.io.UncheckedIOException.class,
                    () ->
                            pb.register(
                                    "orders", "a.B", Arrays.asList(dir.resolve("missing.proto"))));
        }
    }
}
