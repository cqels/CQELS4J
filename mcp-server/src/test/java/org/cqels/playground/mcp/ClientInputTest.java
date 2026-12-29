package org.cqels.playground.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Timeout(20)
class ClientInputTest {

    private static final String REQUEST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"params\":{\"x\":\"Zoë €\"}}";
    private static final String NOTICE = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";

    @Test
    void messagesPassUnchangedAndOtherLinesAreDropped() throws Exception {
        String sent = REQUEST + "\r\n\nnot JSON\nnull\n[1]\n{\"id\":3}\n" + NOTICE;   // no newline at the end
        ClientInput input = new ClientInput(stream(sent));
        input.open();
        assertEquals(REQUEST + "\n" + NOTICE + "\n", new String(input.readAllBytes(), StandardCharsets.UTF_8));
        assertEquals(-1, input.read(), "and the end stays the end");
        input.awaitEnd();
    }

    @Test
    void theSingleByteReadSeesTheSame() throws Exception {
        ClientInput input = new ClientInput(stream(NOTICE));
        input.open();
        StringBuilder read = new StringBuilder();
        for (int b = input.read(); b >= 0; b = input.read()) {
            read.append((char) b);
        }
        assertEquals(NOTICE + "\n", read.toString());
    }

    @Test
    void theEndIsSeenThoughNobodyReads() throws Exception {
        ClientInput input = new ClientInput(stream((REQUEST + "\n").repeat(10_000)));
        input.open();
        input.awaitEnd();
    }

    @Test
    void aFailedReadCountsAsTheEnd() throws Exception {
        ClientInput input = new ClientInput(new SequenceInputStream(stream(NOTICE + "\n"), new InputStream() {
            @Override public int read() throws IOException {
                throw new IOException("the pipe broke");
            }
        }));
        input.open();
        input.awaitEnd();
        assertEquals(NOTICE + "\n", new String(input.readAllBytes(), StandardCharsets.UTF_8));
    }

    @Test
    void anythingElseThatStopsTheReadingIsNotTakenForTheClientLeaving() {
        ClientInput input = new ClientInput(new InputStream() {
            @Override public int read() {
                throw new OutOfMemoryError("as for a line too long for the heap");
            }
        });
        input.open();
        assertEquals(OutOfMemoryError.class,
                assertThrows(IllegalStateException.class, input::awaitEnd).getCause().getClass());
    }

    @Test
    void nothingIsHandedOnBeforeItIsOpened() throws Exception {
        ClientInput input = new ClientInput(stream(NOTICE));
        CompletableFuture<Integer> read = CompletableFuture.supplyAsync(() -> {
            try {
                return input.read();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
        assertThrows(TimeoutException.class, () -> read.get(300, TimeUnit.MILLISECONDS));
        input.open();
        assertEquals('{', read.get(10, TimeUnit.SECONDS));
    }

    private static InputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
