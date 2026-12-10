package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.internal.impl.Values;

/**
 * The outcome of a cluster setting change that the leader saved.
 */
public final class SettingResult {

    static {
        Values.registerSettingResult(SettingResult::new);
    }

    private final boolean restartRequired;

    private SettingResult(boolean restartRequired) {
        this.restartRequired = restartRequired;
    }

    /**
     * Whether each node uses the new value only after its next restart. The value is saved at once
     * either way: {@link Settings#get()} shows it. Today only {@code max_frame_bytes} needs a
     * restart.
     *
     * @return {@code true} when every node must be restarted to use the value
     */
    public boolean isRestartRequired() {
        return restartRequired;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof SettingResult)) {
            return false;
        }

        return restartRequired == ((SettingResult) o).restartRequired;
    }

    @Override
    public int hashCode() {
        return Boolean.hashCode(restartRequired);
    }

    @Override
    public String toString() {
        return "SettingResult{restartRequired=" + restartRequired + "}";
    }
}
