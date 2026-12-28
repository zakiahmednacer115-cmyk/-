package com.aiagent;

import com.google.gson.*;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.*;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;

/** Preview, execution, undo and inventory. Runs on the server thread only. */
public class Builder {
    private record Change(BlockPos pos, BlockState before, BlockState after) {}

    private static LinkedHashMap<BlockPos, BlockState> pending;
    private static final Set<BlockPos> pendingReplace = new HashSet<>();
    private static final Deque<Change> queue = new ArrayDeque<>();
    private static List<Change> current;
    private static final Deque<List<Change>> history = new ArrayDeque<>();
    private static final Set<BlockPos> mine = new HashSet<>(); // blocks the agent placed
    private static ServerPlayer owner;
    private static ServerLevel level;
    private static AgentEntity agent;
    private static int ticks;
    static final Deque<String> log = new ArrayDeque<>();

    static void say(ServerPlayer p, String text) {
        p.sendSystemMessage(Component.literal("§b[AI]§r " + text));
        log.add(text);
        while (log.size() > 30) log.removeFirst();
    }

    static String status() {
        if (Brain.busy) return "يفكر";
        if (!queue.isEmpty()) return "يبني، بقي " + queue.size();
        if (pending != null) return "المعاينة جاهزة: " + pending.size() + " بلوكة";
        return "جاهز";
    }

    static void reset() {
        pending = null; queue.clear(); current = null; history.clear(); mine.clear(); agent = null; owner = null;
        Brain.busy = false;
    }

    static void planJson(ServerPlayer p, BlockPos origin, JsonObject plan) {
        if (plan.has("say")) say(p, plan.get("say").getAsString());
        if (!plan.has("ops") || plan.getAsJsonArray("ops").isEmpty()) return;
        var map = new LinkedHashMap<BlockPos, BlockState>();
        var replace = new HashSet<BlockPos>();
        var lookup = p.serverLevel().holderLookup(Registries.BLOCK);
        long volume = 0;
        try {
            for (JsonElement el : plan.getAsJsonArray("ops")) {
                JsonObject op = el.getAsJsonObject();
                JsonArray a = op.getAsJsonArray("from"), b = op.getAsJsonArray("to");
                int[] lo = new int[3], hi = new int[3];
                for (int i = 0; i < 3; i++) {
                    lo[i] = Math.min(a.get(i).getAsInt(), b.get(i).getAsInt());
                    hi[i] = Math.max(a.get(i).getAsInt(), b.get(i).getAsInt());
                    if (Math.abs(lo[i]) > 64 || Math.abs(hi[i]) > 64) throw new IllegalArgumentException("الأمر أبعد من 64 بلوكة");
                }
                volume += (long) (hi[0] - lo[0] + 1) * (hi[1] - lo[1] + 1) * (hi[2] - lo[2] + 1);
                if (volume > 100_000) throw new IllegalArgumentException("الأمر كبير جدا");
                BlockState state = BlockStateParser.parseForBlock(lookup, op.get("block").getAsString(), false).blockState();
                boolean rep = op.has("replace") && op.get("replace").getAsBoolean();
                for (BlockPos pos : BlockPos.betweenClosed(origin.offset(lo[0], lo[1], lo[2]), origin.offset(hi[0], hi[1], hi[2]))) {
                    BlockPos key = pos.immutable();
                    map.put(key, state);
                    if (rep) replace.add(key); else replace.remove(key);
                }
            }
            preview(p, map, replace);
        } catch (Exception ex) {
            say(p, "خطة غير صالحة: " + ex.getMessage());
        }
    }

