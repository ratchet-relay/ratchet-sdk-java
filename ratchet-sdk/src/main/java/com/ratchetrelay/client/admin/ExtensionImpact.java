package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Objects;

/**
 * What an extension change did, or would do for {@link Topics#previewExtensions(ExtensionChange)}.
 */
public final class ExtensionImpact {

    static {
        Values.registerExtensionImpact(ExtensionImpact::new);
    }

    private final long topicId;
    private final long extensionVersion;
    private final long added;
    private final long removed;
    private final long enabledCount;

    private ExtensionImpact(
            long topicId, long extensionVersion, long added, long removed, long enabledCount) {
        this.topicId = topicId;
        this.extensionVersion = extensionVersion;
        this.added = added;
        this.removed = removed;
        this.enabledCount = enabledCount;
    }

    /**
     * The id of the topic.
     *
     * @return the topic id
     */
    public long topicId() {
        return topicId;
    }

    /**
     * The extension version after the change; for a preview, the current one.
     *
     * @return the version
     */
    public long extensionVersion() {
        return extensionVersion;
    }

    /**
     * The extensions the change enables that were not enabled.
     *
     * @return the count
     */
    public long added() {
        return added;
    }

    /**
     * The extensions the change disables that were enabled.
     *
     * @return the count
     */
    public long removed() {
        return removed;
    }

    /**
     * The extensions enabled on the topic after the change.
     *
     * @return the count
     */
    public long enabledCount() {
        return enabledCount;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof ExtensionImpact)) {
            return false;
        }

        ExtensionImpact other = (ExtensionImpact) o;
        return topicId == other.topicId
                && extensionVersion == other.extensionVersion
                && added == other.added
                && removed == other.removed
                && enabledCount == other.enabledCount;
    }

    @Override
    public int hashCode() {
        return Objects.hash(topicId, extensionVersion, added, removed, enabledCount);
    }

    @Override
    public String toString() {
        return "ExtensionImpact{topicId="
                + topicId
                + ", extensionVersion="
                + extensionVersion
                + ", added="
                + added
                + ", removed="
                + removed
                + ", enabledCount="
                + enabledCount
                + "}";
    }
}
