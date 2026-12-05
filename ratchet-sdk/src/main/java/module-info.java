/**
 * The Java client for Ratchet Server.
 *
 * <p>Every package except {@code com.ratchetrelay.client.internal} and its subpackages is exported.
 * A package is exported once it has classes ({@code javac} refuses an empty one).
 */
module com.ratchetrelay.client {
    exports com.ratchetrelay.client;
    exports com.ratchetrelay.client.admin;
    exports com.ratchetrelay.client.cluster;
    exports com.ratchetrelay.client.exception;
    exports com.ratchetrelay.client.extension.protobuf;
    exports com.ratchetrelay.client.messaging;
}
