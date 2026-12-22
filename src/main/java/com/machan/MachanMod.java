package com.machan;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.projectile.windcharge.WindCharge;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public class MachanMod implements ModInitializer {
    static final Map<String, String> TRAPS = new LinkedHashMap<>();
    static {
        TRAPS.put("fiveone", "5x1 Trap");
        TRAPS.put("pizza", "Pizza Trap");
        TRAPS.put("floor", "Floor Drop (throw)");
        TRAPS.put("arrow", "Arrow Strike Cannon");
        TRAPS.put("orbital", "Orbital Strike Cannon");
        TRAPS.put("funnel", "Piston Funnel");
        TRAPS.put("crusher", "Piston Crusher");
        TRAPS.put("weblava", "Web + Lava");
        TRAPS.put("anvil", "Anvil Drop");
        TRAPS.put("sandtomb", "Sand Tomb");
    }

    private record Armed(ServerLevel level, BlockPos pos, UUID owner, String id, long readyAt) {}
    private record Thrown(ServerLevel level, WindCharge charge, long giveUpAt) {}
    private record Task(long when, Runnable run) {}

    private static final List<Armed> ARMED = new ArrayList<>();
    private static final List<Thrown> THROWN = new ArrayList<>();
    private static final List<Task> TASKS = new ArrayList<>();
    private static long now = 0;

    static void later(int ticks, Runnable r) {
        TASKS.add(new Task(now + ticks, r));
    }

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) -> dispatcher.register(
            Commands.literal("machan")
                .requires(s -> s.hasPermission(2))
                .then(Commands.argument("trapname", StringArgumentType.word())
                    .suggests((c, b) -> SharedSuggestionProvider.suggest(TRAPS.keySet(), b))
                    .executes(c -> {
                        ServerPlayer player = c.getSource().getPlayerOrException();
                        String id = StringArgumentType.getString(c, "trapname");
                        if (!TRAPS.containsKey(id)) {
                            c.getSource().sendFailure(Component.literal("Unknown trap. Options: " + String.join(", ", TRAPS.keySet())));
                            return 0;
                        }
                        ItemStack stack = makeItem(player.server, id);
                        if (!player.getInventory().add(stack)) player.drop(stack, false);
                        c.getSource().sendSuccess(() -> Component.literal("Got " + TRAPS.get(id)), false);
                        return 1;
                    }))));

        UseBlockCallback.EVENT.register((p, world, hand, hit) -> {
            if (world.isClientSide() || !(p instanceof ServerPlayer player) || player.isSpectator()) return InteractionResult.PASS;
            ItemStack stack = player.getItemInHand(hand);
            String id = trapId(player.server, stack);
            if (id == null || id.equals("floor")) return InteractionResult.PASS;

            ServerLevel level = player.serverLevel();
            BlockPos pos = hit.getBlockPos().relative(hit.getDirection());
            if (level.getBlockState(pos).canBeReplaced() && level.getBlockState(pos.below()).isSolid()) {
                level.setBlock(pos, Blocks.STONE_PRESSURE_PLATE.defaultBlockState(), 3);
                ARMED.add(new Armed(level, pos.immutable(), player.getUUID(), id, now + 20));
                if (!player.isCreative()) stack.shrink(1);
            }
            player.inventoryMenu.sendAllDataToRemote();
            return InteractionResult.SUCCESS;
        });

        UseItemCallback.EVENT.register((p, world, hand) -> {
            ItemStack stack = p.getItemInHand(hand);
            if (world.isClientSide() || !(p instanceof ServerPlayer player) || player.isSpectator()
                    || !"floor".equals(trapId(player.server, stack))) {
                return InteractionResultHolder.pass(stack);
            }
            ServerLevel level = player.serverLevel();
            WindCharge charge = new WindCharge(player, level, player.getX(), player.getEyeY(), player.getZ());
            charge.shootFromRotation(player, player.getXRot(), player.getYRot(), 0.0F, 1.5F, 0.0F);
            level.addFreshEntity(charge);
            THROWN.add(new Thrown(level, charge, now + 100));
            if (!player.isCreative()) stack.shrink(1);
            player.inventoryMenu.sendAllDataToRemote();
            return InteractionResultHolder.success(stack);
        });

        ServerTickEvents.END_SERVER_TICK.register(MachanMod::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
            ARMED.clear();
            THROWN.clear();
            TASKS.clear();
        });
    }

    private static void tick(MinecraftServer server) {
        now++;

        List<Task> due = TASKS.stream().filter(t -> t.when() <= now).toList();
        TASKS.removeAll(due);
        due.forEach(t -> t.run().run());

        for (Iterator<Armed> it = ARMED.iterator(); it.hasNext();) {
            Armed a = it.next();
            if (!a.level().isLoaded(a.pos())) continue;
            if (!a.level().getBlockState(a.pos()).is(Blocks.STONE_PRESSURE_PLATE)) {
                it.remove();
                continue;
            }
            ServerPlayer owner = server.getPlayerList().getPlayer(a.owner());
            if (owner == null || now < a.readyAt() || owner.serverLevel() != a.level()
                    || !owner.blockPosition().equals(a.pos())) continue;
            it.remove();
            a.level().removeBlock(a.pos(), false);
            Direction facing = owner.getDirection();
            Traps.fire(a.id(), a.level(), a.pos(), facing);
        }

        for (Iterator<Thrown> it = THROWN.iterator(); it.hasNext();) {
            Thrown t = it.next();
            if (t.charge().isRemoved()) {
                it.remove();
                Traps.floorDrop(t.level(), t.charge().blockPosition());
            } else if (now > t.giveUpAt()) {
                it.remove();
            }
        }
    }

    private static ItemStack makeItem(MinecraftServer server, String id) {
        Item base = id.equals("floor") ? Items.WIND_CHARGE : Items.STONE_PRESSURE_PLATE;
        ItemStack stack = new ItemStack(base, 16);
        CompoundTag tag = new CompoundTag();
        tag.putString("machan_trap", id);
        tag.putString("machan_key", key(server));
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(TRAPS.get(id)));
        return stack;
    }

    /** Null unless this stack was made by /machan in this world. */
    private static String trapId(MinecraftServer server, ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return null;
        CompoundTag tag = data.copyTag();
        if (!tag.contains("machan_trap") || !tag.getString("machan_key").equals(key(server))) return null;
        return tag.getString("machan_trap");
    }

    /** Secret per world, so a hand-typed /give can't fake a trap item. */
    private static String key(MinecraftServer server) {
        Path file = server.getWorldPath(LevelResource.ROOT).resolve("machan_key.txt");
        try {
            if (Files.exists(file)) return Files.readString(file);
            String key = UUID.randomUUID().toString();
            Files.writeString(file, key);
            return key;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
