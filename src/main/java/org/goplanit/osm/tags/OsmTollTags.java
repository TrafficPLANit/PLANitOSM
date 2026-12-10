package org.goplanit.osm.tags;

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

}
