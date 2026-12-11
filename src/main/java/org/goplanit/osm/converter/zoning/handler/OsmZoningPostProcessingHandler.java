package org.goplanit.osm.converter.zoning.handler;

import java.io.IOException;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import de.topobyte.osm4j.core.model.iface.*;
import org.goplanit.converter.zoning.TransferZoningInjectAccessEgressExecutor;
import org.goplanit.converter.zoning.VehicleStopConnectoidLocationOnLinkSegment;
import org.goplanit.converter.zoning.ZoningConverterUtils;
import org.goplanit.osm.converter.network.data.OsmNetworkReaderLayerData;
import org.goplanit.osm.converter.network.data.OsmNetworkToZoningReaderData;
import org.goplanit.osm.converter.zoning.OsmPublicTransportReaderSettings;
import org.goplanit.osm.converter.zoning.OsmZoningReaderData;
import org.goplanit.osm.converter.zoning.OsmZoningReaderOsmData;
import org.goplanit.osm.converter.zoning.handler.helper.OsmTransferConnectoidHelper;
import org.goplanit.osm.converter.zoning.handler.helper.TransferZoneGroupHelper;
import org.goplanit.osm.tags.*;
import org.goplanit.osm.util.*;
import org.goplanit.utils.exceptions.PlanItException;
import org.goplanit.utils.exceptions.PlanItRunTimeException;
import org.goplanit.utils.geo.PlanitEntityGeoUtils;
import org.goplanit.utils.geo.PlanitJtsCrsUtils;
import org.goplanit.utils.geo.PlanitJtsUtils;
import org.goplanit.utils.id.ExternalIdAble;
import org.goplanit.utils.misc.CollectionUtils;
import org.goplanit.utils.misc.Pair;
import org.goplanit.utils.mode.*;
import org.goplanit.utils.network.layer.MacroscopicNetworkLayer;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLink;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLinkSegment;
import org.goplanit.utils.network.layer.physical.LinkSegment;
import org.goplanit.utils.network.layer.physical.LinkSegmentUtils;
import org.goplanit.utils.network.layer.physical.Node;
import org.goplanit.utils.zoning.*;
import org.goplanit.utils.zoning.connectoid.ConnectoidUtils;
import org.goplanit.utils.zoning.connectoid.TransferConnectoid;
import org.goplanit.utils.zoning.connectoid.ZoneConnectoidType;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineSegment;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.index.quadtree.Quadtree;
import org.locationtech.jts.linearref.LinearLocation;

import de.topobyte.osm4j.core.model.util.OsmModelUtil;

/**
 * Handler that conducts the final parsing round, mapping all stop_positions in relations to the now parsed transfer
 * zones. This is a separate pass because transfer zones are sometimes also part of relations, so not all transfer
 * zones are guaranteed to be available when a stop_position in a relation is encountered.
 * <p>
 * Also, all unprocessed stations are converted into transfer zones and transfer connectoids here, since they are now
 * known not to be part of a relation, i.e., stop_area
 * </p>
 *
 * @author markr
 */
public class OsmZoningPostProcessingHandler extends OsmZoningHandlerBase {

  /**
   * The logger for this class
   */
  private static final Logger LOGGER = Logger.getLogger(OsmZoningPostProcessingHandler.class.getCanonicalName());
        
  /** spatial index of the OSM nodes internal to parsed PLANit links, to find the nodes to break the links at, for
   * example to create stop locations for a stand alone station. These nodes must be found spatially, because neither
   * the station nor the PLANit link references them explicitly. Not in the zoning data, as it is only used in
   * post-processing */
  private Map<MacroscopicNetworkLayer, Quadtree> spatiallyIndexedOsmNodesInternalToPlanitLinks = null;

  /** A stand alone station supports either a single platform when it is road based, or two stop_locations for rail (on
   * either side), as reflected in the max matches returned. The search distance comes from the settings: the stop to
   * waiting area search distance for a road based station, the station to waiting area search distance for a rail
   * based one
   * 
   * @param osmStationId to use
   * @param settings to obtain search distance for
   * @param osmStationMode station modes supported
   * @return search distance and max stop_location matches pair, null if problem occurred
   */
  private static Pair<Double, Integer> determineSearchDistanceAndMaxStopLocationMatchesForStandAloneStation(
      long osmStationId, String osmStationMode, OsmPublicTransportReaderSettings settings) {
    
    Double searchDistance = null;
    Integer maxMatches = null;
    if(OsmRailModeTags.isRailModeTag(osmStationMode)) {
      /* rail based station -> match to nearby train tracks 
       * assumptions: small station would at most have two tracks with platforms and station might be a bit further
       * away from tracks than a regular bus stop pole, so cast wider net */
      searchDistance = settings.getStationToWaitingAreaSearchRadiusMeters();
      maxMatches = 2;
    }else if(OsmRoadModeTags.isRoadModeTag(osmStationMode)) {
      /* road based station -> match to nearest road link 
       * likely bus stop, so only match to closest by road link which should be very close, so use
       * at most single match and small search radius, same as used for pole->stop_position search */
      searchDistance = settings.getStopToWaitingAreaSearchRadiusMeters();
      maxMatches = 1;
    }else if(OsmWaterModeTags.isWaterModeTag(osmStationMode)) {
      /* water based -> not supported yet */
      LOGGER.warning(String.format("DISCARD: water based stand-alone station detected %d, not supported yet, skip",
          osmStationId));
      return null;
    }
    
    return Pair.of(searchDistance, maxMatches);
  }     
  
  /**
   * created spatially indexed OSM nodes internal to existing PLANit links container
   */
  private void initialiseSpatiallyIndexedOsmNodesInternalToPlanitLinks() {
    
    double envelopeMinExtentAbsolute = Double.POSITIVE_INFINITY;
    for(MacroscopicNetworkLayer layer : getReferenceNetwork().getTransportLayers()) {
      OsmNetworkReaderLayerData layerData = getNetworkToZoningData().getNetworkLayerData(layer);
      spatiallyIndexedOsmNodesInternalToPlanitLinks.put(layer, new Quadtree());
      Quadtree spatialcontainer = spatiallyIndexedOsmNodesInternalToPlanitLinks.get(layer);            
            
      Set<Point> registeredInternalLinkLocations = layerData.getRegisteredLocationsInternalToAnyPlanitLink();
      for( Point location: registeredInternalLinkLocations) {
        OsmNode osmNodeAtLocation = layerData.getOsmNodeInternalToLinkByLocation(location);
        Envelope pointEnvelope = new Envelope(location.getCoordinate());
        getGeoUtils().createBoundingBox(pointEnvelope, 5); // buffer around bounding box of point to
        // avoid issues with JTS quadtree minimumExtent anomalies
        /* pad envelope with minimum extent computed */
        spatialcontainer.insert(Quadtree.ensureExtent(pointEnvelope, envelopeMinExtentAbsolute), osmNodeAtLocation);
      }
    }
  }

  /** From the provided options, select the most appropriate based on proximity, mode compatibility, relative location
   * to transfer zone, and importance of the OSM way type, see
   * {@link ZoningConverterUtils#findMostAppropriateVehicleStopConnectoidLinkByDistanceToConnectoidLocation}. A link is
   * judged by where its stop would go, see
   * {@link OsmTransferConnectoidHelper#findVehicleStopConnectoidLocationOnLinkSegment}, and the highest capacity is
   * preferred for a road mode. The user's overwrites of the default connectoid location apply, so the access link
   * segments returned are the ones the stop is placed on
   *
   * @param transferZone under consideration
   * @param osmAccessMode access mode to use
   * @param eligibleLinks for connectoids
   * @return most appropriate link that is found with its access link segments, null when none is found
   */
  private Pair<MacroscopicLink, SortedSet<MacroscopicLinkSegment>>
  findMostAppropriateVehicleStopConnectoidLinkForWaitingArea(
      TransferZone transferZone, String osmAccessMode, Collection<MacroscopicLink> eligibleLinks) {

    var accessModeType = getNetworkToZoningData().getNetworkSettings().getMappedPlanitModeType(osmAccessMode);
    var accessMode = getReferenceNetwork().getModes().get(accessModeType);

    return ZoningConverterUtils.findMostAppropriateVehicleStopConnectoidLinkByDistanceToConnectoidLocation(
        getTransferConnectoidHelper().findAccessLinkSegmentsForWaitingAreaOnLinks(
            transferZone, eligibleLinks, accessMode),
        List.of(accessMode),
        findVehicleStopConnectoidLocationOnLinkSegmentFor(transferZone),
        OsmPublicTransportReaderSettings.DEFAULT_CLOSEST_EDGE_SEARCH_BUFFER_DISTANCE_M);
  }

  /**
   * Where a waiting area's stop would go on an access link segment, as the rule that places a stop judges a link, see
   * {@link OsmTransferConnectoidHelper#findVehicleStopConnectoidLocationOnLinkSegment}, within the stop to waiting
   * area search radius
   *
   * @param transferZone of the waiting area
   * @return the connectoid location on an access link segment for an access mode, null when it has none
   */
  private BiFunction<MacroscopicLinkSegment, Mode, VehicleStopConnectoidLocationOnLinkSegment>
      findVehicleStopConnectoidLocationOnLinkSegmentFor(TransferZone transferZone) {
    var connectoidHelper = getTransferConnectoidHelper();
    return (accessLinkSegment, mode) -> connectoidHelper.findVehicleStopConnectoidLocationOnLinkSegment(
        transferZone, accessLinkSegment, mode, getSettings().getStopToWaitingAreaSearchRadiusMeters());
  }

  /**
   * The links a waiting area's stop may go on for an access mode: within the stop to waiting area search radius of the
   * waiting area, compatible with the mode, and, when asked, on its vertical plane when it has a known layer, see
   * {@link #findModeBBoxVerticalLayerIdxCompatibleLinksForTransferZone}
   *
   * @param transferZone of the waiting area
   * @param osmEntityId the OSM id of the waiting area
   * @param osmAccessMode the access mode
   * @param onVerticalLayerOfWaitingAreaOnly when true only links on the waiting area's vertical layer, when false any
   * @return the links, of every layer, null when there are none
   */
  private Collection<MacroscopicLink> findEligibleLinksForWaitingArea(
      TransferZone transferZone, long osmEntityId, String osmAccessMode, boolean onVerticalLayerOfWaitingAreaOnly) {
    Envelope searchBoundingBox = getGeoUtils().createBoundingBox(
        transferZone.getEnvelope(), getSettings().getStopToWaitingAreaSearchRadiusMeters());
    var linksByLayer = onVerticalLayerOfWaitingAreaOnly ?
        findModeBBoxVerticalLayerIdxCompatibleLinksForTransferZone(
            transferZone, osmEntityId, osmAccessMode, searchBoundingBox) :
        findModeBBoxCompatibleLinksForTransferZone(osmAccessMode, searchBoundingBox);
    if(linksByLayer == null || linksByLayer.isEmpty()) {
      return null;
    }
    return linksByLayer.size() == 1 ?
        linksByLayer.values().iterator().next() :
        linksByLayer.values().stream().flatMap(Collection::stream).collect(Collectors.toList());
  }

  /**
   * Verify whether the user mapped a platform's stop location: nominated the OSM way its stop is on, or attached a stop
   * location of one of its connectoids to a waiting area. Such a platform is left as the user mapped it
   *
   * @param transferZone of the platform
   * @param connectoids of the platform
   * @return true when the user mapped it, false otherwise
   */
  private boolean isMappedByUser(TransferZone transferZone, Collection<TransferConnectoid> connectoids) {
    EntityType osmEntityType = PlanitTransferZoneUtils.transferZoneGeometryToOsmEntityType(transferZone.getGeometry());
    long osmEntityId = PlanitOsmUtils.parseOsmId(transferZone);
    return getSettings().hasWaitingAreaNominatedOsmWayForStopLocation(osmEntityId, osmEntityType) ||
        connectoids.stream().map(TransferConnectoid::getReferenceVertex).anyMatch(node -> node.hasExternalId() &&
            getSettings().isOverwriteWaitingAreaOfStopLocation(PlanitOsmUtils.parseOsmId(node)));
  }

  /**
   * The public transport modes registered on a transfer zone that map to a PLANit mode meeting the given condition
   *
   * @param transferZone to collect them for
   * @param modeCondition the PLANit modes to keep
   * @return each OSM mode with the PLANit mode it maps to, in OSM mode order, empty when it has none
   */
  private SortedMap<String, Mode> findPublicTransportModesOf(TransferZone transferZone, Predicate<Mode> modeCondition) {
    var modes = new TreeMap<String, Mode>();
    var osmModes = OsmModeUtils.extractPublicTransportModesFrom(
        PlanitTransferZoneUtils.getRegisteredOsmModesForTransferZone(transferZone));
    if(CollectionUtils.nullOrEmpty(osmModes)) {
      return modes;
    }
    for(String osmMode : osmModes) {
      var modeType = getNetworkToZoningData().getNetworkSettings().getMappedPlanitModeType(osmMode);
      var mode = modeType != null ? getReferenceNetwork().getModes().get(modeType) : null;
      if(mode != null && modeCondition.test(mode)) {
        modes.put(osmMode, mode);
      }
    }
    return modes;
  }

