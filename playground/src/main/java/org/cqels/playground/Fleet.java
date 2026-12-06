package org.cqels.playground;

import org.cqels.engine.CQELSEngine;
import org.cqels.engine.DataStream;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.ValueFactory;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.repository.RepositoryConnection;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared vocabulary and helpers so every demo tells one coherent
 * <strong>electric-vehicle fleet / V2G</strong> story, layering
 * <strong>W3C SOSA/SSN → VSSo → COVESA VSS</strong> for richer semantics.
 *
 * <p>The world: a depot operates a small fleet of electric vehicles. Each vehicle streams
 * telemetry — speed, battery state-of-charge, location, steering, charge power — and every
 * reading is wrapped as a {@code sosa:Observation}:
 * <pre>
 *   ?obs a sosa:Observation ;
 *        sosa:madeBySensor         ?sensor ;        # an onboard sosa:Sensor
 *        sosa:observedProperty     vss:Speed ;      # a COVESA VSS signal (a VSSo ObservableVehicleProperty)
 *        sosa:hasFeatureOfInterest ?vehicle ;       # the EV (a vsso-core:Vehicle)
 *        sosa:hasSimpleResult      87.0 .           # the value (QUDT-typed unit, see signal→unit facts)
 * </pre>
 *
 * <p>The layering follows the W3C <a href="https://www.w3.org/TR/vocab-ssn/">SOSA/SSN</a> and
 * <a href="https://www.w3.org/TR/vsso/">VSSo</a> ontologies over the
 * <a href="https://covesa.global/project/vehicle-signal-specification/">COVESA VSS</a> catalogue.
 * Vehicle ids are <em>pseudonymous</em> asset ids (never plates) — the same privacy stance as a real
 * fleet deployment.
 *
 * <p>Static context (depot, charging stations + locations, geofenced zones + speed limits, drivers,
 * GTFS-style service assignments with a next-duty reserve, and a traffic sensor) is reused across the
 * demos so they form a single connected world rather than ad-hoc per-demo data.
 */
public final class Fleet {

    // ---- namespaces -----------------------------------------------------------------------
    public static final String SOSA = "http://www.w3.org/ns/sosa/";
    public static final String VSS = "https://covesa.global/vss#";                 // COVESA VSS signals
    public static final String VSSO_CORE = "https://github.com/w3c/vsso-core#";    // VSSo core ontology
    public static final String QUDT_UNIT = "http://qudt.org/vocab/unit/";          // units
    public static final String CHARGING = "https://covesa.global/charging#";       // charging stations
    public static final String ZONE = "https://covesa.global/zone#";               // geofenced zones
    public static final String FLEET = "https://covesa.global/fleet#";             // fleet / driver
    public static final String SVC = "https://covesa.global/service#";             // GTFS-style duty
    public static final String TRAFFIC = "https://covesa.global/traffic#";         // traffic sensors
    public static final String EX = "https://example.org/fleet/";                  // instance namespace
    public static final String RDF_TYPE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#type";
    public static final String RDFS_SUBCLASSOF = "http://www.w3.org/2000/01/rdf-schema#subClassOf";
    public static final String GEO_WKT = "http://www.opengis.net/ont/geosparql#wktLiteral";
    public static final String XSD_DATETIME = "http://www.w3.org/2001/XMLSchema#dateTime";

    // ---- SOSA terms -----------------------------------------------------------------------
    public static final String OBSERVATION = SOSA + "Observation";
    public static final String SENSOR_CLASS = SOSA + "Sensor";
    public static final String MADE_BY_SENSOR = SOSA + "madeBySensor";
    public static final String OBSERVED_PROPERTY = SOSA + "observedProperty";
    public static final String HAS_SIMPLE_RESULT = SOSA + "hasSimpleResult";
    public static final String HAS_FEATURE_OF_INTEREST = SOSA + "hasFeatureOfInterest";
    public static final String PHENOMENON_TIME = SOSA + "phenomenonTime";

    // ---- VSSo ----------------------------------------------------------------------------
    public static final String VEHICLE_CLASS = VSSO_CORE + "Vehicle";

