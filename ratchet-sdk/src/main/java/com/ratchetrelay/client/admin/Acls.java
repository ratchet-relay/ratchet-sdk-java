package com.ratchetrelay.client.admin;

/**
 * ACL calls. Thread-safe. A list is read one rule per request; when the table changes during a
 * read, it starts again, up to 5 times. Reads go to any node; changes go to the leader of the cluster group.
 *
 * <p>Any client may list. What it sees depends on its certificate:
 * <ul>
 *   <li>With admin on {@code *} (from a rule, or as the server's bootstrap {@code admin_principal}):
 *       every rule.</li>
 *   <li>Otherwise: the rules whose principal pattern matches its own SPIFFE ID, plus the rules whose
 *       topic pattern lies inside a topic pattern it has admin on. Admin on {@code orders.*} shows the
 *       rules on {@code orders.*}, {@code orders.eu} and {@code orders.eu.*}, not those on
 *       {@code orders*} or {@code *}. Only rules give this reach: the bootstrap
 *       {@code admin_principal} has no rule.</li>
 * </ul>
 * A list that succeeds is therefore no proof of admin on {@code *}; look for a returned rule with
 * {@link AclAction#ADMIN} on topic {@code *}. Changes still need admin on {@code *}.
 */
public interface Acls {

    /**
     * Reads every rule this client may see (see the class description): every rule for an admin on
     * {@code *}.
     *
     * @return the table
     * @throws com.ratchetrelay.client.exception.ListChangedException when the table changed during
     *                                                                every read attempt
     */
    AclTable list();

    /**
     * Reads the rules whose principal pattern is exactly this text, among those this client may see
     * (see the class description). The version is the version of the whole table.
     *
     * @param principal a principal pattern, compared as text: {@code spiffe://example.org/app/*}
     *                  finds only rules written with that pattern
     * @return the rules of the principal
     * @throws com.ratchetrelay.client.exception.ListChangedException as {@link #list()}
     */
    AclTable list(String principal);

    /**
     * Applies a change, all rows or none. Needs admin on {@code *}.
     *
     * @param change the change, built with {@link AclChange#from(AclTable)}
     * @return the new table version
     * @throws IllegalArgumentException when the change has no row
     * @throws com.ratchetrelay.client.exception.StaleVersionException when the table changed since the
     *                                                                 snapshot the change was built
     *                                                                 from
     * @throws com.ratchetrelay.client.exception.ServerException with {@code NOT_FOUND} when a revoke or a
     *                                                           principal removal finds no rule, with
     *                                                           {@code DENIED} without admin on
     *                                                           {@code *}
     */
    long change(AclChange change);
}
