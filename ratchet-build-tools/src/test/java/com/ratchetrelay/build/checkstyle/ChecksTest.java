package com.ratchetrelay.build.checkstyle;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The three checks, run through the standard's configuration. Line numbers count from 1. */
class ChecksTest {

    @TempDir Path dir;

    private List<String> check(String source) throws Exception {
        return Run.check(dir, source);
    }

    @Test
    void aCleanFileHasNoViolation() throws Exception {
        String source =
                """
                // License header: a blank line may follow it.

                package p;

                /** The class. */
                class Sample {

                    /** A method. */
                    int f(int x) {
                        if (x > 0) {
                            return 1;
                        }

                        int y = x * 2;

                        // The loop.
                        for (int i = 0; i < y; i++) {
                            y--;
                        }

                        return y; // trailing comment

                    }
                }
                """;
        assertEquals(List.of(), check(source));
    }

    @Test
    void aStructureNeedsABlankLineBeforeAndAfter() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    void f(int x) {
                        int y = x;
                        while (y > 0) {
                            y--;
                        }
                        x = y;
                    }
                }
                """;
        assertEquals(List.of("6 blank.before", "8 blank.after"), check(source));
    }

    @Test
    void theStartAndEndOfABlockNeedNoBlankLine() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    void f(int x) {
                        if (x > 0) {
                            try {
                                g();
                            } finally {
                                g();
                            }
                        }
                    }

                    void g() {}
                }
                """;
        assertEquals(List.of(), check(source));
    }

    @Test
    void anElseChainIsOneStructure() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    int f(int x) {
                        if (x > 0) {
                            return 1;
                        } else if (x < 0) {
                            return -1;
                        } else {
                            x++;
                        }
                        return x;
                    }
                }
                """;
        assertEquals(List.of("11 blank.after"), check(source));
    }

    @Test
    void tryCatchFinallyAndDoWhileAreOneStructureEach() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    void f(int x) {
                        g();

                        try {
                            g();
                        } catch (RuntimeException e) {
                            g();
                        } finally {
                            g();
                        }

                        do {
                            x--;
                        } while (x > 0);

                        g();
                    }

                    void g() {}
                }
                """;
        assertEquals(List.of(), check(source));
    }

    @Test
    void aVariableJustAboveStillNeedsABlankLine() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    void f(int[] xs) {
                        int sum = 0;
                        for (int x : xs) {
                            sum += x;
                        }
                    }
                }
                """;
        assertEquals(List.of("6 blank.before"), check(source));
    }

    @Test
    void twoStructuresInARowShareOneBlankLine() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    void f(int x) {
                        if (x > 0) {
                            x--;
                        }

                        if (x < 0) {
                            x++;
                        }
                        if (x == 0) {
                            x = 1;
                        }
                    }
                }
                """;
        assertEquals(List.of("11 blank.after", "12 blank.before"), check(source));
    }

    @Test
    void caseLabelsAreNotAffectedButStatementsInACaseAre() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    int f(int x) {
                        switch (x) {
                            case 1:
                                if (x > 0) {
                                    return 1;
                                }
                                return 2;
                            case 2:
                                return 3;
                            default:
                                return 4;
                        }
                    }
                }
                """;
        assertEquals(List.of("9 blank.after"), check(source));
    }

    @Test
    void aSwitchExpressionIsNotAStatement() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    int f(int x) {
                        int y = 0;
                        int z =
                                switch (x) {
                                    case 1 -> 1;
                                    default -> 2;
                                };
                        return y + z;
                    }
                }
                """;
        assertEquals(List.of(), check(source));
    }

    @Test
    void theBlankLineGoesAboveTheCommentsOfAStructure() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    void f(int x) {
                        x++;

                        // Count down.
                        /* Twice. */
                        while (x > 0) {
                            x -= 2;
                        }
                    }

                    void g(int x) {
                        x++;
                        // Count down.
                        while (x > 0) {
                            x--;
                        }
                    }
                }
                """;
        assertEquals(List.of("17 blank.before"), check(source));
    }

    @Test
    void operatorsAtLineStartAreNotComments() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    int f(int a, int b) {
                        int x =
                                a
                                        * b;
                        if (x > 0) {
                            return x;
                        }

                        return 0;
                    }
                }
                """;
        assertEquals(List.of("8 blank.before"), check(source));
    }

    @Test
    void synchronizedAndLabeledStatementsAreChecked() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    synchronized void f(int[] xs) {
                        int n = 0;
                        outer:
                        for (int x : xs) {
                            n += x;
                        }
                        synchronized (this) {
                            n++;
                        }
                    }
                }
                """;
        assertEquals(List.of("6 blank.before", "9 blank.after", "10 blank.before"), check(source));
    }

    @Test
    void aCommentFollowedByABlankLineIsAViolation() throws Exception {
        String source =
                """
                package p;

                /** The class. */

                class Sample {
                    // A field.

                    int x;

                    /*
                     * A method.
                     */

                    void f() {}
                }
                """;
        assertEquals(List.of("3 comment.hugs", "6 comment.hugs", "12 comment.hugs"), check(source));
    }

    @Test
    void onlyTheLastLineOfACommentRunCounts() throws Exception {
        String source =
                """
                package p;

                class Sample {
                    // One.
                    // Two.
                    int x;

                    // Three.
                    // Four.

                    int y;
                }
                """;
        assertEquals(List.of("9 comment.hugs"), check(source));
    }

    @Test
    void javadocBeforeThePackageLineMustHugIt() throws Exception {
        String source =
                """
                /** The package. */

                package p;
                """;
        assertEquals(List.of("1 comment.hugs"), check(source));
    }

    @Test
    void varIsRefusedEverywhere() throws Exception {
        String source =
                """
                package p;

                import java.io.StringReader;
                import java.util.List;
                import java.util.function.BiFunction;

                class Sample {
                    void f(List<String> xs) throws Exception {
                        var a = 1;

                        for (var x : xs) {
                            x.length();
                        }

                        try (var r = new StringReader("")) {
                            r.read();
                        }

                        BiFunction<Integer, Integer, Integer> add = (var p, var q) -> p + q;
                        String var = "a variable named var is fine";
                    }
                }
                """;
        assertEquals(
                List.of("9 no.var", "11 no.var", "15 no.var", "19 no.var", "19 no.var"),
                check(source));
    }
}
