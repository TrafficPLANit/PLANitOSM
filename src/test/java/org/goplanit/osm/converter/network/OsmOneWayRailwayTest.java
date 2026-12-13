package org.goplanit.osm.converter.network;

import static org.goplanit.osm.test.OsmLayerTestUtils.RAILWAYS_SCENARIO_DIR;
import static org.goplanit.osm.test.OsmLayerTestUtils.createReaderKeepingDanglingSubnetworks;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import org.goplanit.logging.Logging;
import org.goplanit.osm.converter.intermodal.OsmIntermodalReaderFactory;
import org.goplanit.osm.converter.network.settings.OsmNetworkReaderSettings;
import org.goplanit.utils.exceptions.PlanItException;
import org.goplanit.utils.id.IdGenerator;
import org.goplanit.utils.locale.CountryNames;
import org.goplanit.utils.zoning.connectoid.ZoneConnectoidType;
import org.goplanit.utils.network.layer.MacroscopicNetworkLayer;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLink;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Railways tagged oneway, read with the railway parser on: the tag decides the directions a track is travelled, as on
 * a road, unless set to be ignored on train and metro tracks
 * <pre>
 *   1 ----------> 2      way 70, light_rail, oneway=yes: 1 to 2
 *     ^          /       way 71, light_rail, oneway=yes: 2 to 3
 *      \        v        way 72, light_rail, oneway=yes: 3 to 1, closing the loop, travelled one way round
 *       --- 3 --
 *
 *   4 <---------- 5      way 73, rail, oneway=-1: drawn 4 to 5, travelled 5 to 4
 *
 *   6 <=========> 7      way 74, light_rail, oneway=alternating: a single track used both ways in turn
 * </pre>
 * and, read with the public transport parser too, a station on such track, whose platform is connected to the tracks
 * of both directions
 *
 * @author markr
 */
public class OsmOneWayRailwayTest {

  /** the logger, giving the log output PLANit's format */
  private static Logger LOGGER = null;

  /** the scenario */
  private static final String SCENARIO = RAILWAYS_SCENARIO_DIR.resolve("one_way_railways.osm").toString();

  /** the station scenario */
  private static final String STATION_SCENARIO =
      RAILWAYS_SCENARIO_DIR.resolve("one_way_railway_station.osm").toString();

  /** the light rail stops scenario */
  private static final String LIGHT_RAIL_STOPS_SCENARIO =
      RAILWAYS_SCENARIO_DIR.resolve("one_way_light_rail_stops.osm").toString();

  /**
   * Read the scenario with the railway parser on, keeping every way
   *
   * @param settingsChange made to the settings after that, such as ignoring oneway on train and metro tracks
   * @return the first layer read
   */
  private static MacroscopicNetworkLayer readLayer(Consumer<OsmNetworkReaderSettings> settingsChange) {
    return createReaderKeepingDanglingSubnetworks(SCENARIO, settings -> {
      settings.activateRailwayParser(true);
      settingsChange.accept(settings);
    }).read().getTransportLayers().getFirst();
  }

  /**
   * Read the scenario with the railway parser on, keeping every way
   *
   * @return the first layer read
   */
  private static MacroscopicNetworkLayer readLayer() {
    return readLayer(settings -> {});
  }

  /**
   * The only link of an OSM way
   *
   * @param layer to search
   * @param osmWayId id of the OSM way, the external id of its link
   * @return the link
   */
  private static MacroscopicLink onlyLinkOfWay(MacroscopicNetworkLayer layer, String osmWayId) {
    var linksOfWay = layer.getLinks().getByExternalId(osmWayId);
    assertEquals(1, linksOfWay.size());
    return linksOfWay.iterator().next();
  }

  /**
   * The OSM ways of the links a platform's vehicle stop connectoids are reached by, read from a scenario with the
   * railway parser on, keeping every way
   *
   * @param scenario path of the OSM file
   * @param osmPlatformId id of the OSM platform, the external id of its transfer zone
   * @return the OSM way ids
   * @throws PlanItException when the reader cannot be created
   */
  private static Set<String> waysPlatformIsConnectedTo(String scenario, String osmPlatformId) throws PlanItException {
    var reader = OsmIntermodalReaderFactory.create(scenario, CountryNames.AUSTRALIA);
    reader.getSettings().getNetworkSettings().activateRailwayParser(true);
    reader.getSettings().getNetworkSettings().deactivateRemoveDanglingSubnetworks();
    var zoning = reader.read().second();
    var platform = zoning.getTransferZones().firstMatch(zone -> osmPlatformId.equals(zone.getExternalId()));
    return zoning.getTransferConnectoids().stream()
        .filter(connectoid -> connectoid.hasAccessZoneEntry(platform, ZoneConnectoidType.PT_VEHICLE_STOP))
        .flatMap(connectoid -> connectoid.getAsDirectedAccessZoneEntry(
            platform, ZoneConnectoidType.PT_VEHICLE_STOP).getAccessLinkSegments().stream())
        .map(segment -> segment.getParent().getExternalId())
        .collect(Collectors.toSet());
  }

