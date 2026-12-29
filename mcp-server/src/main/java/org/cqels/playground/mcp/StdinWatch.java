package org.cqels.playground.mcp;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The server's stdin, watched from outside the MCP SDK. The SDK's stdio transport reads
 * {@code System.in} on a thread of its own and tells nobody when it stops, and
 * {@code CqelsMcpServer} has no signal for it either, so the launcher installs this stream with
 * {@code System.setIn} before the server starts and waits on {@link #awaitEnd()}.
 *
 * <p>There are two ways the transport stops, and only the first one shows up as end of input:
 * <ul>
 *   <li>the client closes its end of the pipe: {@link End#CLOSED};</li>
 *   <li>the SDK (1.0.2) meets a line that is not a JSON-RPC message. It then leaves its read loop
 *       for good, with stdin still open, and no later request is ever read:
 *       {@link End#ABANDONED}, seen by the reading thread having ended.</li>
 * </ul>
 *
 * <p>Reads also wait until {@link #open()}. {@code CqelsMcpServer.start()} starts the transport
 * first and registers its tools after, so a client quick enough was told of 20 tools instead of 24,
 * or that {@code recall_memory} does not exist (measured on 2.0.0-alpha.24, on a busy machine); and
 * input that ended meanwhile made the start itself fail.
 */
final class StdinWatch extends FilterInputStream {

    enum End { CLOSED, ABANDONED }

    private static final long READER_CHECK_MILLIS = 500;

    private final CountDownLatch opened = new CountDownLatch(1);
    private final CountDownLatch closed = new CountDownLatch(1);
    private volatile Thread reader;

    StdinWatch(InputStream in) {
        super(in);
    }

    @Override
    public int read() throws IOException {
        awaitOpen();
        try {
            return seen(super.read());
        } catch (IOException e) {
            closed.countDown();
            throw e;
        }
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        awaitOpen();
        try {
            return seen(super.read(b, off, len));
        } catch (IOException e) {
            closed.countDown();
            throw e;
        }
    }

    /** Lets reads through: the server is ready for its first request. */
    void open() {
        opened.countDown();
    }

    private void awaitOpen() throws InterruptedIOException {
        reader = Thread.currentThread();
        try {
            opened.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted before the server was up");
        }
    }

    private int seen(int result) {
        if (result < 0) {
            closed.countDown();
        }
        return result;
    }

    private boolean isClosed() {
        return closed.getCount() == 0;
    }

    /** Blocks until nothing will read this stream any more. */
    End awaitEnd() throws InterruptedException {
        while (!closed.await(READER_CHECK_MILLIS, TimeUnit.MILLISECONDS)) {
            Thread r = reader;
            if (r != null && !r.isAlive()) {
                // the thread may have met the end of the input just before it ended
                return isClosed() ? End.CLOSED : End.ABANDONED;
            }
        }
        return End.CLOSED;
    }
}
