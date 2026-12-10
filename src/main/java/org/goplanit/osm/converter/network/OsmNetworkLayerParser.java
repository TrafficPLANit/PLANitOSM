package org.goplanit.osm.converter.network;

import de.topobyte.osm4j.core.model.iface.OsmNode;
import de.topobyte.osm4j.core.model.iface.OsmWay;
import org.goplanit.graph.directed.modifier.event.handler.SyncXmlIdToIdBreakEdgeSegmentHandler;
import org.goplanit.graph.modifier.event.handler.SyncXmlIdToIdBreakEdgeHandler;
import org.goplanit.network.layer.macroscopic.AccessGroupPropertiesFactory;
import org.goplanit.osm.converter.network.data.OsmNetworkReaderData;
import org.goplanit.osm.converter.network.data.OsmNetworkReaderLayerData;
import org.goplanit.osm.converter.network.handler.OsmNetworkMainProcessingHandler;
import org.goplanit.osm.converter.network.intersection.trafficsignal.OsmTrafficSignalIntegrator;
import org.goplanit.network.layer.macroscopic.ModifiedLinkSegmentTypes;
import org.goplanit.osm.converter.network.settings.OsmNetworkReaderSettings;
import org.goplanit.osm.tags.*;
import org.goplanit.osm.util.*;
import org.goplanit.utils.arrays.ArrayUtils;
import org.goplanit.utils.exceptions.PlanItException;
import org.goplanit.utils.exceptions.PlanItRunTimeException;
import org.goplanit.utils.geo.PlanitJtsCrsUtils;
import org.goplanit.utils.geo.PlanitJtsUtils;
import org.goplanit.utils.graph.Edge;
import org.goplanit.utils.misc.Pair;
import org.goplanit.utils.mode.Mode;
import org.goplanit.utils.mode.TrackModeType;
import org.goplanit.utils.network.layer.MacroscopicNetworkLayer;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLink;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLinkSegment;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLinkSegmentType;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLinkSegmentUtils;
import org.goplanit.utils.network.layer.physical.Link;
import org.goplanit.utils.network.layer.physical.Node;
import org.locationtech.jts.geom.LineString;

import java.util.*;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import static org.goplanit.osm.util.OsmTagUtils.PLANIT_OSM_TAGS_INPUT_PROPERTY_KEY;
import static org.goplanit.utils.misc.CharacterUtils.COMMA;
import static org.goplanit.utils.misc.CharacterUtils.COLON;

/**
 * Takes care of populating a PLANit layer based on the OSM way information that has been identified
 * as relevant to this layer by the {@link OsmNetworkMainProcessingHandler}
 * 
 * @author markr
 *
 */
public class OsmNetworkLayerParser {
  
  /** logger to use */
  private static final Logger LOGGER = Logger.getLogger(OsmNetworkLayerParser.class.getCanonicalName());
  
  // local members only
         
  /** track all data that maps OSM entities to PLANit entities here */
  private final OsmNetworkReaderLayerData layerData;
    
  /** track all modified link segment types compared to the original defaults used in OSM, for efficient updates of
   * the PLANit link segment types while parsing */
  private final ModifiedLinkSegmentTypes modifiedLinkSegmentTypes = new ModifiedLinkSegmentTypes();  
  
  // references
  
  /** reference to network wide tracked network reader data */
  private final OsmNetworkReaderData networkData;
    
  /** settings relevant to this parser */
  private final OsmNetworkReaderSettings settings;
    
  /** the network layer to use */
  private final MacroscopicNetworkLayer networkLayer;
  
  /** dedicated functionality to parse supported OSM modes */
  private final OsmNetworkLayerModeConversion modeParser;
  
  /** geo utility instance based on network wide crs this layer is part of */
  private final PlanitJtsCrsUtils geoUtils;

  /** the integrator of traffic signals run on the layer, null when intersections are not parsed */
  private OsmTrafficSignalIntegrator trafficSignalIntegrator;
  
  /** listener with functionality to sync XML ids to unique internal id upon breaking a link, ensures that
   * when persisting
   * OSM network by XML id,  we do not have duplicate ids */
  private final SyncXmlIdToIdBreakEdgeHandler syncXmlIdToIdOnBreakLink = new SyncXmlIdToIdBreakEdgeHandler();
  
  /** listener with functionality to sync XML ids to unique internal id upon breaking a link segment, ensures
   * that when persisting
   * OSM network by XML id,  we do not have duplicate ids */
  private final SyncXmlIdToIdBreakEdgeSegmentHandler syncXmlIdToIdOnBreakLinkSegment =
      new SyncXmlIdToIdBreakEdgeSegmentHandler();

  /** OSM ids of the ways a lane override was applied to, see {@link #getOsmWayIdsWithLaneOverrideNotFound()} */
  private final Set<Long> osmWayIdsWithLaneOverrideApplied = new HashSet<>();

  /**
   * Collect the default speed limit for a given highway/railway/waterway tag value, where we extract the key and value
   * from the passed in tags, if available
   *
   * @param settings to use
   * @param tags     to extract way key value pair from (highway,railway keys currently supported)
   * @return speedLimit in km/h (for highway types, the outside or inside urban area depending on the setting of the
   * flag setSpeedLimitDefaultsBasedOnUrbanArea is collected)
   */
  private static Double getDefaultSpeedLimitByOsmWayType(OsmNetworkReaderSettings settings, Map<String, String> tags){
    if(tags.containsKey(OsmHighwayTags.getHighwayKeyTag())) {
      return settings.getHighwaySettings().getDefaultSpeedLimitByOsmHighwayType(
          tags.get(OsmHighwayTags.getHighwayKeyTag()));
    }else if(tags.containsKey(OsmRailwayTags.getRailwayKeyTag())){
      return settings.getRailwaySettings().getDefaultSpeedLimitByOsmRailwayType(
          tags.get(OsmRailwayTags.getRailwayKeyTag()));
    }else if(OsmWaterwayTags.isWaterBasedWay(tags)) {
      return settings.getWaterwaySettings().getDefaultSpeedLimitByOsmWaterwayType(
          tags.get(OsmWaterwayTags.getUsedKeyTag(tags)));
    }else {
      throw new PlanItRunTimeException("No default speed limit available, tags do not contain activated highway, " +
          "railway, or waterway key (tags: %s", tags);
    }
  }
  
