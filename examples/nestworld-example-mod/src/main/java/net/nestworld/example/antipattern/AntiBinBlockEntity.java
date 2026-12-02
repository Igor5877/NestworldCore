package net.nestworld.example.antipattern;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.items.ItemStackHandler;
import net.nestworld.example.ExampleMod;
import net.nestworld.example.WriteDetector;

/**
 * ANTIPATTERN — do not copy. The same bin, but the item transport is done by {@link StaticNetworkRegistry}, a static
 * "network manager" ticked from {@code ServerTickEvent} that writes into these block entities from the server thread
 * while their own tick may be running on a region thread. This is the shape of several big tech mods' network code;
 * on stock Forge it is fine (one thread), on NestWorld it races. The test counts the races with {@link WriteDetector}.
 */
public class AntiBinBlockEntity extends BlockEntity {
    final WriteDetector detector = new WriteDetector(true);
    final ItemStackHandler inventory = new ItemStackHandler(9) {
        @Override protected void onContentsChanged(int slot) { setChanged(); }
    };
    boolean push;
    long moved;

    public AntiBinBlockEntity(BlockPos pos, BlockState state) {
        super(ExampleMod.ANTI_BIN_BE.get(), pos, state);
    }

    public void setPush(boolean push) { this.push = push; setChanged(); }
    public ItemStackHandler inventory() { return inventory; }
    public long moved() { return moved; }

    public int count() {
        int n = 0;
        for (int i = 0; i < inventory.getSlots(); i++) n += inventory.getStackInSlot(i).getCount();
        return n;
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && !level.isClientSide) StaticNetworkRegistry.add(this);      // static shared state (wrong)
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        StaticNetworkRegistry.remove(this);
    }

    /** Own tick: housekeeping writes on whatever thread ticks this block entity. */
    public static void serverTick(Level level, BlockPos pos, BlockState state, AntiBinBlockEntity be) {
        boolean owned = be.detector.enter();
        try {
            for (int round = 0; round < 4; round++) {
                for (int i = 1; i < be.inventory.getSlots(); i++) {
                    ItemStack a = be.inventory.getStackInSlot(i - 1), b = be.inventory.getStackInSlot(i);
                    if (a.isEmpty() && !b.isEmpty()) {
                        be.inventory.setStackInSlot(i - 1, b);
                        be.inventory.setStackInSlot(i, ItemStack.EMPTY);
                    }
                }
            }
        } finally {
            be.detector.exit(owned);
        }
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
}