  /**
   * Create the logger once for all tests of the class
   *
   * @throws Exception when the log file cannot be opened
   */
  @BeforeAll
  public static void setUpLogger() throws Exception {
    if (LOGGER == null) {
      LOGGER = Logging.createLogger(OsmOneWayRailwayTest.class);
    }
  }

  /** Close the logger after all tests of the class */
  @AfterAll
  public static void tearDownLogger() {
    Logging.closeLogger(LOGGER);
  }

  /**
   * Reset the ids before each test
   */
  @BeforeEach
  public void setUp() {
    IdGenerator.reset();
  }

  /**
   * Reset the ids after each test
   */
  @AfterEach
  public void tearDown() {
    IdGenerator.reset();
  }

  /** "A light rail loop tagged one-way": each track of the loop is travelled in its drawn direction only */
  @Test
  public void lightRailLoopTaggedOneWay() {
    var layer = readLayer();

    for (var osmWayId : new String[] {"70", "71", "72"}) {
      var link = onlyLinkOfWay(layer, osmWayId);
      assertTrue(link.hasEdgeSegmentAb());
      assertFalse(link.hasEdgeSegmentBa());
    }
  }

  /** "A railway tagged oneway=-1": the track is travelled against its drawn direction only */
  @Test
  public void railwayTaggedReversedOneWay() {
    var link = onlyLinkOfWay(readLayer(), "73");

    assertFalse(link.hasEdgeSegmentAb());
    assertTrue(link.hasEdgeSegmentBa());
  }

  /** "A single track tagged oneway=alternating": the track is travelled both ways */
  @Test
  public void singleTrackTaggedAlternating() {
    var link = onlyLinkOfWay(readLayer(), "74");

    assertTrue(link.hasEdgeSegmentAb());
    assertTrue(link.hasEdgeSegmentBa());
  }

  /**
   * "Oneway ignored on train and metro tracks": set so, the rail track tagged oneway=-1 is travelled both ways, while
   * the light rail loop keeps its one direction
   */
  @Test
  public void oneWayIgnoredOnTrainAndMetroTracks() {
    var layer = readLayer(settings -> settings.getRailwaySettings().setIgnoreOneWayOnTrainAndMetroTracks(true));

    var trainTrack = onlyLinkOfWay(layer, "73");
    assertTrue(trainTrack.hasEdgeSegmentAb());
    assertTrue(trainTrack.hasEdgeSegmentBa());
    var lightRailTrack = onlyLinkOfWay(layer, "70");
    assertTrue(lightRailTrack.hasEdgeSegmentAb());
    assertFalse(lightRailTrack.hasEdgeSegmentBa());
  }

  /**
   * "A platform with a stop position on one track only": the platform between one-way tracks of opposite directions
   * keeps its connectoid at the stop position on the down track and gains one on the up track, so trains of both
   * directions can stop there
   * <pre>
   *   4 <=========================== 5      way 81, rail, oneway=yes: the up track, 5 to 4
   *          11 ---- platform ---- 12      way 90, platform, refs 1 and 2, 2.2 m from each track
   *   1 ============== 2 ==========> 3      way 80, rail, oneway=yes: the down track, stop position 2 in stop area 100
   * </pre>
   */
  @Test
  public void platformWithStopPositionOnOneTrackOnly() throws PlanItException {
    assertEquals(Set.of("80", "81"), waysPlatformIsConnectedTo(STATION_SCENARIO, "90"));
  }

  /**
   * "A platform on another layer than its tracks": the underground platform tagged layer=-2, between tracks tagged
   * level=-2 but no layer, with a stop position on the down track only, gains a connectoid on the up track too; the
   * layers' disagreement is tolerated, as on the same level a track beside the platform is its track
   * <pre>
   *  24 <=========================== 25      way 83, rail, oneway=yes, level=-2: the up track
   *          31 ---- platform ---- 32      way 91, platform, ref 2, layer=-2, level=-2
   *  21 ============= 22 ==========> 23      way 82, rail, oneway=yes, level=-2: the down track, stop position 22
   * </pre>
   */
  @Test
  public void platformOnAnotherLayerThanItsTracks() throws PlanItException {
    assertEquals(Set.of("82", "83"), waysPlatformIsConnectedTo(STATION_SCENARIO, "91"));
  }

