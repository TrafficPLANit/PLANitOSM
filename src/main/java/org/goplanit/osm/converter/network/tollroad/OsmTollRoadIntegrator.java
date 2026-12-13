package org.goplanit.osm.converter.network.tollroad;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.goplanit.osm.converter.network.OsmNetworkLayerModeConversion;
import org.goplanit.osm.converter.network.data.OsmNetworkReaderLayerData;
import org.goplanit.osm.tags.OsmHighwayTags;
import org.goplanit.osm.tags.OsmTollTags;
import org.goplanit.osm.tags.OsmWaterwayTags;
import org.goplanit.osm.util.PlanitOsmUtils;
import org.goplanit.utils.mode.Mode;
import org.goplanit.utils.network.layer.MacroscopicNetworkLayer;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLink;
import org.goplanit.utils.network.layer.physical.LinkSegmentUtils;

/**
 * Turns the tolled ways recorded while one network layer is parsed into the layer's toll roads. It runs once the
 * layer's links are complete and broken at every junction node: it groups the tolled ways into toll roads and registers
 * each, with its link segments and who pays, in the order of the lowest OSM way id each holds.
 * <p>
 * Why: OSM tags a toll on each way, while a toll road is the whole road, so the ways are grouped before a toll road is
 * registered, and the tags they are grouped by stay in the reader. Recording while parsing and acting at the end of the
 * layer, as the traffic signal integrator does, finds every link each way became after breaking.
 * </p>
 *
 * @author markr
 */
public class OsmTollRoadIntegrator {

  // TODO: #92 reset, and the wiring in OsmNetworkLayerParser: until then no read creates or runs this integrator

  /** the layer to register the toll roads in */
  private final MacroscopicNetworkLayer networkLayer;

  /** the data the reader keeps of the layer, giving the links each OSM way became */
  private final OsmNetworkReaderLayerData layerData;

  /** the conversion of OSM modes to the layer's modes, giving who pays on a tolled way from its tags */
  private final OsmNetworkLayerModeConversion modeConversion;

  /** the toll road settings of the reader */
  private final OsmTollRoadSettings tollRoadSettings;

  /** the tags of each tolled way tracked while the layer is parsed, by OSM way id, in ascending id */
  private final Map<Long, Map<String, String>> trackedTolledWayTags = new TreeMap<>();

  /**
   * Create the tolled ways from the tags tracked while the layer was parsed, in ascending OSM way id: per way its
   * links, as many as breaking made of it, the road modes they allow, and who pays. A ferry whose links allow no
   * motorised road mode carries passengers only, its fare that of a public transport service, and a way where no mode
   * pays is not tolled, so both are left out
   *
   * @return the tolled ways, in ascending OSM way id
   */
  private List<OsmTolledWay> createTolledWays() {
    var roadModes = networkLayer.getSupportedModes().stream().filter(Mode::isRoadMode).collect(Collectors.toList());
    var tolledWays = new ArrayList<OsmTolledWay>(trackedTolledWayTags.size());
    for (var tracked : trackedTolledWayTags.entrySet()) {
      long osmWayId = tracked.getKey();
      var tags = tracked.getValue();
      var links = layerData.findPlanitLinksByOsmWayId(osmWayId);
      var linkSegments = links.stream().flatMap(link -> link.getLinkSegments().stream()).collect(Collectors.toList());
      var roadModesAllowed = new HashSet<>(roadModes);
      roadModesAllowed.removeAll(LinkSegmentUtils.findModesAllowedByNone(roadModes, linkSegments));
      /* left out: a ferry carrying passengers only, its fare that of a public transport service */
      if (OsmWaterwayTags.isWaterBasedWay(tags) && roadModesAllowed.stream().noneMatch(Mode::isMotorisedRoadMode)) {
        continue;
      }
      var pricedModeInfo = modeConversion.findPricedModeInfo(osmWayId, tags, roadModesAllowed);
      /* left out: a way where no mode pays, which is not tolled */
      if (pricedModeInfo == null) {
        continue;
      }
      tolledWays.add(new OsmTolledWay(osmWayId, tags, links, roadModesAllowed, pricedModeInfo));
    }
    return tolledWays;
  }

  /**
   * Register the toll roads to build, in the order of the lowest OSM way id each holds. Registers none yet
   *
   * @param tollRoadsFromWays the toll roads to build, from the layer's tolled ways
   */
  private void registerTollRoads(OsmTollRoadsFromContiguousTolledWays tollRoadsFromWays) {
    // TODO: #92 register each toll road with its link segments and who pays (task 5.3 of the toll road change)
  }

  /**
   * Constructor
   *
   * @param networkLayer to register the toll roads in
   * @param layerData of the layer, giving the links each OSM way became
   * @param modeConversion of the layer, giving who pays on a tolled way from its tags
   * @param tollRoadSettings of the reader
   */
  public OsmTollRoadIntegrator(
      MacroscopicNetworkLayer networkLayer,
      OsmNetworkReaderLayerData layerData,
      OsmNetworkLayerModeConversion modeConversion,
      OsmTollRoadSettings tollRoadSettings) {
    this.networkLayer = networkLayer;
    this.layerData = layerData;
    this.modeConversion = modeConversion;
    this.tollRoadSettings = tollRoadSettings;
  }

  /**
   * Track the tags of a link's OSM way when the way is tolled for any mode and is a highway or a ferry, once per way: a
   * circular way made into several links is tracked once. The link itself is not kept, as breaking makes more links of
   * it later, so the toll roads are built from every link the layer data has for the way
   *
   * @param link created
   * @param tags of the OSM way it is created from
   */
  public void trackIfTolledForAnyMode(MacroscopicLink link, Map<String, String> tags) {
    if (!OsmTollTags.isTolledForAnyMode(tags)
        || !(OsmHighwayTags.hasHighwayKeyTag(tags) || OsmWaterwayTags.isWaterBasedWay(tags))) {
      return;
    }
    trackedTolledWayTags.putIfAbsent(PlanitOsmUtils.parseOsmId(link), tags);
  }

  /**
   * Turn the tolled ways tracked while the layer was parsed into the layer's toll roads, once its links are broken at
   * every junction node: the tolled ways with their links and who pays, see {@link #createTolledWays()}, grouped into
   * the toll roads to build, see {@link OsmTollRoadsFromContiguousTolledWays}, each registered in the order of the
   * lowest OSM way id it holds, see {@link #registerTollRoads(OsmTollRoadsFromContiguousTolledWays)}. The tracked tags
   * are left as they are, for {@code reset()} to clear once it is added (#92)
   */
  public void execute() {
    var tolledWays = createTolledWays();
    if (tolledWays.isEmpty()) {
      return;
    }
    registerTollRoads(new OsmTollRoadsFromContiguousTolledWays(tolledWays));
  }
}
