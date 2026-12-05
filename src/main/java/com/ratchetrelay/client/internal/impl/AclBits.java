package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.internal.protocol.Protocol;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * Maps {@link AclAction} to the actions byte of the ACL frames.
 */
public final class AclBits {

    private AclBits() {
    }

    /**
     * The bits of some actions.
     *
     * @param actions the actions
     * @return the bits
     */
    public static int toBits(Collection<AclAction> actions) {
        int bits = 0;
        for (AclAction a : actions) {
            bits |= bit(a);
        }
        return bits;
    }

    /**
     * The actions of some bits. Bits this client does not know are left out.
     *
     * @param bits the bits
     * @return the actions, unmodifiable
     */
    public static Set<AclAction> fromBits(int bits) {
        EnumSet<AclAction> out = EnumSet.noneOf(AclAction.class);
        for (AclAction a : AclAction.values()) {
            if ((bits & bit(a)) != 0) {
                out.add(a);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    private static int bit(AclAction a) {
        switch (a) {
            case PUBLISH:
                return Protocol.ACL_PUBLISH;
            case CONSUME:
                return Protocol.ACL_CONSUME;
            case ADMIN:
                return Protocol.ACL_ADMIN;
            case MONITOR:
                return Protocol.ACL_MONITOR;
            default:
                throw new IllegalArgumentException("unknown action " + a);
        }
    }
}
