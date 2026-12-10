package org.goplanit.osm.converter.network;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.goplanit.osm.converter.OsmModeConversionBase;
import org.goplanit.osm.converter.helper.OsmLanesModeTaggingSchemeHelper;
import org.goplanit.osm.converter.helper.OsmModeLanesTaggingSchemeHelper;
import org.goplanit.osm.converter.network.settings.OsmNetworkReaderSettings;
import org.goplanit.osm.tags.*;
import org.goplanit.osm.util.OsmModeUtils;
import org.goplanit.osm.util.OsmTagUtils;
import org.goplanit.osm.util.OsmWayUtils;
import org.goplanit.utils.locale.DrivingDirectionDefaultByCountry;
import org.goplanit.utils.misc.CollectionUtils;
import org.goplanit.utils.mode.Mode;
import org.goplanit.utils.network.layer.MacroscopicNetworkLayer;
import org.goplanit.utils.network.layer.macroscopic.tollroad.PricedModeSelection;

/**
 * Class to support parsing of OSM modes on OSM ways given the configuration provided for each PLANit network layer
 * <p>
 * OSM tags name vehicles and vehicle categories, such as {@code hgv=no} or {@code toll:motor_vehicle=yes}, while a
 * layer has modes of its own. This class maps the one to the other through the settings' mapping of OSM modes, so the
 * modes a way allows in each direction, and who pays on a tolled way, are given in the layer's modes, such as its heavy
 * goods mode for {@code hgv}
 * </p>
 * 
 * @author markr
 *
 */
public class OsmNetworkLayerModeConversion extends OsmModeConversionBase {

  /** logger to use */
  private static final Logger LOGGER = Logger.getLogger(OsmNetworkLayerModeConversion.class.getCanonicalName());

  /** the number of vehicles a tag of one mode names, such as {@code bicycle=yes} or a cycle lane */
  private static final int ONE_VEHICLE = 1;

  /** the number of vehicles a roundabout names against its direction: every mode, more than any category */
  private static final int EVERY_MODE = Integer.MAX_VALUE;

  /** Add a mode with the number of vehicles the tag naming it names, keeping the fewest where it is there already
   *
   * @param vehicleCountByMode to add to
   * @param mode to add, left out when null, as for an OSM mode no mode of the layer is activated for
   * @param vehicleCount the number of vehicles the tag names
   */
  private static void addMode(Map<Mode, Integer> vehicleCountByMode, Mode mode, int vehicleCount) {
    if (mode != null) {
      vehicleCountByMode.merge(mode, vehicleCount, Math::min);
    }
  }

  /** Add modes all named by tags naming the same number of vehicles, see {@link #addMode(Map, Mode, int)}
   *
   * @param vehicleCountByMode to add to
   * @param modes to add
   * @param vehicleCount the number of vehicles the tags name
   */
  private static void addModes(
      Map<Mode, Integer> vehicleCountByMode, Collection<? extends Mode> modes, int vehicleCount) {
    modes.forEach(mode -> addMode(vehicleCountByMode, mode, vehicleCount));
  }

  /** Add modes each with the number of vehicles the tag naming it names, see {@link #addMode(Map, Mode, int)}
   *
   * @param vehicleCountByMode to add to
   * @param vehicleCountByModeToAdd the modes to add, each with its number of vehicles
   */
  private static void addModesWithVehicleCounts(
      Map<Mode, Integer> vehicleCountByMode, Map<Mode, Integer> vehicleCountByModeToAdd) {
    vehicleCountByModeToAdd.forEach((mode, vehicleCount) -> addMode(vehicleCountByMode, mode, vehicleCount));
  }

  /** Decide each mode the tags of one level name that no earlier level decided: included when the tag including it
   * names fewer vehicles than every tag excluding it, excluded otherwise, so a tie excludes it
   *
   * @param includedVehicleCounts the modes the tags of the level include, each with the vehicles of its tag
   * @param excludedVehicleCounts the modes the tags of the level exclude, each with the vehicles of its tag
   * @param includedModes the modes decided included, added to
   * @param excludedModes the modes decided excluded, added to
   */
  private static void decideOpenModes(
      Map<Mode, Integer> includedVehicleCounts,
      Map<Mode, Integer> excludedVehicleCounts,
      Set<Mode> includedModes,
      Set<Mode> excludedModes) {
    var openModes = new HashSet<>(includedVehicleCounts.keySet());
    openModes.addAll(excludedVehicleCounts.keySet());
    openModes.removeAll(includedModes);
    openModes.removeAll(excludedModes);
    for (var mode : openModes) {
      /* no tag counts as naming more vehicles than any tag */
      boolean isIncluded = includedVehicleCounts.getOrDefault(mode, Integer.MAX_VALUE) <
          excludedVehicleCounts.getOrDefault(mode, Integer.MAX_VALUE);
      (isIncluded ? includedModes : excludedModes).add(mode);
    }
  }
  
  /** the network layer to use */
  private final MacroscopicNetworkLayer networkLayer;

  /** the layer's modes other than its rail modes, those travelling on rail track: the modes an access value can
   * exclude, as on a railway the access tag is about people, not the trains or trams of the line */
  private final Set<Mode> modesOtherThanRailModes;
    
  /** helper class to deal with parsing tags under the lanesMode tagging scheme for eligible modes */
  private OsmLanesModeTaggingSchemeHelper lanesModeSchemeHelper = null;
  
  /** helper class to deal with parsing tags under the modeLanes tagging scheme for eligible modes */
  private OsmModeLanesTaggingSchemeHelper modeLanesSchemeHelper = null;  

  /** The layer's modes the OSM modes map to, each with the number of vehicles of the key naming its OSM mode, the
   * fewest where several OSM modes map to one mode, such as bus and coach to bus
   *
   * @param vehicleCountByOsmMode the OSM modes, each with the number of vehicles of the key naming it
   * @return the layer's activated modes, each with its number of vehicles
   */
  private Map<Mode, Integer> getActivatedPlanitModesWithVehicleCount(Map<String, Integer> vehicleCountByOsmMode) {
    var vehicleCountByMode = new HashMap<Mode, Integer>();
    vehicleCountByOsmMode.forEach(
        (osmMode, vehicleCount) -> addMode(vehicleCountByMode, getActivatedPlanitMode(osmMode), vehicleCount));
    return vehicleCountByMode;
  }

