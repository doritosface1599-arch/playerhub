package com.example.hub;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Two simple packets: the client asks for things, the server answers with JSON text. */
public class HubPackets {

    /** Client -> server: an action name plus one text argument. */
    public record Request(String action, String arg) implements CustomPayload {
        public static final CustomPayload.Id<Request> ID =
                new CustomPayload.Id<>(Identifier.of("playerhub", "request"));
        public static final PacketCodec<RegistryByteBuf, Request> CODEC = PacketCodec.tuple(
                PacketCodecs.string(64), Request::action,
                PacketCodecs.string(30000), Request::arg,
                Request::new);

        @Override
        public CustomPayload.Id<? extends CustomPayload> getId() {
            return ID;
        }
    }

    /** Server -> client: a type name ("state", "storage", "recipes") plus JSON text. */
    public record Reply(String type, String json) implements CustomPayload {
        public static final CustomPayload.Id<Reply> ID =
                new CustomPayload.Id<>(Identifier.of("playerhub", "reply"));
        public static final PacketCodec<RegistryByteBuf, Reply> CODEC = PacketCodec.tuple(
                PacketCodecs.string(64), Reply::type,
                PacketCodecs.string(900000), Reply::json,
                Reply::new);

        @Override
        public CustomPayload.Id<? extends CustomPayload> getId() {
            return ID;
        }
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(Request.ID, Request.CODEC);
        PayloadTypeRegistry.playS2C().register(Reply.ID, Reply.CODEC);
    }
}
