package org.goplanit.osm.test;

import org.goplanit.logging.Logging;
import org.goplanit.network.MacroscopicNetwork;
import org.goplanit.osm.converter.diagnostics.OsmPlanitEntityIssue;
import org.goplanit.osm.converter.intermodal.OsmIntermodalReader;
import org.goplanit.osm.converter.intermodal.OsmIntermodalReaderFactory;
import org.goplanit.osm.converter.network.OsmNetworkReader;
import org.goplanit.osm.converter.network.OsmNetworkReaderFactory;
import org.goplanit.osm.tags.OsmHighwayTags;
import org.goplanit.osm.tags.OsmRailwayTags;
import org.goplanit.osm.tags.OsmRoadModeTags;
import org.goplanit.utils.graph.Edge;
import org.goplanit.utils.exceptions.PlanItException;
import org.goplanit.utils.graph.directed.Connectivity;
import org.goplanit.utils.id.IdGenerator;
import org.goplanit.utils.locale.CountryNames;
import org.goplanit.utils.misc.Pair;
import org.goplanit.utils.mode.PredefinedModeType;
import org.goplanit.utils.settings.SettingsFileContentType;
import org.goplanit.utils.zoning.connectoid.DirectedConnectoidAccessZoneEntry;
import org.goplanit.utils.zoning.connectoid.ZoneConnectoidType;
import org.goplanit.zoning.Zoning;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * basic *.osm and *.osm.pbf reader test
 * 
 * @author markr
 *
 */
public class BasicOsmReaderTest {
  
  private static Logger LOGGER;
  
  private static final String RESOURCE_DIR = Path.of(".","src","test","resources").toString();

  private static final String SYDNEYCBD_2023_OSM =
      Path.of(RESOURCE_DIR,"osm","sydney-cbd","sydneycbd_2023.osm").toString();

  private static final String STOPS_REACHING_NETWORK_IN_PART_ONCE_PRUNED_OSM = Path.of(
      RESOURCE_DIR,"osm","public-transport","stops_reaching_network_in_part_once_pruned.osm").toString();
  
  private static final String SYDNEYCBD_2023_PBF =
      Path.of(RESOURCE_DIR,"osm","sydney-cbd","sydneycbd_2023.osm.pbf").toString();
  
  private static final String EXAMPLE_REMOTE_URL =
      "https://api.openstreetmap.org/api/0.6/map?bbox=13.465661,52.504055,13.469817,52.506204";

  /** configure for parsing road and pt infrastructure networks (activate rail and disable walk and cycle
   * infrastructure)
   *
   * @param osmReader to configure
   */
  private void configureForRoadAndPt(final OsmIntermodalReader osmReader){

    var highwaySettings = osmReader.getSettings().getNetworkSettings().getHighwaySettings();

    /* test out excluding a particular type highway:road from parsing */
    highwaySettings.deactivateOsmHighwayType(OsmHighwayTags.CYCLEWAY);
    highwaySettings.deactivateOsmHighwayType(OsmHighwayTags.FOOTWAY);
    highwaySettings.deactivateOsmHighwayType(OsmHighwayTags.PEDESTRIAN);

    /* activate railways */
    osmReader.getSettings().getNetworkSettings().activateRailwayParser(true);
  }

  @BeforeAll
  public static void setUp() throws Exception {
    if (LOGGER == null) {
      LOGGER = Logging.createLogger(BasicOsmReaderTest.class);
    } 
  }

  /**
   * run garbage collection after each test as it apparently is not triggered properly within
   * in some test environments (or takes too long before being triggered)
   */
  @AfterEach
  public void afterTest() {
    IdGenerator.reset();
    System.gc();
  }

  @AfterAll
  public static void tearDown() {
    Logging.closeLogger(LOGGER); 
  }  

