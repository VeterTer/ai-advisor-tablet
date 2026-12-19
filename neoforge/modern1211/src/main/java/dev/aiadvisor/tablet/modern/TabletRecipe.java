package dev.aiadvisor.tablet.modern;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;

import java.util.UUID;

/** Shaped craft; the nonce only correlates the real result with its quick-move copy. */
final class TabletRecipe implements CraftingRecipe {
    private final ShapedRecipe shaped;

    TabletRecipe(ShapedRecipe shaped) { this.shaped = shaped; }

    @Override public boolean matches(CraftingInput input, Level level) { return shaped.matches(input, level); }

    @Override public ItemStack assemble(CraftingInput input, HolderLookup.Provider lookup) {
        ItemStack result = shaped.assemble(input, lookup);
        if (result.is(ModernTablet.TABLET.get())) result.set(ModernTablet.CRAFT_CANDIDATE.get(), UUID.randomUUID());
        return result;
    }

    int width() { return shaped.getWidth(); }
    int height() { return shaped.getHeight(); }

    @Override public boolean canCraftInDimensions(int w, int h) { return shaped.canCraftInDimensions(w, h); }
    @Override public NonNullList<Ingredient> getIngredients() { return shaped.getIngredients(); }
    @Override public NonNullList<ItemStack> getRemainingItems(CraftingInput input) { return shaped.getRemainingItems(input); }
    @Override public ItemStack getResultItem(HolderLookup.Provider lookup) { return shaped.getResultItem(lookup); }
    @Override public CraftingBookCategory category() { return shaped.category(); }
    @Override public String getGroup() { return shaped.getGroup(); }
    @Override public RecipeSerializer<?> getSerializer() { return ModernTablet.TABLET_RECIPE.get(); }
    @Override public boolean showNotification() { return shaped.showNotification(); }

    static final class Serializer implements RecipeSerializer<TabletRecipe> {
        private final MapCodec<TabletRecipe> codec =
                RecipeSerializer.SHAPED_RECIPE.codec().xmap(TabletRecipe::new, recipe -> recipe.shaped);
        private final StreamCodec<RegistryFriendlyByteBuf, TabletRecipe> stream = StreamCodec.of(
                (buf, recipe) -> RecipeSerializer.SHAPED_RECIPE.streamCodec().encode(buf, recipe.shaped),
                buf -> new TabletRecipe(RecipeSerializer.SHAPED_RECIPE.streamCodec().decode(buf)));

        @Override public MapCodec<TabletRecipe> codec() { return codec; }
        @Override public StreamCodec<RegistryFriendlyByteBuf, TabletRecipe> streamCodec() { return stream; }
    }
}