  /**
   * Connect a platform connected in one direction only in the other direction through the vehicle stop connectoids of
   * other platforms of its stop area. For each given mode it is connected in one direction only for, see
   * {@link ZoningConverterUtils#findDirectionsIfConnectedOneWayOnly}, it gains the connectoids of the given platforms
   * that allow the mode and lie within the stop to waiting area search radius of it, as a stop location the reader
   * would match to it, with their access link segments that run the other way at the connectoid, more than
   * {@link ZoningConverterUtils#OPPOSITE_DIRECTION_THRESHOLD_DEGREES} from each direction it is connected in, see
   * {@link LinkSegmentUtils#isAzimuthNearestToMoreThanDegreesFromAll}. The radius keeps a large stop area of several
   * stops from connecting one stop's platform to another's track. No connectoid is added, the existing ones serving
   * more platforms. A platform the user mapped is left as mapped
   * <p>
   * Why: where its refs do not tell the platforms apart, a stop matched to this platform on its platform name may
   * belong to another, and on one-way track a stop on the other direction's platform makes services pass it, reverse
   * and come back. With the others' connectoids of the other direction it reaches both tracks, and the path between
   * stops takes the track the service runs on. For example, of two platforms side by side, one tagged ref=1, the
   * other local_ref=1, both carry platform name 1, and each gains the other's stop position.
   * </p>
   *
   * @param platform to connect
   * @param modes to connect it for
   * @param others platforms of its stop area whose connectoids it may gain
   * @param stopArea the platforms belong to
   * @param reason why the others are taken, for the log
   */
  private void connectPlatformInOtherDirectionThroughOtherPlatforms(
      TransferZone platform,
      Collection<Mode> modes,
      Collection<TransferZone> others,
      TransferZoneGroup stopArea,
      String reason) {
    var connectoidData = getZoningReaderData().getPlanitConverterData().getConnectoidData();
    var connectoids = connectoidData.getConnectoidsByTransferZone(platform);
    if(connectoids == null || connectoids.isEmpty() || isMappedByUser(platform, connectoids)) {
      return;
    }
    var gainedFrom = new TreeSet<String>();
    for(var mode : modes) {
      var connected = ConnectoidUtils.findAccessLinkSegmentsAllowing(
          connectoids, platform, ZoneConnectoidType.PT_VEHICLE_STOP, mode);
      var directions = ZoningConverterUtils.findDirectionsIfConnectedOneWayOnly(connected, mode, getGeoUtils());
      if(directions == null) {
        continue;
      }
      for(var other : others) {
        var otherConnectoids = connectoidData.getConnectoidsByTransferZone(other);
        if(other.equals(platform) || otherConnectoids == null) {
          continue;
        }
        for(var connectoid : new ArrayList<>(otherConnectoids)) {
          if(!connectoid.hasAccessZoneEntry(other, ZoneConnectoidType.PT_VEHICLE_STOP)) {
            continue;
          }
          var entry = connectoid.getAsDirectedAccessZoneEntry(other, ZoneConnectoidType.PT_VEHICLE_STOP);
          var location = connectoid.getReferenceVertex().getPosition().getCoordinate();
          if(PlanitEntityGeoUtils.getDistanceToZone(location, platform, getGeoUtils()) >
              getSettings().getStopToWaitingAreaSearchRadiusMeters()) {
            continue;
          }
          List<LinkSegment> opposite = entry.getAccessLinkSegments().stream()
              .map(LinkSegment.class::cast)
              .filter(segment -> segment.isModeAllowed(mode) &&
                  LinkSegmentUtils.isAzimuthNearestToMoreThanDegreesFromAll(segment, location, directions,
                      ZoningConverterUtils.OPPOSITE_DIRECTION_THRESHOLD_DEGREES, getGeoUtils()))
              .collect(Collectors.toList());
          if(!entry.isModeAllowed(mode) || opposite.isEmpty()) {
            continue;
          }
          getTransferConnectoidHelper().extractTransferConnectoidsForModeLinkSegments(connectoid.getExternalId(),
              platform, mode, connectoid.getReferenceVertex(), opposite, ZoneConnectoidType.PT_VEHICLE_STOP, true,
              false);
          gainedFrom.add(other.getExternalId());
        }
      }
    }
    if(!gainedFrom.isEmpty()) {
      getProfiler().incrementPlatformConnectedThroughOtherPlatformsCounter();
      LOGGER.info(String.format("Platform %s of stop area %s connected in the other direction through the vehicle " +
          "stop connectoids of platforms %s, as %s", platform.getExternalId(), stopArea.getExternalId(),
          String.join(", ", gainedFrom), reason));
    }
  }

  /**
   * Warn of each stop area with inconsistent platform refs, a platform carrying more than one platform name of which
   * another of its platforms carries one too, and connect its platforms in the other direction, for their modes
   * meeting the given condition, through other platforms of the stop area where their refs do not say which platform a
   * stop is at: a platform without a platform name through all the others, a platform carrying an inconsistent name
   * through the others carrying it. A platform with clear refs keeps its connection, a stop matched to the wrong one
   * needing an override. See {@link #connectPlatformInOtherDirectionThroughOtherPlatforms}. A name all its platforms
   * carry alone, such as a stop's number, is not inconsistent
   * <p>
   * Why: a stop is matched to a platform on its platform name first, the names coming from the OSM refs, and else on
   * where it is. Where a platform's refs disagree it carries another platform's number too, and where it has none
   * nothing tells the platforms apart, so the match may take the wrong platform; on one-way track a stop on the other
   * direction's platform makes services pass it, reverse and come back. For example, of two platforms side by side,
   * one tagged ref=1, the other ref=2 and local_ref=1, the second carries both names, so a stop on platform 1 may be
   * matched to it.
   * </p>
   *
   * @param modeCondition the modes of the platforms to connect
   */
  private void connectPlatformsInOtherDirectionThroughOtherPlatforms(Predicate<Mode> modeCondition) {
    for(var stopArea : getZoning().getTransferZoneGroups()) {
      var platforms = new ArrayList<>(stopArea.getTransferZones());
      var carriedFromOthers = new TreeMap<String, SortedSet<String>>();
      for(var platform : platforms) {
        var names = platform.getTransferZonePlatformNames();
        if(names == null || new HashSet<>(names).size() < 2) {
          continue;
        }
        var alsoOnOthers = names.stream()
            .filter(name -> platforms.stream().anyMatch(other -> !other.equals(platform) &&
                other.getTransferZonePlatformNames() != null && other.getTransferZonePlatformNames().contains(name)))
            .collect(Collectors.toCollection(TreeSet::new));
        if(!alsoOnOthers.isEmpty()) {
          carriedFromOthers.put(platform.getExternalId(), alsoOnOthers);
        }
      }
      var inconsistentNames = carriedFromOthers.values().stream()
          .flatMap(Collection::stream)
          .collect(Collectors.toCollection(TreeSet::new));
      if(!inconsistentNames.isEmpty()) {
        LOGGER.warning(String.format("Stop area %s (%s) has inconsistent platform refs (%s), a stop matched on its " +
            "platform name may take another of its platforms", stopArea.getExternalId(), stopArea.getName(),
            carriedFromOthers.entrySet().stream()
                .map(entry -> "platform " + entry.getKey() + " carries " + String.join(", ", entry.getValue()) +
                    ", also on another of its platforms")
                .collect(Collectors.joining("; "))));
      }
      for(var platform : platforms) {
        var modes = findPublicTransportModesOf(platform, modeCondition).values();
        if(modes.isEmpty()) {
          continue;
        }
        var names = platform.getTransferZonePlatformNames();
        if(names == null || names.isEmpty()) {
          connectPlatformInOtherDirectionThroughOtherPlatforms(
              platform, modes, platforms, stopArea, "it has no platform ref");
          continue;
        }
        var ownInconsistent = names.stream().filter(inconsistentNames::contains).collect(Collectors.toSet());
        if(!ownInconsistent.isEmpty()) {
          connectPlatformInOtherDirectionThroughOtherPlatforms(platform, modes, platforms.stream()
              .filter(other -> other.getTransferZonePlatformNames() != null &&
                  !Collections.disjoint(other.getTransferZonePlatformNames(), ownInconsistent))
              .collect(Collectors.toList()), stopArea, "its platform refs are inconsistent with theirs");
        }
      }
    }
  }

  /**
   * Connect a platform connected in one direction only in the other direction too. For each given mode it is one for,
   * with the directions it is connected in, see {@link ZoningConverterUtils#findDirectionsIfConnectedOneWayOnly}, the
   * rule that places a stop looks for track running opposite near the platform, on any vertical layer, see
   * {@link ZoningConverterUtils#findVehicleStopConnectoidLinkOppositeTo}, and a connectoid is made on the link it
   * finds, as for a platform without a stop position, so the platform keeps its connectoid and has one in each
   * direction. A platform whose access link the user nominated, or with a stop location the user attached to a waiting
   * area, is left as the user mapped it
   * <p>
   * Why: a platform often has a stop position mapped on one track only. Where each track runs one way, the vehicles of
   * the other direction could then only reach it by going round. For example, a platform between two one-way tracks
   * with its stop position on one of them gets a connectoid on the other as well. The vertical layer is not enforced,
   * as the platform is tied to its level by its own connectoid already and the layer tags of platforms and their
   * tracks often disagree, such as a platform tagged layer=-2 between tracks tagged level=-2 only.
   * </p>
   *
   * @param transferZone of the platform
   * @param modes to connect it for, each OSM mode with the PLANit mode it maps to
   */
  private void connectPlatformInOtherDirection(TransferZone transferZone, SortedMap<String, Mode> modes) {
    var connectoids =
        getZoningReaderData().getPlanitConverterData().getConnectoidData().getConnectoidsByTransferZone(transferZone);
    if(connectoids == null || connectoids.isEmpty() || isMappedByUser(transferZone, connectoids)) {
      return;
    }
    long osmEntityId = PlanitOsmUtils.parseOsmId(transferZone);
    for(var mode : modes.entrySet()) {
      String osmAccessMode = mode.getKey();
      var accessMode = mode.getValue();
      var accessModeType = accessMode.getPredefinedModeType();
      var connected = ConnectoidUtils.findAccessLinkSegmentsAllowing(
          connectoids, transferZone, ZoneConnectoidType.PT_VEHICLE_STOP, accessMode);
      var directions = ZoningConverterUtils.findDirectionsIfConnectedOneWayOnly(connected, accessMode, getGeoUtils());
      if(directions == null) {
        continue;
      }

      /* candidates on any vertical layer */
      var eligibleLinks = findEligibleLinksForWaitingArea(transferZone, osmEntityId, osmAccessMode, false);
      if(eligibleLinks == null) {
        continue;
      }
      double buffer = OsmPublicTransportReaderSettings.DEFAULT_CLOSEST_EDGE_SEARCH_BUFFER_DISTANCE_M;
      double maxMeters = ZoningConverterUtils.findMetersFromWaitingAreaCentreToNearestAccessNode(
          transferZone.getGeometry(true), connected, getGeoUtils()) + buffer;
      var otherDirection = ZoningConverterUtils.findVehicleStopConnectoidLinkOppositeTo(
          directions,
          getTransferConnectoidHelper().findAccessLinkSegmentsForWaitingAreaOnLinks(
              transferZone, eligibleLinks, accessMode),
          accessMode,
          findVehicleStopConnectoidLocationOnLinkSegmentFor(transferZone),
          buffer,
          maxMeters,
          getGeoUtils());
      if(otherDirection == null) {
        continue;
      }

      /* the vertical layer is tolerated here too, as in the search for the link */
      var networkLayer = getReferenceNetwork().getLayerByPredefinedModeType(accessModeType);
      boolean added =
          getTransferConnectoidHelper().extractTransferConnectoidsForStandAloneTransferZoneByAccessLinkSegments(
              osmEntityId,
              transferZone.getGeometry(),
              otherDirection.second(),
              transferZone,
              accessModeType,
              getSettings().getStopToWaitingAreaSearchRadiusMeters(),
              networkLayer,
              true,
              false);
      if(!added) {
        continue;
      }
      getProfiler().incrementPlatformConnectedInOtherDirectionCounter();
      if(getTransferZoneHelper().isVerticalLayerCompatible(transferZone, networkLayer, otherDirection.first(), true)) {
        LOGGER.info(String.format("Platform %s (mode: %s) connected in one direction only, connectoid added on OSM " +
            "way %s in the other direction", transferZone.getExternalId(), osmAccessMode,
            otherDirection.first().getExternalId()));
      }else{
        LOGGER.warning(String.format("Platform %s (mode: %s) connected in one direction only, connectoid added on " +
            "OSM way %s in the other direction to support both directions, its vertical layer differing from the " +
            "platform's (layer/level tags inconsistent), tolerated", transferZone.getExternalId(), osmAccessMode,
            otherDirection.first().getExternalId()));
      }
    }
  }