  /**
   * test *.osm format parsing on small network just collecting road infrastructure
   */
  @Test
  public void osmReaderRoadInfrastructureTest() {
    try {
      OsmNetworkReader osmReader = OsmNetworkReaderFactory.create(SYDNEYCBD_2023_OSM, CountryNames.AUSTRALIA);
      osmReader.getSettings().setRetainOsmTags(true);
      var highwaySettings = osmReader.getSettings().getHighwaySettings();

      /* test out excluding a particular type highway:road from parsing */
      highwaySettings.deactivateOsmHighwayType(OsmHighwayTags.ROAD);
      
      /* test out setting different defaults for the highway:primary type*/
      highwaySettings.overwriteCapacityMaxDensityDefaults(
              OsmHighwayTags.PRIMARY, 2200.0, 180.0);
      
      /* add railway mode tram to secondary_link type, since it is allowed on this type of link */
      highwaySettings.addAllowedOsmHighwayModes(OsmHighwayTags.SECONDARY, OsmRailwayTags.TRAM);

      OsmNetworkSettingsTestCaseUtils.sydney2023MinimiseVerifiedWarnings(osmReader.getSettings());
      /* weak connectivity on purpose, so that both notions stay covered by the suite. The Melbourne cases exercise
       * the strong default. On an extract this small the two differ markedly, since the clip truncates one way
       * streets into pockets that the strong notion then treats as subnetworks of their own */
      osmReader.getSettings().activateRemoveDanglingSubnetworks(
          PredefinedModeType.CAR, 20, Integer.MAX_VALUE, Connectivity.WEAK);

      MacroscopicNetwork network = osmReader.read();
      assertNotNull(network);

      // when input source is updated this will fail, mainly meant to serve as check to flag a change when any changes
      // are made to how OSM data is parsed and make sure the changes are deemed correct
      assertEquals(1, network.getTransportLayers().size());
      /* car access is withdrawn on 16 segments without removing anything, since every link involved is still open to
       * another mode. What is removed are the ways carrying a denying access value, which lose their modes in both
       * directions and so leave nothing behind */
      assertEquals(1008, network.getTransportLayers().getFirst().getLinks().size());
      assertEquals(1837, network.getTransportLayers().getFirst().getLinkSegments().size());
      assertEquals(829, network.getTransportLayers().getFirst().getNodes().size());

      assert network.getTransportLayers().getFirst().getLinks().stream().allMatch(
              Edge::hasInputProperty) : "OSM tags not retained on all links";

      //todo flesh out this assert as not all nodes will have tags...
      //assert network.getTransportLayers().getFirst().getNodes().stream().allMatch(Vertex::hasInputProperty) :
      //    "OSM tags not retained on all nodes";

    }catch(Exception e) {
      LOGGER.severe(e.getMessage());      
      e.printStackTrace();
      fail("osmReaderRoadInfrastructureTest");
    }
  }

