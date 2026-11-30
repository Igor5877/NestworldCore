package net.nestworld.diagnostics.journal;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

/**
 * Stage-B entry points called from patched Minecraft classes and region code. Each method costs a
 * single volatile read when no item journal is subscribed, never throws, never blocks and never
 * changes the game: it only copies values into the journal queue.
 *
 * <pre>
 * clickStart/clickOutcome/clickEnd  ServerGamePacketListenerImpl.handleContainerClick, on the
 *                                   thread that runs the click; SLOT rows observed by that same
 *                                   thread inside the call carry the transaction id
 * blockEntityChanged               BlockEntity.setChanged(Level, BlockPos, BlockState): records which
 *                                   thread changed a container, only at positions with a recent
 *                                   SLOT row, once per thread per tick
 * itemTransferSent/Applied          BoundaryEntityTransfer, ENTITY_TRANSFER of ItemEntity only
 * </pre>
 * See docs/contracts/ItemJournal.md.
 */
public final class JournalHooks {
    private JournalHooks() {}

    public static String clickStart(ServerPlayer player, int containerId, int stateId, int slot, int button,
                                    String clickType, boolean staleState) {
        JournalObservers observers = JournalObservers.active;
        if (observers == null) return null;
        try {
            return observers.clickStart(player, containerId, stateId, slot, button, clickType, staleState);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /** REJECTED_CONTAINER, SPECTATOR, INVALID_MENU or INVALID_SLOT; ignored outside a hooked click. */
    public static void clickOutcome(String outcome) {
        if (JournalObservers.active != null) JournalObservers.clickOutcome(outcome);
    }

    public static void clickEnd(String id) {
        JournalObservers observers = JournalObservers.active;
        if (observers == null || id == null) return;
        try {
            observers.clickEnd(id);
        } catch (RuntimeException | LinkageError ignored) {
            // observation only
        }
    }

    public static void blockEntityChanged(Level level, BlockPos pos) {
        JournalObservers observers = JournalObservers.active;
        if (observers == null || level == null || level.isClientSide) return;
        try {
            observers.blockEntityChanged(level, pos);
        } catch (RuntimeException | LinkageError ignored) {
            // observation only
        }
    }

    public static void itemTransferSent(Entity entity, long auditId, Object from, Object to) {
        JournalObservers observers = JournalObservers.active;
        if (observers == null) return;
        try {
            observers.transferSent(entity, auditId, String.valueOf(from), String.valueOf(to));
        } catch (RuntimeException | LinkageError ignored) {
            // observation only
        }
    }

    public static void itemTransferApplied(long auditId, Object region) {
        JournalObservers observers = JournalObservers.active;
        if (observers == null) return;
        try {
            observers.transferApplied(auditId, String.valueOf(region));
        } catch (RuntimeException | LinkageError ignored) {
            // observation only
        }
    }
}