  /** All modes that are explicitly made (un)available in a particular direction (without any further details are
   * identified via this method, e.g. bus:forward=yes
   *
   * @param tags to verify
   * @param isForwardDirection forward when true, backward otherwise
   * @param included when true included modes are identified, otherwise excluded modes
   * @return the mapped PLANitModes found, each with the number of vehicles of the key naming it
   */
  private Map<Mode, Integer> getModesForDirection(
      Map<String, String> tags, boolean isForwardDirection, boolean included) {
    String osmDirectionCondition= isForwardDirection ? OsmDirectionTags.FORWARD : OsmDirectionTags.BACKWARD;
    String[] accessValueTags =
        included ?  getSettings().getPositiveAccessValueTags() : getSettings().getNegativeAccessValueTags();
    /* found modes with given access value tags in explored direction */
    return getActivatedPlanitModesWithVehicleCount(OsmModeUtils.findOsmRoadModesWithValueTagAndVehicleCount(
        false, osmDirectionCondition, tags, accessValueTags));
  }

  /** see {@link #getModesForDirection(Map, boolean, boolean) */
  private Map<Mode, Integer> getExplicitlyIncludedModesForDirection(
      Map<String, String> tags, boolean isForwardDirection) {
    return getModesForDirection(tags, isForwardDirection, true /*included*/);
  }

  /** see {@link #getModesForDirection(Map, boolean, boolean) */
  private Map<Mode, Integer> getExplicitlyExcludedModesForDirection(
      Map<String, String> tags, boolean isForwardDirection) {
    return getModesForDirection(tags, isForwardDirection, false /*excluded*/);
  }

  /** Whenever a mode is tagged as a /<mode/>:oneway=no it implies it is available in both directions.
   * This is what is checked here. Typically used in conjunction with a oneway=yes tag but not necessarily
   * 
   * @param tags to verify
   * @return the mapped PLANitModes found, each with the number of vehicles of the key naming it
   */
  private Map<Mode, Integer> getExplicitlyIncludedModesNonOneWay(Map<String, String> tags) {
    return getActivatedPlanitModesWithVehicleCount(OsmModeUtils.findOsmRoadModesWithValueTagAndVehicleCount(
        true, OsmOneWayTags.ONEWAY, tags, OsmOneWayTags.NO));
  }

  /** Collect explicitly included modes for a bi-directional OSMway, that is NOT a one way, from the tags of the side
   * the explored direction drives on.
   * 
   * <ul>
   * <li>bicycle: when cycleway:<driving_location>=/<positive access value/></li>
   * <li>bus: when busway:<driving_location>=/<positive access value/></li>
   * </ul>
   * 
   * @param tags to find explicitly included (planit) modes from
   * @param isDrivingDirectionLocationLeft  flag indicating if driving location that is explored corresponds to the
   *                                       left hand side of the way
   * @return the included PLANit modes supported by the parser in the designated direction
   */  
  private Set<Mode> getExplicitlyIncludedModesTwoWayForLocation(
      Map<String, String> tags, boolean isDrivingDirectionLocationLeft) {
    Set<Mode> includedModes = new HashSet<Mode>();
    
    /* TAGGING SCHEMES - BUSWAY/CYCLEWAY */
    {
      /*... bicycles --> include when inclusion indicating tag is present for correct location [explored direction]*/
      if(getSettings().hasAnyMappedPlanitModeType(OsmRoadModeTags.BICYCLE) && OsmBicycleTags.isCyclewayIncludedForAnyOf(
          tags, isDrivingDirectionLocationLeft ? OsmBicycleTags.CYCLEWAY_LEFT : OsmBicycleTags.CYCLEWAY_RIGHT)) {
        /* cycleway scheme, location based (single) direction, see also
        https://wiki.openstreetmap.org/wiki/Bicycle example T4 */
        includedModes.add(getActivatedPlanitMode(OsmRoadModeTags.BICYCLE));
      }      
            
      /*... buses --> include when inclusion indicating tag is present for correct location [explored direction],
      see https://wiki.openstreetmap.org/wiki/Bus_lanes */
      if(getSettings().hasAnyMappedPlanitModeType(OsmRoadModeTags.BUS) &&
          OsmLaneTags.isLaneIncludedForAnyOf(tags,
              isDrivingDirectionLocationLeft ? OsmBusWayTags.BUSWAY_LEFT : OsmBusWayTags.BUSWAY_RIGHT)) {
        includedModes.add(getActivatedPlanitMode(OsmRoadModeTags.BUS));
      }       
      
    }      
  
    return includedModes;
  }

  /** Collect explicitly excluded modes for a bi-directional OSMway, that is NOT a one way.
   * 
   * <ul>
   * <li>bicycle: when cycleway:<driving_location>=separate, mapped as a way of its own</li>
   * </ul>
   * 
   * @param tags to find explicitly excluded (planit) modes from
   * @param isDrivingDirectionLocationLeft  flag indicating if driving location that is explored corresponds
   *                                        to the left hand side of the way
   * @return the excluded planit modes supported by the parser in the designated direction
   */    
  private Collection<? extends Mode> getExplicitlyExcludedModesTwoWayForLocation(
      Map<String, String> tags, boolean isDrivingDirectionLocationLeft) {
    Set<Mode> excludedModes = new HashSet<Mode>();
    /* LANE TAGGING SCHEMES - LANES:<MODE> and <MODE>:lanes are only included with tags when at least one lane is
    available, so not exclusions can be gathered from them*/
    
    /* TAGGING SCHEMES - BUSWAY/CYCLEWAY */
    {
      /*... bicycles --> exclude when mapped separately in location of explored driving direction*/
      if(getSettings().hasAnyMappedPlanitModeType(OsmRoadModeTags.BICYCLE) &&
          OsmBicycleTags.isCyclewaySeparateForAnyOf(tags,
              isDrivingDirectionLocationLeft ? OsmBicycleTags.CYCLEWAY_LEFT : OsmBicycleTags.CYCLEWAY_RIGHT)) {
        excludedModes.add(getActivatedPlanitMode(OsmRoadModeTags.BICYCLE));
      }      
            
      /*... for buses --> left and/or right non-presence explicit exclusions hardly exist, so not
      worthwhile checking for */
    } 
    return excludedModes; 
  }

