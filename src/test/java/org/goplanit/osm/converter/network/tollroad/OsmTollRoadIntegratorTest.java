package org.goplanit.osm.converter.network.tollroad;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.goplanit.logging.Logging;
import org.goplanit.network.MacroscopicNetwork;
import org.goplanit.osm.converter.network.settings.OsmNetworkReaderSettings;
import org.goplanit.utils.id.IdGenerator;
import org.goplanit.utils.mode.PredefinedModeType;
import org.goplanit.utils.network.layer.MacroscopicNetworkLayer;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLinkSegment;
import org.goplanit.utils.network.layer.macroscopic.tollroad.TollRoad;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.goplanit.osm.test.OsmLayerTestUtils.TOLL_ROAD_SCENARIO_DIR;
import static org.goplanit.osm.test.OsmLayerTestUtils.createReaderKeepingDanglingSubnetworks;
import static org.goplanit.osm.test.OsmLayerTestUtils.linkSegmentsOfWay;

/**
 * The toll roads the OSM network reader builds from the toll tags of the ways it parses, on hand-made scenarios: which
 * ways are tolled, how they are grouped into toll roads, the order toll roads are registered in, and who pays on them
 */
@Disabled("TODO: #92 enable once the toll road step is wired into the network reader "
    + "(task 5.3 of the toll road change)")
public class OsmTollRoadIntegratorTest {

  /** the logger, giving the log output PLANit's format */
  private static Logger LOGGER = null;

  /** the settings change switching toll roads on */
  private static final Consumer<OsmNetworkReaderSettings> TOLL_ROADS_ACTIVE =
      settings -> settings.getTollRoadSettings().activateParser(true);

  /**
   * Read a toll road scenario in Australia, keeping every way, so roads that are not adjacent stay. The ids are reset
   * first, so what it reads is numbered as in a first read
   *
   * @param scenario name of the scenario file, without its extension
   * @param settingsChange made to the settings after dangling subnetworks are kept
   * @return the network read, which has one layer
   */
  private static MacroscopicNetwork readTollRoadScenario(
      String scenario, Consumer<OsmNetworkReaderSettings> settingsChange) {
    IdGenerator.reset();
    var network = createReaderKeepingDanglingSubnetworks(
        TOLL_ROAD_SCENARIO_DIR.resolve(scenario + ".osm").toString(), settingsChange).read();
    assertEquals(1, network.getTransportLayers().size());
    return network;
  }

  /**
   * Read the only layer of a toll road scenario with toll roads switched on, as
   * {@link #readTollRoadScenario(String, Consumer)} reads it
   *
   * @param scenario name of the scenario file, without its extension
   * @return the layer read
   */
  private static MacroscopicNetworkLayer readWithTollRoads(String scenario) {
    return readTollRoadScenario(scenario, TOLL_ROADS_ACTIVE).getTransportLayers().getFirst();
  }

  /**
   * The layer's toll roads, in the order they were registered in
   *
   * @param layer to get them from
   * @return the toll roads, in ascending id
   */
  private static List<TollRoad> tollRoads(MacroscopicNetworkLayer layer) {
    return layer.getTollRoads().stream()
        .sorted(Comparator.comparingLong(TollRoad::getId))
        .collect(Collectors.toList());
  }

  /**
   * The toll roads holding a link segment of an OSM way
   *
   * @param layer to search
   * @param osmWayId of the way
   * @return the toll roads, empty when none holds any of its link segments
   */
  private static Set<TollRoad> tollRoadsHoldingWay(MacroscopicNetworkLayer layer, long osmWayId) {
    var segments = linkSegmentsOfWay(layer, String.valueOf(osmWayId));
    return layer.getTollRoads().stream()
        .filter(tollRoad -> segments.stream().anyMatch(tollRoad::containsLinkSegment))
        .collect(Collectors.toSet());
  }

  /**
   * The only toll road holding a link segment of an OSM way, which holds them all
   *
   * @param layer to search
   * @param osmWayId of the way
   * @return the toll road
   */
  private static TollRoad tollRoadOfWay(MacroscopicNetworkLayer layer, long osmWayId) {
    var holding = tollRoadsHoldingWay(layer, osmWayId);
    assertEquals(1, holding.size(), "toll roads holding way " + osmWayId);
    var tollRoad = holding.iterator().next();
    assertTrue(linkSegmentsOfWay(layer, String.valueOf(osmWayId)).stream().allMatch(tollRoad::containsLinkSegment));
    return tollRoad;
  }

