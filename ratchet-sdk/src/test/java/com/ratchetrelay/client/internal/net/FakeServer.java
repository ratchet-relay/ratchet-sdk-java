package com.ratchetrelay.client.internal.net;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.internal.protocol.FrameCodec;
import com.ratchetrelay.client.internal.protocol.FrameHeader;
import com.ratchetrelay.client.internal.protocol.Protocol;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/**
 * A TLS server on 127.0.0.1 that runs a script for each client to play a node in tests. With one
 * script it takes one client; with more, the n-th connection runs the n-th script. Each script runs
 * on its own thread, so a client may hold several connections at once (a session has its own).
 */
public final class FakeServer implements AutoCloseable {

    /** What the server does with its one client. */
    public interface Script {
        void run(Peer peer) throws Exception;
    }

    /** The server end of a connection. */
    public static final class Peer {
        public final SSLSocket socket;
        public final DataInputStream in;
        public final OutputStream out;

        Peer(SSLSocket socket) throws IOException {
            this.socket = socket;
            this.in = new DataInputStream(socket.getInputStream());
            this.out = socket.getOutputStream();
        }

        /** A frame read from the client: type and body. */
        public static final class Frame {
            public final int type;
            public final byte[] body;

            Frame(int type, byte[] body) {
                this.type = type;
                this.body = body;
            }
        }

        public Frame read() throws IOException {
            byte[] header = new byte[Protocol.HEADER_BYTES];
            in.readFully(header);
            FrameHeader h = FrameCodec.decodeHeader(header);
            byte[] body = new byte[h.bodyLength()];
            in.readFully(body);
            FrameCodec.checkCrc(header, h, body);
            return new Frame(h.type(), body);
        }

        public void send(int type, byte[] body) throws IOException {
            out.write(FrameCodec.encode(type, body));
            out.flush();
        }
    }

    private final SSLServerSocket server;
    private final Thread thread;

    /** Completes when the script ends: with its failure, if any. */
    public final CompletableFuture<Void> done = new CompletableFuture<>();

    public FakeServer(SSLContext context, Script script) throws IOException {
        this(context, new String[] {"TLSv1.3"}, script);
    }

    /** Runs each script for one connection, in order. */
    public FakeServer(SSLContext context, Script first, Script... more) throws IOException {
        this(context, new String[] {"TLSv1.3"}, concat(first, more));
    }

    FakeServer(SSLContext context, Script script, String[] protocols) throws IOException {
        this(context, protocols, script);
    }

    private static Script[] concat(Script first, Script[] more) {
        Script[] all = new Script[more.length + 1];
        all[0] = first;
        System.arraycopy(more, 0, all, 1, more.length);
        return all;
    }

    private FakeServer(SSLContext context, String[] protocols, Script... scripts)
            throws IOException {
        server =
                (SSLServerSocket)
                        context.getServerSocketFactory()
                                .createServerSocket(0, 1, InetAddress.getLoopbackAddress());
        server.setNeedClientAuth(true);
        server.setEnabledProtocols(protocols);
        thread =
                new Thread(
                        () -> {
                            List<CompletableFuture<Void>> runs = new ArrayList<>();

                            try {
                                for (Script script : scripts) {
                                    SSLSocket s = (SSLSocket) server.accept();
                                    CompletableFuture<Void> run = new CompletableFuture<>();
                                    runs.add(run);
                                    Thread t =
                                            new Thread(
                                                    () -> {
                                                        try (SSLSocket socket = s) {
                                                            script.run(new Peer(socket));
                                                            run.complete(null);
                                                        } catch (Throwable failure) {
                                                            run.completeExceptionally(failure);
                                                        }
                                                    },
                                                    "fake-server-" + runs.size());
                                    t.setDaemon(true);
                                    t.start();
                                }

                                CompletableFuture.allOf(runs.toArray(new CompletableFuture<?>[0]))
                                        .join();
                                done.complete(null);
                            } catch (Throwable t) {
                                Throwable cause =
                                        t instanceof CompletionException && t.getCause() != null
                                                ? t.getCause()
                                                : t;
                                done.completeExceptionally(cause);
                            }
                        },
                        "fake-server");
        thread.setDaemon(true);
        thread.start();
    }

    public NodeAddress address() {
        return NodeAddress.of("127.0.0.1", server.getLocalPort());
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
