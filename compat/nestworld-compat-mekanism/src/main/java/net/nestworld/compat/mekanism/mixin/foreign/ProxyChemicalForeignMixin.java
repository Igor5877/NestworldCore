package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;


/** MEK-FOREIGN-THREAD-001 path 2: capability access into a Mekanism tile or transmitter (any caller, any thread) under the guard. */
@SuppressWarnings({"rawtypes", "unchecked"})
@Mixin(value = mekanism.common.capabilities.proxy.ProxyChemicalHandler.class, remap = false)
public abstract class ProxyChemicalForeignMixin {
    @WrapMethod(method = "setChemicalInTank(ILmekanism/api/chemical/ChemicalStack;)V")
    private void nestworld$w6(int i, mekanism.api.chemical.ChemicalStack s, Operation<Void> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { original.call(i, s); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "insertChemical(ILmekanism/api/chemical/ChemicalStack;Lmekanism/api/Action;)Lmekanism/api/chemical/ChemicalStack;")
    private mekanism.api.chemical.ChemicalStack nestworld$w7(int i, mekanism.api.chemical.ChemicalStack s, mekanism.api.Action a, Operation<mekanism.api.chemical.ChemicalStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(i, s, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "extractChemical(IJLmekanism/api/Action;)Lmekanism/api/chemical/ChemicalStack;")
    private mekanism.api.chemical.ChemicalStack nestworld$w8(int i, long n, mekanism.api.Action a, Operation<mekanism.api.chemical.ChemicalStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(i, n, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "insertChemical(Lmekanism/api/chemical/ChemicalStack;Lmekanism/api/Action;)Lmekanism/api/chemical/ChemicalStack;")
    private mekanism.api.chemical.ChemicalStack nestworld$w9(mekanism.api.chemical.ChemicalStack s, mekanism.api.Action a, Operation<mekanism.api.chemical.ChemicalStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(s, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "extractChemical(JLmekanism/api/Action;)Lmekanism/api/chemical/ChemicalStack;")
    private mekanism.api.chemical.ChemicalStack nestworld$w10(long n, mekanism.api.Action a, Operation<mekanism.api.chemical.ChemicalStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(n, a); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "extractChemical(Lmekanism/api/chemical/ChemicalStack;Lmekanism/api/Action;)Lmekanism/api/chemical/ChemicalStack;")
    private mekanism.api.chemical.ChemicalStack nestworld$w11(mekanism.api.chemical.ChemicalStack s, mekanism.api.Action a, Operation<mekanism.api.chemical.ChemicalStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(s, a); } finally { ForeignGuard.exit(t); }
    }

}
