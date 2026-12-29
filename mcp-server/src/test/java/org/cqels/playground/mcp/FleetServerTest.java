package org.cqels.playground.mcp;

import org.cqels.mcp.server.CqelsMcpServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.ToIntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What {@link FleetServer#close()} leaves behind, for every point at which a launch can stop. */
@Timeout(30)
class FleetServerTest {

    /** Writes a file, as seeding a real store does, and remembers the directory. */
    private final Seeder seeder = new Seeder();
    private final FakeServer fake = new FakeServer();

    @Test
    void aFailureWhileSeedingLeavesNoTempStore() {
        FleetServer server = new FleetServer(dir -> {
            seeder.applyAsInt(dir);
            throw new IllegalStateException("seeding failed");
        }, config -> fake);
        assertStartFails(server, "seeding failed");
        assertGone(server);
        assertEquals(0, fake.closes, "the server was never built");
    }

    @Test
    void aFailureBuildingTheServerLeavesNoTempStore() {
        FleetServer server = new FleetServer(seeder, config -> {
            throw new IllegalStateException("construction failed");
        });
        assertStartFails(server, "construction failed");
        assertGone(server);
    }

    @Test
    void aFailureStartingTheServerClosesItThenDeletesTheTempStore() {
        fake.onStart = () -> {
            throw new IllegalStateException("start failed");
        };
        FleetServer server = new FleetServer(seeder, config -> fake);
        assertStartFails(server, "start failed");
        assertGone(server);
        assertEquals(1, fake.closes);
        assertTrue(fake.storeExistedAtClose, "the store must outlive the server that has it open");
    }

    @Test
    void aStoreTheUserChoseIsKeptWhateverFails(@TempDir Path parent) {
        Path kept = parent.resolve("fleet");
        fake.onStart = () -> {
            throw new IllegalStateException("start failed");
        };
        ToIntFunction<Path> failingSeeder = dir -> {
            throw new IllegalStateException("seeding failed");
        };
        assertKeptAfterFailure(new FleetServer(seeder, config -> fake), kept, "start failed");
        assertKeptAfterFailure(new FleetServer(failingSeeder, config -> fake), kept, "seeding failed");
    }

    private static void assertKeptAfterFailure(FleetServer server, Path kept, String message) {
        assertEquals(message, assertThrows(IllegalStateException.class,
                () -> server.start(CqelsMcpServerConfig.builder(), kept)).getMessage());
        server.close();
        assertTrue(Files.exists(kept.resolve("data")), "a kept store is never deleted");
    }

    @Test
    void closingTwiceClosesTheServerOnce() throws Exception {
        FleetServer server = new FleetServer(seeder, config -> fake);
        assertEquals(7, server.start(CqelsMcpServerConfig.builder(), null));
        assertTrue(Files.exists(server.storeDir()));
        server.close();
        server.close();
        assertGone(server);
        assertEquals(1, fake.closes);
    }

    @Test
    void theTempStoreIsDeletedEvenIfClosingTheServerFails() throws Exception {
        fake.onClose = () -> {
            throw new IllegalStateException("close failed");
        };
        FleetServer server = new FleetServer(seeder, config -> fake);
        server.start(CqelsMcpServerConfig.builder(), null);
        server.close();
        assertGone(server);
    }

    @Test
    void aBusyServerDoesNotHoldUpDeletingATempStore() throws Exception {
        CountDownLatch queryDone = new CountDownLatch(1);
        fake.onClose = () -> await(queryDone);
        FleetServer server = new FleetServer(seeder, config -> fake);
        server.start(CqelsMcpServerConfig.builder(), null);
        CompletableFuture.runAsync(server::close).get(8, TimeUnit.SECONDS);   // await() gives up after 10
        assertGone(server);
        queryDone.countDown();
    }

    @Test
    void aBusyServerIsWaitedForWhenTheStoreIsKept(@TempDir Path kept) throws Exception {
        CountDownLatch queryDone = new CountDownLatch(1);
        fake.onClose = () -> await(queryDone);
        FleetServer server = new FleetServer(seeder, config -> fake);
        server.start(CqelsMcpServerConfig.builder(), kept);
        CompletableFuture<Void> close = CompletableFuture.runAsync(server::close);
        assertThrows(TimeoutException.class, () -> close.get(2_500, TimeUnit.MILLISECONDS));
        queryDone.countDown();
        close.get(10, TimeUnit.SECONDS);
        assertTrue(Files.exists(kept.resolve("data")));
    }

    @Test
    void aSecondCloseWaitsForTheFirstHoweverLongItTakes(@TempDir Path kept) throws Exception {
        CountDownLatch closing = new CountDownLatch(1);
        CountDownLatch queryDone = new CountDownLatch(1);
        fake.onClose = () -> {
            closing.countDown();
            await(queryDone);
        };
        FleetServer server = new FleetServer(seeder, config -> fake, 50);
        server.start(CqelsMcpServerConfig.builder(), kept);
        CompletableFuture<Void> main = CompletableFuture.runAsync(server::close);
        await(closing);
        CompletableFuture<Void> hook = CompletableFuture.runAsync(server::close);
        assertThrows(TimeoutException.class, () -> hook.get(500, TimeUnit.MILLISECONDS),
                "the JVM ends when its hook returns, and the store is still being closed");
        queryDone.countDown();
        hook.get(10, TimeUnit.SECONDS);
        main.get(10, TimeUnit.SECONDS);
        assertEquals(1, fake.closes);
    }

    @Test
    void aStartThatHangsDoesNotStopTheClose() throws Exception {
        CountDownLatch starting = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        fake.onStart = () -> {
            starting.countDown();
            await(never);
        };
        FleetServer server = new FleetServer(seeder, config -> fake, 50);
        CompletableFuture<Throwable> start = CompletableFuture.supplyAsync(() -> failureOf(server));
        await(starting);
        CompletableFuture.runAsync(server::close).get(8, TimeUnit.SECONDS);   // await() gives up after 10
        assertGone(server);
        never.countDown();
    }

    @Test
    void aTempStoreIsDeletedWhileTheServerStillChangesIt() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        CountDownLatch stopped = new CountDownLatch(1);
        fake.onClose = () -> {
            // files come and go until well into the deletion, which starts after 1.5 s
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_550);
            for (int i = 0; !stop.get() && (System.nanoTime() < end || Files.exists(seeder.dir)); i++) {
                try {
                    Path file = seeder.dir.resolve("wal-" + i % 50);
                    Files.deleteIfExists(file);
                    if (System.nanoTime() < end) {
                        Files.writeString(file, "x");
                    }
                } catch (IOException ignored) {
                    // the directory is going away
                }
            }
            stopped.countDown();
        };
        FleetServer server = new FleetServer(seeder, config -> fake);
        server.start(CqelsMcpServerConfig.builder(), null);
        server.close();
        stop.set(true);
        await(stopped);
        assertGone(server);
    }

    @Test
    void filesThatVanishDuringTheDeletionDoNotStopIt() throws Exception {
        fake.onClose = () -> {
            try {
                Thread.sleep(1_500);   // as long as close() waits, so that both delete at once
                for (int i = 0; i < 4_000; i++) {
                    Files.deleteIfExists(seeder.dir.resolve("index-" + i));
                }
            } catch (IOException | InterruptedException e) {
                throw new AssertionError(e);
            }
        };
        FleetServer server = new FleetServer(dir -> {
            try {
                for (int i = 0; i < 4_000; i++) {
                    Files.writeString(dir.resolve("index-" + i), "x");
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return seeder.applyAsInt(dir);
        }, config -> fake);
        server.start(CqelsMcpServerConfig.builder(), null);
        server.close();
        assertGone(server);
    }

    @Test
    void aStartThatFailsBecauseOfTheShutdownIsACancellation() throws Exception {
        CountDownLatch starting = new CountDownLatch(1);
        CountDownLatch closing = new CountDownLatch(1);
        fake.onStart = () -> {
            starting.countDown();
            await(closing);
            throw new IllegalStateException("Shutdown in progress");
        };
        FleetServer server = new FleetServer(seeder, config -> fake);
        CompletableFuture<Throwable> start = CompletableFuture.supplyAsync(() -> failureOf(server));
        await(starting);
        CompletableFuture<Void> close = CompletableFuture.runAsync(server::close);
        assertThrows(TimeoutException.class, () -> close.get(300, TimeUnit.MILLISECONDS));
        closing.countDown();
        assertEquals(CancellationException.class, start.get(10, TimeUnit.SECONDS).getClass());
        close.get(10, TimeUnit.SECONDS);
        assertGone(server);
    }

    @Test
    void closingWhileSeedingWaitsForItAndNeverBuildsTheServer() throws Exception {
        CountDownLatch seeding = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        FleetServer server = new FleetServer(dir -> {
            seeding.countDown();
            await(finish);
            return seeder.applyAsInt(dir);   // fails if the directory was deleted under it
        }, config -> fake);
        CompletableFuture<Throwable> start = CompletableFuture.supplyAsync(() -> failureOf(server));
        await(seeding);
        CompletableFuture<Void> close = CompletableFuture.runAsync(server::close);
        assertThrows(TimeoutException.class, () -> close.get(300, TimeUnit.MILLISECONDS),
                "close() must not delete a store that is being written");
        finish.countDown();
        close.get(10, TimeUnit.SECONDS);
        assertEquals(CancellationException.class, start.get(10, TimeUnit.SECONDS).getClass());
        assertGone(server);
        assertFalse(fake.started);
    }

    @Test
    void aLaunchClosedBeforeItStartsCreatesNothing() {
        FleetServer server = new FleetServer(seeder, config -> fake);
        server.close();
        assertThrows(CancellationException.class, () -> server.start(CqelsMcpServerConfig.builder(), null));
        assertNull(server.storeDir());
    }

    private static void assertStartFails(FleetServer server, String message) {
        Throwable failure = failureOf(server);
        assertEquals(message, failure.getMessage());
        server.close();
    }

    private static Throwable failureOf(FleetServer server) {
        return assertThrows(Throwable.class, () -> server.start(CqelsMcpServerConfig.builder(), null));
    }

    private void assertGone(FleetServer server) {
        assertTrue(seeder.dir != null && seeder.dir.equals(server.storeDir()), "a store had been written");
        assertFalse(Files.exists(server.storeDir()), "the temp store must be deleted");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static final class Seeder implements ToIntFunction<Path> {
        private volatile Path dir;

        @Override
        public int applyAsInt(Path dir) {
            this.dir = dir;
            try {
                Files.createDirectories(dir.resolve("sub"));
                Files.writeString(dir.resolve("data"), "facts");
                Files.writeString(dir.resolve("sub/data"), "facts");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return 7;
        }
    }

    private final class FakeServer implements FleetServer.Embedded {
        private Runnable onStart = () -> { };
        private Runnable onClose = () -> { };
        private volatile boolean started;
        private int closes;
        private boolean storeExistedAtClose;

        @Override
        public void start() {
            started = true;
            onStart.run();
        }

        @Override
        public void close() {
            closes++;
            storeExistedAtClose = Files.exists(seeder.dir);
            onClose.run();
        }
    }
}
