package com.ratchetrelay.client.internal.protocol;

import com.ratchetrelay.client.exception.ErrorCode;

/**
 * Maps the codes of an {@code ERROR} frame ({@code rr_net_error_code_t}) to {@link ErrorCode}.
 */
public final class WireErrorCodes {

    /** The codes 1 to 43 in wire order: index {@code n - 1} holds code {@code n}. */
    private static final ErrorCode[] BY_CODE = {
        ErrorCode.BAD_REQUEST,
        ErrorCode.DENIED,
        ErrorCode.TOPIC_EXISTS,
        ErrorCode.NO_LEADER,
        ErrorCode.TOO_MANY_CONNECTIONS,
        ErrorCode.BUSY,
        ErrorCode.INTERNAL,
        ErrorCode.ACL_VERSION,
        ErrorCode.NOT_FOUND,
        ErrorCode.LIMIT,
        ErrorCode.UNKNOWN_TOPIC,
        ErrorCode.MESSAGE_TOO_LARGE,
        ErrorCode.TXN_TOO_LARGE,
        ErrorCode.TXN_ABORTED,
        ErrorCode.TXN_UNKNOWN,
        ErrorCode.TXN_COMMITTED,
        ErrorCode.UNKNOWN_SUBSCRIPTION,
        ErrorCode.CURSOR_BEHIND_RETENTION,
        ErrorCode.TOPIC_DELETED,
        ErrorCode.TOPIC_VERSION,
        ErrorCode.CONFIRM_REQUIRED,
        ErrorCode.CONFLICT,
        ErrorCode.EXT_MISSING,
        ErrorCode.EXT_UNKNOWN_OP,
        ErrorCode.EXT_FAILED,
        ErrorCode.NOT_ACCEPTING,
        ErrorCode.MEMBER_EXISTS,
        ErrorCode.NOT_MEMBER,
        ErrorCode.NOT_CAUGHT_UP,
        ErrorCode.MEMBER_IS_LEADER,
        ErrorCode.MEMBER_ID_CONFLICT,
        ErrorCode.FORMING,
        ErrorCode.NOT_FORMING,
        ErrorCode.SELF_NOT_IN_LIST,
        ErrorCode.FOUND_MISMATCH,
        ErrorCode.MIN_VOTERS_FLOOR,
        ErrorCode.MIN_VOTERS_ABOVE,
        ErrorCode.TXN_GROUPS,
        ErrorCode.GROUP_EXISTS,
        ErrorCode.NOT_VOTER,
        ErrorCode.NO_CANDIDATE,
        ErrorCode.FOUNDED,
        ErrorCode.STOPPING,
    };

    private WireErrorCodes() {}

    /**
     * The code for a wire number.
     *
     * @param code the number of an {@code ERROR} frame
     * @return its code, {@link ErrorCode#UNKNOWN} for a number this client does not know
     */
    public static ErrorCode fromWire(int code) {
        if (code >= 1 && code <= BY_CODE.length) {
            return BY_CODE[code - 1];
        }

        return ErrorCode.UNKNOWN;
    }

    /**
     * The wire number of a code.
     *
     * @param code a code other than {@link ErrorCode#UNKNOWN}
     * @return its number
     */
    public static int toWire(ErrorCode code) {
        for (int i = 0; i < BY_CODE.length; i++) {
            if (BY_CODE[i] == code) {
                return i + 1;
            }
        }

        throw new IllegalArgumentException("no wire number for " + code);
    }
}
