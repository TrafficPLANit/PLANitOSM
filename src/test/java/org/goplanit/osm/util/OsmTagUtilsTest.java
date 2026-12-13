package org.goplanit.osm.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Tests for the ref values of OSM tags, {@link OsmTagUtils#getValuesForSupportedRefKeys(Map)}
 *
 * @author markr
 */
public class OsmTagUtilsTest {

  /** "A Melbourne stop id": ref=ID.942 is one value, the dot kept, as Melbourne tags a bus stop's id so */
  @Test
  public void refWithADotIsOneValue() {
    assertEquals(List.of("ID.942"), OsmTagUtils.getValuesForSupportedRefKeys(Map.of("ref", "ID.942")));
  }

  /** "Several refs in one tag": ref=1;2 and local_ref=1 &amp; 2 give each number, with no empty value between */
  @Test
  public void refsSplitOnTheirSeparatorsWithoutEmptyValues() {
    assertEquals(List.of("1", "2"), OsmTagUtils.getValuesForSupportedRefKeys(Map.of("ref", "1;2")));
    assertEquals(List.of("1", "2"), OsmTagUtils.getValuesForSupportedRefKeys(Map.of("local_ref", "1 & 2")));
  }
}
