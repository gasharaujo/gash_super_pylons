package net.gasharaujo.superpylons.compat;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import net.gasharaujo.superpylons.block.PylonBlockEntityBase;
import net.minecraft.network.chat.Component;

public final class PylonReadingGlasses {
    private PylonReadingGlasses() {}

    public static void register() {
        try {
            String prefix = "com.mowmaster.mowlib.reading.";
            Class<?> registry = Class.forName(prefix + "ReadingRegistry");
            Class<?> reader = Class.forName(prefix + "ReadingRegistry$BlockReader");
            var blockEntity = Class.forName(prefix + "ReadingContext").getMethod("blockEntity");
            var paper = Class.forName(prefix + "ReadingPaper").getMethod("of", List.class);
            Object provider = Proxy.newProxyInstance(reader.getClassLoader(), new Class<?>[] {reader},
                (proxy, method, args) -> switch (method.getName()) {
                    case "read" -> {
                        if (!(blockEntity.invoke(args[0]) instanceof PylonBlockEntityBase pylon)) yield null;
                        List<Component> lines = new ArrayList<>();
                        PylonTooltip.append(pylon, lines::add);
                        yield paper.invoke(null, lines);
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "Super Pylon reading provider";
                    default -> null;
                });
            registry.getMethod("addBlockReader", reader).invoke(null, provider);
            LogUtils.getLogger().info("Super Pylons registered the Bibliomania Reading Glasses provider");
        } catch (ReflectiveOperationException | LinkageError ex) {
            LogUtils.getLogger().warn("Could not register the Bibliomania Reading Glasses provider", ex);
        }
    }
}