  /** Collect explicitly included modes from the passed in tags but only for the oneway main direction.
   * 
   * A mode is considered explicitly included when
   * <ul>
   * <li>lanes:/<mode/>=*</li>
   * <li>/<mode/>:lanes=*</li>
   * <li>bicycle: when cycleway:\<any_location\>= see positive cycleway access values </li>
   * <li>bus: when busway:\<any_location\>=lane is present</li>
   * </ul>
   * 
   * cycleway positive access values=
   * <ul>
   * <li>lane</li>
   * <li>shared_lane</li>
   * <li>share_busway</li>
   * <li>share_busway</li>
   * <li>shoulder</li>
   * <li>track</li>
   * </ul>
   * </p>
   * <p>
   * 
   * @param tags to find explicitly included (planit) modes from
   * @return the included planit modes supported by the parser in the designated direction
   */  
  private Collection<? extends Mode> getExplicitlyIncludedModesOneWayMainDirection(Map<String, String> tags) {
    Set<Mode> includedModes = new HashSet<Mode>();
    
    /* LANE TAGGING SCHEMES - LANES:<MODE> and <MODE>:lanes */
    {
      /* see example of both lanes:mode and mode:lanes schemes specific for bus on
      https://wiki.openstreetmap.org/wiki/Bus_lanes, but works the same way for other modes */
      if(lanesModeSchemeHelper!=null && lanesModeSchemeHelper.hasEligibleModes()) {
        /* lanes:<mode>=* scheme, collect the modes available this way, e.g. bicycle, hgv, bus if eligible */        
        lanesModeSchemeHelper.getModesWithLanesWithoutDirection(tags).forEach(
            osmMode -> includedModes.add(getActivatedPlanitMode(osmMode)));
      }
      if(modeLanesSchemeHelper!=null && modeLanesSchemeHelper.hasEligibleModes()) {
        /* <mode>:lanes=* scheme, collect the modes available this way, e.g. bicycle, hgv, bus if eligible */        
        modeLanesSchemeHelper.getModesWithLanesWithoutDirection(tags).forEach(
            osmMode -> includedModes.add(getActivatedPlanitMode(osmMode)));
      }          
    }        
    
    /* TAGGING SCHEMES - BUSWAY/CYCLEWAY */
    {      
      /* RIGHT and LEFT on a oneway street DO NOT imply direction (unless possibly in the value but not via the key)
      
      /*... bicycles explore location specific (left, right) presence [main direction]*/
      if(getSettings().hasAnyMappedPlanitModeType(OsmRoadModeTags.BICYCLE) &&
          OsmBicycleTags.isCyclewayIncludedForAnyOf(
              tags, OsmBicycleTags.CYCLEWAY_LEFT, OsmBicycleTags.CYCLEWAY_RIGHT)) {
        includedModes.add(getActivatedPlanitMode(OsmRoadModeTags.BICYCLE));
      }          
      
      /*... for buses adopting the busway scheme approach [main direction] */   
      if(getSettings().hasAnyMappedPlanitModeType(OsmRoadModeTags.BUS) && OsmLaneTags.isLaneIncludedForAnyOf(
          tags, OsmBusWayTags.BUSWAY_LEFT, OsmBusWayTags.BUSWAY_RIGHT)) {
          includedModes.add(getActivatedPlanitMode(OsmRoadModeTags.BUS));
      }            
    }  
    
    return includedModes;
  }

  /** Collect explicitly excluded modes from the passed in tags but only for the oneway main direction.
   * 
   * A mode is considered explicitly excluded when
   * <ul>
   * <li>bicycle: when cycleway:<any_location>=separate, mapped as a way of its own</li>
   * </ul>
   * 
   * @param tags to find explicitly excluded (planit) modes from
   * @return the excluded planit modes supported by the parser in the designated direction
   */    
  private Set<Mode> getExplicitlyExcludedModesOneWayMainDirection(Map<String, String> tags) {
    Set<Mode> excludedModes = new HashSet<Mode>();  
    
    /* LANE TAGGING SCHEMES - LANES:<MODE> and <MODE>:lanes are only included with tags when at least one
    lane is available, so not exclusions can be gathered from them*/
    
    /* TAGGING SCHEMES - BUSWAY/CYCLEWAY */
    {
      /* alternatively the busway or cycleway scheme can be used, which has to be checked separately
      by mode since it is less generic */
      
      /*... bicycles --> left or right mapped separately [explored direction] */
      if(getSettings().hasAnyMappedPlanitModeType(OsmRoadModeTags.BICYCLE) && OsmBicycleTags.isCyclewaySeparateForAnyOf(
          tags, OsmBicycleTags.CYCLEWAY_LEFT, OsmBicycleTags.CYCLEWAY_RIGHT)) {
        excludedModes.add(getActivatedPlanitMode(OsmRoadModeTags.BICYCLE));
      }          
      
      /*... for buses --> left and/or right non-presence explicit exclusions hardly exist, so not worthwhile
      checking for */
    } 
    return excludedModes;
  }

  /** Collect explicitly included modes from the passed in tags but only for modes explicitly included in the
   * opposite direction of a one way OSM way
   * 
   * <ul>
   * <li>bicycle: when cycleway=opposite_X is present</li>
   * <li>bus: when busway=opposite_lane is present</li>
   * </ul>
   *  
   * @param tags to find explicitly included (planit) modes from
   * @return the included planit modes supported by the parser in the designated direction
   */  
  private Set<Mode> getExplicitlyIncludedModesOneWayOppositeDirection(Map<String, String> tags) {
    Set<Mode> includedModes = new HashSet<Mode>();
    
    /* TAGGING SCHEMES - BUSWAY/CYCLEWAY is the only scheme with opposite direction specific tags for oneway OSM ways*/
  
    /*... bicycle location [opposite direction], as per https://wiki.openstreetmap.org/wiki/Key:cycleway
    cycleway:left=opposite or cycleway:right=opposite are not valid*/
    if(getSettings().hasAnyMappedPlanitModeType(OsmRoadModeTags.BICYCLE) &&
        OsmBicycleTags.isOppositeCyclewayIncludedForAnyOf(
            tags, OsmBicycleTags.getCycleWayKeyTags(false /* no left right*/ ))) {
      includedModes.add(getActivatedPlanitMode(OsmRoadModeTags.BICYCLE));
    }
    
    /*... buses for busway scheme [opposite direction], see https://wiki.openstreetmap.org/wiki/Bus_lanes */
    if(getSettings().hasAnyMappedPlanitModeType(OsmRoadModeTags.BUS) && OsmLaneTags.isOppositeLaneIncludedForAnyOf(
        tags, OsmBusWayTags.getBuswaySchemeKeyTags())) {
      includedModes.add(getActivatedPlanitMode(OsmRoadModeTags.BUS));
    }          
    
    return includedModes;
  }