  /**
   * Initialise the layer specific event listeners, for example for when modifications are made to the underlying
   * network and, based on user configuration, this parser must take additional action to keep the network layer
   * consistent during parsing or after
   */
  private void initialiseEventListeners() {
    networkLayer.getLayerModifier().removeAllNonInternalListeners();
    /* whenever a link(segment) is broken we ensure that its XML id is synced with the internal id to ensure it
    remains unique */
    networkLayer.getLayerModifier().addListener(syncXmlIdToIdOnBreakLink);
    networkLayer.getLayerModifier().addListener(syncXmlIdToIdOnBreakLinkSegment);
  }

  /** update the passed in existing link segment type based on proposed changes in added and/or removed modes (if any)
   * and possible changes to the default speeds based on the available tags. The updated link segment type is returned,
   * which in turn is registered properly on the network if it is indeed changed from the passed in existing one
   * 
   * @param toBeAddedModes modes to add
   * @param toBeRemovedModes modes to remove
   * @param tags to extract speed limit information from
   * @param linkSegmentType existing link segment type deemed appropriate
   * @return updated link segment type, which, if different, is not a modification of the existing one but a unique
   * copy with the required changes that is considered a modification of the original,
   * yet its own unique new type
   */
  private MacroscopicLinkSegmentType updateExistingLinkSegmentType(
      final Set<Mode> toBeAddedModes,
      final Set<Mode> toBeRemovedModes,
      Map<String, String> tags,
      MacroscopicLinkSegmentType linkSegmentType){
    
    if(toBeAddedModes.isEmpty() && toBeRemovedModes.isEmpty()) {
      return linkSegmentType;
    }

    /* when nothing remains accessible in this direction there is no access at all, which we signal with a null
     * type so that no link segment is created for the direction. This is what makes a one-way way result in a
     * single directional segment, since the reverse direction is expressed internally as excluding every mode.
     * When neither direction retains a mode the caller creates no link for the way at all, as a way no mode may
     * use is not part of the network. Returning the unmodified type here instead would invert the outcome,
     * turning the strongest possible restriction into unrestricted access */
    var remainingModes = new HashSet<>(linkSegmentType.getAllowedModes());
    remainingModes.addAll(toBeAddedModes);
    remainingModes.removeAll(toBeRemovedModes);
    if(remainingModes.isEmpty()){
      return null;
    }

    MacroscopicLinkSegmentType finalLinkSegmentType = modifiedLinkSegmentTypes.getModifiedLinkSegmentType(
            linkSegmentType, toBeAddedModes, toBeRemovedModes);
    if(finalLinkSegmentType==null) {

      /* even though the segment type is modified, the modified version does not yet exist on the PLANit network,
      so create it */
      finalLinkSegmentType = networkLayer.getLinkSegmentTypes().getFactory().createUniqueDeepCopyOf(linkSegmentType);
      networkLayer.getLinkSegmentTypes().register(finalLinkSegmentType);
      /* XML id */
      finalLinkSegmentType.setXmlId(Long.toString(finalLinkSegmentType.getId()));

      final String MODIFIED = String.format("MODIFIED[%d]:", finalLinkSegmentType.getId());
      /* External id */
      if(finalLinkSegmentType.hasExternalId()) {
        finalLinkSegmentType.setExternalId(MODIFIED + finalLinkSegmentType.getExternalId());
      }

      /* name */
      if(finalLinkSegmentType.hasName()) {
        finalLinkSegmentType.setName( MODIFIED + finalLinkSegmentType.getName());
      }

      /* update mode properties */
      if(!toBeAddedModes.isEmpty()) {
        // we only consider the defaults for type, not any overwritten link speeds in tags here, that is done on the
        // link itself
        double osmWayTypeMaxSpeed = getDefaultSpeedLimitByOsmWayType(settings, tags);
        for(var newMode: toBeAddedModes) {
          double modeMaxSpeedOnLinkType = Math.min(newMode.getMaximumSpeedKmH(),osmWayTypeMaxSpeed);
          var accessGroup = AccessGroupPropertiesFactory.create(modeMaxSpeedOnLinkType, newMode);
          var matchedGroup = linkSegmentType.findEqualAccessPropertiesForAnyMode(accessGroup);
          if(matchedGroup != null){
            finalLinkSegmentType.registerModeOnAccessGroup(newMode, accessGroup);
          }else {
            AccessGroupPropertiesFactory.createOnLinkSegmentType(finalLinkSegmentType, newMode, modeMaxSpeedOnLinkType);
          }
        }

      }
      if(!toBeRemovedModes.isEmpty()) {
        finalLinkSegmentType.removeModeAccess(toBeRemovedModes);
      }

      /* register modification */
      modifiedLinkSegmentTypes.addModifiedLinkSegmentType(
          linkSegmentType, finalLinkSegmentType, toBeAddedModes, toBeRemovedModes);
    }
    
    return finalLinkSegmentType;
  }  
  
  /** register all nodes within the provided (inclusive) range as link internal nodes for the passed in link
   * 
   * @param link to register link internal nodes for
   * @param startIndex the start index
   * @param endIndex the end index
   * @param osmWay the link corresponds to
   */
  private void registerLinkInternalOsmNodes(MacroscopicLink link, int startIndex, int endIndex, OsmWay osmWay){
    /* lay index on internal nodes of link to allow for splitting the link if needed due to intersecting internally
    with other links */
    for(int internalLocationIndex = startIndex; internalLocationIndex <= endIndex;++internalLocationIndex) {
      OsmNode osmnode = networkData.getOsmNodeData().getRegisteredOsmNode(osmWay.getNodeId(internalLocationIndex));
      if(osmnode != null) {
        layerData.registerOsmNodeAsInternalToPlanitLink(osmnode,link);
      }else {
        LOGGER.fine(String.format("OSM node %d not available although internal to parseable OSM way %d, possibly " +
            "outside bounding box",osmWay.getNodeId(internalLocationIndex), osmWay.getId()));
      }
    }   
  }   
  