    // ---- COVESA VSS signals (the observed properties) -------------------------------------
    public static final String SPEED = VSS + "Speed";                                              // km/h
    public static final String SOC = VSS + "Powertrain.TractionBattery.StateOfCharge.Current";     // %
    public static final String CHARGE_POWER = VSS + "Powertrain.TractionBattery.Charging.PowerW";   // W (V2G charge/discharge)
    public static final String STEERING = VSS + "Chassis.SteeringWheel.Angle";                     // degrees
    public static final String LATITUDE = VSS + "CurrentLocation.Latitude";
    public static final String LONGITUDE = VSS + "CurrentLocation.Longitude";
    public static final String LOCATION = VSS + "CurrentLocation";   // WKT point (geo demo)

    // ---- driving incident events (for the CEP demos) -------------------------------------
    public static final String EVENT = FLEET + "event";
    public static final String SPEED_DROP = FLEET + "SpeedDropEvent";
    public static final String SPEED_SPIKE = FLEET + "SpeedSpikeEvent";
    public static final String LANE_WEAVE = FLEET + "LaneWeaveEvent";

    // ---- fixed entities reused across demos (pseudonymous vehicle asset ids) --------------
    public static final String EV1 = EX + "vehicle/EV-7Q2";
    public static final String EV2 = EX + "vehicle/EV-3K8";
    public static final String EV3 = EX + "vehicle/EV-9TZ";
    public static final String SENSOR_EV1 = EX + "sensor/ev1-telematics";
    public static final String SENSOR_EV2 = EX + "sensor/ev2-telematics";
    public static final String SENSOR_EV3 = EX + "sensor/ev3-telematics";
    public static final String DEPOT = EX + "depot/north";
    public static final String STATION1 = CHARGING + "station/depot-north";
    public static final String STATION2 = CHARGING + "station/city-west";

    /** PREFIX header shared by the CQELS-QL queries. */
    public static final String PREFIXES = """
            PREFIX sosa:    <http://www.w3.org/ns/sosa/>
            PREFIX vss:     <https://covesa.global/vss#>
            PREFIX vsso:    <https://github.com/w3c/vsso-core#>
            PREFIX charging:<https://covesa.global/charging#>
            PREFIX zone:    <https://covesa.global/zone#>
            PREFIX fleet:   <https://covesa.global/fleet#>
            PREFIX svc:     <https://covesa.global/service#>
            PREFIX traffic: <https://covesa.global/traffic#>
            PREFIX ex:      <https://example.org/fleet/>
            """;

    private static final ValueFactory VF = SimpleValueFactory.getInstance();
    private static final AtomicLong OBS_SEQ = new AtomicLong();
    private static final AtomicLong EVT_SEQ = new AtomicLong();

    private Fleet() { }

    /** The part of an instance IRI after its last {@code /}: {@code EV-7Q2} for {@link #EV1}. */
    public static String shortId(String iri) {
        return iri.substring(iri.lastIndexOf('/') + 1);
    }

    /**
     * Zero-pad a minted identifier so that <strong>lexicographic order matches minting order</strong>.
     *
     * <p>{@code CdspDrivingStyle} once ordered a pair of frames with
     * {@code FILTER(STR(?f1) < STR(?f2))}. Unpadded, {@code "frame/10" < "frame/9"} is true, so at
     * the 9→10 rollover the comparison inverted, the query read the speed from the EARLIER frame,
     * and the stale-speed false alert that scenario 4 exists to prevent came back. Found in review,
     * with a probe that straddled the rollover deliberately. The query now orders frames by event
     * time ({@code sosa:phenomenonTime}), so no result depends on this padding any more. It keeps
     * printed frame IRIs in minting order.
     *
     * <p>Eight digits is far more than any demo emits. Identifier order is a proxy for arrival
     * order <em>within one run</em> only; ordering by event time is the general technique.
     *
     * <p>Applied to {@link #pushFrame} ONLY. An earlier version padded every minted identifier,
     * which changed {@code HelloCqels}'s printed observation IRIs from {@code obs/2} to
     * {@code obs/00000002} and silently falsified the expected output documented for it elsewhere.
     * Nothing but the frame pair is ordered lexically, so nothing but frames needs padding.
     */
    private static String seq(long n) {
        return String.format("%08d", n);
    }

    /**
     * Push one VSS reading wrapped as a {@code sosa:Observation} (five triples sharing a fresh
     * observation IRI) — the canonical event used throughout the demos.
     */
    public static void pushObservation(DataStream stream, String sensor, String vehicle,
                                       String vssSignal, double value) {
        String obs = EX + "obs/" + OBS_SEQ.incrementAndGet();
        stream.pushTriple(obs, RDF_TYPE, OBSERVATION);
        stream.pushTriple(obs, MADE_BY_SENSOR, sensor);
        stream.pushTriple(obs, OBSERVED_PROPERTY, vssSignal);
        stream.pushTriple(obs, HAS_FEATURE_OF_INTEREST, vehicle);
        stream.push(obs, HAS_SIMPLE_RESULT, value);   // numeric literal
    }

