package org.cqels.playground.sparql;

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
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A store kept across runs and seeded before cqels/CQELS4J#145 holds the highway's old area,
 * which lies outside CRS84; re-seeding must leave only the corrected area, and nothing else
 * that is in the store.
 */
class FleetSeedTest {

    private static final ValueFactory VF = SimpleValueFactory.getInstance();
    private static final String ZONE = "https://covesa.global/zone#";
    private static final IRI HIGHWAY = VF.createIRI(ZONE + "highway");
    private static final IRI AREA = VF.createIRI("https://example.org/fleet/area");
    private static final IRI WKT = VF.createIRI("http://www.opengis.net/ont/geosparql#wktLiteral");
    private static final IRI GRAPH = VF.createIRI(FleetSeed.LONGTERM_GRAPH);
    private static final String NEW_AREA = "POLYGON((30 0, 90 0, 90 2, 30 2, 30 0))";

    @Test
    void reseedingAnOldStoreReplacesTheLegacyHighwayAreaAndKeepsOtherData(@TempDir Path dir) {
        IRI ringRoad = VF.createIRI(ZONE + "ring-road");
        IRI note = VF.createIRI("https://example.org/fleet/note");
        withStore(dir, conn -> {
            // what an earlier seed left behind, plus data a user added to the same graph
            conn.add(HIGHWAY, AREA, VF.createLiteral(FleetSeed.LEGACY_HIGHWAY_AREA, WKT), GRAPH);
            conn.add(ringRoad, AREA, VF.createLiteral("POLYGON((30 30, 40 30, 40 40, 30 40, 30 30))", WKT), GRAPH);
            conn.add(HIGHWAY, note, VF.createLiteral("resurfaced in 2026"), GRAPH);
        });

        withStore(dir, conn -> {
            FleetSeed.seed(conn.getRepository());
            assertEquals(List.of(NEW_AREA), highwayAreas(conn));
            assertTrue(conn.hasStatement(ringRoad, AREA, null, false, GRAPH), "a user's zone area is kept");
            assertTrue(conn.hasStatement(HIGHWAY, note, null, false, GRAPH), "a user's fact on the highway is kept");
            assertEquals(0, FleetSeed.seed(conn.getRepository()), "a second seed changes nothing");
        });
    }

    @Test
    void aFreshStoreGetsOnlyTheNewHighwayArea(@TempDir Path dir) {
        withStore(dir, conn -> {
            FleetSeed.seed(conn.getRepository());
            assertEquals(List.of(NEW_AREA), highwayAreas(conn));
        });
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