  /**
   * test *.osm format parsing on small network collecting both road, rail AND stops, platforms, stations, e.g.
   * inter-modal support
   */
  @Test
  public void osmReaderRoadAndPtTest() {
    try {
      OsmIntermodalReader osmReader = OsmIntermodalReaderFactory.create(SYDNEYCBD_2023_OSM, CountryNames.AUSTRALIA);
      configureForRoadAndPt(osmReader);
      osmReader.getSettings().getNetworkSettings().setConsolidateLinkSegmentTypes(true);

      OsmNetworkSettingsTestCaseUtils.sydney2023MinimiseVerifiedWarnings(osmReader.getSettings().getNetworkSettings());
      OsmPtSettingsTestCaseUtils.sydney2023MinimiseVerifiedWarnings(
          osmReader.getSettings().getPublicTransportSettings());
      /* weak connectivity on purpose, see the note in #osmReaderRoadInfrastructureTest */
      osmReader.getSettings().getNetworkSettings().activateRemoveDanglingSubnetworks(
          PredefinedModeType.CAR, 20, Integer.MAX_VALUE, Connectivity.WEAK);

      Pair<MacroscopicNetwork, Zoning> resultPair = osmReader.read();
      MacroscopicNetwork network = resultPair.first();
      Zoning zoning = resultPair.second();
            
      assertNotNull(network);
      assertNotNull(zoning);
      
      assertFalse(network.getTransportLayers().isEmpty());
      assertFalse(network.getTransportLayers().getFirst().isEmpty());
      assertTrue(zoning.getOdZones().isEmpty());
      assertFalse(zoning.getTransferZones().isEmpty());

      // when input source is updated this will fail, mainly meant to serve as check to flag a change when any changes
      // are made to how OSM data is parsed and make sure the changes are deemed correct
      assertEquals(1, network.getTransportLayers().size());

      /* car access is withdrawn on 24 segments without removing anything, since each link involved remains open to
       * another mode. What is removed are the ways carrying a denying access value, which lose their modes in both
       * directions and so leave nothing behind. Rail track tagged one-way has one direction only, and four train
       * platforms connected in one direction only gain a connectoid in the other, breaking three links */
      assertEquals(1172, network.getTransportLayers().getFirst().getLinks().size());
      assertEquals(2079, network.getTransportLayers().getFirst().getLinkSegments().size());
      assertEquals(981, network.getTransportLayers().getFirst().getNodes().size());

      assertEquals(0, zoning.getOdZones().size() );
      assertEquals(104, zoning.getTransferZones().size() );
      assertEquals(8, zoning.getTransferZoneGroups().size());
      assertEquals(0, zoning.getOdConnectoids().size());

      var tConnectoids = zoning.getTransferConnectoids();

      var noneTypeAccessEntries = tConnectoids.stream().flatMap(
          c ->c.getAccessZoneEntriesStream(ZoneConnectoidType.NONE)).count();
      var unknownTypeAccessEntries = tConnectoids.stream().flatMap(
          c ->c.getAccessZoneEntriesStream(ZoneConnectoidType.UNKNOWN)).count();
      var ptStopTypeAccessLinkSegments = tConnectoids.stream().flatMap(
          c ->c.getAccessZoneEntriesStream(ZoneConnectoidType.PT_VEHICLE_STOP)).
          map( e -> (DirectedConnectoidAccessZoneEntry)e).
          mapToLong(e -> e.getAccessLinkSegments().size()).sum();
      var accessZoneEntries = tConnectoids.stream().flatMap(
          c ->c.getAccessZoneEntriesStream(ZoneConnectoidType.ZONE_ACCESS)).count();
      var egressZoneEntries = tConnectoids.stream().flatMap(
          c ->c.getAccessZoneEntriesStream(ZoneConnectoidType.ZONE_EGRESS)).count();
      var accessEgressZoneEntries = tConnectoids.stream().flatMap(
          c ->c.getAccessZoneEntriesStream(ZoneConnectoidType.ZONE_ACCESS_EGRESS)).count();

      assertEquals(0, noneTypeAccessEntries);
      assertEquals(0, unknownTypeAccessEntries);
      assertEquals(127, ptStopTypeAccessLinkSegments);
      /* a zone's bicycle and pedestrian accesses share one connectoid, both modes reaching it in both directions, so
       * none is access or egress only */
      assertEquals(0, accessZoneEntries);
      assertEquals(0, egressZoneEntries);
      assertEquals(93, accessEgressZoneEntries);

      /* the transfer zones reaching the network only in part once the read has finished */
      var planitEntityDiagnostics = osmReader.getPlanitEntityDiagnostics();
      assertEquals(List.of(), planitEntityDiagnostics.getEntityIds(
          OsmPlanitEntityIssue.TRANSFER_ZONE_ACCESS_EGRESS_WITHOUT_STOP));
      assertEquals(List.of(), planitEntityDiagnostics.getEntityIds(
          OsmPlanitEntityIssue.TRANSFER_ZONE_STOP_WITHOUT_ACCESS_EGRESS));

      assertTrue(network.getTransportLayers().getFirst().supports(PredefinedModeType.BUS));
      assertTrue(network.getTransportLayers().getFirst().supports(PredefinedModeType.TRAIN));
      assertTrue(network.getTransportLayers().getFirst().supports(PredefinedModeType.TRAM));
      assertTrue(network.getTransportLayers().getFirst().supports(PredefinedModeType.LIGHTRAIL));
      assertTrue(network.getTransportLayers().getFirst().supports(PredefinedModeType.FERRY));
      
    }catch(Exception e) {
      LOGGER.severe(e.getMessage());      
      e.printStackTrace();
      fail();      
    }
  }

