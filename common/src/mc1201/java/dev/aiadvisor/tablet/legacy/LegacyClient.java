package dev.aiadvisor.tablet.legacy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.aiadvisor.tablet.client.TabletScreen;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;

final class LegacyClient {
    private record Pose(InteractionHand hand,long started) {}
    private static final Map<UUID, Pose> POSES = new HashMap<>();
    private static ClientLevel poseLevel;
    private static final HumanoidModel.ArmPose TABLET = HumanoidModel.ArmPose.create("AI_ADVISOR_TABLET", true,
            (model, entity, arm) -> {
                Pose pose = current(entity);
                if (pose == null || armFor(entity,pose.hand()) != arm) return;
                float strength = ramp(pose);
                float pulse = (float)Math.sin(entity.tickCount * 0.21) * 0.025F;
                ModelPart holding = arm == HumanoidArm.RIGHT ? model.rightArm : model.leftArm;
                holding.xRot += (-1.35F + model.head.xRot * 0.23F + pulse - holding.xRot) * strength;
                holding.yRot += (arm == HumanoidArm.RIGHT ? -0.32F : 0.32F) * strength;
                holding.zRot += (arm == HumanoidArm.RIGHT ? -0.12F : 0.12F) * strength;
                InteractionHand other = pose.hand()==InteractionHand.MAIN_HAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                if (entity.getItemInHand(other).isEmpty()) {
                    ModelPart tapping = arm == HumanoidArm.RIGHT ? model.leftArm : model.rightArm;
                    tapping.xRot += (-1.0F + pulse*2 - tapping.xRot) * strength;
                    tapping.yRot += (arm == HumanoidArm.RIGHT ? 0.42F : -0.42F) * strength;
                }
            });

    private LegacyClient() {}

    static void receive(String json) {
        try {
            JsonObject body = JsonParser.parseString(json).getAsJsonObject();
            if (body.has("op") && "pose".equals(body.get("op").getAsString())) {
                refreshLevel();
                UUID holder = UUID.fromString(body.get("player").getAsString());
                if (!body.get("open").getAsBoolean()) POSES.remove(holder);
                else if (poseLevel != null) {
                    if (POSES.size()>=128 && !POSES.containsKey(holder)) POSES.clear();
                    POSES.put(holder, new Pose(body.get("mainHand").getAsBoolean() ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND,
                            System.nanoTime()));
                }
                return;
            }
            TabletScreen.receive(json, LegacyNetwork::toServer);
        } catch (RuntimeException malformed) {
            // Ignore invalid server payload without printing chat, settings or credentials.
        }
    }

    private static void refreshLevel() {
        ClientLevel current = Minecraft.getInstance().level;
        if (current != poseLevel) { poseLevel=current; POSES.clear(); }
    }

    private static Pose current(LivingEntity entity) {
        refreshLevel();
        Pose pose = POSES.get(entity.getUUID());
        return pose != null && entity.getItemInHand(pose.hand()).is(AdvisorMod.TABLET.get()) ? pose : null;
    }

    private static float ramp(Pose pose) {
        float n = Math.min(1.0F, (System.nanoTime()-pose.started()) / 230_000_000.0F);
        return 1.0F - (1.0F-n)*(1.0F-n)*(1.0F-n);
    }

    private static HumanoidArm armFor(LivingEntity entity, InteractionHand hand) {
        return hand == InteractionHand.MAIN_HAND ? entity.getMainArm() : entity.getMainArm().getOpposite();
    }

    static void installRendering(Consumer<IClientItemExtensions> consumer) {
        consumer.accept(new IClientItemExtensions() {
            @Override
            public HumanoidModel.ArmPose getArmPose(LivingEntity holder, InteractionHand hand, ItemStack stack) {
                Pose pose = current(holder);
                return pose != null && pose.hand()==hand ? TABLET : null;
            }

            @Override
            public boolean applyForgeHandTransform(PoseStack stack, LocalPlayer player, HumanoidArm arm, ItemStack item,
                                                   float partialTick, float equipProgress, float swingProgress) {
                Pose pose = current(player);
                if (pose == null || armFor(player,pose.hand()) != arm) return false;
                float r = ramp(pose);
                int side = arm==HumanoidArm.RIGHT ? 1 : -1;
                stack.translate(side*(0.56F-0.28F*r), -0.52F-0.6F*equipProgress+0.22F*r, -0.72F-0.13F*r);
                stack.mulPose(Axis.XP.rotationDegrees(-18F*r));
                stack.mulPose(Axis.YP.rotationDegrees(-24F*side*r));
                stack.mulPose(Axis.ZP.rotationDegrees(7F*side*r));
                return true;
            }
        });
    }
}