  /**
   * The ids of each toll road's link segments, per toll road in the order registered
   *
   * @param layer to get them from
   * @return per toll road, its id followed by the ids of its link segments in the order it holds them
   */
  private static List<List<Long>> tollRoadIdsWithLinkSegmentIds(MacroscopicNetworkLayer layer) {
    return tollRoads(layer).stream()
        .map(tollRoad -> Stream.concat(
            Stream.of(tollRoad.getId()),
            tollRoad.getLinkSegments().stream().map(MacroscopicLinkSegment::getId)).collect(Collectors.toList()))
        .collect(Collectors.toList());
  }

  /**
   * Create the logger once for all tests of the class
   *
   * @throws Exception when the log file cannot be opened
   */
  @BeforeAll
  public static void setUpLogger() throws Exception {
    if (LOGGER == null) {
      LOGGER = Logging.createLogger(OsmTollRoadIntegratorTest.class);
    }
  }

  /** Close the logger after all tests of the class */
  @AfterAll
  public static void tearDownLogger() {
    Logging.closeLogger(LOGGER);
  }

  /**
   * Reset the id generation
   */
  @BeforeEach
  public void setUp() {
    IdGenerator.reset();
  }

  /**
   * Reset the id generation
   */
  @AfterEach
  public void tearDown() {
    IdGenerator.reset();
  }

  /** "Default settings": a read with default settings builds no toll road, though a way is tolled */
  @Test
  public void defaultSettings() {
    /*
     *   1 ========== 2 ========== 3 ---------------------- 4     way 10: 1-2-3 motorway, two-way, toll=yes
     *        ~460 m       ~460 m            ~920 m                way 11: 3-4 motorway, two-way, not tolled
     *                                                             both named Test Motorway
     *
     *   expected: toll roads not switched on, so none
     */
    var layer = readTollRoadScenario("tolled_motorway", settings -> { }).getTransportLayers().getFirst();

    assertTrue(layer.getTollRoads().isEmpty());
  }

  /** "Switched on": with toll roads active, the layer holds a toll road with the tolled motorway's link segments, and
   * none of the way after it, which is not tolled (drawing: defaultSettings) */
  @Test
  public void switchedOn() {
    var layer = readWithTollRoads("tolled_motorway");

    assertEquals(1, layer.getTollRoads().size());
    var tollRoad = tollRoads(layer).get(0);
    assertEquals(Set.copyOf(linkSegmentsOfWay(layer, "10")), Set.copyOf(tollRoad.getLinkSegments()));
    assertTrue(tollRoadsHoldingWay(layer, 11).isEmpty());
  }

  /** "Read twice": the same file read twice with the same settings gives the same toll roads, with the same ids and
   * link segments (drawing: orderOfRegistering) */
  @Test
  public void readTwice() {
    var first = tollRoadIdsWithLinkSegmentIds(readWithTollRoads("order_of_registering"));
    var second = tollRoadIdsWithLinkSegmentIds(readWithTollRoads("order_of_registering"));

    assertEquals(2, first.size());
    assertEquals(first, second);
  }

  /** "Order of registering": toll roads are registered in the order of the lowest way id each holds, whatever the
   * order of the ways in the file */
  @Test
  public void orderOfRegistering() {
    /*
     *   1 ========== 2 ========== 3          way 100: 1-2 and way 300: 2-3, motorways, toll=yes, named Alpha Motorway
     *      way 100      way 300
     *                                        ~1.1 km south, not adjacent to them:
     *   4 ======================= 5          way 200: 4-5 motorway, toll=yes, named Beta Motorway
     *             way 200
     *
     *   in the file: way 200 first, then 300, then 100
     *   expected: the toll road of ways 100 and 300 registered first, that of way 200 second
     */
    var layer = readWithTollRoads("order_of_registering");

    var registered = tollRoads(layer);
    assertEquals(2, registered.size());
    assertEquals(registered.get(0), tollRoadOfWay(layer, 100));
    assertEquals(registered.get(0), tollRoadOfWay(layer, 300));
    assertEquals(registered.get(1), tollRoadOfWay(layer, 200));
  }

  /** "Toll tag on a motorway": a motorway tagged toll=yes is a tolled way, each of its link segments, both directions,
   * on a toll road (drawing: defaultSettings) */
  @Test
  public void tollTagOnAMotorway() {
    var layer = readWithTollRoads("tolled_motorway");

    var segments = linkSegmentsOfWay(layer, "10");
    assertEquals(4, segments.size());
    assertTrue(segments.stream().allMatch(
        segment -> layer.getTollRoads().stream().anyMatch(tollRoad -> tollRoad.containsLinkSegment(segment))));
  }