  /** Collect explicitly excluded modes from the passed in tags but only for modes explicitly excluded in the
   * opposite direction of a one way OSM way. These are always and only:
   * 
   * <ul>
   * <li>all vehicular modes</li>
   * </ul>
   *
   * @return the included PLANit modes supported by the parser in the designated direction
   */  
  private Collection<? extends Mode> getExplicitlyExcludedModesOneWayOppositeDirection() {
    /* vehicular modes are excluded, equates to
    vehicle:<direction>=no see https://wiki.openstreetmap.org/wiki/Key:oneway */
    var excludedVehicleModes = OsmRoadModeCategoryTags.getRoadModesByCategory(OsmRoadModeCategoryTags.VEHICLE);
    var excludedCombinedModes = new HashSet<>(excludedVehicleModes);
    /* in case rail way is marked as one way, we exclude all rail modes as well */
    excludedCombinedModes.addAll(OsmRailModeTags.getSupportedRailModeTags());
    return getActivatedPlanitModes(excludedCombinedModes);
  }

  /** Collect the modes the tags for a direction include and exclude in the explored direction, the first level of
   * {@link #getModesDecidedByTags(Map, boolean, OsmNetworkReaderSettings, boolean)}, each with the number of vehicles
   * the tag naming it names.
   * <p>
   * Modes are included when tagged 
   * </p>
   * <ul>
   * <li>/<mode/>:oneway=no, in both directions, and cycleway:/<side/>:oneway=no for bicycles</li>
   * <li>/<mode/>:/<explored_direction/>=/<positive access value/></li>
   * <li>lanes:/<mode/>:/<explored_direction/>=* and /<mode/>:lanes:/<explored_direction/>=*</li>
   * <li>on a one way, against the flow, with an opposite lane, and in the main direction, with a lane of the mode or a
   * cycle or bus lane on a side</li>
   * <li>on a two way, with a cycle or bus lane on the side the explored direction drives on</li>
   * </ul>
   * <p>
   * and excluded when
   * </p>
   * <ul>
   * <li>tagged /<mode/>:/<explored_direction/>=/<negative access value/></li>
   * <li>against the flow of a one way, every vehicle, as {@code vehicle:backward=no}</li>
   * <li>against the direction of a roundabout, every mode</li>
   * <li>tagged with a cycleway mapped separately on the side the explored direction drives on</li>
   * </ul>
   * 
   * @param tags to find the modes from
   * @param isForwardDirection  flag indicating if we are conducting this method in forward direction or not
   *                            (forward being in the direction of how the geometry is provided)
   * @param settings to access the mapping from OSM modes to PLANit modes and the country
   * @param includedVehicleCounts to add the included modes to, each with the number of vehicles of its tag
   * @param excludedVehicleCounts to add the excluded modes to, each with the number of vehicles of its tag
   */
  private void collectModesNamedByDirectionTags(
      Map<String, String> tags,
      boolean isForwardDirection,
      OsmNetworkReaderSettings settings,
      Map<Mode, Integer> includedVehicleCounts,
      Map<Mode, Integer> excludedVehicleCounts) {
    
    /* ...all modes --> tagged with oneway:<mode>=no signify access BOTH directions and should be included.
    Regarded as generic because can be used on non-oneway streets */
    addModesWithVehicleCounts(includedVehicleCounts, getExplicitlyIncludedModesNonOneWay(tags));
    
    /* ...all modes --> inclusions and exclusions in explicit directions matching our explored direction,
    e.g. bicycle:forward=yes based*/
    addModesWithVehicleCounts(includedVehicleCounts, getExplicitlyIncludedModesForDirection(tags, isForwardDirection));
    addModesWithVehicleCounts(excludedVehicleCounts, getExplicitlyExcludedModesForDirection(tags, isForwardDirection));
    
    /* LANE TAGGING SCHEMES - LANES:<MODE> and <MODE>:lanes */
    {
      /* see example of both lanes:mode and mode:lanes schemes specific for bus
      on https://wiki.openstreetmap.org/wiki/Bus_lanes, but works the same way for other modes */
      if(lanesModeSchemeHelper!=null && lanesModeSchemeHelper.hasEligibleModes()) {
        /* lanes:<mode>:<direction>=* scheme, collect the modes available this way, e.g. bicycle, hgv, bus if
        eligible */
        lanesModeSchemeHelper.getModesWithLanesInDirection(tags, isForwardDirection).forEach(
            osmMode -> addMode(includedVehicleCounts, getActivatedPlanitMode(osmMode), ONE_VEHICLE));
      }if(modeLanesSchemeHelper!=null && modeLanesSchemeHelper.hasEligibleModes()) {
        /* <mode>:lanes:<direction>=* scheme, collect the modes available this way, e.g. bicycle, hgv, bus if
        eligible */
        modeLanesSchemeHelper.getModesWithLanesInDirection(tags, isForwardDirection).forEach(
            osmMode -> addMode(includedVehicleCounts, getActivatedPlanitMode(osmMode), ONE_VEHICLE));
      }
    }
    
    /*...bicycle --> a cycle lane on either side that is explicitly in both directions, non-oneway, see also
    https://wiki.openstreetmap.org/wiki/Bicycle example T2 */
    if(getSettings().hasAnyMappedPlanitModeType(OsmRoadModeTags.BICYCLE) &&
        OsmBicycleTags.isNoOneWayCyclewayInAnyLocation(tags)) {
      addMode(includedVehicleCounts, getActivatedPlanitMode(OsmRoadModeTags.BICYCLE), ONE_VEHICLE);
    }
      
    if(tags.containsKey(OsmOneWayTags.ONEWAY)){
      /* ONE WAY tagged way (RIGHT and LEFT on a oneway street DO NOT imply direction)*/
      final String oneWayValueTag = tags.get(OsmOneWayTags.ONEWAY);
      String osmDirectionValue = isForwardDirection ? OsmOneWayTags.ONE_WAY_REVERSE_DIRECTION : OsmOneWayTags.YES;

      if(oneWayValueTag.equals(osmDirectionValue)) {
        /* ONE WAY OPPOSITE DIRECTION: every vehicle excluded, as vehicle:<direction>=no, but for opposite lanes */
        addModes(includedVehicleCounts, getExplicitlyIncludedModesOneWayOppositeDirection(tags), ONE_VEHICLE);
        addModes(excludedVehicleCounts, getExplicitlyExcludedModesOneWayOppositeDirection(),
            OsmRoadModeCategoryTags.getRoadModesByCategory(OsmRoadModeCategoryTags.VEHICLE).size());
      }else if(OsmTagUtils.matchesAnyValueTag(
          oneWayValueTag, OsmOneWayTags.ONE_WAY_REVERSE_DIRECTION, OsmOneWayTags.YES)) {
        /* ONE WAY MAIN DIRECTION */
        addModes(includedVehicleCounts, getExplicitlyIncludedModesOneWayMainDirection(tags), ONE_VEHICLE);
        addModes(excludedVehicleCounts, getExplicitlyExcludedModesOneWayMainDirection(tags), ONE_VEHICLE);
      }
    }else {
      /* BIDIRECTIONAL WAY: RIGHT and LEFT now DO IMPLY DIRECTION, unless indicated otherwise, see
      https://wiki.openstreetmap.org/wiki/Bicycle. The country decides the side: driving on the left, the forward
      direction drives on the left side of the way and the backward direction on the right, and the reverse when
      driving on the right */
      boolean isLeftHandDrive = DrivingDirectionDefaultByCountry.isLeftHandDrive(settings.getCountryName());
      boolean isDrivingDirectionLocationLeft = isForwardDirection == isLeftHandDrive;
      addModes(includedVehicleCounts,
          getExplicitlyIncludedModesTwoWayForLocation(tags, isDrivingDirectionLocationLeft), ONE_VEHICLE);
      addModes(excludedVehicleCounts,
          getExplicitlyExcludedModesTwoWayForLocation(tags, isDrivingDirectionLocationLeft), ONE_VEHICLE);
    }
    
    /* ... roundabout is implicitly one way without being tagged as such, all modes in non-main direction are to
    be excluded */
    if(OsmJunctionTags.isPartOfCircularWayJunction(tags) &&
        OsmWayUtils.isCircularWayDirectionClosed(tags, isForwardDirection, settings.getCountryName())) {
      addModes(excludedVehicleCounts, networkLayer.getSupportedModes(), EVERY_MODE);
    }
  }

