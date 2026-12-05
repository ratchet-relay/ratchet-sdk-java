package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.messaging.Session;

/**
 * Hands out {@link Session}s for transactions. {@link RatchetTemplate} and {@link RatchetTransactionManager}
 * share one: a transaction is bound to the thread under its session factory, so a template joins only the
 * transactions of its own factory.
 */
public interface RatchetSessionFactory {

    /**
     * A session to use from one thread. Close it when done; a factory may then keep it for the next caller.
     *
     * @return a session with no open transaction
     */
    Session createSession();

    /**
     * The client the sessions come from; {@link RatchetTemplate} sends outside a transaction through it.
     *
     * @return the client
     */
    RatchetClient getClient();
}
