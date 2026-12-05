package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.admin.Acls;
import com.ratchetrelay.client.admin.Admin;
import com.ratchetrelay.client.admin.Extensions;
import com.ratchetrelay.client.admin.Topics;
import com.ratchetrelay.client.internal.routing.Router;

/**
 * {@link Admin}: the topic, ACL and extension calls of one client.
 */
final class AdminImpl implements Admin {

    private final Topics topics;
    private final Acls acls;
    private final Extensions extensions;

    AdminImpl(Router router) {
        this.topics = new TopicsImpl(router);
        this.acls = new AclsImpl(router);
        this.extensions = new ExtensionsImpl(router);
    }

    @Override
    public Topics topics() {
        return topics;
    }

    @Override
    public Acls acls() {
        return acls;
    }

    @Override
    public Extensions extensions() {
        return extensions;
    }
}
