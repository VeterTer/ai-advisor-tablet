package dev.aiadvisor.tablet.legacy;

import com.google.gson.JsonObject;
import java.util.UUID;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.crafting.IShapedRecipe;

/** A vanilla-shaped recipe carrying a preview nonce, never a binding or privilege. */
final class TabletRecipe implements CraftingRecipe, IShapedRecipe<CraftingContainer> {
    private final ShapedRecipe shaped;

    TabletRecipe(ShapedRecipe shaped) { this.shaped=shaped; }

    @Override public boolean matches(CraftingContainer input, Level level) { return shaped.matches(input,level); }

    @Override public ItemStack assemble(CraftingContainer input, RegistryAccess registries) {
        ItemStack output=shaped.assemble(input,registries);
        if (output.is(AdvisorMod.TABLET.get())) TabletItem.markCraftCandidate(output,UUID.randomUUID());
        return output;
    }

    @Override public int getRecipeWidth() { return shaped.getWidth(); }
    @Override public int getRecipeHeight() { return shaped.getHeight(); }
    @Override public boolean canCraftInDimensions(int width,int height) { return shaped.canCraftInDimensions(width,height); }
    @Override public NonNullList<Ingredient> getIngredients() { return shaped.getIngredients(); }
    @Override public NonNullList<ItemStack> getRemainingItems(CraftingContainer input) { return shaped.getRemainingItems(input); }
    @Override public ItemStack getResultItem(RegistryAccess registries) { return shaped.getResultItem(registries); }
    @Override public CraftingBookCategory category() { return shaped.category(); }
    @Override public String getGroup() { return shaped.getGroup(); }
    @Override public ResourceLocation getId() { return shaped.getId(); }
    @Override public RecipeSerializer<?> getSerializer() { return AdvisorMod.TABLET_RECIPE.get(); }
    @Override public boolean showNotification() { return shaped.showNotification(); }

    static final class Serializer implements RecipeSerializer<TabletRecipe> {
        @Override public TabletRecipe fromJson(ResourceLocation id,JsonObject json) {
            return new TabletRecipe(RecipeSerializer.SHAPED_RECIPE.fromJson(id,json));
        }

        @Override public TabletRecipe fromNetwork(ResourceLocation id,FriendlyByteBuf buffer) {
            ShapedRecipe recipe=RecipeSerializer.SHAPED_RECIPE.fromNetwork(id,buffer);
            if (recipe==null) throw new IllegalArgumentException("Invalid tablet recipe");
            return new TabletRecipe(recipe);
        }

        @Override public void toNetwork(FriendlyByteBuf buffer,TabletRecipe recipe) {
            RecipeSerializer.SHAPED_RECIPE.toNetwork(buffer,recipe.shaped);
        }
    }
}
