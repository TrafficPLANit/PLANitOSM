package org.goplanit.osm.converter.settings;

import static org.goplanit.osm.test.OsmLayerTestUtils.LANES_SCENARIO_DIR;
import static org.goplanit.osm.test.OsmLayerTestUtils.segment;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.goplanit.logging.Logging;
import org.goplanit.osm.converter.intermodal.OsmIntermodalReaderSettings;
import org.goplanit.osm.converter.network.OsmNetworkReaderFactory;
import org.goplanit.osm.converter.network.intersection.OsmTrafficSignalDirection;
import org.goplanit.osm.converter.network.intersection.OsmTrafficSignalKind;
import org.goplanit.osm.converter.network.settings.OsmNetworkReaderSettings;
import org.goplanit.osm.converter.network.settings.override.OsmWayLaneOverride;
import org.goplanit.osm.converter.zoning.OsmPublicTransportReaderSettings;
import org.goplanit.osm.tags.OsmHighwayTags;
import org.goplanit.utils.id.IdGenerator;
import org.goplanit.utils.locale.CountryNames;
import org.goplanit.utils.misc.FileUtils;
import org.goplanit.utils.settings.SettingsFileContentType;
import org.goplanit.utils.settings.SettingsSource;
import org.goplanit.utils.settings.UserOverride;
import org.goplanit.utils.settings.problem.SettingsProblemKind;
import org.goplanit.utils.test.LogRecorder;
import org.goplanit.utils.test.SettingsYamlAssertionUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests of the OSM reader settings made in code with their constructors, and made from settings text with their
 * {@code createFromYaml}: the country taken first, changed in code afterwards like settings made in code, the
 * intermodal settings from the files their section {@code intermodal} names, the corrections of the OSM data as keys
 * with optional reasons, the lanes of a way and the kind and direction of a traffic signal, and settings written to a
 * settings file made again from it: the network's and the public transport's file of every key at its global default,
 * and of every key not at its default, all written out unchanged
 *
 * @author markr
 */
public class OsmReaderSettingsFilesTest {

  /** folder of the settings files kept with the tests */
  private static final Path SETTINGS_FILES_DIR = Path.of("src", "test", "resources", "settings");

  /** every key of the network settings at its global default, with descriptions */
  private static final Path NETWORK_GLOBAL_DEFAULTS_FILE =
      SETTINGS_FILES_DIR.resolve("osm_network_settings_global_defaults.yaml");

  /** every key of the network settings not at its default, with descriptions */
  private static final Path NETWORK_EVERY_KEY_NOT_DEFAULT_FILE =
      SETTINGS_FILES_DIR.resolve("osm_network_settings_every_key_not_default.yaml");

  /** every key of the public transport settings at its global default, with descriptions */
  private static final Path PUBLIC_TRANSPORT_GLOBAL_DEFAULTS_FILE =
      SETTINGS_FILES_DIR.resolve("osm_public_transport_settings_global_defaults.yaml");

  /** every key of the public transport settings not at its default, with descriptions */
  private static final Path PUBLIC_TRANSPORT_EVERY_KEY_NOT_DEFAULT_FILE =
      SETTINGS_FILES_DIR.resolve("osm_public_transport_settings_every_key_not_default.yaml");

  /** the header of every OSM reader settings source */
  private static final String HEADER = "planitOsmConverterSettings: 1\n";

  /** the logger, giving the log output PLANit's format */
  private static Logger LOGGER = null;

  /**
   * A source of settings text, the header followed by the lines given
   *
   * @param body the lines after the header
   * @return the source
   */
  private static SettingsSource text(String body) {
    return SettingsSource.ofText(OsmReaderSettingsSchema.SCHEMA, body);
  }

  /**
   * A file written in the test folder under the header
   *
   * @param relativePath of the file in the test folder
   * @param body the lines after the header
   * @return the file
   * @throws IOException when the file cannot be written
   */
  private Path writeFile(String relativePath, String body) throws IOException {
    return FileUtils.writeStringCreatingParentDirectories(tempDir.resolve(relativePath), HEADER + body);
  }

  /**
   * Create the logger once for all tests of the class
   *
   * @throws Exception when the log file cannot be opened
   */
  @BeforeAll
  public static void setUpLogger() throws Exception {
    if (LOGGER == null) {
      LOGGER = Logging.createLogger(OsmReaderSettingsFilesTest.class);
    }
  }

