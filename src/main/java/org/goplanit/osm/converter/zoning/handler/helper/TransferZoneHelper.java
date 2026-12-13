package org.goplanit.osm.converter.zoning.handler.helper;

import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import org.goplanit.converter.zoning.ZoningConverterUtils;
import org.goplanit.osm.converter.network.data.OsmNetworkReaderLayerData;
import org.goplanit.osm.converter.network.data.OsmNetworkToZoningReaderData;
import org.goplanit.osm.converter.zoning.OsmPublicTransportReaderSettings;
import org.goplanit.osm.converter.zoning.OsmZoningReaderData;
import org.goplanit.osm.converter.zoning.handler.OsmZoningHandlerProfiler;
import org.goplanit.osm.tags.OsmPtv1Tags;
import org.goplanit.osm.tags.OsmTags;
import org.goplanit.osm.util.*;
import org.goplanit.utils.exceptions.PlanItRunTimeException;
import org.goplanit.utils.id.ExternalIdAble;
import org.goplanit.utils.locale.DrivingDirectionDefaultByCountry;
import org.goplanit.utils.misc.CollectionUtils;
import org.goplanit.utils.misc.Pair;
import org.goplanit.utils.mode.Mode;
import org.goplanit.utils.mode.PredefinedModeType;
import org.goplanit.utils.network.layer.MacroscopicNetworkLayer;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLink;
import org.goplanit.utils.network.layer.physical.Node;
import org.goplanit.utils.zoning.TransferZone;
import org.goplanit.utils.zoning.TransferZoneGroup;
import org.goplanit.utils.zoning.TransferZoneType;
import org.goplanit.utils.zoning.connectoid.ZoneConnectoidType;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Point;

import de.topobyte.osm4j.core.model.iface.EntityType;
import de.topobyte.osm4j.core.model.iface.OsmEntity;
import de.topobyte.osm4j.core.model.iface.OsmNode;
import de.topobyte.osm4j.core.model.iface.OsmWay;

/**
 * Class to provide functionality for parsing transfer zones from OSM entities
 * 
 * @author markr
 *
 */
public class TransferZoneHelper extends OsmZoningHelperBase {
  
  /** logger to use */ 
  private static final Logger LOGGER = Logger.getLogger(TransferZoneHelper.class.getCanonicalName());


  /** profiler to collect stats for */
  private final OsmZoningHandlerProfiler profiler;
  
  /** parser functionality regarding the extraction of pt modes zones from OSM entities */  
  private final OsmPublicTransportModeConversion publicTransportModeParser;
  
  /** parser functionality regarding the creation of PLANit connectoids from OSM entities */
  private final OsmTransferConnectoidHelper connectoidHelper;

    
  /** Find links that can access the stop_location by the given mode. if location is on extreme node, we provide
   * all links attached, otherwise only the
   * link on which the location resides
   * 
   * @param location stop_location
   * @param accessMode for stop_location (not used for filtering accessibility, only for lyaer identification)
   * @return links that can access the stop location.
   */
  private Collection<MacroscopicLink> getLinksWithAccessToLocationForMode(Point location, Mode accessMode) {
    /* If stop_location is situated on a one way road, or only has one way roads as incoming and outgoing roads,
    we identify if the eligible link segments
     * lie on the wrong side of the road, i.e., would require passengers to cross the road to get to the
     stop position */
    var referenceNetwork = getZoningReaderData().getPlanitConverterData().getReferenceNetwork();
    MacroscopicNetworkLayer networkLayer = referenceNetwork.getLayerByMode(accessMode);
    OsmNetworkReaderLayerData layerData = getNetworkToZoningData().getNetworkLayerData(networkLayer);
    OsmNode osmNode =  layerData.getOsmNodeByLocation(location);
    
    /* links that can reach stop_location */
    Collection<MacroscopicLink> planitLinksToCheck = null;
    Node planitNode = getNetworkToZoningData().getNetworkLayerData(networkLayer).getPlanitNodeByLocation(location);
    if(planitNode != null) {        
      /* not internal to planit link, so regular match to planit node --> consider all incoming link segments as
      potentially usable  */
      planitLinksToCheck = planitNode.getLinks();
    }else {      
      /* not an extreme node, must be a node internal to a link up until now --> consider only link in question
      the location resides on */
      planitLinksToCheck = getNetworkToZoningData().getNetworkLayerData(networkLayer).
              findPlanitLinksWithInternalLocation(location);
      if(planitLinksToCheck!=null){
        if(planitLinksToCheck.size()>1) {
          throw new PlanItRunTimeException("Location is internal to multiple planit links, should not happen %s",
                  osmNode!=null ? "osm node "+osmNode.getId() : "");
        }                             
      }
    }
    return planitLinksToCheck;
  }

  /** Verify if the provided transfer zone supports more than a single stop_position. Transfer zones next to the road
   * do, but point based transfer zones on the road do not: they are a stop_position, so they only support that
   * stop_position.
   * 
   * @param transferZone to verify if supports multiple stop positions
   * @return true when supporting it, false otherwise
   */
  private boolean supportsMultipleStopPositions(TransferZone transferZone) {
    EntityType osmEntityType = PlanitTransferZoneUtils.transferZoneGeometryToOsmEntityType(transferZone.getGeometry());
    if(osmEntityType.equals(EntityType.Node) && hasNetworkLayersWithActiveOsmNode(
            PlanitOsmUtils.parseOsmId(transferZone))) {
        return false;
    }
    return true;    
  }  

  /** create a new but unpopulated transfer zone
   * 
   * @param transferZoneType of the zone
   * @return created transfer zone
   */
  private TransferZone createEmptyTransferZone(TransferZoneType transferZoneType) {
    var referenceZoning = getZoningReaderData().getPlanitConverterData().getReferenceZoning();
    TransferZone transferZone = referenceZoning.getTransferZones().getFactory().createNew(
            transferZoneType, true);
    profiler.logTransferZoneStatus(referenceZoning.getTransferZones().size());
    return transferZone;
  }

