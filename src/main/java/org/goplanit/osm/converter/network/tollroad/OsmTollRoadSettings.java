package org.goplanit.osm.converter.network.tollroad;

import java.util.logging.Logger;

import org.goplanit.utils.misc.LoggingUtils;
import org.goplanit.utils.settings.annotations.NoSettingsKey;
import org.goplanit.utils.settings.annotations.SettingsKeyLevel;
import org.goplanit.utils.settings.annotations.SettingsRead;
import org.goplanit.utils.settings.annotations.SettingsWrite;

/**
 * Settings of parsing toll roads from the toll tags of an OSM network: whether toll roads are parsed, and the length
 * below which a toll road is listed with a warning. Inactive by default, so a read gives the network it gave before.
 * Each method is a key a settings file can set, or its read, so the keys need no class of their own above this one
 * <p>
 * OSM tags the toll on each way, while a toll road is the whole road, so the reader joins the tolled ways of a road
 * into one toll road. A toll road that comes out short is often an on or off ramp tagged as a main road, cut off from
 * the road it belongs to; the length here says when a toll road is short enough to be warned about, so such ramps can
 * be found and corrected
 * </p>
 *
 * @author markr
 */
public class OsmTollRoadSettings {

  /** logger to use */
  private static final Logger LOGGER = Logger.getLogger(OsmTollRoadSettings.class.getCanonicalName());

  /** parse toll roads, see {@link #activateParser(boolean)} */
  private boolean isParserActive = DEFAULT_TOLL_ROADS_PARSER_ACTIVE;

  /** see {@link #setTollRoadLengthWarningMeters(double)} */
  private double tollRoadLengthWarningMeters = DEFAULT_TOLL_ROAD_LENGTH_WARNING_METERS;

  /** by default toll roads are not parsed, so a read gives the network it gave before */
  public static final boolean DEFAULT_TOLL_ROADS_PARSER_ACTIVE = false;

  /** by default a toll road shorter than 1500 m is listed with a warning, longer than the ramps tagged as main roads
   * found in OSM, the longest 1.45 km in Sydney */
  public static final double DEFAULT_TOLL_ROAD_LENGTH_WARNING_METERS = 1500;

  /**
   * Constructor, every key at its default
   */
  public OsmTollRoadSettings() {
  }

  /** Activate or deactivate parsing toll roads from the toll tags of roads and of ferries carrying road vehicles. When
   * deactivated, the parsed network has no toll roads and is otherwise the same
   *
   * @param activate true to parse toll roads, false otherwise
   */
  @SettingsWrite(key = "active", level = SettingsKeyLevel.STANDARD,
      description = "Parse toll roads from the toll tags of roads and of ferries carrying road vehicles")
  public void activateParser(boolean activate) {
    this.isParserActive = activate;
  }

  /** Verify if toll roads are parsed
   *
   * @return true when parsed, false otherwise
   */
  @SettingsRead(key = "active")
  public boolean isParserActive() {
    return isParserActive;
  }

  /** Get the length below which a toll road is listed with a warning, see
   * {@link #setTollRoadLengthWarningMeters(double)}
   *
   * @return length in meters
   */
  @SettingsRead(key = "tollRoadLengthWarningMeters")
  public double getTollRoadLengthWarningMeters() {
    return tollRoadLengthWarningMeters;
  }

  /** Set the length below which a toll road is listed with a warning, so on and off ramps tagged as main roads can be
   * found. A toll road of ferry ways only is never listed, as a car ferry is short by nature
   *
   * @param tollRoadLengthWarningMeters length to use
   */
  @SettingsWrite(key = "tollRoadLengthWarningMeters", level = SettingsKeyLevel.RARE,
      description = "Length below which a toll road is listed with a warning, to find on and off ramps tagged as " +
          "main roads, in metres")
  public void setTollRoadLengthWarningMeters(double tollRoadLengthWarningMeters) {
    this.tollRoadLengthWarningMeters = tollRoadLengthWarningMeters;
  }

  /**
   * Log the settings
   *
   * @param level to indent the values at
   */
  @NoSettingsKey(reason = "logs the settings")
  public void logSettings(int level) {
    LOGGER.info(LoggingUtils.settingsValue("Toll road parser activated", isParserActive(), level));
    LOGGER.info(LoggingUtils.settingsValue("Toll road length warning (m)", getTollRoadLengthWarningMeters(), level));
  }

  /** Put every setting back to its default
   */
  @NoSettingsKey(reason = "puts every setting back to its default")
  public void reset() {
    isParserActive = DEFAULT_TOLL_ROADS_PARSER_ACTIVE;
    tollRoadLengthWarningMeters = DEFAULT_TOLL_ROAD_LENGTH_WARNING_METERS;
  }
}
