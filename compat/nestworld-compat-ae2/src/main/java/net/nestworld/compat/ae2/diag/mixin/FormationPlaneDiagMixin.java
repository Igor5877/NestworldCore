package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.behaviors.PlacementStrategy;
import appeng.api.config.Actionable;
import appeng.api.config.Settings;
import appeng.api.config.YesNo;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;
import appeng.parts.AEBasePart;
import appeng.parts.automation.FormationPlanePart;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.nestworld.compat.ae2.glue.DiagJournal;
import net.nestworld.compat.ae2.glue.FormationPlaneDiag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * AE2-NETDIAG-001: outcome of every formation-plane placement attempt (FORMATION_ATTEMPT, rate-limited) and the last
 * outcome per plane for netdiag. Reads fields and the target block state of an already-loaded chunk only; never
 * creates the strategies, never cancels or changes the placement.
 */
@Mixin(value = FormationPlanePart.class, remap = false)
public abstract class FormationPlaneDiagMixin implements FormationPlaneDiag {
    @Shadow private PlacementStrategy placementStrategies;

    @Unique private boolean nw$pending, nw$blockedBefore, nw$replaceableBefore, nw$placeBlock = true;
    @Unique private AEKey nw$what;
    @Unique private long nw$amount;
    @Unique private Actionable nw$mode;
    @Unique private volatile String nw$lastResult, nw$lastReason;
    @Unique private volatile long nw$lastResultTick;
    @Unique private volatile int nw$notPlaced;
    @Unique private long nw$lastEmitTick = Long.MIN_VALUE;
    @Unique private String nw$lastEmitKey;
    @Unique private int nw$repeats;

    @Unique
    private ItemPlacementStrategyDiagAccessor nw$itemStrategy() {
        PlacementStrategy ps = placementStrategies;
        if (!(ps instanceof PlacementStrategyFacadeDiagAccessor f)) return null;
        Object s = f.nw$diagStrategies().get(AEKeyType.items());
        return s instanceof ItemPlacementStrategyDiagAccessor a ? a : null;
    }

    @Unique
    private static BlockState nw$stateIfLoaded(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) return null;
        LevelChunk ch = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return ch == null ? null : ch.getBlockState(pos);
    }

    @Inject(method = "placeInWorld", at = @At("HEAD"))
    private void nw$diagHead(AEKey what, long amount, Actionable mode, CallbackInfoReturnable<Long> cir) {
        try {
            if (nw$pending) nw$record("EXCEPTION", "previous placeInWorld did not return", 0, null, null);   // threw last time
            nw$pending = true;
            nw$what = what;
            nw$amount = amount;
            nw$mode = mode;
            nw$placeBlock = ((AEBasePart) (Object) this) instanceof FormationPlanePart fp
                    && fp.getConfigManager().getSetting(Settings.PLACE_BLOCK) == YesNo.YES;
            ItemPlacementStrategyDiagAccessor s = nw$itemStrategy();
            nw$blockedBefore = s != null && s.nw$diagBlocked();
            BlockState st = s == null ? null : nw$stateIfLoaded(s.nw$diagLevel(), s.nw$diagPos());
            nw$replaceableBefore = st != null && st.canBeReplaced();
        } catch (Throwable ignored) {
            // observation only
        }
    }

    @Inject(method = "placeInWorld", at = @At("RETURN"))
    private void nw$diagReturn(AEKey what, long amount, Actionable mode, CallbackInfoReturnable<Long> cir) {
        nw$pending = false;
        try {
            long placed = cir.getReturnValueJ();
            String result, reason;
            if (placed > 0) {
                result = nw$placeBlock ? "PLACED" : "DROPPED_AS_ITEM";
                reason = "ok";
            } else if (!(what instanceof AEItemKey)) {
                result = "REJECTED";
                reason = "not_an_item_key";
            } else if (nw$blockedBefore) {
                result = "REJECTED";
                reason = "strategy_blocked_flag(set when the target was not replaceable; cleared only by a neighbour update)";
            } else if (!nw$replaceableBefore) {
                result = "NO_SPACE";
                reason = "target_not_replaceable_or_unloaded";
            } else if (!nw$placeBlock) {
                result = "NO_SPACE";
                reason = "entity_limit_around_target";
            } else {
                result = "REJECTED";
                reason = "useOn_consumed_nothing";
            }
            if (mode != Actionable.MODULATE) {
                if (placed > 0) return;                     // a successful simulation is not an outcome
                reason = result + ":" + reason;
                result = "SIMULATE_ONLY";
            }
            nw$record(result, reason, placed, what, mode);
        } catch (Throwable ignored) {
            // observation only
        }
    }

    @Unique
    private void nw$record(String result, String reason, long placed, AEKey what, Actionable mode) {
        AEBasePart self = (AEBasePart) (Object) this;
        ItemPlacementStrategyDiagAccessor s = nw$itemStrategy();
        ServerLevel level = s == null ? null : s.nw$diagLevel();
        long tick = level == null || level.getServer() == null ? 0 : level.getServer().getTickCount();
        if (!"SIMULATE_ONLY".equals(result)) {
            if (placed > 0) net.nestworld.compat.ae2.glue.DiagWindows.formationPlaced.add(1);
            else net.nestworld.compat.ae2.glue.DiagWindows.formationRejected.add(1);
            nw$lastResult = result;
            nw$lastReason = reason;
            nw$lastResultTick = tick;
            nw$notPlaced = placed > 0 ? 0 : nw$notPlaced + 1;
        }
        if (!DiagJournal.active()) return;
        String item = what == null ? (nw$what == null ? null : String.valueOf(nw$what.getId())) : String.valueOf(what.getId());
        String key = item + "|" + result;
        if (key.equals(nw$lastEmitKey) && tick - nw$lastEmitTick < 20) {
            nw$repeats++;
            return;
        }
        int repeats = nw$repeats;
        nw$repeats = 0;
        nw$lastEmitKey = key;
        nw$lastEmitTick = tick;
        BlockPos target = s == null ? null : s.nw$diagPos();
        BlockState st = s == null ? null : nw$stateIfLoaded(level, target);
        DiagJournal.formationAttempt(self, what != null ? what : nw$what, item, nw$amount, placed, result, reason, level, target,
                st, repeats, nw$blockedBefore);
    }


    @Override public String nw$diagLastResult() { return nw$lastResult; }
    @Override public String nw$diagLastReason() { return nw$lastReason; }
    @Override public long nw$diagLastResultTick() { return nw$lastResultTick; }
    @Override public int nw$diagNotPlaced() { return nw$notPlaced; }
    @Override public boolean nw$diagPlaceBlock() { return nw$placeBlock; }

    @Override
    public Boolean nw$diagBlocked() {
        ItemPlacementStrategyDiagAccessor s = nw$itemStrategy();
        return s == null ? null : s.nw$diagBlocked();
    }
}