  /** create a transfer zone based on the passed in osm entity, tags for feature extraction and access. Its reference
   * tags are parsed too. Currently we look for keys:
   * <ul>
   * <li>ref</li>
   * <li>loc_ref</li>
   * <li>local_ref</li>
   * </ul>
   *  to parse the reference for a transfer zone. If other keys are used, we are not (yet) able to pick them up.
   * 
   * @param osmEntity entity that is to be converted into a transfer zone
   * @param tags tags to extract features from
   * @param transferZoneType the type of the transfer zone 
   * @return transfer zone created
   */
  private TransferZone createAndPopulateTransferZone(
          OsmEntity osmEntity, Map<String, String> tags, TransferZoneType transferZoneType){
    TransferZone transferZone = null;

    var osmNodeData = getZoningReaderData().getOsmConverterData().getOsmNodeData();

    /* Verify if there are nodes missing before extracting geometry, if so and we are near bounding box log this
    information to user, but avoid logging the regular feedback when nodes are missing, because it lacks context
    regarding being close to bounding box and would confuse the user */
    Level geometryExtractionLogLevel = LOGGER.getLevel();
    boolean isOsmWay = Osm4JUtils.getEntityType(osmEntity).equals(EntityType.Way);
    if(isOsmWay && !OsmWayUtils.isAllOsmWayNodesAvailable((OsmWay)osmEntity,osmNodeData.getRegisteredOsmNodes())){
      Integer availableOsmNodeIndex = OsmWayUtils.findFirstAvailableOsmNodeIndexAfter(
              0,  (OsmWay) osmEntity, osmNodeData.getRegisteredOsmNodes());
      if(availableOsmNodeIndex!=null) {
          LOGGER.warning(String.format("OSM waiting area way (%d) geometry incomplete, network bounding box cut-off, " +
              "truncated to available nodes",osmEntity.getId()));
          geometryExtractionLogLevel = Level.OFF;
      }/*else {
        not a single node present, this implies entire transfer zone is outside accepted bounding area, something
        which we could not verify until now in this case, we do not report back to user as this is most likely
         intended behaviour since bounding box was set by user explicitly
      }*/
    }
    
    /* geometry, either centroid location or polygon circumference */
    Geometry theGeometry = PlanitOsmUtils.extractGeometry(
            osmEntity, osmNodeData.getRegisteredOsmNodes(), geometryExtractionLogLevel);
    if(theGeometry != null && !theGeometry.isEmpty()) {
    
      /* create */
      transferZone = createEmptyTransferZone(transferZoneType);
      transferZone.setGeometry(theGeometry); 
      if(theGeometry instanceof Point) {
        transferZone.getCentroid().setPosition((Point) theGeometry);
      }
      
      /* XML id = internal id*/
      transferZone.setXmlId(String.valueOf(transferZone.getId()));
      /* external id  = OSM node id*/
      transferZone.setExternalId(Long.toString(osmEntity.getId()));
      
      /* name */
      if(tags.containsKey(OsmTags.NAME)) {
        transferZone.setName(tags.get(OsmTags.NAME));
      }

      /* ref (to allow other entities to refer to this transfer zone locally) */
      var refValues = OsmTagUtils.getValuesForSupportedRefKeys(tags);
      if(refValues!= null) {
        transferZone.addTransferZonePlatformNames(refValues);
      }

    }else {
      LOGGER.warning(String.format(
          "Transfer zone not created, geometry incomplete (polygon, line string) for OSM way %s, " +
                  "possibly nodes outside bounding box, or invalid OSM entity",osmEntity.getId()));
    }
        
    return transferZone;
  }

  /** create a new transfer zone and register it, do not yet create connectoids for it. This is postponed
   * because likely at this point in time
   * it is not possible to best determine where they should reside
   * 
   * @param osmEntity to extract transfer zone for
   * @param tags to use
   * @param transferZoneType to apply
   * @return transfer zone created, null if something happened making it impossible to create the zone
   */
  private TransferZone createAndRegisterTransferZoneWithoutConnectoids(
      OsmEntity osmEntity, Map<String, String> tags, TransferZoneType transferZoneType){

    TransferZone transferZone = createAndPopulateTransferZone(osmEntity, tags, transferZoneType);
    if(transferZone != null) {
      var referenceZoning = getZoningReaderData().getPlanitConverterData().getReferenceZoning();
      /* register on PLANit zoning */
      referenceZoning.getTransferZones().register(transferZone);

      /* OSM waiting areas may have an explicit layer which can be used to identify which rail/road infrastructure
       * is at the same level, Therefore, we register it here, for when mapping to connectoids later on */
      getZoningReaderData().getPlanitConverterData().registerTransferZoneOsmVerticalLayerIndex(
          transferZone, osmEntity, tags);

      /* ...and register locally */
      getZoningReaderData().getPlanitConverterData().addTransferZoneByOsmId(
          Osm4JUtils.getEntityType(osmEntity), osmEntity.getId(), transferZone);

    }
    return transferZone;
  }
  
  /** create a subset of the passed in transfer zones, without those certainly on the wrong side of the road
   * infrastructure. This is checked when the stop_location is on a one-way link: then, given the driving direction of
   * the country, we can be sure whether a transfer zone is on the near or far side of the road, i.e., whether people
   * have to cross the road to get to the stop position. If so, it is not eligible and removed, otherwise it is kept.
   * 
   * @param osmNode representing the stop location
   * @param transferZones to create subset for
   * @param osmModes eligible for the stop
   * @param suppressLogging when true suppress logging, false otherwise
   * @return subset of transfer zones
   */
  private Collection<TransferZone> removeTransferZonesOnWrongSideOfRoadOfStopLocation(
      OsmNode osmNode,
          Collection<TransferZone> transferZones,
          Collection<String> osmModes,
          boolean suppressLogging) {
    Collection<TransferZone> matchedTransferZones = new HashSet<>(transferZones);
    boolean isLeftHandDrive = DrivingDirectionDefaultByCountry.isLeftHandDrive(getZoningReaderData().getCountryName());
    
    /* If stop_location is situated on a one way road, or only has one way roads as incoming and outgoing roads,
    we exclude the matches that lie on the wrong side of the road, i.e.,
     * would require passengers to cross the road to get to the stop position */
    osmModes = OsmModeUtils.extractPublicTransportModesFrom(osmModes);
    for(String osmMode : osmModes) {
      Mode accessMode = this.publicTransportModeParser.getActivatedPlanitMode(osmMode);
      if(accessMode==null) {
        continue;
      }
            
      /* remove all link's that are not reachable without experiencing cross-traffic */
      for(TransferZone transferZone : transferZones) { 
        if(isTransferZoneOnWrongSideOfRoadOfStopLocation(
                OsmNodeUtils.createPoint(osmNode),transferZone, isLeftHandDrive, accessMode)) {
          if(!suppressLogging) LOGGER.fine(String.format(
              "DISCARD: Platform/pole %s matched on name to stop_position %d, but discarded based on placement " +
                      "on the wrong side of the road",transferZone.getExternalId(), osmNode.getId()));
          matchedTransferZones.remove(transferZone);
        }
      }
    }
    
    return matchedTransferZones;
  }

