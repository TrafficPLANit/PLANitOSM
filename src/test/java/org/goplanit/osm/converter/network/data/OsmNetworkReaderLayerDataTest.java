package org.goplanit.osm.converter.network.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.logging.Logger;

import org.goplanit.logging.Logging;
import org.goplanit.network.MacroscopicNetwork;
import org.goplanit.utils.geo.PlanitJtsUtils;
import org.goplanit.utils.id.IdGenerator;
import org.goplanit.utils.id.IdGroupingToken;
import org.goplanit.utils.network.layer.physical.Node;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;

/**
 * Tests the data the OSM network reader keeps per layer: the PLANit links a location is internal to, and the links
 * each OSM way became
 *
 * @author markr
 */
public class OsmNetworkReaderLayerDataTest {

  /** the logger, giving the log output PLANit's format */
  private static Logger LOGGER = null;

  /**
   * Create the logger once for all tests of the class
   *
   * @throws Exception when the log file cannot be opened
   */
  @BeforeAll
  public static void setUpLogger() throws Exception {
    if (LOGGER == null) {
      LOGGER = Logging.createLogger(OsmNetworkReaderLayerDataTest.class);
    }
  }

  /** Close the logger after all tests of the class */
  @AfterAll
  public static void tearDownLogger() {
    Logging.closeLogger(LOGGER);
  }

  @BeforeEach
  public void setUp() {
    IdGenerator.reset();
  }

  @AfterEach
  public void tearDown() {
    IdGenerator.reset();
  }

  /**
   * A link the reader added itself, such as one connecting a dangling ferry stop, comes from no OSM way and so has no
   * OSM way id; a location registered as internal to it is found on that link as it is
   */
  @Test
  public void locationInternalToLinkWithoutOsmWayIsFoundOnIt() {
    var network = new MacroscopicNetwork(IdGroupingToken.collectGlobalToken());
    var layer = network.getTransportLayers().getFactory().registerNew();
    var nodeA = layer.getNodes().getFactory().registerNew();
    nodeA.setPosition(PlanitJtsUtils.createPoint(0, 0));
    var nodeB = layer.getNodes().getFactory().registerNew();
    nodeB.setPosition(PlanitJtsUtils.createPoint(2, 0));
    var link = layer.getLinks().getFactory().registerNew(nodeA, nodeB, 0.002, true);
    link.setGeometry(PlanitJtsUtils.createLineString(new Coordinate(0, 0), new Coordinate(1, 0), new Coordinate(2, 0)));
    var location = PlanitJtsUtils.createPoint(1, 0);
    var layerData = new OsmNetworkReaderLayerData();
    layerData.registerLocationAsInternalToPlanitLink(location, link);

    assertEquals(List.of(link), layerData.findPlanitLinksWithInternalLocation(location));
  }

  /**
   * The links of an OSM way: a way broken into three links gives the three, in ascending link id whatever the order
   * they were recorded in; a way not broken gives its one link; a way the layer has no link of gives none
   */
  @Test
  public void linksOfWayFoundWhetherBrokenOrNot() {
    /*
     *   0 ------- 1 ------- 2 ------- 3        way 7, broken at nodes 1 and 2 into links 0-1, 1-2 and 2-3
     *
     *   4 ------- 5                            way 8, not broken, one link 4-5
     *
     *   way 9: no link
     */
    var network = new MacroscopicNetwork(IdGroupingToken.collectGlobalToken());
    var layer = network.getTransportLayers().getFactory().registerNew();
    var nodes = new ArrayList<Node>();
    for (int index = 0; index < 6; ++index) {
      var node = layer.getNodes().getFactory().registerNew();
      node.setPosition(PlanitJtsUtils.createPoint(index, 0));
      nodes.add(node);
    }
    var wayLink0 = layer.getLinks().getFactory().registerNew(nodes.get(0), nodes.get(1), 0.001, true);
    var wayLink1 = layer.getLinks().getFactory().registerNew(nodes.get(1), nodes.get(2), 0.001, true);
    var wayLink2 = layer.getLinks().getFactory().registerNew(nodes.get(2), nodes.get(3), 0.001, true);
    var notBrokenLink = layer.getLinks().getFactory().registerNew(nodes.get(4), nodes.get(5), 0.001, true);

    var layerData = new OsmNetworkReaderLayerData();
    layerData.registerPlanitLinkByOsmWayId(wayLink0, 7);
    layerData.updateOsmWaysWithMultiplePlanitLinks(7L, new HashSet<>(List.of(wayLink2, wayLink0, wayLink1)));
    layerData.registerPlanitLinkByOsmWayId(notBrokenLink, 8);

    assertEquals(List.of(wayLink0, wayLink1, wayLink2), List.copyOf(layerData.findPlanitLinksByOsmWayId(7)));
    assertEquals(List.of(notBrokenLink), List.copyOf(layerData.findPlanitLinksByOsmWayId(8)));
    assertTrue(layerData.findPlanitLinksByOsmWayId(9).isEmpty());
  }
}
