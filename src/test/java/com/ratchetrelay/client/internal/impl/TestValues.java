package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.admin.AclRule;
import com.ratchetrelay.client.admin.AclTable;

import java.util.List;

/** Lets tests make value classes that have no public constructor. */
public final class TestValues {

    private TestValues() {
    }

    public static AclTable aclTable(long version, List<AclRule> rules) {
        return Values.aclTable().create(version, rules);
    }
}