  /**
   * Transfer zones reaching the network only in part once pruning has run, on a hand-made file where buses and
   * pedestrians keep only their largest network:
   * <pre>
   *   side street (residential), the largest pedestrian network, but a bus network of its own
   *
   *                14
   *                |
   *     11 ------- 12 ------- 13
   *          102
   *
   *   main road (primary, foot=no), the largest bus network, about 550 m south
   *
   *                                   6
   *                                   |
   *      1 ------- 2 ------- 3 ------- 4
   *          101             |
   *       201---202          5
   *       footway, a pedestrian network of its own
   * </pre>
   * Buses lose the side street, so stop 102 keeps its access and egress but loses its stop, is recorded, and then goes
   * as dangling, no vehicle stopping there. Pedestrians lose the footway, the only walkable way within reach of stop
   * 101, so it keeps its stop but loses its access and egress, and stays
   */
  @Test
  public void osmReaderRecordsTransferZonesReachingNetworkInPartOncePruned() throws PlanItException {
    OsmIntermodalReader osmReader = OsmIntermodalReaderFactory.create(
        STOPS_REACHING_NETWORK_IN_PART_ONCE_PRUNED_OSM, CountryNames.AUSTRALIA);
    var networkSettings = osmReader.getSettings().getNetworkSettings();
    networkSettings.getHighwaySettings().activateOsmHighwayTypes(OsmHighwayTags.FOOTWAY);
    networkSettings.deactivateRemoveDanglingSubnetworks();
    networkSettings.activateRemoveDanglingSubnetworks(PredefinedModeType.BUS);
    networkSettings.activateRemoveDanglingSubnetworks(PredefinedModeType.PEDESTRIAN);

    var zoning = osmReader.read().second();

    var planitEntityDiagnostics = osmReader.getPlanitEntityDiagnostics();
    assertEquals(List.of("102"), planitEntityDiagnostics.getEntityIds(
        OsmPlanitEntityIssue.TRANSFER_ZONE_ACCESS_EGRESS_WITHOUT_STOP));
    assertEquals(List.of("101"), planitEntityDiagnostics.getEntityIds(
        OsmPlanitEntityIssue.TRANSFER_ZONE_STOP_WITHOUT_ACCESS_EGRESS));
    assertTrue(zoning.getTransferZones().stream().noneMatch(zone -> zone.getExternalId().equals("102")));
    assertTrue(zoning.getTransferZones().stream().anyMatch(zone -> zone.getExternalId().equals("101")));
  }

  /**
   * An intermodal read with the public transport parser switched off gives no result and leaves the parser off
   */
  @Test
  public void osmIntermodalReaderReturnsNullWithPublicTransportOff() throws PlanItException {
    OsmIntermodalReader osmReader = OsmIntermodalReaderFactory.create(
        STOPS_REACHING_NETWORK_IN_PART_ONCE_PRUNED_OSM, CountryNames.AUSTRALIA);
    osmReader.getSettings().getPublicTransportSettings().activateParser(false);

    assertNull(osmReader.read());
    assertFalse(osmReader.getSettings().getPublicTransportSettings().isParserActive());
  }

  /**
   * An intermodal read whose network and public transport settings name different OSM files gives no result, and each
   * keeps its own file
   */
  @Test
  public void osmIntermodalReaderReturnsNullWithDifferentInputSources() throws PlanItException {
    OsmIntermodalReader osmReader = OsmIntermodalReaderFactory.create(
        STOPS_REACHING_NETWORK_IN_PART_ONCE_PRUNED_OSM, CountryNames.AUSTRALIA);
    var networkInputSource = osmReader.getSettings().getNetworkSettings().getInputSource();
    osmReader.getSettings().getPublicTransportSettings().setInputSource(SYDNEYCBD_2023_OSM);
    var publicTransportInputSource = osmReader.getSettings().getPublicTransportSettings().getInputSource();

    assertNull(osmReader.read());
    assertEquals(networkInputSource, osmReader.getSettings().getNetworkSettings().getInputSource());
    assertEquals(publicTransportInputSource, osmReader.getSettings().getPublicTransportSettings().getInputSource());
  }

