package dev.aiadvisor.tablet.modern;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

final class ModernNetwork {
    private static final int REQUEST_CHARS = 6000;
    private static final int REPLY_CHARS = 100000;

    private ModernNetwork() {}

    static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("5-fan");
        registrar.playToServer(Request.TYPE, Request.CODEC, (message, context) -> {
            if (context.player() instanceof ServerPlayer player) {
                ModernServer.receive(player, message.json());
            }
        });
        registrar.playToClient(Reply.TYPE, Reply.CODEC, (message, context) -> {
            if (FMLEnvironment.dist.isClient()) ModernClient.receive(message.json());
        });
        registrar.playToClient(Pose.TYPE, Pose.CODEC, (message, context) -> {
            if (FMLEnvironment.dist.isClient()) ModernClient.receivePose(message.entityId(), message.hand());
        });
    }

    static void send(ServerPlayer player, String json) {
        if (json != null && json.length() <= REPLY_CHARS) {
            PacketDistributor.sendToPlayer(player, new Reply(json));
        } else {
            PacketDistributor.sendToPlayer(player, new Reply(
                    "{\"op\":\"error\",\"code\":\"RESPONSE_LIMIT\",\"message\":\"The tablet response exceeded the packet limit.\"}"));
        }
    }

    static void sendPose(ServerPlayer player, int hand) {
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(player, new Pose(player.getId(), hand));
    }

    static void sendPoseTo(ServerPlayer observer, ServerPlayer player, int hand) {
        PacketDistributor.sendToPlayer(observer, new Pose(player.getId(), hand));
    }

    record Request(String json) implements CustomPacketPayload {
        static final Type<Request> TYPE = new Type<>(ModernTablet.id("advisor_request"));
        static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC =
                StreamCodec.of((buf, msg) -> buf.writeUtf(msg.json, REQUEST_CHARS),
                        buf -> new Request(buf.readUtf(REQUEST_CHARS)));
        @Override public Type<Request> type() { return TYPE; }
    }

    record Reply(String json) implements CustomPacketPayload {
        static final Type<Reply> TYPE = new Type<>(ModernTablet.id("advisor_reply"));
        static final StreamCodec<RegistryFriendlyByteBuf, Reply> CODEC =
                StreamCodec.of((buf, msg) -> buf.writeUtf(msg.json, REPLY_CHARS),
                        buf -> new Reply(buf.readUtf(REPLY_CHARS)));
        @Override public Type<Reply> type() { return TYPE; }
    }

    record Pose(int entityId, int hand) implements CustomPacketPayload {
        static final Type<Pose> TYPE = new Type<>(ModernTablet.id("tablet_pose"));
        static final StreamCodec<RegistryFriendlyByteBuf, Pose> CODEC =
                StreamCodec.of((buf, msg) -> {
                    buf.writeVarInt(msg.entityId);
                    buf.writeByte(msg.hand);
                }, buf -> new Pose(buf.readVarInt(), buf.readByte()));
        @Override public Type<Pose> type() { return TYPE; }
    }
}