    /** Vanilla structure block file (.nbt), placed in front of the player. */
    static void planNbt(ServerPlayer p, CompoundTag tag) {
        var lookup = p.serverLevel().holderLookup(Registries.BLOCK);
        ListTag size = tag.getList("size", Tag.TAG_INT), palette = tag.getList("palette", Tag.TAG_COMPOUND);
        ListTag blocks = tag.getList("blocks", Tag.TAG_COMPOUND);
        if (blocks.isEmpty() || palette.isEmpty()) { say(p, "ملف nbt فارغ أو غير مدعوم"); return; }
        BlockPos o = p.blockPosition();
        o = switch (p.getDirection()) {
            case NORTH -> o.offset(0, 0, -size.getInt(2) - 2);
            case WEST -> o.offset(-size.getInt(0) - 2, 0, 0);
            case EAST -> o.offset(3, 0, 0);
            default -> o.offset(0, 0, 3);
        };
        var map = new LinkedHashMap<BlockPos, BlockState>();
        for (int i = 0; i < blocks.size(); i++) {
            CompoundTag b = blocks.getCompound(i);
            ListTag at = b.getList("pos", Tag.TAG_INT);
            BlockState s = NbtUtils.readBlockState(lookup, palette.getCompound(b.getInt("state")));
            if (!s.isAir()) map.put(o.offset(at.getInt(0), at.getInt(1), at.getInt(2)), s);
        }
        preview(p, map, Set.of());
    }

    private static void preview(ServerPlayer p, LinkedHashMap<BlockPos, BlockState> map, Set<BlockPos> replace) {
        if (!queue.isEmpty()) { say(p, "انتظر حتى ينتهي البناء"); return; }
        ServerLevel l = p.serverLevel();
        map.entrySet().removeIf(e -> {
            BlockPos pos = e.getKey();
            BlockState now = l.getBlockState(pos), want = e.getValue();
            if (now == want || !l.isInWorldBounds(pos)) return true;
            if (now.hasBlockEntity() || now.getDestroySpeed(l, pos) < 0) return true; // chests, bedrock
            if (want.getBlock() instanceof GameMasterBlock) return true;            // command blocks
            return !(now.canBeReplaced() || replace.contains(pos) || mine.contains(pos));
        });
        if (map.isEmpty()) { say(p, "لا يوجد شيء لتغييره"); return; }
        if (map.size() > Config.MAX_BLOCKS.get()) {
            say(p, "الأمر يحتاج " + map.size() + " بلوكة والحد " + Config.MAX_BLOCKS.get()); return;
        }
        pending = map;
        pendingReplace.clear(); pendingReplace.addAll(replace);
        owner = p; level = l;
        say(p, "معاينة " + map.size() + " بلوكة. اكتب @AI ok للبدء أو @AI cancel للإلغاء");
    }

    static void approve(ServerPlayer p) {
        if (pending == null || p.serverLevel() != level) { say(p, "لا توجد معاينة هنا"); return; }
        owner = p;
        if (!p.isCreative()) reportMissing(p);
        current = new ArrayList<>();
        // bottom to top so that supported blocks do not fall
        pending.entrySet().stream().sorted(Comparator.comparingInt(e -> e.getKey().getY()))
            .forEach(e -> queue.add(new Change(e.getKey(), null, e.getValue())));
        history.push(current);
        while (history.size() > 10) history.removeLast();
        pending = null;
        agent(p).working = true;
    }

    static void cancel(ServerPlayer p) {
        pending = null;
        queue.clear();
        if (agent != null) agent.working = false;
        say(p, "تم الإلغاء");
    }

    static void undo(ServerPlayer p) {
        cancel(p);
        if (history.isEmpty()) { say(p, "لا يوجد شيء للتراجع عنه"); return; }
        List<Change> list = history.pop();
        for (int i = list.size() - 1; i >= 0; i--) {
            Change c = list.get(i);
            if (level.getBlockState(c.pos).getBlock() != c.after.getBlock()) continue; // changed by you since
            level.setBlock(c.pos, c.before, 2 | 16);
            mine.remove(c.pos);
            Item item = c.after.getBlock().asItem();
            if (!p.isCreative() && item != Items.AIR) p.getInventory().placeItemBackInInventory(new ItemStack(item));
        }
        say(p, "رجع المكان كما كان");
    }

    static void follow(ServerPlayer p, boolean value) {
        AgentEntity a = agent(p);
        a.following = value;
        if (!value) a.getNavigation().stop();
        say(p, value ? "أنا وراءك" : "أنتظرك هنا");
    }