  /**
   * An intermodal read that removes dangling subnetworks, consolidates intersections, computes green ratios and
   * removes dangling zones leaves every setting as it was given: the settings written with every key before and after
   * the read are the same
   *
   * @param tempDir folder for the settings files written
   */
  @Test
  public void osmIntermodalReaderLeavesSettingsAsGiven(@TempDir Path tempDir) throws PlanItException, IOException {
    OsmIntermodalReader osmReader = OsmIntermodalReaderFactory.create(
        STOPS_REACHING_NETWORK_IN_PART_ONCE_PRUNED_OSM, CountryNames.AUSTRALIA);
    var networkSettings = osmReader.getSettings().getNetworkSettings();
    networkSettings.getHighwaySettings().activateOsmHighwayTypes(OsmHighwayTags.FOOTWAY);
    networkSettings.deactivateRemoveDanglingSubnetworks();
    networkSettings.activateRemoveDanglingSubnetworks(PredefinedModeType.BUS);
    networkSettings.activateRemoveDanglingSubnetworks(PredefinedModeType.PEDESTRIAN);
    networkSettings.getIntersectionSettings().setConsolidateIntersections(true);
    networkSettings.getIntersectionSettings().setComputeGreenRatiosAndSaturationFlowFactors(true);
    var settingsBefore = tempDir.resolve("settings_before.yaml");
    osmReader.getSettings().writeToYamlFile(settingsBefore, SettingsFileContentType.ALL_KEYS, true);

    assertNotNull(osmReader.read());

    var settingsAfter = tempDir.resolve("settings_after.yaml");
    osmReader.getSettings().writeToYamlFile(settingsAfter, SettingsFileContentType.ALL_KEYS, true);
    assertEquals(Files.readAllLines(settingsBefore), Files.readAllLines(settingsAfter));
  }

  /**
   * test *.osm.pbf format parsing on small network
   */
  @Test
  public void pbfReadertest() {
    try {
      OsmNetworkReader osmReader = OsmNetworkReaderFactory.create(SYDNEYCBD_2023_PBF, CountryNames.AUSTRALIA);
      OsmNetworkSettingsTestCaseUtils.sydney2023MinimiseVerifiedWarnings(osmReader.getSettings());
      /* weak connectivity on purpose, so that both notions stay covered by the suite. The Melbourne cases exercise
       * the strong default. On an extract this small the two differ markedly, since the clip truncates one way
       * streets into pockets that the strong notion then treats as subnetworks of their own */
      osmReader.getSettings().activateRemoveDanglingSubnetworks(
          PredefinedModeType.CAR, 20, Integer.MAX_VALUE, Connectivity.WEAK);
      MacroscopicNetwork network = osmReader.read();
      assertNotNull(network);
    }catch(Exception e) {
      LOGGER.severe(e.getMessage());
      e.printStackTrace();
      fail();
    }
  }

  /**
   * test if we can parse from cloud based URL instead of local fule
   */
  @Test
  public void osmReaderUrlStreamTest() {
    try {
      
      URL exampleUrl = new URL(EXAMPLE_REMOTE_URL);
      OsmNetworkReader osmReader = OsmNetworkReaderFactory.create(exampleUrl, CountryNames.GERMANY);
      osmReader.getSettings().setInputSource(EXAMPLE_REMOTE_URL);
      
      osmReader.getSettings().getHighwaySettings().deactivateAllOsmHighwayTypesExcept(OsmHighwayTags.FOOTWAY);
      osmReader.getSettings().getHighwaySettings().deactivateAllOsmRoadModesExcept(OsmRoadModeTags.FOOT);
                        
      MacroscopicNetwork network = osmReader.read();
      assertNotNull(network);

    }catch(Exception e) {
      LOGGER.severe(e.getMessage());      
      e.printStackTrace();
      fail();      
    }    
  }
  
}
