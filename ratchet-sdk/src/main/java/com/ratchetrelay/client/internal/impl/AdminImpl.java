package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.admin.Acls;
import com.ratchetrelay.client.admin.Admin;
import com.ratchetrelay.client.admin.Topics;
import com.ratchetrelay.client.internal.routing.Router;

/**
 * {@link Admin}: the topic and ACL calls of one client.
 */
final class AdminImpl implements Admin {

    private final Topics topics;
    private final Acls acls;

    AdminImpl(Router router) {
        this.topics = new TopicsImpl(router);
        this.acls = new AclsImpl(router);
    }

    @Override
    public Topics topics() {
        return topics;
    }

    @Override
    public Acls acls() {
        return acls;
    }
}