  /** Collect the modes the tags for both directions include and exclude, the second level of
   * {@link #getModesDecidedByTags(Map, boolean, OsmNetworkReaderSettings, boolean)}, each with the number of vehicles
   * the tag naming it names.
   * <p>
   * Modes are included when tagged
   * </p>
   * <ul>
   * <li>/<mode/>=/<positive access value/> and access:/<mode/>=/<positive access value/></li>
   * <li>cycleway=/<positive value/> or cycleway:both=/<positive value/>, if bicycles</li>
   * <li>with a sidewalk or footway, if pedestrian</li>
   * <li>route=ferry, for the ferry modes</li>
   * <li>railway=/<type/> on a road, for the rail modes that railway type allows, if the railway type is read</li>
   * </ul>
   * <p>
   * and excluded when tagged
   * </p>
   * <ul>
   * <li>/<mode/>=/<negative access value/></li>
   * <li>cycleway=separate or cycleway:both=separate, mapped as a way of its own, if bicycles</li>
   * <li>with a sidewalk or footway mapped as a way of its own, sidewalk=separate, if pedestrian</li>
   * </ul>
   *
   * @param tags to find the modes from
   * @param settings to know which parsers are active and the mapping from OSM modes to PLANit modes
   * @param includedVehicleCounts to add the included modes to, each with the number of vehicles of its tag
   * @param excludedVehicleCounts to add the excluded modes to, each with the number of vehicles of its tag
   */
  private void collectModesNamedByTagsForBothDirections(
      Map<String, String> tags,
      OsmNetworkReaderSettings settings,
      Map<Mode, Integer> includedVehicleCounts,
      Map<Mode, Integer> excludedVehicleCounts) {

    /* ...all modes --> general inclusions <mode>= and access:<mode>=, and exclusions <mode>=, in both directions */
    if(settings.isHighwayParserActive()) {
      addModesWithVehicleCounts(includedVehicleCounts, getActivatedPlanitModesWithVehicleCount(
          OsmModeUtils.findOsmRoadModesWithValueTagAndVehicleCount(
              false, null, tags, getSettings().getPositiveAccessValueTags())));
      addModesWithVehicleCounts(includedVehicleCounts, getActivatedPlanitModesWithVehicleCount(
          OsmModeUtils.findOsmRoadModesWithValueTagAndVehicleCount(
              true, OsmAccessTags.ACCESS, tags, getSettings().getPositiveAccessValueTags())));
    }
    addModesWithVehicleCounts(excludedVehicleCounts, getActivatedPlanitModesWithVehicleCount(
        OsmModeUtils.findOsmRoadModesWithValueTagAndVehicleCount(
            false, null, tags, getSettings().getNegativeAccessValueTags())));
    if(settings.isRailwayParserActive()) {
      addModes(includedVehicleCounts, getActivatedPlanitModes(
          OsmModeUtils.getOsmRailModesWithValueTag(tags, getSettings().getPositiveAccessValueTags())), ONE_VEHICLE);
    }
    if(settings.isWaterwayParserActive()) {
      addModes(includedVehicleCounts, getActivatedPlanitModes(
          OsmModeUtils.getOsmWaterModesWithValueTag(tags, getSettings().getPositiveAccessValueTags())), ONE_VEHICLE);
    }

    /* route=ferry is also saying explicitly we allow ferry explicitly (even if for example access=NO)*/
    if(settings.isWaterwayParserActive() && OsmWaterwayTags.isWaterWayTaggedFerryRoute(tags)) {
      addModes(includedVehicleCounts,
          getActivatedPlanitModes(OsmWaterModeTags.getSupportedWaterModeTags()), ONE_VEHICLE);
    }

    /* railway=<type> on a road says the rail modes of that type run there too, as on a street with tram tracks: the
    way is read as its road type, which allows no rail mode */
    if(settings.isRailwayParserActive() && OsmHighwayTags.hasHighwayKeyTag(tags)
        && OsmRailwayTags.hasRailwayKeyTag(tags)) {
      var railwayType = tags.get(OsmRailwayTags.getRailwayKeyTag());
      if(settings.getRailwaySettings().isOsmRailwayTypeActivated(railwayType)) {
        addModes(includedVehicleCounts, getActivatedPlanitModes(
            settings.getRailwaySettings().collectAllowedOsmRailwayModes(railwayType)), ONE_VEHICLE);
      }
    }

    /*...bicycle --> explicitly tagged cycleway, of the way or on both sides */
    if(settings.hasAnyMappedPlanitModeType(OsmRoadModeTags.BICYCLE)) {
      if(OsmBicycleTags.isCyclewayIncludedForAnyOf(tags, OsmBicycleTags.CYCLEWAY, OsmBicycleTags.CYCLEWAY_BOTH)) {
        addMode(includedVehicleCounts, getActivatedPlanitMode(OsmRoadModeTags.BICYCLE), ONE_VEHICLE);
      }
      if(OsmBicycleTags.isCyclewaySeparateForAnyOf(tags, OsmBicycleTags.CYCLEWAY, OsmBicycleTags.CYCLEWAY_BOTH)) {
        addMode(excludedVehicleCounts, getActivatedPlanitMode(OsmRoadModeTags.BICYCLE), ONE_VEHICLE);
      }
    }

    /* ...pedestrian modes can also be added or excluded by means of sidewalks, footways, etc. Note that pedestrians
    can always move in both direction is any infrastructure is present */
    if(settings.hasMappedPlanitModeType(OsmRoadModeTags.FOOT)) {
      if(OsmPedestrianTags.hasExplicitlyIncludedSidewalkOrFootway(tags)) {
        addMode(includedVehicleCounts, getActivatedPlanitMode(OsmRoadModeTags.FOOT), ONE_VEHICLE);
      }
      if(OsmPedestrianTags.hasExplicitSidewalkOrFootwayWithAccessValue(tags, OsmPedestrianTags.SEPARATE)) {
        addMode(excludedVehicleCounts, getActivatedPlanitMode(OsmRoadModeTags.FOOT), ONE_VEHICLE);
      }
    }
  }