  /**
   * Connect every platform connected in one direction only for a mode meeting the given condition in the other
   * direction too, see {@link #connectPlatformInOtherDirection}. Done once every platform has its connectoids, as a
   * platform may get them from several stop positions in turn
   *
   * @param modeCondition the modes of the platforms to connect
   */
  private void connectPlatformsInOtherDirection(Predicate<Mode> modeCondition) {
    var planitData = getZoningReaderData().getPlanitConverterData();
    for(var osmEntityType : List.of(EntityType.Node, EntityType.Way)) {
      for(var transferZone : new ArrayList<>(planitData.getTransferZonesByOsmId(osmEntityType))) {
        var modes = findPublicTransportModesOf(transferZone, modeCondition);
        if(!modes.isEmpty()) {
          connectPlatformInOtherDirection(transferZone, modes);
        }
      }
    }
  }

  /** Find all links that are within the given search bounding box and are mode compatible, whatever their vertical
   * layer
   *
   * @param eligibleOsmMode mode the links should support
   * @param searchBoundingBox to use
   * @return the links found by network layer, null when there are none
   */
  private Map<MacroscopicNetworkLayer, Collection<MacroscopicLink>> findModeBBoxCompatibleLinksForTransferZone(
      String eligibleOsmMode, Envelope searchBoundingBox) {
    /* match links spatially */
    Map<MacroscopicNetworkLayer, Collection<MacroscopicLink>> spatiallyMatchedLinksByLayer =
        getZoningReaderData().getPlanitConverterData().findLinksSpatially(searchBoundingBox);
    if(spatiallyMatchedLinksByLayer == null || spatiallyMatchedLinksByLayer.isEmpty()) {
      return null;
    }

    /* filter based on mode compatibility */
    var modeAndSpatiallyCompatibleLinksByLayer = getPtModeHelper().filterModeCompatibleLinks(
        Collections.singleton(eligibleOsmMode), spatiallyMatchedLinksByLayer, false /*only exact matches allowed */);
    if(CollectionUtils.nullOrEmpty(modeAndSpatiallyCompatibleLinksByLayer.values())) {
      return null;
    }
    return modeAndSpatiallyCompatibleLinksByLayer;
  }

  /** Find all links that are within the given search bounding box, are mode compatible, and have a matching
   * vertical layer index, i.e., reside on the same vertical plane (if the zone has a known layer)
   *
   * @param transferZone the transferZone created based on the underlying OSM entity
   * @param osmEntityId the osm id of the waiting area
   * @param eligibleOsmMode mode supported by the waiting area
   * @param searchBoundingBox to use
   * @return all links that are deemed accessible for this waiting area
   */
  private Map<MacroscopicNetworkLayer, Collection<MacroscopicLink>>
  findModeBBoxVerticalLayerIdxCompatibleLinksForTransferZone(
      TransferZone transferZone, Long osmEntityId, String eligibleOsmMode, Envelope searchBoundingBox) {

    var modeAndSpatiallyCompatibleLinksByLayer =
        findModeBBoxCompatibleLinksForTransferZone(eligibleOsmMode, searchBoundingBox);
    if(modeAndSpatiallyCompatibleLinksByLayer == null) {
      return null;
    }

    /* filter based on vertical layer index compatibility */
    var modeSpatiallyAndVerticalPlaneCompatibleLinks =
        getTransferZoneHelper().filterVerticalLayerCompatibleLinks(
            transferZone, modeAndSpatiallyCompatibleLinksByLayer, true);
    if(CollectionUtils.nullOrEmpty(modeSpatiallyAndVerticalPlaneCompatibleLinks.values())) {
      return null;
    }
    
    return modeSpatiallyAndVerticalPlaneCompatibleLinks;
  }

  /** find links that are within the given search bounding box and are mode compatible with the given reference modes.
   * If more links are found than maxMatches, reduce the results to the closest maxMatches. We also make sure that in
   * case multiple matches are allowed we only select multiple links if they represent parallel train lines.
   * 
   * @param stationEntity osm station entity
   * @param transferZone to find accessible links for
   * @param referenceOsmMode station mode that should be supported by the links
   * @param searchBoundingBox search area to identify links spatially
   * @param maxMatches number of matches at most that is allowed (typically only higher than 1 for train stations)
   * @return found links most likely to be accessible by the station
   */
  private TreeSet<MacroscopicLink> findStopLocationLinksForStation(
      OsmEntity stationEntity, TransferZone transferZone, String referenceOsmMode, Envelope searchBoundingBox,
      Integer maxMatches){

    Map<MacroscopicNetworkLayer, Collection<MacroscopicLink>> dirModeSpatiallyCompatibleLinksByLayer =
        findModeBBoxVerticalLayerIdxCompatibleLinksForTransferZone(
            transferZone, stationEntity.getId(), referenceOsmMode, searchBoundingBox);
    if(dirModeSpatiallyCompatibleLinksByLayer == null || dirModeSpatiallyCompatibleLinksByLayer.isEmpty()){
      return null;
    }

    var flattenedDirModeSpatiallyCompatibleLinks = dirModeSpatiallyCompatibleLinksByLayer.size() == 1 ?
        dirModeSpatiallyCompatibleLinksByLayer.values().iterator().next() :
        dirModeSpatiallyCompatibleLinksByLayer.values().stream().flatMap(
            Collection::stream).collect(Collectors.toList());

    /* #matches compatibility */
    TreeSet<MacroscopicLink> chosenLinksForStopLocations = new TreeSet<>();
    {
      var idealAccessResult = findMostAppropriateVehicleStopConnectoidLinkForWaitingArea(
          transferZone, referenceOsmMode, flattenedDirModeSpatiallyCompatibleLinks);
      var idealAccessLink = idealAccessResult==null ? null : idealAccessResult.first();
      if(idealAccessLink==null) {
        LOGGER.severe(String.format(
                "DISCARD No appropriate link could be found from selection of eligible closeby OSM ways [%s] when " +
                    "finding stop locations for station %s, this should not happen, as a workaround, consider " +
                    "excluding this stop",
            flattenedDirModeSpatiallyCompatibleLinks.stream().map(ExternalIdAble::getExternalId).collect(
                Collectors.joining(",")), transferZone.getExternalId()));
        return null;
      }
      
      if(maxMatches==1) {
        
        /* road-based station would require single match to link, e.g. bus station */
        chosenLinksForStopLocations.add(idealAccessLink);
        
      }else if(maxMatches>1) {

        /* multiple matches allowed, indicating we are searching for parallel platforms -> use closest match to
         * establish a virtual line from station to this link's closest intersection point
         * and use it to identify other links that intersect with this virtual line, these are our parallel platforms */
        LineSegment stationToClosestPointOnClosestLinkSegment;
       
        /* create virtual line passing through station and closest link's geometry, extended to eligible distance */
        if(Osm4JUtils.getEntityType(stationEntity) == EntityType.Node) {
          Coordinate closestCoordinate = OsmNodeUtils.findClosestProjectedCoordinateTo(
              (OsmNode)stationEntity, idealAccessLink.getGeometry(), getGeoUtils());
          Point osmStationLocation = PlanitJtsUtils.createPoint(OsmNodeUtils.createCoordinate((OsmNode)stationEntity));
          stationToClosestPointOnClosestLinkSegment = PlanitJtsUtils.createLineSegment(
              osmStationLocation.getCoordinate(),closestCoordinate);
        }else if(Osm4JUtils.getEntityType(stationEntity) == EntityType.Way) {
          stationToClosestPointOnClosestLinkSegment = OsmWayUtils.findMinimumLineSegmentBetween(
                  (OsmWay)stationEntity, idealAccessLink.getGeometry(),
              getZoningReaderData().getOsmConverterData().getOsmNodeData().getRegisteredOsmNodes(), getGeoUtils());
        }else {
          throw new PlanItRunTimeException("Unknown entity type %s for osm station encountered, this should " +
              "not happen", Osm4JUtils.getEntityType(stationEntity));
        }

        final LineSegment interSectionLineSegment = getGeoUtils().createExtendedLineSegment(
            stationToClosestPointOnClosestLinkSegment,
            getSettings().getStationToParallelTracksSearchRadiusMeters(),
            true,
            true);
        final Geometry virtualInterSectionGeometryForParallelTracks =
            PlanitJtsUtils.createLineString(
                interSectionLineSegment.getCoordinate(0),interSectionLineSegment.getCoordinate(1));
        
        /* find all links of compatible modes that intersect with virtual line reflecting parallel accessible
        (train) tracks eligible to create a platform for */
        for(var link : flattenedDirModeSpatiallyCompatibleLinks) {
          if( link.getGeometry().intersects(virtualInterSectionGeometryForParallelTracks)) {
            /* intersect so still possible */
            final LinearLocation closestLinkLinearLocation =
                getGeoUtils().getClosestGeometryExistingCoordinateToProjectedLinearLocationOnLineString(
                    transferZone.getGeometry(), link.getGeometry());
            final var closestLinkLocation = closestLinkLinearLocation.getCoordinate(link.getGeometry());
            final double distanceStationToPotentialAccessLink =
                getGeoUtils().getClosestDistanceInMeters(closestLinkLocation, transferZone.getGeometry());
            if(distanceStationToPotentialAccessLink < getSettings().getStationToWaitingAreaSearchRadiusMeters()) {
              /* within distance set, so valid */
              chosenLinksForStopLocations.add(link);  
            }
          }
        }
      }else {
        LOGGER.severe(String.format("Invalid number of maximum matches %d provided when finding stop location links " +
            "for station %d",maxMatches, stationEntity.getId()));
        return null;
      }        
    }  
    
    if(chosenLinksForStopLocations.isEmpty()) {
      /* cannot happen because at least the closestLinkForStopLocation we know exists should be found here */
      throw new PlanItRunTimeException("No links could be identified from virtual line connecting station to " +
          "closest by point on closest link for osm station %d, this should not happen", stationEntity.getId());
    }
    
    return chosenLinksForStopLocations;
  }

  /**
   * Try to extract a station from the entity. When no existing platforms/stop_positions are found nearby, they are
   * created for this station, as it then represents platform(s), station, and potentially stop_positions. When existing
   * platforms/stop_positions are found, the station is likely a legacy tag not yet properly added to an existing
   * stop_area, or the tagging only provides platforms without a stop_area. Either way, the station is then discarded,
   * since appropriate infrastructure is already available.
   *
   * @param osmStation                to identify non stop_area station for
   * @param eligibleOsmModes          to consider
   * @param eligibleSearchBoundingBox the search area to see if more detailed and related existing infrastructure
   *                                  can be found that is expected to be conected to the station
   * @param suppressWarnings          suppress warnings when true
   */
  private void processLandBasedStationNotPartOfStopArea(
      OsmEntity osmStation,
      Collection<String> eligibleOsmModes,
      Envelope eligibleSearchBoundingBox,
      boolean suppressWarnings){

    /* mark as processed */
    Map<String,String> tags = OsmModelUtil.getTagsAsMap(osmStation);    
    OsmPtVersionScheme ptVersion = isActivatedPublicTransportInfrastructure(tags);

    /* eligible modes for station, must at least support one or more mapped modes */
    Set<TransferZone> matchedTransferZones = new HashSet<>();
    Collection<TransferZone> potentialTransferZones =
        getZoningReaderData().getPlanitConverterData().getTransferZonesSpatially(eligibleSearchBoundingBox);
    if(potentialTransferZones != null && !potentialTransferZones.isEmpty()) {          
            
      /* find potential matched transfer zones based on mode compatibility while tracking group memberships,
      for groups with multiple members we enforce exact mode compatibility and do not allow for pseudo
      compatibility (yet) */
      Set<TransferZoneGroup> potentialTransferZoneGroups =
          getTransferZoneGroupHelper().findModeCompatibleTransferZoneGroups(
              eligibleOsmModes, potentialTransferZones, false /* exact mode compatibility */);
      if(potentialTransferZoneGroups!=null && !potentialTransferZoneGroups.isEmpty()) {
        /* find transfer group and zone match(es) based on proximity -> then process accordingly */

        /* when part of one or more transfer zone groups -> find transfer zone group with closest by transfer zone
         * then update all transfer zones within that group with this station information...
         * (in case multiple stations are close together we only want to update the right one).
         */
        TransferZone closestZone = PlanitTransferZoneUtils.findTransferZoneClosestByTransferGroup(
            osmStation,
            potentialTransferZoneGroups,
            getZoningReaderData().getOsmConverterData().getOsmNodeData().getRegisteredOsmNodes(),
            suppressWarnings,
            getGeoUtils());
        Set<TransferZoneGroup> groups = closestZone.getTransferZoneGroups();
        groups.stream().sorted(Comparator.comparing(TransferZoneGroup::getId)).forEach( group -> {
          TransferZoneGroupHelper.updateTransferZoneGroupName(group, osmStation, tags);
          for(TransferZone zone : group.getTransferZones()) {
            PlanitTransferZoneUtils.updateTransferZoneOverArchingNameIfAbsent(zone, tags);
            matchedTransferZones.add(zone);
          }
        });
          
      }else {
        
        /* try finding stand-alone transfer zones that are pseudo mode compatible instead, i.e., we are less strict
        at this point */
        // todo consider modeless transferzone matches if we do not find a match but there exist a modeless
        //  transferzone we should find (not yet supported)
        Set<TransferZone> modeCompatibleTransferZones = getTransferZoneHelper().filterModeCompatibleTransferZones(
            eligibleOsmModes, potentialTransferZones, true /* allow pseudo mode compatibility*/, false);
        if(modeCompatibleTransferZones != null && !modeCompatibleTransferZones.isEmpty()){
          for(TransferZone zone : modeCompatibleTransferZones) {
            PlanitTransferZoneUtils.updateTransferZoneOverArchingNameIfAbsent(zone, tags);
            matchedTransferZones.add(zone);
          }        
        }    
      }
    }
                
    if(matchedTransferZones.isEmpty()) {
      /* create a new station with transfer zones and connectoids based on the stations eligible modes (if any) 
       * it is however possible that we found no matches because the station represents only unmapped modes, e.g. ferry 
       * in which case we can safely skip*/
      if(!eligibleOsmModes.isEmpty()) {
                
        /* * 
         * station with eligible (OSM)  modes
         * --> extract a new station including dummy transfer zones and connectoids 
         * */
        extractStandAloneStation(osmStation, tags, suppressWarnings, getGeoUtils());
      }             
    }else if(LOGGER.getLevel() == Level.FINE){            
      String transferZonesExternalId = matchedTransferZones.stream().map(ExternalIdAble::getExternalId).collect(
          Collectors.toSet()).toString();
      LOGGER.fine(String.format(
          "Station %d mapped to platform/pole(s) %s",osmStation.getId(), transferZonesExternalId));
    }        
  }