  /** Verify, from the stop_position location, assumed to be on earlier parsed road infrastructure, if the transfer zone
   * is on an eligible side of the road, meaning the closest driving direction of the nearby road is the logical one,
   * i.e., when the transfer zone is on the left the closest driving direction should be left hand drive and vice versa.
   * 
   * @param location representation stop_location
   * @param transferZone representing waiting area
   * @param isLeftHandDrive is driving direction left hand drive
   * @param accessMode to verify
   * @return true when not on the wrong side, false otherwise
   */
  private boolean isTransferZoneOnWrongSideOfRoadOfStopLocation(
          Point location, TransferZone transferZone, boolean isLeftHandDrive, Mode accessMode) {
    
    /* first collect links that can access the connectoid location */
    Collection<MacroscopicLink> planitLinksToCheck = getLinksWithAccessToLocationForMode(location, accessMode);
        
    /* remove all link's that are not reachable without experiencing cross-traffic from the perspective of
    the transfer zone*/
    if(planitLinksToCheck!=null){
      var accessibleLinks = ZoningConverterUtils.excludeLinksOnWrongSideOf(
              transferZone.getGeometry(),
              planitLinksToCheck,
              isLeftHandDrive,
              Collections.singleton(accessMode),
              getGeoUtils());
      if(accessibleLinks==null || accessibleLinks.isEmpty()) {
        /* all links experience cross-traffic, so not reachable */
        return true;
      }
    }
    
    /* reachable, not on wrong side */
    return false;    
    
  }

  /** Find out if transfer zone is mode compatible with the passed in reference OSM modes, meaning at least one
   * overlapping mode is mapped to a PLANit mode. If the zone has no known modes, it is by definition not mode
   * compatible. Allowing pseudo compatibility relaxes this, so any rail/road/water mode matches any other
   * rail/road/water mode. That is useful to filter out definite non-matches without super strict matching.
   *  
   * @param transferZone to verify
   * @param referenceOsmModes to match against
   * @param allowPseudoMatches when true, we consider all road modes compatible, i.e., bus is compatible with car,
   *                           train is compatible with tram, etc., when false only exact matches are accepted
   * @param allowModelessTransferZoneMatches, when true transfer zones that do not have any known mode are also
   *                                          considered.
   * @return matched transfer zones
   */   
  private boolean isTransferZoneModeCompatible(
      TransferZone transferZone,
      Collection<String> referenceOsmModes,
      boolean allowPseudoMatches,
      boolean allowModelessTransferZoneMatches) {

    Collection<String> transferZoneSupportedModes =
        PlanitTransferZoneUtils.getRegisteredOsmModesForTransferZone(transferZone);
    if(transferZoneSupportedModes==null) {       
      /* zone has no known modes, not a trustworthy match unless this is deemed acceptable as a last ditch effort */
      return allowModelessTransferZoneMatches;
    } 
    
    /* check mode compatibility on extracted transfer zone supported modes*/
    return publicTransportModeParser.isModeCompatible(
        transferZoneSupportedModes, referenceOsmModes, allowPseudoMatches);
  }

  /**Attempt to find the transfer zones by the use of the passed in tags containing references via key tag:
   * 
   * <ul>
   * <li>ref</li>
   * <li>loc_ref</li>
   * <li>local_ref</li>
   * </ul>
   * <p>
   * When several zones have the exact same reference, the closest one is selected. When zones are found with unique
   * references (the reference value holds several references, e.g. 1;2), all are kept, since each one is the closest
   * for its reference
   * <p>
   * The zone should also be mode compatible with the referenceOsmModes, meaning their modes overlap directly. If not,
   * we allow for likely tagging errors: a train platform created for a tram, for example, is allowed, as this often
   * happens, both are rail, and with a matching reference it is likely still correct. However, a rail mode and a road
   * mode without overlap is taken as an error in the reference: the mapping is not allowed and the user is informed.
   * A zone without any mode information is mapped too, as too many matches are better than missing ones.
   * 
   * 
   * @param osmNode referring to zero or more transfer zones via its tags
   * @param tags to search for reference keys in
   * @param availableTransferZones to choose from
   * @param referenceOsmModes the osm modes a transfer zone should ideally contain one overlapping mapped mode
   *                          to be deemed accessible, if not user is informed
   * @param onlySelectClosestMatch when true only select closest match (per tag reference), when false,
   *                               collect all matches of al references
   * @param suppressLogging when true suppress logging, false otherwise
   * @return found transfer zones that have been parsed before, null if no match is found
   */
  private Collection<TransferZone> findClosestTransferZonesByTagReference(
      OsmNode osmNode, Map<String, String> tags,
      Collection<TransferZone> availableTransferZones,
      Collection<String> referenceOsmModes,
      boolean onlySelectClosestMatch,
      boolean suppressLogging) {
    
    Map<String, Set<TransferZone>> foundTransferZones = null;
    /* ref value, can be a list of multiple values */
    List<String> refValues = OsmTagUtils.getValuesForSupportedRefKeys(tags);
    for(String osmNodeRefValue : refValues) {
      boolean multipleMatchesForSameRef = false;
      for(TransferZone transferZone : availableTransferZones) {
        if(!transferZone.hasPlatformNames()){
          continue;
        }

        /* refs are persisted as platform specific names within PLANit */
        List<String> tzRefValues = transferZone.getTransferZonePlatformNames();

        /* refs can comprise multiple entries */
        for(var tzRefValue : tzRefValues){
          if(osmNodeRefValue.equals(tzRefValue)) {
            /* match */
            if(foundTransferZones==null) {
              foundTransferZones = new HashMap<>();
            }

            /* inform user of tagging issues in case platform is not fully correctly mode mapped */
            if(PlanitTransferZoneUtils.getRegisteredOsmModesForTransferZone(transferZone)==null) {
              if(!suppressLogging) LOGGER.info(String.format("SALVAGED: Platform/pole (%s) referenced by" +
                      " stop_position (%s), matched although platform has no known mode support, verify correctness",
                      transferZone.getExternalId(), osmNode.getId()));
            }else if(!isTransferZoneModeCompatible(
                transferZone, referenceOsmModes, false /* no pseudo matches */, false)) {
              continue;
            }

            var foundTransferZonesForRef = foundTransferZones.get(osmNodeRefValue);
            if(foundTransferZonesForRef == null){
              foundTransferZonesForRef = new TreeSet<>();
              foundTransferZones.put(osmNodeRefValue,foundTransferZonesForRef);
            }
            foundTransferZonesForRef.add(transferZone);
            if(foundTransferZonesForRef.size()>1) {
              multipleMatchesForSameRef = true;

              if(onlySelectClosestMatch) {
                /* choose closest of the two spatially */
                TransferZone closestZone = (TransferZone) OsmNodeUtils.findZoneClosest(
                    osmNode, foundTransferZonesForRef, suppressLogging, getGeoUtils());
                foundTransferZonesForRef.removeIf( z -> !z.equals(closestZone));
              }

            }
          }
        }
      }
      if(!suppressLogging && multipleMatchesForSameRef && onlySelectClosestMatch) {
        LOGGER.fine(String.format("Non-unique reference (%s) on stop_position %d, selected spatially " +
                        "closest platform/pole %s",
            osmNodeRefValue, osmNode.getId(),foundTransferZones.get(
                    osmNodeRefValue).stream().findFirst().get().getExternalId()));
      }
    }
    return foundTransferZones!=null ?
        foundTransferZones.entrySet().stream().flatMap(e -> e.getValue().stream()).collect(
                Collectors.toCollection(TreeSet::new)) : null;
  }

