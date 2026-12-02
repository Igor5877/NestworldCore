package net.nestworld.example;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;
import net.nestworld.modapi.diagnostics.NestWorldJournal;

/**
 * The RIGHT way. A bin holds 9 slots. A bin in "push" mode moves one item per tick through a cable line (up to
 * {@link #MAX_CABLE} cable blocks) into the first bin at the other end.
 *
 * <p>Why it is safe on a region-threaded server (docs/MOD_AUTHOR_GUIDE.md):
 * <ul>
 *   <li>All state lives in the block entity (no static maps, no shared network object);</li>
 *   <li>the cable line is re-discovered every tick from block states (no cached BlockEntity references across ticks);</li>
 *   <li>the target is reached at tick time through its capability, within a short radius (cable ≤ 8 blocks). NestWorld
 *       ticks block entities that are this close either on the same region thread or, near a region border, together
 *       on the main thread — so the source tick and the target's own tick never overlap;</li>
 *   <li>the move is "simulate insert, extract, insert": items are never created or lost even if the target is full.</li>
 * </ul>
 */
public class BinBlockEntity extends BlockEntity {
    public static final int MAX_CABLE = 8;
    public static final LongAdder MOVED = new LongAdder();      // diagnostic total (atomic), read by the report section

    private final WriteDetector detector = new WriteDetector(false);
    private final ItemStackHandler inventory = new ItemStackHandler(9) {
        @Override protected void onContentsChanged(int slot) { setChanged(); }
    };
    private final LazyOptional<IItemHandler> handler = LazyOptional.of(() -> new DetectedHandler(inventory, detector));
    private boolean push;
    private long moved;

    public BinBlockEntity(BlockPos pos, BlockState state) {
        super(ExampleMod.BIN_BE.get(), pos, state);
    }

    public void setPush(boolean push) { this.push = push; setChanged(); }
    public ItemStackHandler inventory() { return inventory; }
    public long moved() { return moved; }

    public int count() {
        int n = 0;
        for (int i = 0; i < inventory.getSlots(); i++) n += inventory.getStackInSlot(i).getCount();
        return n;
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, BinBlockEntity be) {
        boolean owned = be.detector.enter();
        try {
            be.compact();
            if (be.push) be.pushOne(level, pos);
        } finally {
            be.detector.exit(owned);
        }
    }

    /** Own-inventory housekeeping (a write every tick, so overlapping writers would be visible to the detector). */
    private void compact() {
        for (int i = 1; i < inventory.getSlots(); i++) {
            if (inventory.getStackInSlot(i - 1).isEmpty() && !inventory.getStackInSlot(i).isEmpty()) {
                inventory.setStackInSlot(i - 1, inventory.getStackInSlot(i));
                inventory.setStackInSlot(i, ItemStack.EMPTY);
            }
        }
    }

    private void pushOne(Level level, BlockPos pos) {
        BlockPos target = findTarget(level, pos);
        if (target == null) return;
        BlockEntity other = level.getBlockEntity(target);               // fresh lookup every tick
        if (other == null) return;
        IItemHandler dst = other.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        if (dst == null) return;
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            ItemStack one = inventory.extractItem(slot, 1, true);
            if (one.isEmpty()) continue;
            ItemStack rest = net.minecraftforge.items.ItemHandlerHelper.insertItem(dst, one, true);
            if (!rest.isEmpty()) return;                                // target full: move nothing
            ItemStack taken = inventory.extractItem(slot, 1, false);
            ItemStack left = net.minecraftforge.items.ItemHandlerHelper.insertItem(dst, taken, false);
            if (!left.isEmpty()) inventory.insertItem(slot, left, false); // never lose items
            moved++;
            MOVED.increment();
            if (NestWorldJournal.active()) {                             // build the event only when someone listens
                NestWorldJournal.event("nwexample", "BIN_MOVE")
                        .item(taken.getItem().builtInRegistryHolder().key().location().toString())
                        .requested(1).accepted(1 - left.getCount())
                        .level(level.dimension()).pos(pos).target(target.toShortString()).offer();
            }
            return;
        }
    }

    /** Walk the cable line from this bin (at most {@link #MAX_CABLE} cable blocks); the first other bin is the target. */
    private BlockPos findTarget(Level level, BlockPos start) {
        ArrayDeque<BlockPos> cables = new ArrayDeque<>();
        Set<BlockPos> seen = new HashSet<>();
        seen.add(start);
        cables.add(start);
        int visitedCables = 0;
        while (!cables.isEmpty() && visitedCables <= MAX_CABLE) {
            BlockPos from = cables.poll();
            for (Direction d : Direction.values()) {
                BlockPos p = from.relative(d);
                if (!seen.add(p) || !level.isLoaded(p)) continue;
                BlockState s = level.getBlockState(p);
                if (s.is(ExampleMod.BIN.get())) return p;
                if (s.is(ExampleMod.CABLE.get())) cables.add(p);
            }
            visitedCables++;
        }
        return null;
    }

    @Override
    public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction side) {
        return cap == ForgeCapabilities.ITEM_HANDLER ? handler.cast() : super.getCapability(cap, side);
    }

    @Override
    public void invalidateCaps() {
        super.invalidateCaps();
        handler.invalidate();
    }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        tag.put("inv", inventory.serializeNBT());
        tag.putBoolean("push", push);
        tag.putLong("moved", moved);
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        inventory.deserializeNBT(tag.getCompound("inv"));
        push = tag.getBoolean("push");
        moved = tag.getLong("moved");
    }

    /** Capability view used by OTHER block entities: every write goes through this bin's detector. */
    static final class DetectedHandler implements IItemHandler {
        private final ItemStackHandler inv;
        private final WriteDetector detector;

        DetectedHandler(ItemStackHandler inv, WriteDetector detector) {
            this.inv = inv;
            this.detector = detector;
        }

        @Override public int getSlots() { return inv.getSlots(); }
        @Override public ItemStack getStackInSlot(int slot) { return inv.getStackInSlot(slot); }
        @Override public int getSlotLimit(int slot) { return inv.getSlotLimit(slot); }
        @Override public boolean isItemValid(int slot, ItemStack stack) { return inv.isItemValid(slot, stack); }

        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (simulate) return inv.insertItem(slot, stack, true);
            boolean owned = detector.enter();
            try {
                return inv.insertItem(slot, stack, false);
            } finally {
                detector.exit(owned);
            }
        }

        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
            if (simulate) return inv.extractItem(slot, amount, true);
            boolean owned = detector.enter();
            try {
                return inv.extractItem(slot, amount, false);
            } finally {
                detector.exit(owned);
            }
        }
    }
}