  /**
   * process remaining unprocessed stations of a particular type that are not part of any stop_area. This means the
   * station reflects both a transfer zone and an implicit stop_position at the nearest viable node if it cannot be
   * mapped to a nearby platform/stop_area
   *
   * @param unprocessedStations stations to process
   * @param type of the stations
   */  
  private void processStationsNotPartOfStopArea(
      Set<OsmEntity> unprocessedStations, EntityType type, OsmPtVersionScheme ptVersion) {

    if(unprocessedStations != null) {
      unprocessedStations.stream().sorted(Comparator.comparing(OsmEntity::getId)).forEach( osmStation ->{

        var tags = OsmModelUtil.getTagsAsMap(osmStation);

        /* suppress warnings in case we cannot create a station that lies outside the bounding area */
        boolean outsideBoundingArea = !getProjectedBoundingAreaHelper().fallsWithinSpatiallyEligibleBoundingArea(
            osmStation, type, tags, getZoningReaderData().getOsmConverterData().getOsmNodeData());
        boolean suppressWarnings = outsideBoundingArea;

        /* mode compatibility check */
        var modeResult = getPtModeHelper().collectPublicTransportModesFromPtEntity(
                osmStation, tags, OsmModeUtils.identifyPtv1DefaultMode(osmStation.getId(), tags, true));
        if(!OsmModeUtils.hasMappedPlanitMode(modeResult)){
          return;
        }
        Collection<String> eligibleOsmModes = modeResult.first();

        /* special case - when a ferry terminal is marked as a station, we process it as a stand-alone ferry terminal
         * rather than a station... */
        if(OsmPtv1Tags.isFerryTerminal(tags) || OsmWaterModeTags.supportsAnyPtv2WaterModeAccess(tags)){
          // delegate as ferry terminal to be processed later
          postponeTransferInfrastructureWaterProcessing(osmStation, tags);
        }
        /* regular station processing */
        else {

          Envelope boundingBox = OsmBoundingAreaUtils.createBoundingBoxForOsmEntity(
              osmStation,
              getSettings().getStationToWaitingAreaSearchRadiusMeters(),
              getZoningReaderData().getOsmConverterData().getOsmNodeData().getRegisteredOsmNodes(),
              getGeoUtils());
          if (boundingBox != null) {

            /* process based on bounding box */
            processLandBasedStationNotPartOfStopArea(osmStation, eligibleOsmModes, boundingBox, suppressWarnings);

            /* profile */
            switch (ptVersion) {
              case VERSION_1:
                getProfiler().incrementOsmPtv1TagCounter(OsmPtv1Tags.STATION);
                break;
              case VERSION_2:
                getProfiler().incrementOsmPtv2TagCounter(OsmPtv1Tags.STATION);
                break;
              default:
                LOGGER.severe(String.format("Unknown Pt version found %s when processing station %s not part of a " +
                    "stop_area", osmStation.getId(), ptVersion.toString()));
                break;
            }

          }
        }
        getZoningReaderData().getOsmConverterData().removeUnproccessedStation(ptVersion, osmStation);

      });
    }
  }

  /**
   * process any remaining unprocessed stations that are not part of any stop_area. This means the station reflects
   * both a transfer zone and an implicit stop_position at the nearest viable node
   *
   */
  private void processStationsNotPartOfStopArea() {
    OsmZoningReaderOsmData osmData = getZoningReaderData().getOsmConverterData();

    /* Ptv1 node station */
    if(!osmData.getUnprocessedPtv1Stations(EntityType.Node).isEmpty()) {
      Set<OsmEntity> unprocessedStations = new HashSet<>(osmData.getUnprocessedPtv1Stations(EntityType.Node).values());
      processStationsNotPartOfStopArea(unprocessedStations, EntityType.Node, OsmPtVersionScheme.VERSION_1);
    }
    /* Ptv1 way station */
    if(!osmData.getUnprocessedPtv1Stations(EntityType.Way).isEmpty()) {
      Set<OsmEntity> unprocessedStations = new HashSet<>(osmData.getUnprocessedPtv1Stations(EntityType.Way).values());
      processStationsNotPartOfStopArea(unprocessedStations, EntityType.Way, OsmPtVersionScheme.VERSION_1);
    }
    /* Ptv2 node station */    
    if(!osmData.getUnprocessedPtv2Stations(EntityType.Node).isEmpty()) {
      Set<OsmEntity> unprocessedStations = new HashSet<>(osmData.getUnprocessedPtv2Stations(EntityType.Node).values());
      processStationsNotPartOfStopArea(unprocessedStations, EntityType.Node, OsmPtVersionScheme.VERSION_2);            
    }
    /* Ptv2 way station */    
    if(!osmData.getUnprocessedPtv2Stations(EntityType.Way).isEmpty()) {
      Set<OsmEntity> unprocessedStations = new HashSet<>(osmData.getUnprocessedPtv2Stations(EntityType.Way).values());
      processStationsNotPartOfStopArea(unprocessedStations, EntityType.Way, OsmPtVersionScheme.VERSION_2);
    }       
  }

  /**
   * process unprocessed ferry terminal that is in Ptv1 tagging that is not part of any stop_area.
   * This assumes the ferry terminal reflects both the transfer zone explicit stop_position on its node
   *
   * @param osmFerryTerminal     to process
   * @param transferZoneType this stop represents
   * @param suppressWarnings when true suppress warning
   * @return created new transfer zone, null otherwise
   */
  private TransferZone processStandAlonePtv1FerryTerminal(
      OsmEntity osmFerryTerminal, TransferZoneType transferZoneType, boolean suppressWarnings) {
    var tags = OsmModelUtil.getTagsAsMap(osmFerryTerminal);

    TransferZone ferryTransferZone = null;
    var defaultMode = OsmWaterModeTags.FERRY;
    var entityType = Osm4JUtils.getEntityType(osmFerryTerminal);
    if(entityType.equals(EntityType.Node)){

      ferryTransferZone = findUserOverwrittenWaitingAreaForFerryTerminal(osmFerryTerminal, tags);
      if(ferryTransferZone != null){
        getTransferConnectoidHelper().extractTransferConnectoidsForMode(
            (OsmNode) osmFerryTerminal,
            true /* terminal is stop position*/,
            ferryTransferZone,
            getNetworkToZoningData().getNetworkSettings().getMappedPlanitModeType(defaultMode),
            ZoneConnectoidType.PT_VEHICLE_STOP,
            suppressWarnings);
      }else{
        /* not overwritten, or not properly overwritten, proceed */
        boolean terminalOnNetworkNode = hasNetworkLayersWithActiveOsmNode(osmFerryTerminal.getId());
        if(terminalOnNetworkNode) {
          /* transfer zone + connectoid */
          ferryTransferZone = getTransferZoneHelper().createAndRegisterTransferZoneWithConnectoidsAtOsmNode(
              (OsmNode) osmFerryTerminal, tags, defaultMode, transferZoneType, ZoneConnectoidType.PT_VEHICLE_STOP);
        }else /*if(!suppressWarnings)*/ {
          /* transfer zone without connectoid as it may be nearby tagged separately, postpone */
          ferryTransferZone = getTransferZoneHelper().createAndRegisterTransferZoneWithoutConnectoidsSetAccessModes(
              osmFerryTerminal,
              tags,
              TransferZoneType.PLATFORM,
              new TreeSet<>(Collections.singleton(defaultMode)));
        }
      }
    }else if(entityType.equals(EntityType.Way)){
      throw new PlanItRunTimeException("(PTv2 like) ferry terminal OSM way (%d) encountered while expecting PTV1 " +
          "ferry terminal as node, this shouldn't happen", osmFerryTerminal.getId());
    }
    return ferryTransferZone;
  }

  /**
   * Process a remaining ferry terminal not processed regularly, as it does not conform or is not part of a relation.
   * <p>
   *   Ferry terminals that are platforms are kept out of regular platform processing, as they behave somewhat like
   *   stations and halts: they may intersect with the ferry infrastructure, and need special treatment for the various
   *   combinations and tagging issues that exist
   * </p>
   *
   * @param osmFerryTerminal     to process
   * @param tags of terminal
   * @param suppressWarnings when true suppress warning
   * @return created new transfer zone or attached to existing one successfully, false otherwise
   */
  private TransferZone processStandAlonePtv2LikeFerryTerminal(
      OsmEntity osmFerryTerminal, Map<String, String> tags, boolean suppressWarnings) {

    // OSM way or node representing ferry terminal platform (and/or combined stop position) either tagged or not
    // tagged as such in PTv2. Such a situation would have been delegated from the Ptv1 ferry terminal processing
    // or identified during regular Ptv2 platform processing and postponed to now.
    // this is a platform either with the ferry route attached, or a nearby stop position.

    var entityType = Osm4JUtils.getEntityType(osmFerryTerminal);
    TransferZone ferryTransferZone = null;
    var defaultMode = OsmWaterModeTags.FERRY;

    // either way we will now need a platform in the form of a transfer zone
    ferryTransferZone = getTransferZoneHelper().createAndRegisterTransferZoneWithoutConnectoidsSetAccessModes(
            osmFerryTerminal,
            tags,
            TransferZoneType.PLATFORM,
            new TreeSet<>(Collections.singleton(defaultMode)));

    // either this terminal is attached to the network or not. If it is, we treat that location as the stop position
    // if it is a node. If it is a way that intersects with ferry routes (one or more times) it does not mean this is a
    // stop location and no connectoids should be created yet. It may well be that those points of intersection are
    // tagged as stop locations separately in which case they will be processed later and converted to
    // stop locations which will try and connect to this platform themselves. If not, then this remains incomplete
    // and we will revisit after stop locations have been processed.
    if (EntityType.Node.equals(entityType) && hasNetworkLayersWithActiveOsmNode(osmFerryTerminal.getId())) {
      /* transfer zone + connectoid at point of intersection */
      getTransferConnectoidHelper().createAndRegisterTransferConnectoidsOnTopOfTransferZone(
          String.valueOf(osmFerryTerminal.getId()),
          ferryTransferZone,
          (OsmNode) osmFerryTerminal,
          getReferenceNetwork().getLayerByPredefinedModeType(PredefinedModeType.FERRY),
          PredefinedModeType.FERRY,
          ZoneConnectoidType.PT_VEHICLE_STOP);
    } else if (EntityType.Way.equals(entityType)){
      // postpone connectoid creation further, either it has stop positions and if not it remains incomplete and we
      //deal with it last
    }
    return ferryTransferZone;
  }