  /** create and populate a link from the passed in osmWay, if none exists yet for the given two PLANit nodes. When a
   * new link is needed but internal nodes of its geometry are missing, because the meandering road falls outside the
   * parsed bounding box, null is returned and no link is created
   * 
   * @param osmWay to populate link data with
   * @param tags to populate link data with
   * @param startNodeIndex of the OSM way that will represent start node of this link
   * @param endNodeIndex of the OSM way that will represent end node of this link
   * @param allowTruncationIfGeometryIncomplete when true we try to create the link with the part of the geometry that
   *                                            is available, when false, we discard it if not complete
   * @return created or fetched link
   */
  private MacroscopicLink createAndPopulateLink(
      OsmWay osmWay,
      Map<String, String> tags,
      int startNodeIndex,
      int endNodeIndex,
      boolean allowTruncationIfGeometryIncomplete){

    if(startNodeIndex < 0 || startNodeIndex >= osmWay.getNumberOfNodes()){
      throw new PlanItRunTimeException(
              "Invalid start node index %d when extracting link from Osm way %s",startNodeIndex, osmWay.getId());
    }
    if(endNodeIndex < 0 || endNodeIndex >= osmWay.getNumberOfNodes()){
      throw new PlanItRunTimeException(
              "Invalid end node index %d when extracting link from Osm way %s",startNodeIndex, osmWay.getId());
    }

    /* collect memory model nodes */
    Pair<Node,Integer> nodeFirstResult = extractFirstNode(osmWay, startNodeIndex, allowTruncationIfGeometryIncomplete);

    Pair<Node,Integer> nodeLastResult = null;
    int foundStartNodeIndex = startNodeIndex;
    if(nodeFirstResult!= null && nodeFirstResult.first() != null) {
      foundStartNodeIndex = nodeFirstResult.second();
      nodeLastResult = extractLastNode(osmWay, foundStartNodeIndex, endNodeIndex, allowTruncationIfGeometryIncomplete);
    }

    /* entirely unavailable, ignore */
    if(nodeLastResult == null && nodeFirstResult == null) {
      networkData.registerProcessedOsmWayAsUnavailable(osmWay.getId());
      return null;
    }

    /* If truncated to a single node or not available (because fully/partially outside bounding box), it is not valid
    and mark as such */
    if(nodeLastResult == null || nodeFirstResult == null || nodeLastResult.first().idEquals(nodeFirstResult.first())) {
      LOGGER.fine(String.format("DISCARD: OSM way %d truncated to single node, unable to create PLANit link for it",
              osmWay.getId()));
      networkData.registerProcessedOsmWayAsUnavailable(osmWay.getId());
      return null;
    }

    Node nodeFirst = nodeFirstResult.first();
    Node nodeLast = nodeLastResult.first();

    /* parse geometry */
    LineString lineString = extractPartialLinkGeometry(osmWay, nodeFirstResult.second(), nodeLastResult.second());
    if(lineString == null){
      LOGGER.fine(String.format("OSM way %s internal geometry incomplete, one or more internal nodes could not be " +
              "created, likely outside bounding box",osmWay.getId()));
      return null;
    }

    MacroscopicLink link = null;
    /* OSM way can be directional, PLANit link is not, check existence */
    if(nodeFirst != null) {
      var potentialEdges = nodeFirst.getEdges(nodeLast);
      for(Edge potentialEdge : potentialEdges) {
        MacroscopicLink potentialLink = ((MacroscopicLink)potentialEdge);
        if(link != null && potentialLink.getGeometry().equals(lineString)) {
          /* matching geometry, so they are in indeed the same link*/
          link = potentialLink;
          break;
        }        
      }
    }      
               
    /* when not present and valid geometry, create new link */
    if(link == null) {

      link = PlanitOsmNetworkLayerUtils.createPopulateAndRegisterLink(
          nodeFirst,
          nodeLast,
          lineString,
          networkLayer,
          String.valueOf(osmWay.getId()),
          tags.get(OsmTags.NAME),
          geoUtils);

      /* register the links vertical layer index (used in the zoning reader for example) */
      getLayerData().setLinkVerticalLayerIndex(link, tags);

      /* lowest order roads, known only from the OSM way's tags, are handed to the traffic signal integrator */
      if(trafficSignalIntegrator != null){
        trafficSignalIntegrator.registerIfLowestOrderRoad(link, tags);
      }

      /* register original OSM tags as custom input property if indicated to be retained */
      if(settings.isRetainOsmTags()){
        link.addInputProperty(PLANIT_OSM_TAGS_INPUT_PROPERTY_KEY,OsmTagUtils.osm4jTagsToString(tags,COMMA, COLON));
      }
    }
    return link;      
  }  
  
  /** given the OSM way tags we construct or find the appropriate link segment type. If no better alternative is found,
   * the one passed in is used, which is assumed to be the default link segment type for the OSM way.
   * <b>It is not assumed that changes to mode access are ALWAYS accompanied by an access=X. However when this tag is
   * available we apply its umbrella result to either include or exclude all supported modes as a starting point</b>
   * 
   * The following access=X value tags correspond to a situation where all modes will be allowed unless specific
   * exclusions are provided:
   * 
   * access=
   *  <ul>
   *  <li>yes</li>
   *  </ul>
   *  
   *  For other access values all modes but the rail modes are assumed excluded unless specific inclusions are
   *  provided: on a railway the access tag is about people, not the trains or trams of the line.
   *  Depending on the configuration, a modified link segment type may well be created without any supported modes. It
   *  is still created, and it is left to the user to identify the absence of supported planit modes and act on it.
   *  
   * @param osmWay the tags belong to
   * @param tags of the OSM way to extract the link segment type for
   * @param linkSegmentType use thus far for this way
   * @return the link segment types for the main direction and contra-flow direction
   */  
  private MacroscopicLinkSegmentType extractDirectionalLinkSegmentTypeByOsmWay(
      OsmWay osmWay, Map<String, String> tags, MacroscopicLinkSegmentType linkSegmentType, boolean forwardDirection){

    Set<Mode> toBeAddedModes;
    Set<Mode> toBeRemovedModes;
    
    /* check if modes are overwritten by user settings directly */
    var overriddenOsmModes = settings.getOsmWayModeAccessOverride(osmWay.getId());
    if(overriddenOsmModes != null) {

      /* use OSM modes given to identify to be added and removed modes */
      var allowedPlanitModes = modeParser.getActivatedPlanitModes(overriddenOsmModes);
      /* reduce included modes to only the predefined modes supported by the layer the link segment type resides on,
      expensive, but overwrites are rare so ok */
      if(!allowedPlanitModes.isEmpty()) {
        allowedPlanitModes.retainAll(networkLayer.getSupportedModes().stream().filter(
            Mode::isPredefinedModeType).collect(Collectors.toList()));
      }

      toBeAddedModes = linkSegmentType.getDisallowedModesFrom(allowedPlanitModes);
      toBeRemovedModes = linkSegmentType.getAllowedModesNotIn(allowedPlanitModes);
      
    }else {
      /*regular approach based on available tags */
      
      /* identify explicitly excluded and included modes with anything related to mode and direction specific key
      tags <?:>mode<:?>=<?> */
      Set<Mode> excludedModes = modeParser.getExplicitlyExcludedModes(tags, forwardDirection, settings);
      Set<Mode> includedModes = modeParser.getExplicitlyIncludedModes(tags, forwardDirection, settings);

      /* access=<?> related mode access, applied in both directions: an access restriction is a property of the road
       * rather than of a direction of travel, so a private one way street is private against the flow too. Modes
       * tagged as explicitly included keep their access regardless, since explicit inclusions and exclusions take
       * precedence over the umbrella access value, and so do the rail modes, as on a railway the access value is about
       * people, see #updateNonLaneBasedAccessKeyBasedModeRestrictions */
      boolean globalAccessKey = tags.containsKey(OsmAccessTags.ACCESS);
      boolean laneAccessKey = tags.containsKey(
          OsmTagUtils.createCompositeOsmKey(OsmAccessTags.ACCESS, OsmLaneTags.LANES));
      if(globalAccessKey || laneAccessKey){
        String accessKey = laneAccessKey ?
            OsmTagUtils.createCompositeOsmKey(OsmAccessTags.ACCESS, OsmLaneTags.LANES) : OsmAccessTags.ACCESS;
        String accessValue = tags.get(accessKey);
        boolean hasPipes = (accessValue != null && accessValue.contains("|"));

        if (hasPipes) {
          modeParser.updateLaneBasedAccessKeyRestrictions(accessKey, tags, includedModes, excludedModes);
        } else {
          modeParser.updateNonLaneBasedAccessKeyBasedModeRestrictions(accessKey, tags, includedModes, excludedModes);
        }
      }
      
      /* reduce included modes to only the modes supported by the layer the link segment type resides on*/
      if(!includedModes.isEmpty()) {
        includedModes.retainAll(networkLayer.getSupportedModes());
      }
      
      /* identify differences with default link segment type in terms of mode access */
      toBeAddedModes = linkSegmentType.getDisallowedModesFrom(includedModes);
      toBeRemovedModes = linkSegmentType.getAllowedModesFrom(excludedModes);        
    }

    /* use the identified changes to the modes to update the link segment type (and register it if needed) */
    MacroscopicLinkSegmentType finalLinkSegmentType =
        updateExistingLinkSegmentType(toBeAddedModes, toBeRemovedModes, tags, linkSegmentType);
    return finalLinkSegmentType;
  }  
      