  /** Close the logger after all tests of the class */
  @AfterAll
  public static void tearDownLogger() {
    Logging.closeLogger(LOGGER);
  }

  /** folder for the test files */
  @TempDir
  public Path tempDir;

  /**
   * Reset the ids before each test
   */
  @BeforeEach
  public void setUp() {
    IdGenerator.reset();
  }

  /**
   * Reset the ids after each test
   */
  @AfterEach
  public void tearDown() {
    IdGenerator.reset();
  }

  /** Settings made in code take the country and input given, for each reader, the global defaults without a country */
  @Test
  public void settingsMadeInCode() throws Exception {
    var file = LANES_SCENARIO_DIR.resolve("way_lane_overrides.osm").toString();
    assertEquals(CountryNames.GLOBAL, new OsmNetworkReaderSettings().getCountryName());
    var network = new OsmNetworkReaderSettings(file, CountryNames.AUSTRALIA);
    assertEquals(CountryNames.AUSTRALIA, network.getCountryName());
    assertNotNull(network.getInputSource());

    var publicTransport = new OsmPublicTransportReaderSettings(file, CountryNames.GERMANY);
    assertEquals(CountryNames.GERMANY, publicTransport.getCountryName());
    assertNotNull(publicTransport.getInputSource());

    var intermodal = new OsmIntermodalReaderSettings(
        Path.of(file).toUri().toURL(), CountryNames.AUSTRALIA);
    assertEquals(CountryNames.AUSTRALIA, intermodal.getNetworkSettings().getCountryName());
    assertEquals(CountryNames.AUSTRALIA, intermodal.getPublicTransportSettings().getCountryName());
    assertNotNull(intermodal.getPublicTransportSettings().getInputSource());
    assertEquals(CountryNames.GLOBAL,
        new OsmIntermodalReaderSettings().getNetworkSettings().getCountryName());
  }

  /**
   * Network settings written to a settings file with the keys differing from the defaults are made again from it, with
   * their country and the key changed
   */
  @Test
  public void networkSettingsMadeAgainFromTheirSettingsFile() throws Exception {
    var settings = new OsmNetworkReaderSettings(CountryNames.AUSTRALIA);
    settings.setConsolidateLinkSegmentTypes(false);
    var file = tempDir.resolve("network_settings.yaml");
    settings.writeToYamlFile(file, SettingsFileContentType.KEYS_DIFFERING_FROM_DEFAULTS, true);

    var madeAgain = OsmNetworkReaderSettings.createFromYaml(List.of(SettingsSource.ofFile(file)));
    assertEquals(CountryNames.AUSTRALIA, madeAgain.getCountryName());
    assertFalse(madeAgain.isConsolidateLinkSegmentTypes());
  }

  /**
   * Intermodal settings written to a settings file with the keys differing from the defaults are made again from it,
   * with their country and the keys changed in their network and public transport settings
   */
  @Test
  public void intermodalSettingsMadeAgainFromTheirSettingsFile() throws Exception {
    var settings = new OsmIntermodalReaderSettings(CountryNames.AUSTRALIA);
    settings.getNetworkSettings().setConsolidateLinkSegmentTypes(false);
    settings.getPublicTransportSettings().setRemoveDanglingZones(false);
    var file = tempDir.resolve("intermodal_settings.yaml");
    settings.writeToYamlFile(file, SettingsFileContentType.KEYS_DIFFERING_FROM_DEFAULTS, true);

    var madeAgain =
        OsmIntermodalReaderSettings.createFromYaml(List.of(SettingsSource.ofFile(file)));
    assertEquals(CountryNames.AUSTRALIA, madeAgain.getNetworkSettings().getCountryName());
    assertEquals(CountryNames.AUSTRALIA, madeAgain.getPublicTransportSettings().getCountryName());
    assertFalse(madeAgain.getNetworkSettings().isConsolidateLinkSegmentTypes());
    assertFalse(madeAgain.getPublicTransportSettings().isRemoveDanglingZones());
  }

