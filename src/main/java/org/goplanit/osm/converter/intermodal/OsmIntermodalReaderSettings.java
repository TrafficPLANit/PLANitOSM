package org.goplanit.osm.converter.intermodal;

import org.goplanit.converter.ConverterReaderSettings;
import org.goplanit.osm.converter.OsmBoundary;
import org.goplanit.osm.converter.network.settings.OsmNetworkReaderSettings;
import org.goplanit.osm.converter.settings.OsmReaderSettingsSchema;
import org.goplanit.osm.converter.settings.OsmReaderYamlKeyedSettings;
import org.goplanit.osm.converter.zoning.OsmPublicTransportReaderSettings;
import org.goplanit.utils.exceptions.PlanItRunTimeException;
import org.goplanit.utils.exceptions.ProblemsRunTimeException;
import org.goplanit.utils.locale.CountryNames;
import org.goplanit.utils.misc.LoggingUtils;
import org.goplanit.utils.misc.UrlUtils;
import org.goplanit.utils.settings.SettingsSchema;
import org.goplanit.utils.settings.SettingsSource;
import org.goplanit.utils.settings.SettingsYamlLoader;
import org.goplanit.utils.settings.YamlWriteSettingsSupport;
import org.goplanit.utils.settings.annotations.CoveredBySettingsKey;
import org.goplanit.utils.settings.annotations.NestedSettingsKey;
import org.goplanit.utils.settings.annotations.SettingsHeader;
import org.goplanit.utils.settings.annotations.SettingsKeyLevel;
import org.goplanit.utils.settings.annotations.SettingsRead;
import org.goplanit.utils.settings.annotations.SettingsSection;
import org.goplanit.utils.settings.annotations.SettingsTopLevelValue;

import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

/**
 * Capture all the user configurable settings regarding the OSM intermodal reader, which in turn has a network
 * and zoning reader. Hence, these settings provide access to OSM network and zoning reader settings
 * <p>
 * Their settings file gives, at its top level, the country, which these settings and both readers' are made for, and
 * the keys both readers share, such as the input source, applied to both, and in its section {@code intermodal} each
 * reader's own settings: a settings file, the keys of its section, or a list of both stacked in order, such as
 * </p>
 * <pre>
 * planitOsmConverterSettings: 1
 * country: Australia
 * inputSource: sydney.osm.pbf
 * intermodal:
 *   network:
 *     - highway: {types: [primary, secondary]}
 *     - fidelity.yaml
 *   publicTransport:
 *     active: true
 * </pre>
 * <p>
 * A named file is applied as it would be on its own. The input source given once at the top level keeps both readers
 * reading the same OSM file, as the intermodal reader needs.
 * </p>
 *
 * @author markr
 *
 */
@SettingsHeader(key = "planitOsmConverterSettings", version = 1)
@SettingsSection(key = "intermodal", level = SettingsKeyLevel.STANDARD,
    description = "The settings of the network and public transport readers, each a settings file relative to this "
        + "file, its keys, or a list of both")
public class OsmIntermodalReaderSettings implements ConverterReaderSettings, YamlWriteSettingsSupport {
  
  /** logger to use */
  private static final Logger LOGGER = Logger.getLogger(OsmIntermodalReaderSettings.class.getCanonicalName());

  /** Switch on the railway and waterway parsers, which intermodal reading uses for rail and ferry services */
  private void activateRailwayAndWaterwayParsers() {
    getNetworkSettings().getRailwaySettings().activateParser(true);
    getNetworkSettings().getWaterwaySettings().activateParser(true);
  }

  /** the network settings to use */
  protected final OsmNetworkReaderSettings networkSettings;
  
  /** the zoning PT settings to use */
  protected final OsmPublicTransportReaderSettings zoningPtSettings;

  /**
   * Intermodal reader settings made from settings files, such as
   * <pre>
   * planitOsmConverterSettings: 1
   * country: Australia
   * inputSource: sydney.osm.pbf
   * intermodal:
   *   network: osm_network.yaml
   *   publicTransport:
   *     removeDanglingZones: false
   * </pre>
   * <p>
   * The sources apply in order, a later one winning for a replacing key.
   * </p>
   *
   * @param sources in the order they apply
   * @return the settings
   * @throws ProblemsRunTimeException holding every problem found in the sources
   */
  public static OsmIntermodalReaderSettings createFromYaml(List<SettingsSource> sources) {
    return new SettingsYamlLoader(OsmReaderSettingsSchema.SCHEMA, sources).create(OsmIntermodalReaderSettings.class);
  }

  /**
   * Constructor without a country, so the defaults are the global ones
   */
  public OsmIntermodalReaderSettings() {
    this(CountryNames.GLOBAL);
  }

