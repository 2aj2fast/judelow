package com.machan;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.PistonType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/** All coordinates: "floor" is the ground block level, one below the pressure plate. */
final class Traps {
    // Change these to make the pits nastier. 10 deep hurts but a full-health player survives.
    static final int DEPTH = 10;
    static final boolean LAVA_AT_BOTTOM = false;

    static void fire(String id, ServerLevel w, BlockPos plate, Direction facing) {
        Direction back = facing.getOpposite();
        Direction side = facing.getClockWise();
        BlockPos floor = plate.below();
        switch (id) {
            case "fiveone" -> fiveOne(w, floor, back, side);
            case "pizza" -> pizza(w, floor.relative(back, 4));
            case "funnel" -> funnel(w, floor.relative(back, 3), back, side);
            case "crusher" -> crusher(w, floor.relative(back, 2), back, side);
            case "weblava" -> webLava(w, plate.relative(back, 2));
            case "anvil" -> anvil(w, plate.relative(back, 2));
            case "sandtomb" -> sandTomb(w, plate.relative(back, 3));
            case "arrow" -> arrowCannon(w, plate.relative(back, 4), back);
            case "orbital" -> orbital(w, plate.relative(back, 10), back);
            default -> {}
        }
    }

    // ---------- helpers ----------

    /** Never replaces bedrock, chests or other containers. */
    private static boolean safe(ServerLevel w, BlockPos p) {
        BlockState s = w.getBlockState(p);
        return !w.isOutsideBuildHeight(p) && !s.hasBlockEntity() && s.getDestroySpeed(w, p) >= 0;
    }

    private static void set(ServerLevel w, BlockPos p, BlockState s) {
        if (safe(w, p)) w.setBlock(p, s, 3);
    }

    /** Placement without block updates, so half-built contraptions don't go off early. */
    private static void quiet(ServerLevel w, BlockPos p, BlockState s) {
        if (safe(w, p)) w.setBlock(p, s, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
    }

    private static void air(ServerLevel w, BlockPos p) {
        set(w, p, Blocks.AIR.defaultBlockState());
    }

    private static void sound(ServerLevel w, BlockPos p, SoundEvent s) {
        w.playSound(null, p, s, SoundSource.BLOCKS, 1.0F, 1.0F);
    }

    private static void dig(ServerLevel w, BlockPos floorCell) {
        for (int d = 1; d <= DEPTH; d++) air(w, floorCell.below(d));
        if (LAVA_AT_BOTTOM) set(w, floorCell.below(DEPTH), Blocks.LAVA.defaultBlockState());
    }

    private static BlockState disguise(ServerLevel w, BlockPos p) {
        BlockState s = w.getBlockState(p);
        if (s.isAir() || !s.getFluidState().isEmpty() || s.hasBlockEntity()) return Blocks.GRASS_BLOCK.defaultBlockState();
        if (s.getBlock() instanceof FallingBlock) return Blocks.SANDSTONE.defaultBlockState();
        if (s.is(Blocks.OBSIDIAN)) return Blocks.STONE.defaultBlockState();
        return s;
    }

    /** Normal piston: unpowered, then a redstone block under it makes it push. */
    private static void pistonPush(ServerLevel w, BlockPos base, Direction dir) {
        quiet(w, base, Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, dir));
        set(w, base.below(), Blocks.REDSTONE_BLOCK.defaultBlockState());
    }

    // ---------- 1. 5x1: sticky pistons yank a floor strip sideways ----------

    private static void fiveOne(ServerLevel w, BlockPos floor, Direction back, Direction side) {
        for (int i = 1; i <= 5; i++) {
            BlockPos cell = floor.relative(back, i);
            BlockState cover = disguise(w, cell);
            dig(w, cell);
            BlockPos power = cell.relative(side, 3);
            quiet(w, power, Blocks.REDSTONE_BLOCK.defaultBlockState());
            quiet(w, cell.relative(side, 2), Blocks.STICKY_PISTON.defaultBlockState()
                    .setValue(PistonBaseBlock.FACING, side.getOpposite())
                    .setValue(PistonBaseBlock.EXTENDED, true));
            quiet(w, cell.relative(side, 1), Blocks.PISTON_HEAD.defaultBlockState()
                    .setValue(PistonHeadBlock.FACING, side.getOpposite())
                    .setValue(PistonHeadBlock.TYPE, PistonType.STICKY));
            quiet(w, cell, cover);
            later(3, () -> air(w, power)); // cutting power retracts the piston
        }
    }

