package com.ratchetrelay.e2e;

import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;

/** Fails on purpose, to prove that a failed merge-queue run comments on its pull request. */
class QueueFailureReportProbeIT {

    @Test
    void failsOnPurpose() {
        fail("on purpose: this pull request proves the merge-queue failure report; never merge it");
    }
}
