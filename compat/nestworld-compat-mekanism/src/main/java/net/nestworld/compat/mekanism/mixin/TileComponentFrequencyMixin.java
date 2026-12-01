package net.nestworld.compat.mekanism.mixin;

import java.util.Map;
import mekanism.common.lib.frequency.Frequency;
import mekanism.common.lib.frequency.FrequencyType;
import mekanism.common.lib.frequency.TileComponentFrequency;
import mekanism.common.tile.base.TileEntityMekanism;
import net.nestworld.compat.mekanism.glue.FreqComponentView;
import net.nestworld.compat.mekanism.glue.FreqStats;
import net.nestworld.compat.mekanism.glue.FreqTileFlag;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** MEK-COST-001: marks the owning tile at the only mutation point of supportedFrequencies; verify-mode state view. */
@SuppressWarnings("rawtypes")
@Mixin(value = TileComponentFrequency.class, remap = false)
public abstract class TileComponentFrequencyMixin implements FreqComponentView {
    @Shadow @Final private TileEntityMekanism tile;
    @Shadow @Final private Map supportedFrequencies;
    @Shadow private boolean needsSave;
    @Shadow private boolean needsNotify;

    @Inject(method = "track(Lmekanism/common/lib/frequency/FrequencyType;ZZZ)V", at = @At("HEAD"))
    private void nestworld$onTrack(FrequencyType<?> type, boolean needsSync, boolean needsListCache, boolean notifyNeighbors, CallbackInfo ci) {
        if (!FreqStats.TEST_IGNORE_TRACK) ((FreqTileFlag) tile).nestworld$markFreqTracked();
    }

    @Override
    public boolean nestworld$frequenciesEmpty() {
        return supportedFrequencies.isEmpty();
    }

    @Override
    public String nestworld$observableState() {
        StringBuilder sb = new StringBuilder("notify=").append(needsNotify).append(" save=").append(needsSave).append(" n=")
                .append(supportedFrequencies.size());
        for (Object o : supportedFrequencies.entrySet()) {
            Map.Entry e = (Map.Entry) o;
            Frequency f = ((FrequencyDataAccessor) e.getValue()).nestworld$selected();
            sb.append(" [").append(((FrequencyType<?>) e.getKey()).getName()).append(' ');
            if (f == null) sb.append("null");
            else sb.append(System.identityHashCode(f)).append(" valid=").append(f.isValid()).append(" removed=").append(f.isRemoved());
            sb.append(']');
        }
        return sb.toString();
    }
}