    private static AgentEntity agent(ServerPlayer p) {
        if (agent == null || !agent.isAlive() || agent.level() != p.level()) {
            var found = p.serverLevel().getEntitiesOfClass(AgentEntity.class, p.getBoundingBox().inflate(64));
            if (!found.isEmpty()) agent = found.get(0);
            else {
                agent = AIAgentMod.AGENT.get().create(p.serverLevel());
                agent.moveTo(p.getX() + 1, p.getY(), p.getZ() + 1, 0, 0);
                p.serverLevel().addFreshEntity(agent);
            }
        }
        return agent;
    }

    /** Player inventory first, then containers within 8 blocks. */
    private static List<Container> sources(ServerPlayer p) {
        List<Container> list = new ArrayList<>();
        list.add(p.getInventory());
        for (BlockPos pos : BlockPos.betweenClosed(p.blockPosition().offset(-8, -3, -8), p.blockPosition().offset(8, 3, 8)))
            if (p.serverLevel().getBlockEntity(pos) instanceof Container c) list.add(c);
        return list;
    }

    private static void reportMissing(ServerPlayer p) {
        Map<Item, Integer> need = new HashMap<>();
        for (BlockState s : pending.values())
            if (s.getBlock().asItem() != Items.AIR) need.merge(s.getBlock().asItem(), 1, Integer::sum);
        for (Container c : sources(p))
            for (int i = 0; i < c.getContainerSize(); i++) {
                ItemStack stack = c.getItem(i);
                need.computeIfPresent(stack.getItem(), (k, v) -> v - stack.getCount());
            }
        need.forEach((item, n) -> {
            if (n > 0) say(p, "ينقصك " + n + " × " + item.getDescription().getString());
        });
    }

    private static boolean take(ServerPlayer p, BlockState s) {
        if (p.isCreative() || s.isAir()) return true;
        Item item = s.getBlock().asItem();
        if (item == Items.AIR) return false;
        for (Container c : sources(p))
            for (int i = 0; i < c.getContainerSize(); i++)
                if (c.getItem(i).is(item)) {
                    c.removeItem(i, 1);
                    c.setChanged();
                    return true;
                }
        return false;
    }

    static void tick() {
        ticks++;
        if (owner == null || owner.hasDisconnected()) return;
        if (pending != null && ticks % 10 == 0) {
            pending.keySet().stream().limit(600).forEach(b -> level.sendParticles(owner, ParticleTypes.END_ROD,
                true, b.getX() + 0.5, b.getY() + 0.5, b.getZ() + 0.5, 1, 0, 0, 0, 0));
        }
        if (queue.isEmpty() || ticks % Config.TICKS.get() != 0) return;
        if (owner.serverLevel() != level) return;
        Change c = queue.poll();
        AgentEntity a = agent(owner);
        a.working = true;
        if (a.distanceToSqr(c.pos.getCenter()) > 64) a.teleportTo(c.pos.getX() + 0.5, c.pos.getY(), c.pos.getZ() + 2.5);
        else a.getNavigation().moveTo(c.pos.getX(), c.pos.getY(), c.pos.getZ(), 1);
        a.getLookControl().setLookAt(c.pos.getCenter());

        BlockState before = level.getBlockState(c.pos);
        boolean stillAllowed = !before.hasBlockEntity()
            && (before.canBeReplaced() || pendingReplace.contains(c.pos) || mine.contains(c.pos));
        if (stillAllowed && take(owner, c.after)) {
            a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(c.after.getBlock()));
            a.swing(InteractionHand.MAIN_HAND);
            level.setBlock(c.pos, c.after, 2 | 16);
            current.add(new Change(c.pos, before, c.after));
            if (c.after.isAir()) mine.remove(c.pos); else mine.add(c.pos);
        }
        if (queue.isEmpty()) {
            a.working = false;
            a.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            say(owner, "انتهيت: " + current.size() + " بلوكة. للتراجع: @AI undo");
        }
    }
}
