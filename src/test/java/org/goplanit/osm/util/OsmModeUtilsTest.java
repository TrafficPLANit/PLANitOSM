package org.goplanit.osm.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;

import org.goplanit.osm.tags.OsmRoadModeCategoryTags;
import org.goplanit.osm.tags.OsmRoadModeTags;
import org.goplanit.osm.tags.OsmTags;
import org.goplanit.osm.tags.OsmTollTags;
import org.junit.jupiter.api.Test;

/**
 * Tests the readers of OSM mode keys: each OSM road mode takes the value of its most specific key of a kind, its own
 * key, else the key of the smallest category holding it, so a vehicle and its category never give it both values
 *
 * @author markr
 */
public class OsmModeUtilsTest {

  /** A vehicle's own plain key decides for it, over the key of its category, which decides for the other vehicles */
  @Test
  public void plainVehicleKeyWinsOverItsCategory() {
    var tags = Map.of("motor_vehicle", "no", "bus", "designated");
    assertTrue(OsmModeUtils.getOsmRoadModesWithValueTag(tags, OsmTags.YES, "designated").contains(OsmRoadModeTags.BUS));
    var osmRoadModesGivenNo = OsmModeUtils.getOsmRoadModesWithValueTag(tags, OsmTags.NO);
    assertFalse(osmRoadModesGivenNo.contains(OsmRoadModeTags.BUS));
    assertTrue(osmRoadModesGivenNo.contains(OsmRoadModeTags.MOTOR_CAR));
  }

  /** A vehicle's own prefixed key decides for it, over the prefixed key of its category */
  @Test
  public void prefixedVehicleKeyWinsOverItsCategory() {
    var tags = Map.of("toll:motor_vehicle", "yes", "toll:motorcycle", "no");
    var osmRoadModesGivenYes = OsmModeUtils.getPrefixedOsmRoadModesWithValueTag(OsmTollTags.TOLL, tags, OsmTags.YES);
    assertFalse(osmRoadModesGivenYes.contains(OsmRoadModeTags.MOTOR_CYCLE));
    assertTrue(osmRoadModesGivenYes.contains(OsmRoadModeTags.MOTOR_CAR));
    assertTrue(osmRoadModesGivenYes.contains(OsmRoadModeTags.HEAVY_GOODS));
    assertEquals(Set.of(OsmRoadModeTags.MOTOR_CYCLE),
        Set.copyOf(OsmModeUtils.getPrefixedOsmRoadModesWithValueTag(OsmTollTags.TOLL, tags, OsmTags.NO)));
  }

  /** A vehicle's own suffixed key decides for it, over the suffixed key of its category */
  @Test
  public void suffixedVehicleKeyWinsOverItsCategory() {
    var tags = Map.of("motor_vehicle:forward", "no", "bus:forward", "yes");
    var osmRoadModesGivenNo = OsmModeUtils.getPostfixedOsmRoadModesWithValueTag("forward", tags, OsmTags.NO);
    assertFalse(osmRoadModesGivenNo.contains(OsmRoadModeTags.BUS));
    assertTrue(osmRoadModesGivenNo.contains(OsmRoadModeTags.MOTOR_CAR));
  }

  /** Of two categories holding a vehicle, the one holding fewer vehicles decides: psv over motor_vehicle for bus */
  @Test
  public void categoryWithFewerVehiclesWins() {
    var tags = Map.of("motor_vehicle", "yes", "psv", "no");
    assertTrue(OsmModeUtils.getOsmRoadModesWithValueTag(tags, OsmTags.NO).contains(OsmRoadModeTags.BUS));
    var osmRoadModesGivenYes = OsmModeUtils.getOsmRoadModesWithValueTag(tags, OsmTags.YES);
    assertFalse(osmRoadModesGivenYes.contains(OsmRoadModeTags.BUS));
    assertTrue(osmRoadModesGivenYes.contains(OsmRoadModeTags.MOTOR_CAR));
  }

  /** The most specific key decides even when its value is not asked for: motor_vehicle=destination keeps motorcar
   * out of vehicle=no, while bicycle, not a motor vehicle, takes vehicle's no */
  @Test
  public void categoryKeyDecidesWhateverItsValue() {
    var osmRoadModesGivenNo = OsmModeUtils.getOsmRoadModesWithValueTag(
        Map.of("motor_vehicle", "destination", "vehicle", "no"), OsmTags.NO);
    assertFalse(osmRoadModesGivenNo.contains(OsmRoadModeTags.MOTOR_CAR));
    assertTrue(osmRoadModesGivenNo.contains(OsmRoadModeTags.BICYCLE));
  }

  /** The deciding key names one vehicle when it is the mode's own key, and the vehicles of its category otherwise */
  @Test
  public void vehicleCountOfTheDecidingKey() {
    var vehicleCountByOsmRoadMode = OsmModeUtils.findOsmRoadModesWithValueTagAndVehicleCount(
        false, null, Map.of("motor_vehicle", "no", "bus", "no"), OsmTags.NO);
    assertEquals(1, vehicleCountByOsmRoadMode.get(OsmRoadModeTags.BUS));
    assertEquals(OsmRoadModeCategoryTags.getRoadModesByCategory(OsmRoadModeCategoryTags.MOTOR_VEHICLE).size(),
        vehicleCountByOsmRoadMode.get(OsmRoadModeTags.MOTOR_CAR));
    assertFalse(vehicleCountByOsmRoadMode.containsKey(OsmRoadModeTags.BICYCLE));
  }

  /** Values are stripped of special characters before they are compared; holds before the fix too */
  @Test
  public void valuesStrippedBeforeTheyAreCompared() {
    assertEquals(Set.of(OsmRoadModeTags.HEAVY_GOODS), Set.copyOf(OsmModeUtils.getPrefixedOsmRoadModesWithValueTag(
        OsmTollTags.TOLL, Map.of("toll:hgv", "yes;"), OsmTags.YES)));
  }

  /** "A bus stop not for other public service vehicles": bus=yes with psv=no is a stop for buses */
  @Test
  public void busStopNotForOtherPublicServiceVehicles() {
    assertTrue(OsmModeUtils.collectEligibleOsmRoadModesOnPtOsmEntity(
        1, Map.of("bus", "yes", "psv", "no"), null).contains(OsmRoadModeTags.BUS));
  }
}