    /**
     * Push one {@code sosa:Observation} with an explicit event timestamp (ms) on all five triples —
     * used by the directional/LARS window demo, which assigns events by event time.
     */
    public static void pushObservationAt(DataStream stream, String sensor, String vehicle,
                                         String vssSignal, double value, long timestamp) {
        IRI obs = VF.createIRI(EX + "obs/" + OBS_SEQ.incrementAndGet());
        stream.push(obs, VF.createIRI(RDF_TYPE), VF.createIRI(OBSERVATION), timestamp);
        stream.push(obs, VF.createIRI(MADE_BY_SENSOR), VF.createIRI(sensor), timestamp);
        stream.push(obs, VF.createIRI(OBSERVED_PROPERTY), VF.createIRI(vssSignal), timestamp);
        stream.push(obs, VF.createIRI(HAS_FEATURE_OF_INTEREST), VF.createIRI(vehicle), timestamp);
        stream.push(obs, VF.createIRI(HAS_SIMPLE_RESULT), VF.createLiteral(value), timestamp);
    }

    /**
     * Push one telemetry <em>frame</em>: a single atomic {@code sosa:Observation} carrying TWO VSS
     * signals at once — the shape a vehicle actually emits, where a frame samples several signals
     * together.
     *
     * <p>Why this matters beyond realism: it makes the two readings <strong>co-temporal by
     * construction</strong>. A query that correlates them needs no timestamp comparison. Pushing
     * the signals as separate observations instead lets a query pair a <em>current</em> reading
     * of one signal with a <em>stale</em> reading of the other, anywhere in the window — see
     * {@code CdspDrivingStyle}, where that distinction decides whether a swerve alert is correct.
     */
    public static void pushFrame(DataStream stream, String sensor, String vehicle,
                                 String signalA, double valueA, String signalB, double valueB) {
        pushFrameAt(stream, sensor, vehicle, signalA, valueA, signalB, valueB,
                Instant.now().toString());
    }

    /**
     * As {@link #pushFrame}, with an explicit {@code sosa:phenomenonTime} — the time the vehicle
     * SAMPLED the frame, as opposed to the time it reaches the stream.
     *
     * <p>Carrying it is what lets a query order two frames by event time rather than by arrival,
     * which matters as soon as data can be replayed, buffered or back-filled. The timestamp is a
     * typed {@code xsd:dateTime} literal because that is the form CQELS-QL can compare: relational
     * operators on {@code xsd:dateTime} are evaluated on this release, even though subtraction of
     * two of them (yielding a duration) is not.
     */
    public static void pushFrameAt(DataStream stream, String sensor, String vehicle,
                                   String signalA, double valueA, String signalB, double valueB,
                                   String phenomenonTime) {
        stream.push(frame(sensor, vehicle, signalA, valueA, signalB, valueB, phenomenonTime));
    }

    private static List<Statement> frame(String sensor, String vehicle, String signalA, double valueA,
                                         String signalB, double valueB, String phenomenonTime) {
        IRI obs = VF.createIRI(EX + "frame/" + seq(OBS_SEQ.incrementAndGet()));
        return List.of(
                VF.createStatement(obs, VF.createIRI(RDF_TYPE), VF.createIRI(OBSERVATION)),
                VF.createStatement(obs, VF.createIRI(MADE_BY_SENSOR), VF.createIRI(sensor)),
                VF.createStatement(obs, VF.createIRI(HAS_FEATURE_OF_INTEREST), VF.createIRI(vehicle)),
                VF.createStatement(obs, VF.createIRI(PHENOMENON_TIME),
                        VF.createLiteral(phenomenonTime, VF.createIRI(XSD_DATETIME))),
                VF.createStatement(obs, VF.createIRI(signalA), VF.createLiteral(valueA)),
                VF.createStatement(obs, VF.createIRI(signalB), VF.createLiteral(valueB)));
    }

