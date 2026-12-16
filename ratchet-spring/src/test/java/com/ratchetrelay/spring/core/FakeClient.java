package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.admin.Admin;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.admin.Topics;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.PublishResult;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.Subscription;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * A {@link RatchetClient} with only {@code admin().topics().get/create}, {@code subscribe},
 * {@code send} and {@code openSession}, for tests without a server: every other call throws. Records
 * the calls as "get NAME", "create NAME", "subscribe TOPIC/NAME", "send TOPIC MESSAGE-ID", and the
 * session's as "begin", "publish TOPIC MESSAGE-ID", "commit", "rollback", "close". A session tracks
 * whether a transaction is open, as the SDK's does.
 */
public final class FakeClient {

    /** The calls so far. */
    public final List<String> calls = Collections.synchronizedList(new ArrayList<>());

    /** Answers {@code get}; default: no topic. */
    public volatile Function<String, Optional<TopicInfo>> get = name -> Optional.empty();

    /** Answers {@code create}; default: null (the admin ignores the result). */
    public volatile BiFunction<String, TopicOptions, TopicInfo> create = (name, options) -> null;

    /** Answers {@code subscribe(topic, name, options)}; default: a new {@link FakeSubscription}. */
    public volatile BiFunction<String, String, Subscription> subscribe = FakeSubscription::new;

    /** The subscriptions handed out, in order. */
    public final List<Subscription> subscriptions = Collections.synchronizedList(new ArrayList<>());

    /** Thrown by the session's commit when set. */
    public volatile RuntimeException commitFailure;

    /** Thrown by the session's publish when set; the transaction ends, as in the SDK. */
    public volatile RuntimeException publishFailure;

    /** The answer of the session's publish. */
    public volatile PublishResult publishResult = PublishResult.PUBLISHED;

    /** The values of {@code send} and of the sessions' publishes, in order. */
    public final List<byte[]> values = Collections.synchronizedList(new ArrayList<>());

    /** How many sessions {@code openSession} made. */
    public final AtomicInteger sessionsOpened = new AtomicInteger();

    private final RatchetClient client;

    public FakeClient() {
        Topics topics =
                proxy(
                        Topics.class,
                        (name, args) -> {
                            if (name.equals("get")) {
                                calls.add("get " + args[0]);
                                return get.apply((String) args[0]);
                            }

                            if (name.equals("create")) {
                                calls.add("create " + args[0]);
                                return create.apply((String) args[0], (TopicOptions) args[1]);
                            }

                            throw new UnsupportedOperationException(name);
                        });
        Admin admin =
                proxy(
                        Admin.class,
                        (name, args) -> {
                            if (name.equals("topics")) {
                                return topics;
                            }

                            throw new UnsupportedOperationException(name);
                        });
        client =
                proxy(
                        RatchetClient.class,
                        (name, args) -> {
                            if (name.equals("admin")) {
                                return admin;
                            }

                            if (name.equals("close")) {
                                return null;
                            }

                            if (name.equals("subscribe")) {
                                calls.add("subscribe " + args[0] + "/" + args[1]);
                                Subscription sub =
                                        subscribe.apply((String) args[0], (String) args[1]);
                                subscriptions.add(sub);
                                return sub;
                            }

                            if (name.equals("openSession")) {
                                sessionsOpened.incrementAndGet();
                                return session();
                            }

                            if (name.equals("send")) {
                                OutgoingMessage message = (OutgoingMessage) args[1];
                                calls.add("send " + args[0] + " " + message.id());
                                values.add(message.value());
                                return null;
                            }

                            throw new UnsupportedOperationException(name);
                        });
    }

    private Session session() {
        AtomicBoolean open = new AtomicBoolean();
        return proxy(
                Session.class,
                (name, args) -> {
                    switch (name) {
                        case "begin":
                            if (open.getAndSet(true)) {
                                throw new IllegalStateException("a transaction is open");
                            }

                            calls.add(name);
                            return null;
                        case "rollback":
                        case "close":
                            open.set(false);
                            calls.add(name);
                            return null;
                        case "isInTransaction":
                            return open.get();
                        case "publish":
                            if (!open.get()) {
                                throw new IllegalStateException("no transaction");
                            }

                            OutgoingMessage message = (OutgoingMessage) args[1];
                            calls.add("publish " + args[0] + " " + message.id());
                            RuntimeException publishError = publishFailure;

                            if (publishError != null) {
                                open.set(false);
                                throw publishError;
                            }

                            values.add(message.value());
                            return publishResult;
                        case "commit":
                            calls.add("commit");
                            open.set(false);
                            RuntimeException failure = commitFailure;

                            if (failure != null) {
                                throw failure;
                            }

                            return null;
                        default:
                            throw new UnsupportedOperationException(name);
                    }
                });
    }

    /** The client. */
    public RatchetClient client() {
        return client;
    }

    private interface Handler {
        Object handle(String name, Object[] args);
    }

    private static <T> T proxy(Class<T> type, Handler handler) {
        Object proxy =
                Proxy.newProxyInstance(
                        FakeClient.class.getClassLoader(),
                        new Class<?>[] {type},
                        (self, method, args) -> {
                            switch (method.getName()) {
                                case "toString":
                                    return "Fake" + type.getSimpleName();
                                case "hashCode":
                                    return System.identityHashCode(self);
                                case "equals":
                                    return self == args[0];
                                default:
                                    return handler.handle(method.getName(), args);
                            }
                        });
        return type.cast(proxy);
    }
}