  /** extract geometry from the OSM way based on the start and end node index, only the portion of geometry in between
   * the two indices will be collected. Note that it is possible to have a smaller end node index than start node index
   * in which case, the geometry is constructed such that it overflows from the end and starting back at the beginning.
   *  
   * @param osmWay to extract geometry from
   * @param startNodeIndex of geometry
   * @param endNodeIndex of the geometry
   * @return (partial) geometry
   */
  private LineString extractPartialLinkGeometry(OsmWay osmWay, int startNodeIndex, int endNodeIndex) {
    LineString lineString = OsmWayUtils.extractLineStringNoThrow(
        osmWay, startNodeIndex, endNodeIndex, networkData.getOsmNodeData().getRegisteredOsmNodes());
    lineString = PlanitJtsUtils.createCopyWithoutAdjacentDuplicateCoordinates(lineString);
    return lineString;
  }
    
  /** Determine the speed limits in the forward and backward direction (if any).
   * 
   * @param link pertaining to the osmway tags
   * @param tags assumed to contain speed limit information
   * @return speed limtis in forward and backward direction
   */
  private Pair<Double,Double> extractDirectionalSpeedLimits(Link link, Map<String, String> tags){
    Double speedLimitForwardKmh = null;
    Double speedLimitBackwardKmh = null;
    Double nonDirectionalSpeedLimitKmh = null;
    boolean useNonDirectionalDefault = false;
    
    try {
      /* (lane specific) backward or forward speed limits */
      if(tags.containsKey(OsmSpeedTags.MAX_SPEED_BACKWARD)|| tags.containsKey(OsmSpeedTags.MAX_SPEED_BACKWARD_LANES)) {
        /* check for backward speed limit */
        if(tags.containsKey(OsmSpeedTags.MAX_SPEED_BACKWARD)) {
          speedLimitBackwardKmh =
              PlanitOsmUtils.parseMaxSpeedValueKmPerHour(tags.get(OsmSpeedTags.MAX_SPEED_BACKWARD));
        }
        /* check for backward speed limit per lane */
        if(tags.containsKey(OsmSpeedTags.MAX_SPEED_BACKWARD_LANES)) {
          double[] maxSpeedLimitLanes = PlanitOsmUtils.parseMaxSpeedValueLanesKmPerHour(
              tags.get(OsmSpeedTags.MAX_SPEED_BACKWARD_LANES));
          speedLimitBackwardKmh = ArrayUtils.getMaximum(maxSpeedLimitLanes);           
        }
      }
      if( tags.containsKey(OsmSpeedTags.MAX_SPEED_FORWARD) || tags.containsKey(OsmSpeedTags.MAX_SPEED_FORWARD_LANES)){
        /* check for forward speed limit */
        if(tags.containsKey(OsmSpeedTags.MAX_SPEED_FORWARD)) {
          speedLimitForwardKmh = PlanitOsmUtils.parseMaxSpeedValueKmPerHour(tags.get(OsmSpeedTags.MAX_SPEED_FORWARD));  
        }
        /* check for forward speed limit per lane */
        if(tags.containsKey(OsmSpeedTags.MAX_SPEED_FORWARD_LANES)) {
          double[] maxSpeedLimitLanes =
              PlanitOsmUtils.parseMaxSpeedValueLanesKmPerHour(tags.get(OsmSpeedTags.MAX_SPEED_FORWARD_LANES));
          speedLimitForwardKmh = ArrayUtils.getMaximum(maxSpeedLimitLanes);   
        }
      }
      
      /* if any of the two are not yet found, find general speed limit information not tied to direction */
      if(speedLimitBackwardKmh==null || speedLimitForwardKmh==null) {
        if(tags.containsKey(OsmSpeedTags.MAX_SPEED)) {
          /* regular speed limit for all available directions and across all modes */
          nonDirectionalSpeedLimitKmh = PlanitOsmUtils.parseMaxSpeedValueKmPerHour(tags.get(OsmSpeedTags.MAX_SPEED));
        }else if(tags.containsKey(OsmSpeedTags.MAX_SPEED_LANES)) {
          /* check for lane specific speed limit */
          double[] maxSpeedLimitLanes =
              PlanitOsmUtils.parseMaxSpeedValueLanesKmPerHour(tags.get(OsmSpeedTags.MAX_SPEED_LANES));
          /* Note: PLANit does not support lane specific speeds at the moment, maximum speed across lanes is
           * selected */
          nonDirectionalSpeedLimitKmh = ArrayUtils.getMaximum(maxSpeedLimitLanes);
        }else { 
          /* no speed limit information, revert to defaults */
          useNonDirectionalDefault = true;
        }        
      }
    }catch(PlanItException e) {
      LOGGER.warning(e.getMessage());
      // something went wrong revert to defaults
      LOGGER.info(String.format("Reverting to default speed limit for OSM way (id:%s)",link.getExternalId()));
      useNonDirectionalDefault = true;
    }
    
    if(useNonDirectionalDefault) {
      nonDirectionalSpeedLimitKmh = getDefaultSpeedLimitByOsmWayType(settings, tags);
      layerData.getProfiler().incrementMissingSpeedLimitCounter();
    }
    
    if(nonDirectionalSpeedLimitKmh!=null) {
      speedLimitForwardKmh = (speedLimitForwardKmh==null) ? nonDirectionalSpeedLimitKmh : speedLimitForwardKmh;
      speedLimitBackwardKmh = (speedLimitBackwardKmh==null) ? nonDirectionalSpeedLimitKmh : speedLimitBackwardKmh;
    }else if(speedLimitForwardKmh==null && speedLimitBackwardKmh==null) {
      throw new PlanItRunTimeException(
          String.format("no default speed limit available for OSM way %s",link.getExternalId()));
    }    
                    
    /* mode specific speed limits*/
    //TODO
    
    return Pair.of(speedLimitForwardKmh,speedLimitBackwardKmh);
  }