  /**
   * Network and public transport settings at their global defaults each write their file of the global defaults, every
   * key with its description, and so do settings made from that file
   */
  @Test
  public void fileWrittenBySettingsAtTheirDefaults() throws Exception {
    SettingsYamlAssertionUtils.assertFileWrittenBySettingsAtTheirDefaults(
        OsmNetworkReaderSettings::createFromYaml,
        new OsmNetworkReaderSettings(), NETWORK_GLOBAL_DEFAULTS_FILE, tempDir);
    SettingsYamlAssertionUtils.assertFileWrittenBySettingsAtTheirDefaults(
        OsmPublicTransportReaderSettings::createFromYaml,
        new OsmPublicTransportReaderSettings(), PUBLIC_TRANSPORT_GLOBAL_DEFAULTS_FILE, tempDir);
  }

  /**
   * Network and public transport settings made from their file of every key not at its default write that file again,
   * with every key and with only the keys differing from the defaults, as every key differs; written without
   * descriptions, they are made again into settings writing the same file
   */
  @Test
  public void fileWrittenAgainBySettingsMadeFromIt() throws Exception {
    SettingsYamlAssertionUtils.assertFileWrittenAgainBySettingsMadeFromIt(
        OsmNetworkReaderSettings::createFromYaml, NETWORK_EVERY_KEY_NOT_DEFAULT_FILE, tempDir);
    SettingsYamlAssertionUtils.assertFileWrittenAgainBySettingsMadeFromIt(
        OsmPublicTransportReaderSettings::createFromYaml, PUBLIC_TRANSPORT_EVERY_KEY_NOT_DEFAULT_FILE,
        tempDir);
  }

  /**
   * Network and public transport settings made from their file of every key not at its default, then reset, write every
   * key as settings made new for the file's country do: a reset puts back every key, and keeps the country, which only
   * a constructor sets
   */
  @Test
  public void resetGivesSettingsAsMadeNewForTheCountry() throws Exception {
    SettingsYamlAssertionUtils.assertResetGivesSettingsAsMadeNew(
        OsmNetworkReaderSettings::createFromYaml, OsmNetworkReaderSettings::reset,
        NETWORK_EVERY_KEY_NOT_DEFAULT_FILE,
        new OsmNetworkReaderSettings(CountryNames.AUSTRALIA), tempDir);
    SettingsYamlAssertionUtils.assertResetGivesSettingsAsMadeNew(
        OsmPublicTransportReaderSettings::createFromYaml, OsmPublicTransportReaderSettings::reset,
        PUBLIC_TRANSPORT_EVERY_KEY_NOT_DEFAULT_FILE,
        new OsmPublicTransportReaderSettings(CountryNames.AUSTRALIA), tempDir);
  }

  /**
   * Intermodal settings are made from a file holding the country and naming, in its section {@code intermodal}, the
   * files of the network and public transport settings, each one file or a list applied in order ("Intermodal reader
   * from its named files")
   */
  @Test
  public void intermodalSettingsFromTheFilesTheyName() throws Exception {
    writeFile("osm/input.yaml", "inputSource: sydney.osm.pbf\n");
    writeFile("osm/network.yaml", "network:\n  highway:\n    types: [primary]\n");
    writeFile("osm/public_transport.yaml", "publicTransport:\n  active: true\n");
    var file = writeFile("osm/intermodal.yaml", "country: Australia\nintermodal:\n" +
        "  network: [input.yaml, network.yaml]\n  publicTransport: [input.yaml, public_transport.yaml]\n");

    var settings =
        OsmIntermodalReaderSettings.createFromYaml(List.of(SettingsSource.ofFile(file)));
    var expectedInput = tempDir.resolve("osm/sydney.osm.pbf").normalize().toUri().toURL();
    assertEquals(CountryNames.AUSTRALIA, settings.getNetworkSettings().getCountryName());
    assertEquals(CountryNames.AUSTRALIA, settings.getPublicTransportSettings().getCountryName());
    assertEquals(expectedInput, settings.getNetworkSettings().getInputSource());
    assertEquals(expectedInput, settings.getPublicTransportSettings().getInputSource());
    assertTrue(settings.getNetworkSettings().getHighwaySettings().isOsmHighwayTypeActivated(OsmHighwayTags.PRIMARY));
    assertFalse(settings.getNetworkSettings().getHighwaySettings().isOsmHighwayTypeActivated(OsmHighwayTags.TRACK));
    assertTrue(settings.getPublicTransportSettings().isParserActive());
  }

