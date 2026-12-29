package org.cqels.playground.mcp;

import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.sail.nativerdf.NativeStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The launcher as a client runs it: a process of its own, talked to over its pipes. Each case
 * checks that the process ends by itself, with which status, and that the temp store is gone
 * ({@code java.io.tmpdir} is a directory of the test's own).
 */
@Execution(ExecutionMode.CONCURRENT)
@Timeout(90)
class FleetLauncherProcessTest {

    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
            + "\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}";
    private static final String INITIALIZED = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    private static final String DRIVER_OF_EV1 = "\"pattern\":{\"subject\":"
            + "\"https://example.org/fleet/vehicle/EV-7Q2\","
            + "\"predicate\":\"https://covesa.global/fleet#assignedDriver\"}";

    /** Generous for a loaded CI runner; measured, the process is gone within a second. */
    private static final long EXIT_SECONDS = 30;

    private static final long ANSWER_SECONDS = 30;

    @TempDir
    Path dir;

    @Test
    void closingStdinEndsTheProcessAndRemovesTheTempStore() throws Exception {
        try (Launch launch = launch(Map.of())) {
            launch.initialize();
            assertEquals(1, launch.tempStores().size(), "a temp store exists while the server runs");
            launch.stdin.close();
            assertEquals(0, launch.exitStatus());
            assertEquals(List.of(), launch.tempStores());
        }
    }

    @Test
    void stdinClosedBeforeTheServerIsUpIsNotAnError() throws Exception {
        try (Launch launch = launch(Map.of())) {
            launch.stdin.close();
            assertEquals(0, launch.exitStatus());
            assertEquals(List.of(), launch.tempStores());
            assertFalse(launch.log().contains("Fatal error"), launch::log);
        }
    }

    @Test
    void straysOnStdinAreIgnoredAndTheClientLeavingIsStillSeen() throws Exception {
        try (Launch launch = launch(Map.of())) {
            launch.send(INITIALIZE);
            launch.answer(1);
            // Never answered, because the client has not said it is initialized: with this request
            // pending and a stray line after it, the SDK's reader neither read on nor ended.
            launch.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
            for (String stray : List.of("this is not JSON", "", "null", "[]", "{\"jsonrpc\":\"2.0\"}")) {
                launch.send(stray);
            }
            launch.send(INITIALIZED);
            String recalled = launch.call(3, "recall_memory", DRIVER_OF_EV1);
            assertTrue(recalled.contains("driver/alice"), recalled);
            assertTrue(launch.log().contains("this is not JSON"), launch::log);
            launch.stdin.close();
            assertEquals(0, launch.exitStatus());
            assertEquals(List.of(), launch.tempStores());
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void sigtermDuringStartUpRemovesTheTempStore() throws Exception {
        try (Launch launch = launch(Map.of())) {
            for (int i = 0; i < 6_000 && launch.tempStores().isEmpty(); i++) {
                Thread.sleep(5);
            }
            assertEquals(1, launch.tempStores().size(), launch::log);
            assertFalse(launch.log().contains("server is running"), "the point is to stop it before it is up");
            launch.process.destroy();
            assertEquals(128 + 15, launch.exitStatus());
            assertEquals(List.of(), launch.tempStores());
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)   // no SIGTERM there: destroy() kills
    void sigtermRemovesTheTempStore() throws Exception {
        try (Launch launch = launch(Map.of())) {
            launch.initialize();
            launch.process.destroy();
            assertEquals(128 + 15, launch.exitStatus());
            assertEquals(List.of(), launch.tempStores());
        }
    }

    @Test
    void aKeptStoreSurvivesUnlockedWithWhatTheClientStored() throws Exception {
        Path kept = dir.resolve("kept");
        Map<String, String> env = Map.of("CQELS_FLEET_STORE_DIR", kept.toString());
        try (Launch launch = launch(env)) {
            launch.initialize();
            String stored = launch.call(2, "store_memory", "\"facts\":[{\"subject\":\"urn:s\","
                    + "\"predicate\":\"urn:p\",\"object\":\"kept across launches\"}]");
            assertTrue(stored.contains("Stored 1 facts"), stored);
            launch.stdin.close();
            assertEquals(0, launch.exitStatus());
            // The server's own last line, after it has closed the store, comes before the JVM starts to
            // exit. The store opening again below does not prove that: a lock goes with its process.
            int storeClosed = launch.log().indexOf("'cqels-fleet-mcp' shut down");
            assertTrue(storeClosed >= 0 && storeClosed < launch.log().indexOf("Server closed; exiting"), launch::log);
        }
        Repository repo = new SailRepository(new NativeStore(kept.toFile()));
        repo.init();
        try (var conn = repo.getConnection()) {
            assertTrue(conn.getStatements(null, null, null).stream()
                    .anyMatch(st -> st.getObject().stringValue().equals("kept across launches")));
        } finally {
            repo.shutDown();
        }
    }

    @Test
    void aStoreInUseFailsTheStartWithTheCauseAndIsKept() throws Exception {
        Path kept = Files.createDirectory(dir.resolve("kept"));
        Repository holder = new SailRepository(new NativeStore(kept.toFile()));
        holder.init();
        try (Launch launch = launch(Map.of("CQELS_FLEET_STORE_DIR", kept.toString()))) {
            assertEquals(1, launch.exitStatus());   // stdin is still open
            assertTrue(launch.log().contains("Fatal error"), launch::log);
            assertTrue(launch.log().contains("SailLockedException"), launch::log);
        } finally {
            holder.shutDown();
        }
        assertTrue(Files.isDirectory(kept));
    }

    @Test
    void anAccessPolicyFromTheEnvironmentIsEnforced() throws Exception {
        try (Launch launch = launch(Map.of("CQELS_MCP_ACCESS_POLICY", "dispatcher=*;guest=public"))) {
            launch.initialize();
            String dispatcher = launch.call(2, "recall_memory", "\"role\":\"dispatcher\"," + DRIVER_OF_EV1);
            assertTrue(dispatcher.contains("driver/alice"), dispatcher);
            String guest = launch.call(3, "recall_memory", "\"role\":\"guest\"," + DRIVER_OF_EV1);
            assertFalse(guest.contains("driver/alice"), guest);
            String noRole = launch.call(4, "recall_memory", DRIVER_OF_EV1);
            assertFalse(noRole.contains("driver/alice"), noRole);
        }
    }

    @Test
    void aMalformedAccessPolicyRefusesTheStart() throws Exception {
        try (Launch launch = launch(Map.of("CQELS_MCP_ACCESS_POLICY", "dispatcher"))) {
            assertEquals(1, launch.exitStatus());
            assertTrue(launch.log().contains("CQELS_MCP_ACCESS_POLICY"), launch::log);
        }
    }

    private Launch launch(Map<String, String> env) throws IOException {
        return new Launch(dir, env);
    }

    private static final class Launch implements AutoCloseable {
        private final Path tmp;
        private final Path stderr;
        private final Process process;
        private final Writer stdin;
        private final BufferedReader stdout;

        Launch(Path dir, Map<String, String> env) throws IOException {
            tmp = Files.createDirectory(dir.resolve("tmp"));
            stderr = dir.resolve("stderr.log");
            ProcessBuilder builder = new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Djava.io.tmpdir=" + tmp, "-cp", System.getProperty("java.class.path"),
                    FleetMcpServerLauncher.class.getName());
            builder.environment().keySet().removeIf(name -> name.startsWith("CQELS_"));
            builder.environment().putAll(env);
            process = builder.redirectError(stderr.toFile()).start();
            stdin = process.outputWriter(StandardCharsets.UTF_8);
            stdout = process.inputReader(StandardCharsets.UTF_8);
        }

        void initialize() throws Exception {
            send(INITIALIZE);
            assertTrue(answer(1).contains("cqels-fleet-mcp"));
            send(INITIALIZED);
        }

        void send(String line) throws IOException {
            stdin.write(line + "\n");
            stdin.flush();
        }

        String call(int id, String tool, String arguments) throws Exception {
            send("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
                    + "\",\"arguments\":{" + arguments + "}}}");
            return answer(id);
        }

        /** The answer to request {@code id}; a server that stays silent is killed, and its log shown. */
        String answer(int id) throws Exception {
            CompletableFuture<String> answer = new CompletableFuture<>();
            Thread reader = new Thread(() -> {
                try {
                    answer.complete(readAnswer(id));
                } catch (Throwable t) {
                    answer.completeExceptionally(t);
                }
            });
            reader.setDaemon(true);
            reader.start();
            try {
                return answer.get(ANSWER_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                process.destroyForcibly();   // ends the read above, which an interrupt would not
                throw new AssertionError("no answer to request " + id + ":\n" + log());
            }
        }

        private String readAnswer(int id) throws IOException {
            for (String line = stdout.readLine(); line != null; line = stdout.readLine()) {
                if (line.contains("\"id\":" + id + ",") || line.contains("\"id\":" + id + "}")) {
                    return line;
                }
            }
            throw new AssertionError("the server ended without answering request " + id + ":\n" + log());
        }

        int exitStatus() throws InterruptedException {
            assertTrue(process.waitFor(EXIT_SECONDS, TimeUnit.SECONDS), () -> "still running:\n" + log());
            return process.exitValue();
        }

        List<Path> tempStores() throws IOException {
            try (Stream<Path> files = Files.list(tmp)) {
                return files.filter(f -> f.getFileName().toString().startsWith(FleetServer.TEMP_STORE_PREFIX)).toList();
            }
        }

        String log() {
            try {
                return Files.readString(stderr);
            } catch (IOException e) {
                return "(no stderr: " + e + ")";
            }
        }

        @Override
        public void close() throws InterruptedException {
            process.destroyForcibly();
            process.waitFor();
        }
    }
}
