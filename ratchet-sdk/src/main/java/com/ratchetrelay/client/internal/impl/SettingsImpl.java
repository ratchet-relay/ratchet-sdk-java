package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.cluster.ClusterSettings;
import com.ratchetrelay.client.cluster.SettingResult;
import com.ratchetrelay.client.cluster.Settings;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.NodeListing;
import com.ratchetrelay.client.internal.protocol.SettingFrames;
import com.ratchetrelay.client.internal.protocol.SettingsBlock;
import com.ratchetrelay.client.internal.routing.Router;
import java.time.Duration;

/**
 * {@link Settings}: read from the settings block of {@code NODE_LIST_OK}, as
 * {@code rrc_cluster_settings} does; changed with {@code SETTING_SET} to the leader, one setting per
 * request, then waited for in the leader's settings block ({@link ChangeWait}).
 */
final class SettingsImpl implements Settings {

    private final Router router;

    SettingsImpl(Router router) {
        this.router = router;
    }

    @Override
    public ClusterSettings get() {
        SettingsBlock s =
                NodeListing.decode(NodesImpl.request(router, "read the cluster settings").body())
                        .settings();
        return Values.clusterSettings()
                .create(s.maxFrameBytes(), s.maxInflightAppends(), s.minVoters(), s.maxGroups());
    }

    @Override
    public SettingResult setMaxFrameBytes(long bytes) {
        return setMaxFrameBytes(bytes, ChangeWait.DEFAULT);
    }

    @Override
    public SettingResult setMaxFrameBytes(long bytes, Duration timeout) {
        return set(
                "maxFrameBytes",
                SettingsBlock.MAX_FRAME_BYTES,
                bytes,
                SettingsBlock.MAX_FRAME_BYTES_MIN,
                SettingsBlock.MAX_FRAME_BYTES_MAX,
                timeout);
    }

    @Override
    public SettingResult setMaxInflightAppends(int count) {
        return setMaxInflightAppends(count, ChangeWait.DEFAULT);
    }

    @Override
    public SettingResult setMaxInflightAppends(int count, Duration timeout) {
        return set(
                "maxInflightAppends",
                SettingsBlock.MAX_INFLIGHT_APPENDS,
                count,
                SettingsBlock.MAX_INFLIGHT_APPENDS_MIN,
                SettingsBlock.MAX_INFLIGHT_APPENDS_MAX,
                timeout);
    }

    @Override
    public SettingResult setMinVoters(int count) {
        return setMinVoters(count, ChangeWait.DEFAULT);
    }

    @Override
    public SettingResult setMinVoters(int count, Duration timeout) {
        return set(
                "minVoters",
                SettingsBlock.MIN_VOTERS,
                count,
                SettingsBlock.MIN_VOTERS_MIN,
                SettingsBlock.MIN_VOTERS_MAX,
                timeout);
    }

    @Override
    public SettingResult setMaxGroups(int count) {
        return setMaxGroups(count, ChangeWait.DEFAULT);
    }

    @Override
    public SettingResult setMaxGroups(int count, Duration timeout) {
        return set(
                "maxGroups",
                SettingsBlock.MAX_GROUPS,
                count,
                SettingsBlock.MAX_GROUPS_MIN,
                SettingsBlock.MAX_GROUPS_MAX,
                timeout);
    }

    private SettingResult set(
            String name, int key, long value, long min, long max, Duration timeout) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    name + " must be " + min + " to " + max + ": " + value);
        }

        ChangeWait.checkTimeout(timeout);
        String change = "set " + name + " = " + value;
        Router.Reply ok =
                router.call(
                        Router.Route.CLUSTER_LEADER,
                        change,
                        FrameType.SETTING_SET,
                        id -> SettingFrames.encodeSet(id, key, value),
                        FrameType.SETTING_OK);
        boolean restart = SettingFrames.decodeOk(ok.body());
        ChangeWait.await(
                router,
                ok.node(),
                timeout,
                change,
                view -> {
                    long now = value(view.listing().settings(), key);
                    return now == value ? null : "shows " + name + " = " + now;
                });
        return Values.settingResult().create(restart);
    }

    private static long value(SettingsBlock s, int key) {
        switch (key) {
            case SettingsBlock.MAX_FRAME_BYTES:
                return s.maxFrameBytes();
            case SettingsBlock.MAX_INFLIGHT_APPENDS:
                return s.maxInflightAppends();
            case SettingsBlock.MIN_VOTERS:
                return s.minVoters();
            default:
                return s.maxGroups();
        }
    }
}
