package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.Protocol;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A change of the extensions enabled on a topic, applied by
 * {@link Topics#changeExtensions(ExtensionChange)}. Built from a snapshot of the topic; the server
 * refuses it with {@link com.ratchetrelay.client.exception.StaleVersionException} once the
 * extensions have changed since. At most 8 names to enable and 8 to disable. Immutable: each method
 * returns a new change.
 *
 * <pre>{@code
 * ExtensionChange change = ExtensionChange.from(admin.topics().get("orders").orElseThrow())
 *     .enable("rr_protobuf");
 * ExtensionImpact impact = admin.topics().changeExtensions(change);
 * }</pre>
 */
public final class ExtensionChange {

    static {
        Values.registerExtensionChange(
                new Values.ExtensionChangeReader() {
                    @Override
                    public String name(ExtensionChange change) {
                        return change.name;
                    }

                    @Override
                    public long expectedVersion(ExtensionChange change) {
                        return change.expectedVersion;
                    }

                    @Override
                    public List<String> enable(ExtensionChange change) {
                        return change.enable;
                    }

                    @Override
                    public List<String> disable(ExtensionChange change) {
                        return change.disable;
                    }
                });
    }

    private final String name;
    private final long expectedVersion;
    private final List<String> enable;
    private final List<String> disable;

    private ExtensionChange(
            String name, long expectedVersion, List<String> enable, List<String> disable) {
        this.name = name;
        this.expectedVersion = expectedVersion;
        this.enable = enable;
        this.disable = disable;
    }

    /**
     * Starts an empty change based on a snapshot of the topic.
     *
     * @param topic the topic as read with {@link Topics#get(String)} or {@link Topics#list()}
     * @return a change of nothing yet
     */
    public static ExtensionChange from(TopicInfo topic) {
        Objects.requireNonNull(topic, "topic");
        return new ExtensionChange(
                topic.name(),
                topic.extensionVersion(),
                Collections.emptyList(),
                Collections.emptyList());
    }

    /**
     * Adds extensions to enable. Every node must have them loaded, or the server refuses the change
     * with {@code EXT_MISSING}.
     *
     * @param extensions one or more extension names, such as {@code rr_protobuf}
     * @return a new change
     * @throws IllegalArgumentException for a bad name, a name already in the change, or more than 8
     */
    public ExtensionChange enable(String... extensions) {
        return new ExtensionChange(name, expectedVersion, add(enable, extensions), disable);
    }

    /**
     * Adds extensions to disable.
     *
     * @param extensions one or more extension names
     * @return a new change
     * @throws IllegalArgumentException for a bad name, a name already in the change, or more than 8
     */
    public ExtensionChange disable(String... extensions) {
        return new ExtensionChange(name, expectedVersion, enable, add(disable, extensions));
    }

    private List<String> add(List<String> to, String... extensions) {
        Objects.requireNonNull(extensions, "extensions");

        if (extensions.length == 0) {
            throw new IllegalArgumentException("name at least one extension");
        }

        List<String> next = new ArrayList<>(to);

        for (String e : extensions) {
            Names.extensionName(e);

            if (enable.contains(e) || disable.contains(e) || next.contains(e)) {
                throw new IllegalArgumentException(
                        "extension '" + e + "' is already in the change");
            }

            next.add(e);
        }

        if (next.size() > Protocol.EXTS_MAX) {
            throw new IllegalArgumentException(
                    "a change enables at most "
                            + Protocol.EXTS_MAX
                            + " extensions and disables at most "
                            + Protocol.EXTS_MAX);
        }

        return Collections.unmodifiableList(next);
    }

    @Override
    public String toString() {
        return "ExtensionChange{"
                + name
                + " from version "
                + expectedVersion
                + ", enable "
                + enable
                + ", disable "
                + disable
                + "}";
    }
}
