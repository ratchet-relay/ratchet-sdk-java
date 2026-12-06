package com.ratchetrelay.client.internal.protocol;

import java.nio.charset.StandardCharsets;

/**
 * The name rules of the server, checked before a request is sent, and the text codec of names in
 * frames. The rules are the server's: {@code rr_topic_name_valid} ({@code src/core/topic_name.c}),
 * {@code rr_acl_principal_valid} and {@code rr_acl_topic_valid} ({@code src/format/acl_pattern.c}),
 * {@code rr_ext_name_valid} ({@code src/format/ext_payload.c}), the member host rule
 * ({@code src/net/client_found_frame.c}).
 */
public final class Names {

    private Names() {}

    /**
     * Checks a topic name: letters, digits, {@code .}, {@code _} and {@code -}, 1 to 255 bytes, not
     * starting with {@code .} or {@code __}. A data group name has the same rule.
     *
     * @param what what the name is, for the message
     * @param name the name
     * @return the name
     * @throws IllegalArgumentException when it breaks the rule
     */
    public static String topicName(String what, String name) {
        if (name == null) {
            throw new NullPointerException(what);
        }

        if (name.isEmpty() || name.length() > Protocol.TOPIC_NAME_MAX) {
            throw new IllegalArgumentException(
                    what
                            + " must have 1 to "
                            + Protocol.TOPIC_NAME_MAX
                            + " characters: '"
                            + name
                            + "'");
        }

        if (name.charAt(0) == '.' || name.startsWith("__")) {
            throw new IllegalArgumentException(
                    what + " must not start with '.' or '__': '" + name + "'");
        }

        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok =
                    (c >= 'a' && c <= 'z')
                            || (c >= 'A' && c <= 'Z')
                            || (c >= '0' && c <= '9')
                            || c == '.'
                            || c == '_'
                            || c == '-';

            if (!ok) {
                throw new IllegalArgumentException(
                        what + " may hold only letters, digits, '.', '_' and '-': '" + name + "'");
            }
        }

        return name;
    }

    /**
     * Checks a principal pattern: printable ASCII without spaces, 1 to 2048 bytes, {@code *} only as
     * the last character.
     *
     * @param pattern the pattern
     * @return the pattern
     * @throws IllegalArgumentException when it breaks the rule
     */
    public static String principalPattern(String pattern) {
        return pattern("principal pattern", pattern, Protocol.ACL_PRINCIPAL_MAX);
    }

    /**
     * Checks a topic pattern: printable ASCII without spaces, 1 to 256 bytes, {@code *} only as the
     * last character.
     *
     * @param pattern the pattern
     * @return the pattern
     * @throws IllegalArgumentException when it breaks the rule
     */
    public static String topicPattern(String pattern) {
        return pattern("topic pattern", pattern, Protocol.ACL_TOPIC_MAX);
    }

    /**
     * Checks an extension name: lowercase letters, digits and {@code _}, 1 to 63 bytes.
     *
     * @param name the name
     * @return the name
     * @throws IllegalArgumentException when it breaks the rule
     */
    public static String extensionName(String name) {
        if (name == null) {
            throw new NullPointerException("extension name");
        }

        if (name.isEmpty() || name.length() > Protocol.EXT_NAME_MAX) {
            throw new IllegalArgumentException(
                    "an extension name must have 1 to "
                            + Protocol.EXT_NAME_MAX
                            + " characters: '"
                            + name
                            + "'");
        }

        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);

            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_')) {
                throw new IllegalArgumentException(
                        "an extension name may hold only lowercase letters, digits and '_': '"
                                + name
                                + "'");
            }
        }

        return name;
    }

    private static String pattern(String what, String pattern, int max) {
        if (pattern == null) {
            throw new NullPointerException(what);
        }

        if (pattern.isEmpty() || pattern.length() > max) {
            throw new IllegalArgumentException(
                    "a " + what + " must have 1 to " + max + " characters");
        }

        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);

            if (c < 0x21 || c > 0x7E) {
                throw new IllegalArgumentException(
                        "a "
                                + what
                                + " may hold only printable ASCII without spaces: '"
                                + pattern
                                + "'");
            }

            if (c == '*' && i != pattern.length() - 1) {
                throw new IllegalArgumentException(
                        "'*' may only end a " + what + ": '" + pattern + "'");
            }
        }

        return pattern;
    }

    /**
     * Checks the host of a member address as founding and membership frames carry it
     * ({@code host_char_ok} in {@code src/net/client_found_frame.c}): 1 to {@link Protocol#HOST_MAX}
     * bytes of letters, digits, {@code .}, {@code -}, {@code :} and {@code _}; an IPv6 address
     * without brackets.
     *
     * @param host the host, as {@link com.ratchetrelay.client.NodeAddress#host()} gives it
     * @return the host
     * @throws IllegalArgumentException when it breaks the rule
     */
    public static String memberHost(String host) {
        if (host.isEmpty() || host.length() > Protocol.HOST_MAX) {
            throw new IllegalArgumentException(
                    "a member host must have 1 to " + Protocol.HOST_MAX + " bytes: '" + host + "'");
        }

        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean ok =
                    (c >= 'a' && c <= 'z')
                            || (c >= 'A' && c <= 'Z')
                            || (c >= '0' && c <= '9')
                            || c == '.'
                            || c == '-'
                            || c == ':'
                            || c == '_';

            if (!ok) {
                throw new IllegalArgumentException(
                        "a member host has only letters, digits, '.', '-', ':' and '_': '"
                                + host
                                + "'");
            }
        }

        return host;
    }

    /** The bytes of a name that passed a check above: ASCII. */
    static byte[] bytes(String name) {
        return name.getBytes(StandardCharsets.US_ASCII);
    }

    /** A name read from a frame. */
    static String text(byte[] body, int at, int length) {
        return new String(body, at, length, StandardCharsets.UTF_8);
    }
}
