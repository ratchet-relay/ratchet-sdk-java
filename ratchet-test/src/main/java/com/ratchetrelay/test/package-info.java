/**
 * Runs a Ratchet server from a local server build for integration tests: one standalone server
 * ({@link com.ratchetrelay.test.LocalRrd}) or nodes for a cluster
 * ({@link com.ratchetrelay.test.LocalCluster}). Nothing here needs a test framework; a test that
 * should be skipped without a server build checks {@link com.ratchetrelay.test.LocalRrd#isAvailable()}.
 */
package com.ratchetrelay.test;