  /**Attempt to find the transfer zones by the use of the passed in name where the transfer zone (representing
   * an OSM platform) must have the exact same name to match as well
   * as being at least pseudo mode compatible, i.e., they have modes of the same type road/rail/water.
   * 
   * @param osmId of the entity we are attempting to find a match for
   * @param nameToMatch to check for within eligible transfer zones
   * @param availableTransferZones to choose from
   * @param referenceOsmModes the osm modes a transfer zone should ideally contain one overlapping mapped mode to be
   *                          deemed accessible, if not user is informed
   * @param suppressLogging when true suppress logging, false otherwise
   * @return matches transfer zones, null if no match is found
   */  
  private Collection<TransferZone> findTransferZoneMatchByName(
      long osmId,
          String nameToMatch,
          Collection<TransferZone> availableTransferZones,
          Collection<String> referenceOsmModes,
          boolean suppressLogging) {
    /* when filtering for mode compatibility, allow for pseudo matches since name is already a strong indicator
    of valid match */
    boolean allowPseudoModeCompatibility = true;
    
    Collection<TransferZone> foundTransferZones = null;
    for(TransferZone transferZone : availableTransferZones) {
      String transferZoneName  = transferZone.getName();
      if(transferZoneName != null && transferZoneName.equals(nameToMatch)) {
        /* match */
        if(foundTransferZones == null) {
          foundTransferZones = new HashSet<>();
        }
        foundTransferZones.add(transferZone);            
      }
    }
    
    if(foundTransferZones!=null) {
    
      Collection<TransferZone> nameAndModecompatibleZones =
          filterModeCompatibleTransferZones(
                  referenceOsmModes,
              foundTransferZones,
              allowPseudoModeCompatibility,
              false);
      if(nameAndModecompatibleZones==null || nameAndModecompatibleZones.isEmpty()) {        
        if(!suppressLogging) LOGGER.fine(String.format("Platform/pole(s) (%s) matched by name to stop_position " +
                "(%s), but none are even pseudo mode compatible with stop",
                foundTransferZones.stream().map(ExternalIdAble::getExternalId).collect(
                        Collectors.toList()).toString(), osmId));

        /* perhaps transfer zones without any known modes (due to lack of tagging) are now worthwhile considering,
        notify user if such matches exist to check correctness */
        foundTransferZones = filterModeCompatibleTransferZones(
                referenceOsmModes,
                foundTransferZones,
                false,
                true /* allow for mode less match on name */);
        if(!suppressLogging && foundTransferZones!=null && foundTransferZones.size()>1){
          LOGGER.info(String.format("SALVAGED: Platform/pole(s) (%s) matched by name to stop_position " +
                  "(%s), although platform has no known mode support, verify correctness",
                  foundTransferZones.stream().map(
                          ExternalIdAble::getExternalId).collect(Collectors.joining(",")), osmId));
        }
      }
    }
    
    if(!suppressLogging && foundTransferZones!=null && foundTransferZones.size()>1) {
      LOGGER.fine(String.format("Multiple platform/pole matches found for name %s and access point OSM id %d",
              nameToMatch, osmId));
    }     
  
    return foundTransferZones;
  }

  /** find the transfer zones that are accessible to the stop_position on the given node and given the pool of
   * eligible transfer zones provided.
   * We match based on tag references, names, and or proximity in descending order of precedence.
   * 
   * @param osmNode node representing the stop_position
   * @param tags of the node
   * @param stopAreaTransferZones the transfer zones of the stop_area this stop_position belongs to
   * @param referenceOsmModes the OSM modes a transfer zone must at least contain one overlapping mapped mode from
   *                          to be deemed accessible
   * @param onlySelectClosestMatch when true only select closest match, when false, collect all matches
   * @param suppressLogging when true suppress logging, false otherwise
   */
  private Collection<TransferZone> findAccessibleTransferZonesByReferenceOrName(
      OsmNode osmNode, Map<String, String> tags,
      Collection<TransferZone> stopAreaTransferZones,
      Collection<String> referenceOsmModes,
      boolean onlySelectClosestMatch,
      boolean suppressLogging) {
    
    /* first try explicit reference matching to platform, i.e. transfer zone */
    Collection<TransferZone> matchedTransferZones =
        findClosestTransferZonesByTagReference(
                osmNode, tags, stopAreaTransferZones, referenceOsmModes, onlySelectClosestMatch, suppressLogging);
    if(matchedTransferZones != null && !matchedTransferZones.isEmpty()) {
      /* explicit references found, these we trust most, so use them immediately as is */
      return matchedTransferZones;
    }
    
    if(tags.containsKey(OsmTags.NAME)) {
      /* now try matching names, this should only result in single match */
      matchedTransferZones = findTransferZoneMatchByName(
          osmNode.getId(),tags.get(OsmTags.NAME), stopAreaTransferZones, referenceOsmModes, suppressLogging);
      if(matchedTransferZones!= null && !matchedTransferZones.isEmpty()) {
        /* possible matches found, but names are not very trustworthy, try to eliminate options if they are too
        far away, or are in illogical locations */
        
        /* filter based on distance */
        Collection<TransferZone> potentialTransferZones =
                getZoningReaderData().getPlanitConverterData().getTransferZonesSpatially(
                        OsmBoundingAreaUtils.createBoundingBox(
                                osmNode, getSettings().getStopToWaitingAreaSearchRadiusMeters(), getGeoUtils()));
        matchedTransferZones.retainAll(potentialTransferZones);
        
        /* filter based on illogical location; wrong side of the road */        
        matchedTransferZones = removeTransferZonesOnWrongSideOfRoadOfStopLocation(
            osmNode, matchedTransferZones, referenceOsmModes, suppressLogging);
      }      
    }
    
    /* if multiple name matched transfer zones remain, select closest as most likely one */
    if(matchedTransferZones!= null) {
      if(matchedTransferZones.size()>1 && onlySelectClosestMatch) {
        TransferZone foundTransferZone = (TransferZone) OsmNodeUtils.findZoneClosest(
                osmNode, matchedTransferZones, suppressLogging, getGeoUtils());
        matchedTransferZones = Collections.singleton(foundTransferZone);
      }
    }
    
    return matchedTransferZones;
  }

