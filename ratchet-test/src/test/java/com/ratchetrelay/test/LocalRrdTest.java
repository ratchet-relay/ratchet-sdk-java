package com.ratchetrelay.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Finding the binaries; no server runs here (the e2e module runs one). */
class LocalRrdTest {

    private static final String[] PROPERTIES = {
        "ratchet.rrd", "ratchet.certgen", "ratchet.protobuf", "ratchet.server"
    };

    @AfterEach
    void clear() {
        for (String p : PROPERTIES) {
            System.clearProperty(p);
        }
    }

    @Test
    void withoutPropertiesNothingIsAvailableAndStartSaysWhatToSet() {
        clear();
        assertFalse(LocalRrd.isAvailable());
        assertFalse(LocalRrd.isProtobufAvailable());
        IllegalStateException e = assertThrows(IllegalStateException.class, LocalRrd::start);
        assertTrue(
                e.getMessage().contains("-Dratchet.rrd")
                        && e.getMessage().contains("-Dratchet.server"),
                e.getMessage());
        IllegalStateException p = assertThrows(IllegalStateException.class, LocalRrd::withProtobuf);
        assertTrue(p.getMessage().contains("-Dratchet.protobuf"), p.getMessage());
        assertThrows(IllegalStateException.class, () -> LocalCluster.startForming(3));
    }

    @Test
    void aServerFolderGivesEveryBinary(@TempDir Path server) throws IOException {
        executable(server.resolve("build/rrd"));
        executable(server.resolve("build/tools/rr_certgen"));
        System.setProperty("ratchet.server", server.toString());
        assertTrue(LocalRrd.isAvailable());
        assertFalse(LocalRrd.isProtobufAvailable());

        Path so = server.resolve("build/src/extension/rr_protobuf/rr_protobuf.so");
        Files.createDirectories(so.getParent());
        Files.createFile(so);
        assertTrue(LocalRrd.isProtobufAvailable());
        assertEquals(
                Map.of("extensions", Map.of("extension", so.toAbsolutePath().toString())),
                LocalRrd.withProtobuf());
    }

    @Test
    void aPropertyWinsOverTheServerFolder(@TempDir Path dir) throws IOException {
        executable(dir.resolve("server/build/rrd"));
        executable(dir.resolve("server/build/tools/rr_certgen"));
        System.setProperty("ratchet.server", dir.resolve("server").toString());
        System.setProperty("ratchet.rrd", dir.resolve("elsewhere/rrd").toString());
        assertFalse(LocalRrd.isAvailable(), "ratchet.rrd names a file that is not there");
        IllegalStateException e = assertThrows(IllegalStateException.class, LocalRrd::start);
        assertTrue(
                e.getMessage().contains(dir.resolve("elsewhere/rrd").toString()), e.getMessage());

        executable(dir.resolve("elsewhere/rrd"));
        assertTrue(LocalRrd.isAvailable());
    }

    @Test
    void settingsAreTriples() {
        assertEquals(
                Map.of("a", Map.of("k", "v", "k2", "v2"), "b", Map.of("x", "y")),
                LocalRrd.settings("a", "k", "v", "a", "k2", "v2", "b", "x", "y"));
    }

    private static void executable(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Files.createFile(file);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }
}