  /**
   * Given a ferry stop location and the mode (ferry) to use, construct a new link and link segments attaching the
   * ferry terminal location to the nearest ferry route (within acceptable search radius), at the closest existing node
   * of the closest existing ferry link.
   *
   * @param osmFerryStopLocation to use
   * @param osmEntityId id of Osm entity used for this location (may not be a node)
   * @param osmMode mode to apply
   * @param suppressLogging when true suppress logging, false otherwise
   * @return true when success, false otherwise
   */
  private boolean connectDanglingFerryStopToNearbyFerryRoute(
      Point osmFerryStopLocation, long osmEntityId, String osmMode, boolean suppressLogging) {

    var maxSearchRadius = getSettings().getFerryStopToFerryRouteSearchRadiusMeters();

    /* find closest ferry link to ferry terminal */
    var planitWaterMode = getReferenceNetwork().getModes().get(
        getNetworkToZoningData().getNetworkSettings().getWaterwaySettings().getMappedPlanitWaterMode(osmMode));
    var networkLayer = this.getReferenceNetwork().getLayerByMode(planitWaterMode);
    var boundingBox = getGeoUtils().createBoundingBox(osmFerryStopLocation.getEnvelopeInternal(), maxSearchRadius);
    Collection<MacroscopicLink> spatiallyMatchedLinks =
        getZoningReaderData().getPlanitConverterData().findLinksSpatially(networkLayer, boundingBox);
    spatiallyMatchedLinks.removeIf(l -> !l.isModeAllowedOnAnySegment(planitWaterMode));
    if(spatiallyMatchedLinks.isEmpty()){
      if(!suppressLogging) {
        LOGGER.warning(String.format("DISCARD: Dangling ferry stop %d, no mode compatible OSM ways within %.2fm " +
                        "found",
                osmEntityId, maxSearchRadius));
      }
      return false;
    }

    var closestLinkWithDistance = PlanitEntityGeoUtils.findPlanitEntityClosest(
        osmFerryStopLocation.getCoordinate(), spatiallyMatchedLinks, maxSearchRadius, suppressLogging, getGeoUtils());
    if(closestLinkWithDistance == null || closestLinkWithDistance.anyIsNull()){
      return false;
    }

    /* create network node at ferry terminal location + find closest node on chosen ferry link */
    var ferryStopNode = PlanitOsmNetworkLayerUtils.createPopulateAndRegisterNode(
        osmFerryStopLocation, networkLayer, getNetworkToZoningData().getNetworkLayerData(networkLayer));
    var closestNodeWithDistance = PlanitEntityGeoUtils.findPlanitEntityClosest(
        osmFerryStopLocation.getCoordinate(),
        Set.<Node>of(closestLinkWithDistance.first().getNodeA(), closestLinkWithDistance.first().getNodeB()),
        Double.MAX_VALUE,
        suppressLogging,
        getGeoUtils());

    /* create new ferry link to attach to ferry network */
    var lineString = PlanitJtsUtils.createLineString(
        osmFerryStopLocation.getCoordinate(), closestNodeWithDistance.first().getPosition().getCoordinate());
    var ferryLink = PlanitOsmNetworkLayerUtils.createPopulateAndRegisterLink(
        ferryStopNode,
        closestNodeWithDistance.first(),
        lineString,
        networkLayer,
        null,
        "dummy-ferry-link",
        getGeoUtils());
    // make sure it is findable from now on in OSM parsing context
    getZoningReaderData().getPlanitConverterData().addLinkToSpatiallyIndexed(networkLayer, ferryLink);

    /* create new ferry link segments */
    String waterWayKey = OsmWaterwayTags.ROUTE;
    String waterWayValue = OsmWaterwayTags.FERRY;
    var linkSegmentType = getReferenceNetwork().getDefaultLinkSegmentTypeByOsmTag(
        waterWayKey, waterWayValue).get(networkLayer);
    var speedLimit =
        getNetworkToZoningData().getNetworkSettings().getWaterwaySettings().getDefaultSpeedLimitByOsmWaterwayType(
            waterWayValue);
    var lanes = getNetworkToZoningData().getNetworkSettings().getDefaultLanesPerDirection(
        waterWayKey, Map.of(waterWayKey, waterWayValue));
    /* a->b */
    PlanitOsmNetworkLayerUtils.createPopulateAndRegisterLinkSegment(
        ferryLink, true /* A->B */, linkSegmentType, speedLimit, lanes, networkLayer);
    /* b->a */
    PlanitOsmNetworkLayerUtils.createPopulateAndRegisterLinkSegment(
        ferryLink, false /* B->A */, linkSegmentType, speedLimit, lanes, networkLayer);

    return true;
  }

  /**
   * process any remaining unprocessed Ptv1 ferry terminals that are not part of any stop_area. Such a ferry terminal
   * generally reflects both the transfer zone and stop position in a single node, and lacks the public_transport=x
   * key. So both stop position and transfer zone are constructed from the single node. A way is ignored here, and
   * treated later as an incomplete Ptv2 tagged ferry terminal, with the Ptv2 ones
   */
  private void processPtv1FerryTerminalsNotPartOfStopArea() {
    OsmZoningReaderOsmData osmData = getZoningReaderData().getOsmConverterData();

    var processedTerminals = new LinkedList<OsmEntity>();
    osmData.getUnprocessedFerryTerminals().forEach(
        (type, unprocessedFerryTerminals) ->
            unprocessedFerryTerminals.forEach( (osmId, unprocessedFerryTerminal) ->{

          if(type.equals(EntityType.Way)){
            // PTV2, or PTV1 with explicit geometry that will be treated as incomplete PTV2 as it
            // is functionally the same
            return;
          }

          var tags = OsmModelUtil.getTagsAsMap(unprocessedFerryTerminal);
          if(OsmPtVersionSchemeUtils.isCompatibleWith(OsmPtVersionScheme.VERSION_2,tags)){
            // explicitly tagged as Ptv2, treat separately because stop position and platform are likely separate
            // entities despite not being part of stop area (which is allowed). Treat in Ptv2 version of
            // ferry terminal parsing
            return;
          }

          /* suppress warnings in case we cannot create a terminal that lies outside the bounding area */
          boolean outsideBoundingArea = !getProjectedBoundingAreaHelper().fallsWithinSpatiallyEligibleBoundingArea(
              unprocessedFerryTerminal, type, tags, getZoningReaderData().getOsmConverterData().getOsmNodeData());
          boolean suppressWarnings = outsideBoundingArea;

          TransferZoneType ptv1TransferZoneType =
              PlanitTransferZoneUtils.extractTransferZoneTypeFromPtv1Tags(
                  unprocessedFerryTerminal, OsmModelUtil.getTagsAsMap(unprocessedFerryTerminal));
          processStandAlonePtv1FerryTerminal(unprocessedFerryTerminal, ptv1TransferZoneType, suppressWarnings);
          getProfiler().incrementOsmPtv1TagCounter(OsmTags.FERRY_TERMINAL);
          processedTerminals.add(unprocessedFerryTerminal);
        }));

    processedTerminals.forEach( processedFerryTerminal ->
            getZoningReaderData().getOsmConverterData().removeUnprocessedFerryTerminal(processedFerryTerminal));
  }

  /**
   * Process remaining ferry terminals that are Ptv2 like (have a platform geometry directly adjacent to a route or
   * nearby) but were not processed regularly, as they do not conform
   * <p>
   *   Had they also been tagged as regular platforms, they would have been processed earlier in the standard way. So
   *   either they are not tagged fully or adequately, or they represent a stop position of a nearby platform but are
   *   not part of an explicit area
   * </p>
   */
  private void processPtv2LikeFerryTerminalsNotPartOfStopArea() {
    OsmZoningReaderOsmData osmData = getZoningReaderData().getOsmConverterData();

    var processedTerminals = new LinkedList<OsmEntity>();
    osmData.getUnprocessedFerryTerminals().forEach(
        (type, unprocessedFerryTerminals) ->
            unprocessedFerryTerminals.forEach( (osmId, unprocessedFerryTerminal) ->{

          var tags = OsmModelUtil.getTagsAsMap(unprocessedFerryTerminal);

          /* suppress warnings in case we cannot create a terminal that lies outside the bounding area */
          boolean outsideBoundingArea = !getProjectedBoundingAreaHelper().fallsWithinSpatiallyEligibleBoundingArea(
              unprocessedFerryTerminal, type, tags, getZoningReaderData().getOsmConverterData().getOsmNodeData());
          boolean suppressWarnings = outsideBoundingArea;

          processStandAlonePtv2LikeFerryTerminal(unprocessedFerryTerminal, tags, suppressWarnings);
          getProfiler().incrementOsmPtv2TagCounter(OsmTags.FERRY_TERMINAL); // not necessarily Ptv2
          processedTerminals.add(unprocessedFerryTerminal);
        }));

    processedTerminals.forEach( processedFerryTerminal ->
            getZoningReaderData().getOsmConverterData().removeUnprocessedFerryTerminal(processedFerryTerminal));
  }

  /**
   * Process PTv1 and PTv2 standalone ferry terminals
   */
  private void processFerryTerminalsNotPartOfStopArea() {
    // do Ptv1 first as some of them can be interpreted as incomplete Ptv2 version where platform and stop position is
    // combined. If so they are treated as such in the Ptv2(like) handling
    processPtv1FerryTerminalsNotPartOfStopArea();
    processPtv2LikeFerryTerminalsNotPartOfStopArea();

    var remainingTerminals = this.getZoningReaderData().getOsmConverterData().getUnprocessedFerryTerminals();
    if(!remainingTerminals.values().stream().allMatch(Map::isEmpty) ){
      LOGGER.warning(String.format(
          "Not all ferry terminals could be processed (%s)",
          remainingTerminals.values().stream().flatMap(e->e.keySet().stream()).map(String::valueOf).collect(
              Collectors.joining(","))));
    }
  }

  /**
   * Process the stop_position represented by the provided osm node that is nto part of any stop_area and therefore
   * has not been matched to any platform/pole yet, i.e., transfer zone. It is our task to do that now (if possible).
   *
   * @param osmNode          to process as stop_position if possible
   * @param tags             of the node
   * @param suppressWarnings when true suppress warning
   */
  private void processStopPositionNotPartOfStopArea(
      OsmNode osmNode, Map<String, String> tags, boolean suppressWarnings) {
    getZoningReaderData().getOsmConverterData().removeUnprocessedStopPosition(osmNode.getId());
        
    /* modes for stop_position */
    String defaultOsmMode = OsmModeUtils.identifyPtv1DefaultMode(osmNode.getId(), tags, true);
    Pair<SortedSet<String>, SortedSet<PredefinedModeType>> modeResult =
        getPtModeHelper().collectPublicTransportModesFromPtEntity(osmNode, tags, defaultOsmMode);
    if(!OsmModeUtils.hasMappedPlanitMode(modeResult)) {
      /* no eligible modes mapped to planit mode, ignore stop_position */
      return;
    }
    
    Collection<String> eligibleOsmModes = modeResult.first();
    Point osmNodeLocation = OsmNodeUtils.createPoint(osmNode);
    for(String osmMode: eligibleOsmModes) {
      PredefinedModeType accessModeType =
          getNetworkToZoningData().getNetworkSettings().getMappedPlanitModeType(osmMode);
      MacroscopicNetworkLayer networkLayer = getReferenceNetwork().getLayerByPredefinedModeType(accessModeType);

      /* a regular stop position should be part of an already parsed PLANit link, if not it is incorrectly tagged */
      if(!getNetworkToZoningData().getNetworkLayerData(networkLayer).isLocationPresentInLayer(osmNodeLocation)) {
        if(!suppressWarnings){
          LOGGER.fine(String.format("DISCARD: stop_location %d is not part of any parsed link in the network, " +
              "likely incorrectly tagged", osmNode.getId()));
        }
        continue;
      }
  
      /* locate transfer zone(s) for stop_location/mode combination */
      var singletonSet = new TreeSet<String>();
      singletonSet.add(osmMode);
      Collection<TransferZone> matchedTransferZones =
          getTransferZoneHelper().findOrCreateTransferZonesForStopPosition(
              osmNode, tags, singletonSet, false);
      boolean proceedBecauseIsOverwritten = getSettings().isOverwriteWaitingAreaOfStopLocation(osmNode.getId());

      /* special cases - try to salvage */
      if(!proceedBecauseIsOverwritten && (matchedTransferZones == null || matchedTransferZones.isEmpty())) {
        /*PTv2 ferry stop tagged as public_transport=stop_position with ferry=yes. It has no terminal nearby
        * to be safe we create one as if this stop position is the terminal as it is likely a tagging error */
        if (this.getNetworkToZoningData().getNetworkSettings().isWaterwayParserActive() &&
            OsmWaterModeTags.isWaterModeTag(osmMode)) {
          // treat as platform
          var transferZone =
              processStandAlonePtv1FerryTerminal(osmNode, TransferZoneType.PLATFORM, suppressWarnings);
          LOGGER.warning(String.format("SALVAGED: ferry stop_position %d has no waiting area close-by," +
              " created one in same location to be safe (tags %s)", osmNode.getId(), tags));
          return; // <-- ugly but connectoids already created as we treat it like a combined Ptv1 terminal in call
        }

        LOGGER.warning(String.format("DISCARD: stop_position %d has no valid pole, platform, station reference, nor " +
            "close-by infrastructure that qualifies as such for mode %s (tags %s)", osmNode.getId(), osmMode, tags));
        return;
      }

      /* create connectoid(s) for stop_location/transfer zone/mode combination */
      boolean locationIsKnownOsmStopPosition = true;
      for(TransferZone transferZone : matchedTransferZones) {
        getTransferConnectoidHelper().extractTransferConnectoidsForMode(
            osmNode,
            locationIsKnownOsmStopPosition,
            transferZone,
            accessModeType,
            ZoneConnectoidType.PT_VEHICLE_STOP,
            proceedBecauseIsOverwritten || suppressWarnings);
      }           
    }
  }

