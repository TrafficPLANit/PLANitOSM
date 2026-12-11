package org.goplanit.osm.converter.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import org.goplanit.logging.Logging;
import org.goplanit.osm.converter.network.settings.OsmNetworkReaderSettings;
import org.goplanit.osm.physical.network.macroscopic.PlanitOsmNetwork;
import org.goplanit.osm.tags.OsmAccessTags;
import org.goplanit.osm.tags.OsmRoadModeTags;
import org.goplanit.utils.id.IdGenerator;
import org.goplanit.utils.locale.CountryNames;
import org.goplanit.utils.mode.Mode;
import org.goplanit.utils.mode.PredefinedModeType;
import org.goplanit.utils.network.layer.macroscopic.tollroad.PricedModeInfo;
import org.goplanit.utils.test.LogRecorder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Tests the mode conversion of a layer: the modes a way's tags include and exclude in each direction, see
 * {@link OsmNetworkLayerModeConversion#getExplicitlyIncludedModes(Map, boolean, OsmNetworkReaderSettings)}, and who
 * pays on a tolled way, from its toll tags and the road modes its link segments allow, see
 * {@link OsmNetworkLayerModeConversion#findPricedModeInfo(long, Map, java.util.Collection)}. Each test makes the
 * layer as the reader makes it, from the settings, so the OSM modes map to the layer's modes as they do in a read.
 * <p>
 * The modes a way's tags decide, and those its access tag excludes after them, are tested on the scenarios of the way
 * mode access spec, named after them. A mode neither included nor excluded follows the default of the way's type,
 * which the parser applies afterwards. The rows of who pays are covered by: trucks only (toll for some vehicles only),
 * car ferry (a ferry), ramp for buses only (no road mode allowed pays by default), bicycles pay too (a vehicle that
 * does not pay by default named), motorcycles exempt (a vehicle exempted) and toll for all (otherwise)
 * </p>
 *
 * @author markr
 */
public class OsmNetworkLayerModeConversionTest {

  /** the logger, giving the log output PLANit's format */
  private static Logger LOGGER = null;

  /** id of the way in the warnings */
  private static final long OSM_WAY_ID = 1;

  /** the direction of a way's nodes */
  private static final boolean FORWARD = true;

  /** against the direction of a way's nodes */
  private static final boolean BACKWARD = false;

  /**
   * Settings with the railway parser on, so the rail modes are among the layer's modes; it is off by default
   *
   * @return the settings
   */
  private static OsmNetworkReaderSettings settingsWithRailways() {
    var settingsWithRailways = new OsmNetworkReaderSettings(CountryNames.AUSTRALIA);
    settingsWithRailways.activateRailwayParser(true);
    return settingsWithRailways;
  }

  /** the network of the layer, holding its modes */
  private PlanitOsmNetwork network;

  /** the settings the layer is made from */
  private OsmNetworkReaderSettings settings;

  /**
   * Make the mode conversion of the layer as the reader makes it before parsing
   *
   * @param settings to make the layer and its modes from
   * @return the mode conversion of the layer
   */
  private OsmNetworkLayerModeConversion createModeConversion(OsmNetworkReaderSettings settings) {
    IdGenerator.reset();
    this.settings = settings;
    var reader = OsmNetworkReaderFactory.create(settings);
    reader.initialiseBeforeParsing();
    network = reader.getOsmNetworkToPopulate();
    var layer = network.getTransportLayers().getFirst();
    return reader.getNetworkReaderData().getLayerParser(layer).getModeConversion();
  }

  /**
   * The mode conversion of a layer with the default modes
   *
   * @return the mode conversion
   */
  private OsmNetworkLayerModeConversion createModeConversion() {
    return createModeConversion(new OsmNetworkReaderSettings(CountryNames.AUSTRALIA));
  }

  /**
   * The layer's mode of a type
   *
   * @param modeType of the mode
   * @return the mode
   */
  private Mode mode(PredefinedModeType modeType) {
    return network.getModes().get(modeType);
  }

  /**
   * The modes a way's tags, and then its access tag, include or exclude in a direction, as the parser applies them,
   * checked to be included or excluded, never both. The tags are given in a hash map, as the reader gives a way's tags,
   * which some key checks rely on by asking for a null key
   *
   * @param settings to make the layer and its modes from
   * @param tags of the way
   * @param isForwardDirection the direction of the way's nodes when true, the other when false
   * @param included when true the included modes are given, otherwise the excluded modes
   * @return the included or the excluded modes
   */
  private Set<Mode> modesDecided(
      OsmNetworkReaderSettings settings, Map<String, String> tags, boolean isForwardDirection, boolean included) {
    var modeConversion = createModeConversion(settings);
    var tagsAsRead = new HashMap<>(tags);
    var includedModes = modeConversion.getExplicitlyIncludedModes(tagsAsRead, isForwardDirection, settings);
    var excludedModes = modeConversion.getExplicitlyExcludedModes(tagsAsRead, isForwardDirection, settings);
    modeConversion.updateNonLaneBasedAccessKeyBasedModeRestrictions(
        OsmAccessTags.ACCESS, tagsAsRead, includedModes, excludedModes);
    assertTrue(includedModes.stream().noneMatch(excludedModes::contains));
    return included ? includedModes : excludedModes;
  }

  /**
   * The modes a way's tags include in a direction, in a layer with the default modes, see
   * {@link #modesDecided(OsmNetworkReaderSettings, Map, boolean, boolean)}
   *
   * @param tags of the way
   * @param isForwardDirection the direction of the way's nodes when true, the other when false
   * @return the included modes
   */
  private Set<Mode> includedModes(Map<String, String> tags, boolean isForwardDirection) {
    return modesDecided(new OsmNetworkReaderSettings(CountryNames.AUSTRALIA), tags, isForwardDirection, true);
  }

  /**
   * The modes a way's tags exclude in a direction, in a layer with the default modes, see
   * {@link #modesDecided(OsmNetworkReaderSettings, Map, boolean, boolean)}
   *
   * @param tags of the way
   * @param isForwardDirection the direction of the way's nodes when true, the other when false
   * @return the excluded modes
   */
  private Set<Mode> excludedModes(Map<String, String> tags, boolean isForwardDirection) {
    return modesDecided(new OsmNetworkReaderSettings(CountryNames.AUSTRALIA), tags, isForwardDirection, false);
  }

  /**
   * The modes a way's tags include in a direction, in a layer with the railway parser on, see
   * {@link #modesDecided(OsmNetworkReaderSettings, Map, boolean, boolean)}
   *
   * @param tags of the way
   * @param isForwardDirection the direction of the way's nodes when true, the other when false
   * @return the included modes
   */
  private Set<Mode> includedModesWithRailways(Map<String, String> tags, boolean isForwardDirection) {
    return modesDecided(settingsWithRailways(), tags, isForwardDirection, true);
  }

  /**
   * The modes a way's tags exclude in a direction, in a layer with the railway parser on, see
   * {@link #modesDecided(OsmNetworkReaderSettings, Map, boolean, boolean)}
   *
   * @param tags of the way
   * @param isForwardDirection the direction of the way's nodes when true, the other when false
   * @return the excluded modes
   */
  private Set<Mode> excludedModesWithRailways(Map<String, String> tags, boolean isForwardDirection) {
    return modesDecided(settingsWithRailways(), tags, isForwardDirection, false);
  }

  /**
   * Create the logger once for all tests of the class
   *
   * @throws Exception when the log file cannot be opened
   */
  @BeforeAll
  public static void setUpLogger() throws Exception {
    if (LOGGER == null) {
      LOGGER = Logging.createLogger(OsmNetworkLayerModeConversionTest.class);
    }
  }

  /** Close the logger after all tests of the class */
  @AfterAll
  public static void tearDownLogger() {
    Logging.closeLogger(LOGGER);
  }

  /** {@code toll=yes} only: who pays is left implicit, so the modes that pay by default pay */
  @Test
  public void tollForAll() {
    var modeConversion = createModeConversion();
    var pricedModeInfo = modeConversion.findPricedModeInfo(OSM_WAY_ID,
        Map.of("highway", "motorway", "toll", "yes"), List.of(mode(PredefinedModeType.CAR)));
    assertTrue(pricedModeInfo.isImplicitlyPriced());
  }

  /** {@code toll=yes} with {@code toll:motorcycle=no}: motorcycle is exempted */
  @Test
  public void motorcyclesExempt() {
    var modeConversion = createModeConversion();
    var pricedModeInfo = modeConversion.findPricedModeInfo(OSM_WAY_ID,
        Map.of("highway", "motorway", "toll", "yes", "toll:motorcycle", "no"),
        List.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.MOTOR_BIKE)));
    assertEquals(List.of(mode(PredefinedModeType.MOTOR_BIKE)), pricedModeInfo.getExemptedModes());
  }

  /** {@code toll:hgv=yes} only: only heavy goods pays */
  @Test
  public void trucksOnly() {
    var modeConversion = createModeConversion();
    var pricedModeInfo = modeConversion.findPricedModeInfo(OSM_WAY_ID,
        Map.of("highway", "motorway", "toll:hgv", "yes"),
        List.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.HEAVY_GOODS_VEHICLE)));
    assertEquals(List.of(mode(PredefinedModeType.HEAVY_GOODS_VEHICLE)), pricedModeInfo.getPricedModes());
  }

  /** {@code toll=yes} and {@code toll:bicycle=yes} on a way allowing car and bicycle: both pay */
  @Test
  public void bicyclesPayToo() {
    var modeConversion = createModeConversion();
    var pricedModeInfo = modeConversion.findPricedModeInfo(OSM_WAY_ID,
        Map.of("highway", "primary", "toll", "yes", "toll:bicycle", "yes"),
        List.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.BICYCLE)));
    assertEquals(Set.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.BICYCLE)),
        Set.copyOf(pricedModeInfo.getPricedModes()));
  }

  /** {@code toll:motor_vehicle=yes} and {@code toll:motorcycle=no} in a layer of car, heavy goods and motorcycle: car
   * and heavy goods pay, motorcycle does not */
  @Test
  public void vehicleTagWinsOverItsCategory() {
    var settings = new OsmNetworkReaderSettings(CountryNames.AUSTRALIA);
    settings.getHighwaySettings().deactivateAllOsmRoadModesExcept(
        OsmRoadModeTags.MOTOR_CAR, OsmRoadModeTags.HEAVY_GOODS, OsmRoadModeTags.MOTOR_CYCLE);
    var modeConversion = createModeConversion(settings);
    var pricedModeInfo = modeConversion.findPricedModeInfo(OSM_WAY_ID,
        Map.of("highway", "motorway", "toll:motor_vehicle", "yes", "toll:motorcycle", "no"),
        List.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.HEAVY_GOODS_VEHICLE),
            mode(PredefinedModeType.MOTOR_BIKE)));
    assertEquals(Set.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.HEAVY_GOODS_VEHICLE)),
        Set.copyOf(pricedModeInfo.getPricedModes()));
  }

  /** {@code toll=yes}, {@code toll:bus=no} and {@code toll:coach=yes}, with bus and coach both mapped to bus, on a way
   * allowing car and bus: car and bus pay, with one warning */
  @Test
  public void vehiclesOfOneModeDisagree() {
    var settings = new OsmNetworkReaderSettings(CountryNames.AUSTRALIA);
    settings.getHighwaySettings().activateOsmRoadMode(OsmRoadModeTags.COACH);
    var modeConversion = createModeConversion(settings);
    var pricedModeInfo = new PricedModeInfo[1];
    assertEquals(1, LogRecorder.countWarnings(OsmNetworkLayerModeConversion.class,
        () -> pricedModeInfo[0] = modeConversion.findPricedModeInfo(OSM_WAY_ID,
            Map.of("highway", "motorway", "toll", "yes", "toll:bus", "no", "toll:coach", "yes"),
            List.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.BUS)))));
    assertEquals(Set.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.BUS)),
        Set.copyOf(pricedModeInfo[0].getPricedModes()));
  }

  /** {@code toll=yes}, {@code access=no} and {@code psv=designated} on a ramp allowing bus only: bus pays */
  @Test
  public void rampForBusesOnly() {
    var modeConversion = createModeConversion();
    var pricedModeInfo = modeConversion.findPricedModeInfo(OSM_WAY_ID,
        Map.of("highway", "motorway_link", "toll", "yes", "access", "no", "psv", "designated"),
        List.of(mode(PredefinedModeType.BUS)));
    assertEquals(List.of(mode(PredefinedModeType.BUS)), pricedModeInfo.getPricedModes());
  }

  /** A tolled ferry tagged {@code toll=yes} allowing car, pedestrian and bicycle: all three pay. The ferry mode is not
   * a road mode, so it is never among the road modes allowed */
  @Test
  public void carFerry() {
    var modeConversion = createModeConversion();
    var pricedModeInfo = modeConversion.findPricedModeInfo(OSM_WAY_ID,
        Map.of("route", "ferry", "toll", "yes", "motorcar", "yes", "foot", "yes"),
        List.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.PEDESTRIAN),
            mode(PredefinedModeType.BICYCLE)));
    assertEquals(Set.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.PEDESTRIAN),
        mode(PredefinedModeType.BICYCLE)),
        Set.copyOf(pricedModeInfo.getPricedModes()));
  }

  /** A tolled ferry tagged {@code toll=yes} and {@code toll:bicycle=no} allowing car, pedestrian and bicycle: car and
   * pedestrian pay */
  @Test
  public void carFerryBicyclesFree() {
    var modeConversion = createModeConversion();
    var pricedModeInfo = modeConversion.findPricedModeInfo(OSM_WAY_ID,
        Map.of("route", "ferry", "toll", "yes", "toll:bicycle", "no", "motorcar", "yes", "foot", "yes"),
        List.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.PEDESTRIAN),
            mode(PredefinedModeType.BICYCLE)));
    assertEquals(Set.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.PEDESTRIAN)),
        Set.copyOf(pricedModeInfo.getPricedModes()));
  }

  /** {@code toll=no} and {@code toll:hgv=yes}: heavy goods pays */
  @Test
  public void tollForOneVehicleOnly() {
    var modeConversion = createModeConversion();
    var pricedModeInfo = modeConversion.findPricedModeInfo(OSM_WAY_ID,
        Map.of("highway", "motorway", "toll", "no", "toll:hgv", "yes"),
        List.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.HEAVY_GOODS_VEHICLE)));
    assertEquals(List.of(mode(PredefinedModeType.HEAVY_GOODS_VEHICLE)), pricedModeInfo.getPricedModes());
  }

  /** {@code toll:hgv=yes} only in a layer without heavy goods: no mode pays, so the way is not tolled */
  @Test
  public void vehicleNotInTheLayer() {
    var settings = new OsmNetworkReaderSettings(CountryNames.AUSTRALIA);
    settings.getHighwaySettings().deactivateOsmRoadMode(OsmRoadModeTags.HEAVY_GOODS);
    var modeConversion = createModeConversion(settings);
    assertNull(modeConversion.findPricedModeInfo(OSM_WAY_ID,
        Map.of("highway", "motorway", "toll:hgv", "yes"), List.of(mode(PredefinedModeType.CAR))));
  }

  /** "A vehicle's own tag wins over its category's": cars in both directions, buses not */
  @Test
  public void vehicleOwnTagWinsOverItsCategory() {
    var tags = Map.of("highway", "residential", "motor_vehicle", "no", "motorcar", "yes");
    for (boolean direction : List.of(FORWARD, BACKWARD)) {
      assertTrue(includedModes(tags, direction).contains(mode(PredefinedModeType.CAR)));
      assertTrue(excludedModes(tags, direction).contains(mode(PredefinedModeType.BUS)));
    }
  }

  /** "Bus-only road": buses in both directions, cars not */
  @Test
  public void busOnlyRoad() {
    var tags = Map.of("highway", "residential", "motor_vehicle", "no", "bus", "designated");
    for (boolean direction : List.of(FORWARD, BACKWARD)) {
      assertTrue(includedModes(tags, direction).contains(mode(PredefinedModeType.BUS)));
      assertTrue(excludedModes(tags, direction).contains(mode(PredefinedModeType.CAR)));
    }
  }

  /** "A smaller category wins over a larger one": psv over motor_vehicle, so buses and not cars */
  @Test
  public void smallerCategoryWinsOverLargerOne() {
    var tags = Map.of("highway", "residential", "motor_vehicle", "no", "psv", "yes");
    assertTrue(includedModes(tags, FORWARD).contains(mode(PredefinedModeType.BUS)));
    assertTrue(excludedModes(tags, FORWARD).contains(mode(PredefinedModeType.CAR)));
  }

  /** "A mode's own tag of another kind wins over a category's": a cycle lane over vehicle=no */
  @Test
  public void modeOwnTagOfAnotherKindWinsOverCategory() {
    var tags = Map.of("highway", "residential", "vehicle", "no", "cycleway", "lane");
    for (boolean direction : List.of(FORWARD, BACKWARD)) {
      assertTrue(includedModes(tags, direction).contains(mode(PredefinedModeType.BICYCLE)));
      assertTrue(excludedModes(tags, direction).contains(mode(PredefinedModeType.CAR)));
    }
  }

  /** A public service vehicle's access key, of another kind, wins over motor_vehicle=no */
  @Test
  public void smallerCategoryOfAnotherKindWinsOverLargerOne() {
    var tags = Map.of("highway", "residential", "motor_vehicle", "no", "access:psv", "yes");
    assertTrue(includedModes(tags, FORWARD).contains(mode(PredefinedModeType.BUS)));
    assertTrue(excludedModes(tags, FORWARD).contains(mode(PredefinedModeType.CAR)));
  }

  /** "A tag for a direction wins over a tag for both": cars backward only */
  @Test
  public void tagForDirectionWinsOverTagForBoth() {
    var tags = Map.of("highway", "residential", "motorcar", "yes", "motor_vehicle:forward", "no");
    assertTrue(excludedModes(tags, FORWARD).contains(mode(PredefinedModeType.CAR)));
    assertTrue(includedModes(tags, BACKWARD).contains(mode(PredefinedModeType.CAR)));
  }

  /** "The same mode both allowed and not": bicycles forward only */
  @Test
  public void sameModeBothAllowedAndNot() {
    var tags = Map.of("highway", "residential", "oneway:bicycle", "no", "bicycle:backward", "no");
    assertTrue(includedModes(tags, FORWARD).contains(mode(PredefinedModeType.BICYCLE)));
    assertTrue(excludedModes(tags, BACKWARD).contains(mode(PredefinedModeType.BICYCLE)));
  }

  /** "No tag for the mode": cars and buses not, bicycles and pedestrians left to the default; holds before the fix */
  @Test
  public void noTagForTheMode() {
    var tags = Map.of("highway", "residential", "motor_vehicle", "no");
    var excludedModes = excludedModes(tags, FORWARD);
    assertTrue(excludedModes.containsAll(Set.of(mode(PredefinedModeType.CAR), mode(PredefinedModeType.BUS))));
    assertTrue(excludedModes.stream().noneMatch(
        Set.of(mode(PredefinedModeType.BICYCLE), mode(PredefinedModeType.PEDESTRIAN))::contains));
  }

  /** Bicycles against the flow by oneway:bicycle=no, on a one-way without cycleway tags */
  @Test
  public void bicyclesAgainstTheFlowWithoutCyclewayTags() {
    var tags = Map.of("highway", "residential", "oneway", "yes", "oneway:bicycle", "no");
    assertTrue(includedModes(tags, BACKWARD).contains(mode(PredefinedModeType.BICYCLE)));
    assertTrue(excludedModes(tags, BACKWARD).contains(mode(PredefinedModeType.CAR)));
  }

  /** "Buses against the flow": an opposite bus lane lets buses back, not cars */
  @Test
  public void busesAgainstTheFlow() {
    var tags = Map.of("highway", "residential", "oneway", "yes", "busway", "opposite_lane");
    assertTrue(includedModes(tags, BACKWARD).contains(mode(PredefinedModeType.BUS)));
    assertTrue(excludedModes(tags, BACKWARD).contains(mode(PredefinedModeType.CAR)));
  }

  /** "A tag for both directions does not lift a one-way": bicycles forward only; holds before the fix */
  @Test
  public void tagForBothDirectionsDoesNotLiftOneWay() {
    var tags = Map.of("highway", "residential", "oneway", "yes", "bicycle", "yes");
    assertTrue(includedModes(tags, FORWARD).contains(mode(PredefinedModeType.BICYCLE)));
    assertTrue(excludedModes(tags, BACKWARD).contains(mode(PredefinedModeType.BICYCLE)));
  }

  /** A bus's own tag for a direction, of another kind, wins over vehicle:backward=no */
  @Test
  public void modeOwnTagForDirectionOfAnotherKindWinsOverCategory() {
    var tags = Map.of("highway", "residential", "vehicle:backward", "no", "oneway:bus", "no");
    assertTrue(includedModes(tags, BACKWARD).contains(mode(PredefinedModeType.BUS)));
    assertTrue(excludedModes(tags, BACKWARD).contains(mode(PredefinedModeType.CAR)));
  }

  /** "Bus lane on the right in Australia": buses backward, the direction on the right side of the way, only */
  @Test
  public void busLaneOnTheRightInAustralia() {
    var tags = Map.of("highway", "residential", "access", "no", "busway:right", "lane");
    assertTrue(includedModes(tags, BACKWARD).contains(mode(PredefinedModeType.BUS)));
    assertFalse(includedModes(tags, FORWARD).contains(mode(PredefinedModeType.BUS)));
  }

  /** "Bus lane on the left driving on the right": in the Netherlands buses backward, the direction on the left side */
  @Test
  public void busLaneOnTheLeftDrivingOnTheRight() {
    var modeConversion = createModeConversion(new OsmNetworkReaderSettings(CountryNames.NETHERLANDS));
    var tags = new HashMap<>(Map.of("highway", "residential", "access", "no", "busway:left", "lane"));
    assertTrue(modeConversion.getExplicitlyIncludedModes(tags, BACKWARD, settings).contains(
        mode(PredefinedModeType.BUS)));
    assertFalse(modeConversion.getExplicitlyIncludedModes(tags, FORWARD, settings).contains(
        mode(PredefinedModeType.BUS)));
  }

  /** "Bicycles against the flow": Bond Street, Sydney, its cycleway:both=no keeping no bicycle off */
  @Test
  public void bicyclesAgainstTheFlow() {
    var tags = Map.of(
        "highway", "unclassified", "oneway", "yes", "oneway:bicycle", "no", "cycleway:both", "no");
    assertTrue(includedModes(tags, BACKWARD).contains(mode(PredefinedModeType.BICYCLE)));
    assertFalse(excludedModes(tags, FORWARD).contains(mode(PredefinedModeType.BICYCLE)));
    assertTrue(excludedModes(tags, BACKWARD).contains(mode(PredefinedModeType.CAR)));
  }

  /** "No cycle lane": bicycles left to the default of a residential street, which allows them */
  @Test
  public void noCycleLane() {
    var tags = Map.of("highway", "residential", "cycleway", "no");
    for (boolean direction : List.of(FORWARD, BACKWARD)) {
      assertFalse(excludedModes(tags, direction).contains(mode(PredefinedModeType.BICYCLE)));
    }
  }

  /** "No footpath": pedestrians left to the default of a residential street, which allows them */
  @Test
  public void noFootpath() {
    var tags = Map.of("highway", "residential", "sidewalk", "no");
    assertFalse(excludedModes(tags, FORWARD).contains(mode(PredefinedModeType.PEDESTRIAN)));
  }

  /** "No footpath on a motorway": pedestrians left to the default of a motorway, which keeps them off */
  @Test
  public void noFootpathOnMotorway() {
    var tags = Map.of("highway", "motorway", "sidewalk", "no");
    assertFalse(excludedModes(tags, FORWARD).contains(mode(PredefinedModeType.PEDESTRIAN)));
    assertFalse(includedModes(tags, FORWARD).contains(mode(PredefinedModeType.PEDESTRIAN)));
  }

  /** "A footpath mapped as a way of its own": pedestrians kept off; holds before the fix */
  @Test
  public void footpathMappedAsWayOfItsOwn() {
    var tags = Map.of("highway", "residential", "sidewalk", "separate");
    assertTrue(excludedModes(tags, FORWARD).contains(mode(PredefinedModeType.PEDESTRIAN)));
  }

  /** foot=no keeps pedestrians off, as a key of the mode; holds before the fix */
  @Test
  public void footNoKeepsPedestriansOff() {
    var tags = Map.of("highway", "residential", "foot", "no");
    assertTrue(excludedModes(tags, FORWARD).contains(mode(PredefinedModeType.PEDESTRIAN)));
  }

  /** "Light rail track tagged private", as the L1 track up to level one at Central, Sydney: light rail is left to the
   * default of the railway, while every other mode, such as pedestrians, is kept off */
  @Test
  public void lightRailTrackTaggedPrivate() {
    var excludedModes = excludedModesWithRailways(Map.of("railway", "light_rail", "access", "private"), FORWARD);
    assertNotNull(mode(PredefinedModeType.LIGHTRAIL));
    assertFalse(excludedModes.contains(mode(PredefinedModeType.LIGHTRAIL)));
    assertTrue(excludedModes.contains(mode(PredefinedModeType.PEDESTRIAN)));
  }

  /** "Siding tagged private": trains are left to the default of the railway */
  @Test
  public void sidingTaggedPrivate() {
    var excludedModes = excludedModesWithRailways(
        Map.of("railway", "rail", "service", "siding", "access", "private"), FORWARD);
    assertNotNull(mode(PredefinedModeType.TRAIN));
    assertFalse(excludedModes.contains(mode(PredefinedModeType.TRAIN)));
  }

  /** "Tram track tagged no access": trams are left to the default of the railway */
  @Test
  public void tramTrackTaggedNoAccess() {
    var excludedModes = excludedModesWithRailways(Map.of("railway", "tram", "access", "no"), FORWARD);
    assertNotNull(mode(PredefinedModeType.TRAM));
    assertFalse(excludedModes.contains(mode(PredefinedModeType.TRAM)));
  }

  /** "A private road still loses its modes"; holds before the fix */
  @Test
  public void privateRoadStillLosesItsModes() {
    var excludedModes = excludedModesWithRailways(Map.of("highway", "residential", "access", "private"), FORWARD);
    for (var modeType : List.of(PredefinedModeType.CAR, PredefinedModeType.BUS, PredefinedModeType.BICYCLE,
        PredefinedModeType.PEDESTRIAN)) {
      assertTrue(excludedModes.contains(mode(modeType)));
    }
  }

  /** "Light rail track tagged as a private service road", as the L1 track up to level one at Central, Sydney: light
   * rail, named by the railway tag, keeps it, while the access tag keeps cars off */
  @Test
  public void lightRailTrackTaggedAsPrivateServiceRoad() {
    var tags = Map.of("highway", "service", "railway", "light_rail", "access", "private");
    var includedModes = includedModesWithRailways(tags, FORWARD);
    assertNotNull(mode(PredefinedModeType.LIGHTRAIL));
    assertTrue(includedModes.contains(mode(PredefinedModeType.LIGHTRAIL)));
    assertTrue(excludedModesWithRailways(tags, FORWARD).contains(mode(PredefinedModeType.CAR)));
  }

  /** "Tram tracks in a one-way street", as Scott Street, Newcastle: trams forward only, cars left to the default of
   * the street, which allows them */
  @Test
  public void tramTracksInOneWayStreet() {
    var tags = Map.of("highway", "secondary", "railway", "tram", "oneway", "yes");
    var includedModesForward = includedModesWithRailways(tags, FORWARD);
    assertNotNull(mode(PredefinedModeType.TRAM));
    assertTrue(includedModesForward.contains(mode(PredefinedModeType.TRAM)));
    assertTrue(excludedModesWithRailways(tags, BACKWARD).contains(mode(PredefinedModeType.TRAM)));
    assertFalse(excludedModesWithRailways(tags, FORWARD).contains(mode(PredefinedModeType.CAR)));
  }

  /** "A railway the reader does not read on a cycleway": no rail mode; holds before the fix */
  @Test
  public void railwayTypeNotReadOnCycleway() {
    var tags = Map.of("highway", "cycleway", "railway", "abandoned");
    assertTrue(includedModesWithRailways(tags, FORWARD).stream().noneMatch(Mode::isRailMode));
  }
}
