package org.goplanit.osm.tags;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * OSM "highway" values, e.g. {@code highway=<option>}. Tags specific to the Ptv1 scheme are collected via the
 * OsmPtv1 tags class and integrated in the collections managed by this class.
 * 
 * @author markr
 *
 */
public class OsmHighwayTags {

  /** the OSM highway values of ramps, the roads joining others such as on and off ramps, {@code highway=*_link} */
  private static final Set<String> RAMP_HIGHWAY_VALUE_TAGS = Set.of(
      OsmHighwayTags.MOTORWAY_LINK, OsmHighwayTags.TRUNK_LINK, OsmHighwayTags.PRIMARY_LINK,
      OsmHighwayTags.SECONDARY_LINK, OsmHighwayTags.TERTIARY_LINK);

  /**
   * Dummy constructor
   */
  private OsmHighwayTags(){}
  
    /** all currently available osm highway tags that can represent a road link, the number is used for ordering,
     * so we can compare importance */
    static final Map<String,Integer> ROADBASED_HIGHWAY_VALUE_TAGS = new HashMap<>();
    
    /** all currently supported highway tags that represent geographic areas, e.g. rest areas on top or alongside
     * a road , this is a subset of
     * the {@code NON_ROADBASED_HIGHWAY_VALUE_TAGS} */
    static final Set<String> AREABASED_OSM_HIGHWAY_VALUE_TAGS = new HashSet<>();
    
    /**
     * the OSM highway values that are marked as non-road types, i.e., they can never be activated to be converted
     * into links
     */
    static final Set<String> NON_ROADBASED_HIGHWAY_VALUE_TAGS = new HashSet<>();
    
    
    /**
     * populate the available highway tags
     */
    private static void populateRoadBasedOsmHighwayTags() {
      ROADBASED_HIGHWAY_VALUE_TAGS.put(MOTORWAY,1);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(MOTORWAY_LINK,2);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(TRUNK,3);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(TRUNK_LINK,4);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(PRIMARY,5);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(PRIMARY_LINK,6);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(SECONDARY,7);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(SECONDARY_LINK,8);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(TERTIARY,9);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(TERTIARY_LINK,10);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(BUSWAY,11);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(SERVICE,12);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(RESIDENTIAL,13);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(LIVING_STREET,14);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(TRACK,15);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(ROAD,16);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(TURNING_CIRCLE,17);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(RACEWAY,18);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(CYCLEWAY,19);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(PEDESTRIAN,20);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(FOOTWAY,21);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(STEPS,22);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(CORRIDOR,23);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(ELEVATOR,24);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(BRIDLEWAY,25);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(PATH,26);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(PROPOSED,27);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(CONSTRUCTION,28);
      ROADBASED_HIGHWAY_VALUE_TAGS.put(UNCLASSIFIED,29);
    }
    
    /**
     * populate the available highway area tags. They identify ways tagged as highways that are NOT highways in the
     * traditional sense, their tags showing they represent something else than a road. A subset of the non road based
     * highway value tags
     * 
     * <ul>
     * <li>platform</li>
     * <li>services</li>
     * <li>rest_area</li>
     * </ul>
     */
    private static void populateAreaBasedOsmHighwayValueTags() {
      AREABASED_OSM_HIGHWAY_VALUE_TAGS.add(SERVICES);
      AREABASED_OSM_HIGHWAY_VALUE_TAGS.add(REST_AREA);
      AREABASED_OSM_HIGHWAY_VALUE_TAGS.addAll(OsmPtv1Tags.getAreaBasedHighwayValueTags());
      AREABASED_OSM_HIGHWAY_VALUE_TAGS.addAll(OsmPtv1Tags.getAreaBasedRailwayValueTags());
    }      
    
    /**
     * Some OSM highway types are not roads at all. They are listed here to avoid warnings for a highway type that
     * matches neither an activated nor a deactivated type: such a type is either unknown or a non-road type, and this
     * listing filters out the latter. Area based highway value tags are a subset of the non road based highway tags.
     * 
     * <ul>
     * <li>BUS_STOP</li>
     * </ul>
     */
    private static void populateNonRoadBasedOsmHighwayTags(){
      NON_ROADBASED_HIGHWAY_VALUE_TAGS.addAll(AREABASED_OSM_HIGHWAY_VALUE_TAGS);      
    }      
    
    static {
      populateRoadBasedOsmHighwayTags();  
      populateAreaBasedOsmHighwayValueTags();
      populateNonRoadBasedOsmHighwayTags();
    }
  
    /* key */
    /** key of a highway, a road or path of any kind, e.g. {@code highway=primary} */
    public static final String HIGHWAY = "highway";
  
    /* values */

    /** MOTORWAY */
    public static final String MOTORWAY = "motorway";
    /** MOTORWAY_LINK */
    public static final String MOTORWAY_LINK = "motorway_link";
    /** TRUNK */
    public static final String TRUNK = "trunk";
    /** TRUNK_LINK */
    public static final String TRUNK_LINK = "trunk_link";
    /** PRIMARY */
    public static final String PRIMARY = "primary";
    /** PRIMARY_LINK */
    public static final String PRIMARY_LINK = "primary_link";
    /** SECONDARY */
    public static final String SECONDARY = "secondary";
    /** SECONDARY_LINK */
    public static final String SECONDARY_LINK = "secondary_link";
    /** TERTIARY */
    public static final String TERTIARY = "tertiary";
    /** TERTIARY_LINK */
    public static final String TERTIARY_LINK = "tertiary_link";