  /** Find the closest and/or most likely transfer zone for the given osm node and its tags (with or without a
   * reference for additional information for mapping). The search radius from the settings identifies eligible
   * transfer zones, then modes, references and spatial proximity choose the most likely option.
   * 
   * @param osmNode representing a stop position
   * @param tags of the node
   * @param referenceOsmModes the OSM modes a transfer zone must at least contain one overlapping mapped mode from
   *                          to be deemed accessible
   * @param onlySelectClosestMatch when true only select closest match, when false, collect all matches
   * @param suppressLogging when true suppress logging, false otherwise*
   * @return most likely transfer zone(s). Multiple matches only in case the node has multiple references to
   * eligible transfer zones tagged
   */
  private Collection<TransferZone> findTransferZonesForStopPositionCompatibleSpatiallyModeVerticalLayer(
      OsmNode osmNode,
          Map<String, String> tags,
          Collection<String> referenceOsmModes,
          boolean onlySelectClosestMatch,
          boolean suppressLogging) {
    TransferZone foundZone = null;
        
    /* collect potential transfer zones based on spatial search*/
    double searchRadiusMeters = getSettings().getStopToWaitingAreaSearchRadiusMeters();    
    Envelope searchArea = OsmBoundingAreaUtils.createBoundingBox(osmNode, searchRadiusMeters, getGeoUtils());
    Collection<TransferZone> potentialTransferZones =
            getZoningReaderData().getPlanitConverterData().getTransferZonesSpatially(searchArea);
    
    if(potentialTransferZones==null || potentialTransferZones.isEmpty()) {
      if(!suppressLogging) LOGGER.fine(String.format("Unable to locate nearby transfer zone " +
              "(search radius of %.2f (m)) when mapping stop position for osm node %d",
              searchRadiusMeters, osmNode.getId()));
      return null;
    }
    
    /* filter transfer zones that cannot be valid for additional stop_positions (if they have any already) */
    potentialTransferZones.removeIf(tz ->
        getZoningReaderData().getPlanitConverterData().getConnectoidData().hasConnectoids(tz) &&
            !supportsMultipleStopPositions(tz));

    /* no explicit reference or name match is found, we collect the closest mode and vertical layer index
    compatible match */
    boolean allowModelessTransferZoneMatches = false;
    Collection<TransferZone> matchedTransferZones = filterModeCompatibleTransferZones(
        referenceOsmModes, potentialTransferZones, true, allowModelessTransferZoneMatches);
    if(matchedTransferZones== null || matchedTransferZones.isEmpty()){
      /* still no match, now consider transfer zones without any mode information due to lack of tagging,
      these are now considered as last resort, if present
       * notify user to verify correctness */
      allowModelessTransferZoneMatches = true;
      matchedTransferZones = filterModeCompatibleTransferZones(
          referenceOsmModes, potentialTransferZones, true, allowModelessTransferZoneMatches);
    }

    boolean layerMismatch = false;
    var layerMatchedTransferZones = filterVerticalLayerIndexCompatibleTransferZones(
        osmNode, tags, matchedTransferZones, suppressLogging);
    if(CollectionUtils.nullOrEmpty(layerMatchedTransferZones) && !CollectionUtils.nullOrEmpty(matchedTransferZones)){
      /* when layer filtering causes all matches to disappear, it is likely a tagging error and we should
      not consider it */
      layerMismatch = true;
    }else{
      matchedTransferZones = layerMatchedTransferZones;
    }

    if(onlySelectClosestMatch){
      foundZone =  (TransferZone) OsmNodeUtils.findZoneClosest(
              osmNode, matchedTransferZones, suppressLogging, getGeoUtils());
      if(foundZone != null) {
        matchedTransferZones = Collections.singleton(foundZone);
      }
    }

    if(matchedTransferZones!=null && !matchedTransferZones.isEmpty() && !suppressLogging){
      if(allowModelessTransferZoneMatches) {
        LOGGER.info(String.format("SALVAGED: Platform(s)/pole(s) (%s) spatially matched to stop_position " +
                        "(%s) despite platform's absence of explicit mode support, verify correctness",
            matchedTransferZones.stream().map(ExternalIdAble::getExternalId).collect(Collectors.joining(",")),
                osmNode.getId()));
      }
      if(layerMismatch){
        LOGGER.warning(String.format("SALVAGED: Layer mismatch between stop position %d (or its OSM way)," +
                        " and all potential waiting areas (%s), possible tagging error, ignoring layer information",
            osmNode.getId(), matchedTransferZones.stream().map(ExternalIdAble::getExternalId).collect(
                    Collectors.joining(","))));
      }
    }

    return matchedTransferZones;
  }

  /**
   * Find all transfer zones with an identical vertical layer index as the provided tags contains. If the tags do not
   * contain an explicit layer, then the default layer index of 0 is assumed.
   *
   * @param stopPositionOsmNode                 This osmNode is expected to represent a stop position
   * @param osmNodeTags                    to verify against
   * @param potentialTransferZones  to extract vertical layer index compatible transfer zones from
   * @param suppressLogging when true suppress logging, false otherwise
   * @return matched transfer zones
   */
  private Collection<TransferZone> filterVerticalLayerIndexCompatibleTransferZones(
      OsmNode stopPositionOsmNode,
          Map<String, String> osmNodeTags,
          Collection<TransferZone> potentialTransferZones,
          boolean suppressLogging) {

    /* obtain the vertical layer index from stop position node itself or from the PLANit links it resides
    within or on the fringes */
    var referenceNetwork = getZoningReaderData().getPlanitConverterData().getReferenceNetwork();
    Integer osmVerticalLayerIndex = null;
    if(!osmNodeTags.containsKey(OsmTags.LAYER)){
      /* collect from PLANit link(s) the stop position is connected to */
      var eligibleNetworkLayers =
          PlanitOsmNetworkLayerUtils.getNetworkLayersWithActiveOsmNode(
                  stopPositionOsmNode.getId(), referenceNetwork, getNetworkToZoningData());

      var stopPositionLocation = OsmNodeUtils.createPoint(stopPositionOsmNode);
      for(var layer : eligibleNetworkLayers){

        var planitLayerOsmVerticalLayerIndexPair = findOsmVerticalLayerIndexByStopPositionPlanitLinks(
                stopPositionLocation, layer);
        if(planitLayerOsmVerticalLayerIndexPair != null && planitLayerOsmVerticalLayerIndexPair.second()){
          if(osmVerticalLayerIndex != null &&
              !osmVerticalLayerIndex.equals(planitLayerOsmVerticalLayerIndexPair.first())){
            if(!suppressLogging) LOGGER.warning(String.format("Links connected to OSM stop position %d are" +
                    " not all on the expected vertical layer plane (layer=%d), verify correctness",
                    stopPositionOsmNode.getId(), osmVerticalLayerIndex));
            continue;
          }
          osmVerticalLayerIndex = planitLayerOsmVerticalLayerIndexPair.first();
        }
      }
    }else{
      osmVerticalLayerIndex = OsmTagUtils.getValueAsInt(osmNodeTags, OsmTags.LAYER);
    }

    /* in absence on absolute certainty on an explicit and consistent vertical layer index we retain
     all transfer zones as is */
    if(osmVerticalLayerIndex == null){
      return potentialTransferZones;
    }

    /* keep all transfer zones that have explicitly the same vertical layer IF the layer differs from the default or
     * if we are on the default layer, keep the transfer zones that are 1) explicitly on that layer OR 2) when no
     * layer is explicitly defined
     * (which means they should also be on the default layer) */
    final var isDefaultVerticalLayer = osmVerticalLayerIndex==0;
    final var finalVerticalLayerIndex = osmVerticalLayerIndex;
    final var planitData = getZoningReaderData().getPlanitConverterData();
    return potentialTransferZones.stream().filter(
        tz ->  (isDefaultVerticalLayer && planitData.getTransferZoneOsmVerticalLayerIndex(tz) == null)  ||
                Objects.equals(planitData.getTransferZoneOsmVerticalLayerIndex(tz),
                        finalVerticalLayerIndex)).collect(Collectors.toSet());
  }