  /** Collect the modes the tags of a way include and exclude in the explored direction, before {@code access=} and the
   * default of the way's type, see the parser.
   * <p>
   * OSM tags often disagree about a mode, such as {@code motor_vehicle=no} with {@code bus=designated}, or
   * {@code oneway=yes} with {@code oneway:bicycle=no}. As OSM intends, the most specific tag decides: first the tags
   * for the explored direction, see {@link #collectModesNamedByDirectionTags}, then, for the modes still open, the
   * tags for both directions, see {@link #collectModesNamedByTagsForBothDirections}. Within each, the tag naming the
   * fewest vehicles decides a mode: a tag of the mode, such as {@code bus=designated} or a cycle lane, names one, a key
   * of a category names its vehicles, so {@code psv} comes before {@code motor_vehicle} and {@code vehicle}, a one way
   * names every vehicle, as {@code vehicle:backward=no}, and a roundabout every mode. Where tags naming as many
   * vehicles disagree, the mode is excluded. So a mode is never both included and excluded, and the order the parser
   * applies them in decides nothing
   * </p>
   *
   * @param tags to find the modes from
   * @param isForwardDirection  flag indicating if we are conducting this method in forward direction or not
   *                            (forward being in the direction of how the geometry is provided)
   * @param settings to access the mapping from OSM modes to PLANit modes
   * @param included when true the included modes are given, otherwise the excluded modes
   * @return the included or the excluded modes
   */
  private Set<Mode> getModesDecidedByTags(
      Map<String, String> tags, boolean isForwardDirection, OsmNetworkReaderSettings settings, boolean included) {
    var includedModes = new HashSet<Mode>();
    var excludedModes = new HashSet<Mode>();

    var includedByDirectionTags = new HashMap<Mode, Integer>();
    var excludedByDirectionTags = new HashMap<Mode, Integer>();
    collectModesNamedByDirectionTags(
        tags, isForwardDirection, settings, includedByDirectionTags, excludedByDirectionTags);
    decideOpenModes(includedByDirectionTags, excludedByDirectionTags, includedModes, excludedModes);

    var includedByTagsForBothDirections = new HashMap<Mode, Integer>();
    var excludedByTagsForBothDirections = new HashMap<Mode, Integer>();
    collectModesNamedByTagsForBothDirections(
        tags, settings, includedByTagsForBothDirections, excludedByTagsForBothDirections);
    decideOpenModes(includedByTagsForBothDirections, excludedByTagsForBothDirections, includedModes, excludedModes);

    return included ? includedModes : excludedModes;
  }

  /**
   * Updates mode restrictions based on a specific access key and its raw value. A value granting access includes the
   * modes the way's type allows, a value naming a mode includes it and excludes every other mode but the rail modes,
   * and a value denying access, such as {@code private} or {@code no}, excludes every mode but the rail modes.
   * <p>
   * The rail modes are never excluded, as on a railway the access tag is about people, not the trains or trams of the
   * line: a track tagged {@code access=private} still carries them. They are left to the tags naming them and the
   * default of the way's type, so {@code railway=light_rail} keeps light rail
   * </p>
   *
   * @param rawAccessValue             the raw access value string for that key
   * @param tags                  the OSM tags map for the current way
   * @param includedModesToUpdate set of modes to include/allow
   * @param excludedModesToUpdate set of modes to exclude/disallow
   */
  private void updateAccessValueBasedModeRestrictions(
      final String rawAccessValue, final Map<String, String> tags,
      final Set<Mode> includedModesToUpdate, final Set<Mode> excludedModesToUpdate) {

    if (rawAccessValue == null || rawAccessValue.isBlank()) {
      return;
    }

    String accessValue = rawAccessValue.replaceAll(
        OsmTagUtils.VALUETAG_SPECIALCHAR_STRIP_REGEX, "");

    /* access=<positive>*/
    if(OsmTagUtils.matchesAnyValueTag(accessValue, getSettings().getPositiveAccessValueTags())) {

      Collection<String> osmAllowedModesForWayType = null;
      if(OsmHighwayTags.hasHighwayKeyTag(tags)) {
        osmAllowedModesForWayType = getSettings().getHighwaySettings().collectAllowedOsmHighwayModes(
            tags.get(OsmHighwayTags.getHighwayKeyTag()));
      }else if(OsmRailwayTags.hasRailwayKeyTag(tags)) {
        osmAllowedModesForWayType = getSettings().getRailwaySettings().collectAllowedOsmRailwayModes(
            tags.get(OsmRailwayTags.getRailwayKeyTag()));
      }else if(OsmWaterwayTags.isWaterBasedWay(tags)) {
        String waterKey = OsmWaterwayTags.getUsedKeyTag(tags);
        osmAllowedModesForWayType = getSettings().getWaterwaySettings().collectAllowedOsmWaterwayModes(
            tags.get(waterKey));
      }else {
        /* no other major types yet supported */
      }

      if(!CollectionUtils.nullOrEmpty(osmAllowedModesForWayType)) {
        Set<Mode> allowedModes = getActivatedPlanitModes(osmAllowedModesForWayType);
        allowedModes.retainAll(networkLayer.getSupportedModes());
        includedModesToUpdate.addAll(allowedModes);
      }
      includedModesToUpdate.removeAll(excludedModesToUpdate);
    }
    /* access=<mode>*/
    else if(OsmTagUtils.matchesAnyValueTag(accessValue, OsmRoadModeTags.getSupportedRoadModeTagsAsArray()) ||
        OsmTagUtils.matchesAnyValueTag(accessValue, OsmRailModeTags.getSupportedRailModeTagsAsArray())){
      includedModesToUpdate.add(getActivatedPlanitMode(accessValue));
      excludedModesToUpdate.addAll(modesOtherThanRailModes);
      excludedModesToUpdate.removeAll(includedModesToUpdate);
    }
    /* access=<negative>*/
    else if(OsmTagUtils.matchesAnyValueTag(accessValue, getSettings().getNegativeAccessValueTags())){
      excludedModesToUpdate.addAll(modesOtherThanRailModes);
      excludedModesToUpdate.removeAll(includedModesToUpdate);
    }
  }

