package org.cqels.playground.mcp;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * The client's end of the conversation. The launcher reads the real stdin itself, on a thread of
 * its own, and hands the lines on through this stream, which it installs with
 * {@code System.setIn} for the MCP SDK's stdio transport. Three things need that, all measured on
 * {@code 2.0.0-alpha.24} (MCP SDK 1.0.2):
 * <ul>
 *   <li><strong>Knowing when the client is gone.</strong> Neither the SDK nor
 *       {@code CqelsMcpServer} says that stdin was closed. {@link #awaitEnd()} does.</li>
 *   <li><strong>Surviving a stray line.</strong> At the first line that is not a JSON-RPC message
 *       the SDK stops reading for good and answers nothing any more, without ending the process.
 *       Such a line is logged and dropped here.</li>
 *   <li><strong>Not answering too early.</strong> {@code CqelsMcpServer.start()} starts the
 *       transport first and registers its tools after, so a client quick enough was told of 20
 *       tools instead of 24, or that {@code recall_memory} does not exist; and input that ended
 *       meanwhile made the start itself fail. Nothing is handed on before {@link #open()}.</li>
 * </ul>
 */
final class ClientInput extends InputStream {

    private static final Logger logger = LoggerFactory.getLogger(ClientInput.class);

    private static final byte[] END = new byte[0];
    private static final int LOGGED_CHARS = 200;

    private final McpJsonMapper json = new JacksonMcpJsonMapper(JsonMapper.builder().build());
    private final InputStream stdin;
    /** Unbounded, like the queue the SDK puts every message in as soon as it has read it. */
    private final BlockingQueue<byte[]> lines = new LinkedBlockingQueue<>();
    private final CountDownLatch ended = new CountDownLatch(1);
    private volatile Throwable failure;

    // the line being read; used by the transport's reading thread only
    private byte[] line = {};
    private int position;

    ClientInput(InputStream stdin) {
        this.stdin = stdin;
    }

    /** Starts handing input on: the server is ready for its first request. Call once. */
    void open() {
        Thread pump = new Thread(this::pump, "fleet-stdin");
        pump.setDaemon(true);
        pump.start();
    }

    /**
     * Blocks until the client has closed stdin, whatever the server is doing with earlier requests.
     *
     * @throws IllegalStateException if reading stopped for another reason, such as a line too long
     *                               for the heap
     */
    void awaitEnd() throws InterruptedException {
        ended.await();
        if (failure != null) {
            throw new IllegalStateException("reading stdin failed", failure);
        }
    }

    private void pump() {
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(stdin, StandardCharsets.UTF_8));
            for (String text = reader.readLine(); text != null; text = reader.readLine()) {
                if (isMessage(text)) {
                    lines.add((text + "\n").getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (IOException e) {
            logger.warn("Reading stdin failed; treating it as closed", e);
        } catch (Throwable t) {
            failure = t;
        } finally {
            lines.add(END);
            ended.countDown();
        }
    }

    /** Whether the SDK can read {@code text}: asked of the very method its transport calls. */
    private boolean isMessage(String text) {
        if (text.isBlank()) {
            return false;
        }
        try {
            McpSchema.deserializeJsonRpcMessage(json, text);
            return true;
        } catch (Exception e) {
            logger.warn("Ignored a line on stdin that is not a JSON-RPC message ({}): {}",
                    e.getClass().getSimpleName(),
                    text.length() <= LOGGED_CHARS ? text : text.substring(0, LOGGED_CHARS) + "...");
            return false;
        }
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) {
            return 0;
        }
        if (line != END && position == line.length) {
            try {
                line = lines.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("interrupted while waiting for the client");
            }
            position = 0;
        }
        if (line == END) {
            return -1;
        }
        int n = Math.min(len, line.length - position);
        System.arraycopy(line, position, b, off, n);
        position += n;
        return n;
    }
}
