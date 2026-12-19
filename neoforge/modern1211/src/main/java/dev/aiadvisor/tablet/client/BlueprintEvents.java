package dev.aiadvisor.tablet.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;

@EventBusSubscriber(modid = "ai_advisor_tablet", value = Dist.CLIENT)
public final class BlueprintEvents {
    private BlueprintEvents() {}

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        BlueprintProjection.tick();
        FanWelcomeScreen.pump(); FanSoundtrack.tick();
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

    @SubscribeEvent
    public static void register(RegisterKeyMappingsEvent event) {
        event.register(BlueprintProjection.PIN);
        event.register(BlueprintProjection.ROTATE);
        event.register(BlueprintProjection.STOP);
            event.register(FanSoundtrack.RESTORE);
    }
}
