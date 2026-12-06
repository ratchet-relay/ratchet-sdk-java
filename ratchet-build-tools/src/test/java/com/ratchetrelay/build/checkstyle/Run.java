package com.ratchetrelay.build.checkstyle;

import com.puppycrawl.tools.checkstyle.Checker;
import com.puppycrawl.tools.checkstyle.ConfigurationLoader;
import com.puppycrawl.tools.checkstyle.PropertiesExpander;
import com.puppycrawl.tools.checkstyle.api.AuditEvent;
import com.puppycrawl.tools.checkstyle.api.AuditListener;
import com.puppycrawl.tools.checkstyle.api.CheckstyleException;
import com.puppycrawl.tools.checkstyle.api.Configuration;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.xml.sax.InputSource;

/** Runs the standard's Checkstyle configuration on one source text. */
final class Run {

    private Run() {}

    /**
     * Checks a source text.
     *
     * @param dir a folder for the source file
     * @param source the text of a Java file
     * @return one entry per violation: "line key", as "7 blank.before"
     */
    static List<String> check(Path dir, String source) throws IOException, CheckstyleException {
        Path file = dir.resolve("Sample.java");
        Files.writeString(file, source, StandardCharsets.UTF_8);
        Configuration config;

        try (InputStream in = Run.class.getResourceAsStream("ratchet-checks.xml")) {
            config =
                    ConfigurationLoader.loadConfiguration(
                            new InputSource(in),
                            new PropertiesExpander(new Properties()),
                            ConfigurationLoader.IgnoredModulesOptions.OMIT);
        }

        Checker checker = new Checker();
        checker.setModuleClassLoader(Run.class.getClassLoader());
        checker.configure(config);
        List<String> found = new ArrayList<>();
        checker.addListener(new Collector(found));

        try {
            checker.process(List.of(new File(file.toString())));
        } finally {
            checker.destroy();
        }

        return found;
    }

    /** Keeps each violation as "line key". */
    private static final class Collector implements AuditListener {

        private final List<String> found;

        Collector(List<String> found) {
            this.found = found;
        }

        @Override
        public void addError(AuditEvent event) {
            found.add(event.getLine() + " " + event.getViolation().getKey());
        }

        @Override
        public void addException(AuditEvent event, Throwable throwable) {
            throw new AssertionError("Checkstyle failed on " + event.getFileName(), throwable);
        }

        @Override
        public void auditStarted(AuditEvent event) {}

        @Override
        public void auditFinished(AuditEvent event) {}

        @Override
        public void fileStarted(AuditEvent event) {}

        @Override
        public void fileFinished(AuditEvent event) {}
    }
}