  /**
   * Intermodal settings are made from one file holding the country and the input source at its top level, for both
   * readers, and the keys of each reader's section inline ("Intermodal reader from one file")
   */
  @Test
  public void intermodalSettingsFromOneFile() throws Exception {
    var file = writeFile("osm/intermodal.yaml", "country: Australia\ninputSource: sydney.osm.pbf\nintermodal:\n" +
        "  network:\n    highway:\n      types: [primary]\n  publicTransport:\n    active: true\n");

    var settings =
        OsmIntermodalReaderSettings.createFromYaml(List.of(SettingsSource.ofFile(file)));
    var expectedInput = tempDir.resolve("osm/sydney.osm.pbf").normalize().toUri().toURL();
    assertEquals(CountryNames.AUSTRALIA, settings.getNetworkSettings().getCountryName());
    assertEquals(CountryNames.AUSTRALIA, settings.getPublicTransportSettings().getCountryName());
    assertEquals(expectedInput, settings.getNetworkSettings().getInputSource());
    assertEquals(expectedInput, settings.getPublicTransportSettings().getInputSource());
    assertTrue(settings.getNetworkSettings().getHighwaySettings().isOsmHighwayTypeActivated(OsmHighwayTags.PRIMARY));
    assertFalse(settings.getNetworkSettings().getHighwaySettings().isOsmHighwayTypeActivated(OsmHighwayTags.TRACK));
    assertTrue(settings.getPublicTransportSettings().isParserActive());
  }

  /** A second intermodal file stacked adds its files to the same nested settings ("A second intermodal file stacked")
   */
  @Test
  public void secondIntermodalFileAddsItsFiles() throws Exception {
    writeFile("osm/network.yaml", "network:\n  osmWayLaneOverrides:\n    1: {lanesForward: 2}\n");
    writeFile("osm/lanes.yaml", "network:\n  osmWayLaneOverrides:\n    2: {lanesForward: 3}\n");
    var first = writeFile("osm/intermodal.yaml", "intermodal:\n  network: network.yaml\n");
    var second = writeFile("osm/added.yaml", "intermodal:\n  network: lanes.yaml\n");

    var settings = OsmIntermodalReaderSettings.createFromYaml(
        List.of(SettingsSource.ofFile(first), SettingsSource.ofFile(second)));
    assertEquals(2, settings.getNetworkSettings().getOsmWayLaneOverride(1).getLanesForward());
    assertEquals(3, settings.getNetworkSettings().getOsmWayLaneOverride(2).getLanesForward());
  }

  /**
   * The country given again in a file the intermodal file names, for the network or the public transport settings, is
   * accepted when the same, and is one problem, found in that file, when another, or when the intermodal file gives
   * none
   */
  @Test
  public void countryRepeatedInANamedFile() throws Exception {
    writeFile("same/network.yaml", "country: Australia\n");
    writeFile("same/public_transport.yaml", "country: Australia\n");
    var same = OsmIntermodalReaderSettings.createFromYaml(List.of(SettingsSource.ofFile(
        writeFile("same/intermodal.yaml", "country: Australia\nintermodal:\n  network: network.yaml\n" +
            "  publicTransport: public_transport.yaml\n"))));
    assertEquals(CountryNames.AUSTRALIA, same.getNetworkSettings().getCountryName());
    assertEquals(CountryNames.AUSTRALIA, same.getPublicTransportSettings().getCountryName());

    var other = writeFile("other/network.yaml", "country: Germany\n");
    var namingOther = writeFile("other/intermodal.yaml", "country: Australia\nintermodal:\n  network: network.yaml\n");
    var otherProblem = SettingsYamlAssertionUtils.assertThrowsOneSettingsProblem(SettingsProblemKind.VALUE_REFUSED,
        () -> OsmIntermodalReaderSettings.createFromYaml(
            List.of(SettingsSource.ofFile(namingOther))));
    assertEquals(SettingsSource.ofFile(other).getDescription(), otherProblem.getSource());

    var onlyThere = writeFile("none/network.yaml", "country: Germany\n");
    var namingWithout = writeFile("none/intermodal.yaml", "intermodal:\n  network: network.yaml\n");
    var onlyThereProblem = SettingsYamlAssertionUtils.assertThrowsOneSettingsProblem(SettingsProblemKind.VALUE_REFUSED,
        () -> OsmIntermodalReaderSettings.createFromYaml(
            List.of(SettingsSource.ofFile(namingWithout))));
    assertEquals(SettingsSource.ofFile(onlyThere).getDescription(), onlyThereProblem.getSource());
  }