  /** The modes given, in the order of the layer's modes, so each read gives them in the same order
   * 
   * @param modes to put in order
   * @return the modes in the order of the layer's modes, each once
   */
  private List<Mode> sortInLayerOrder(Collection<Mode> modes) {
    return networkLayer.getSupportedModes().stream()
        .filter(modes::contains)
        .collect(Collectors.toList());
  }

  /** Constructor
   * 
   * @param settings to use
   * @param networkLayer this parser is applied to
   */
  public OsmNetworkLayerModeConversion(OsmNetworkReaderSettings settings, MacroscopicNetworkLayer networkLayer) {
    super(settings, networkLayer.getSupportedModes());

    this.networkLayer = networkLayer;
    this.modesOtherThanRailModes = networkLayer.getSupportedModes().stream()
        .filter(mode -> !mode.isRailMode())
        .collect(Collectors.toUnmodifiableSet());

    /* initialise the tagging scheme helpers based on the registered modes */
    if(OsmLanesModeTaggingSchemeHelper.requireLanesModeSchemeHelper(settings, networkLayer)) {
      this.lanesModeSchemeHelper = new OsmLanesModeTaggingSchemeHelper(
          OsmLanesModeTaggingSchemeHelper.getEligibleLanesModeSchemeHelperModes(settings, networkLayer));
    }
    if(OsmModeLanesTaggingSchemeHelper.requireLanesModeSchemeHelper(settings, networkLayer)) {
      this.modeLanesSchemeHelper = new OsmModeLanesTaggingSchemeHelper(
          OsmModeLanesTaggingSchemeHelper.getEligibleModeLanesSchemeHelperModes(settings, networkLayer));
    }     
  }

  /** Collect explicitly included modes from the passed in tags, in the explored direction: the modes the tags decide
   * included, before {@code access=} and the default of the way's type, see
   * {@link #getModesDecidedByTags(Map, boolean, OsmNetworkReaderSettings, boolean)}. They never share a mode with
   * {@link #getExplicitlyExcludedModes(Map, boolean, OsmNetworkReaderSettings)}: where tags disagree about a mode, the
   * most specific decides, the tags for the explored direction first, then the tags for both directions, each by the
   * tag naming the fewest vehicles, so {@code bus=designated} wins over {@code motor_vehicle=no}
   * 
   * @param tags to find explicitly included (PLANit) modes from
   * @param isForwardDirection  flag indicating if we are conducting this method in forward direction or not
   *                            (forward being in the direction of how the geometry is provided)
   * @param settings to access mapping from osm modes to PLANit modes
   * @return the included PLANit modes supported by the parser in the designated direction
   */
  public Set<Mode> getExplicitlyIncludedModes(
      Map<String, String> tags, boolean isForwardDirection, OsmNetworkReaderSettings settings) {
    return getModesDecidedByTags(tags, isForwardDirection, settings, true /*included*/);
  }

  /** Collect explicitly excluded modes from the passed in tags, in the explored direction: the modes the tags decide
   * excluded, before {@code access=} and the default of the way's type, see
   * {@link #getModesDecidedByTags(Map, boolean, OsmNetworkReaderSettings, boolean)}. They never share a mode with
   * {@link #getExplicitlyIncludedModes(Map, boolean, OsmNetworkReaderSettings)}: where tags disagree about a mode, the
   * most specific decides, the tags for the explored direction first, then the tags for both directions, each by the
   * tag naming the fewest vehicles, so against the flow of {@code oneway=yes} only the modes tagged against it, such as
   * by {@code oneway:bicycle=no}, are not excluded
   * 
   * @param tags to find explicitly excluded (PLANit) modes from
   * @param isForwardDirection  flag indicating if we are conducting this method in forward direction or not
   *                            (forward being in the direction of how the geometry is provided)
   * @param settings required for access to mode mapping between osm modes and PLANit modes
   * @return the excluded PLANit modes supported by the parser in the designated direction
   */
  public Set<Mode> getExplicitlyExcludedModes(
      final Map<String, String> tags, final boolean isForwardDirection, final OsmNetworkReaderSettings settings) {
    return getModesDecidedByTags(tags, isForwardDirection, settings, false /*excluded*/);
  }
  
  /** Update the passed in included and excluded mode sets from the access=? tag. It never excludes a rail mode, as on
   * a railway the access tag is about people, not the trains or trams of the line.
   *
   * <p>
   *   The modes already included/excluded take precedence over newly found access restrictions/relaxations, which are
   *   checked against them when updating
   * </p>
   *
   * @param accessKeyToUse        the specific OSM tag key to retrieve (e.g., ACCESS or access:lanes if value
   *                              is not lane specific)
   * @param tags           the OSM tags map for the current way
   * @param includedModesToUpdate the set to supplement with found access information of allowed modes,
   *                              e.g. access=yes, access=bus, etc.
   * @param excludedModesToUpdate the set to supplement with found access information of disallowed modes,
   *                              e.g. access=no, etc.
   */
  public void updateNonLaneBasedAccessKeyBasedModeRestrictions(
      String accessKeyToUse, final Map<String, String> tags,
      final Set<Mode> includedModesToUpdate, final Set<Mode> excludedModesToUpdate) {

    // directly pass one as we only have a single access value for our key
    String rawAccess = tags.get(accessKeyToUse);
    updateAccessValueBasedModeRestrictions(rawAccess, tags, includedModesToUpdate, excludedModesToUpdate);
  }