    /**
     * As {@link #pushFrame}, at an explicit stream time (ms): the element is stamped with
     * {@code timestamp}, and its {@code sosa:phenomenonTime} is that same instant, so a demo prints
     * the same every run.
     */
    public static void pushFrameAt(DataStream stream, String sensor, String vehicle,
                                   String signalA, double valueA, String signalB, double valueB, long timestamp) {
        pushFrameAt(stream, sensor, vehicle, signalA, valueA, signalB, valueB,
                Instant.ofEpochMilli(timestamp).toString(), timestamp);
    }

    /**
     * As {@link #pushFrameAt(DataStream, String, String, String, double, String, double, String)}, with
     * the element stamped at {@code timestamp} (ms): the time the frame reaches the stream, which a
     * replay can make differ from the {@code phenomenonTime} the vehicle sampled it at.
     */
    public static void pushFrameAt(DataStream stream, String sensor, String vehicle,
                                   String signalA, double valueA, String signalB, double valueB,
                                   String phenomenonTime, long timestamp) {
        stream.push(frame(sensor, vehicle, signalA, valueA, signalB, valueB, phenomenonTime), timestamp);
    }

    /** Push a driving-incident event ({@code ?event fleet:event <eventClass>}) — used by the CEP demos. */
    public static void pushDrivingEvent(DataStream stream, String eventClass) {
        stream.pushTriple(FLEET + "event/" + EVT_SEQ.incrementAndGet(), EVENT, eventClass);
    }

    /**
     * As {@link #pushDrivingEvent}, at an explicit event time (ms). A match's start, end and duration
     * then come from these times, not from the wall clock, so a demo prints the same match every run.
     */
    public static void pushDrivingEventAt(DataStream stream, String eventClass, long timestamp) {
        stream.push(VF.createIRI(FLEET + "event/" + EVT_SEQ.incrementAndGet()), VF.createIRI(EVENT),
                VF.createIRI(eventClass), timestamp);
    }

    /** Push {@code <subject> <predicate> <object>} (an IRI) at an explicit event time (ms). */
    public static void pushTripleAt(DataStream stream, String subject, String predicate, String object,
                                    long timestamp) {
        stream.push(VF.createIRI(subject), VF.createIRI(predicate), VF.createIRI(object), timestamp);
    }

    /** Push {@code <subject> <predicate> value} (an {@code xsd:double}) at an explicit event time (ms). */
    public static void pushAt(DataStream stream, String subject, String predicate, double value, long timestamp) {
        stream.push(VF.createIRI(subject), VF.createIRI(predicate), value, timestamp);
    }

    /** Push {@code <subject> <predicate> value} (an integer literal) at an explicit event time (ms). */
    public static void pushAt(DataStream stream, String subject, String predicate, long value, long timestamp) {
        stream.push(VF.createIRI(subject), VF.createIRI(predicate), value, timestamp);
    }

    /**
     * Push a location {@code sosa:Observation} whose {@code observedProperty} is {@code vss:CurrentLocation}
     * and whose result is a typed WKT literal — the SOSA-shaped form of a GPS reading, used by the geo demo.
     */
    public static void pushLocationObservation(DataStream stream, String sensor, String vehicle, String wkt) {
        IRI obs = VF.createIRI(EX + "obs/" + OBS_SEQ.incrementAndGet());
        stream.push(obs, VF.createIRI(RDF_TYPE), VF.createIRI(OBSERVATION));
        stream.push(obs, VF.createIRI(MADE_BY_SENSOR), VF.createIRI(sensor));
        stream.push(obs, VF.createIRI(OBSERVED_PROPERTY), VF.createIRI(LOCATION));
        stream.push(obs, VF.createIRI(HAS_FEATURE_OF_INTEREST), VF.createIRI(vehicle));
        stream.push(VF.createStatement(obs, VF.createIRI(HAS_SIMPLE_RESULT),
                VF.createLiteral(wkt, VF.createIRI(GEO_WKT))));
    }

