package dev.aiadvisor.tablet.client;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.aiadvisor.tablet.structure.Blueprint;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/** Client-side overlay only. No block placement, chunk requests or packets. */
public final class BlueprintProjection {
    public static final KeyMapping PIN = new KeyMapping("key.ai_advisor_tablet.projection.pin",
        GLFW.GLFW_KEY_G, "key.categories.ai_advisor_tablet");
    public static final KeyMapping ROTATE = new KeyMapping("key.ai_advisor_tablet.projection.rotate",
        GLFW.GLFW_KEY_J, "key.categories.ai_advisor_tablet");
    public static final KeyMapping STOP = new KeyMapping("key.ai_advisor_tablet.projection.stop",
        GLFW.GLFW_KEY_K, "key.categories.ai_advisor_tablet");
    private static ClientLevel level;
    private static Blueprint current;
    private static BlockPos anchor;
    private static int turns;
    private static List<Voxel> voxels = List.of();

    private record Voxel(Blueprint.Cell position, BlockState state, boolean exact) {}
    private BlueprintProjection() {}

    public static void start(Blueprint blueprint) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        level = mc.level;
        current = blueprint;
        anchor = null;
        turns = 0;
        rebuild();
        mc.player.displayClientMessage(Component.translatable("message.ai_advisor_tablet.projection.start",
            PIN.getTranslatedKeyMessage(), ROTATE.getTranslatedKeyMessage(), STOP.getTranslatedKeyMessage()), true);
    }

    private static void clear() {
        level = null;
        current = null;
        anchor = null;
        voxels = List.of();
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (level != mc.level || mc.player == null || !mc.player.isAlive()) clear();
        boolean pin = false, rotate = false, stop = false;
        while (PIN.consumeClick()) pin = true;
        while (ROTATE.consumeClick()) rotate = true;
        while (STOP.consumeClick()) stop = true;
        if (current == null || mc.screen != null) return;
        if (stop) {
            clear();
            mc.player.displayClientMessage(Component.translatable("message.ai_advisor_tablet.projection.stop"), true);
            return;
        }
        if (pin) {
            anchor = anchor == null ? target(mc) : null;
            mc.player.displayClientMessage(Component.translatable(anchor == null ?
                "message.ai_advisor_tablet.projection.aim" : "message.ai_advisor_tablet.projection.pin"), true);
        }
        if (rotate) {
            turns = (turns + 1) % 4;
            rebuild();
        }
    }

    private static BlockPos target(Minecraft mc) {
        return mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
            ? hit.getBlockPos().relative(hit.getDirection()) : null;
    }

    private static void rebuild() {
        Rotation rotation = switch (turns) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
        List<BlockState> expected = new ArrayList<>();
        List<Boolean> exact = new ArrayList<>();
        for (String state : current.palette()) {
            String id = Blueprint.blockId(state);
            var block = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.tryParse(id));
            BlockState resolved = null;
            try {
                if (block.isPresent()) {
                    resolved = block.get().defaultBlockState();
                    if (state.length() > id.length()) {
                        for (String pair : state.substring(id.length() + 1, state.length() - 1).split(",")) {
                            int sep = pair.indexOf('=');
                            var property = block.get().getStateDefinition().getProperty(pair.substring(0,sep));
                            if (property == null) throw new IllegalArgumentException("Unknown state");
                            resolved = setProperty(resolved, property, pair.substring(sep+1));
                        }
                        resolved = resolved.rotate(rotation);
                    }
                }
            } catch (RuntimeException ex) { resolved = null; }
            expected.add(resolved);
            exact.add(state.length() > id.length());
        }
        voxels = current.cells().stream().map(c -> new Voxel(c.rotate(turns,current.width(),current.depth()),
            expected.get(c.state()),exact.get(c.state()))).toList();
    }

    private static <T extends Comparable<T>> BlockState setProperty(BlockState state, Property<T> property, String value) {
        return state.setValue(property, property.getValue(value).orElseThrow(IllegalArgumentException::new));
    }

    public static void render(PoseStack pose, Vec3 camera) {
        Minecraft mc = Minecraft.getInstance();
        if (current == null || level != mc.level || mc.screen != null) return;
        BlockPos origin = anchor == null ? target(mc) : anchor;
        if (origin == null) return;
        Vec3 delta = Vec3.atCenterOf(origin).subtract(camera);
        if (delta.lengthSqr() > 128 * 128) return;
        var buffers = mc.renderBuffers().bufferSource();
        var lines = buffers.getBuffer(RenderType.lines());
        pose.pushPose();
        try {
            pose.translate(-camera.x, -camera.y, -camera.z);
            int drawn = 0;
            for (Voxel voxel : voxels) {
                var cell = voxel.position;
                BlockPos pos = origin.offset(cell.x(), cell.y(), cell.z());
                if (pos.distToCenterSqr(camera.x, camera.y, camera.z) > 56 * 56 ||
                    level.isOutsideBuildHeight(pos) || !level.hasChunkAt(pos)) continue;
                BlockState actual = level.getBlockState(pos);
                BlockState desired = voxel.state();
                boolean matches = desired != null && (voxel.exact() ? actual.equals(desired) : actual.is(desired.getBlock()));
                boolean clash = !matches && !actual.canBeReplaced();
                double inset = actual.isAir() ? .045 : -.006;
                double x = pos.getX()+inset, y = pos.getY()+inset, z = pos.getZ()+inset;
                double span = 1.-2.*inset;
                LevelRenderer.renderLineBox(pose, lines, x,y,z,x+span,y+span,z+span,
                    clash ? 1f : .18f, clash ? .30f : .94f, matches ? .38f : clash ? .24f : 1f, .9f);
                if (++drawn >= Blueprint.MAX_BLOCKS) break;
            }
            if (level.hasChunkAt(origin)) LevelRenderer.renderLineBox(pose, lines, origin.getX(),origin.getY(),origin.getZ(),
                origin.getX()+1.,origin.getY()+1.,origin.getZ()+1.,1f,.78f,.25f,1f);
        } finally {
            pose.popPose();
            buffers.endBatch(RenderType.lines());
        }
    }
}
