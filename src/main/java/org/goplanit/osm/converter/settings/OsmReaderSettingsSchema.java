package org.goplanit.osm.converter.settings;

import java.util.List;

import org.goplanit.osm.converter.OsmBoundarySettingsConverter;
import org.goplanit.osm.converter.intermodal.OsmIntermodalReaderSettings;
import org.goplanit.osm.converter.network.settings.OsmNetworkReaderSettings;
import org.goplanit.osm.converter.zoning.OsmPublicTransportReaderSettings;
import org.goplanit.utils.settings.SettingsSchema;

/**
 * The layout of the OSM reader settings sources: the country and the keys every reader shares at the top level, then
 * the section of the network settings or of the public transport settings, or the section {@code intermodal} giving
 * the settings of both
 * <p>
 * For example, a network reader's source, and an intermodal reader's source naming it, the public transport
 * keys inline:
 * </p>
 * <pre>
 * planitOsmConverterSettings: 1
 * country: Australia
 * boundingArea:
 *   box: {west: 150.5, east: 151.4, south: -34.2, north: -33.5}
 * network:
 *   osmWayLaneOverrides:
 *     60: {lanesForward: 2, lanesBackward: 2}
 *
 * planitOsmConverterSettings: 1
 * country: Australia
 * intermodal:
 *   network: network.yaml
 *   publicTransport:
 *     active: true
 * </pre>
 * <p>
 * The header, the keys at the top level, the names of the sections and the country are on the settings classes: the
 * header and the keys at the top level on {@link OsmReaderYamlKeyedSettings}, the sections on
 * {@link OsmNetworkReaderSettings}, {@link OsmPublicTransportReaderSettings} and {@link OsmIntermodalReaderSettings},
 * and the country on the constructors that take it ({@link OsmReaderYamlKeyedSettings#COUNTRY_KEY}). The bounding area
 * is made by its converter, {@link OsmBoundarySettingsConverter}. One schema serves every OSM reader; the network
 * reader settings take the network section only, and the intermodal settings their own section, the country given
 * beside it.
 * </p>
 *
 * @author markr
 */
public final class OsmReaderSettingsSchema {

  /** Not instantiable, everything is static */
  private OsmReaderSettingsSchema() {
  }

  /** the schema of every OSM reader settings source */
  public static final SettingsSchema SCHEMA =
      new SettingsSchema(List.of(new OsmBoundarySettingsConverter()), OsmNetworkReaderSettings.class,
          OsmPublicTransportReaderSettings.class, OsmIntermodalReaderSettings.class);
}
