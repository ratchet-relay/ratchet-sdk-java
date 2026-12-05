package com.ratchetrelay.client.admin;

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
 * <p>Changes go to the leader of the cluster group; reads go to any node and show that node's view.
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
     *                                                                     but dropped before it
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
     * Drops a topic and its messages. A data group that loses its last topic goes with it.
     *
     * @param name the topic name
     * @return what the drop removed
     * @throws com.ratchetrelay.client.exception.ServerException with {@code UNKNOWN_TOPIC} when there is
     *                                                           no such topic
     */
    DropImpact drop(String name);

    /**
     * Reports what {@link #drop(String)} would remove, and changes nothing.
     *
     * @param name the topic name
     * @return what a drop would remove now
     */
    DropImpact previewDrop(String name);
}