  /** Constructor 
   *
   * @param zoningReaderData to use
   * @param network2ZoningData data transferred from parsing network to be used by zoning reader.
   * @param transferSettings to use
   * @param profiler to use
   */
  public TransferZoneHelper(
      OsmZoningReaderData zoningReaderData,
      final OsmNetworkToZoningReaderData network2ZoningData,
      OsmPublicTransportReaderSettings transferSettings,  
      OsmZoningHandlerProfiler profiler) {
    super(zoningReaderData, network2ZoningData, transferSettings);
    this.profiler = profiler;

    /* parser for identifying, filtering etc. of PT PLANit modes from OSM entities -
    for all available PLANit modes on network*/
    this.publicTransportModeParser = new OsmPublicTransportModeConversion(
        getNetworkToZoningData().getNetworkSettings(),
        transferSettings,
        zoningReaderData.getPlanitConverterData().getReferenceNetwork().getModes());
    
    /* parser for identifying pt PLANit modes from OSM entities */
    this.connectoidHelper = new OsmTransferConnectoidHelper(
        zoningReaderData, getNetworkToZoningData(), transferSettings, profiler);
  }

  /** Find all transfer zones with at least one compatible mode (and PLANit mode mapped) based on the passed in
   * reference osm modes In case no eligible modes are provided (null), we allow any transfer zone with at least one
   * valid mapped mode
   *  
   * @param eligibleOsmModes to map against (may be null)
   * @param potentialTransferZones to extract mode compatible transfer zones
   * @param allowPseudoModeMatches, when true only broad category needs to match, i.e., both have a road/rail/water
   *                                mode, when false only exact matches are allowed
   * @param allowModelessTransferZoneMatches, when true transfer zones that do not have any known mode are also
   *                                          considered. If such a match is found, user is requested to
   *                                          verify correctness
   * @return matched transfer zones
   */  
  public Set<TransferZone> filterModeCompatibleTransferZones(
      Collection<String> eligibleOsmModes,
      Collection<TransferZone> potentialTransferZones,
      boolean allowPseudoModeMatches,
      boolean allowModelessTransferZoneMatches) {

    return potentialTransferZones.stream().filter(tz -> isTransferZoneModeCompatible(
        tz, eligibleOsmModes, allowPseudoModeMatches, allowModelessTransferZoneMatches)).collect(Collectors.toSet());
  }

  /** Attempt to create a new transfer zone and register it, without connectoids yet: at this point it is likely not
   * yet possible to tell where they should be. Its eligible access modes are found too, as input properties, to map
   * stop_positions more easily later. A default osm mode can be given, deemed eligible when the osm entity has no
   * tags. When no mode information can be extracted, a warning is issued but the transfer zone is still created, as
   * this is a tagging error that might be salvaged later on. When there are osm modes but none of them is mapped, the
   * zone is not created, as it would be of no use.
   * 
   * @param osmEntity to extract transfer zone for
   * @param tags to use
   * @param transferZoneType to apply
   * @param defaultOsmMode to apply (may be null)
   * @return transfer zone created, null if something happened making it impossible or not useful to create the zone
   */
  public TransferZone createAndRegisterTransferZoneWithoutConnectoidsFindAccessModes(
      OsmEntity osmEntity,
      Map<String, String> tags, TransferZoneType transferZoneType,
      String defaultOsmMode){
    
    TransferZone transferZone = null;
        
    /* tagged OSM modes */
    Pair<SortedSet<String>, SortedSet<PredefinedModeType>> modeResult =
        publicTransportModeParser.collectPublicTransportModesFromPtEntity(osmEntity, tags, defaultOsmMode);
    if(!OsmModeUtils.hasEligibleOsmMode(modeResult)) {
      /* no information on modes at all --> tagging issue, transfer zone might still be needed and could be salvaged
      based on close by stop_positions with additional information. Create transfer zone (without any OSM modes) and
      hope post-processing can figure it out from context */
      LOGGER.fine(String.format("SALVAGED: Creating tentative transfer zone %s for OSM entity %d without tagged " +
          "OSM modes",transferZoneType.name(), osmEntity.getId()));
      transferZone = createAndRegisterTransferZoneWithoutConnectoids(osmEntity, tags, transferZoneType);
    }else if(OsmModeUtils.hasMappedPlanitMode(modeResult)){  
      /* mapped planit modes are available, we should create the transfer zone*/
      transferZone = createAndRegisterTransferZoneWithoutConnectoids(osmEntity, tags, transferZoneType);
      PlanitTransferZoneUtils.registerOsmModesOnTransferZone(transferZone, modeResult.first());
    }else{
      /* waiting area with valid OSM mode, but not mapped to PLANit mode, mark as such to avoid logging a warning
      when this transfer zone is part of stop_area and it cannot be found when we try to collect it */
      getZoningReaderData().getOsmConverterData().addWaitingAreaWithoutMappedPlanitMode(
          Osm4JUtils.getEntityType(osmEntity),osmEntity.getId());
    }
    return transferZone;    
  }

  /** Attempt to create a new transfer zone and register it, do not create connectoids for it. Register the provided
   * access modes as eligible by setting them on the input properties
   * which can be used later to map stop_positions more easily.
   * 
   * @param osmEntity to extract transfer zone for
   * @param tags to use
   * @param transferZoneType to apply
   * @param eligibleOsmModes the eligible osm modes considered
   * @return transfer zone created, null if something happened making it impossible to create the zone
   */
  public TransferZone createAndRegisterTransferZoneWithoutConnectoidsSetAccessModes(
      OsmEntity osmEntity,
          Map<String, String> tags,
          TransferZoneType transferZoneType,
          SortedSet<String> eligibleOsmModes){

    TransferZone transferZone = createAndRegisterTransferZoneWithoutConnectoids(
            osmEntity, tags, TransferZoneType.PLATFORM);
    if(transferZone != null) {
      PlanitTransferZoneUtils.registerOsmModesOnTransferZone(transferZone, eligibleOsmModes);
    }
    return transferZone;
  }