  /**
   * parse the number of lanes on the link in forward and backward direction (if explicitly set), when not
   * available defaults are used
   *
   * @param osmWay the source
   * @param tags containing lane information
   * @param linkSegmentTypes identified in forward and backward direction based on tags, useful to assign a
   *     minimum number of lanes in case no explicit lanes could be found by type is present
   */
  private Pair<Integer, Integer> extractDirectionalLanes(
      OsmWay osmWay,
      Map<String, String> tags,
      Pair<MacroscopicLinkSegmentType, MacroscopicLinkSegmentType> linkSegmentTypes ) {

    /* prep for waterways which rely on defaults which we construct here dependent on key and config
    * todo: for rail/highway we apply one-way check outside extraction, but not for waterway, seems inconsistent
    *  consider moving this outside extraction function
    * */
    final Function<String, Integer> defaultLanesForWaterways = (waterWayKeyTag) ->
        settings.getDefaultLanesPerDirection(waterWayKeyTag, tags);

    Pair<Integer, Integer> lanesPair = null;
    String usedOsmWayKey = null;
    try {
      var resultForUsedOsmKey =
          OsmLaneUtils.extractDirectionalLanes(osmWay, tags, defaultLanesForWaterways);
      lanesPair = resultForUsedOsmKey.second();
      usedOsmWayKey = resultForUsedOsmKey.first();

    }catch(Exception e) {
      LOGGER.warning(String.format("Something went wrong when parsing number of lanes for OSM way (id:%s), " +
          "possible tagging error, reverting to default bi-directional configuration",osmWay.getId()));
    }

    /* an override takes the place of the tags in each direction it gives, before the defaults fill what is left */
    var laneOverride = settings.getOsmWayLaneOverride(osmWay.getId());
    if(laneOverride != null) {
      osmWayIdsWithLaneOverrideApplied.add(osmWay.getId());
      var taggedForward = lanesPair == null ? null : lanesPair.first();
      var taggedBackward = lanesPair == null ? null : lanesPair.second();
      lanesPair = Pair.of(
          laneOverride.getLanesForward() != null ? laneOverride.getLanesForward() : taggedForward,
          laneOverride.getLanesBackward() != null ? laneOverride.getLanesBackward() : taggedBackward);
    }

    /* the default lanes in each direction of this way, for a highway its total split over the directions */
    var defaultLanesPerDirection = settings.getDefaultLanesPerDirection(usedOsmWayKey, tags);

    /* we assume that only when both are not set something went wrong or no information is ever available,
     * otherwise it is assumed it is a one-way link and it is properly configured */
    if(Pair.isNullOrEmpty(lanesPair)) {
      lanesPair = Pair.of(defaultLanesPerDirection, defaultLanesPerDirection);
      layerData.getProfiler().incrementMissingLaneCounter();
    }

    /* when no lanes are allocated for vehicle modes, but direction has activated modes (for example due to
     * presence of opposite lanes, or active modes -> assign 1 lane */

    // forward lane update
    if(lanesPair.first() == null && linkSegmentTypes.first()!=null) {
      lanesPair = Pair.of(defaultLanesPerDirection, lanesPair.second());
      layerData.getProfiler().incrementMissingLaneCounter();
    }
    // backward lane update
    if(lanesPair.second() == null && linkSegmentTypes.second()!=null) {
      lanesPair = Pair.of(lanesPair.first(), defaultLanesPerDirection);
      layerData.getProfiler().incrementMissingLaneCounter();
    }

    return lanesPair;
  }


  /** Extract a link segment from the way corresponding to the link and the indicated direction
   * @param link the link corresponding to this way
   * @param linkSegmentType the link segment type corresponding to this way
   * @param directionAb the direction to create the segment for
   * @param speedLimit to apply
   * @param numLanes to apply
   * @return created link segment, or null if already exists
   */  
  private MacroscopicLinkSegment createAndRegisterMacroscopicLinkSegment(
      MacroscopicLink link,
      MacroscopicLinkSegmentType linkSegmentType,
      boolean directionAb,
      Double speedLimit,
      Integer numLanes){

    var linkSegment =
        PlanitOsmNetworkLayerUtils.createPopulateAndRegisterLinkSegment(
            link, directionAb, linkSegmentType, speedLimit, numLanes, networkLayer);
    layerData.getProfiler().logLinkSegmentStatus(networkLayer.getNumberOfLinkSegments());
    return linkSegment;
  }  
  