  /** "Toll for one vehicle only": a way tagged toll=no and toll:hgv=yes is a tolled way */
  @Test
  public void tollForOneVehicleOnly() {
    /*
     *   1 ========== 2 ========== 3          way 10: 1-2-3 motorway, toll=no, toll:hgv=yes
     *
     *   expected: a tolled way, on a toll road
     */
    var layer = readWithTollRoads("toll_for_one_vehicle_only");

    tollRoadOfWay(layer, 10);
  }

  /** "Way not parsed": a way tagged toll=yes of a type not activated is no tolled way, and no toll road holds anything
   * of it. Passes before the toll road step exists, as nothing builds toll roads then; it guards that the step leaves
   * such a way out */
  @Test
  public void wayNotParsed() {
    /*
     *                4
     *                .                       way 11: 2-4 highway=construction, toll=yes, not parsed by default
     *                .
     *   1 ---------- 2 ---------- 3          way 10: 1-2-3 primary, two-way, not tolled
     *
     *   expected: no toll road
     */
    var layer = readWithTollRoads("way_not_parsed");

    assertTrue(layer.getTollRoads().isEmpty());
  }

  /** "Link broken at a junction": a tolled way that becomes three links, as two other ways join it at internal nodes,
   * has the link segments of all three on one toll road */
  @Test
  public void linkBrokenAtAJunction() {
    /*
     *                5
     *                |                       way 11: 5-2 primary, two-way, joining way 10 at node 2
     *   1 ========== 2 ========== 3 ========== 4      way 10: 1-2-3-4 motorway, two-way, toll=yes
     *                             |          way 12: 3-6 primary, two-way, leaving way 10 at node 3
     *                             6
     *
     *   expected: way 10 broken into links 1-2, 2-3 and 3-4, their six link segments on one toll road
     */
    var layer = readWithTollRoads("link_broken_at_a_junction");

    assertEquals(3, layer.getLinks().stream().filter(link -> "10".equals(link.getExternalId())).count());
    assertEquals(1, layer.getTollRoads().size());
    var tollRoad = tollRoadOfWay(layer, 10);
    assertEquals(6, tollRoad.getLinkSegments().size());
  }

  /** "Car ferry tolled": a ferry way tagged route=ferry, toll=yes, motorcar=yes and foot=yes is a tolled way */
  @Test
  public void carFerryTolled() {
    /*
     *   1 ---------- 2 ~~~~~~~ 3 ---------- 4     way 20: 2-3 route=ferry, toll=yes, motorcar=yes, foot=yes, ~140 m
     *      way 10     way 20     way 11            ways 10 and 11: primary roads on either bank, not tolled
     *
     *   waterways parsed. expected: the ferry a tolled way, on a toll road
     */
    var layer = readTollRoadScenario("car_ferry", TOLL_ROADS_ACTIVE.andThen(
        settings -> settings.activateWaterwayParser(true))).getTransportLayers().getFirst();

    tollRoadOfWay(layer, 20);
    assertTrue(tollRoadsHoldingWay(layer, 10).isEmpty());
    assertTrue(tollRoadsHoldingWay(layer, 11).isEmpty());
  }

  /** "Passenger ferry": a ferry way tagged route=ferry, toll=yes, motor_vehicle=no and foot=yes is no tolled way, and
   * no toll road holds anything of it. Passes before the toll road step exists; it guards that the step leaves
   * passenger ferries out */
  @Test
  public void passengerFerry() {
    /*
     *   1 ---------- 2 ~~~~~~~~~~~~~~~ 3 ---------- 4     way 20: 2-3 route=ferry, toll=yes, motor_vehicle=no,
     *      way 10         way 20          way 11                  foot=yes, ~1.4 km
     *                                                     ways 10 and 11: primary roads, not tolled
     *
     *   waterways parsed. expected: no toll road
     */
    var layer = readTollRoadScenario("passenger_ferry", TOLL_ROADS_ACTIVE.andThen(
        settings -> settings.activateWaterwayParser(true))).getTransportLayers().getFirst();

    assertFalse(linkSegmentsOfWay(layer, "20").isEmpty());
    assertTrue(layer.getTollRoads().isEmpty());
  }

