package com.ratchetrelay.client.internal.protocol;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * The headers of a message: an unmodifiable map that keeps the names as sent and in the order sent,
 * and looks names up ignoring ASCII case ({@code get("trace")} finds {@code Trace}), as the server
 * compares them. No two names differ only in case. The values are kept, not copied.
 *
 * <p>{@link #equals} compares names without case and values by content, so it is not symmetric with
 * the {@code equals} of a map that compares otherwise, as for a {@code TreeMap} with {@code
 * String.CASE_INSENSITIVE_ORDER}.
 */
public final class HeaderMap extends AbstractMap<String, byte[]> {

    /** No header. */
    public static final HeaderMap EMPTY = new HeaderMap(new String[0], new byte[0][]);

    private final String[] names;
    private final byte[][] values;
    private final Set<Map.Entry<String, byte[]>> entries = new Entries();

    /** {@code names} has no two that are {@link #sameName}; both arrays are kept. */
    HeaderMap(String[] names, byte[][] values) {
        this.names = names;
        this.values = values;
    }

    /** Whether two names are equal ignoring the case of the ASCII letters. */
    static boolean sameName(String a, String b) {
        if (a.length() != b.length()) {
            return false;
        }

        for (int i = 0; i < a.length(); i++) {
            if (lower(a.charAt(i)) != lower(b.charAt(i))) {
                return false;
            }
        }

        return true;
    }

    private static char lower(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }

    private int indexOf(Object key) {
        if (key instanceof String) {
            String name = (String) key;

            for (int i = 0; i < names.length; i++) {
                if (sameName(names[i], name)) {
                    return i;
                }
            }
        }

        return -1;
    }

    @Override
    public byte[] get(Object key) {
        int i = indexOf(key);
        return i < 0 ? null : values[i];
    }

    @Override
    public boolean containsKey(Object key) {
        return indexOf(key) >= 0;
    }

    @Override
    public int size() {
        return names.length;
    }

    @Override
    public boolean isEmpty() {
        return names.length == 0;
    }

    @Override
    public Set<Map.Entry<String, byte[]>> entrySet() {
        return entries;
    }

    /** Equal to a map of the same size that holds each name, in any case, with the same bytes. */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof Map)) {
            return false;
        }

        Map<?, ?> other = (Map<?, ?>) o;

        if (other.size() != names.length) {
            return false;
        }

        for (int i = 0; i < names.length; i++) {
            Object v = other.get(names[i]);

            if (!(v instanceof byte[]) || !Arrays.equals(values[i], (byte[]) v)) {
                return false;
            }
        }

        return true;
    }

    @Override
    public int hashCode() {
        int h = 0;

        for (int i = 0; i < names.length; i++) {
            int nameHash = 0;

            for (int j = 0; j < names[i].length(); j++) {
                nameHash = nameHash * 31 + lower(names[i].charAt(j));
            }

            h += nameHash ^ Arrays.hashCode(values[i]);
        }

        return h;
    }

    /** The names and the size of each value; never a value itself. */
    @Override
    public String toString() {
        StringBuilder b = new StringBuilder("{");

        for (int i = 0; i < names.length; i++) {
            if (i > 0) {
                b.append(", ");
            }

            b.append(names[i]).append('=').append(values[i].length).append(" bytes");
        }

        return b.append('}').toString();
    }

    private final class Entries extends AbstractSet<Map.Entry<String, byte[]>> {
        @Override
        public Iterator<Map.Entry<String, byte[]>> iterator() {
            return new Iterator<Map.Entry<String, byte[]>>() {
                private int next;

                @Override
                public boolean hasNext() {
                    return next < names.length;
                }

                @Override
                public Map.Entry<String, byte[]> next() {
                    if (next >= names.length) {
                        throw new NoSuchElementException();
                    }

                    int i = next++;
                    return new AbstractMap.SimpleImmutableEntry<>(names[i], values[i]);
                }
            };
        }

        @Override
        public int size() {
            return names.length;
        }
    }
}