    /**
     * Seed the static background graph: fleet membership + driver + depot per vehicle; charging
     * stations (name, max power, WKT location); geofenced zones (speed limit + WKT area); GTFS-style
     * service assignments with a next-duty SoC reserve; and a traffic sensor. Plus a few signal→unit
     * (QUDT) facts to show the unit layer. Used by the stream–static join, geo, ASP and mission demos.
     */
    public static void seedStatic(CQELSEngine engine) {
        try (RepositoryConnection conn = engine.getRepository().getConnection()) {
            // stable type facts — the VSSo/SOSA typing layer
            for (String v : new String[]{EV1, EV2, EV3}) {
                conn.add(VF.createIRI(v), VF.createIRI(RDF_TYPE), VF.createIRI(VEHICLE_CLASS));
            }
            for (String s : new String[]{SENSOR_EV1, SENSOR_EV2, SENSOR_EV3}) {
                conn.add(VF.createIRI(s), VF.createIRI(RDF_TYPE), VF.createIRI(SENSOR_CLASS));
            }

            // fleet / driver / depot
            assign(conn, EV1, "Alice", "D", 35);   // next-duty reserve 35%
            assign(conn, EV2, "Bob", "D", 50);
            assign(conn, EV3, "Carol", "B", 20);

            // charging stations: name, max power (kW), WKT location
            station(conn, STATION1, "Depot North", 150, "POINT(2 2)");
            station(conn, STATION2, "City West", 50, "POINT(20 20)");

            // geofenced zones: speed limit (km/h) + WKT area. WKT is "longitude latitude" in degrees
            // (CRS84). Against a polygon past ±180 / ±90, geof:sfWithin is a type error (unbound), so a
            // FILTER on it drops every row; see CQELS-QL_SPEC.md §9, "Silently unbound".
            zone(conn, ZONE + "depot", 20, "POLYGON((0 0, 10 0, 10 10, 0 10, 0 0))");
            zone(conn, ZONE + "school", 30, "POLYGON((0 0, 10 0, 10 10, 0 10, 0 0))");
            zone(conn, ZONE + "highway", 130, "POLYGON((30 0, 90 0, 90 2, 30 2, 30 0))");

            // a traffic sensor reporting congestion on the depot approach
            conn.add(VF.createIRI(TRAFFIC + "sensor/approach-1"),
                    VF.createIRI(TRAFFIC + "congestionLevel"), VF.createLiteral(0.7));
            conn.add(VF.createIRI(TRAFFIC + "sensor/approach-1"),
                    VF.createIRI(TRAFFIC + "covers"), VF.createIRI(ZONE + "depot"));

            // signal → QUDT unit (the unit layer; per-signal, not per-observation)
            conn.add(VF.createIRI(SPEED), VF.createIRI("http://qudt.org/schema/qudt/hasUnit"),
                    VF.createIRI(QUDT_UNIT + "KiloM-PER-HR"));
            conn.add(VF.createIRI(SOC), VF.createIRI("http://qudt.org/schema/qudt/hasUnit"),
                    VF.createIRI(QUDT_UNIT + "PERCENT"));
        }
    }

    private static void assign(RepositoryConnection conn, String vehicle, String driverName,
                               String licenseClass, int nextDutyReservePct) {
        IRI v = VF.createIRI(vehicle);
        IRI driver = VF.createIRI(EX + "driver/" + driverName.toLowerCase());
        conn.add(v, VF.createIRI(FLEET + "belongsToFleet"), VF.createIRI(EX + "fleet/depot-north"));
        conn.add(v, VF.createIRI(FLEET + "hostedAt"), VF.createIRI(DEPOT));
        conn.add(v, VF.createIRI(FLEET + "assignedDriver"), driver);
        conn.add(driver, VF.createIRI(FLEET + "name"), VF.createLiteral(driverName));
        conn.add(driver, VF.createIRI(FLEET + "licenseClass"), VF.createLiteral(licenseClass));
        // GTFS-style service assignment: the next duty needs this much battery in reserve
        conn.add(v, VF.createIRI(SVC + "nextDutyReserve"), VF.createLiteral(nextDutyReservePct));
        conn.add(v, VF.createIRI(SVC + "route"), VF.createLiteral("Route-" + licenseClass));
    }

    private static void station(RepositoryConnection conn, String station, String name,
                                int maxPowerKw, String wkt) {
        IRI s = VF.createIRI(station);
        conn.add(s, VF.createIRI(CHARGING + "name"), VF.createLiteral(name));
        conn.add(s, VF.createIRI(CHARGING + "maxPower"), VF.createLiteral(maxPowerKw));
        conn.add(s, VF.createIRI(EX + "location"), VF.createLiteral(wkt, VF.createIRI(GEO_WKT)));
    }

    private static void zone(RepositoryConnection conn, String zoneIri, int speedLimit, String wkt) {
        IRI z = VF.createIRI(zoneIri);
        conn.add(z, VF.createIRI(ZONE + "speedLimit"), VF.createLiteral(speedLimit));
        conn.add(z, VF.createIRI(EX + "area"), VF.createLiteral(wkt, VF.createIRI(GEO_WKT)));
    }
}
