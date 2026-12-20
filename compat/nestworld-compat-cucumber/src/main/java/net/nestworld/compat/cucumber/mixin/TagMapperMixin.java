package net.nestworld.compat.cucumber.mixin;

import com.blakebr0.cucumber.crafting.TagMapper;
import com.google.gson.JsonObject;
import java.io.File;
import net.minecraft.world.item.Item;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.nestworld.compat.cucumber.Coordinator;
import net.nestworld.compat.cucumber.gate.GateState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * TagMapper while the addon is ACTIVE: the publication handler and the lookup go to the coordinator; the original
 * file/map writers are never reached (their only callers are replaced) and are additionally blocked and counted.
 */
@Mixin(value = TagMapper.class, remap = false)
public abstract class TagMapperMixin {
    @Inject(method = "onTagsUpdated(Lnet/minecraftforge/event/TagsUpdatedEvent;)V", at = @At("HEAD"), cancellable = true)
    private void nw$onTagsUpdated(TagsUpdatedEvent event, CallbackInfo ci) {
        GateState.firstCall("onTagsUpdated");
        Coordinator.onTagsUpdated(event);
        ci.cancel();
    }

    @Inject(method = "reloadTagMappings()V", at = @At("HEAD"), cancellable = true)
    private static void nw$reloadTagMappings(CallbackInfo ci) {
        GateState.firstCall("reloadTagMappings");
        Coordinator.directReloadCalls.incrementAndGet();
        ci.cancel();
    }

    @Inject(method = "getItemForTag(Ljava/lang/String;)Lnet/minecraft/world/item/Item;", at = @At("HEAD"), cancellable = true)
    private static void nw$getItemForTag(String tagId, CallbackInfoReturnable<Item> cir) {
        cir.setReturnValue(Coordinator.itemForTag(tagId));
    }

    @Inject(method = "addTagToFile(Ljava/lang/String;Lcom/google/gson/JsonObject;Ljava/io/File;)Lnet/minecraft/world/item/Item;",
            at = @At("HEAD"), cancellable = true)
    private static void nw$addTagToFile3(String tagId, JsonObject json, File file, CallbackInfoReturnable<Item> cir) {
        Coordinator.bypassCalls.incrementAndGet();
        cir.setReturnValue(Coordinator.itemForTag(tagId));
    }

    @Inject(method = "addTagToFile(Ljava/lang/String;Lcom/google/gson/JsonObject;Ljava/io/File;Z)Lnet/minecraft/world/item/Item;",
            at = @At("HEAD"), cancellable = true)
    private static void nw$addTagToFile4(String tagId, JsonObject json, File file, boolean save, CallbackInfoReturnable<Item> cir) {
        Coordinator.bypassCalls.incrementAndGet();
        cir.setReturnValue(Coordinator.itemForTag(tagId));
    }

    @Inject(method = "saveToFile(Lcom/google/gson/JsonObject;Ljava/io/File;)V", at = @At("HEAD"), cancellable = true)
    private static void nw$saveToFile(JsonObject json, File file, CallbackInfo ci) {
        Coordinator.bypassCalls.incrementAndGet();
        ci.cancel();
    }

    @Inject(method = "generateNewConfig(Ljava/io/File;)V", at = @At("HEAD"), cancellable = true)
    private static void nw$generateNewConfig(File file, CallbackInfo ci) {
        Coordinator.bypassCalls.incrementAndGet();
        ci.cancel();
    }

}
