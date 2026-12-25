package com.mystipixel.royalwardrobe.gui;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MenuLayoutTest {

    @Test
    void navigationButtonsSitOnSeparateSlotsInTheBottomRow() throws IOException {
        YamlConfiguration gui = load();
        Map<Integer, String> taken = new HashMap<>();
        for (String button : List.of("previous", "next", "close")) {
            int row = gui.getInt("nav." + button + ".row");
            int column = gui.getInt("nav." + button + ".column");
            assertEquals(6, row, button + " row");
            assertTrue(column >= 1 && column <= 9, button + " column");
            assertNull(taken.put((row - 1) * 9 + column - 1, button), button + " shares a slot");
        }
        assertEquals(List.of(), gui.getMapList("buttons"));
    }

    // the text that used to be built in WardrobeMenu, now read from the menu file
    @Test
    void shippedFormatsMatchWhatTheCodeShowedBefore() throws IOException {
        YamlConfiguration gui = load();
        assertEquals("Setup #" + 7, gui.getString("default-name").replace("%number%", "7"));
        assertEquals("empty", gui.getString("no-pieces"));
        assertEquals("MMM d, yyyy", gui.getString("date-format"));
    }

    @Test
    void everyItemHasAName() throws IOException {
        YamlConfiguration gui = load();
        for (String path : List.of("title", "nav.filler", "empty-slot.item", "locked-slot.item", "corrupt-slot.item",
                "dye.store.item", "dye.equip.item", "dye.locked.item", "dye.corrupt.item", "dye.unequip.item",
                "nav.previous.item", "nav.next.item", "nav.close.item")) {
            String value = gui.getString(path);
            assertNotNull(value, path);
            assertTrue(path.equals("title") || value.contains("name:\""), path + " has no name");
        }
    }

    @Test
    void buttonsMayUseColumnsPastTheGridButNotItsGearSlots() {
        assertTrue(WardrobeMenu.inGrid(0, 7), "helmet of set 1");
        assertTrue(WardrobeMenu.inGrid(4 * 9 + 6, 7), "dye of set 7");
        assertTrue(!WardrobeMenu.inGrid(8, 7), "column 9, row 1, past 7 columns");
        assertTrue(!WardrobeMenu.inGrid(4 * 9 + 7, 7), "column 8 of the dye row");
        assertTrue(!WardrobeMenu.inGrid(5 * 9, 9), "bottom row");
        assertTrue(WardrobeMenu.inGrid(8, 9), "a full-width grid has no spare columns");
    }

    @Test
    void requirementsGoWhereTheLoreSaysOrBelowIt() throws IOException {
        List<String> block = load().getStringList("requirements");
        List<String> unmet = List.of("&cCombat 20", "Mining 3");
        assertEquals(List.of("a", "", "&cSome effects of this set won't work yet:", "&8- &c&cCombat 20",
                        "&8- &cMining 3", "b"),
                WardrobeMenu.withRequirements(List.of("a", "%requirements%", "b"), block, unmet));
        assertEquals(6, WardrobeMenu.withRequirements(List.of("a", "b"), block, unmet).size());
        assertEquals(List.of("a", "b"), WardrobeMenu.withRequirements(List.of("a", "%requirements%", "b"), block, List.of()));
        assertEquals(List.of("a"), WardrobeMenu.withRequirements(List.of("a"), List.of(), unmet));
        assertTrue(load().getStringList("dye.equip.lore").contains("%requirements%"));
        assertTrue(load().getStringList("dye.unequip.lore").contains("%requirements%"));
    }

    // libreforge hands out hex colours as section-sign codes
    @Test
    void hexColoursOfARequirementAreKept() {
        assertEquals(net.kyori.adventure.text.format.TextColor.color(0x12AB34),
                com.mystipixel.royalwardrobe.util.Text.of("&x&1&2&a&b&3&4Combat").color());
    }

    private static YamlConfiguration load() throws IOException {
        try (InputStream in = MenuLayoutTest.class.getClassLoader().getResourceAsStream("gui/wardrobe.yml")) {
            assertNotNull(in, "gui/wardrobe.yml is not bundled");
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }
}
