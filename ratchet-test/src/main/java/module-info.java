/**
 * Test support for applications that use the Ratchet Java SDK: {@link com.ratchetrelay.test.LocalRrd}
 * and {@link com.ratchetrelay.test.LocalCluster} run a Ratchet server built on this machine.
 */
module com.ratchetrelay.test {
    requires transitive com.ratchetrelay.client;

    exports com.ratchetrelay.test;
}
