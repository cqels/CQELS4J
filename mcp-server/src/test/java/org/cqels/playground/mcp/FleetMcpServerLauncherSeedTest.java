package org.cqels.playground.mcp;

import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.ValueFactory;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.repository.Repository;
import org.eclipse.rdf4j.repository.RepositoryConnection;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.sail.nativerdf.NativeStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A store kept with {@code CQELS_FLEET_STORE_DIR} and seeded before cqels/CQELS4J#145 holds the
 * highway's old area, which lies outside CRS84; re-seeding must swap that one fact for the
 * corrected area and keep everything else in the store.
 */
class FleetMcpServerLauncherSeedTest {

    private static final ValueFactory VF = SimpleValueFactory.getInstance();
    private static final String ZONE = "https://covesa.global/zone#";
    private static final IRI HIGHWAY = VF.createIRI(ZONE + "highway");
    private static final IRI AREA = VF.createIRI("https://example.org/fleet/area");
    private static final IRI WKT = VF.createIRI("http://www.opengis.net/ont/geosparql#wktLiteral");
    private static final IRI GRAPH = VF.createIRI("cqels://memory/longterm");
    private static final String NEW_AREA = "POLYGON((30 0, 90 0, 90 2, 30 2, 30 0))";
    /** What seeds wrote before #145, spelled out here so a change to the production constant fails. */
    private static final String OLD_SEED_AREA = "POLYGON((100 100, 200 100, 200 200, 100 200, 100 100))";
    /** Another area on the highway that no seed wrote; removing by subject and predicate would lose it. */
    private static final String OTHER_HIGHWAY_AREA = "POLYGON((30 0, 40 0, 40 1, 30 1, 30 0))";
    private static final IRI OTHER_GRAPH = VF.createIRI("https://example.org/fleet/archive");

    @Test
    void reseedingAKeptStoreReplacesTheLegacyHighwayAreaAndKeepsOtherData(@TempDir Path dir) {
        IRI ringRoad = VF.createIRI(ZONE + "ring-road");
        IRI note = VF.createIRI("https://example.org/fleet/note");
        withStore(dir, conn -> {
            // what an earlier seed left behind, plus data a client stored in the same graph
            conn.add(HIGHWAY, AREA, VF.createLiteral(OLD_SEED_AREA, WKT), GRAPH);
            conn.add(HIGHWAY, AREA, VF.createLiteral(OTHER_HIGHWAY_AREA, WKT), GRAPH);
            conn.add(HIGHWAY, AREA, VF.createLiteral(OLD_SEED_AREA, WKT), OTHER_GRAPH);
            conn.add(ringRoad, AREA, VF.createLiteral("POLYGON((30 30, 40 30, 40 40, 30 40, 30 30))", WKT), GRAPH);
            conn.add(HIGHWAY, note, VF.createLiteral("resurfaced in 2026"), GRAPH);
        });

        FleetMcpServerLauncher.seedFleetWorld(dir);

        withStore(dir, conn -> {
            assertEquals(Set.of(NEW_AREA, OTHER_HIGHWAY_AREA), Set.copyOf(highwayAreas(conn)),
                    "the old seed's area is gone and a client's other highway area is kept");
            assertTrue(conn.hasStatement(HIGHWAY, AREA, VF.createLiteral(OLD_SEED_AREA, WKT), false, OTHER_GRAPH),
                    "the same fact in another graph is kept");
            assertTrue(conn.hasStatement(ringRoad, AREA, null, false, GRAPH), "a client's zone area is kept");
            assertTrue(conn.hasStatement(HIGHWAY, note, null, false, GRAPH), "a client's fact on the highway is kept");
        });
        assertEquals(0, FleetMcpServerLauncher.seedFleetWorld(dir), "a second seed changes nothing");
    }

    @Test
    void aFreshStoreGetsOnlyTheNewHighwayArea(@TempDir Path dir) {
        FleetMcpServerLauncher.seedFleetWorld(dir);
        withStore(dir, conn -> assertEquals(List.of(NEW_AREA), highwayAreas(conn)));
    }

    private static List<String> highwayAreas(RepositoryConnection conn) {
        return conn.getStatements(HIGHWAY, AREA, null, GRAPH).stream()
                .map(Statement::getObject).map(Value::stringValue).toList();
    }

    private static void withStore(Path dir, Consumer<RepositoryConnection> body) {
        Repository repo = new SailRepository(new NativeStore(dir.toFile()));
        repo.init();
        try (RepositoryConnection conn = repo.getConnection()) {
            body.accept(conn);
        } finally {
            repo.shutDown();
        }
    }
}
