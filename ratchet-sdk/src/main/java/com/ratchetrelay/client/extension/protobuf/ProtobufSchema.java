package com.ratchetrelay.client.extension.protobuf;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Map;
import java.util.Objects;

/**
 * One schema version of a topic with its source, as {@link ProtobufSchemas#show(String, long)} reads
 * it: the root message that a value must be, and the {@code .proto} files that define it.
 */
public final class ProtobufSchema {

    static {
        Values.registerProtobufSchema(ProtobufSchema::new);
    }

    private final long version;
    private final SchemaState state;
    private final String rootMessage;
    private final Map<String, String> files;

    private ProtobufSchema(
            long version, SchemaState state, String rootMessage, Map<String, String> files) {
        this.version = version;
        this.state = state;
        this.rootMessage = rootMessage;
        this.files = files;
    }

    /**
     * The version number.
     *
     * @return the number, 1 or more
     */
    public long version() {
        return version;
    }

    /**
     * The state.
     *
     * @return the state
     */
    public SchemaState state() {
        return state;
    }

    /**
     * The full name of the message that a value must be, such as {@code shop.v1.Order}.
     *
     * @return the name
     */
    public String rootMessage() {
        return rootMessage;
    }

    /**
     * The {@code .proto} files of the version, as registered.
     *
     * @return file name to text, in the order they were registered; unmodifiable
     */
    public Map<String, String> files() {
        return files;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof ProtobufSchema)) {
            return false;
        }

        ProtobufSchema other = (ProtobufSchema) o;
        return version == other.version
                && state == other.state
                && rootMessage.equals(other.rootMessage)
                && files.equals(other.files);
    }

    @Override
    public int hashCode() {
        return Objects.hash(version, state, rootMessage, files);
    }

    @Override
    public String toString() {
        return "ProtobufSchema{"
                + version
                + " "
                + state
                + ", rootMessage="
                + rootMessage
                + ", files="
                + files.keySet()
                + "}";
    }
}
