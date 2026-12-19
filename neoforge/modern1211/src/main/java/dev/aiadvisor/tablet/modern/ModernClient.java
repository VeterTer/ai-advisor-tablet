package dev.aiadvisor.tablet.modern;

import dev.aiadvisor.tablet.client.TabletScreen;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.HashMap;
import java.util.Map;

@EventBusSubscriber(modid = ModernTablet.MOD_ID, value = Dist.CLIENT)
public final class ModernClient {
    private static final Map<Integer, Pose> POSES = new HashMap<>();
    private static ClientLevel level;
    private static boolean tickRegistered;
    private static int ticks;

    private ModernClient() {}

    static void receive(String message) {
        TabletScreen.receive(message, json -> PacketDistributor.sendToServer(new ModernNetwork.Request(json)));
    }

    static void receivePose(int entityId, int netHand) {
        migrateLevel();
        if (netHand == 0) POSES.remove(entityId);
        else if (netHand == 1 || netHand == 2) {
            POSES.put(entityId, new Pose(netHand == 1 ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND,
                    System.nanoTime()));
        }
    }

    @SubscribeEvent
    public static void registerExtensions(RegisterClientExtensionsEvent event) {
        event.registerItem(new IClientItemExtensions() {
            @Override
            public HumanoidModel.ArmPose getArmPose(LivingEntity entity, InteractionHand hand, ItemStack stack) {
                migrateLevel();
                Pose pose = POSES.get(entity.getId());
                return pose != null && pose.hand == hand ? tabletArmPose() : null;
            }

            @Override
            public boolean applyForgeHandTransform(PoseStack stack, LocalPlayer player, HumanoidArm arm,
                                                    ItemStack item, float partialTick, float equip, float swing) {
                migrateLevel();
                Pose pose = POSES.get(player.getId());
                if (pose == null) return false;
                HumanoidArm activeArm = pose.hand == InteractionHand.MAIN_HAND ?
                        player.getMainArm() : player.getMainArm().getOpposite();
                if (activeArm != arm) return false;
                float ease = raise(pose);
                float tap = tap(pose) * ease;
                float side = arm == HumanoidArm.RIGHT ? 1f : -1f;
                stack.translate(side * Mth.lerp(ease, .56f, .30f),
                        Mth.lerp(ease, -.52f - equip * .60f, -.32f) - tap * .012f, Mth.lerp(ease, -.72f, -.84f));
                stack.mulPose(Axis.YP.rotationDegrees(side * Mth.lerp(ease, 0f, -12f)));
                stack.mulPose(Axis.XP.rotationDegrees(Mth.lerp(ease, 0f, 14f) + tap * 1.4f));
                return true;
            }
        }, ModernTablet.TABLET.get());
        if (!tickRegistered) {
            tickRegistered = true;
            NeoForge.EVENT_BUS.addListener(ModernClient::tick);
        }
    }

    private static HumanoidModel.ArmPose tabletArmPose() {
        return HumanoidModel.ArmPose.valueOf("AI_ADVISOR_TABLET_READ");
    }

    static void animateThirdPerson(HumanoidModel<?> model, LivingEntity entity, HumanoidArm arm) {
        Pose reading = POSES.get(entity.getId());
        if (reading == null) return;
        boolean right = arm == HumanoidArm.RIGHT;
        float side = right ? 1f : -1f;
        var support = right ? model.rightArm : model.leftArm;
        var touch = right ? model.leftArm : model.rightArm;
        float raise = raise(reading);
        float tilt = Mth.clamp(model.head.xRot, -.35f, .45f) * .30f;
        float tap = tap(reading);
        support.xRot = Mth.lerp(raise, support.xRot, -1.44f + tilt);
        support.yRot = Mth.lerp(raise, support.yRot, -side * .31f);
        support.zRot = Mth.lerp(raise, support.zRot, side * .08f);
        touch.xRot = Mth.lerp(raise, touch.xRot, -1.17f + tilt - tap * .14f);
        touch.yRot = Mth.lerp(raise, touch.yRot, side * (.47f + tap * .09f));
        touch.zRot = Mth.lerp(raise, touch.zRot, -side * .08f);
    }

    private static float raise(Pose pose) {
        float t = Mth.clamp((System.nanoTime() - pose.startTime) / 240_000_000f, 0f, 1f);
        return t * t * (3f - 2f * t);
    }

    private static float tap(Pose pose) {
        float seconds = Math.max(0f, (System.nanoTime() - pose.startTime) / 1_000_000_000f - .24f);
        float phase = (seconds % 1.38f) / 1.38f;
        if (phase > .32f) return 0f;
        float wave = Mth.sin(phase / .32f * (float) Math.PI);
        return wave * wave;
    }

    private static void tick(ClientTickEvent.Post event) {
        migrateLevel();
        if (level != null && ++ticks % 100 == 0) {
            POSES.entrySet().removeIf(entry -> level.getEntity(entry.getKey()) == null);
        }
    }

    private static void migrateLevel() {
        ClientLevel next = Minecraft.getInstance().level;
        if (next != level) {
            POSES.clear();
            level = next;
        }
    }

    private record Pose(InteractionHand hand, long startTime) {}
}

