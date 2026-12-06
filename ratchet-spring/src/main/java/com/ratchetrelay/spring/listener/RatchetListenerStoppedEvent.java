package com.ratchetrelay.spring.listener;

import java.util.Objects;
import java.util.Optional;
import org.springframework.context.ApplicationEvent;

/**
 * Published when a listener container stops. Its source is the container.
 */
public class RatchetListenerStoppedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /** Why a container stopped. */
    public enum Reason {

        /** {@code stop()} was called. */
        NORMAL,

        /** The error handler answered {@code STOP}, or the container could not subscribe. */
        ERROR,

        /** The subscription ended: its topic was dropped, or the server would not go on. */
        SUBSCRIPTION_ENDED
    }

    private final String listenerId;
    private final Reason reason;
    private final transient Throwable cause;

    /**
     * Makes one.
     *
     * @param source     the container
     * @param listenerId the container's listener id
     * @param reason     why it stopped
     * @param cause      the exception it stopped on, or {@code null}
     */
    public RatchetListenerStoppedEvent(
            Object source, String listenerId, Reason reason, Throwable cause) {
        super(source);
        this.listenerId = Objects.requireNonNull(listenerId, "listenerId");
        this.reason = Objects.requireNonNull(reason, "reason");
        this.cause = cause;
    }

    /**
     * The listener id of the container.
     *
     * @return the id
     */
    public String getListenerId() {
        return listenerId;
    }

    /**
     * Why the container stopped.
     *
     * @return the reason
     */
    public Reason getReason() {
        return reason;
    }

    /**
     * The exception the container stopped on.
     *
     * @return the exception; empty for {@link Reason#NORMAL}
     */
    public Optional<Throwable> getCause() {
        return Optional.ofNullable(cause);
    }

    @Override
    public String toString() {
        return "RatchetListenerStoppedEvent{"
                + listenerId
                + ", "
                + reason
                + (cause != null ? ", " + cause : "")
                + "}";
    }
}
