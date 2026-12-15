package net.gasharaujo.superpylons.client;

import net.gasharaujo.superpylons.SuperPylonsMod;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.minecraft.gizmos.Gizmos;

@EventBusSubscriber(modid = SuperPylonsMod.MOD_ID, value = Dist.CLIENT)
public final class PylonDebugRenderer {
    private PylonDebugRenderer() {}

    @SubscribeEvent
    public static void render(ClientTickEvent.Post event) {
        var lines = PylonDebugOverlay.lines();
        if (lines.isEmpty()) return;
        try (var collection = Minecraft.getInstance().collectPerTickGizmos()) {
            for (var line : lines) Gizmos.line(line.from(), line.to(), line.color(), 2.0F).setAlwaysOnTop();
        }
    }
}