  /** Extract one or two link segments from the way corresponding to the link
   * @param osmWay the way
   * @param tags tags that belong to the way
   * @param link the link corresponding to this way
   * @param linkSegmentTypes the link segment types for the forward and backward direction of this way  
   */
  private void extractMacroscopicLinkSegments(
      OsmWay osmWay,
      Map<String, String> tags,
      MacroscopicLink link,
      Pair<MacroscopicLinkSegmentType,MacroscopicLinkSegmentType> linkSegmentTypes){
                
    /* match A->B of PLANit link to geometric forward/backward direction of OSM paradigm */
    boolean directionAbIsForward = link.isGeometryInAbDirection();
    if(!directionAbIsForward) {
      LOGGER.warning("DirectionAB is not forward in geometry SHOULD NOT HAPPEN!");
    }
    
    /* speed limits in forward and backward direction based on tags and defaults if missing*/
    Pair<Double,Double> speedLimits = extractDirectionalSpeedLimits(link, tags);
    /* lanes in forward and backward direction based on tags and defaults if missing */
    Pair<Integer,Integer> lanes = extractDirectionalLanes(osmWay, tags, linkSegmentTypes);
    
    /* create link segment A->B when eligible */
    MacroscopicLinkSegmentType linkSegmentTypeAb =
        directionAbIsForward ? linkSegmentTypes.first() : linkSegmentTypes.second();
    if(linkSegmentTypeAb!=null) {
      Double speedLimit = directionAbIsForward ? speedLimits.first() : speedLimits.second();
      var numLanes = directionAbIsForward ? lanes.first() : lanes.second();
      createAndRegisterMacroscopicLinkSegment(link, linkSegmentTypeAb, true /* A->B */, speedLimit, numLanes);
    }
    /* create link segment B->A when eligible */
    MacroscopicLinkSegmentType linkSegmentTypeBa =
        directionAbIsForward ? linkSegmentTypes.second() : linkSegmentTypes.first();
    if(linkSegmentTypeBa!=null) {
      Double speedLimit = directionAbIsForward ? speedLimits.second() : speedLimits.first();
      var numLanes = directionAbIsForward ? lanes.second() : lanes.first();
      createAndRegisterMacroscopicLinkSegment(link, linkSegmentTypeBa, false /* B->A */, speedLimit, numLanes);
    }                 
    
  }   
 
  /** Extract the first available node from the osm way based on the provided start node index
   * 
   * @param osmWay to use
   * @param startNodeIndex to use
   * @param changeStartNodeIndexIfNotPresent when true it replaces the startNodeIndex to first available node
   *     index that we can find if startNodeIndex is not available, if false not
   * @return extracted node (first node to use for OSM way), and start nod index used. Null if not even a first
   *     node could be extracted, this only happens when no references osm node is available
   * likely due to user specifying an internal bounding box outside of which this osm way resides
   */
  private Pair<Node,Integer> extractFirstNode(
          OsmWay osmWay, Integer startNodeIndex, boolean changeStartNodeIndexIfNotPresent){
    Node nodeFirst = extractNode(osmWay.getNodeId(startNodeIndex));
    if(nodeFirst==null && changeStartNodeIndexIfNotPresent) {
      startNodeIndex = OsmWayUtils.findFirstAvailableOsmNodeIndexAfter(
              startNodeIndex, osmWay, networkData.getOsmNodeData().getRegisteredOsmNodes());
      if(startNodeIndex!=null) {
        nodeFirst = extractNode(osmWay.getNodeId(startNodeIndex));
        if(nodeFirst!= null) {
          LOGGER.fine(String.format("SALVAGED: OSM way %s geometry incomplete, truncated at OSM (start) node %s",
                  osmWay.getId(), nodeFirst.getExternalId()));
        }
      }else {
        /* ignore, OSM way likely completely outside what is available/eligible  and therefore this is most likely
         * intended behaviour */
        return null;
      }
    }
    return Pair.of(nodeFirst,startNodeIndex);
  }

  /** Extract the last node of the osm way based on the provided end node index
   * 
   * @param osmWay to parse
   * @param startNodeIndex used for the preceding node, if not relevant just provide 0 
   * @param endNodeIndex to use for last node
   * @param changeEndNodeIndexIfNotPresent when true it replaces the endNodeIndex to first available node index
   *     that we can find if endNodeIndex is not available, if false not
   * @return extracted node and end node index used. Null if no node could be extracted, this only happens when
   *     no references osm node is available
   * likely due to user specifying an internal bounding box outside of which this osm way resides
   */
  private  Pair<Node,Integer> extractLastNode(
          OsmWay osmWay, final Integer startNodeIndex, Integer endNodeIndex, boolean changeEndNodeIndexIfNotPresent){
    Node nodeLast = extractNode(osmWay.getNodeId(endNodeIndex));        
    if(nodeLast==null && changeEndNodeIndexIfNotPresent) {
      endNodeIndex = OsmWayUtils.findLastAvailableOsmNodeIndexAfter(
              startNodeIndex, osmWay, networkData.getOsmNodeData().getRegisteredOsmNodes());
      if(endNodeIndex != null) {
        nodeLast = extractNode(osmWay.getNodeId(endNodeIndex));
        if(nodeLast!= null) {
          LOGGER.fine(String.format("SALVAGED: OSM way %s geometry incomplete, truncated at OSM (end) node %s",
                  osmWay.getId(), nodeLast.getExternalId()));
        }
      }else {
        /* ignore, OSM way likely completely outside what is available/eligible  and therefore this is most likely
         * intended behaviour */
        return null;
      }
    }
    return Pair.of(nodeLast,endNodeIndex);
  }

  /**
   * Extract a PLANit node from the osmNode information if available
   * 
   * @param osmNodeId to convert
   * @return created or retrieved node, null if not able to create node
   */
  private Node extractNode(final long osmNodeId){    
    
    /* osm node */
    OsmNode osmNode = networkData.getOsmNodeData().getRegisteredOsmNode(osmNodeId);
    if(osmNode == null) {
      return null;
    }

    return PlanitOsmNetworkLayerUtils.getOrCreatePopulateAndRegisterNode(
        osmNode, networkLayer, layerData, settings.isRetainOsmTags());
  }
  
  
  /** extract a link from the way
   * @param osmWay the way to process
   * @param tags tags that belong to the way
   * @param endNodeIndex for this link compared to the full OSM way
   * @param startNodeIndex for this link compared to the full OSM way
   * @param allowTruncationIfGeometryIncomplete when true we try to create the link with the part of the geometry
   *     that is available, when false, we discard it if not complete
   * @return the link corresponding to this way
   */
  private MacroscopicLink extractLink(
          OsmWay osmWay,
          Map<String, String> tags,
          Integer startNodeIndex,
          Integer endNodeIndex,
          boolean allowTruncationIfGeometryIncomplete){

    /* create the link */
    MacroscopicLink link = createAndPopulateLink(
            osmWay, tags, startNodeIndex, endNodeIndex, allowTruncationIfGeometryIncomplete);
    if(link != null) {

      /* if geometry might be truncated, update the actual used start and end indices used if needed to correctly
       * register remaining internal nodes */
      if(allowTruncationIfGeometryIncomplete) {
        startNodeIndex = OsmWayUtils.getOsmWayNodeIndexByLocation(osmWay, link.getNodeA().getPosition(), networkData);
        endNodeIndex = OsmWayUtils.getOsmWayNodeIndexByLocation(osmWay, link.getNodeB().getPosition(), networkData);
        if(startNodeIndex == null){
          throw new PlanItRunTimeException(
              "Start node index for OSM way (%d) could not be determined, ignore", osmWay.getId());
        }
        if(endNodeIndex == null){
          throw new PlanItRunTimeException(
              "End node index for OSM way (%d) could not be determined, ignore", osmWay.getId());
        }
      }

      /* register internal nodes for breaking links later on during parsing */
      registerLinkInternalOsmNodes(link,startNodeIndex+1,endNodeIndex-1, osmWay);
      layerData.registerPlanitLinkByOsmWayId(link, osmWay.getId());

      layerData.getProfiler().logLinkStatus(networkLayer.getNumberOfLinks());
    }
    return link;
  }  
  
