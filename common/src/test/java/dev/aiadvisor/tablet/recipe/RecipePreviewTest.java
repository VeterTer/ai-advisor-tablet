package dev.aiadvisor.tablet.recipe;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RecipePreviewTest {
    @Test void bothLoadersKeepExactCoordinatesAndEmptyCells() {
        var legacy = RecipePreview.from("minecraft:crafting", "Test item ×12",
            List.of("Grid 2x2 (row,column)", "(1,1) minecraft:copper_ingot", "(1,2) [empty]",
                "(2,1) minecraft:glass_pane | minecraft:white_stained_glass_pane", "(2,2) minecraft:redstone"));
        var modern = RecipePreview.from("minecraft:crafting", "Test item ×12",
            List.of("Grid 2x2", "r2c2: minecraft:redstone", "r1c2: [empty]",
                "r2c1: minecraft:glass_pane | minecraft:white_stained_glass_pane", "r1c1: minecraft:copper_ingot"));
        assertEquals(legacy, modern);
        assertEquals(RecipePreview.Kind.GRID, modern.kind());
        assertEquals(2, modern.columns());
        assertEquals(2, modern.rows());
        assertEquals("minecraft:copper_ingot", modern.slots().get(0).options().get(0).itemId());
        assertTrue(modern.slots().get(1).options().isEmpty());
        assertFalse(modern.slots().get(1).unknown());
        assertEquals(2, modern.slots().get(2).options().size());
        assertEquals("minecraft:redstone", modern.slots().get(3).options().get(0).itemId());
        assertEquals(12, modern.count());
        assertEquals("Test item", modern.title());
    }

    @Test void cookingAndShapelessAreNotPlacedInAnInventedPattern() {
        var furnace = RecipePreview.from("minecraft:smelting", "Copper Ingot", List.of("minecraft:raw_copper"));
        assertEquals(RecipePreview.Kind.FURNACE, furnace.kind());
        assertEquals(1, furnace.columns());
        assertEquals(1, furnace.count());

        var mix = RecipePreview.from("minecraft:crafting", "Dye", List.of("Shapeless", "minecraft:beetroot ×2", "mod:unknown|[more alternatives]"));
        assertEquals(RecipePreview.Kind.SHAPELESS, mix.kind());
        assertEquals(2, mix.slots().size());
        assertEquals(2, mix.slots().get(0).options().get(0).count());
        assertEquals("mod:unknown", mix.slots().get(1).options().get(0).itemId());
    }

    @Test void incompleteCustomGridFallsBackToKnownIngredientsOnly() {
        var partial = RecipePreview.from("mod:machine", "Cell", List.of("Grid 3x3", "r1c1: mod:dust",
            "r1c2: [custom ingredient]", "r3c3: [empty]", "r0c0: [empty]"));
        assertEquals(RecipePreview.Kind.STATION, partial.kind());
        assertEquals(2, partial.slots().size());
        assertEquals("mod:dust", partial.slots().get(0).options().get(0).itemId());
        assertTrue(partial.slots().get(1).unknown());
        var opaque = RecipePreview.from("minecraft:crafting", "[dynamic output]", List.of());
        assertEquals(RecipePreview.Kind.STATION, opaque.kind());
        assertTrue(opaque.slots().isEmpty());
    }
}