  /**
   * Process any remaining unprocessed stop_positions that are not part of any stop_area. This means the stop_position
   * has not yet been matched to any platform/pole, i.e., transfer zone. It is our task to do that now (if possible).
   *  
   */
  private void processStopPositionsNotPartOfStopArea() {
    var unprocessedStopPositions =
        new TreeMap<>(getZoningReaderData().getOsmConverterData().getUnprocessedStopPositions());
    if(unprocessedStopPositions.isEmpty()) {
      return;
    }

    unprocessedStopPositions.values().forEach(osmNode -> {

      if(osmNode == null){
        LOGGER.severe("OSM node representing stop position not available in memory, " +
            "unable to extract stop position");
        return;
      }

      /* suppress warnings in case we cannot create a terminal that lies outside the bounding area */
      boolean suppressWarnings = !fallsWithinSpatiallyEligibleBoundingArea(
          osmNode, OsmModelUtil.getTagsAsMap(osmNode));
      processStopPositionNotPartOfStopArea(osmNode, OsmModelUtil.getTagsAsMap(osmNode), suppressWarnings);

    });
  }

  /**
   * process a remaining transfer zones without any connectoids that is not part of any stop_area. This means that it
   * has no stop_position or the stop_position has not yet been matched to any platform/pole, i.e., transfer zone.
   * It is our task to do that now (if possible).
   * 
   * @param transferZone remaining unprocessed transfer zone (without connectoids)
   */  
  private void processIncompleteTransferZone(TransferZone transferZone) {

    EntityType osmEntityType = PlanitTransferZoneUtils.transferZoneGeometryToOsmEntityType(transferZone.getGeometry());
    long osmEntityId = PlanitOsmUtils.parseOsmId(transferZone);

    // only when transfer zone falls within boundary area we log warnings as if we can't complete in such cases it is
    // likely due to the network being truncated, and it is expected behaviour
    var knownOsmModes = PlanitTransferZoneUtils.getRegisteredOsmModesForTransferZone(transferZone);
    boolean useWaterLeniency = knownOsmModes != null && knownOsmModes.stream().anyMatch(
        m -> OsmWaterModeTags.getSupportedWaterModeTags().contains(m));
    boolean suppressWarning = !getProjectedBoundingAreaHelper().fallsWithinSpatiallyEligibleBoundingArea(
        transferZone,useWaterLeniency);

    /* validate mode support */
    Collection<String> accessOsmModes = OsmModeUtils.extractPublicTransportModesFrom(knownOsmModes);
    if(!getNetworkToZoningData().getNetworkSettings().hasAnyMappedPlanitModeType(accessOsmModes)) {
      if(!suppressWarning) LOGGER.warning(String.format("DISCARD: Waiting area (OSM id %d) has no supported public " +
          "transport PLANit modes present", osmEntityId));
      return;             
    }
        
    /* validate location is separated from infrastructure */
    boolean transferZoneIsNodeOnInfrastructure = osmEntityType.equals(EntityType.Node) &&
        hasNetworkLayersWithActiveOsmNode(osmEntityId);
    if(transferZoneIsNodeOnInfrastructure) {
      // all waiting areas that are a node and are on road/rail/water infrastructure should immediately have been
      // processed including their connectoid creation as they are one and the same, so if we still find one here
      // something went wrong that is worth logging
      // ferries is an exception because waiting area may share node with network but that is not yet converted to
      // the stop position because we tried to find nearby stop position first (and failed given we are now here)
      if (!suppressWarning) LOGGER.severe(String.format("DISCARD: Waiting area node (OSM id %d) on top of " +
              "road/rail/waterway infrastructure did not yet receive connectoids (stop location), this shouldn't " +
              "happen, verify correctness",
          osmEntityId));
      return;
    }     
    
    //per mode - find links, because if the transfer zone supports both a rail and road mode, we require different
    // links for our connectoids
    for(String osmAccessMode : accessOsmModes) {
      var accessModeType = getNetworkToZoningData().getNetworkSettings().getMappedPlanitModeType(osmAccessMode);
      MacroscopicNetworkLayer networkLayer = getReferenceNetwork().getLayerByPredefinedModeType(accessModeType);

      MacroscopicLink selectedAccessLink = null;
      SortedSet<MacroscopicLinkSegment> selectedAccessLinkSegments = null;
      if(getSettings().hasWaitingAreaNominatedOsmWayForStopLocation(osmEntityId, osmEntityType)) {
        
        /* user override for what link to use for connectoids */        
        long osmWayId = getSettings().getWaitingAreaNominatedOsmWayForStopLocation(osmEntityId, osmEntityType);
        selectedAccessLink = PlanitLinkOsmUtils.getClosestLinkWithOsmWayIdToGeometry(
            osmWayId, transferZone.getGeometry(), networkLayer, getGeoUtils());
        if(selectedAccessLink == null) {
          if(!suppressWarning){
            LOGGER.warning(String.format("DISCARD: User nominated OSM way %d not available for waiting area %s",
                osmWayId, transferZone.getExternalId()));
          }
          return;
        }
      }else {

        /* Special case: water based mode, i.e. ferry dangling platform without stop position and verified to be not
        on infrastructure, in which case we may have to connect it based on user settings. We do so because ferries are
         * often not tagged very explicitly, so we are extra lenient here */
        if(OsmWaterModeTags.isWaterModeTag(osmAccessMode) &&
            getSettings().isConnectDanglingFerryStopToNearbyFerryRoute()){
          // salvage by creating a new link to attach to ferry network and place terminal on a network node */
          // entity may be a node or way: use first location of transfer zone geometry as we do not have
          // OsmWay available
          var connectoinPoint = PlanitJtsUtils.createPoint(
              transferZone.getGeometry(true).getCoordinates()[0]);
          boolean success =connectDanglingFerryStopToNearbyFerryRoute(
              connectoinPoint, osmEntityId, OsmWaterwayTags.FERRY, false);
          if(!suppressWarning && success){
            LOGGER.warning(String.format("SALVAGED: Connected dangling Ptv2 ferry platform (%d) to " +
                "waterway network by adding in links", osmEntityId));
          }
        }

        /* regular approach: collect spatially, mode, compatible links */
        var eligibleLinks = findEligibleLinksForWaitingArea(transferZone, osmEntityId, osmAccessMode, true);
        if(eligibleLinks == null) {
          if(!suppressWarning) {
            LOGGER.warning(String.format("DISCARD: No accessible links (max distance %.2fm) for waiting area %s " +
                    "(mode: %s), spatially not available, tagging error, or perhaps nearby road types are deactivated)",
                getSettings().getStopToWaitingAreaSearchRadiusMeters(), transferZone.getExternalId(), osmAccessMode));
          }
          continue;
        }

        /* based on candidates, now select the most appropriate option based on a multitude of criteria */
        var accessResult =
            findMostAppropriateVehicleStopConnectoidLinkForWaitingArea(transferZone, osmAccessMode, eligibleLinks);
        if(accessResult != null) {
          selectedAccessLink = accessResult.first();
          selectedAccessLinkSegments = accessResult.second();
        }
      }

      /* create connectoids, on the access link segments the choice found, or on the link the user nominated */
      if(selectedAccessLinkSegments != null) {
        getTransferConnectoidHelper().extractTransferConnectoidsForStandAloneTransferZoneByAccessLinkSegments(
            PlanitOsmUtils.parseOsmId(transferZone),
            transferZone.getGeometry(),
            selectedAccessLinkSegments,
            transferZone,
            accessModeType,
            getSettings().getStopToWaitingAreaSearchRadiusMeters(),
            networkLayer,
            false,
            false);
      } else if(selectedAccessLink != null) {
        getTransferConnectoidHelper().extractTransferConnectoidsForStandAloneTransferZoneByPlanitLink(
            PlanitOsmUtils.parseOsmId(transferZone),
            transferZone.getGeometry(),
            selectedAccessLink,
            transferZone,
            accessModeType,
            getSettings().getStopToWaitingAreaSearchRadiusMeters(),
            networkLayer,
            false);
      }
    }
    
  }

  /**
   * process remaining transfer zones without any connectoids yet that are not part of any stop_area. This means that
   * it has no stop_position or the stop_position
   * has not yet been matched to any platform/pole, i.e., transferzone. It is our task to do that now (if possible).
   * 
   * @param transferZones remaining unprocessed transfer zones (without connectoids)
   *
   */
  private void processIncompleteTransferZones(SortedSet<TransferZone> transferZones) {
    Set<TransferZone> unprocessedTransferZones = new TreeSet<>(transferZones);
    for(TransferZone transferZone : unprocessedTransferZones) {
      /* only process incomplete zones (without connectoids) */
      if(!getZoningReaderData().getPlanitConverterData().getConnectoidData().hasConnectoids(transferZone)) {
        processIncompleteTransferZone(transferZone);
      }
    }                
  }

  /**
   * Create the connectoids of the transfer zones created without connectoids AND not linked to any stop_positions in
   * a stop_area, which still have none. They are created at the implicit stop_position of vehicles, which OSM defines
   * as the nearest node.
   */
  private void processIncompleteTransferZones() {
    processIncompleteTransferZones(
        getZoningReaderData().getPlanitConverterData().getTransferZonesByOsmId(EntityType.Node));
    processIncompleteTransferZones(
        getZoningReaderData().getPlanitConverterData().getTransferZonesByOsmId(EntityType.Way));
  }

   /** Once a station is identified as stand-alone during processing and the transfer zone is created/identified
    * we create its connectoids here.
   * 
   * @param osmStation to extract from
   * @param tags of the station
   * @param stationTransferZone transfer zone of the station
   * @param osmAccessModes the eligible modes
   * @param suppressWarnings when true suppress warnings
   * @param geoUtils to use
   */
  private void extractStandAloneStationConnectoids(
      OsmEntity osmStation,
      Map<String, String> tags,
      TransferZone stationTransferZone,
      SortedSet<String> osmAccessModes,
      boolean suppressWarnings,
      PlanitJtsCrsUtils geoUtils){
    EntityType osmStationEntityType = Osm4JUtils.getEntityType(osmStation);
        
    /* modes */
    for(String osmAccessMode : osmAccessModes) {
      var accessModeType =
          getNetworkToZoningData().getNetworkSettings().getMappedPlanitModeType(osmAccessMode);
      MacroscopicNetworkLayer networkLayer = getReferenceNetwork().getLayerByPredefinedModeType(accessModeType);
      
      /* station mode determines where to create stop_locations and how many. It is special in this regard and
      different from a regular transfer zone (platform/pole) */
      Pair<Double, Integer> result =
          determineSearchDistanceAndMaxStopLocationMatchesForStandAloneStation(
              osmStation.getId(), osmAccessMode, getSettings());
      if(result == null) {
        if(!suppressWarnings) {
          LOGGER.warning(String.format("DISCARD: unable to process stand-alone station %d supported mode %s, skip",
              osmStation.getId(), osmAccessMode));
        }
        continue;
      }
      double maxSearchDistance =result.first();
      int maxStopLocations = result.second(); 
      
      /* links per mode*/
      TreeSet<MacroscopicLink> accessLinks = null;
      if(getSettings().hasWaitingAreaNominatedOsmWayForStopLocation(osmStation.getId(), osmStationEntityType)) {
        
        /* user override for what link to use for connectoids */        
        long osmWayId = getSettings().getWaitingAreaNominatedOsmWayForStopLocation(
            osmStation.getId(), osmStationEntityType);
        MacroscopicLink nominatedLink =
            PlanitLinkOsmUtils.getClosestLinkWithOsmWayIdToGeometry(
                osmWayId, stationTransferZone.getGeometry(), networkLayer, geoUtils);
        if(nominatedLink != null) {
          accessLinks = new TreeSet<>();
          accessLinks.add(nominatedLink);
        }else if(!suppressWarnings){
          LOGGER.severe(String.format("User nominated OSM way not available for station %d",osmWayId));
        }                    
        
      }else {      
      
        /* regular approach */
        /* accessible links for station conditioned on found modes, proximity, relative location to transfer zone
        and importance of osm way type (if applicable) */
        Envelope searchBoundingBox = OsmBoundingAreaUtils.createBoundingBoxForOsmEntity(
            osmStation,
            maxSearchDistance ,
            getZoningReaderData().getOsmConverterData().getOsmNodeData().getRegisteredOsmNodes(),
            geoUtils);
        accessLinks = findStopLocationLinksForStation(
            osmStation, stationTransferZone, osmAccessMode, searchBoundingBox, maxStopLocations);
      }
      
      if(accessLinks == null) {
        if(!suppressWarnings){
          LOGGER.warning(
              String.format("DISCARD: Station %d without eligible access links for pt vehicles as stop locations " +
                  "(tags %s)",osmStation.getId(),  tags));
        }
        return;
      }                   
      
      /* connectoids per mode per link */
      for(var accessLink : accessLinks) {
      
        /* identify locations based on links and spatial restrictions, because no stop_location is known in osm,
        nearest osm node might be to far away and we must break the link and insert a planit node without an osm
        node counterpart present, this is what the below method does */
       getTransferConnectoidHelper().extractTransferConnectoidsForStandAloneTransferZoneByPlanitLink(
           osmStation.getId(),
           stationTransferZone.getGeometry() ,
           accessLink,
           stationTransferZone,
           accessModeType,
           getSettings().getStationToWaitingAreaSearchRadiusMeters(),
           networkLayer,
           suppressWarnings);
      }
    }
  }

