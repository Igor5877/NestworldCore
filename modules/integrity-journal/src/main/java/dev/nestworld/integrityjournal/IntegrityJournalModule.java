package dev.nestworld.integrityjournal;

import net.nestworld.module.ModuleContext;
import net.nestworld.module.ModuleDescriptor;
import net.nestworld.module.ModuleId;
import net.nestworld.module.ModuleVersion;
import net.nestworld.module.NestWorldModule;
import net.nestworld.module.ResourceHandle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Server module that keeps the last minutes of item, packet, chunk and log observations and adds
 * them to player reports. It adds nothing to gameplay and changes no game state.
 */
public final class IntegrityJournalModule implements NestWorldModule {
    private static final Logger LOGGER = LoggerFactory.getLogger(IntegrityJournalModule.class);
    private JournalBuffer buffer;
    private ResourceHandle subscription;

    @Override public ModuleDescriptor descriptor() {
        return new ModuleDescriptor(new ModuleId("integrity-journal"), new ModuleVersion("1.0.0"), "NestWorld Integrity Journal");
    }

    @Override public void onEnable(ModuleContext context) {
        buffer = new JournalBuffer(JournalBuffer.DEFAULT_CAPACITY);
        subscription = context.subscribeItemJournal(buffer::deliver, new ReportWriter(buffer)::export);
        if (subscription == null) {
            LOGGER.warn("Item journal capability unavailable; the integrity journal stays inactive");
            return;
        }
        LOGGER.info("NestWorld integrity journal enabled: last {} events kept in memory", JournalBuffer.DEFAULT_CAPACITY);
    }

    @Override public void onDisable() {
        subscription = null;
        if (buffer != null) buffer.clear();
        buffer = null;
    }
}