  /** given the OSM way tags and settings we construct or find the appropriate link segment types for both directions.
   * If no better alternative is found, the one passed in is used, which is assumed to be the default link segment type
   * for the OSM way.
   * <b>It is not assumed that changes to mode access are ALWAYS accompanied by an access=X. However when this tag
   * is available we apply its umbrella result to either include or exclude all supported modes as a starting point</b>
   *  
   * @param osmWay the tags belong to
   * @param tags of the OSM way to extract the link segment type for
   * @param linkSegmentType use thus far for this way
   * @return the link segment types for the forward direction and backward direction as per OSM specification of
   * forward and backward. When no allowed modes exist in a direction the link segment type is set to null
   */
  public Pair<MacroscopicLinkSegmentType, MacroscopicLinkSegmentType>
  findOrConstructAlternativeLinkSegmentTypeBasedOnOsmWay(
      final OsmWay osmWay, final Map<String, String> tags, final MacroscopicLinkSegmentType linkSegmentType){
    
    /* collect the link segment types for the two possible directions (forward, i.e., in direction of the geometry,
    and backward, i.e., the opposite of the geometry)*/
    boolean forwardDirection = true;
    var  forwardDirectionLinkSegmentType =
        extractDirectionalLinkSegmentTypeByOsmWay(osmWay, tags, linkSegmentType, forwardDirection);
    var  backwardDirectionLinkSegmentType =
        extractDirectionalLinkSegmentTypeByOsmWay(osmWay, tags, linkSegmentType, !forwardDirection);

    /* water bound infrastructure is bidirectional: a waterway is traversable either way and OSM directional tagging on
     * it expresses a preferred direction rather than a restriction on the water itself. Hence when exactly one
     * direction retains access and that access is exclusively of the water track type, the other direction adopts the
     * same type. A railway tagged oneway is travelled one way only, as OSM intends: a track used both ways in turn is
     * tagged oneway=alternating, or carries no oneway tag, and is read as two-way. Train and metro track is read as
     * two-way regardless when the user chooses to ignore oneway on it */
    if((forwardDirectionLinkSegmentType == null) != (backwardDirectionLinkSegmentType == null)) {
      var accessibleDirectionType = forwardDirectionLinkSegmentType != null ?
          forwardDirectionLinkSegmentType : backwardDirectionLinkSegmentType;
      boolean oneWayIgnoredOnTrainOrMetroTrack = settings.getRailwaySettings().isIgnoreOneWayOnTrainAndMetroTracks() &&
          MacroscopicLinkSegmentUtils.isExclusivelyOfModeMatching(
              accessibleDirectionType, mode -> mode.isRailMode() && !mode.isTramOrLightRailMode());
      if(MacroscopicLinkSegmentUtils.isExclusivelyOfTrackType(accessibleDirectionType, TrackModeType.WATER) ||
          oneWayIgnoredOnTrainOrMetroTrack) {
        forwardDirectionLinkSegmentType = accessibleDirectionType;
        backwardDirectionLinkSegmentType = accessibleDirectionType;
      }
    }

    return Pair.of(forwardDirectionLinkSegmentType, backwardDirectionLinkSegmentType);
  }    
  
  /** Constructor
   * 
   * @param networkLayer to use
   * @param networkData to use
   * @param settings used for this parser
   * @param geoUtils geometric utility class instance based on network wide crs
   */
  public OsmNetworkLayerParser(
      MacroscopicNetworkLayer networkLayer,
      OsmNetworkReaderData networkData,
      OsmNetworkReaderSettings settings,
      PlanitJtsCrsUtils geoUtils) {
    this.networkLayer = networkLayer;           
    this.networkData = networkData;
    this.geoUtils = geoUtils;
    this.settings = settings;
    
    this.layerData = new OsmNetworkReaderLayerData();    
    this.modeParser = new OsmNetworkLayerModeConversion(settings, networkLayer);
    if(settings.isIntersectionParserActive()) {
      this.trafficSignalIntegrator =
          new OsmTrafficSignalIntegrator(networkLayer, layerData, networkData, settings, geoUtils);
    }
    
    initialiseEventListeners();        
  }


  /**
   * extract OSM way's PLANit infrastructure for the indicated part of the way. When it is marked as a (partial)
   * section of a circular way, only the presumed one way direction is allowed when creating directional link segments.
   * The result is a newly registered link, its nodes, and link segment(s) on the network layer. The parser will try to
   * infer missing/default data by using defaults set by the user. The link segment types passed in are based on the
   * osmWay data, and are assumed to be provided by the PlanitOsmHandler when it identifies the correct layer (this
   * layer)
   * 
   * @param osmWay to parse
   * @param tags related to the OSM way
   * @param startNodeIndex to start parsing nodes from
   * @param endNodeIndex to stop parsing nodes 
   * @param isPartOfCircularWay flag
   * @param linkSegmentTypes to use
   * @return created link (if any), if no link could be created null is returned
   */    
  public MacroscopicLink extractPartialOsmWay(
      OsmWay osmWay,
      Map<String, String> tags,
      int startNodeIndex,
      int endNodeIndex,
      boolean isPartOfCircularWay,
      Pair<MacroscopicLinkSegmentType, MacroscopicLinkSegmentType> linkSegmentTypes) {

    MacroscopicLink link  = null;
    if(linkSegmentTypes!=null && linkSegmentTypes.anyIsNotNull() ) {

      if(isPartOfCircularWay && (
          OsmTagUtils.keyMatchesAnyValueTag(tags, OsmJunctionTags.JUNCTION, OsmJunctionTags.ROUNDABOUT) ||
              (OsmWayUtils.isOneWay(tags) && !OsmWayUtils.isReversedOneWay(tags)))) {

        /* when circular and one-way, i.e. tagged as roundabout or explicitly so, we only accept one direction
        as accessible regardless of what has been identified so far. Not for oneway=-1: travelled against its
        geometry, its direction already follows from the mode access of each direction;
         * clockwise equates to forward direction while anti-clockwise equates to backward direction
         * TODO: ideally we do better and allow for active modes/access modifiers to overrule --> this should
            therefore eventually be dealt with directly when we extract the link segment types instead */
        if (OsmWayUtils.isCircularWayDefaultDirectionClockwise(settings.getCountryName())) {
          linkSegmentTypes = Pair.of(linkSegmentTypes.first(), null);
        } else {
          linkSegmentTypes = Pair.of(null, linkSegmentTypes.second());
        }
      }

      /* the circular direction enforcement above can discard the only direction that retained any mode access, in
       * which case nothing accessible remains and no link should be created for this section at all. Hence this is
       * verified after applying it rather than before */
      if(linkSegmentTypes.anyIsNotNull()) {

        /* a link only consists of start and end node, no direction and has no model information, we allow
        truncation near bounding box but only if it is not a circular way */
        boolean allowGeometryTruncation = !isPartOfCircularWay;
        link = extractLink(osmWay, tags, startNodeIndex, endNodeIndex, allowGeometryTruncation);
        if(link != null) {
          /* a macroscopic link segment is directional and can have a shape, it also has model information */
          extractMacroscopicLinkSegments(osmWay, tags, link, linkSegmentTypes);
        }
      }
    }
    return link;
  }
    