  /** "One road in several ways": a tolled road named "Westlink M7" mapped as twenty ways in a row is one toll road */
  @Test
  public void oneRoadInSeveralWays() {
    /*
     *   1 ===== 2 ===== 3 ===== ... ===== 20 ===== 21     ways 101 to 120: way 100+i from node i to node i+1,
     *    w101    w102    w103             w120             motorways, toll=yes, named Westlink M7, ~230 m each
     *
     *   expected: one toll road holding all twenty ways
     */
    var layer = readWithTollRoads("one_road_in_several_ways");

    assertEquals(1, layer.getTollRoads().size());
    var tollRoad = tollRoads(layer).get(0);
    for (long osmWayId = 101; osmWayId <= 120; ++osmWayId) {
      assertEquals(tollRoad, tollRoadOfWay(layer, osmWayId));
    }
  }

  /** "Spelling differs in case only": a tolled way named "CityLink" adjacent to one named "Citylink" are one toll
   * road */
  @Test
  public void spellingDiffersInCaseOnly() {
    /*
     *   1 ========== 2 ========== 3          way 10: 1-2 motorway, toll=yes, named CityLink
     *      way 10       way 11               way 11: 2-3 motorway, toll=yes, named Citylink
     *
     *   expected: one toll road
     */
    var layer = readWithTollRoads("spelling_differs_in_case_only");

    assertEquals(1, layer.getTollRoads().size());
    assertEquals(tollRoadOfWay(layer, 10), tollRoadOfWay(layer, 11));
  }

  /** "Names one character apart": a tolled way named "M5 Motorway" adjacent to one named "M8 Motorway" are separate
   * toll roads */
  @Test
  public void namesOneCharacterApart() {
    /*
     *   1 ========== 2 ========== 3          way 10: 1-2 motorway, toll=yes, named M5 Motorway
     *      way 10       way 11               way 11: 2-3 motorway, toll=yes, named M8 Motorway
     *
     *   expected: two toll roads
     */
    var layer = readWithTollRoads("names_one_character_apart");

    assertEquals(2, layer.getTollRoads().size());
    assertNotEquals(tollRoadOfWay(layer, 10), tollRoadOfWay(layer, 11));
  }

  /** "Same name, not adjacent": two tolled ways named "M5 Motorway" adjacent neither to each other nor to a common
   * tolled way, with no ramp
   * joining them, are separate toll roads */
  @Test
  public void sameNameNotAdjacent() {
    /*
     *   1 ========== 2 ------------------------ 3 ========== 4     way 10: 1-2 motorway, toll=yes
     *      way 10              way 11              way 12           way 11: 2-3 motorway, not tolled, ~920 m
     *                                                               way 12: 3-4 motorway, toll=yes
     *                                                               all named M5 Motorway
     *
     *   expected: two toll roads, one of way 10 and one of way 12
     */
    var layer = readWithTollRoads("same_name_not_adjacent");

    assertEquals(2, layer.getTollRoads().size());
    assertNotEquals(tollRoadOfWay(layer, 10), tollRoadOfWay(layer, 12));
    assertTrue(tollRoadsHoldingWay(layer, 11).isEmpty());
  }

  /** "Toll for all": a toll road whose ways are tagged toll=yes only, and allow car, leaves who pays implicit, so
   * the modes that pay by default pay (drawing: defaultSettings) */
  @Test
  public void tollForAll() {
    var network = readTollRoadScenario("tolled_motorway", TOLL_ROADS_ACTIVE);
    var layer = network.getTransportLayers().getFirst();

    var tollRoad = tollRoadOfWay(layer, 10);
    assertTrue(linkSegmentsOfWay(layer, "10").stream()
        .allMatch(segment -> segment.isModeAllowed(network.getModes().get(PredefinedModeType.CAR))));
    assertTrue(tollRoad.getPricedModeInfo().isImplicitlyPriced());
  }

  /** "Motorcycles exempt": a toll road whose ways are tagged toll=yes and toll:motorcycle=no, in a layer with a
   * motorcycle mode, exempts motorcycle from paying */
  @Test
  public void motorcyclesExempt() {
    /*
     *   1 ========== 2 ========== 3          way 10: 1-2-3 motorway, toll=yes, toll:motorcycle=no
     *
     *   expected: its toll road exempts motorcycle, and only motorcycle
     */
    var network = readTollRoadScenario("motorcycles_exempt", TOLL_ROADS_ACTIVE);
    var layer = network.getTransportLayers().getFirst();

    var pricedModeInfo = tollRoadOfWay(layer, 10).getPricedModeInfo();
    assertEquals(List.of(network.getModes().get(PredefinedModeType.MOTOR_BIKE)), pricedModeInfo.getExemptedModes());
  }
}
