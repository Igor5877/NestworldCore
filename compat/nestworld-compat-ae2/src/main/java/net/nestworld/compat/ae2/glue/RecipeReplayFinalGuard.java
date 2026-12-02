package net.nestworld.compat.ae2.glue;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.*;

/** Metadata observer only: never injects methods, changes a target, loads Minecraft or calls Core actions. */
final class RecipeReplayFinalGuard implements IExtension {
    private static boolean installed;
    static void install(){
        if(installed)return;
        try {
            Object active=MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
            if(active instanceof IMixinTransformer transformer&&transformer.getExtensions() instanceof Extensions extensions){extensions.add(new RecipeReplayFinalGuard());installed=true;MolecularTokenContract.replayReason="extension registered";}
            else MolecularTokenContract.replayReason="final metadata observer unavailable; native fallback";
        }catch(RuntimeException|LinkageError failure){MolecularTokenContract.replayReason="metadata registration unavailable: "+failure.getClass().getSimpleName();}
    }
    public boolean checkActive(MixinEnvironment environment){return true;}
    public void preApply(ITargetClassContext context){}
    public void postApply(ITargetClassContext context){}
    public void export(MixinEnvironment environment,String name,boolean force,ClassNode node){
        try {
        if(node.name.equals("net/minecraft/world/item/crafting/RecipeManager"))MolecularTokenContract.replayGetter=RecipeGetterShape.validate(node);
        if(node.name.equals("com/atir/molecularmanipulator/blockentity/MolecularAutoCrafter")){
            MolecularTokenContract.replayIdentity=MolecularReplayShape.validate(node);
            MolecularTokenContract.replayReason=MolecularReplayShape.detail;
            String dump=net.nestworld.compat.ae2.glue.RigTools.property("molecularRecipeReplayShapeDump", null);
            if(dump!=null&&net.nestworld.compat.ae2.glue.RigTools.flag("molecularRecipeTokenFixtures"))try {
                var text=new StringBuilder(MolecularReplayShape.detail).append('\n');
                for(var method:node.methods)if(method.name.equals("decode")||method.name.contains("freshIdentity")||method.name.contains("bridge")||method.name.contains("lambda$decode"))text.append(method.name).append(method.desc).append('\n').append(MolecularReplayShape.render(method)).append('\n');
                java.nio.file.Files.writeString(java.nio.file.Path.of(dump),text);
            }catch(Exception failure){MolecularTokenContract.replayIdentity=false;MolecularTokenContract.replayReason="fixture metadata dump failed: "+failure.getClass().getSimpleName();}
        }
        }catch(RuntimeException|LinkageError unsupported){MolecularTokenContract.replayIdentity=false;MolecularTokenContract.replayGetter=false;MolecularTokenContract.replayReason="unsupported final metadata: "+unsupported.getClass().getSimpleName();}
    }
}
