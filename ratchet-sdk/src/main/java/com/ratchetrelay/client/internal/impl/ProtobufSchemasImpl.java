package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.admin.ExtensionReply;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ExtensionCommandException;
import com.ratchetrelay.client.extension.protobuf.ProtobufSchema;
import com.ratchetrelay.client.extension.protobuf.ProtobufSchemas;
import com.ratchetrelay.client.extension.protobuf.SchemaState;
import com.ratchetrelay.client.extension.protobuf.SchemaVersion;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.ProtobufBodies;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link ProtobufSchemas} over the ops of {@code rr_protobuf}. Codes {@code CONFLICT} and
 * {@code NOT_LEADER} are retryable.
 */
final class ProtobufSchemasImpl implements ProtobufSchemas {

    private static final long VERSION_MAX = 0xFFFFFFFFL;
    private static final byte[] EMPTY = new byte[0];

    private final ExtensionsImpl extensions;

    ProtobufSchemasImpl(ExtensionsImpl extensions) {
        this.extensions = extensions;
    }

    @Override
    public long register(String topic, String rootMessage, Map<String, String> files) {
        Names.topicName("topic name", topic);
        name("root message", rootMessage);
        Objects.requireNonNull(files, "files");

        if (files.isEmpty() || files.size() > ProtobufBodies.FILES_MAX) {
            throw new IllegalArgumentException(
                    "a schema version has 1 to "
                            + ProtobufBodies.FILES_MAX
                            + " files, not "
                            + files.size());
        }

        for (Map.Entry<String, String> f : files.entrySet()) {
            name("file name", f.getKey());
            Objects.requireNonNull(f.getValue(), "the text of file " + f.getKey());
        }

        byte[] body = ProtobufBodies.bundle(rootMessage, files);
        ExtensionReply r = call("register", topic, body);
        return decode("register", topic, () -> ProtobufBodies.decodeVersion(r.body()));
    }

    @Override
    public long register(String topic, String rootMessage, List<Path> files) {
        Objects.requireNonNull(files, "files");
        Map<String, String> texts = new LinkedHashMap<>();

        for (Path p : files) {
            Objects.requireNonNull(p, "file");
            Path fileName = p.getFileName();

            if (fileName == null) {
                throw new IllegalArgumentException("not a file: " + p);
            }

            String name = fileName.toString();

            if (texts.containsKey(name)) {
                throw new IllegalArgumentException(
                        "two files are named '" + name + "': the server keys files by name");
            }

            try {
                texts.put(name, Files.readString(p, StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException("cannot read schema file " + p + " as UTF-8", e);
            }
        }

        return register(topic, rootMessage, texts);
    }

    @Override
    public List<SchemaVersion> list(String topic) {
        Names.topicName("topic name", topic);
        ExtensionReply r = call("list", topic, EMPTY);
        List<ProtobufBodies.Version> versions =
                decode("list", topic, () -> ProtobufBodies.decodeList(r.body()));
        List<SchemaVersion> out = new ArrayList<>(versions.size());

        for (ProtobufBodies.Version v : versions) {
            out.add(Values.schemaVersion().create(v.number(), state(v.state())));
        }

        return Collections.unmodifiableList(out);
    }

    @Override
    public Optional<ProtobufSchema> get(String topic) {
        return show(topic, 0L, "show");
    }

    @Override
    public Optional<ProtobufSchema> get(String topic, long version) {
        checkVersion(version);
        return show(topic, version, "show");
    }

    private Optional<ProtobufSchema> show(String topic, long version, String op) {
        Names.topicName("topic name", topic);
        ExtensionReply r =
                extensions.command(
                        ProtobufBodies.EXTENSION, op, topic, ProtobufBodies.version(version));

        if (r.code() == CODE_NO_VERSION) {
            return Optional.empty();
        }

        check(op, topic, r);
        ProtobufBodies.Shown s = decode(op, topic, () -> ProtobufBodies.decodeShow(r.body()));

        if (version != 0 && s.version().number() != version) {
            throw protocolError(
                    op, topic, "version " + s.version().number() + " for version " + version);
        }

        return Optional.of(
                Values.protobufSchema()
                        .create(
                                s.version().number(),
                                state(s.version().state()),
                                s.root(),
                                s.files()));
    }

    @Override
    public void deprecate(String topic, long version) {
        change("deprecate", topic, version);
    }

    @Override
    public void retire(String topic, long version) {
        change("retire", topic, version);
    }

    @Override
    public void purge(String topic, long version) {
        change("purge", topic, version);
    }

    private void change(String op, String topic, long version) {
        Names.topicName("topic name", topic);
        checkVersion(version);
        ExtensionReply r = call(op, topic, ProtobufBodies.version(version));

        if (r.body().length != 0) {
            throw protocolError(
                    op, topic, "a reply of " + r.body().length + " bytes, not an empty one");
        }
    }

    /** One op that must succeed. */
    private ExtensionReply call(String op, String topic, byte[] body) {
        ExtensionReply r = extensions.command(ProtobufBodies.EXTENSION, op, topic, body);
        check(op, topic, r);
        return r;
    }

    private static void check(String op, String topic, ExtensionReply r) {
        if (r.code() != 0) {
            boolean retryable = r.code() == CODE_CONFLICT || r.code() == CODE_NOT_LEADER;
            throw new ExtensionCommandException(
                    ProtobufBodies.EXTENSION,
                    op,
                    r.code(),
                    r.text(),
                    retryable,
                    ProtobufBodies.EXTENSION + " " + op + " on topic '" + topic + "'");
        }
    }

    /** A reply decoder that throws {@link IllegalArgumentException} for a malformed reply. */
    @FunctionalInterface
    private interface Decoder<T> {
        T decode();
    }

    private static <T> T decode(String op, String topic, Decoder<T> decoder) {
        try {
            return decoder.decode();
        } catch (IllegalArgumentException e) {
            throw protocolError(op, topic, e.getMessage());
        }
    }

    private static ConnectionException protocolError(String op, String topic, String what) {
        return new ConnectionException(
                "protocol error: "
                        + ProtobufBodies.EXTENSION
                        + " answered "
                        + op
                        + " on topic '"
                        + topic
                        + "' with "
                        + what,
                null,
                ConnectionException.Failure.PROTOCOL,
                null,
                null);
    }

    /** A state number that {@link ProtobufBodies} checked: 0 to {@link ProtobufBodies#STATE_MAX}. */
    private static SchemaState state(int state) {
        switch (state) {
            case 0:
                return SchemaState.ACTIVE;
            case 1:
                return SchemaState.DEPRECATED;
            default:
                return SchemaState.RETIRED;
        }
    }

    private static void checkVersion(long version) {
        if (version < 1 || version > VERSION_MAX) {
            throw new IllegalArgumentException(
                    "a schema version is 1 to " + VERSION_MAX + ": " + version);
        }
    }

    private static void name(String what, String name) {
        Objects.requireNonNull(name, what);
        int n = name.getBytes(StandardCharsets.UTF_8).length;

        if (n == 0 || n > ProtobufBodies.NAME_MAX) {
            throw new IllegalArgumentException(
                    "a "
                            + what
                            + " has 1 to "
                            + ProtobufBodies.NAME_MAX
                            + " bytes: '"
                            + name
                            + "'");
        }
    }
}
