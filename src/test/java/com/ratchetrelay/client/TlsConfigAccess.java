package com.ratchetrelay.client;

import javax.net.ssl.SSLContext;

/** Lets tests in other packages reach the package-private context of a {@link TlsConfig}. */
public final class TlsConfigAccess {

    private TlsConfigAccess() {
    }

    public static SSLContext sslContext(TlsConfig config) {
        return config.sslContext();
    }
}