  /** Once a station is identified as stand-alone during processing, i.e., no platforms, poles nearby, we must create
   * the appropriate transfer zones (without connectoids). Then afterwards we create the connectoids as well
   * 
   * @param osmStation to extract from
   * @param tags of the station
   * @param suppressWarnings  when true suppress warnings
   * @param geoUtils to use
   */
  private void extractStandAloneStation(
      OsmEntity osmStation, Map<String, String> tags, boolean suppressWarnings, PlanitJtsCrsUtils geoUtils) {
        
    /* modes */
    String defaultMode = OsmModeUtils.identifyPtv1DefaultMode(osmStation.getId(), tags, OsmRailModeTags.TRAIN);
    Pair<SortedSet<String>, SortedSet<PredefinedModeType>> modeResult =
        getPtModeHelper().collectPublicTransportModesFromPtEntity(osmStation, tags, defaultMode);
    if(!OsmModeUtils.hasMappedPlanitMode(modeResult)) {
      return;
    }
    SortedSet<String> osmAccessModes = modeResult.first();
        
    TransferZone stationTransferZone;
    EntityType osmStationEntityType = Osm4JUtils.getEntityType(osmStation);
    boolean stationOnTrack = EntityType.Node.equals(osmStationEntityType) &&
        hasNetworkLayersWithActiveOsmNode(osmStation.getId());
    if(stationOnTrack && !getSettings().isOverwriteWaitingAreaOfStopLocation(osmStation.getId())) {
      /* transfer zone + connectoids */
            
      /* station is stop_location as well as transfer zone, create both transfer zone and connectoids based on this
      location */
      OsmNode osmStationNode = getNetworkToZoningData().getNetworkOsmNodes().get(osmStation.getId());
      if(osmStationNode == null){
        if(!suppressWarnings) {
          LOGGER.severe(String.format("DISCARD: Station node (%d) expected to be also a stop location, " +
              "yet OSM node not present on underlying network", osmStation.getId()));
        }
      }
      TransferZoneType ptv1TransferZoneType =
          PlanitTransferZoneUtils.extractTransferZoneTypeFromPtv1Tags(osmStationNode, tags);
      getTransferZoneHelper().createAndRegisterTransferZoneWithConnectoidsAtOsmNode(
          osmStationNode, tags, defaultMode, ptv1TransferZoneType, ZoneConnectoidType.PT_VEHICLE_STOP);
      
    }else{
      /* either station is not on track, or it is, but a different transfer zone is user mandated, either way,
      we must obtain the transfer zone separately from the connectoids */
            
      /* transfer zone*/
      {        
        if(getSettings().isOverwriteWaitingAreaOfStopLocation(osmStation.getId())) {
          
          /* transfer zone to use is user replaced, so immediately adopt this transfer zone  */
          Pair<EntityType, Long> result = getSettings().getOverwrittenWaitingAreaOfStopLocation(osmStation.getId());
          stationTransferZone =
              getZoningReaderData().getPlanitConverterData().getTransferZoneByOsmId(result.first(), result.second());
          LOGGER.fine(String.format("Mapped station stop_position %d to overwritten waiting area %d",
              osmStation.getId(), result.second()));
          
        }else {
          
          /* transfer zone not on track, so create separately from connectoids */ 
          stationTransferZone =
              getTransferZoneHelper().createAndRegisterTransferZoneWithoutConnectoidsFindAccessModes(
                  osmStation, tags, TransferZoneType.SMALL_STATION, defaultMode);
        }
            
        if(stationTransferZone == null) {
          if(!suppressWarnings){
            LOGGER.warning(String.format("DISCARD: Unable to create transfer zone for OSM station %d",
                osmStation.getId()));
          }
          return;
        }
        PlanitTransferZoneUtils.updateTransferZoneOverArchingNameIfAbsent(stationTransferZone, tags);
      }        
      
      /* if station is assigned a particular pre-existing stop_location, no need to find stop_locations
      (create connectoids) as part of processing the station, this will be taken care of when processing the
      stop_positions, otherwise proceed and construct connectoids directly now */
      // todo: seems weird, would probably be better to postpone the creation of connectoids anyway and mark as
      //  unprocessed?
      if(!getSettings().isWaitingAreaOfStopLocationOverwritten(osmStationEntityType, osmStation.getId())){
        /* connectoids */
        extractStandAloneStationConnectoids(
            osmStation, tags, stationTransferZone, osmAccessModes, suppressWarnings, geoUtils);
      }
      
    }
  }

  /**
   * Process the remaining unprocessed Osm entities that were marked for processing, or were identified as not having
   * an explicit stop_position, i.e., with no connectoids created yet. All relations (stop_areas) are now parsed and
   * the Osm entities part of them removed, so the remaining entities are part of no relation and are finalised on
   * their own.
   * 
   * @throws PlanItException thrown if error
   */
  private void extractRemainingOsmEntitiesNotPartOfStopArea() throws PlanItException {
    
    /* unprocessed stations -> create transfer zone and connectoids (implicit stop_positions).
     * - Only create connectoids when station is on track/road, 
     * - otherwise create incomplete transfer zone to be dealt with in processing incomplete transfer zones */
    processStationsNotPartOfStopArea();

    /* Unproccessed ferry terminal that is not a station -> create transfer zone and connectoids (implicit
     * stop_positions).
     * Only create connectoids when station is on track/road, otherwise flag an error since PTV1 ferry terminals
     * should always be on a route (way)
     */
    processFerryTerminalsNotPartOfStopArea();

    /* unprocessed stop_positions -> do first because ALL transfer zones (without connectoids) are now available
    and we cant try to  match them to these already existing transfer zones if possible */
    processStopPositionsNotPartOfStopArea();    
        
    /* transfer zones without connectoids, i.e., implicit stop_positions not part of any stop_area, -->
    create connectoids for remaining transfer zones without connectoids*/
    processIncompleteTransferZones();                  
    
  }

  /** extract a regular Ptv2 stop position that is part of a stop_area relation and is registered before as a
   * stop_position in the main processing phase.
   * Extract based on description in
   * <a href="https://wiki.openstreetmap.org/wiki/Tag:public_transport%3Dstop_position">OSM wiki</a>
   *
   * @param osmNode node that is the stop_position in stop_area relation
   * @param transferZoneGroup the group this stop position is allowed to relate to
   * @param suppressLogging when true suppress logging
   */
  private void extractKnownPtv2StopAreaStopPosition(
      OsmNode osmNode, Map<String, String> tags, TransferZoneGroup transferZoneGroup, boolean suppressLogging){
          
    /* supported modes */
    Pair<SortedSet<String>, SortedSet<PredefinedModeType>> modeResult =
        getPtModeHelper().collectPublicTransportModesFromPtEntity(osmNode, tags, null);
    if(!OsmModeUtils.hasMappedPlanitMode(modeResult)) {
      return;
    }

    /* find the transfer zones this stop position is eligible for */
    Collection<TransferZone> matchedTransferZones =
        getTransferZoneHelper().findOrCreateTransferZonesForStopPosition(
            osmNode, tags, modeResult.first(), transferZoneGroup, suppressLogging);
    suppressLogging = suppressLogging || getSettings().isOverwriteWaitingAreaOfStopLocation(osmNode.getId());
          
    if(matchedTransferZones == null || matchedTransferZones.isEmpty()) {
      /* still no match, issue warning */
      if(!suppressLogging) {
        LOGGER.warning(
            String.format("DISCARD: Stop position %d in stop_area %s has no valid pole, platform, " +
                    "station reference, wharf, nor close-by infrastructure that qualifies (tags: %s)",
                osmNode.getId(), transferZoneGroup.getExternalId(), tags.toString()));
      }
      return;
    }             
    
    /* connectoids */
    boolean locationIsKnownOsmStopPosition = true;
    getTransferConnectoidHelper().extractTransferConnectoids(
        osmNode, locationIsKnownOsmStopPosition, matchedTransferZones, modeResult.second(),
        transferZoneGroup, suppressLogging);
  }  

  /** extract a Ptv2 stop position part of a stop_area relation but not identified as a stop_position in the regular
   * phase of parsing, so not properly tagged. As a last resort, we try to salvage it by inferring its properties
   * (eligible modes, vertical plane), mapping it to the nearest compatible transfer zone on the stop_area (if any)
   * 
   * @param osmNode node of unknown stop position
   * @param tags of the node
   * @param transferZoneGroup the group this stop position is part of
   * @param suppressLogging when true suppress logging
   */
  private void extractUnknownPtv2StopAreaStopPosition(
      OsmNode osmNode, Map<String, String> tags, TransferZoneGroup transferZoneGroup, boolean suppressLogging){

    /* not a proper stop_position, so we must infer its properties (eligible modes, transfer zone), eligible OSM
    modes may be null, but may be present */
    var eligibleModes = getPtModeHelper().collectPublicTransportModesFromPtEntity(osmNode, tags, null);
    var eligibleOsmModes = eligibleModes!= null ? eligibleModes.first() : null;
    Collection<TransferZone> matchedTransferZones =
        getTransferZoneHelper().findOrCreateTransferZonesForStopPosition(
            osmNode, tags, eligibleOsmModes, transferZoneGroup, suppressLogging);
    suppressLogging = suppressLogging || getSettings().isOverwriteWaitingAreaOfStopLocation(osmNode.getId());
            
    if(matchedTransferZones == null || matchedTransferZones.isEmpty()) {
      
      /* log warning unless it relates to stop_position without any activate modes and/or near bounding box */
      if(!suppressLogging && OsmModeUtils.hasMappedPlanitMode(
          getPtModeHelper().collectPublicTransportModesFromPtEntity(
              osmNode, tags, OsmModeUtils.identifyPtv1DefaultMode(osmNode.getId(), tags, true)))) {
        LOGGER.warning(String.format("DISCARD: Stop_position %d without proper tagging on OSM network could not be " +
            "mapped to close-by transfer zone in stop_area (tags: %s)", osmNode.getId(), tags.toString()));
      }      
      return;
    }else if(!suppressLogging && matchedTransferZones.size()>1){
      LOGGER.severe(String.format("" +
          "Identified multiple Spatially closest transfer zones (%s) for stop_position %d that was not tagged as " +
              "such in stop_area %s, this should not happen",
          matchedTransferZones.stream().map(ExternalIdAble::getIdsAsString).collect(Collectors.joining(",")),
          osmNode.getId(), transferZoneGroup.getExternalId()));
    }
    
    TransferZone foundZone = matchedTransferZones.iterator().next();  
    var accessModeTypes = getNetworkToZoningData().getNetworkSettings().getActivatedPlanitModeTypes(
        PlanitTransferZoneUtils.getRegisteredOsmModesForTransferZone(foundZone));
    if(accessModeTypes == null) {
      if(!suppressLogging) LOGGER.warning(String.format(
          "DISCARD: Stop_position %d without proper tagging on OSM network, unable to identify access modes from " +
              "closest transfer zone in stop_area (tags: %s)", osmNode.getId(), tags.toString()));
      return;             
    }
             
    /* connectoids */
    boolean locationIsKnownOsmStopPosition = false;
    boolean success = getTransferConnectoidHelper().extractTransferConnectoids(
        osmNode,
        locationIsKnownOsmStopPosition,
        Collections.singleton(foundZone),
        accessModeTypes,
        transferZoneGroup,
        suppressLogging);
    if(!suppressLogging && success){
      LOGGER.info(String.format("SALVAGED: Stop_position %d in stop_area not marked as such on OSM node, " +
          "mapped to most likely transfer zone (%s) in stop_area instead, verify correctness (tags %s)",
          osmNode.getId(), foundZone.getIdsAsString(), tags.toString()));
    }

  }  

