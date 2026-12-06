package com.ratchetrelay.client.internal.protocol;

/**
 * The client frame types, from {@code rr_net_frame_type_t}. Node frame types are below 16 and a
 * client never sees them.
 */
public final class FrameType {

    /** The first client frame type. */
    public static final int FIRST_CLIENT = 16;

    public static final int CLIENT_HELLO = 16;
    public static final int SERVER_HELLO = 17;
    public static final int ERROR = 18;
    public static final int REDIRECT = 19;
    public static final int TOPIC_CREATE = 20;
    public static final int TOPIC_CREATE_OK = 21;
    public static final int ACL_CHANGE = 22;

    /** Retired: never reuse it. */
    public static final int RETIRED_23 = 23;

    public static final int ACL_LIST = 24;
    public static final int ACL_OK = 25;
    public static final int ACL_RULE = 26;
    public static final int BEGIN = 27;
    public static final int BEGIN_OK = 28;
    public static final int PUBLISH = 29;
    public static final int PUBLISH_OK = 30;
    public static final int COMMIT = 31;
    public static final int COMMIT_OK = 32;
    public static final int ROLLBACK = 33;
    public static final int ROLLBACK_OK = 34;
    public static final int PREPARE = 35;
    public static final int PREPARE_OK = 36;
    public static final int SUBSCRIBE = 37;
    public static final int SUBSCRIBE_OK = 38;
    public static final int MESSAGE = 39;
    public static final int BATCH = 40;
    public static final int ACK = 41;
    public static final int SEEK = 42;
    public static final int SEEK_OK = 43;
    public static final int PING = 44;
    public static final int PONG = 45;
    public static final int TOPIC_LIST = 46;
    public static final int TOPIC_INFO = 47;
    public static final int TOPIC_DROP = 48;
    public static final int TOPIC_DROP_OK = 49;
    public static final int TOPIC_ALTER = 50;
    public static final int TOPIC_ALTER_OK = 51;
    public static final int TOPIC_EXT = 52;
    public static final int TOPIC_EXT_OK = 53;
    public static final int EXT_COMMAND = 54;
    public static final int EXT_COMMAND_OK = 55;
    public static final int EXT_REJECTED = 56;
    public static final int HEALTH = 57;
    public static final int HEALTH_OK = 58;
    public static final int NODE_LIST = 59;
    public static final int NODE_LIST_OK = 60;
    public static final int SAMPLE = 61;
    public static final int SAMPLE_OK = 62;
    public static final int MEMBER_ADD = 63;
    public static final int MEMBER_PROMOTE = 64;
    public static final int MEMBER_REMOVE = 65;
    public static final int MEMBER_OK = 66;
    public static final int FOUND_PREPARE = 67;
    public static final int FOUND_COMMIT = 68;
    public static final int FOUND_ABORT = 69;
    public static final int FOUND_OK = 70;
    public static final int SETTING_SET = 71;
    public static final int SETTING_OK = 72;
    public static final int GROUP_LIST = 73;
    public static final int GROUP_INFO = 74;
    public static final int LEADER_TRANSFER = 75;
    public static final int LEADER_TRANSFER_OK = 76;

    /** The last client frame type. */
    public static final int LAST_CLIENT = 76;

    private static final String[] NAMES = {
        "CLIENT_HELLO",
        "SERVER_HELLO",
        "ERROR",
        "REDIRECT",
        "TOPIC_CREATE",
        "TOPIC_CREATE_OK",
        "ACL_CHANGE",
        "RETIRED_23",
        "ACL_LIST",
        "ACL_OK",
        "ACL_RULE",
        "BEGIN",
        "BEGIN_OK",
        "PUBLISH",
        "PUBLISH_OK",
        "COMMIT",
        "COMMIT_OK",
        "ROLLBACK",
        "ROLLBACK_OK",
        "PREPARE",
        "PREPARE_OK",
        "SUBSCRIBE",
        "SUBSCRIBE_OK",
        "MESSAGE",
        "BATCH",
        "ACK",
        "SEEK",
        "SEEK_OK",
        "PING",
        "PONG",
        "TOPIC_LIST",
        "TOPIC_INFO",
        "TOPIC_DROP",
        "TOPIC_DROP_OK",
        "TOPIC_ALTER",
        "TOPIC_ALTER_OK",
        "TOPIC_EXT",
        "TOPIC_EXT_OK",
        "EXT_COMMAND",
        "EXT_COMMAND_OK",
        "EXT_REJECTED",
        "HEALTH",
        "HEALTH_OK",
        "NODE_LIST",
        "NODE_LIST_OK",
        "SAMPLE",
        "SAMPLE_OK",
        "MEMBER_ADD",
        "MEMBER_PROMOTE",
        "MEMBER_REMOVE",
        "MEMBER_OK",
        "FOUND_PREPARE",
        "FOUND_COMMIT",
        "FOUND_ABORT",
        "FOUND_OK",
        "SETTING_SET",
        "SETTING_OK",
        "GROUP_LIST",
        "GROUP_INFO",
        "LEADER_TRANSFER",
        "LEADER_TRANSFER_OK",
    };

    private FrameType() {}

    /**
     * Tells whether a client may receive or send this type: a client type that is not retired.
     *
     * @param type the type byte
     * @return {@code true} for a client frame type
     */
    public static boolean isClient(int type) {
        return type >= FIRST_CLIENT && type <= LAST_CLIENT && type != RETIRED_23;
    }

    /**
     * The name of a type, for logs and messages.
     *
     * @param type the type byte
     * @return its name, or {@code TYPE_<n>} for a type that is not a client type
     */
    public static String name(int type) {
        if (type >= FIRST_CLIENT && type <= LAST_CLIENT) {
            return NAMES[type - FIRST_CLIENT];
        }

        return "TYPE_" + type;
    }
}