  /** Intermodal settings made of network settings made from text and public transport settings hold those settings */
  @Test
  public void intermodalSettingsOfSettingsMadeBefore() {
    var network = OsmNetworkReaderSettings.createFromYaml(List.of(
        text("country: Australia\nnetwork:\n  osmWayLaneOverrides:\n    1: {lanesForward: 2}\n")));
    var publicTransport = new OsmPublicTransportReaderSettings(CountryNames.AUSTRALIA);

    var intermodal = new OsmIntermodalReaderSettings(network, publicTransport);
    assertSame(network, intermodal.getNetworkSettings());
    assertSame(publicTransport, intermodal.getPublicTransportSettings());
  }

  /** The country comes from the last source giving one, with its defaults, such as its speed limits */
  @Test
  public void countryFromTheLastSourceGivingOne() {
    var settings = OsmNetworkReaderSettings.createFromYaml(List.of(
        text("country: Australia\n"), text("network:\n  osmWayLaneOverrides:\n    1: {lanesForward: 2}\n")));

    assertEquals(CountryNames.AUSTRALIA, settings.getCountryName());
    assertEquals(new OsmNetworkReaderSettings(CountryNames.AUSTRALIA).getHighwaySettings()
            .getDefaultSpeedLimitByOsmHighwayType(OsmHighwayTags.PRIMARY),
        settings.getHighwaySettings().getDefaultSpeedLimitByOsmHighwayType(OsmHighwayTags.PRIMARY));
    assertEquals(CountryNames.GERMANY, OsmNetworkReaderSettings.createFromYaml(
        List.of(text("country: Australia\n"), text("country: Germany\n"))).getCountryName());
  }

  /**
   * A country that is not a known country name, such as a misspelt one, still makes settings, with one warning, the
   * intermodal settings too
   */
  @Test
  public void unknownCountryIsWarnedAbout() {
    var warnings = new LogRecorder();
    var settingsLogger = Logger.getLogger(OsmNetworkReaderSettings.class.getCanonicalName());
    settingsLogger.addHandler(warnings);
    try {
      var settings = OsmNetworkReaderSettings.createFromYaml(List.of(text("country: Austrlia\n")));
      assertEquals("Austrlia", settings.getCountryName());
      assertEquals(1, warnings.getCount());
      OsmNetworkReaderSettings.createFromYaml(List.of(text("country: Australia\n")));
      assertEquals(1, warnings.getCount());
      OsmIntermodalReaderSettings.createFromYaml(List.of(text("country: Austrlia\n")));
      assertEquals(2, warnings.getCount());
    } finally {
      settingsLogger.removeHandler(warnings);
    }
  }

  /** Without a country in any source, the settings use the global defaults */
  @Test
  public void noCountry() {
    var settings = OsmNetworkReaderSettings.createFromYaml(List.of(text("network: {}\n")));

    assertEquals(CountryNames.GLOBAL, settings.getCountryName());
    assertEquals(CountryNames.GLOBAL, OsmIntermodalReaderSettings.createFromYaml(
        List.of(text("intermodal: {}\n"))).getNetworkSettings().getCountryName());
  }

  /** A reader given settings made from text converts as it does with the same settings made in code */
  @Test
  public void readerFromSettingsMadeFromText() {
    var scenario = LANES_SCENARIO_DIR.resolve("way_lane_overrides.osm").toString();
    var fromText = OsmNetworkReaderSettings.createFromYaml(List.of(
        text("country: Australia\nnetwork:\n  osmWayLaneOverrides:\n    60: {lanesForward: 2, lanesBackward: 2}\n")));
    fromText.setInputSource(scenario);
    fromText.deactivateRemoveDanglingSubnetworks();
    var inCode = new OsmNetworkReaderSettings(scenario, CountryNames.AUSTRALIA);
    inCode.deactivateRemoveDanglingSubnetworks();
    inCode.overrideOsmWayLanes(60, UserOverride.of(new OsmWayLaneOverride(2, 2)));

    var layerFromText = OsmNetworkReaderFactory.create(fromText).read().getTransportLayers().getFirst();
    IdGenerator.reset();
    var layerInCode = OsmNetworkReaderFactory.create(inCode).read().getTransportLayers().getFirst();

    assertEquals(layerInCode.getNumberOfLinkSegments(), layerFromText.getNumberOfLinkSegments());
    assertEquals(layerInCode.getNumberOfNodes(), layerFromText.getNumberOfNodes());
    assertEquals(2, segment(layerFromText, 1, 2).getNumberOfLanes());
    assertEquals(2, segment(layerFromText, 2, 1).getNumberOfLanes());
  }

