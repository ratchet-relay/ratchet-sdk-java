package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.NodeAddress;
import java.util.List;
import java.util.Optional;

/**
 * Topic calls. Thread-safe. A topic name has 1 to 255 letters, digits, {@code .}, {@code _} and
 * {@code -}, and does not start with {@code .} or {@code __}; a name that breaks the rule throws
 * {@link IllegalArgumentException} before anything is sent.
 *
 * <p>A list is read one topic per request; when topics come or go during a read, it starts again,
 * up to 5 times.
 *
 * <p>Changes go to the leader of the cluster group; reads and samples go to any node and show that
 * node's view.
 */
public interface Topics {

    /**
     * Creates a topic, then reads it back from the node that created it (one more request).
     *
     * @param name    the topic name
     * @param options the settings; {@link TopicOptions#defaults()} takes the server's
     * @return the new topic
     * @throws com.ratchetrelay.client.exception.ServerException with {@code TOPIC_EXISTS} when the name
     *                                                           is taken, {@code DENIED} without
     *                                                           admin on the name
     * @throws com.ratchetrelay.client.exception.CreatedButNotReadException when the topic was created
     *                                                                     but deleted before it
     *                                                                     could be read back
     */
    TopicInfo create(String name, TopicOptions options);

    /**
     * Reads one topic.
     *
     * @param name the topic name
     * @return the topic, or empty when it does not exist or the caller may not see it
     * @throws com.ratchetrelay.client.exception.ListChangedException as {@link #list()}
     */
    Optional<TopicInfo> get(String name);

    /**
     * Lists every topic the caller may see: those it may publish to, consume from or administer.
     *
     * @return the topics, in topic id order
     * @throws com.ratchetrelay.client.exception.ListChangedException when topics kept coming or going
     *                                                                during every read attempt
     */
    List<TopicInfo> list();

    /**
     * Lists the topics the caller may see whose name matches a pattern.
     *
     * @param pattern an exact name, or a prefix that ends in {@code *}
     * @return the topics, in topic id order
     * @throws com.ratchetrelay.client.exception.ListChangedException when topics kept coming or going
     *                                                                during every read attempt
     */
    List<TopicInfo> list(String pattern);

    /**
     * Lists every topic the caller may see, as one node sees them. Every request goes to that node
     * only: the list is never read from another node in its place, and the client's primary node
     * does not change. The address is the one the node advertises (as in
     * {@link com.ratchetrelay.client.cluster.NodeInfo#address()}); the client's
     * {@link com.ratchetrelay.client.AddressResolver} maps it to the address to dial.
     *
     * <p>Use it to read {@link TopicInfo#messageCount()} from a node that runs the topic's data
     * group: any other node lists the topic with 0.
     *
     * <p>A node that is in the member list but has not joined yet refuses with {@code FORMING} or
     * {@code FOUNDED} (both retryable).
     *
     * @param node the node to ask
     * @return the topics, in topic id order
     * @throws com.ratchetrelay.client.exception.ListChangedException when topics kept coming or going
     *                                                                during every read attempt
     * @throws com.ratchetrelay.client.exception.ServerException      {@code BUSY} (retryable) while
     *                                                                the node has not caught up with
     *                                                                a new topic
     * @throws com.ratchetrelay.client.exception.ConnectionException  when the node cannot be reached
     *                                                                or does not answer in time
     */
    List<TopicInfo> list(NodeAddress node);

    /**
     * Lists the topics the caller may see whose name matches a pattern, as one node sees them. See
     * {@link #list(NodeAddress)}.
     *
     * @param pattern an exact name, or a prefix that ends in {@code *}
     * @param node    the node to ask
     * @return the topics, in topic id order
     * @throws com.ratchetrelay.client.exception.ListChangedException when topics kept coming or going
     *                                                                during every read attempt
     * @throws com.ratchetrelay.client.exception.ConnectionException  when the node cannot be reached
     *                                                                or does not answer in time
     */
    List<TopicInfo> list(String pattern, NodeAddress node);

    /**
     * Deletes a topic and its messages. A data group that loses its last topic goes with it.
     *
     * @param name the topic name
     * @return what the delete removed
     * @throws com.ratchetrelay.client.exception.ServerException with {@code UNKNOWN_TOPIC} when there is
     *                                                           no such topic
     */
    DeleteImpact delete(String name);

    /**
     * Reports what {@link #delete(String)} would remove, and changes nothing.
     *
     * @param name the topic name
     * @return what a delete would remove now
     */
    DeleteImpact previewDelete(String name);

    /**
     * Changes settings of a topic. A reduction (a shorter retention, a smaller max message or segment)
     * is applied without a confirmation step; {@link #previewUpdate(TopicChange)} shows what it would do.
     *
     * @param change the change, with at least one setting
     * @return what the change did
     * @throws IllegalArgumentException when the change sets nothing
     * @throws com.ratchetrelay.client.exception.StaleVersionException when the settings changed since
     *                                                                 the snapshot the change was
     *                                                                 built from
     * @throws com.ratchetrelay.client.exception.ServerException with {@code UNKNOWN_TOPIC} when there is
     *                                                           no such topic, {@code DENIED} without
     *                                                           admin on the name
     */
    UpdateImpact update(TopicChange change);

    /**
     * Reports what {@link #update(TopicChange)} would do, and changes nothing.
     *
     * @param change the change, with at least one setting
     * @return what the change would do now
     * @throws IllegalArgumentException when the change sets nothing
     */
    UpdateImpact previewUpdate(TopicChange change);

    /**
     * Enables or disables extensions on a topic.
     *
     * @param change the change, with at least one name
     * @return what the change did
     * @throws IllegalArgumentException when the change names no extension
     * @throws com.ratchetrelay.client.exception.StaleVersionException when the extensions changed since
     *                                                                 the snapshot the change was
     *                                                                 built from
     * @throws com.ratchetrelay.client.exception.ServerException with {@code EXT_MISSING} when a node
     *                                                           does not have an extension to enable
     *                                                           loaded
     */
    ExtensionImpact changeExtensions(ExtensionChange change);

    /**
     * Reports what {@link #changeExtensions(ExtensionChange)} would do, and changes nothing.
     *
     * @param change the change, with at least one name
     * @return what the change would do now
     * @throws IllegalArgumentException when the change names no extension
     */
    ExtensionImpact previewExtensions(ExtensionChange change);

    /**
     * Reads one committed message of a topic, to show what it holds, with the server's default byte
     * budget (its batch size). It needs {@code consume} on the topic and moves no cursor.
     *
     * @param name the topic name
     * @return a message, or empty when the topic has none
     * @throws com.ratchetrelay.client.exception.ServerException with {@code UNKNOWN_TOPIC} when there is
     *                                                           no such topic
     */
    Optional<SampledMessage> sample(String name);

    /**
     * Reads one committed message of a topic. The budget counts the message's key, headers and value
     * (the server caps it at its own batch limit); the value is left out when it does not fit.
     *
     * @param name        the topic name
     * @param budgetBytes the most bytes of key, headers and value to send, 1 or more
     * @return a message, or empty when the topic has none
     * @throws IllegalArgumentException when the budget is not positive
     * @throws com.ratchetrelay.client.exception.ServerException with {@code LIMIT} when the key and
     *                                                           headers alone pass the budget
     */
    Optional<SampledMessage> sample(String name, int budgetBytes);
}
