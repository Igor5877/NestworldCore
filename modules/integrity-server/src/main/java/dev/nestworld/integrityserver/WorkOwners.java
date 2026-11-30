package dev.nestworld.integrityserver;

import net.minecraftforge.fml.ModList;

import java.util.HashMap;
import java.util.Map;

public final class WorkOwners {
    private WorkOwners() {}

    public static Map<String, String> modules() {
        var names = new HashMap<String, String>();
        ModList.get().getMods().forEach(mod -> names.merge(mod.getOwningFile().getFile().getSecureJar().name(),
                mod.getModId(), (existing, next) -> existing + " / " + next));
        return names;
    }
}
