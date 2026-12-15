package com.ratchetrelay.client.exception;

/**
 * The server refused a request.
 */
public final class ServerException extends RatchetException {

    private static final long serialVersionUID = 1L;

    private final ErrorCode errorCode;
    private final int rawCode;

    /**
     * Makes an exception for an error the server sent.
     *
     * @param errorCode the code, {@link ErrorCode#UNKNOWN} for a code this client does not know
     * @param rawCode   the number the server sent
     * @param message   what was refused
     */
    public ServerException(ErrorCode errorCode, int rawCode, String message) {
        super(message + ": " + errorCode + " (" + rawCode + ")");

        if (errorCode == null) {
            throw new NullPointerException("errorCode");
        }

        this.errorCode = errorCode;
        this.rawCode = rawCode;
    }

    /**
     * The code the server sent.
     *
     * @return the code, {@link ErrorCode#UNKNOWN} for a code this client does not know
     */
    public ErrorCode errorCode() {
        return errorCode;
    }

    /**
     * The number the server sent, also for {@link ErrorCode#UNKNOWN}.
     *
     * @return the code number
     */
    public int rawCode() {
        return rawCode;
    }

    /**
     * {@code true} for the codes the server marks as worth a retry: {@code NO_LEADER}, {@code BUSY},
     * {@code NOT_ACCEPTING}, {@code NOT_CAUGHT_UP}, {@code MEMBER_IS_LEADER}, {@code FORMING},
     * {@code FOUNDED} and {@code STOPPING}. {@code NO_LEADER}, {@code BUSY} and {@code STOPPING}
     * mean that the node did not take the request: sending it again is always safe. Also for
     * {@code NO_CANDIDATE}, which the server does not mark: the voters it waits for are often ready
     * a moment later.
     *
     * @return {@code true} when a retry may succeed
     */
    @Override
    public boolean isRetryable() {
        switch (errorCode) {
            case NO_LEADER:
            case BUSY:
            case NOT_ACCEPTING:
            case NOT_CAUGHT_UP:
            case MEMBER_IS_LEADER:
            case FORMING:
            case NO_CANDIDATE:
            case FOUNDED:
            case STOPPING:
                return true;
            default:
                return false;
        }
    }
}
