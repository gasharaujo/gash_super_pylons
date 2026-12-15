package net.gasharaujo.superpylons.client;

import java.util.List;
import net.gasharaujo.superpylons.block.PylonDebugView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

public final class PylonDebugOverlay {
    private static ClientLevel level;
    private static PylonDebugView visible;

    private PylonDebugOverlay() {}

    public static void receive(PylonDebugView view) {
        var currentLevel = Minecraft.getInstance().level;
        if (level == currentLevel && visible != null && visible.pylon().equals(view.pylon())) {
            visible = null;
        } else {
            level = currentLevel;
            visible = view;
        }
    }

    public static List<PylonDebugView.Line> lines() {
        if (Minecraft.getInstance().level != level) {
            level = null;
            visible = null;
        }
        return visible == null ? List.of() : visible.lines();
    }
}
