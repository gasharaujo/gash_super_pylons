package net.gasharaujo.superpylons;

import net.gasharaujo.superpylons.block.PylonControlRequest;
import net.gasharaujo.superpylons.block.PylonDebugView;
import net.gasharaujo.superpylons.client.PylonDebugOverlay;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

public record PylonControls(PylonControlRequest request) implements CustomPacketPayload {
    private static final Type<PylonControls> TYPE =
        new Type<>(Identifier.fromNamespaceAndPath(SuperPylonsMod.MOD_ID, "controls"));
    private static final StreamCodec<RegistryFriendlyByteBuf, PylonControls> CODEC = StreamCodec.of(
        (buffer, packet) -> {
            var message = packet.request();
            buffer.writeVarInt(message.menuId());
            buffer.writeVarInt(message.slot());
            ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, message.item());
            buffer.writeUtf(message.tag(), 256);
        },
        buffer -> new PylonControls(new PylonControlRequest(buffer.readVarInt(), buffer.readVarInt(),
            ItemStack.OPTIONAL_STREAM_CODEC.decode(buffer), buffer.readUtf(256))));

    private record DebugPacket(PylonDebugView view) implements CustomPacketPayload {
        private static final Type<DebugPacket> DEBUG = new Type<>(Identifier.fromNamespaceAndPath(
            SuperPylonsMod.MOD_ID, "debug_view"));
        private static final StreamCodec<RegistryFriendlyByteBuf, DebugPacket> DEBUG_CODEC = StreamCodec.of(
            (buffer, packet) -> packet.view().write(buffer), buffer -> new DebugPacket(PylonDebugView.read(buffer)));

        @Override public Type<DebugPacket> type() { return DEBUG; }
    }

    public static void showDebug(ServerPlayer viewer, PylonDebugView view) {
        PacketDistributor.sendToPlayer(viewer, new DebugPacket(view));
    }

    static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("2").playToClient(DebugPacket.DEBUG, DebugPacket.DEBUG_CODEC,
            (packet, context) -> PylonDebugOverlay.receive(packet.view()));
        PylonCrushData.register(event);
        event.registrar("2").playToServer(TYPE, CODEC, (packet, context) -> packet.request().handle(context.player()));
    }

    public static void send(PylonControlRequest request) { ClientPacketDistributor.sendToServer(new PylonControls(request)); }

    @Override public Type<PylonControls> type() { return TYPE; }
}
