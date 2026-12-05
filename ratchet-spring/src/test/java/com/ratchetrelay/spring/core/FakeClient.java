package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.admin.Admin;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.admin.Topics;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * A {@link RatchetClient} with only {@code admin().topics().get/create}, for tests without a server:
 * every other call throws. Records the calls as "get NAME" and "create NAME".
 */
public final class FakeClient {

    /** The calls so far. */
    public final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    /** Answers {@code get}; default: no topic. */
    public volatile Function<String, Optional<TopicInfo>> get = name -> Optional.empty();
    /** Answers {@code create}; default: null (the admin ignores the result). */
    public volatile BiFunction<String, TopicOptions, TopicInfo> create = (name, options) -> null;

    private final RatchetClient client;

    public FakeClient() {
        Topics topics = proxy(Topics.class, (name, args) -> {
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
        Admin admin = proxy(Admin.class, (name, args) -> {
            if (name.equals("topics")) {
                return topics;
            }
            throw new UnsupportedOperationException(name);
        });
        client = proxy(RatchetClient.class, (name, args) -> {
            if (name.equals("admin")) {
                return admin;
            }
            if (name.equals("close")) {
                return null;
            }
            throw new UnsupportedOperationException(name);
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
        Object proxy = Proxy.newProxyInstance(FakeClient.class.getClassLoader(), new Class<?>[] { type },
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
