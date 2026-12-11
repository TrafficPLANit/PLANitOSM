package org.goplanit.osm.converter.network.tollroad;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.goplanit.osm.tags.OsmHighwayTags;
import org.goplanit.osm.tags.OsmTags;
import org.goplanit.utils.misc.StringUtils;
import org.goplanit.utils.mode.Mode;
import org.goplanit.utils.network.layer.macroscopic.MacroscopicLink;
import org.goplanit.utils.network.layer.macroscopic.tollroad.PricedModeInfo;

/**
 * Used only by the toll road classes of this package: what the reader keeps of one tolled way while it builds the
 * layer's toll roads, namely its OSM way id, its tags, the links it became, the road modes they allow and who pays.
 * <p>
 * Why: toll roads are grouped from the ways' tags, which stay in the reader, and registered from the ways' links, so
 * both are kept together per way, with what the grouping asks of a way, such as its name compared without case, spaces
 * or punctuation, worked out once.
 * </p>
 *
 * @author markr
 */
final class OsmTolledWay {

  /** the OSM way id */
  private final long osmWayId;

  /** the tags of the OSM way */
  private final Map<String, String> tags;

  /** the links the way became, in ascending link id */
  private final Collection<MacroscopicLink> links;

  /** the road modes of the layer that any of its link segments allows */
  private final Set<Mode> roadModesAllowed;

  /** who pays on the way */
  private final PricedModeInfo pricedModeInfo;

  /** the way's name without case, spaces or punctuation, null when it has no name */
  private final String nameInLowerCaseAlphaNumeric;

  /**
   * Constructor
   *
   * @param osmWayId of the way
   * @param tags of the way
   * @param links the way became, in ascending link id
   * @param roadModesAllowed the road modes of the layer that any of its link segments allows
   * @param pricedModeInfo who pays on the way
   */
  public OsmTolledWay(
      long osmWayId,
      Map<String, String> tags,
      Collection<MacroscopicLink> links,
      Set<Mode> roadModesAllowed,
      PricedModeInfo pricedModeInfo) {
    this.osmWayId = osmWayId;
    this.tags = tags;
    this.links = links;
    this.roadModesAllowed = roadModesAllowed;
    this.pricedModeInfo = pricedModeInfo;
    var name = getName();
    this.nameInLowerCaseAlphaNumeric = name == null ? null : StringUtils.removeAllNonAlphaNumeric(name).toLowerCase();
  }

  /**
   * Collect the OSM way id
   *
   * @return the OSM way id
   */
  public long getOsmWayId() {
    return osmWayId;
  }

  /**
   * Collect the tags of the OSM way
   *
   * @return the tags
   */
  public Map<String, String> getTags() {
    return tags;
  }

  /**
   * Stream the links the way became, without access to the collection holding them
   *
   * @return the links, in ascending link id
   */
  public Stream<MacroscopicLink> streamLinks() {
    return links.stream();
  }

  /**
   * Collect the road modes of the layer that any of the way's link segments allows
   *
   * @return the road modes allowed
   */
  public Set<Mode> getRoadModesAllowed() {
    return roadModesAllowed;
  }

  /**
   * Collect who pays on the way
   *
   * @return who pays
   */
  public PricedModeInfo getPricedModeInfo() {
    return pricedModeInfo;
  }

  /**
   * Collect the way's name
   *
   * @return the name, null when it has none
   */
  public String getName() {
    return tags.get(OsmTags.NAME);
  }

  /**
   * Collect the way's name compared without case, spaces or punctuation, so "CityLink" and "Citylink" are one name
   *
   * @return the name in lower case letters and digits only, null when it has no name
   */
  public String getNameInLowerCaseAlphaNumeric() {
    return nameInLowerCaseAlphaNumeric;
  }

  /**
   * Verify whether the way is named and not a ramp, see {@link OsmHighwayTags#isHighwayRampInferredFromHighwayValue}:
   * such ways of one name are joined into a toll road by that name
   *
   * @return true when named and not a ramp, false otherwise
   */
  public boolean isNamedAndNotHighwayRamp() {
    return getName() != null && !OsmHighwayTags.isHighwayRampInferredFromHighwayValue(tags);
  }
}