    // ---------- 2. Pizza: round floor opens slice by slice ----------

    private static void pizza(ServerLevel w, BlockPos c) {
        for (int x = -3; x <= 3; x++) for (int z = -3; z <= 3; z++) {
            if (x * x + z * z > 10) continue;
            BlockPos cell = c.offset(x, 0, z);
            dig(w, cell);
            int slice = (x >= 0 ? 0 : 1) + (z >= 0 ? 0 : 2);
            later(2 + slice, () -> {
                air(w, cell);
                sound(w, cell, SoundEvents.PISTON_CONTRACT);
            });
        }
    }

    // ---------- 3. Floor drop: 9x9, rings open from where the wind charge lands ----------

    static void floorDrop(ServerLevel w, BlockPos hit) {
        BlockPos p = hit;
        for (int i = 0; i < 20 && !w.getBlockState(p).isSolid(); i++) p = p.below();
        BlockPos c = p;
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
            BlockPos cell = c.offset(x, 0, z);
            dig(w, cell);
            later(1 + Math.max(Math.abs(x), Math.abs(z)), () -> {
                air(w, cell);
                air(w, cell.above()); // grass, flowers, snow
                sound(w, cell, SoundEvents.PISTON_CONTRACT);
            });
        }
    }

    // ---------- 6. Funnel: two piston stages squeeze 3x3 into 1x1, then the shaft opens ----------

    private static void funnel(ServerLevel w, BlockPos c, Direction back, Direction side) {
        for (int a = -1; a <= 1; a++) for (int s = -1; s <= 1; s++) {
            air(w, c.above(1).relative(back, a).relative(side, s));
        }
        // stage 1: left and right rows push toward the middle line
        for (int a = -1; a <= 1; a++) {
            pistonPush(w, c.above().relative(back, a).relative(side, 2), side.getOpposite());
            pistonPush(w, c.above().relative(back, a).relative(side, -2), side);
        }
        // stage 2: front and back push toward the centre
        later(4, () -> {
            pistonPush(w, c.above().relative(back, 2), back.getOpposite());
            pistonPush(w, c.above().relative(back, -2), back);
        });
        later(8, () -> {
            dig(w, c);
            air(w, c);
            sound(w, c, SoundEvents.PISTON_CONTRACT);
        });
    }

    // ---------- 7. Crusher: pistons shove blocks into head height ----------

    private static void crusher(ServerLevel w, BlockPos floor, Direction back, Direction side) {
        for (int i = -1; i <= 1; i++) {
            BlockPos head = floor.above(2).relative(back, i);
            air(w, head);
            quiet(w, head.relative(side, 1), Blocks.STONE.defaultBlockState());
            later(2, () -> pistonPush(w, head.relative(side, 2), side.getOpposite()));
        }
    }

    // ---------- 8. Web + lava (UHC classic) ----------

    private static void webLava(ServerLevel w, BlockPos c) {
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) set(w, c.offset(x, 0, z), Blocks.COBWEB.defaultBlockState());
        later(5, () -> set(w, c.above(3), Blocks.LAVA.defaultBlockState()));
        later(200, () -> {
            if (w.getBlockState(c.above(3)).is(Blocks.LAVA)) air(w, c.above(3));
        });
    }

    // ---------- 9. Anvil drop ----------

    private static void anvil(ServerLevel w, BlockPos c) {
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
            for (int y = 2; y <= 14; y++) air(w, c.offset(x, y, z));
            FallingBlockEntity a = FallingBlockEntity.fall(w, c.offset(x, 14, z), Blocks.ANVIL.defaultBlockState());
            a.setHurtsEntities(2.0F, 40);
        }
    }

    // ---------- 10. Sand tomb: glass box, sand poured in ----------

    private static void sandTomb(ServerLevel w, BlockPos c) {
        for (int y = 0; y < 8; y++) for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
            boolean wall = Math.abs(x) == 2 || Math.abs(z) == 2;
            if (wall && y < 4) set(w, c.offset(x, y, z), Blocks.GLASS.defaultBlockState());
            else if (!wall && y >= 2) air(w, c.offset(x, y, z));
        }
        later(3, () -> {
            for (int y = 4; y < 8; y++) for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++)
                set(w, c.offset(x, y, z), Blocks.SAND.defaultBlockState());
        });
    }

    // ---------- 4 + 5. Cannons, built 100 blocks behind you ----------

    private static BlockPos site(ServerLevel w, BlockPos target, Direction back) {
        BlockPos far = target.relative(back, 100);
        w.getChunk(far.getX() >> 4, far.getZ() >> 4); // load it before reading the height
        int y = w.getHeight(Heightmap.Types.MOTION_BLOCKING, far.getX(), far.getZ());
        return new BlockPos(far.getX(), Math.max(y, target.getY()) + 2, far.getZ());
    }

    private static void arrowCannon(ServerLevel w, BlockPos target, Direction back) {
        BlockPos base = site(w, target, back);
        Direction aim = back.getOpposite();
        Direction side = aim.getClockWise();
        for (int s = -3; s <= 3; s++) {
            for (int d = 0; d < 3; d++) set(w, base.relative(side, s).relative(back, d), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            for (int y = 1; y <= 3; y++) set(w, base.relative(side, s).above(y),
                    Blocks.DISPENSER.defaultBlockState().setValue(DispenserBlock.FACING, aim));
        }

        // Arrow physics is: move, then speed *= 0.99, then speed.y -= 0.05.
        // Solving that for a flight of T ticks gives a launch speed that lands on the target.
        final int T = 60;
        final double S = (1 - Math.pow(0.99, T)) / 0.01;
        Vec3 from = Vec3.atCenterOf(base.above(4).relative(aim, 1));
        Vec3 to = Vec3.atCenterOf(target);
        Vec3 d = to.subtract(from);
        Vec3 launch = new Vec3(d.x / S, (d.y + 5 * (T - S)) / S, d.z / S);

        // clear the flight path
        Vec3 pos = from, vel = launch;
        for (int t = 0; t < T; t++) {
            for (int step = 0; step < 4; step++) {
                BlockPos at = BlockPos.containing(pos.add(vel.scale(step / 4.0)));
                for (BlockPos b : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1))) {
                    if (b.getY() > target.getY() && !w.getBlockState(b).is(Blocks.DISPENSER)) air(w, b.immutable());
                }
            }
            pos = pos.add(vel);
            vel = vel.scale(0.99).add(0, -0.05, 0);
        }

        for (int volley = 0; volley < 6; volley++) {
            later(5 + volley * 4, () -> {
                sound(w, base, SoundEvents.DISPENSER_LAUNCH);
                for (int i = 0; i < 20; i++) {
                    Arrow arrow = new Arrow(w, from.x, from.y, from.z, new ItemStack(Items.ARROW), null);
                    arrow.setDeltaMovement(launch.add(
                            w.random.nextGaussian() * 0.025, w.random.nextGaussian() * 0.015, w.random.nextGaussian() * 0.025));
                    arrow.setBaseDamage(3.0);
                    arrow.pickup = AbstractArrow.Pickup.DISALLOWED;
                    w.addFreshEntity(arrow);
                }
            });
        }
    }

    private static void orbital(ServerLevel w, BlockPos target, Direction back) {
        BlockPos base = site(w, target, back);
        for (int y = 0; y < 16; y++) set(w, base.above(y), Blocks.OBSIDIAN.defaultBlockState());
        for (int x = -3; x <= 3; x++) for (int z = -3; z <= 3; z++) {
            if (Math.abs(x) == 3 || Math.abs(z) == 3) set(w, base.offset(x, 0, z), Blocks.IRON_BLOCK.defaultBlockState());
        }
        set(w, base.above(16), Blocks.SEA_LANTERN.defaultBlockState());
        sound(w, target, SoundEvents.BEACON_ACTIVATE);
        for (int y = 2; y < 42; y++) for (int x = -7; x <= 7; x++) for (int z = -7; z <= 7; z++) air(w, target.offset(x, y, z));

        later(20, () -> {
            tnt(w, target, 0, 0);
            for (int i = 0; i < 8; i++) tnt(w, target, 3, i * Math.PI / 4);
            for (int i = 0; i < 16; i++) tnt(w, target, 6, i * Math.PI / 8);
        });
    }

    private static void tnt(ServerLevel w, BlockPos target, double radius, double angle) {
        PrimedTnt t = new PrimedTnt(w, target.getX() + 0.5 + Math.cos(angle) * radius,
                target.getY() + 40, target.getZ() + 0.5 + Math.sin(angle) * radius, null);
        t.setDeltaMovement(Vec3.ZERO);
        t.setFuse(53); // about the time it takes to fall 40 blocks
        w.addFreshEntity(t);
    }

    private static void later(int ticks, Runnable r) {
        MachanMod.later(ticks, r);
    }
}