  /**
   * whenever an internal node is used by more than one link, OR a node is an extreme node on an existing link but
   * also an internal node on another link, we break the links where this node is internal. In the end, all nodes used
   * by more than one link are extreme nodes, i.e., start/end nodes.
   * <p>
   * Osm ways with multiple planit links can cause problems, because the handler only registers the nodes internal to
   * the original way to link mapping. Breaking a link adjusts the original link and creates an additional one, so the
   * original mapping between internal nodes and PLANit link may become incorrect. The osmWaysWithMultiplePlanitLinks
   * map tracks these changes, so we can always identify which of multiple PLANit links an internal node is on.
   * </p>
   */
  protected void breakLinksWithInternalConnections() {
    LOGGER.info("Breaking OSM ways with internal connections into multiple links ...");

    long nodeIndex = -1;
    long originalNumberOfNodes = networkLayer.getNumberOfNodes();

    HashSet<Long> processedOsmNodeIds = new HashSet<>();
    while(++nodeIndex<originalNumberOfNodes) {
      Node node = networkLayer.getNodes().get(nodeIndex);

      // 1. break links when a link's internal node is another existing link's extreme node
      boolean linksBroken = PlanitNetworkLayerModifierUtils.breakLinksWithInternalNode(
          networkLayer, layerData, node, geoUtils.getCoordinateReferenceSystem());
      if(linksBroken) {
        processedOsmNodeIds.add(PlanitOsmUtils.parseOsmId(node));
      }
    }

    //2. break links where an internal node of multiple links is shared, but it is never an extreme node of a link.
    // do it sorted for reproducibility of ids
    Set<OsmNode> osmNodesInternalToPlanitLinks =
        this.layerData.getRegisteredOsmNodesInternalToAnyPlanitLink(2 /* minimum 2 links node is internal to */);
    osmNodesInternalToPlanitLinks.stream().sorted(Comparator.comparing(OsmNode::getId)).forEach(osmNode -> {
      if(!processedOsmNodeIds.contains(osmNode.getId())) {
        /* node does not yet exist in PLANit network because it was internal node so far, so create it first */
        Node planitIntersectionNode = extractNode(osmNode.getId());
        if(planitIntersectionNode == null) {
          LOGGER.severe(String.format("OSM node %d internal to one or more OSM ways could not be extracted " +
              "as PLANit node when breaking links at its location, this should not happen", osmNode.getId()));
        }
        PlanitNetworkLayerModifierUtils.breakLinksWithInternalNode(
            networkLayer, layerData, planitIntersectionNode, geoUtils.getCoordinateReferenceSystem());
      }
    });

    LOGGER.info(String.format("Broke %d OSM ways into multiple links...DONE",
        getLayerData().getNumberOfOsmWaysWithMultiplePlanitLinks()));
  }
  
  /**
   * log profile information gathered during parsing (so far)
   */
  public void logOsmProfileInformation() {
    this.layerData.getProfiler().logOsmProfileInformation(networkLayer);
  }

  /**
   * log profile information gathered during parsing (so far)
   */
  public void logPlanitStatsInformation() {
    this.layerData.getProfiler().logPlanitStats(networkLayer);
  }

  /**
   * reset the contents, mainly to free up unused resources 
   */
  public void reset() {
    layerData.reset();
    modifiedLinkSegmentTypes.reset();
    osmWayIdsWithLaneOverrideApplied.clear();
    if(trafficSignalIntegrator != null) {
      trafficSignalIntegrator.reset();
    }
    initialiseEventListeners();
  }
    

  /**
   * complete the parsing, invoked from parent handler complete method
   * 
   */
  public void complete() {

    /* osm parsing stats */
    logOsmProfileInformation();

    /* break links */
    breakLinksWithInternalConnections();

    /* intersections from traffic signals, now that every junction node exists */
    if(settings.isIntersectionParserActive()) {
      trafficSignalIntegrator.execute();
    }

    /* useful for debugging */
    networkLayer.validate();

    /* stats*/
    logPlanitStatsInformation();

  }

  /** collect the gathered data pertaining to Osm to Planit entity mapping that might be relevant to other parts
   * of the reader
   * 
   * @return layer data
   */
  public OsmNetworkReaderLayerData getLayerData() {
    return this.layerData;
  }

  /**
   * Collect the integrator of traffic signals run on the layer, holding what became of each signal
   *
   * @return integrator, null when intersections are not parsed
   */
  public OsmTrafficSignalIntegrator getTrafficSignalIntegrator() {
    return trafficSignalIntegrator;
  }

  /**
   * Collect the conversion of OSM modes to the PLANit modes of the layer
   *
   * @return mode conversion of the layer
   */
  public OsmNetworkLayerModeConversion getModeConversion() {
    return modeParser;
  }

  /**
   * Get the OSM way ids with a lane override in the settings that this layer did not turn into links, see
   * {@link OsmNetworkReaderSettings#getOsmWayLaneOverrides()}. A layer parses only the ways of its own modes, so a way
   * of one layer is not found in the others
   *
   * @return the way ids in increasing order, empty when none
   */
  public List<String> getOsmWayIdsWithLaneOverrideNotFound() {
    return settings.getOsmWayLaneOverrides().keySet().stream()
        .filter(osmWayId -> !osmWayIdsWithLaneOverrideApplied.contains(osmWayId)).map(String::valueOf)
        .collect(Collectors.toList());
  }

}