    // also its own key under busway tags, but also a highway type

    /** BUSWAY */
    public static final String BUSWAY = OsmBusWayTags.BUSWAY;
    /** UNCLASSIFIED */
    public static final String UNCLASSIFIED = "unclassified";
    /** RESIDENTIAL */
    public static final String RESIDENTIAL = "residential";
    /** LIVING_STREET */
    public static final String LIVING_STREET = "living_street";
    /** PEDESTRIAN */
    public static final String PEDESTRIAN = "pedestrian";
    /** TRACK */
    public static final String TRACK = "track";
    /** ROAD */
    public static final String ROAD = "road";
    /** SERVICE */
    public static final String SERVICE = "service";    
    
    /* (typically) non-vehicle highway types that still can be used as a link*/

    /** footway can be used as highway=footway, or footway=sidewalk/crossing */
    public static final String FOOTWAY ="footway";

    /** BRIDLEWAY */
    public static final String BRIDLEWAY = "bridleway";
    /** STEPS */
    public static final String STEPS = "steps";
    /** CORRIDOR */
    public static final String CORRIDOR = "corridor";
    /** CYCLEWAY */
    public static final String CYCLEWAY = "cycleway";
    /** PATH */
    public static final String PATH = "path";
    /** ELEVATOR */
    public static final String ELEVATOR = "elevator";
    /** PROPOSED */
    public static final String PROPOSED = "proposed";
    /** CONSTRUCTION */
    public static final String CONSTRUCTION = "construction";
    /** TURNING_CIRCLE */
    public static final String TURNING_CIRCLE = "turning_circle";
    /** RACEWAY */
    public static final String RACEWAY = "raceway";    
    
    /* area based highway value tags */
    
    /** area based non-road tag */
    private static final String SERVICES = "services";

    /** area based non-road tag */
    private static final String REST_AREA = "rest_area";
    
            
    /** Verify if passed in tag is indeed a highway tag that represents a road like piece of infrastructure
     * 
     * @param highwayTag to verify
     * @return true when valid tag, otherwise false
     */
    public static boolean isRoadBasedHighwayValueTag(String highwayTag) {
      return ROADBASED_HIGHWAY_VALUE_TAGS.containsKey(highwayTag);
    }
    
    /** Some rail based ways can be areas when tagged in a certain way. currently we do this for both stations and
     * platforms although technically platforms can be ways, but since we do not model them (as ways), we regard
     * them as areas in all cases for now

     * @param highwayTag the way
     * @return is the way an area and not a line based railway
     */
    public static boolean isAreaBasedHighway(String highwayTag) {
      return AREABASED_OSM_HIGHWAY_VALUE_TAGS.contains(highwayTag);
    }     
    
    /** Verify if passed in tag is indeed a highway tag that represents a non-road like piece of infrastructure
     * 
     * @param highwayTag to verify
     * @return true when valid tag, otherwise false
     */
    public static boolean isNonRoadBasedHighwayValueTag(String highwayTag) {
      return NON_ROADBASED_HIGHWAY_VALUE_TAGS.contains(highwayTag);
    }    
    
    /** verify if passed in tag is indeed the highway key tag
     * @param highwayTag to verify
     * @return true when valid tag, otherwise false
     */
    public static boolean isHighwayKeyTag(String highwayTag) {
      return HIGHWAY.equals(highwayTag);
    }

    /** Verify if tags contain the highway key
     * 
     * @param tags to verify
     * @return true if highway=* exists, false otherwise
     */
    public static boolean hasHighwayKeyTag(Map<String, String> tags) {
      return tags.containsKey(getHighwayKeyTag());
    }

    /** Verify whether a way is a ramp, a road joining others such as an on or off ramp: tagged {@code highway=*_link}
     *
     * @param tags of the way
     * @return true when its highway value is one of the five link values, false otherwise, also when it has none
     */
    public static boolean isHighwayRampInferredFromHighwayValue(Map<String, String> tags) {
      var highwayValue = tags.get(HIGHWAY);
      return highwayValue != null && RAMP_HIGHWAY_VALUE_TAGS.contains(highwayValue);
    }

    /**
     * Collect the highway key tag
     *
     * @return highway key tag
     */
    public static String getHighwayKeyTag() {
      return OsmHighwayTags.HIGHWAY;
    }

    /** Compare highway types where we return a negative, zero, or positive value when highwayType is less, equal,
     * or more important than the other
     * 
     * @param highwayType to compare to other
     * @param otherHighwayType to compare to highway type
     * @return negative, equal, or zero depending on if highway type is less, equal, or more important than other 
     */
    public static int compareHighwayType(String highwayType, String otherHighwayType) {
      return ROADBASED_HIGHWAY_VALUE_TAGS.get(otherHighwayType) - ROADBASED_HIGHWAY_VALUE_TAGS.get(highwayType);
    }    

}
