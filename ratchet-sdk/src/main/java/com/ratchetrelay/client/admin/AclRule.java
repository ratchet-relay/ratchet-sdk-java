package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Objects;
import java.util.Set;

/**
 * One ACL rule: a principal pattern may do some actions on the topics a topic pattern names. A
 * pattern is an exact value, or a prefix that ends in {@code *}.
 */
public final class AclRule {

    static {
        Values.registerAclRule(AclRule::new);
    }

    private final String principalPattern;
    private final String topicPattern;
    private final Set<AclAction> actions;

    private AclRule(String principalPattern, String topicPattern, Set<AclAction> actions) {
        this.principalPattern = principalPattern;
        this.topicPattern = topicPattern;
        this.actions = actions;
    }

    /**
     * The principals the rule applies to.
     *
     * @return a SPIFFE ID, or a prefix of one that ends in {@code *}
     */
    public String principalPattern() {
        return principalPattern;
    }

    /**
     * The topics the rule applies to.
     *
     * @return a topic name, or a prefix that ends in {@code *}
     */
    public String topicPattern() {
        return topicPattern;
    }

    /**
     * What the rule allows.
     *
     * @return the actions, unmodifiable and never empty
     */
    public Set<AclAction> actions() {
        return actions;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof AclRule)) {
            return false;
        }

        AclRule other = (AclRule) o;
        return principalPattern.equals(other.principalPattern)
                && topicPattern.equals(other.topicPattern)
                && actions.equals(other.actions);
    }

    @Override
    public int hashCode() {
        return Objects.hash(principalPattern, topicPattern, actions);
    }

    @Override
    public String toString() {
        return "AclRule{" + principalPattern + " " + actions + " " + topicPattern + "}";
    }
}
