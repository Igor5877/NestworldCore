package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.WriteDetector;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 WRITE-DETECTOR (flag writeDetector, rig only): mutators of mekanism.api.chemical.BasicChemicalTank. Low priority = applied first = innermost
 *  wrapper, so guard locks taken by the ChestGuard wrappers are already held when the write is classified. */
@Mixin(targets = "mekanism.api.chemical.BasicChemicalTank", priority = 100, remap = false)
public abstract class WriteDetectorMekChemMixin {

    @WrapMethod(method = "setStack(Lmekanism/api/chemical/ChemicalStack;)V")
    private void nw$wd0(mekanism.api.chemical.ChemicalStack a0, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { op.call(a0); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "setStackUnchecked(Lmekanism/api/chemical/ChemicalStack;)V")
    private void nw$wd1(mekanism.api.chemical.ChemicalStack a0, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { op.call(a0); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "insert(Lmekanism/api/chemical/ChemicalStack;Lmekanism/api/Action;Lmekanism/api/AutomationType;)Lmekanism/api/chemical/ChemicalStack;")
    private mekanism.api.chemical.ChemicalStack nw$wd2(mekanism.api.chemical.ChemicalStack a0, mekanism.api.Action a1, mekanism.api.AutomationType a2, Operation<mekanism.api.chemical.ChemicalStack> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1, a2); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "extract(JLmekanism/api/Action;Lmekanism/api/AutomationType;)Lmekanism/api/chemical/ChemicalStack;")
    private mekanism.api.chemical.ChemicalStack nw$wd3(long a0, mekanism.api.Action a1, mekanism.api.AutomationType a2, Operation<mekanism.api.chemical.ChemicalStack> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1, a2); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "setStackSize(JLmekanism/api/Action;)J")
    private long nw$wd4(long a0, mekanism.api.Action a1, Operation<Long> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "growStack(JLmekanism/api/Action;)J")
    private long nw$wd5(long a0, mekanism.api.Action a1, Operation<Long> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }
}