  /** extract a Ptv2 stop position part of a stop_area relation. Based on description in
   * <a href="https://wiki.openstreetmap.org/wiki/Tag:public_transport%3Dstop_position">OSM wiki</a>
   *
   * @param member member in stop_area relation
   * @param transferZoneGroup the group this stop position is allowed to relate to
   * @param suppressLogging when true suppress logging
   */
  private void extractPtv2StopAreaStopPosition(
      final OsmRelationMember member, final TransferZoneGroup transferZoneGroup, boolean suppressLogging){
    PlanItRunTimeException.throwIfNull(member, "Stop_area stop role member null");
    var osmData = getZoningReaderData().getOsmConverterData();
    
    /* only proceed when not marked as invalid earlier */
    if(osmData.isIgnoreStopAreaStopPosition(member.getType(), member.getId())) {
      return;
    }          
    
    getProfiler().incrementOsmPtv2TagCounter(OsmPtv2Tags.STOP_POSITION);
    
    /* validate state and input */
    if(member.getType() != EntityType.Node) {
      if(!suppressLogging) {
        LOGGER.severe(String.format("DISCARD: Stop_position %d encountered that it not an OSM node, " +
            "this is not permitted", member.getId()));
      }
      return;
    }      

    OsmNode stopPositionNode = getNetworkToZoningData().getNetworkOsmNodes().get(member.getId());
    if(stopPositionNode==null) {
      /* likely missing because it falls outside bounding box, ignore */
      if(!getZoningReaderData().hasBoundingArea()) {
        LOGGER.warning(String.format("DISCARD: Unable to extract ptv2 stop position %d in OSM relation " +
            "(stop area) %s, OSM node missing", member.getId(), transferZoneGroup.getExternalId()));
      }
      return;
    }

    /* when available but outside of bounding area, we suppress logging since this is likely the main reason for
    any failure downstream  and this it is generally expected to fail, so no point in logging */
    suppressLogging = suppressLogging || !getProjectedBoundingAreaHelper().isPartlyOrWhollyWithinBoundaryArea(
        stopPositionNode, true);

    /* regular Ptv2 stop_position or special cases due to tagging errors */
    Map<String, String> tags = OsmModelUtil.getTagsAsMap(stopPositionNode);
    if(osmData.hasUnprocessedStopPosition(member.getId())){

      /* process as regular stop_position */
      extractKnownPtv2StopAreaStopPosition(stopPositionNode, tags, transferZoneGroup, suppressLogging);
      /* mark as processed */
      osmData.removeUnprocessedStopPosition(stopPositionNode.getId());
      return;

    }

    /* special cases */
    if(osmData.hasUnprocessedFerryTerminal(EntityType.Node, stopPositionNode.getId())){
      /* special case - a Ptv1 ferry terminal included in Ptv2 stop area where it is not marked as a Ptv2 stop_position
      (albeit with a stop role). If this is the case, attempt to extract a stop position for it (not a transfer zone
      due to its assigned role) */

      /* process as regular stop_position as this is the most likely way we think it was intended */
      // TODO -> it might be that for ferry terminals no platform exists and the intention more often was to create
      //  both platform and stop position. If this turns out to be the case then we should allow for an option
      //  to create transfer zones in this situation
      extractKnownPtv2StopAreaStopPosition(stopPositionNode, tags, transferZoneGroup, suppressLogging);
      /* mark as processed */
      osmData.removeUnprocessedFerryTerminal(stopPositionNode);
    }else {

      /* check if connectoids already exist, if not (due to being part of multiple stop_areas or because it is a
      Ptv1 stop that has already been processed) */
      boolean isPtv2NodeOnly = !OsmPtVersionSchemeUtils.isPtv2StopPositionPtv1Stop(stopPositionNode, tags);
      boolean alreadyProcessed =
          getZoningReaderData().getPlanitConverterData().getConnectoidData().hasAnyTransferConnectoidsForLocation(
            OsmNodeUtils.createPoint(stopPositionNode));
      if(isPtv2NodeOnly && alreadyProcessed && !suppressLogging) {
        /* stop_position resides in multiple stop_areas, this is strongly discouraged by OSM, but does occur
        still, so we identify and skip (no need to process twice anyway)*/
        LOGGER.fine(String.format("Stop_position %d present in multiple stop_areas, discouraged tagging behaviour, " +
            "consider re-tagging",member.getId()));
      }
      if(alreadyProcessed) {
        /* already matched to at least one transfer zone (platform/pole), no need to attempt and create connectoid
        again. In case it serves more than one transfer zone these other transfer zones remain incomplete and will
        be supplemented with the connectoid at a later stage */
        return;
      }

      /* stop-position not processed and not tagged as stop_position known, so it is not properly tagged and we must
      infer mode access from infrastructure it resides on to salvage it */
      if(!suppressLogging) {
        LOGGER.fine(String.format("Stop_position %d in stop_area not marked as such on OSM node, inferring transfer " +
            "zone and access modes by geographically closest transfer zone in stop_area instead ", member.getId()));
      }

      /* unknown, so node is not tagged properly, try to salvage */
      extractUnknownPtv2StopAreaStopPosition(stopPositionNode, tags, transferZoneGroup, suppressLogging);
    }
  }  

  /** extract stop area relation of Ptv2 scheme. We create connectoids for all now already present transfer zones.
   * 
   * @param osmRelation to extract stop_area for
   * @throws PlanItException thrown if error
   */
  private void extractPtv2StopAreaPostProcessingEntities(OsmRelation osmRelation) throws PlanItException{
  
    /* transfer zone group */
    TransferZoneGroup transferZoneGroup =
        getZoningReaderData().getPlanitConverterData().getTransferZoneGroupByOsmId(osmRelation.getId());
    if(transferZoneGroup == null) {
      LOGGER.severe(String.format("Found stop_area %d in post-processing for which no PLANit transfer zone group " +
          "has been created, this should not happen",osmRelation.getId()));
    }
        
    /* process only stop_positions */
    for(int index = 0 ;index < osmRelation.getNumberOfMembers() ; ++index) {
      OsmRelationMember member = osmRelation.getMember(index);
      
      if( skipOsmPtEntity(member)) {
        continue;
      }
                  
      /* stop_position */
      if(member.getRole().equals(OsmPtv2Tags.STOP_ROLE)) {        

        /* suppress any warnings when we identified the member or area should be ignored for generating user warnings */
        boolean suppressLogging =
            getSettings().isSuppressOsmRelationStopAreaLogging(osmRelation.getId()) ||
            getZoningReaderData().getOsmConverterData().isWaitingAreaWithoutMappedPlanitMode(
                member.getType(), member.getId()) ||
            getZoningReaderData().getOsmConverterData().isIgnoreStopAreaStopPosition(member.getType(), member.getId());

        extractPtv2StopAreaStopPosition(member, transferZoneGroup, suppressLogging);
        
      }

    }    
       
  }

  /**
   * If ferry terminal is mapped to another user defined waiting area, detect and retrieve it
   * @param osmFerryTerminal to check
   * @param tags to use
   * @return transfer zone if any is user mapped, null otherwise
   */
  public TransferZone findUserOverwrittenWaitingAreaForFerryTerminal(
      OsmEntity osmFerryTerminal, Map<String, String> tags){
    if(getSettings().isOverwriteWaitingAreaOfStopLocation(osmFerryTerminal.getId())) {
      /* transfer zone to use is user replaced, so immediately adopt this transfer zone  */
      Pair<EntityType, Long> result = getSettings().getOverwrittenWaitingAreaOfStopLocation(osmFerryTerminal.getId());
      var ferryTerminalTransferZone = getZoningReaderData().getPlanitConverterData().getTransferZoneByOsmId(
          result.first(), result.second());
      LOGGER.fine(String.format("Mapped ferry stop %d to overwritten waiting area %d",
          osmFerryTerminal.getId(), result.second()));
      PlanitTransferZoneUtils.updateTransferZoneOverArchingNameIfAbsent(ferryTerminalTransferZone, tags);
      return ferryTerminalTransferZone;
    }
    return null;
  }





  /**
   * Wrapped version of handling pr telation in post processing ensureing only spatially eligible and pt compatible
   * entries get processed
   *
   * @param osmRelation to process
   * @param tags of relation
   */
  protected void handleOsmPtRelation(OsmRelation osmRelation, Map<String,String> tags){

    try {

      /* stop_area: stop_positions only */
      if(OsmPtv2Tags.hasPublicTransportKeyTag(tags) && tags.get(
          OsmPtv2Tags.PUBLIC_TRANSPORT).equals(OsmPtv2Tags.STOP_AREA)) {

        extractPtv2StopAreaPostProcessingEntities(osmRelation);

      }else {
        /* anything else is not expected */
        LOGGER.fine(String.format("DISCARD: Unsupported public_transport relation %s referenced by relation %d",
            tags.get(OsmPtv2Tags.PUBLIC_TRANSPORT), osmRelation.getId()));
      }

    } catch (PlanItException e) {
      LOGGER.severe(e.getMessage());
      LOGGER.severe(String.format("Error during parsing of OSM relation (id:%d) for transfer infrastructure",
          osmRelation.getId()));
    }
  }
  

  /**
   * Constructor
   * 
   * @param transferSettings for the handler
   * @param handlerData the handler data gathered by preceding handlers for zoning parsing
   * @param network2ZoningData data transferred from parsing network to be used by zoning reader.
   * @param profiler to use 
   */
  public OsmZoningPostProcessingHandler(
      final OsmPublicTransportReaderSettings transferSettings,
      final OsmZoningReaderData handlerData,
      final OsmNetworkToZoningReaderData network2ZoningData,
      final OsmZoningHandlerProfiler profiler) {
    super(transferSettings, handlerData, network2ZoningData, profiler);
  }
  
  /**
   * Call this BEFORE we parse the OSM network to initialise the handler properly
   *
   */
  public void initialiseBeforeParsing(){
    reset();
    
    PlanItRunTimeException.throwIf(
        getReferenceNetwork().getTransportLayers() == null ||
            getReferenceNetwork().getTransportLayers().size()<=0,
          "Network is expected to be populated at start of parsing OSM zoning");
    
    initialiseSpatiallyIndexedOsmNodesInternalToPlanitLinks();
  }  

  /**
   * {@inheritDoc}
   */  
  @Override
  public void handle(OsmRelation osmRelation) throws IOException {

    wrapHandleSpatialAndPtCompatibleOsmRelation(osmRelation, this::handleOsmPtRelation);

  }


  /**
   * {@inheritDoc}
   */
  @Override
  public void complete() throws IOException {

    try {
      // process remaining unprocessed entities that are not part of a relation (stop_area)
      extractRemainingOsmEntitiesNotPartOfStopArea();

      // once every platform has its connectoids, connect the tram and light rail platforms of stop areas whose refs
      // do not tell their platforms apart in the other direction through each other's connectoids, as their stops are
      // small, then the train and subway platforms still connected in one direction only through nearby track
      connectPlatformsInOtherDirectionThroughOtherPlatforms(Mode::isTramOrLightRailMode);
      connectPlatformsInOtherDirection(Mode::isTrainOrSubwayMode);

      // below functionality only works on single layer networks for now and assumes that works
      if(getReferenceNetwork().getTransportLayers().size() > 1){
        LOGGER.warning("Code not yet adjusted to support more than one layer, assuming all modes reside on same" +
                "layer!");
      }

      // add access/egress access to the pt modes via dedicated general executor provided by PLANit core
      var accessEgressExecutor = new TransferZoningInjectAccessEgressExecutor(
          getProjectedBoundingAreaHelper(),
          getZoningReaderData().getPlanitConverterData());
      accessEgressExecutor.execute(getSettings().getAccessEgressInjectionSettings());

    }catch(PlanItException e) {
      LOGGER.severe(e.getMessage());
      LOGGER.severe("error while parsing remaining osm entities not part of a stop_area");
    }
            
    LOGGER.fine(" OSM (transfer) zone post-processing ...DONE");

  }

  /**
   * reset the contents, mainly to free up unused resources 
   */
  public void reset() {  
    spatiallyIndexedOsmNodesInternalToPlanitLinks = new HashMap<>();
  }
  
}
