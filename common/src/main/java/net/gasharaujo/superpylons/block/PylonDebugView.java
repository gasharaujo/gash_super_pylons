package net.gasharaujo.superpylons.block;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.Vec3;

public record PylonDebugView(BlockPos pylon, List<Line> lines) {
    private static final int RED = 0xffff5050;
    private static final int GREEN = 0xff58fb73;
    private static final int BLUE = 0xff559aff;
    private static final int PURPLE = 0xffc055ff;
    private static final int GOLD = 0xffffda40;
    private static final int CYAN = 0xff55eaff;
    private static final int MAX_LINES = 512;

    public record Line(Vec3 from, Vec3 to, int color) {}

    public static PylonDebugView capture(PylonBlockEntityBase entity) {
        var lines = new ArrayList<Line>();
        BlockPos pos = entity.getBlockPos();
        BlockPos target = entity.workTarget();
        box(lines, target.getX() - 0.01, target.getY() - 0.01, target.getZ() - 0.01,
            target.getX() + 1.01, target.getY() + 1.01, target.getZ() + 1.01, RED, GREEN, BLUE);
        for (BlockPos auxiliary : entity.debugAuxiliaries()) {
            lines.add(new Line(Vec3.atCenterOf(pos), Vec3.atCenterOf(auxiliary), PURPLE));
        }
        var range = entity.getUpgradeDefinition(PylonUpgrade.Slot.RANGE);
        var specialty = entity.getSpecialty();
        if (entity.isHub()) {
            if (range != null) area(lines, pos, entity.hubRange(), false);
        } else if (specialty == PylonUpgrade.MAGNET) {
            area(lines, pos, entity.magnetRange(), true);
        } else if (entity.hasSuperUpgrade() && (specialty == PylonUpgrade.BREAK ||
            specialty == PylonUpgrade.FLUID_STORAGE)) {
            chunks(lines, pos, range == null ? 0 : range.tier());
        } else if (entity.getUpgrade(PylonUpgrade.Slot.CHUNK_LOADER) != null) {
            chunks(lines, pos, entity.chunkLoadingRange());
        } else if (range != null) {
            area(lines, pos, entity.range(), true);
        }
        return new PylonDebugView(pos, List.copyOf(lines));
    }

    private static void area(List<Line> lines, BlockPos pos, int radius, boolean volume) {
        double y = pos.getY() - (volume ? radius : 0);
        box(lines, pos.getX() - radius, y, pos.getZ() - radius, pos.getX() + radius + 1,
            pos.getY() + (volume ? radius : 0) + 1, pos.getZ() + radius + 1, GOLD, CYAN, GOLD);
    }

    private static void chunks(List<Line> lines, BlockPos pos, int radius) {
        int minX = ((pos.getX() >> 4) - radius) << 4;
        int minZ = ((pos.getZ() >> 4) - radius) << 4;
        int width = (radius * 2 + 1) * 16;
        int bottom = pos.getY() - 16;
        int top = pos.getY() + 16;
        box(lines, minX, bottom, minZ, minX + width, top, minZ + width, GOLD, CYAN, GOLD);
        for (int offset = 16; offset < width; offset += 16) {
            for (int side : new int[] {0, width}) {
                lines.add(new Line(new Vec3(minX + offset, bottom, minZ + side),
                    new Vec3(minX + offset, top, minZ + side), CYAN));
                lines.add(new Line(new Vec3(minX + side, bottom, minZ + offset),
                    new Vec3(minX + side, top, minZ + offset), CYAN));
            }
        }
    }

    private static void box(List<Line> lines, double x0, double y0, double z0, double x1, double y1, double z1,
                            int xColor, int yColor, int zColor) {
        for (double y : new double[] {y0, y1}) {
            for (double z : new double[] {z0, z1}) lines.add(new Line(new Vec3(x0, y, z), new Vec3(x1, y, z), xColor));
            for (double x : new double[] {x0, x1}) lines.add(new Line(new Vec3(x, y, z0), new Vec3(x, y, z1), zColor));
        }
        for (double x : new double[] {x0, x1}) {
            for (double z : new double[] {z0, z1}) lines.add(new Line(new Vec3(x, y0, z), new Vec3(x, y1, z), yColor));
        }
    }

    public void write(FriendlyByteBuf buffer) {
        buffer.writeBlockPos(pylon);
        buffer.writeVarInt(lines.size());
        for (Line line : lines) {
            writePoint(buffer, line.from);
            writePoint(buffer, line.to);
            buffer.writeInt(line.color);
        }
    }

    public static PylonDebugView read(FriendlyByteBuf buffer) {
        BlockPos pos = buffer.readBlockPos();
        int count = buffer.readVarInt();
        if (count < 0 || count > MAX_LINES) throw new IllegalArgumentException("Invalid pylon debug line count");
        ArrayList<Line> lines = new ArrayList<>(count);
        for (int i = 0; i < count; i++) lines.add(new Line(readPoint(buffer), readPoint(buffer), buffer.readInt()));
        return new PylonDebugView(pos, List.copyOf(lines));
    }

    private static void writePoint(FriendlyByteBuf buffer, Vec3 point) {
        buffer.writeDouble(point.x);
        buffer.writeDouble(point.y);
        buffer.writeDouble(point.z);
    }

    private static Vec3 readPoint(FriendlyByteBuf buffer) {
        return new Vec3(buffer.readDouble(), buffer.readDouble(), buffer.readDouble());
    }
}
