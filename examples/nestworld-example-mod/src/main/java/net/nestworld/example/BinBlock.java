package net.nestworld.example;

import java.util.function.BiFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/** Block for both bin variants (right way and antipattern); the ticker decides which logic runs. */
public class BinBlock extends BaseEntityBlock {
    private final boolean anti;

    public BinBlock(Properties p, boolean anti) {
        super(p);
        this.anti = anti;
    }

    @Override public RenderShape getRenderShape(BlockState s) { return RenderShape.MODEL; }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return anti ? new net.nestworld.example.antipattern.AntiBinBlockEntity(pos, state) : new BinBlockEntity(pos, state);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide) return null;
        return anti
                ? createTickerHelper(type, ExampleMod.ANTI_BIN_BE.get(), net.nestworld.example.antipattern.AntiBinBlockEntity::serverTick)
                : createTickerHelper(type, ExampleMod.BIN_BE.get(), BinBlockEntity::serverTick);
    }
}
