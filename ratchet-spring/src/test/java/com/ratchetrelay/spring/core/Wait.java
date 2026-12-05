package com.ratchetrelay.spring.core;

import java.util.function.BooleanSupplier;

/** Waits in tests for something another thread does. */
public final class Wait {

    private Wait() {
    }

    /** Waits up to 30 seconds (a new consumer of a real server waits for its lease); fails with the description. */
    public static void until(BooleanSupplier condition, String description) {
        until(condition, 30_000, description);
    }

    /** Waits up to the time given; fails with the description. */
    public static void until(BooleanSupplier condition, long millis, String description) {
        long end = System.nanoTime() + millis * 1_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("timed out waiting: " + description);
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted waiting: " + description, e);
            }
        }
    }
}
