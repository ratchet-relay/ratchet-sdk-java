package com.ratchetrelay.client.internal.protocol;

import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestWatcher;

/**
 * Logs a failed protocol test with its client protocol version, read from its {@code protocol-N}
 * tag, so that a failure says which version broke. Each {@code ClientProtocol<N>} annotation adds it.
 */
public final class ProtocolFailureLog implements TestWatcher {

    private static final System.Logger LOG = System.getLogger(ProtocolFailureLog.class.getName());

    @Override
    public void testFailed(ExtensionContext context, Throwable cause) {
        LOG.log(
                System.Logger.Level.ERROR,
                message(
                        context.getTags(),
                        context.getRequiredTestClass().getSimpleName()
                                + "."
                                + context.getRequiredTestMethod().getName(),
                        cause));
    }

    /** The log line: {@code client protocol N: Class.method failed: cause}. */
    static String message(Set<String> tags, String test, Throwable cause) {
        String versions =
                tags.stream()
                        .filter(t -> t.startsWith("protocol-"))
                        .map(t -> t.substring("protocol-".length()))
                        .sorted()
                        .collect(Collectors.joining(", "));
        return "client protocol " + versions + ": " + test + " failed: " + cause;
    }
}