  /** Attempt to create both a transfer zone and its connectoids at the location of the OSM node. This is only relevant
   * for very specific types of OSM pt nodes, such as tram_stop, some bus_stops tagged on the road, and potentially
   * halts and/or stations. When no transfer zone exists in this location, one is created first with the default
   * transfer zone type provided, otherwise the existing transfer zone is used
   * 
   * @param osmNode for the location to create both a transfer zone and connectoid(s)
   * @param tags of the node
   * @param defaultOsmMode that is to be expected here
   * @param defaultTransferZoneType in case a transfer zone needs to be created in this location
   * @param type         the type of the zone connectoid combination reflecting how it is envisaged to be used
   * @return created transfer zone (if not already in existence)
   */  
  public TransferZone createAndRegisterTransferZoneWithConnectoidsAtOsmNode(
      OsmNode osmNode,
      Map<String, String> tags,
      String defaultOsmMode,
      TransferZoneType defaultTransferZoneType,
      ZoneConnectoidType type){
        
    Pair<SortedSet<String>, SortedSet<PredefinedModeType>> modeResult =
        publicTransportModeParser.collectPublicTransportModesFromPtEntity(osmNode, tags, defaultOsmMode);
    if(!OsmModeUtils.hasMappedPlanitMode(modeResult)) {    
      throw new PlanItRunTimeException("Should not attempt to parse OSM node %d when no PLANit modes are activated " +
          "for it", osmNode.getId());
    }
      
    /* transfer zone */
    TransferZone transferZone = getZoningReaderData().getPlanitConverterData().getTransferZoneByOsmId(
            EntityType.Node,osmNode.getId());
    if(transferZone == null) {
      /* not created for other layer; create and register transfer zone */
      transferZone = createAndRegisterTransferZoneWithoutConnectoidsFindAccessModes(
          osmNode, tags, defaultTransferZoneType, defaultOsmMode);
      if(transferZone == null) {
        throw new PlanItRunTimeException("Unable to create transfer zone for osm node %d",osmNode.getId());
      }
    }
    
    /* connectoid(s) */
    var referenceNetwork = getZoningReaderData().getPlanitConverterData().getReferenceNetwork();
    for(PredefinedModeType modeType : modeResult.second()) {
      MacroscopicNetworkLayer networkLayer = referenceNetwork.getLayerByPredefinedModeType(modeType);
      
      /* we can immediately create connectoids since Ptv1 tram stop is placed on tracks and no Ptv2 tag is present */
      /* railway generally has no direction, so create connectoid for both incoming directions (if present), so we can 
      service any tram line using the tracks */
      connectoidHelper.createAndRegisterTransferConnectoidsOnTopOfTransferZone(
          String.valueOf(osmNode.getId()), transferZone, osmNode, networkLayer, modeType, type);
    }    
    
    return transferZone;
  }

  /** Find the transfer zone(s) for a given stop_position, either the user overwritten mapping, or conditioned on
   * mode,reference/name/spatially, or just the closest one in absence of eligible modes. In the special case the
   * stop_position is in fact also the transfer zone and none is present we create a new TransferZone
   *  
   * @param osmNode representing the stop_location
   * @param tags of the node
   * @param eligibleOsmModes eligible modes for the stop_location, may be null
   * @param transferZoneGroup the node belongs to, may be null
   * @param suppressLogging when true suppress logging, false otherwise
   * @return found transfer zone matches, can be multiple if multiple are serviced by the same stop position
   */
  public Collection<TransferZone> findOrCreateTransferZonesForStopPosition(
      OsmNode osmNode,
      Map<String, String> tags,
      SortedSet<String> eligibleOsmModes,
      TransferZoneGroup transferZoneGroup,
      boolean suppressLogging) {

    Collection<TransferZone> matchedTransferZones = null;
    
    /* USER OVERWRITE */
    if(getSettings().isOverwriteWaitingAreaOfStopLocation(osmNode.getId())) {
      
      /* do not search simply use provided waiting area (transfer zone) */
      Pair<EntityType, Long> result = getSettings().getOverwrittenWaitingAreaOfStopLocation(osmNode.getId());
      TransferZone foundZone = getZoningReaderData().getPlanitConverterData().getTransferZoneByOsmId(
              result.first(), result.second());
      if(foundZone==null) {
        if(!suppressLogging) LOGGER.severe(String.format("User overwritten waiting area (platform, pole %d) for " +
            "OSM node %d, not available",result.second(), osmNode.getId()));
      }else {
        if(!suppressLogging) LOGGER.fine(String.format("Mapped stop_position %d to overwritten waiting area %d",
            osmNode.getId(),  result.second()));
        return Collections.singleton(foundZone);
      }
    }

    /* REGULAR SITUATION */
    if(eligibleOsmModes != null && !eligibleOsmModes.isEmpty()){

      /* REFERENCE/NAME */
      boolean onlySelectClosestMatch = false;
      if(transferZoneGroup != null) {
        /* when transfer zone group available, first search among those zones as they are more likely to be matching */
        matchedTransferZones = findAccessibleTransferZonesByReferenceOrName(
            osmNode, tags, transferZoneGroup.getTransferZones(), eligibleOsmModes,
            onlySelectClosestMatch, suppressLogging);
      }

      /* separately identify context related matches based on mode, vertical layer, and spatial proximity */
      var potentialTransferZonesIrrespectiveOfGroup =
          findTransferZonesForStopPositionCompatibleSpatiallyModeVerticalLayer(
                  osmNode, tags, eligibleOsmModes, onlySelectClosestMatch, suppressLogging);

      /* in case we find MULTIPLE matches by name, we filter those based on spatial/mode/vertical compatibility,
      otherwise not , meaning
       * name/ref takes precedence regardless of this context when only a single match is found*/
      if(!CollectionUtils.nullOrEmpty(potentialTransferZonesIrrespectiveOfGroup) &&
              !CollectionUtils.nullOrEmpty(matchedTransferZones) && matchedTransferZones.size()>1){
        matchedTransferZones.removeIf( e -> !potentialTransferZonesIrrespectiveOfGroup.contains(e));

        /* might result in no results when disjunct, salvage in this case by force select closest name based
        referenced waiting area and log warning */
        if(matchedTransferZones.isEmpty()){
          onlySelectClosestMatch = true;
          matchedTransferZones = findAccessibleTransferZonesByReferenceOrName(
              osmNode, tags, transferZoneGroup.getTransferZones(),
              eligibleOsmModes, onlySelectClosestMatch, suppressLogging);
          LOGGER.warning(String.format(
              "Mismatch between spatially/mode/layer eligible waiting area(s) identified (%s) and name/ref" +
                      " compatible waiting area(s) for stop location %d, choosing closest name/ref based" +
                      " waiting area: %s, verify correctness",
              potentialTransferZonesIrrespectiveOfGroup.stream().map(
                      ExternalIdAble::getExternalId).collect(Collectors.joining(",")),
              osmNode.getId(),
              matchedTransferZones.stream().findFirst().get().getExternalId()));
        }else{
          matchedTransferZones = potentialTransferZonesIrrespectiveOfGroup;
        }
      }else{
        matchedTransferZones = potentialTransferZonesIrrespectiveOfGroup;
      }

      /* none found && PTV1 ON ROAD/RAIL */
      if( (matchedTransferZones == null || matchedTransferZones.isEmpty()) &&
          OsmPtVersionSchemeUtils.isPtv2StopPositionPtv1Stop(osmNode, tags) &&
              hasNetworkLayersWithActiveOsmNode(osmNode.getId())) {
        /* no potential transfer zones AND Ptv1 tagged (bus_stop, station, halt, trams_stop), meaning that while we
        tried to match to separate waiting area, none is present. Instead, we accept the stop_location is in fact
        also the waiting area and we create a transfer zone in this location as well */
        TransferZone transferZone = createAndRegisterTransferZoneWithoutConnectoidsSetAccessModes(
            osmNode, tags, TransferZoneType.PLATFORM, eligibleOsmModes);
        if(transferZone== null) {
          if(!suppressLogging) LOGGER.fine(String.format("Unable to convert stop_location %d residing on road " +
                  "infrastucture into a transfer zone for modes %s",osmNode.getId(), eligibleOsmModes));
        }else {
          if(OsmPtv1Tags.isBusStop(tags) && !suppressLogging){
            /* halt and tram_stop are common and valid to be located on road infrastructure without platform, so
            never log that situation */
            LOGGER.fine(String.format("SALVAGED: process Ptv2 stop_position %d as Ptv1 tag representing both stop " +
                    "and waiting area in one for modes %s",osmNode.getId(), eligibleOsmModes));
          }
          matchedTransferZones = Collections.singleton(transferZone);
        }
      }
    }
    /* NO MODES KNOWN */
    else if(transferZoneGroup.hasTransferZones()){
      /* eligible modes unknown, we can therefore try to salvage by selecting the closest (vertical layer compatible)
      compatible transfer zone present in the transfer zone group (if any) and adopt those modes */
      matchedTransferZones =
          filterVerticalLayerIndexCompatibleTransferZones(
                  osmNode, tags, transferZoneGroup.getTransferZones(), suppressLogging);
    }

    /* filter based on max distance and then select closest if any remain */
    if(!CollectionUtils.nullOrEmpty(matchedTransferZones) && matchedTransferZones.size()>1) {
      TransferZone foundZone = (TransferZone) OsmNodeUtils.findZoneClosest(
          osmNode, matchedTransferZones, getSettings().getStopToWaitingAreaSearchRadiusMeters(),
              suppressLogging, getGeoUtils());
      matchedTransferZones = foundZone != null ? Collections.singleton(foundZone) : null;
    }
    
    return matchedTransferZones;
  }

