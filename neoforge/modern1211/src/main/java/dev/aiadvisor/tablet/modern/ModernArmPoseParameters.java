package dev.aiadvisor.tablet.modern;

import net.minecraft.client.model.HumanoidModel;
import net.neoforged.fml.common.asm.enumextension.EnumProxy;
import net.neoforged.neoforge.client.IArmPoseTransformer;

/** Loaded only when NeoForge extends the client humanoid arm-pose enum. */
public final class ModernArmPoseParameters {
    public static final EnumProxy<HumanoidModel.ArmPose> POSE = new EnumProxy<>(
            HumanoidModel.ArmPose.class, true, (IArmPoseTransformer) ModernClient::animateThirdPerson);

    private ModernArmPoseParameters() {}
}

