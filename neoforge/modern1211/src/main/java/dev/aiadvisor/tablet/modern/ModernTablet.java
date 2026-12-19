package dev.aiadvisor.tablet.modern;

import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

import java.util.UUID;

@Mod(ModernTablet.MOD_ID)
public final class ModernTablet {
    public static final String MOD_ID = "ai_advisor_tablet";
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
    private static final DeferredRegister.DataComponents COMPONENTS =
            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, MOD_ID);

    static final DeferredHolder<DataComponentType<?>, DataComponentType<UUID>> OWNER =
            COMPONENTS.registerComponentType("owner_uuid",
                    builder -> builder.persistent(UUIDUtil.CODEC).networkSynchronized(UUIDUtil.STREAM_CODEC));
    static final DeferredHolder<DataComponentType<?>, DataComponentType<UUID>> TABLET_ID =
            COMPONENTS.registerComponentType("tablet_id",
                    builder -> builder.persistent(UUIDUtil.CODEC).networkSynchronized(UUIDUtil.STREAM_CODEC));
    static final DeferredHolder<DataComponentType<?>, DataComponentType<UUID>> CRAFT_CANDIDATE =
            COMPONENTS.registerComponentType("craft_candidate",
                    builder -> builder.persistent(UUIDUtil.CODEC).networkSynchronized(UUIDUtil.STREAM_CODEC));
    private static final DeferredRegister<RecipeSerializer<?>> SERIALIZERS =
            DeferredRegister.create(Registries.RECIPE_SERIALIZER, MOD_ID);
    static final DeferredHolder<RecipeSerializer<?>, RecipeSerializer<TabletRecipe>> TABLET_RECIPE =
            SERIALIZERS.register("tablet_crafting", TabletRecipe.Serializer::new);
    static final DeferredItem<TabletItem> TABLET =
            ITEMS.register("tablet", () -> new TabletItem(new Item.Properties().stacksTo(1)));

    public ModernTablet(IEventBus modBus) {
        ITEMS.register(modBus);
        COMPONENTS.register(modBus);
        SERIALIZERS.register(modBus);
        modBus.addListener(ModernNetwork::register);
        modBus.addListener(ModernServer::creativeTab);
        ModernServer.register(NeoForge.EVENT_BUS);
    }

    static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }
}

