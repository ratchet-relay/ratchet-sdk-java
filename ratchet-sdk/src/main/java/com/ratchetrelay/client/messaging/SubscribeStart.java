package com.ratchetrelay.client.messaging;

/**
 * Where a subscription starts when its name has no usable place: a name never used, or one whose
 * next message retention deleted. Set with {@link SubscribeOptions.Builder#start(SubscribeStart)}.
 *
 * <p>A name with a usable place resumes after its last ack whatever the start. {@link #EARLIEST}
 * and {@link #LATEST} skip the messages retention deleted without telling the application (the SDK
 * logs a WARNING when it moves a subscription that fell behind while open or reconnecting): choose
 * them only when that gap is acceptable. Moving the place can be refused with {@code BUSY}
 * (retryable); {@link com.ratchetrelay.client.RatchetClient#subscribe(String, String,
 * SubscribeOptions)} tries it again until the request timeout has passed.
 */
public enum SubscribeStart {

    /**
     * The default. A new name starts at the first message left in the topic. A place behind
     * retention is refused: {@code subscribe} throws a {@code ServerException} with {@code
     * CURSOR_BEHIND_RETENTION}, and a subscription that falls behind while open ends with a {@link
     * com.ratchetrelay.client.exception.SubscriptionEndedException}.
     */
    RESUME,

    /**
     * A new name starts at the first message left in the topic. A place behind retention moves to
     * the first message left, at the open, at a reconnect, and when the subscription falls behind
     * while open: it goes on instead of ending.
     */
    EARLIEST,

    /**
     * A new name starts after the last message: only messages published after the open come. When
     * another consumer of the name is open, this one waits as a standby at that consumer's place
     * instead. A place behind retention moves after the last message, at the open, at a reconnect,
     * and when the subscription falls behind while open: it goes on instead of ending. A reconnect
     * otherwise resumes after the last ack, so messages published while it was away still come.
     */
    LATEST
}
