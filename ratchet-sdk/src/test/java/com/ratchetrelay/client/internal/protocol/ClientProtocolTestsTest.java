package com.ratchetrelay.client.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.annotation.Annotation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * The guard of the protocol tests (see "Protocol versions" in the repository's CLAUDE.md): every
 * {@code ClientProtocol<N>} annotation and {@code ClientProtocol<N>Test} class is of a version the
 * SDK supports, every annotation tags {@code protocol-N} and logs failures, and every codec test
 * carries a version.
 */
class ClientProtocolTestsTest {

    private static final Pattern ANNOTATION = Pattern.compile("ClientProtocol(\\d+)");
    private static final Pattern VERSION_TEST = Pattern.compile("ClientProtocol(\\d+)Test");

    @Test
    void everyProtocolTestIsOfASupportedVersion() throws Exception {
        List<String> problems = new ArrayList<>();

        for (Class<?> c : testClasses()) {
            String name = c.getSimpleName();
            Matcher annotation = ANNOTATION.matcher(name);
            Matcher versionTest = VERSION_TEST.matcher(name);

            if (c.isAnnotation() && annotation.matches()) {
                int n = Integer.parseInt(annotation.group(1));
                checkSupported(name, n, problems);
                Tag tag = c.getAnnotation(Tag.class);

                if (tag == null || !tag.value().equals("protocol-" + n)) {
                    problems.add(name + " must carry @Tag(\"protocol-" + n + "\")");
                }

                ExtendWith extend = c.getAnnotation(ExtendWith.class);

                if (extend == null
                        || !Arrays.asList(extend.value()).contains(ProtocolFailureLog.class)) {
                    problems.add(name + " must carry @ExtendWith(ProtocolFailureLog.class)");
                }
            } else if (versionTest.matches()) {
                int n = Integer.parseInt(versionTest.group(1));
                checkSupported(name, n, problems);

                if (!versions(c).contains(n)) {
                    problems.add(name + " must carry @ClientProtocol" + n);
                }
            } else if ((name.endsWith("FramesTest") || name.equals("FrameCodecTest"))
                    && versions(c).isEmpty()) {
                problems.add(name + " is a codec test: it must carry a @ClientProtocol<N>");
            }
        }

        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void theFailureLogNamesTheVersion() {
        assertEquals(
                "client protocol 1: AdminFramesTest.topicDropOk failed: java.lang.AssertionError:"
                        + " bad",
                ProtocolFailureLog.message(
                        new HashSet<>(Arrays.asList("protocol-1", "other")),
                        "AdminFramesTest.topicDropOk",
                        new AssertionError("bad")));
    }

    private static void checkSupported(String name, int n, List<String> problems) {
        if (n < Protocol.CLIENT_VERSION_OLDEST || n > Protocol.CLIENT_VERSION) {
            problems.add(
                    name
                            + " is of client protocol "
                            + n
                            + ", outside the supported "
                            + Protocol.CLIENT_VERSION_OLDEST
                            + " to "
                            + Protocol.CLIENT_VERSION
                            + ": delete it with that version");
        }
    }

    /** The versions of the {@code ClientProtocol<N>} annotations on a class. */
    private static List<Integer> versions(Class<?> c) {
        List<Integer> out = new ArrayList<>();

        for (Annotation a : c.getAnnotations()) {
            Matcher m = ANNOTATION.matcher(a.annotationType().getSimpleName());

            if (m.matches()) {
                out.add(Integer.parseInt(m.group(1)));
            }
        }

        return out;
    }

    /** Every top-level class compiled from the test sources of this module. */
    private static List<Class<?>> testClasses() throws Exception {
        Path root =
                Paths.get(
                        ClientProtocolTestsTest.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI());
        List<String> names;

        try (Stream<Path> files = Files.walk(root)) {
            names =
                    files.map(p -> root.relativize(p).toString())
                            .filter(p -> p.endsWith(".class") && !p.contains("$"))
                            .map(p -> p.substring(0, p.length() - 6).replace('/', '.'))
                            .filter(p -> !p.equals("module-info"))
                            .collect(Collectors.toList());
        }

        List<Class<?>> out = new ArrayList<>();
        ClassLoader loader = ClientProtocolTestsTest.class.getClassLoader();

        for (String n : names) {
            out.add(Class.forName(n, false, loader));
        }

        assertTrue(out.size() > 10, "found the test classes in " + root);
        return out;
    }
}
