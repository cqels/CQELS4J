package org.cqels.playground.windows;

import org.cqels.engine.CQELSEngine;
import org.cqels.engine.DataStream;

import java.util.Random;
import org.cqels.playground.Fleet;

/**
 * Example 3 — sliding windows for moving trends.
 *
 * <p>A {@code [SLIDE 4s STEP 2s]} window covers 4 seconds of battery readings and a new one starts
 * every 2 seconds, so consecutive windows overlap — handy for moving trends. Here: each vehicle's
 * moving average / min / max state-of-charge, useful for watching battery drain.
 *
 * <p>Since {@code 2.0.0-alpha.23} each window reports once, one row per vehicle, when event time
 * passes its end; before, the window was re-evaluated on every arriving reading. The readings here
 * run from 1.0 s to 7.9 s, so the windows ending at 2, 4 and 6 s close as later readings arrive, and
 * completing the stream closes the two still open (ending at 8 and 10 s): nine rows in all.
 *
 * <p>Run: {@code mvn -q compile exec:java -Dexec.mainClass=org.cqels.playground.windows.SlidingWindowTrends}
 */
public class SlidingWindowTrends {

    private static final Random RANDOM = new Random(3);

    public static void main(String[] args) {
        try (CQELSEngine engine = CQELSEngine.builder()
                .id("sliding-window-trends")
                .withMemoryStore()
                .build()) {

            DataStream telemetry = engine.createStream("Telemetry");

            String query = Fleet.PREFIXES + """
                    REGISTER QUERY SocTrend AS
                    SELECT ?vehicle (AVG(?soc) AS ?avgSoc) (MIN(?soc) AS ?minSoc) (MAX(?soc) AS ?maxSoc)
                    FROM STREAM Telemetry [SLIDE 4s STEP 2s]
                    WHERE {
                      STREAM Telemetry {
                        ?obs sosa:observedProperty vss:Powertrain.TractionBattery.StateOfCharge.Current .
                        ?obs sosa:hasFeatureOfInterest ?vehicle .
                        ?obs sosa:hasSimpleResult ?soc .
                      }
                    }
                    GROUP BY ?vehicle
                    """;
            engine.registerCqelsQuery(query, row ->
                    System.out.println("  trailing-4s SoC trend -> " + row));

            engine.start();
            System.out.println("Engine started. Moving avg/min/max battery SoC, re-emitted every 2s.\n");

            String[][] fleet = {
                    {Fleet.SENSOR_EV1, Fleet.EV1}, {Fleet.SENSOR_EV2, Fleet.EV2}};
            // Explicit event times, 300 ms apart, so each window holds the same readings every run.
            for (int i = 0; i < 24; i++) {
                String[] ev = fleet[RANDOM.nextInt(fleet.length)];
                Fleet.pushObservationAt(telemetry, ev[0], ev[1], Fleet.SOC, 20 + RANDOM.nextDouble() * 70,
                        1_000 + i * 300L);
            }

            // End of run: complete the stream so the windows still open at the last reading close
            // and report (same idiom as LiveEfficiencyTicker).
            telemetry.complete();
        }
        System.out.println("\nDone.");
    }
}
