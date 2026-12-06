package com.ratchetrelay.client.extension.protobuf;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The schema versions of a topic under the {@code rr_protobuf} extension, which must be enabled on
 * the topic. Once a topic has a version, a published value must be a valid message of the root
 * message of a version that is not retired; the server stamps the version on the message.
 * Thread-safe.
 *
 * <p>Registering and changing states needs {@code admin} on the topic; reading needs
 * {@code consume}. A failure of the extension throws
 * {@link com.ratchetrelay.client.exception.ExtensionCommandException}, whose code is one of the
 * {@code CODE_} constants here.
 *
 * <pre>{@code
 * long version = admin.extensions().protobuf().register("orders", "shop.v1.Order",
 *     List.of(Path.of("proto/order.proto"), Path.of("proto/money.proto")));
 * }</pre>
 */
public interface ProtobufSchemas {

    /** The request did not decode. */
    long CODE_BAD_REQUEST = 1;

    /** No such version. */
    long CODE_NO_VERSION = 2;

    /** The schema does not compile or breaks a compatibility rule, or the state forbids the change. */
    long CODE_REFUSED = 3;

    /** Another change came first: retryable. */
    long CODE_CONFLICT = 4;

    /** Over a limit: at most 16 versions that are not retired, 32 files and 256 KiB of text a version. */
    long CODE_LIMIT = 5;

    /** The server failed. */
    long CODE_INTERNAL = 6;

    /** The node lost the leadership during the call: retryable. */
    long CODE_NOT_LEADER = 7;

    /**
     * Registers a new schema version. The server compiles it and checks that it is compatible with
     * the versions that are not retired.
     *
     * @param topic       the topic
     * @param rootMessage the full name of the message that a value must be, such as
     *                    {@code shop.v1.Order}
     * @param files       file name to {@code .proto} text: every file the root message needs, imports
     *                    named as in the {@code import} lines; at least one
     * @return the new version number
     * @throws IllegalArgumentException for an empty root message or file name, a name above 255
     *                                  bytes, no file or more than 32
     * @throws com.ratchetrelay.client.exception.ExtensionCommandException with {@link #CODE_REFUSED}
     *                                                                     when the schema does not
     *                                                                     compile or is not
     *                                                                     compatible
     */
    long register(String topic, String rootMessage, Map<String, String> files);

    /**
     * Registers a new schema version from files, as the CLI does: each file is read as UTF-8 and
     * named by its file name without the folder.
     *
     * @param topic       the topic
     * @param rootMessage the full name of the message that a value must be
     * @param files       the {@code .proto} files
     * @return the new version number
     * @throws IllegalArgumentException     when two files have the same file name, or as
     *                                      {@link #register(String, String, Map)}
     * @throws java.io.UncheckedIOException when a file cannot be read or is not UTF-8
     */
    long register(String topic, String rootMessage, List<Path> files);

    /**
     * Lists the versions of a topic, purged ones included (as retired).
     *
     * @param topic the topic
     * @return the versions, oldest first; empty when none is registered
     */
    List<SchemaVersion> list(String topic);

    /**
     * Reads the newest version that is not retired.
     *
     * @param topic the topic
     * @return the version, or empty when there is none
     */
    Optional<ProtobufSchema> show(String topic);

    /**
     * Reads one version.
     *
     * @param topic   the topic
     * @param version the version number, 1 or more
     * @return the version, or empty when there is no such version or it was purged
     */
    Optional<ProtobufSchema> show(String topic, long version);

    /**
     * Marks a version deprecated. Values valid under it are still accepted. Nothing happens when it
     * already is.
     *
     * @param topic   the topic
     * @param version the version number
     * @throws com.ratchetrelay.client.exception.ExtensionCommandException with {@link #CODE_NO_VERSION}
     *                                                                     or, for a retired version,
     *                                                                     {@link #CODE_REFUSED}
     */
    void deprecate(String topic, long version);

    /**
     * Retires a version: values are no longer checked against it, and it cannot come back. Nothing
     * happens when it already is.
     *
     * @param topic   the topic
     * @param version the version number
     * @throws com.ratchetrelay.client.exception.ExtensionCommandException with {@link #CODE_NO_VERSION}
     */
    void retire(String topic, long version);

    /**
     * Deletes the text of a retired version. Its number stays, retired.
     *
     * @param topic   the topic
     * @param version the number of a retired version
     * @throws com.ratchetrelay.client.exception.ExtensionCommandException with {@link #CODE_NO_VERSION},
     *                                                                     or {@link #CODE_REFUSED} for
     *                                                                     a version that is not retired
     */
    void purge(String topic, long version);
}