  /** Identical to the one with transfer zone group parameter, only here no stop_position is not part of
   * transfer zone group and therefore we only can find matches spatially
   *  
   * @param osmNode representing the stop_location
   * @param tags of the node
   * @param eligibleOsmModes eligible modes for the stop_location, may be null
   * @param suppressLogging when true suppress logging, false otherwise
   * @return found transfer zone matches
   */
  public Collection<TransferZone> findOrCreateTransferZonesForStopPosition(
      OsmNode osmNode, Map<String, String> tags, SortedSet<String> eligibleOsmModes, boolean suppressLogging) {
    return findOrCreateTransferZonesForStopPosition(
            osmNode, tags, eligibleOsmModes, null, suppressLogging);
  }

  /**
   * Verify whether a link is vertical layer index compatible with a transfer zone, i.e., has the same vertical layer
   * index (or both adopt the default). When the transfer zone has no explicit layer, the caller decides whether the
   * default layer is assumed or the layer is taken as unknown, in which case any link is compatible
   *
   * @param transferZone to match against
   * @param networkLayer the link resides on
   * @param link to verify
   * @param assumeDefaultLayerForZoneIfAbsent when true, a transfer zone without an explicitly tagged layer is given the
   *                                          default layer, when false its layer is unknown
   * @return true when compatible, false otherwise
   */
  public boolean isVerticalLayerCompatible(
      TransferZone transferZone,
      MacroscopicNetworkLayer networkLayer,
      MacroscopicLink link,
      boolean assumeDefaultLayerForZoneIfAbsent) {
    Integer transferZoneOsmLayerIndex =
        getZoningReaderData().getPlanitConverterData().getTransferZoneOsmVerticalLayerIndex(transferZone);
    var linkOsmLayerIndex = getNetworkToZoningData().getNetworkLayerData(networkLayer).getLinkVerticalLayerIndex(link);
    if(transferZoneOsmLayerIndex != null) {
      return linkOsmLayerIndex == transferZoneOsmLayerIndex;
    }
    return !assumeDefaultLayerForZoneIfAbsent || linkOsmLayerIndex == 0;
  }

  /**
   * Filter (retain) only the links that are vertical layer index compatible, i.e., have the same vertical layer index
   * (or both adopt the default), see {@link #isVerticalLayerCompatible}. When the transfer zone has no explicit layer,
   * the user decides whether the default layer is assumed or the layer is taken as unknown
   *
   * @param transferZone to match against
   * @param linksByLayerToFilter the links to filter
   * @param assumeDefaultLayerForZoneIfAbsent when true, we assume a transfer zone without an explicitly tagged layer
   *                                          is given default layer, when false we assume it is unknown
   *                                          and links will not be filtered
   * @return remaining links, which is the same collection as passed in, only without the ineligible links removed
   */
  public Map<MacroscopicNetworkLayer, Collection<MacroscopicLink>> filterVerticalLayerCompatibleLinks(
      TransferZone transferZone,
      Map<MacroscopicNetworkLayer, Collection<MacroscopicLink>> linksByLayerToFilter,
      boolean assumeDefaultLayerForZoneIfAbsent) {

    var iter = linksByLayerToFilter.entrySet().iterator();
    while(iter.hasNext()){
      var entry = iter.next();
      var layer = entry.getKey();
      var links = entry.getValue();

      links.removeIf(link -> !isVerticalLayerCompatible(transferZone, layer, link, assumeDefaultLayerForZoneIfAbsent));

      if(links.isEmpty()){
        iter.remove();
      }
    }
    return  linksByLayerToFilter;
  }
}
