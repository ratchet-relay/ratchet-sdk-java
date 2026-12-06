package com.ratchetrelay.client.extension.protobuf;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Objects;

/**
 * A schema version of a topic and its state, as {@link ProtobufSchemas#list(String)} reads it.
 */
public final class SchemaVersion {

    static {
        Values.registerSchemaVersion(SchemaVersion::new);
    }

    private final long version;
    private final SchemaState state;

    private SchemaVersion(long version, SchemaState state) {
        this.version = version;
        this.state = state;
    }

    /**
     * The version number: 1 or more, rising in the order versions were registered.
     *
     * @return the number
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

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof SchemaVersion)) {
            return false;
        }

        SchemaVersion other = (SchemaVersion) o;
        return version == other.version && state == other.state;
    }

    @Override
    public int hashCode() {
        return Objects.hash(version, state);
    }

    @Override
    public String toString() {
        return "SchemaVersion{" + version + " " + state + "}";
    }
}
