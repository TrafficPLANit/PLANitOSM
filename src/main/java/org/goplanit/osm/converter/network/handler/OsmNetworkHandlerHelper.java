package org.goplanit.osm.converter.network.handler;

import java.util.*;
import java.util.logging.Logger;

import org.goplanit.utils.id.IdAbleUtils;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLink;

/**
 * Helper class for the OSM network handlers, providing static helper methods that reflect common code across various
 * handlers that are not considered general enough to be part of a utility class.
 * 
 * @author markr
 *
 */
public class OsmNetworkHandlerHelper {

  /** utilities, not to be instantiated */
  private OsmNetworkHandlerHelper(){}
  
  /** the logger to use */
  public static final Logger LOGGER = Logger.getLogger(OsmNetworkHandlerHelper.class.getCanonicalName());


  /** add link entries in addition set to destination set, a way new to the destination getting a set ordered by link
   * id, so its links are always given in the same order
   * @param addition to add
   * @param destination to add to
   */
  public static void addAllTo(Map<Long, Set<MacroscopicLink>> addition, Map<Long, Set<MacroscopicLink>> destination) {
    addition.forEach( (osmWayId, links) -> {
      destination.putIfAbsent(osmWayId, new TreeSet<>(IdAbleUtils.byId()));
      destination.get(osmWayId).addAll(links);
    });
  }

}
