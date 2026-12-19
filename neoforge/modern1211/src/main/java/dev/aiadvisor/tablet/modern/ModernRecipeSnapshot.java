package dev.aiadvisor.tablet.modern;

import dev.aiadvisor.tablet.AdvisorRuntime;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.TreeSet;

/** Reads snapshots on the server thread without doing the entire scan in one tick. */
final class ModernRecipeSnapshot {
    private static final int MAX_PER_TICK = 180;
    private static final long TARGET_SLICE_NS = 2_500_000;
    private static final int MAX_INGREDIENT_SLOTS = 32;
    private static final int MAX_ALTERNATIVES = 10;
    private final MinecraftServer server;
    private final Iterator<RecipeHolder<?>> recipes;
    private final List<String> mods;
    private final List<AdvisorRuntime.Recipe> result = new ArrayList<>();

    ModernRecipeSnapshot(MinecraftServer server, List<String> mods) {
        this.server = server;
        this.mods = List.copyOf(mods);
        // getRecipes() is the active RecipeManager view. A reload replaces this snapshot instance.
        this.recipes = new ArrayList<>(server.getRecipeManager().getRecipes()).iterator();
    }

    boolean advance() {
        long start = System.nanoTime();
        for (int i = 0; i < MAX_PER_TICK && recipes.hasNext(); i++) {
            read(recipes.next());
            if (System.nanoTime() - start >= TARGET_SLICE_NS) break;
        }
        return !recipes.hasNext();
    }

    List<AdvisorRuntime.Recipe> result() { return List.copyOf(result); }
    List<String> mods() { return mods; }

    private void read(RecipeHolder<?> holder) {
        String id = holder.id().toString();
        try {
            var recipe = holder.value();
            String type = String.valueOf(BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType()));
            ItemStack output = recipe.getResultItem(server.registryAccess());
            var ingredients = new ArrayList<String>();
            if (output.isEmpty()) {
                result.add(new AdvisorRuntime.Recipe(id, type, "", "[dynamic output]", List.of()));
                return;
            }
            int width = 0, height = 0;
            if (recipe instanceof ShapedRecipe shaped) {
                width = shaped.getWidth();
                height = shaped.getHeight();
            } else if (recipe instanceof TabletRecipe tablet) {
                width = tablet.width();
                height = tablet.height();
            }
            boolean shapedGrid = width > 0 && height > 0 && width <= MAX_INGREDIENT_SLOTS && height <= MAX_INGREDIENT_SLOTS;
            var inputs = recipe.getIngredients();
            if (shapedGrid) ingredients.add("Grid " + width + "x" + height);
            else if (recipe instanceof net.minecraft.world.item.crafting.ShapelessRecipe) ingredients.add("Shapeless");
            int slotTotal = shapedGrid ? width * height : inputs.size();
            for (int slot = 0; slot < Math.min(slotTotal, MAX_INGREDIENT_SLOTS); slot++) {
                String label = shapedGrid ? "r" + (slot / width + 1) + "c" + (slot % width + 1) + ": " : "";
                if (slot >= inputs.size() || inputs.get(slot).isEmpty()) {
                    if (shapedGrid) ingredients.add(label + "[empty]");
                    continue;
                }
                var ingredient = inputs.get(slot);
                var alternatives = new TreeSet<String>();
                int options = 0;
                for (var option : ingredient.getItems()) {
                    if (options++ >= MAX_ALTERNATIVES) {
                        alternatives.add("[more alternatives]");
                        break;
                    }
                    alternatives.add(BuiltInRegistries.ITEM.getKey(option.getItem()).toString()
                            + (option.getCount() > 1 ? " ×" + option.getCount() : ""));
                }
                ingredients.add(label + (alternatives.isEmpty() ? "[custom ingredient]" : String.join(" | ", alternatives)));
            }
            if (slotTotal > MAX_INGREDIENT_SLOTS) ingredients.add("[additional slots omitted]");
            if (ingredients.isEmpty()) ingredients.add("[inputs unavailable]");
            result.add(new AdvisorRuntime.Recipe(id, type, BuiltInRegistries.ITEM.getKey(output.getItem()).toString(),
                    output.getHoverName().getString() + (output.getCount() > 1 ? " ×" + output.getCount() : ""), List.copyOf(ingredients)));
        } catch (RuntimeException ignored) {
            // Some modded recipes expose neither standard result nor ingredient descriptors.
            result.add(new AdvisorRuntime.Recipe(id, "unknown", "", "[custom recipe details unavailable]", List.of()));
        }
    }
}

