package net.nestworld.compat.cucumber.testkit.mixin;

import net.nestworld.compat.cucumber.testkit.WriterTrace;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * PASSIVE observer of Cucumber's ORIGINAL file writers (never changes behaviour). With the addon ACTIVE the original
 * writers have no remaining caller, so these fire only on a bypass (the addon also counts bypasses itself).
 */
@Pseudo
@Mixin(targets = "com.blakebr0.cucumber.crafting.TagMapper", remap = false, priority = 2000)
public abstract class TagMapperTraceMixin {
    @Inject(method = "saveToFile(Lcom/google/gson/JsonObject;Ljava/io/File;)V", at = @At("HEAD"))
    private static void nwprobe$saveHead(CallbackInfo ci) { WriterTrace.enter("saveToFile"); }

    @Inject(method = "saveToFile(Lcom/google/gson/JsonObject;Ljava/io/File;)V", at = @At("RETURN"))
    private static void nwprobe$saveReturn(CallbackInfo ci) { WriterTrace.exit("saveToFile"); }

    /**
     * FORCED-ORDER switch for the "примусове відтворення" runs only (-Dnwcuprobe.writeDelayMs=N, default 0 = off):
     * sleeps after Cucumber's FileWriter has opened (and truncated) the file and before Gson writes — widens the window
     * in which a second writer can open the same file. Absent the property this is a no-op.
     */
    @Inject(method = "saveToFile(Lcom/google/gson/JsonObject;Ljava/io/File;)V",
            at = @At(value = "INVOKE", target = "Lcom/google/gson/Gson;toJson(Lcom/google/gson/JsonElement;Ljava/lang/Appendable;)V"))
    private static void nwprobe$afterOpen(CallbackInfo ci) { WriterTrace.forcedDelay(); }

    @Inject(method = "generateNewConfig(Ljava/io/File;)V", at = @At("HEAD"))
    private static void nwprobe$genHead(CallbackInfo ci) { WriterTrace.enter("generateNewConfig"); }

    @Inject(method = "generateNewConfig(Ljava/io/File;)V", at = @At("RETURN"))
    private static void nwprobe$genReturn(CallbackInfo ci) { WriterTrace.exit("generateNewConfig"); }

    @Inject(method = "reloadTagMappings()V", at = @At("HEAD"))
    private static void nwprobe$reloadHead(CallbackInfo ci) { WriterTrace.event("reloadTagMappings"); }

    @Inject(method = "addTagToFile(Ljava/lang/String;Lcom/google/gson/JsonObject;Ljava/io/File;Z)Lnet/minecraft/world/item/Item;", at = @At("HEAD"))
    private static void nwprobe$addTagHead(String tagId, com.google.gson.JsonObject json, java.io.File file, boolean save,
                                           org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<?> cir) {
        WriterTrace.addTag(tagId, save);
    }
}
