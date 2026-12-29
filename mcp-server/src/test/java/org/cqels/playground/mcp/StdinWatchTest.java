package org.cqels.playground.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Timeout(20)
class StdinWatchTest {

    @Test
    void endOfInputIsSeenByEitherReadMethod() throws Exception {
        StdinWatch single = opened(new ByteArrayInputStream(new byte[]{'a'}));
        assertEquals('a', single.read());
        assertEquals(-1, single.read());
        assertEquals(StdinWatch.End.CLOSED, single.awaitEnd());

        StdinWatch bulk = opened(new ByteArrayInputStream(new byte[]{'a'}));
        byte[] buffer = new byte[8];
        assertEquals(1, bulk.read(buffer, 0, 8));
        assertEquals(-1, bulk.read(buffer, 0, 8));
        assertEquals(StdinWatch.End.CLOSED, bulk.awaitEnd());
    }

    @Test
    void aFailedReadCountsAsClosed() throws Exception {
        StdinWatch watch = opened(new InputStream() {
            @Override public int read() throws IOException {
                throw new IOException("the pipe broke");
            }
        });
        assertThrows(IOException.class, () -> watch.read(new byte[4], 0, 4));
        assertEquals(StdinWatch.End.CLOSED, watch.awaitEnd());
    }

    @Test
    void aReaderThatStopsWithInputStillOpenIsReported() throws Exception {
        try (PipedOutputStream client = new PipedOutputStream()) {
            StdinWatch watch = opened(new PipedInputStream(client));
            client.write('x');
            Thread reader = new Thread(() -> assertDoesRead(watch));
            reader.start();
            assertEquals(StdinWatch.End.ABANDONED, watch.awaitEnd());
        }
    }

    @Test
    void nothingIsReadBeforeTheWatchIsOpened() throws Exception {
        StdinWatch watch = new StdinWatch(new ByteArrayInputStream(new byte[]{'x'}));
        CompletableFuture<Void> read = CompletableFuture.runAsync(() -> assertDoesRead(watch));
        assertThrows(TimeoutException.class, () -> read.get(300, TimeUnit.MILLISECONDS));
        watch.open();
        read.get(10, TimeUnit.SECONDS);
    }

    private static StdinWatch opened(InputStream in) {
        StdinWatch watch = new StdinWatch(in);
        watch.open();
        return watch;
    }

    private static void assertDoesRead(StdinWatch watch) {
        try {
            assertEquals('x', watch.read());
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
