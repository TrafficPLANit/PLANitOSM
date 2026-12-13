package org.goplanit.osm.converter;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.goplanit.utils.containers.RawValueUtils;
import org.goplanit.utils.exceptions.ExceptionUtils;
import org.goplanit.utils.exceptions.PlanItRunTimeException;
import org.goplanit.utils.settings.PolygonSettingsConverter;
import org.goplanit.utils.settings.SettingsValueConverter;

/**
 * Converts the bounding area of a settings file to an {@link OsmBoundary} and back. A file gives exactly one of three
 * forms:
 * <pre>
 * boundingArea:
 *   box: { west: 150.5, east: 151.4, south: -34.2, north: -33.5 }
 * boundingArea:
 *   polygon: "POLYGON ((151.1 -33.95, 151.3 -33.95, 151.3 -33.8, 151.1 -33.8, 151.1 -33.95))"
 * boundingArea:
 *   osmBoundary: { name: "City of Sydney", type: administrative, adminLevel: 6 }
 * </pre>
 * <p>
 * An {@link OsmBoundary} cannot change once made and comes in these forms, so it cannot be filled key by key as a small
 * section is. The box and the polygon are read and written as every polygon key is, by
 * {@link PolygonSettingsConverter}: in degrees of longitude and latitude, as OSM is, the box with named edges so their
 * order cannot be mixed up. Written back, a named boundary is written by its name, its polygon being found in the OSM
 * data, and a box comes out as its polygon, which is all an {@link OsmBoundary} keeps of it
 * </p>
 *
 * @author markr
 */
public final class OsmBoundarySettingsConverter implements SettingsValueConverter<OsmBoundary> {

  /** Default constructor. */
  public OsmBoundarySettingsConverter() {
  }

  /** reads and writes the box and polygon forms */
  private static final PolygonSettingsConverter POLYGON_CONVERTER = new PolygonSettingsConverter();

  /** form of an OSM boundary, by its name */
  private static final String OSM_BOUNDARY = "osmBoundary";

  /** name of an OSM boundary */
  private static final String NAME = "name";

  /** type of an OSM boundary, such as administrative */
  private static final String TYPE = "type";

  /** admin level of an administrative OSM boundary */
  private static final String ADMIN_LEVEL = "adminLevel";

  /**
   * The bounding area of a named OSM boundary
   *
   * @param value of the form
   * @return the bounding area
   */
  private static OsmBoundary osmBoundaryOf(Object value) {
    var fields = RawValueUtils.asTextFields(value, Set.of(NAME), Set.of(TYPE, ADMIN_LEVEL),
        "Bounding area " + OSM_BOUNDARY);
    return OsmBoundary.of(fields.get(NAME), fields.get(TYPE), fields.get(ADMIN_LEVEL), null);
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Class<OsmBoundary> getValueType() {
    return OsmBoundary.class;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public OsmBoundary fromRawValue(Object rawValue) {
    var forms = RawValueUtils.asMap(rawValue);
    ExceptionUtils.throwIllegalArgumentIf(forms == null || forms.size() != 1,
        "A bounding area is exactly one of %s, %s or %s", PolygonSettingsConverter.BOX_FORM,
        PolygonSettingsConverter.POLYGON_FORM, OSM_BOUNDARY);
    var form = forms.entrySet().iterator().next();
    switch (form.getKey()) {
    case PolygonSettingsConverter.BOX_FORM:
    case PolygonSettingsConverter.POLYGON_FORM:
      return OsmBoundary.of(POLYGON_CONVERTER.fromRawValue(Map.of(form.getKey(), form.getValue())));
    case OSM_BOUNDARY:
      return osmBoundaryOf(form.getValue());
    default:
      throw new IllegalArgumentException(String.format("A bounding area is exactly one of %s, %s or %s, not %s",
          PolygonSettingsConverter.BOX_FORM, PolygonSettingsConverter.POLYGON_FORM, OSM_BOUNDARY, form.getKey()));
    }
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Object toRawValue(OsmBoundary boundary) {
    if (boundary.hasBoundaryName()) {
      var fields = new LinkedHashMap<String, Object>();
      fields.put(NAME, boundary.getBoundaryName());
      if (boundary.hasBoundaryType()) {
        fields.put(TYPE, boundary.getBoundaryType());
      }
      if (boundary.hasBoundaryAdminLevel()) {
        fields.put(ADMIN_LEVEL, boundary.getBoundaryAdminLevel());
      }
      return Map.of(OSM_BOUNDARY, fields);
    }
    PlanItRunTimeException.throwIf(!boundary.hasBoundingPolygon(), "Bounding area %s has neither name nor polygon",
        boundary);
    return POLYGON_CONVERTER.toRawValue(boundary.getBoundingPolygon());
  }
}
