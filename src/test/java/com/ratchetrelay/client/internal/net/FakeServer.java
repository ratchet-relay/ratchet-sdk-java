package com.ratchetrelay.client.internal.net;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.internal.protocol.FrameCodec;
import com.ratchetrelay.client.internal.protocol.FrameHeader;
import com.ratchetrelay.client.internal.protocol.Protocol;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.util.concurrent.CompletableFuture;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/**
 * A TLS server on 127.0.0.1 that runs a script for one client, to play a node in tests.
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
        this(context, script, new String[] {"TLSv1.3"});
    }

    FakeServer(SSLContext context, Script script, String[] protocols) throws IOException {
        server = (SSLServerSocket) context.getServerSocketFactory().createServerSocket(0, 1, InetAddress.getLoopbackAddress());
        server.setNeedClientAuth(true);
        server.setEnabledProtocols(protocols);
        thread = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) server.accept()) {
                script.run(new Peer(s));
                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        }, "fake-server");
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
