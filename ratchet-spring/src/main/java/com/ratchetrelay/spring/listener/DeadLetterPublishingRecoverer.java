package com.ratchetrelay.spring.listener;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import org.springframework.core.log.LogAccessor;

/**
 * Publishes the deliveries whose retries are used up to a dead-letter topic, then skips them.
 *
 * <p>Each value goes out unchanged with its own message id, in one {@link Session} transaction per
 * failure, so the publish is confirmed and a repeat (after a restart, say) is dropped as a duplicate by
 * the server. The topic must exist: create it with a {@code RatchetTopic} bean. Messages have no
 * headers yet, so the failure's context (exception, attempts, source topic and sequence) goes only to
 * the log, at ERROR. When the publish fails the answer is {@code STOP}: the container stops without
 * acking, and nothing is lost.
 */
public class DeadLetterPublishingRecoverer implements DeliveryRecoverer {

    private static final LogAccessor LOG = new LogAccessor(DeadLetterPublishingRecoverer.class);

    private final RatchetClient client;
    private final Function<ListenerFailure, String> topic;
    private final ReentrantLock lock = new ReentrantLock();
    private Session session;

    /**
     * Publishes to {@code <topic>.dlt}, the source topic's name with {@code .dlt} added.
     *
     * @param client the client
     */
    public DeadLetterPublishingRecoverer(RatchetClient client) {
        this(client, failure -> failure.container().getTopic() + ".dlt");
    }

    /**
     * Publishes to the topic a function picks.
     *
     * @param client the client
     * @param topic  picks the dead-letter topic of a failure
     */
    public DeadLetterPublishingRecoverer(
            RatchetClient client, Function<ListenerFailure, String> topic) {
        this.client = Objects.requireNonNull(client, "client");
        this.topic = Objects.requireNonNull(topic, "topic");
    }

    @Override
    public ErrorDecision recover(ListenerFailure failure) {
        String target;

        try {
            target = Objects.requireNonNull(topic.apply(failure), "dead-letter topic");
        } catch (RuntimeException e) {
            LOG.error(e, () -> "Could not pick the dead-letter topic of " + failure);
            return ErrorDecision.STOP;
        }

        RatchetListenerContainer container = failure.container();
        lock.lock();

        try {
            if (session == null) {
                session = client.openSession();
            }

            session.begin();

            for (IncomingMessage delivery : failure.deliveries()) {
                session.publish(target, OutgoingMessage.of(delivery.messageId(), delivery.value()));
            }

            session.commit();
        } catch (RuntimeException e) {
            closeSession();
            LOG.error(
                    e,
                    () ->
                            "Could not publish to the dead-letter topic "
                                    + target
                                    + "; stopping "
                                    + failure);
            return ErrorDecision.STOP;
        } finally {
            lock.unlock();
        }

        for (IncomingMessage delivery : failure.deliveries()) {
            LOG.error(
                    failure.exception(),
                    () ->
                            "Sent a delivery to the dead-letter topic "
                                    + target
                                    + " after "
                                    + failure.attempts()
                                    + (failure.attempts() == 1 ? " attempt" : " attempts")
                                    + ": topic "
                                    + container.getTopic()
                                    + ", subscription "
                                    + container.getSubscription()
                                    + ", sequence "
                                    + delivery.sequence()
                                    + ", message id "
                                    + delivery.messageId());
        }

        return ErrorDecision.SKIP;
    }

    private void closeSession() {
        if (session != null) {
            try {
                session.close();
            } catch (RuntimeException e) {
                LOG.debug(e, "Could not close the dead-letter session");
            }

            session = null;
        }
    }
}
