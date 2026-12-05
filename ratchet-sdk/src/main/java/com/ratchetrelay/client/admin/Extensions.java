package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.extension.protobuf.ProtobufSchemas;

/**
 * Calls to the ops that server extensions offer. Thread-safe. Ops go to the leader of the cluster
 * group. The server checks the right the op needs (such as {@code admin} or {@code consume}) on the
 * topic, or on {@code *} for a global op.
 *
 * <p>An extension and op name has 1 to 63 and 1 to 31 lowercase letters, digits and {@code _}; a name
 * that breaks the rule throws {@link IllegalArgumentException} before anything is sent. A body has at
 * most 1 MiB.
 */
public interface Extensions {

    /**
     * Calls an op of an extension on a topic. A code the op returns is in the reply, never thrown.
     *
     * @param extension the extension, such as {@code rr_protobuf}
     * @param op        the op
     * @param topic     the topic; the extension must be enabled on it
     * @param body      the request, in a form the extension defines; the array is not copied
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ServerException with {@code EXT_UNKNOWN_OP} when there
     *                                                           is no such extension or op, or it is
     *                                                           not enabled on the topic;
     *                                                           {@code DENIED} without the right
     */
    ExtensionReply call(String extension, String op, String topic, byte[] body);

    /**
     * Calls a global op of an extension: one that belongs to no topic.
     *
     * @param extension the extension
     * @param op        the op
     * @param body      the request; the array is not copied
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ServerException as {@link #call}
     */
    ExtensionReply callGlobal(String extension, String op, byte[] body);

    /**
     * Typed calls to the {@code rr_protobuf} extension: the schema versions of a topic.
     *
     * @return the schema calls
     */
    ProtobufSchemas protobuf();
}
