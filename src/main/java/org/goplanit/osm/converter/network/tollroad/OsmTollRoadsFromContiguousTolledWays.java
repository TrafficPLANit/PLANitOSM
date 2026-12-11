package org.goplanit.osm.converter.network.tollroad;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.goplanit.osm.util.PlanitOsmUtils;
import org.goplanit.utils.misc.Pair;
import org.goplanit.utils.network.layer.physical.Node;

/**
 * Used only by the toll road integrator of this package: the toll roads to build from one layer's tolled ways, each
 * made of contiguous tolled ways that are eligible to join, with which tolled ways are adjacent, for the warnings asked
 * for after.
 * <p>
 * Why: the ways are joined in steps that each ask which ways are adjacent, so the steps and what they share sit in a
 * class of their own, made once per layer, as the traffic signal integrator puts each pass in a class of its own; the
 * integrator keeps to tracking the tolled ways and registering the toll roads.
 * </p>
 *
 * @author markr
 */
final class OsmTollRoadsFromContiguousTolledWays {

  /** the tolled ways of the layer, in ascending OSM way id */
  private final List<OsmTolledWay> tolledWays;

  /** each pair of adjacent tolled ways once, lower way id first, with the first node they share, in ascending order of
   * the lower then the higher way id */
  private final Map<Pair<OsmTolledWay, OsmTolledWay>, Node> adjacentWayPairs;

  /**
   * Find which tolled ways are adjacent, from the network's own links at each node: for each way, each end node of its
   * links, each link at that node, the tolled way whose OSM way id is that link's external id
   *
   * @return each pair of adjacent tolled ways once, lower way id first, with the first node they share, in ascending
   * order of the lower then the higher way id
   */
  private Map<Pair<OsmTolledWay, OsmTolledWay>, Node> findAdjacentWayPairs() {
    var tolledWaysById = new HashMap<Long, OsmTolledWay>();
    tolledWays.forEach(way -> tolledWaysById.put(way.getOsmWayId(), way));
    var adjacentPairs = new LinkedHashMap<Pair<OsmTolledWay, OsmTolledWay>, Node>();
    for (var way : tolledWays) {
      var nodeSharedByHigherWay = new TreeMap<Long, Node>();
      way.streamLinks().flatMap(link -> Stream.<Node>of(link.getNodeA(), link.getNodeB())).forEach(node -> {
        for (var edge : node.getEdges()) {
          var otherWayId = PlanitOsmUtils.parseOsmIdOrNull(edge);
          if (otherWayId != null && otherWayId > way.getOsmWayId() && tolledWaysById.containsKey(otherWayId)) {
            nodeSharedByHigherWay.putIfAbsent(otherWayId, node);
          }
        }
      });
      nodeSharedByHigherWay.forEach(
          (otherWayId, node) -> adjacentPairs.put(Pair.of(way, tolledWaysById.get(otherWayId)), node));
    }
    return adjacentPairs;
  }

  /**
   * Constructor, joining the tolled ways into the toll roads to build
   *
   * @param tolledWays of the layer, in ascending OSM way id
   */
  public OsmTollRoadsFromContiguousTolledWays(List<OsmTolledWay> tolledWays) {
    this.tolledWays = tolledWays;
    this.adjacentWayPairs = findAdjacentWayPairs();
    // TODO: #92 join the eligible adjacent ways into toll roads (joinEligibleAdjacentWays), given by getTollRoads
  }
}