  /**
   * Constructor
   *
   * @param countryName to use
   */
  public OsmIntermodalReaderSettings(
      @SettingsTopLevelValue(key = OsmReaderYamlKeyedSettings.COUNTRY_KEY,
          description = OsmReaderYamlKeyedSettings.COUNTRY_DESCRIPTION)
      final String countryName) {
    this((URL) null, countryName);
  }

  /**
   * Constructor
   *
   * @param inputSource to use
   * @param countryName to use
   */
  public OsmIntermodalReaderSettings(final String inputSource, final String countryName) {
    this(UrlUtils.createFromLocalAbsoluteOrRelativePath(Path.of(inputSource)), countryName);
  }

  /**
   * Constructor
   * 
   * @param inputSource to use
   * @param countryName to use
   */
  public OsmIntermodalReaderSettings(final URL inputSource, final String countryName) {
    this(
        new OsmNetworkReaderSettings(inputSource, countryName),
        new OsmPublicTransportReaderSettings(inputSource, countryName));
    activateRailwayAndWaterwayParsers();
  }
         
  
  /**
   * Constructor
   * 
   * @param networkSettings to use
   * @param zoningPtSettings to use
   */
  public OsmIntermodalReaderSettings(
      final OsmNetworkReaderSettings networkSettings, final OsmPublicTransportReaderSettings zoningPtSettings) {
    this.networkSettings = networkSettings;
    this.zoningPtSettings = zoningPtSettings;
  } 
  

  /**
   * Reset each of the nested settings, then switch the railway and waterway parsers on again, as intermodal settings
   * made new have them
   */
  @Override
  public void reset() {
    networkSettings.reset();
    zoningPtSettings.reset();
    activateRailwayAndWaterwayParsers();
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public void logSettings(int level) {
    LOGGER.info(LoggingUtils.settingsHeader("OSM Intermodal Reader Settings"));
    networkSettings.logSettings(level+1);
    zoningPtSettings.logSettings(level+1);
  }

  /**
   * {@inheritDoc}
   *
   * @return the schema of every OSM reader settings source, whose section {@code intermodal} these settings fill
   */
  @Override
  public SettingsSchema getSettingsSchema() {
    return OsmReaderSettingsSchema.SCHEMA;
  }

  // GETTERS/SETTERS
  
  /** Provide access to the network reader settings, filled from the files the key {@code network} names
   *
   * @return network reader settings
   */
  @NestedSettingsKey(key = "network", level = SettingsKeyLevel.STANDARD,
      description = "The settings of the network reader: a settings file relative to this file, "
          + "its keys, or a list of both")
  public OsmNetworkReaderSettings getNetworkSettings() {
    return networkSettings;
  }

  /** Provide access to the zoning (pt) reader settings, filled from the files the key {@code publicTransport} names
   *
   * @return zoning reader pt settings
   */
  @NestedSettingsKey(key = "publicTransport", level = SettingsKeyLevel.STANDARD,
      description = "The settings of the public transport reader: a settings file relative to this file, "
          + "its keys, or a list of both")
  public OsmPublicTransportReaderSettings getPublicTransportSettings() {
    return zoningPtSettings;
  }

  /**
   * The country these settings are made for, which their network settings hold, written at the top level of the
   * intermodal file
   *
   * @return the country name
   */
  @SettingsRead(key = OsmReaderYamlKeyedSettings.COUNTRY_KEY)
  public String getCountryName() {
    return networkSettings.getCountryName();
  }
  
  /** Set the inputSource  to use including for both the network and public transport settings
   * (both should use the same source)
   * 
   * @param inputSource to use
   */
  @CoveredBySettingsKey("inputSource")
  public void setInputSource(final URL inputSource) {
    getNetworkSettings().setInputSource(inputSource);
    getPublicTransportSettings().setInputSource(inputSource);
  }  
  
  /** Set the input file to use, which is internally converted into a URL
   * @param inputFile to use
   */
  @CoveredBySettingsKey("inputSource")
  public void setInputFile(final String inputFile) {
    try{
      setInputSource(UrlUtils.createFromLocalAbsoluteOrRelativePath(inputFile));
    }catch(Exception e) {
      throw new PlanItRunTimeException("Unable to extract URL from input file location %s",inputFile);
    }
  }     

  /** Set a polygon based bounding box to restrict parsing to
   * @param osmBoundary to use
   */
  @CoveredBySettingsKey("boundingArea")
  public final void setBoundingArea(OsmBoundary osmBoundary) {
    getNetworkSettings().setBoundingArea(osmBoundary.deepClone());
    getPublicTransportSettings().setBoundingArea(osmBoundary.deepClone());
  }   
  
}