  /**
   * "Two platforms side by side with inverted refs": in a light rail stop area whose platform 70 carries 1, platform 71's
   * ref, beside its own 2, as at Chinatown in Sydney, each platform reaches both tracks, through its own connectoid and the other
   * platform's, so a GTFS stop works whichever of the two it matches
   * <pre>
   *  44 <======== 46 ================ 45      way 61, light_rail, oneway=yes, stop position 46
   *         53 -- platform 70 -- 54           ref=2, local_ref=1
   *         51 -- platform 71 -- 52           ref=1, name 1
   *  41 ========= 42 ===============> 43      way 60, light_rail, oneway=yes, stop position 42
   * </pre>
   */
  @Test
  public void platformsOfAStopAreaWithInconsistentPlatformRefsReachBothTracks() throws PlanItException {
    assertEquals(Set.of("60", "61"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "70"));
    assertEquals(Set.of("60", "61"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "71"));
  }

  /**
   * "A light rail platform alone in its stop area": with its stop position on one of two one-way tracks, it reaches
   * that track only, light rail and tram being kept strict
   * <pre>
   *  64 <======== 66 ================ 65      way 63, light_rail, oneway=yes
   *         71 -- platform 72 -- 72           ref=1;2, alone in its stop area
   *  61 ========= 62 ===============> 63      way 62, light_rail, oneway=yes, stop position 62
   * </pre>
   */
  @Test
  public void lightRailPlatformAloneInItsStopAreaReachesItsOwnTrackOnly() throws PlanItException {
    assertEquals(Set.of("62"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "72"));
  }

  /**
   * "Platforms sharing one ref only": in a light rail stop area whose two platforms both carry only the stop number as
   * ref, as Melbourne's tram stops do, no platform holds another platform's number beside its own, so the refs are
   * consistent and each platform reaches its own track only
   * <pre>
   *  84 <======== 86 ================ 85      way 65, light_rail, oneway=yes, stop position 86
   *         93 -- platform 74 -- 94           ref=114
   *         91 -- platform 73 -- 92           ref=114
   *  81 ========= 82 ===============> 83      way 64, light_rail, oneway=yes, stop position 82
   * </pre>
   */
  @Test
  public void platformsOfAStopAreaSharingOneRefOnlyReachTheirOwnTrackOnly() throws PlanItException {
    assertEquals(Set.of("64"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "73"));
    assertEquals(Set.of("65"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "74"));
  }

  /**
   * "Platforms without a ref": in a light rail stop area whose two platforms carry no ref, nothing says which platform
   * a stop is at, so each platform, connected in one direction only, reaches the other's track too
   * <pre>
   *  104 <======= 106 =============== 105     way 67, light_rail, oneway=yes, stop position 106
   *         113 -- platform 76 -- 114         no ref
   *         111 -- platform 75 -- 112         no ref
   *  101 ======== 102 ==============> 103     way 66, light_rail, oneway=yes, stop position 102
   * </pre>
   */
  @Test
  public void platformsOfAStopAreaWithoutRefsReachBothTracks() throws PlanItException {
    assertEquals(Set.of("66", "67"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "75"));
    assertEquals(Set.of("66", "67"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "76"));
  }

  /**
   * "Platforms with clear refs": in a light rail stop area whose platforms carry their own ref each, ref=1 and ref=2,
   * the refs say which platform a stop is at, so each platform reaches its own track only
   * <pre>
   *  124 <======= 126 =============== 125     way 69, light_rail, oneway=yes, stop position 126
   *         133 -- platform 78 -- 134         ref=2
   *         131 -- platform 77 -- 132         ref=1
   *  121 ======== 122 ==============> 123     way 68, light_rail, oneway=yes, stop position 122
   * </pre>
   */
  @Test
  public void platformsOfAStopAreaWithClearRefsReachTheirOwnTrackOnly() throws PlanItException {
    assertEquals(Set.of("68"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "77"));
    assertEquals(Set.of("69"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "78"));
  }

  /**
   * "Two tram stops in one stop area": platforms without a ref about 80 m apart, each with a stop position on its own
   * track, are beyond the stop to waiting area search radius of each other, so each reaches its own track only
   * <pre>
   *  144 <================================== 146 ==== 145     way 161, light_rail, oneway=yes, stop position 146
   *                                153 -- platform 163 -- 154   no ref
   *      151 -- platform 162 -- 152                             no ref
   *  141 ====== 142 ==================================> 143     way 160, light_rail, oneway=yes, stop position 142
   * </pre>
   */
  @Test
  public void platformsOfAStopAreaFarApartReachTheirOwnTrackOnly() throws PlanItException {
    assertEquals(Set.of("160"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "162"));
    assertEquals(Set.of("161"), waysPlatformIsConnectedTo(LIGHT_RAIL_STOPS_SCENARIO, "163"));
  }
}
