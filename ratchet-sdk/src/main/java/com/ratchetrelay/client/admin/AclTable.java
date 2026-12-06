package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.List;
import java.util.Objects;

/**
 * The ACL rules as one node saw them, limited to those the client may see (see {@link Acls}), with
 * the version of the whole table. Build a change from it with {@link AclChange#from(AclTable)}.
 */
public final class AclTable {

    static {
        Values.registerAclTable(AclTable::new);
    }

    private final long version;
    private final List<AclRule> rules;

    private AclTable(long version, List<AclRule> rules) {
        this.version = version;
        this.rules = rules;
    }

    /**
     * The version of the whole table, also when the list was filtered by principal or limited to the
     * rules the client may see. It goes up with each change.
     *
     * @return the version
     */
    public long version() {
        return version;
    }

    /**
     * The rules, in table order.
     *
     * @return the rules, unmodifiable
     */
    public List<AclRule> rules() {
        return rules;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof AclTable)) {
            return false;
        }

        AclTable other = (AclTable) o;
        return version == other.version && rules.equals(other.rules);
    }

    @Override
    public int hashCode() {
        return Objects.hash(version, rules);
    }

    @Override
    public String toString() {
        return "AclTable{version=" + version + ", rules=" + rules + "}";
    }
}
