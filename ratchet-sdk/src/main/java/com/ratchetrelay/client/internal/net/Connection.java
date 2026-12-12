package com.ratchetrelay.client.internal.net;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ConnectionException.Failure;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.TlsException;
import com.ratchetrelay.client.internal.protocol.ClientHello;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameCodec;
import com.ratchetrelay.client.internal.protocol.FrameHeader;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Ping;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * One TLS 1.3 connection to a node, after the client hello. A reader thread reads every frame:
 * it answers {@code PING} with {@code PONG}, completes {@link #ping(Duration)}, and passes the rest
 * to a {@link FrameHandler}. Writes are serialized with a lock (not {@code synchronized}). The
 * reference is the server's {@code src/client/client_link.c}.
 */
public final class Connection implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger("com.ratchetrelay.client");
    private static final String TLS_13 = "TLSv1.3";

    /** How long to look for a TLS alert after the server closed during the hello. */
    private static final int ALERT_WAIT_MS = 500;

    private final NodeAddress advertised;
    private final NodeAddress address;
    private final SSLSocket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final ServerHello serverHello;
    private final FrameHandler handler;
    private final ReentrantLock writeLock = new ReentrantLock();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong nextToken = new AtomicLong(new SecureRandom().nextLong());
    private final Map<Long, CompletableFuture<Void>> pings = new ConcurrentHashMap<>();
    private final Thread reader;

    private Connection(
            NodeAddress advertised,
            NodeAddress address,
            SSLSocket socket,
            DataInputStream in,
            OutputStream out,
            ServerHello serverHello,
            FrameHandler handler) {
        this.advertised = advertised;
        this.address = address;
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.serverHello = serverHello;
        this.handler = handler;
        this.reader = new Thread(this::readLoop, "ratchet-reader " + address);
        this.reader.setDaemon(true);
    }

    /**
     * Connects to a node whose address no resolver changed: see
     * {@link #open(NodeAddress, NodeAddress, SSLContext, ServerIdentity, Duration, FrameHandler)}.
     *
     * @param address        the node
     * @param context        the TLS context with the client key and the server CA
     * @param identity       the check of the server certificate
     * @param connectTimeout the time for all of it
     * @param handler        receives the frames and the close
     * @return the open connection
     */
    public static Connection open(
            NodeAddress address,
            SSLContext context,
            ServerIdentity identity,
            Duration connectTimeout,
            FrameHandler handler) {
        return open(address, address, context, identity, connectTimeout, handler);
    }

    /**
     * Connects, makes the TLS handshake, checks the server identity and exchanges the hello.
     *
     * @param advertised     the node as a server or the caller named it, before the address
     *                       resolver; for the exceptions
     * @param address        the node, as dialed
     * @param context        the TLS context with the client key and the server CA
     * @param identity       the check of the server certificate
     * @param connectTimeout the time for all of it
     * @param handler        receives the frames and the close
     * @return the open connection
     * @throws ConnectionException when the node cannot be reached, times out or breaks the protocol
     * @throws TlsException        when the handshake fails or the server identity does not match
     * @throws ServerException     when the server answers the hello with an error
     */
    public static Connection open(
            NodeAddress advertised,
            NodeAddress address,
            SSLContext context,
            ServerIdentity identity,
            Duration connectTimeout,
            FrameHandler handler) {
        long deadline = System.nanoTime() + connectTimeout.toNanos();
        Socket tcp = new Socket();
        SSLSocket ssl = null;

        try {
            InetSocketAddress target = new InetSocketAddress(address.host(), address.port());

            if (target.isUnresolved()) {
                throw new ConnectionException(
                        "cannot resolve the host of " + address,
                        new UnknownHostException(address.host()),
                        Failure.UNKNOWN_HOST,
                        advertised,
                        address);
            }

            tcp.setTcpNoDelay(true);
            tcp.connect(target, remainingMillis(deadline, address));
            ssl =
                    (SSLSocket)
                            context.getSocketFactory()
                                    .createSocket(tcp, address.host(), address.port(), true);
            ssl.setUseClientMode(true);

            try {
                ssl.setEnabledProtocols(new String[] {TLS_13});
            } catch (IllegalArgumentException e) {
                throw new TlsException(
                        "the TLS context does not support TLS 1.3", e, advertised, address);
            }

            ssl.setSoTimeout(remainingMillis(deadline, address));
            DataInputStream in = new DataInputStream(ssl.getInputStream());
            OutputStream out = ssl.getOutputStream();
            ServerHello hello;

            try {
                ssl.startHandshake();
                Certificate[] peer = ssl.getSession().getPeerCertificates();
                identity.check((X509Certificate) peer[0], address);
                out.write(
                        FrameCodec.encode(
                                FrameType.CLIENT_HELLO,
                                ClientHello.encode(Protocol.CLIENT_VERSION, 0)));
                out.flush();
                hello = readHello(ssl, in, out, deadline, advertised, address);
            } catch (SSLException | SocketTimeoutException e) {
                throw e;
            } catch (IOException e) {
                throw closedDuringHandshake(ssl, in, advertised, address, e);
            }

            ssl.setSoTimeout(0);

            Connection c = new Connection(advertised, address, ssl, in, out, hello, handler);
            c.reader.start();
            LOG.log(
                    System.Logger.Level.DEBUG,
                    "connected to {0}, session {1}",
                    address,
                    Long.toUnsignedString(hello.sessionId()));
            return c;
        } catch (SocketTimeoutException e) {
            closeQuietly(ssl != null ? ssl : tcp);
            throw new ConnectionException(
                    "connecting to "
                            + address
                            + " timed out after "
                            + connectTimeout.toMillis()
                            + " ms",
                    e,
                    Failure.TIMED_OUT,
                    advertised,
                    address);
        } catch (SSLException e) {
            closeQuietly(ssl != null ? ssl : tcp);
            throw new TlsException(
                    "TLS with "
                            + address
                            + " failed: "
                            + e.getMessage()
                            + " (is the client certificate signed by a CA the server trusts?)",
                    e,
                    advertised,
                    address);
        } catch (IOException e) {
            closeQuietly(ssl != null ? ssl : tcp);
            throw new ConnectionException(
                    "cannot connect to " + address + ": " + e,
                    e,
                    connectFailure(e),
                    advertised,
                    address);
        } catch (ConnectionException e) {
            closeQuietly(ssl != null ? ssl : tcp);

            if (e.dialed().isPresent()) {
                throw e;
            }

            // A frame codec refused the server's bytes: it does not know the node.
            throw new ConnectionException(e.getMessage(), e, Failure.PROTOCOL, advertised, address);
        } catch (RuntimeException e) {
            closeQuietly(ssl != null ? ssl : tcp);
            throw e;
        }
    }

    /**
     * What a failed connect was. The platform has a class for no route, and one for the rest, whose
     * message is the only place that tells a refusal from a network that cannot be reached. The
     * message comes from the operating system, so a text that names none of the known cases is
     * {@code OTHER}: a kind is never guessed.
     */
    private static Failure connectFailure(IOException e) {
        if (e instanceof UnknownHostException) {
            return Failure.UNKNOWN_HOST;
        }

        if (e instanceof NoRouteToHostException) {
            return Failure.UNREACHABLE;
        }

        if (e instanceof ConnectException) {
            String text = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);

            if (text.contains("unreachable")) {
                return Failure.UNREACHABLE;
            }

            if (text.contains("timed out")) {
                return Failure.TIMED_OUT;
            }

            if (text.contains("refused")) {
                return Failure.REFUSED;
            }
        }

        return Failure.OTHER;
    }

    private static ServerHello readHello(
            SSLSocket ssl,
            DataInputStream in,
            OutputStream out,
            long deadline,
            NodeAddress advertised,
            NodeAddress address)
            throws IOException {
        for (; ; ) {
            ssl.setSoTimeout(remainingMillis(deadline, address));
            byte[] header = new byte[Protocol.HEADER_BYTES];
            in.readFully(header);
            FrameHeader h = FrameCodec.decodeHeader(header);
            byte[] body = new byte[h.bodyLength()];
            in.readFully(body);
            FrameCodec.checkCrc(header, h, body);

            switch (h.type()) {
                case FrameType.SERVER_HELLO:
                    ServerHello hello = ServerHello.decode(body);

                    if (hello.version() != Protocol.CLIENT_VERSION) {
                        throw new ConnectionException(
                                "server "
                                        + address
                                        + " speaks client protocol "
                                        + hello.version()
                                        + ", this client "
                                        + Protocol.CLIENT_VERSION,
                                null,
                                Failure.PROTOCOL,
                                advertised,
                                address);
                    }

                    return hello;
                case FrameType.ERROR:
                    ErrorFrame e = ErrorFrame.decode(body);
                    throw new ServerException(
                            WireErrorCodes.fromWire(e.code()),
                            e.code(),
                            "server " + address + " refused the connection");
                case FrameType.PING:
                    out.write(FrameCodec.encode(FrameType.PONG, Ping.encode(Ping.decode(body))));
                    out.flush();
                    break;
                case FrameType.PONG:
                    break;
                default:
                    throw new ConnectionException(
                            "protocol error: "
                                    + FrameType.name(h.type())
                                    + " from "
                                    + address
                                    + " before SERVER_HELLO",
                            null,
                            Failure.PROTOCOL,
                            advertised,
                            address);
            }
        }
    }

    /**
     * The server closed the connection during the TLS handshake or before its hello. In TLS 1.3 the
     * server checks the client certificate after the client has sent its last handshake flight, so
     * a refusal shows as an alert when it can still be read, else as a closed or reset socket, during
     * that flight or on the first frame. The server sends an {@code ERROR} for the refusals it can
     * explain, so a silent close is taken as a refused certificate.
     */
    private static TlsException closedDuringHandshake(
            SSLSocket ssl,
            DataInputStream in,
            NodeAddress advertised,
            NodeAddress address,
            IOException failure) {
        try {
            ssl.setSoTimeout(ALERT_WAIT_MS);
            in.read();
        } catch (SSLException alert) {
            return new TlsException(
                    "server "
                            + address
                            + " refused the TLS connection: "
                            + alert.getMessage()
                            + " (is the client certificate signed by a CA the server trusts?)",
                    alert,
                    advertised,
                    address);
        } catch (IOException | RuntimeException e) {
            failure.addSuppressed(e);
        }

        return new TlsException(
                "server "
                        + address
                        + " closed the connection during the TLS handshake ("
                        + failure.getMessage()
                        + "): it most likely refused the client certificate"
                        + " (is it signed by a CA the server trusts?)",
                failure,
                advertised,
                address);
    }

    /**
     * The node this connection goes to.
     *
     * @return the address that was dialed
     */
    public NodeAddress address() {
        return address;
    }

    /**
     * The node this connection goes to, as a server or the caller named it before the address
     * resolver.
     *
     * @return the advertised address; equal to {@link #address()} when no resolver changed it
     */
    public NodeAddress advertised() {
        return advertised;
    }

    /**
     * Makes an exception that names this connection's node.
     *
     * @param message what failed
     * @param cause   the exception that caused it, or {@code null}
     * @param failure what failed, as a kind
     * @return the exception
     */
    public ConnectionException failure(String message, Throwable cause, Failure failure) {
        return new ConnectionException(message, cause, failure, advertised, address);
    }

    /**
     * What the server sent in its hello.
     *
     * @return the server hello
     */
    public ServerHello serverHello() {
        return serverHello;
    }

    /**
     * Tells whether the connection is open.
     *
     * @return {@code true} until it is closed or lost
     */
    public boolean isOpen() {
        return !closed.get();
    }

    /**
     * Sends a frame.
     *
     * @param type the frame type
     * @param body the body
     * @throws ConnectionException when the connection is closed or the write fails
     */
    public void send(int type, byte[] body) {
        byte[] frame = FrameCodec.encode(type, body);
        writeLock.lock();

        try {
            if (closed.get()) {
                throw failure("connection to " + address + " is closed", null, Failure.CLOSED);
            }

            out.write(frame);
            out.flush();
        } catch (IOException e) {
            ConnectionException failure =
                    failure("write to " + address + " failed: " + e, e, Failure.CLOSED);
            fail(failure);
            throw failure;
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Sends a {@code PING} and waits for its {@code PONG}.
     *
     * @param timeout how long to wait
     * @return the round trip time
     * @throws ConnectionException when no {@code PONG} comes in time or the connection is lost
     */
    public Duration ping(Duration timeout) {
        long token = nextToken.getAndIncrement();
        CompletableFuture<Void> pong = new CompletableFuture<>();
        pings.put(token, pong);
        long start = System.nanoTime();

        try {
            send(FrameType.PING, Ping.encode(token));
            pong.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            return Duration.ofNanos(System.nanoTime() - start);
        } catch (TimeoutException e) {
            throw failure(
                    "no PONG from " + address + " in " + timeout.toMillis() + " ms",
                    e,
                    Failure.TIMED_OUT);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();

            if (cause instanceof RatchetException) {
                throw (RatchetException) cause;
            }

            throw failure("ping to " + address + " failed: " + cause, cause, Failure.OTHER);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failure("interrupted while waiting for a PONG from " + address, e, Failure.OTHER);
        } finally {
            pings.remove(token);
        }
    }

    /**
     * Closes the connection. The handler gets {@code onClosed} with no cause. Does nothing when it
     * is already closed.
     */
    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            closeQuietly(socket);
            failPings(failure("connection to " + address + " is closed", null, Failure.CLOSED));
            LOG.log(System.Logger.Level.DEBUG, "closed the connection to {0}", address);
            handler.onClosed(this, null);
        }
    }

    private void readLoop() {
        try {
            byte[] header = new byte[Protocol.HEADER_BYTES];

            for (; ; ) {
                in.readFully(header);
                FrameHeader h = FrameCodec.decodeHeader(header);

                if (h.bodyLength() > serverHello.maxFrameBytes()) {
                    throw failure(
                            "protocol error: "
                                    + h
                                    + " is above the frame size of "
                                    + serverHello.maxFrameBytes()
                                    + " from SERVER_HELLO",
                            null,
                            Failure.PROTOCOL);
                }

                byte[] body = new byte[h.bodyLength()];
                in.readFully(body);
                FrameCodec.checkCrc(header, h, body);
                dispatch(h.type(), body);
            }
        } catch (ConnectionException e) {
            // A frame codec refused the server's bytes: it does not know the node.
            fail(e.dialed().isPresent() ? e : failure(e.getMessage(), e, Failure.PROTOCOL));
        } catch (RatchetException e) {
            fail(e);
        } catch (EOFException e) {
            fail(failure("server " + address + " closed the connection", e, Failure.CLOSED));
        } catch (IOException e) {
            fail(failure("read from " + address + " failed: " + e, e, Failure.CLOSED));
        } catch (RuntimeException | Error e) {
            fail(failure("reader of " + address + " failed: " + e, e, Failure.OTHER));
            throw e;
        }
    }

    private void dispatch(int type, byte[] body) {
        if (type == FrameType.PING) {
            send(FrameType.PONG, Ping.encode(Ping.decode(body)));
        } else if (type == FrameType.PONG) {
            CompletableFuture<Void> pong = pings.get(Ping.decode(body));

            if (pong != null) {
                pong.complete(null);
            }
        } else {
            handler.onFrame(this, type, body);
        }
    }

    /** Closes the connection after a failure. Only the first close reaches the handler. */
    private void fail(RatchetException cause) {
        if (closed.compareAndSet(false, true)) {
            closeQuietly(socket);
            failPings(cause);
            LOG.log(
                    System.Logger.Level.WARNING,
                    "lost the connection to {0}: {1}",
                    address,
                    cause.getMessage());
            handler.onClosed(this, cause);
        }
    }

    private void failPings(RatchetException cause) {
        for (CompletableFuture<Void> pong : pings.values()) {
            pong.completeExceptionally(cause);
        }
    }

    private static int remainingMillis(long deadline, NodeAddress address)
            throws SocketTimeoutException {
        long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());

        if (left <= 0) {
            throw new SocketTimeoutException("connect timeout to " + address);
        }

        return (int) Math.min(left, Integer.MAX_VALUE);
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException e) {
            // Nothing to do: the socket is gone either way.
        }
    }
}
