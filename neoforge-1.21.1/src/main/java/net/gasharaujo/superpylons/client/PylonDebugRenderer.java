package net.gasharaujo.superpylons.client;

import net.gasharaujo.superpylons.SuperPylonsMod;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.minecraft.client.renderer.RenderType;

@EventBusSubscriber(modid = SuperPylonsMod.MOD_ID, value = Dist.CLIENT)
public final class PylonDebugRenderer {
    private PylonDebugRenderer() {}

    @SubscribeEvent
    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        var lines = PylonDebugOverlay.lines();
        if (lines.isEmpty()) return;
        var camera = event.getCamera().getPosition();
        var pose = event.getPoseStack();
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        var renderType = RenderType.lines();
        var output = buffers.getBuffer(renderType);
        for (var line : lines) {
            var normal = line.to().subtract(line.from()).normalize();
            for (var point : new net.minecraft.world.phys.Vec3[] {line.from().subtract(camera), line.to().subtract(camera)}) {
                output.addVertex(pose.last().pose(), (float) point.x, (float) point.y, (float) point.z)
                    .setColor(line.color()).setNormal(pose.last(), (float) normal.x, (float) normal.y, (float) normal.z);
            }
        }
        buffers.endBatch(renderType);
    }
}