  /**
   * Updates mode restrictions from lane-specific access values separated by pipes (e.g., destination|yes|no). Each
   * lane is evaluated on its own using the access key value helper, and the lanes are combined as the union of their
   * inclusions and the intersection of their exclusions.
   * <p>
   *   The modes already included/excluded take precedence over newly found access restrictions/relaxations, which are
   *   checked against them when updating
   * </p>
   *
   * @param accessKeyToUse        the specific OSM tag key being evaluated (e.g., access or access:lanes)
   * @param tags                  the OSM tags map for the current way
   * @param includedModesToUpdate set of modes to include/allow
   * @param excludedModesToUpdate set of modes to exclude/disallow
   */
  public void updateLaneBasedAccessKeyRestrictions(
      final String accessKeyToUse, final Map<String, String> tags,
      final Set<Mode> includedModesToUpdate, final Set<Mode> excludedModesToUpdate) {

    String laneAccessValue = tags.get(accessKeyToUse);
    if (laneAccessValue == null || !laneAccessValue.contains("|")) {
      return;
    }

    String[] lanes = laneAccessValue.split("\\|", -1);

    Set<Mode> accumulatedInclusions = new HashSet<>();
    Set<Mode> commonExclusions = null;

    // process per lane and take union/intersection of included/excluded modes found
    for (String singleLaneRawAccessValue : lanes) {
      String cleanLane = singleLaneRawAccessValue.replaceAll(
          OsmTagUtils.VALUETAG_SPECIALCHAR_STRIP_REGEX, "").trim();
      Set<Mode> laneInclusions = new HashSet<>();
      Set<Mode> laneExclusions = new HashSet<>();

      updateAccessValueBasedModeRestrictions(cleanLane, tags, laneInclusions, laneExclusions);
      accumulatedInclusions.addAll(laneInclusions);
      if (commonExclusions == null) {
        commonExclusions = new HashSet<>(laneExclusions);
      } else {
        commonExclusions.retainAll(laneExclusions);
      }
    }

    // Precedence rule: Mode-specific tags (already in the target sets) trump lane/general access.
    // Lane inclusions cannot add a mode if it was already explicitly excluded
    accumulatedInclusions.removeAll(excludedModesToUpdate);
    includedModesToUpdate.addAll(accumulatedInclusions);

    // finalize
    includedModesToUpdate.addAll(accumulatedInclusions);
    if (commonExclusions != null) {
      excludedModesToUpdate.addAll(commonExclusions);
    }
  }

  /** Find who pays on a tolled way: the layer's modes that pay there, from its toll tags, without any amount
   * <p>
   * For each OSM road mode the most specific toll key naming it decides, see
   * {@link OsmModeUtils#findOsmRoadModesWithValueTagAndVehicleCount}, and the OSM modes given yes and no map to the
   * layer's activated modes as access tags do, so a toll tag naming only a deactivated mode counts for nothing. A mode
   * some of whose vehicles are given yes and others no pays, with a warning, so a toll road does not let it through
   * free. Then the first that fits decides:
   * </p>
   * <ul>
   * <li>no {@code toll=yes}, such as {@code toll:hgv=yes} only: the modes given yes pay, by name;</li>
   * <li>a ferry, or a highway where no road mode allowed pays by default and is not given no, such as a ramp for buses
   * only: the road modes allowed and those given yes pay, less those given no, by name. The ferry mode is not a road
   * mode, so it never pays;</li>
   * <li>a mode given yes that does not pay by default, such as {@code toll:bicycle=yes}: the road modes allowed that
   * pay by default and those given yes pay, less those given no, by name;</li>
   * <li>modes given no, such as {@code toll:motorcycle=no}: those modes are exempted;</li>
   * <li>otherwise who pays is not given, so the modes that pay by default pay.</li>
   * </ul>
   *
   * @param osmWayId of the way, naming it in the warning
   * @param tags of the way
   * @param roadModesAllowed the layer's road modes that any link segment of the way allows
   * @return who pays, null when no mode pays, so the way is not tolled
   */
  public PricedModeSelection findPricedModeSelection(
      long osmWayId, Map<String, String> tags, Collection<Mode> roadModesAllowed) {
    var activatedModesGivenYes = getActivatedPlanitModes(
        OsmModeUtils.getPrefixedOsmRoadModesWithValueTag(OsmTollTags.TOLL, tags, OsmTags.YES));
    var activatedModesGivenNo = getActivatedPlanitModes(
        OsmModeUtils.getPrefixedOsmRoadModesWithValueTag(OsmTollTags.TOLL, tags, OsmTags.NO));

    var modesDisagreeing = sortInLayerOrder(activatedModesGivenYes).stream()
        .filter(activatedModesGivenNo::contains)
        .collect(Collectors.toList());
    if (!modesDisagreeing.isEmpty()) {
      activatedModesGivenNo.removeAll(modesDisagreeing);
      LOGGER.warning(String.format(
          "Toll tags of OSM way %d let some vehicles of mode(s) %s pay and others not, the mode(s) pay", osmWayId,
          modesDisagreeing.stream().map(Mode::getName).collect(Collectors.joining(","))));
    }

    Collection<Mode> modesThatPay;
    if (!OsmTagUtils.keyMatchesAnyValueTag(tags, OsmTollTags.TOLL, OsmTags.YES)) {
      modesThatPay = activatedModesGivenYes;
    } else if (OsmWaterwayTags.isWaterBasedWay(tags) || roadModesAllowed.stream().noneMatch(
        mode -> PricedModeSelection.isPricedByDefault(mode) && !activatedModesGivenNo.contains(mode))) {
      modesThatPay = Stream.concat(roadModesAllowed.stream(), activatedModesGivenYes.stream())
          .filter(mode -> !activatedModesGivenNo.contains(mode))
          .collect(Collectors.toList());
    } else if (activatedModesGivenYes.stream().anyMatch(mode -> !PricedModeSelection.isPricedByDefault(mode))) {
      modesThatPay = Stream.concat(
              roadModesAllowed.stream().filter(PricedModeSelection::isPricedByDefault), activatedModesGivenYes.stream())
          .filter(mode -> !activatedModesGivenNo.contains(mode))
          .collect(Collectors.toList());
    } else {
      return activatedModesGivenNo.isEmpty() ? PricedModeSelection.unspecified() :
          PricedModeSelection.exempting(sortInLayerOrder(activatedModesGivenNo));
    }

    var pricedModes = sortInLayerOrder(modesThatPay);
    return pricedModes.isEmpty() ? null : PricedModeSelection.named(pricedModes);
  }
}