  /** Code setting other settings afterwards keeps the corrections the text gave */
  @Test
  public void correctionsKeptWhenCodeSetsOtherSettings() {
    var settings = OsmNetworkReaderSettings.createFromYaml(List.of(
        text("country: Australia\nnetwork:\n  osmWayLaneOverrides:\n    7: {lanesForward: 2}\n")));
    settings.setInputSource(LANES_SCENARIO_DIR.resolve("way_lane_overrides.osm").toString());
    settings.getHighwaySettings().deactivateOsmHighwayType(OsmHighwayTags.TRACK);

    assertEquals(2, settings.getOsmWayLaneOverride(7).getLanesForward());
    assertNotNull(settings.getInputSource());
    assertTrue(settings.getHighwaySettings().isOsmHighwayTypeDeactivated(OsmHighwayTags.TRACK));
  }

  /** Code changing a setting the text gave replaces it: a way overridden by the text and again in code */
  @Test
  public void codeAfterTheText() {
    var settings = OsmNetworkReaderSettings.createFromYaml(List.of(
        text("network:\n  osmWayLaneOverrides:\n    7: {lanesForward: 2}\n")));
    settings.overrideOsmWayLanes(7, UserOverride.of(new OsmWayLaneOverride(3, null)));

    assertEquals(3, settings.getOsmWayLaneOverride(7).getLanesForward());
  }

  /**
   * A public transport section is refused for the network reader, with one problem naming it ("Public transport
   * section for the network reader"), and a network section for the intermodal reader, which names the files of its
   * settings instead ("Network section in the intermodal file")
   */
  @Test
  public void sectionsOfTheOtherReaders() {
    var source = text("country: Australia\nnetwork:\n  osmWayLaneOverrides:\n    1: {lanesForward: 2}\n" +
        "publicTransport: {}\n");
    var problem = SettingsYamlAssertionUtils.assertThrowsOneSettingsProblem(SettingsProblemKind.UNKNOWN_KEY,
        () -> OsmNetworkReaderSettings.createFromYaml(List.of(source)));
    assertEquals("publicTransport", problem.getSubject());

    var networkInIntermodal = SettingsYamlAssertionUtils.assertThrowsOneSettingsProblem(SettingsProblemKind.UNKNOWN_KEY,
        () -> OsmIntermodalReaderSettings.createFromYaml(
            List.of(text("country: Australia\nnetwork:\n  osmWayLaneOverrides:\n    1: {lanesForward: 2}\n"))));
    assertEquals("network", networkInIntermodal.getSubject());
  }

  /** The kind and direction of a traffic signal are keys of the intersections, each entry with an optional reason: the
   * node is handled as the kind given, whatever its tags say */
  @Test
  public void signalOverridesFromText() {
    var settings = OsmNetworkReaderSettings.createFromYaml(List.of(text("network:\n" +
        "  intersections:\n" +
        "    trafficSignalKindOverrides:\n      123: {value: RAMP_METER, reason: \"on site 2026-10-30\"}\n" +
        "    trafficSignalDirectionOverrides:\n      456: BACKWARD\n")));
    var intersectionSettings = settings.getIntersectionSettings();

    assertEquals(OsmTrafficSignalKind.RAMP_METER, intersectionSettings.getTrafficSignalKindOverride(123));
    assertTrue(intersectionSettings.isHandledAsTrafficSignalOfKind(123, Map.of(), OsmTrafficSignalKind.RAMP_METER));
    assertEquals("on site 2026-10-30", intersectionSettings.getTrafficSignalKindOverrides().get(123L).getReason());
    assertEquals(OsmTrafficSignalDirection.BACKWARD, intersectionSettings.getTrafficSignalDirectionOverride(456));
  }
}
