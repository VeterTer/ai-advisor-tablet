package dev.aiadvisor.tablet.client;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.sound.PlaySoundEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = "ai_advisor_tablet", value = Dist.CLIENT)
public final class BlueprintEvents {
    private BlueprintEvents() {}

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) { BlueprintProjection.tick(); FanWelcomeScreen.pump(); FanSoundtrack.tick(); }
    }

    @SubscribeEvent
    public static void music(PlaySoundEvent event) {
        if(FanSoundtrack.suppressMusic(event.getOriginalSound()))event.setSound(null);
    }

    @SubscribeEvent
    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_PARTICLES)
            BlueprintProjection.render(event.getPoseStack(), event.getCamera().getPosition());
    }

    @Mod.EventBusSubscriber(modid = "ai_advisor_tablet", value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Keys {
        private Keys() {}
        @SubscribeEvent
        public static void register(RegisterKeyMappingsEvent event) {
            event.register(BlueprintProjection.PIN);
            event.register(BlueprintProjection.ROTATE);
            event.register(BlueprintProjection.STOP);
            event.register(FanSoundtrack.RESTORE);
        }
    }
}
