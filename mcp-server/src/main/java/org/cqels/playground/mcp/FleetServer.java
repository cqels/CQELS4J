package org.cqels.playground.mcp;

import org.cqels.mcp.server.CqelsMcpServer;
import org.cqels.mcp.server.CqelsMcpServerConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * One launch of the fleet server: the store directory, its seed and the embedded server, with one
 * {@link #close()} that undoes whatever part of {@link #start} has happened. The launcher registers
 * {@code close()} as a shutdown hook <em>before</em> {@code start()} creates anything, so end of
 * input, a failed start and SIGTERM all clean up the same way.
 *
 * <p>{@code start()} runs in steps, and {@code close()} waits up to {@value #STEP_WAIT_SECONDS} s
 * for the step in progress, so that a signal during start-up does not delete a store while it is
 * being written.
 */
final class FleetServer implements AutoCloseable {

    /** The part of {@link CqelsMcpServer} used here; that class is final, so tests stand in for this. */
    interface Embedded {
        void start();

        /** Idempotent, and releases the store directory's lock. */
        void close();

        static Embedded of(CqelsMcpServerConfig config) {
            CqelsMcpServer server = new CqelsMcpServer(config);
            return new Embedded() {
                @Override public void start() { server.start(); }
                @Override public void close() { server.close(); }
            };
        }
    }

    static final String TEMP_STORE_PREFIX = "cqels-fleet-store-";

    /** How long {@link #close()} waits for a step of {@link #start}; a normal start takes 1-2 s in all. */
    private static final long STEP_WAIT_SECONDS = 10;

    private static final int DELETE_PASSES = 6;
    private static final long DELETE_PAUSE_MILLIS = 100;

    /**
     * How long {@link #close()} lets the server take before it deletes a temp store anyway. Normally
     * the server closes in about 0.1 s, but RDF4J waits some 20 s for a query still running (measured), while
     * MCP clients kill a server a few seconds after closing its stdin, which would leave the store
     * behind. A kept store gets all the time it needs, since closing it is what flushes it.
     */
    private static final long TEMP_STORE_CLOSE_MILLIS = 1_500;

    private static final Logger logger = LoggerFactory.getLogger(FleetServer.class);

    private final ToIntFunction<Path> seeder;
    private final Function<CqelsMcpServerConfig, Embedded> factory;
    private final long stepWaitMillis;

    private final ReentrantLock step = new ReentrantLock();
    private volatile boolean closing;
    private final AtomicBoolean claimed = new AtomicBoolean();
    private final CountDownLatch closed = new CountDownLatch(1);
    private volatile Path storeDir;
    /** The store directory if this launch created it, and so must delete it; null for a kept store. */
    private volatile Path ownedDir;
    private volatile Embedded server;

    FleetServer(ToIntFunction<Path> seeder, Function<CqelsMcpServerConfig, Embedded> factory) {
        this(seeder, factory, TimeUnit.SECONDS.toMillis(STEP_WAIT_SECONDS));
    }

    /** For tests: with another limit on how long {@link #close()} waits for a start step. */
    FleetServer(ToIntFunction<Path> seeder, Function<CqelsMcpServerConfig, Embedded> factory, long stepWaitMillis) {
        this.seeder = seeder;
        this.factory = factory;
        this.stepWaitMillis = stepWaitMillis;
    }

    /**
     * Seeds the store and starts the server on it. After a failure the caller still has to
     * {@link #close()}.
     *
     * @param keptStore a directory to keep across launches, never deleted here; null for a temp
     *                  directory that lives as long as this launch
     * @return how many facts seeding added
     * @throws CancellationException if {@link #close()} was called meanwhile
     */
    int start(CqelsMcpServerConfig.Builder config, Path keptStore) throws IOException {
        try {
            return startSteps(config, keptStore);
        } catch (CancellationException e) {
            throw e;
        } catch (IOException | RuntimeException | Error e) {
            if (closing) {
                // for example RDF4J, refused a shutdown hook because the JVM is already exiting
                throw (CancellationException) new CancellationException("the server is shutting down").initCause(e);
            }
            throw e;
        }
    }

    private int startSteps(CqelsMcpServerConfig.Builder config, Path keptStore) throws IOException {
        int seeded;
        beginStep();
        try {
            if (keptStore == null) {
                ownedDir = Files.createTempDirectory(TEMP_STORE_PREFIX);
                storeDir = ownedDir;
            } else {
                storeDir = Files.createDirectories(keptStore);
            }
            // The seeding repository is shut down, its lock released, before the server opens the path.
            seeded = seeder.applyAsInt(storeDir);
        } finally {
            step.unlock();
        }
        beginStep();
        try {
            server = factory.apply(config.rdfStorePath(storeDir.toString()).build());
            server.start();
        } finally {
            step.unlock();
        }
        return seeded;
    }

    private void beginStep() {
        step.lock();
        if (closing) {
            step.unlock();
            throw new CancellationException("the server is shutting down");
        }
    }

    Path storeDir() {
        return storeDir;
    }

    /**
     * Closes the server, then deletes the store if it was a temp directory. Never throws. A second
     * call does nothing but wait for the first to finish, so that a signal cannot end the process
     * while a kept store is being closed.
     */
    @Override
    public void close() {
        closing = true;
        if (!claimed.compareAndSet(false, true)) {
            try {
                closed.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return;
        }
        boolean locked = false;
        try {
            // Bounded: a start that hangs must not make the process ignore SIGTERM.
            locked = step.tryLock(stepWaitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            closeServer();
            if (ownedDir != null) {
                deleteRecursively(ownedDir);
            }
        } finally {
            if (locked) {
                step.unlock();
            }
            closed.countDown();
        }
    }

    private void closeServer() {
        Embedded s = server;
        if (s == null) {
            return;
        }
        Thread closer = new Thread(() -> {
            try {
                s.close();
            } catch (Throwable t) {
                logger.warn("Closing the server failed", t);
            }
        }, "fleet-close");
        closer.setDaemon(true);
        closer.start();
        try {
            closer.join(ownedDir == null ? 0 : TEMP_STORE_CLOSE_MILLIS);   // 0: as long as it takes
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (closer.isAlive()) {
            logger.info("The server is still busy; exiting without waiting for it, since its store is temporary");
        }
    }

    /**
     * Deletes the per-launch temp store, children before parents. In more than one pass if need be:
     * a server that is still busy may be adding and removing files meanwhile.
     */
    private static void deleteRecursively(Path dir) {
        for (int pass = 1; pass <= DELETE_PASSES && Files.exists(dir); pass++) {
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // the next pass tries again
                    }
                });
            } catch (IOException | UncheckedIOException ignored) {
                // a file went away during the walk; the next pass starts afresh
            }
            if (pass < DELETE_PASSES && Files.exists(dir)) {
                try {
                    Thread.sleep(DELETE_PAUSE_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (Files.exists(dir)) {
            logger.warn("Could not delete the temp store {}", dir);
        }
    }
}
