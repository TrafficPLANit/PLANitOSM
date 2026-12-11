package org.goplanit.osm.tags;

import java.util.Map;

import org.goplanit.osm.util.OsmModeUtils;
import org.goplanit.osm.util.OsmTagUtils;

/**
 * Tags related to tolls, e.g. {@code toll=yes}, or {@code toll:hgv=yes} for the toll of one vehicle or vehicle category
 * <p>
 * OSM tags a toll on each way it applies to, for all vehicles or for the vehicles named in the key, as access tags do.
 * The network reader reads them to find the tolled ways that make up toll roads, and who pays on them
 * </p>
 *
 * @author markr
 */
public class OsmTollTags {

  private OsmTollTags(){}

  /* key */

  /** key of a toll, e.g. {@code toll=yes}, and the prefix of the toll of a vehicle or vehicle category, e.g.
   * {@code toll:hgv=yes} */
  public static final String TOLL = "toll";

  /**
   * Verify whether a way's tags toll it: {@code toll=yes}, or {@code toll:<vehicle>=yes} for a road vehicle or a
   * category of road vehicles, the most specific key deciding each vehicle, so {@code toll=no} with
   * {@code toll:hgv=yes} is tolled
   * <p>
   * Every way the reader parses is asked, and most carry no toll key, so the toll keys of the road vehicles are read
   * only when one of its keys starts with {@code toll}
   * </p>
   *
   * @param tags of the way
   * @return true when tolled, false otherwise
   */
  public static boolean isTolledForAnyMode(Map<String, String> tags) {
    if (OsmTagUtils.keyMatchesAnyValueTag(tags, TOLL, OsmTags.YES)) {
      return true;
    }
    for (var key : tags.keySet()) {
      if (key.startsWith(TOLL) && !key.equals(TOLL)) {
        return !OsmModeUtils.getPrefixedOsmRoadModesWithValueTag(TOLL, tags, OsmTags.YES).isEmpty();
      }
    }
    return false;
  }

}
