package net.nestworld.diagnostics.journal;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundPickItemPacket;
import net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerListener;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.CommandEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.player.PlayerContainerEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.ChunkDataEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.registries.ForgeRegistries;
import net.nestworld.module.ItemJournalEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import static net.nestworld.module.ItemJournalEvent.NONE;

/**
 * Read-only observers that feed {@link JournalTap}. Every hook copies Java values and returns;
 * none of them changes game state, cancels an event or waits for anything.
 *
 * <pre>
 * Observers:
 *   PACKET   inbound inventory packets, from a Netty handler placed before "packet_handler"
 *            (network thread; the packet object is only read, then passed on unchanged)
 *   SLOT     ContainerListener on the player's inventory menu and on every opened menu; it runs
 *            where the menu compares its slots, so {@code thread} is the OBSERVING thread
 *   DROP / PICKUP / CRAFT  Forge item events
 *   MENU_OPEN / MENU_CLOSE  PlayerContainerEvent.Open / Close: menu type, containerId, menu class, handling
 *            thread, dim and, when the player right-clicked a block in the same or previous tick, that block
 *            (pos, block id, block entity class, face) in {@code detail}
 *   CHUNK    load / unload / save, only for chunks where a SLOT change was seen in the last minute
 *   LOG      WARN and ERROR log lines; COMMAND executed commands, private-message arguments removed
 *   HEARTBEAT every 20 server ticks
 * Does NOT:
 *   - remove listeners from live menus (that could race a region thread iterating them); a listener
 *     becomes inert when the tap closes and disappears with its menu
 *   - read or store raw NBT; a truncated SHA-256 of the tag text is kept, computed only for changed slots
 * Failure:
 *   Any exception inside an observer is swallowed and counted; game code is never interrupted.
 * </pre>
 */
final class JournalObservers implements AutoCloseable {
    private static final String HANDLER = "nestworld_item_journal";
    private static final int TEXT = 500;
    private static final long INTERESTING_TICKS = 1200;
    private static final Set<String> PRIVATE_COMMANDS = Set.of("msg", "tell", "w", "whisper", "me", "teammsg", "tm",
            "r", "reply", "login", "l", "register", "reg", "changepassword", "changepass", "mail", "pm", "m");

    private final MinecraftServer server;
    private final JournalTap tap;
    private final Map<String, Long> interestingChunks = new ConcurrentHashMap<>();
    /** The tap of each player's currently open menu, for cursor checks from the player tick. */
    private final Map<UUID, SlotTap> currentTaps = new ConcurrentHashMap<>();
    private final Map<UUID, SlotTap> inventoryTaps = new ConcurrentHashMap<>();
    private final Map<Object, Object> registered = new ConcurrentHashMap<>();
    private final JournalAppender appender = new JournalAppender();
    private volatile boolean live = true;

    private JournalObservers(MinecraftServer server, JournalTap tap) {
        this.server = server;
        this.tap = tap;
    }

    static JournalObservers start(MinecraftServer server, JournalTap tap) {
        JournalObservers observers = new JournalObservers(server, tap);
        observers.listen(PlayerEvent.PlayerLoggedInEvent.class, e -> {
            if (e.getEntity() instanceof ServerPlayer player) observers.attachPlayer(player);
        });
        observers.listen(PlayerContainerEvent.Close.class, e -> {
            if (e.getEntity() instanceof ServerPlayer player) {
                observers.menuRow("MENU_CLOSE", player, e.getContainer());
                SlotTap inventory = observers.inventoryTaps.get(player.getUUID());
                if (inventory != null) observers.currentTaps.put(player.getUUID(), inventory);
                else observers.currentTaps.remove(player.getUUID());
            }
        });
        observers.listen(PlayerEvent.PlayerLoggedOutEvent.class, e -> {
            observers.currentTaps.remove(e.getEntity().getUUID());
            observers.inventoryTaps.remove(e.getEntity().getUUID());
            observers.lastClicks.remove(e.getEntity().getUUID());
            observers.openMenus.remove(e.getEntity().getUUID());
        });
        observers.listen(PlayerInteractEvent.RightClickBlock.class, e -> {
            if (e.getEntity() instanceof ServerPlayer player) observers.rightClick(player, e.getLevel(), e.getPos(), e.getFace());
        });
        observers.listen(PlayerContainerEvent.Open.class, e -> {
            if (e.getEntity() instanceof ServerPlayer player) {
                observers.menuRow("MENU_OPEN", player, e.getContainer());
                observers.attachMenu(player, e.getContainer());
            }
        });
        observers.listen(TickEvent.PlayerTickEvent.class, e -> {
            if (e.phase == TickEvent.Phase.END && e.player instanceof ServerPlayer player) {
                SlotTap current = observers.currentTaps.get(player.getUUID());
                if (current != null && current.menu == player.containerMenu) current.checkCarried();
            }
        });
        observers.listen(ItemTossEvent.class, e -> {
            if (e.getPlayer() instanceof ServerPlayer player) {
                var entity = e.getEntity();
                observers.item("DROP", player, entity.level(), entity.blockPosition(), "world", NONE, entity.getItem(), 0, entity.getItem().getCount());
            }
        });
        observers.listen(PlayerEvent.ItemPickupEvent.class, e -> {
            if (e.getEntity() instanceof ServerPlayer player) {
                var entity = e.getOriginalEntity();
                observers.item("PICKUP", player, entity.level(), entity.blockPosition(), "world", NONE, e.getStack(), e.getStack().getCount(), 0);
            }
        });
        observers.listen(PlayerEvent.ItemCraftedEvent.class, e -> {
            if (e.getEntity() instanceof ServerPlayer player) {
                observers.item("CRAFT", player, null, null, "crafting", NONE, e.getCrafting(), 0, e.getCrafting().getCount());
            }
        });
        observers.listen(ChunkEvent.Load.class, e -> observers.chunk(e.getLevel(), e.getChunk().getPos(), "LOADED"));
        observers.listen(ChunkEvent.Unload.class, e -> observers.chunk(e.getLevel(), e.getChunk().getPos(), "UNLOADING"));
        observers.listen(ChunkDataEvent.Save.class, e -> observers.chunk(e.getLevel(), e.getChunk().getPos(), "SAVING"));
        observers.listen(CommandEvent.class, observers::command);
        observers.listen(TickEvent.ServerTickEvent.class, e -> {
            if (e.phase == TickEvent.Phase.END && e.getServer() == server && server.getTickCount() % 20 == 0) {
                observers.heartbeat();
            }
        });
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            observers.attachPlayer(player);
            if (player.containerMenu != player.inventoryMenu) observers.attachMenu(player, player.containerMenu);
        }
        active = observers;
        observers.appender.start();
        ((org.apache.logging.log4j.core.Logger) LogManager.getRootLogger()).addAppender(observers.appender);
        return observers;
    }

    private <E extends net.minecraftforge.eventbus.api.Event> void listen(Class<E> type, Consumer<E> handler) {
        Consumer<E> guarded = event -> {
            if (!live) return;
            try {
                handler.accept(event);
            } catch (RuntimeException | LinkageError ignored) {
                // Observation must never change what the game does.
            }
        };
        MinecraftForge.EVENT_BUS.addListener(net.minecraftforge.eventbus.api.EventPriority.LOWEST, true, type, guarded);
        registered.put(guarded, type);
    }

    // ---- players -------------------------------------------------------------------------------

    private void attachPlayer(ServerPlayer player) {
        attachMenu(player, player.inventoryMenu);
        if (player.connection == null) return;
        Channel channel = player.connection.connection.channel();
        if (channel == null) return;
        UUID id = player.getUUID();
        channel.eventLoop().execute(() -> {
            var pipeline = channel.pipeline();
            if (pipeline.get(HANDLER) != null) pipeline.remove(HANDLER);
            if (pipeline.get("packet_handler") != null) pipeline.addBefore("packet_handler", HANDLER, new PacketTap(id));
        });
    }

    private void attachMenu(ServerPlayer player, AbstractContainerMenu menu) {
        if (menu == null) return;
        SlotTap tap = new SlotTap(player.getUUID(), menu);
        menu.addSlotListener(tap);
        if (menu == player.inventoryMenu) inventoryTaps.put(player.getUUID(), tap);
        if (menu == player.containerMenu) currentTaps.put(player.getUUID(), tap);
    }

    /** Network thread. Reads packet getters, then passes the packet on in every case. */
    private final class PacketTap extends ChannelInboundHandlerAdapter {
        private final UUID player;

        PacketTap(UUID player) { this.player = player; }

        @Override public void channelRead(ChannelHandlerContext ctx, Object message) {
            try {
                if (live) record(message);
            } catch (RuntimeException | LinkageError ignored) {
                // never affect packet handling
            } finally {
                ctx.fireChannelRead(message);
            }
        }

        private void record(Object message) {
            if (message instanceof ServerboundContainerClickPacket p) {
                packet("CONTAINER_CLICK", p.getContainerId(), p.getStateId(), p.getSlotNum(), p.getButtonNum(), p.getClickType().name(), null);
            } else if (message instanceof ServerboundContainerClosePacket p) {
                packet("CONTAINER_CLOSE", p.getContainerId(), NONE, NONE, NONE, null, null);
            } else if (message instanceof ServerboundPlaceRecipePacket p) {
                packet("PLACE_RECIPE", p.getContainerId(), NONE, NONE, NONE, null, null);
            } else if (message instanceof ServerboundSetCreativeModeSlotPacket p) {
                packet("CREATIVE_SLOT", NONE, NONE, p.getSlotNum(), NONE, null, p.getItem());
            } else if (message instanceof ServerboundPickItemPacket p) {
                packet("PICK_ITEM", NONE, NONE, p.getSlot(), NONE, null, null);
            } else if (message instanceof ServerboundSetCarriedItemPacket p) {
                packet("SELECT_ITEM", NONE, NONE, p.getSlot(), NONE, null, null);
            }
        }

        private void packet(String type, int containerId, int stateId, int slot, int button, String click, ItemStack stack) {
            tap.offer(new ItemJournalEvent("PACKET", player, server.getTickCount(), thread(), null,
                    NONE, NONE, NONE, NONE, NONE, null, null, slot, stack == null ? null : itemId(stack),
                    NONE, stack == null ? NONE : stack.getCount(), null, type, containerId, stateId, button, click,
                    null, null, null, null, null, null, null, null));
        }
    }

    /** Runs where the menu compares its slots. Inert after close; never removes itself from a menu. */
    private final class SlotTap implements ContainerListener {
        private final UUID player;
        final AbstractContainerMenu menu;
        private final String[] items;
        private final int[] counts;
        private final String menuName;
        private String carriedItem;
        private int carriedCount;

        SlotTap(UUID player, AbstractContainerMenu menu) {
            this.player = player;
            this.menu = menu;
            ItemStack carried = menu.getCarried();
            carriedItem = carried.isEmpty() ? null : itemId(carried);
            carriedCount = carried.getCount();
            int size = menu.slots.size();
            items = new String[size];
            counts = new int[size];
            for (int i = 0; i < size; i++) {
                ItemStack stack = menu.slots.get(i).getItem();
                items[i] = stack.isEmpty() ? null : itemId(stack);
                counts[i] = stack.getCount();
            }
            String name;
            try {
                var key = ForgeRegistries.MENU_TYPES.getKey(menu.getType());
                name = key == null ? menu.getClass().getSimpleName() : key.toString();
            } catch (UnsupportedOperationException playerInventory) {
                name = "player";
            }
            menuName = name;
        }

        @Override public void slotChanged(AbstractContainerMenu menu, int index, ItemStack stack) {
            if (!live || index < 0) return;
            try {
                synchronized (this) {
                    if (index >= items.length) return;
                    String oldItem = items[index];
                    int oldCount = counts[index];
                    String newItem = stack.isEmpty() ? null : itemId(stack);
                    if (oldItem != null && !oldItem.equals(newItem)) {
                        // The slot changed item type: the old stack left before the new one arrived.
                        emit(menu, index, oldItem, oldCount, 0, null);
                    }
                    if (newItem != null) emit(menu, index, newItem, newItem.equals(oldItem) ? oldCount : 0, stack.getCount(), stack);
                    items[index] = newItem;
                    counts[index] = stack.getCount();
                    checkCarriedLocked();
                }
            } catch (RuntimeException | LinkageError ignored) {
                // observation only
            }
        }

        /** Called from the player's tick: the cursor stack can change without any slot changing. */
        void checkCarried() {
            if (!live) return;
            try {
                synchronized (this) { checkCarriedLocked(); }
            } catch (RuntimeException | LinkageError ignored) {
                // observation only
            }
        }

        /** The item on the cursor is not a slot; record it as container "cursor", slot -1. */
        private void checkCarriedLocked() {
            ItemStack carried = menu.getCarried();
            String item = carried.isEmpty() ? null : itemId(carried);
            int count = carried.getCount();
            if (java.util.Objects.equals(item, carriedItem) && (item == null || count == carriedCount)) return;
            if (carriedItem != null && !carriedItem.equals(item)) {
                offerItem("SLOT", player, null, null, "cursor", -1, carriedItem, carriedCount, 0, null);
            }
            if (item != null) {
                offerItem("SLOT", player, null, null, "cursor", -1, item, item.equals(carriedItem) ? carriedCount : 0, count, nbtHash(carried));
            }
            carriedItem = item;
            carriedCount = item == null ? 0 : count;
        }

        private void emit(AbstractContainerMenu menu, int index, String item, int before, int after, ItemStack stack) {
            Container container = menu.slots.get(index).container;
            String containerName = menuName;
            Level level = null;
            BlockPos pos = null;
            if (container instanceof BlockEntity be && be.getLevel() != null) {
                level = be.getLevel();
                pos = be.getBlockPos();
                var key = ForgeRegistries.BLOCK_ENTITY_TYPES.getKey(be.getType());
                if (key != null) containerName = key.toString();
            } else if (container instanceof Inventory) {
                containerName = "player";
            }
            int slot = menu.slots.get(index).getContainerSlot();
            offerItem("SLOT", player, level, pos, containerName, slot, item, before, after, stack == null ? null : nbtHash(stack));
        }

        @Override public void dataChanged(AbstractContainerMenu menu, int index, int value) {}
    }

    private void item(String kind, ServerPlayer player, Level level, BlockPos pos, String container, int slot,
                      ItemStack stack, int before, int after) {
        if (stack == null || stack.isEmpty()) return;
        offerItem(kind, player.getUUID(), level, pos, container, slot, itemId(stack), before, after, nbtHash(stack));
    }

    private void offerItem(String kind, UUID player, Level level, BlockPos pos, String container, int slot,
                           String item, int before, int after, String nbt) {
        String dim = level == null ? null : level.dimension().location().toString();
        int x = NONE, y = NONE, z = NONE, cx = NONE, cz = NONE;
        if (pos != null) {
            x = pos.getX(); y = pos.getY(); z = pos.getZ();
            cx = pos.getX() >> 4; cz = pos.getZ() >> 4;
            if (dim != null) {
                interestingChunks.put(dim + "|" + cx + "|" + cz, (long) server.getTickCount());
                interestingBlocks.put(pos.asLong(), new Seen(dim, server.getTickCount()));
            }
        }
        ClickTx click = CLICK.get();
        String txId = click != null && click.player.equals(player) ? click.id : null;
        tap.offer(new ItemJournalEvent(kind, player, server.getTickCount(), thread(), dim, x, y, z, cx, cz, null,
                container, slot, item, before, after, nbt, null, NONE, NONE, NONE, null, null, null, null, null, txId, null, null, null));
    }

    // ---- stage B hooks (called through JournalHooks from patched Minecraft and region code) -------

    /** The hooked click running on this thread; set and cleared by the same handler call. */
    private static final ThreadLocal<ClickTx> CLICK = new ThreadLocal<>();
    static volatile JournalObservers active;
    private static final java.util.concurrent.atomic.AtomicLong TX_COUNTER = new java.util.concurrent.atomic.AtomicLong();

    static final class ClickTx {
        final String id;
        final UUID player;
        String outcome = "COMMITTED";
        ClickTx(String id, UUID player) { this.id = id; this.player = player; }
    }

    /** Block positions with a recent SLOT row; MUTATE rows are recorded only there. */
    private record Seen(String dim, long tick) {}
    private final Map<Long, Seen> interestingBlocks = new ConcurrentHashMap<>();
    /** pos -> "tick|thread" of the last MUTATE row, so one thread is recorded once per tick. */
    private final Map<Long, String> lastMutation = new ConcurrentHashMap<>();
    /** Mailbox audit ids of item-entity transfers awaiting delivery. */
    private final Map<Long, String[]> pendingTransfers = new ConcurrentHashMap<>();

    String clickStart(ServerPlayer player, int containerId, int stateId, int slot, int button, String clickType, boolean staleState) {
        String id = "c" + TX_COUNTER.incrementAndGet();
        ClickTx click = new ClickTx(id, player.getUUID());
        if (staleState) click.outcome = "RESYNC";
        CLICK.set(click);
        tap.offer(new ItemJournalEvent("TX_START", player.getUUID(), server.getTickCount(), thread(), null,
                NONE, NONE, NONE, NONE, NONE, null, null, slot, null, NONE, NONE, null,
                "CONTAINER_CLICK", containerId, stateId, button, clickType, null, null, null, null, id, null, null, null));
        return id;
    }

    static void clickOutcome(String outcome) {
        ClickTx click = CLICK.get();
        if (click != null) click.outcome = outcome;
    }

    void clickEnd(String id) {
        ClickTx click = CLICK.get();
        CLICK.remove();
        if (click == null || !click.id.equals(id)) return;
        String outcome = click.outcome;
        if (outcome.equals("RESYNC")) {
            tap.offer(new ItemJournalEvent("RESYNC", click.player, server.getTickCount(), thread(), null,
                    NONE, NONE, NONE, NONE, NONE, null, null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null,
                    null, null, null, null, id, "stale_state_id", null, null));
        }
        boolean commit = outcome.equals("COMMITTED") || outcome.equals("RESYNC");
        tap.offer(new ItemJournalEvent(commit ? "TX_COMMIT" : "TX_ROLLBACK", click.player, server.getTickCount(), thread(), null,
                NONE, NONE, NONE, NONE, NONE, null, null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null,
                null, null, null, null, id, commit ? null : outcome.toLowerCase(Locale.ROOT), null, null));
    }

    /** Hot path: one map lookup when the position had no recent SLOT row. */
    void blockEntityChanged(Level level, BlockPos pos) {
        Seen seen = interestingBlocks.get(pos.asLong());
        if (seen == null) return;
        long now = server.getTickCount();
        if (now - seen.tick > INTERESTING_TICKS) {
            interestingBlocks.remove(pos.asLong(), seen);
            return;
        }
        String dim = level.dimension().location().toString();
        if (!dim.equals(seen.dim)) return;
        String thread = thread();
        String mark = now + "|" + thread;
        if (mark.equals(lastMutation.put(pos.asLong(), mark))) return;
        ClickTx click = CLICK.get();
        tap.offer(new ItemJournalEvent("MUTATE", null, now, thread, dim, pos.getX(), pos.getY(), pos.getZ(),
                pos.getX() >> 4, pos.getZ() >> 4, null, null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null,
                null, null, null, null, click == null ? null : click.id, null, null, null));
    }

    void transferSent(net.minecraft.world.entity.Entity entity, long auditId, String from, String to) {
        if (!(entity instanceof net.minecraft.world.entity.item.ItemEntity item) || pendingTransfers.size() > 4096) return;
        String dim = entity.level().dimension().location().toString();
        BlockPos pos = entity.blockPosition();
        String id = "m" + auditId;
        pendingTransfers.put(auditId, new String[]{id, dim});
        tap.offer(new ItemJournalEvent("MAILBOX_SEND", null, server.getTickCount(), thread(), dim, pos.getX(), pos.getY(), pos.getZ(),
                pos.getX() >> 4, pos.getZ() >> 4, null, "item_entity", NONE, itemId(item.getItem()), NONE, item.getItem().getCount(), null,
                null, NONE, NONE, NONE, null, null, null, null, clean(from + " -> " + to), id, null, null, null));
    }

    void transferApplied(long auditId, String region) {
        String[] pending = pendingTransfers.remove(auditId);
        if (pending == null) return;
        tap.offer(new ItemJournalEvent("MAILBOX_RECEIVE", null, server.getTickCount(), thread(), pending[1], NONE, NONE, NONE,
                NONE, NONE, null, "item_entity", NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null, null, null, null,
                clean(region), pending[0], null, null, null));
    }

    // ---- menus ---------------------------------------------------------------------------------

    /** The block a player last right-clicked: copied values only. */
    private record BlockClick(long tick, String dim, BlockPos pos, String block, String blockEntity, String face) {}
    /** The block attached to a player's open menu, so MENU_CLOSE can carry it too. */
    private record OpenMenu(int containerId, BlockClick block) {}
    private final Map<UUID, BlockClick> lastClicks = new ConcurrentHashMap<>();
    private final Map<UUID, OpenMenu> openMenus = new ConcurrentHashMap<>();

    /**
     * Runs on the thread handling the click. Reads the block state and the EXISTING block entity
     * (Forge getExistingBlockEntity: a map lookup, never creates or promotes one); stores copies.
     */
    private void rightClick(ServerPlayer player, Level level, BlockPos pos, net.minecraft.core.Direction face) {
        if (level == null || pos == null) return;
        BlockPos at = pos.immutable();
        String block = null;
        String blockEntity = null;
        if (level.hasChunkAt(at)) {
            var key = ForgeRegistries.BLOCKS.getKey(level.getBlockState(at).getBlock());
            block = key == null ? null : key.toString();
            BlockEntity be = level.getExistingBlockEntity(at);
            blockEntity = be == null ? null : be.getClass().getSimpleName();
        }
        lastClicks.put(player.getUUID(), new BlockClick(server.getTickCount(), level.dimension().location().toString(), at,
                block, blockEntity, face == null ? null : face.getSerializedName()));
    }

    private void menuRow(String kind, ServerPlayer player, AbstractContainerMenu menu) {
        if (menu == null) return;
        UUID id = player.getUUID();
        long now = server.getTickCount();
        String type;
        try {
            var key = ForgeRegistries.MENU_TYPES.getKey(menu.getType());
            type = key == null ? "unknown" : key.toString();
        } catch (UnsupportedOperationException noType) {
            type = "unknown";
        }
        BlockClick block = null;
        if (kind.equals("MENU_OPEN")) {
            BlockClick click = lastClicks.remove(id);
            if (click != null && now - click.tick() >= 0 && now - click.tick() <= 1) block = click;
            openMenus.put(id, new OpenMenu(menu.containerId, block));
        } else {
            OpenMenu open = openMenus.remove(id);
            if (open != null && open.containerId() == menu.containerId) block = open.block();
        }
        StringBuilder detail = new StringBuilder();
        pair(detail, "menu", type);
        pair(detail, "class", menu.getClass().getSimpleName());
        String dim = player.level().dimension().location().toString();
        int x = NONE, y = NONE, z = NONE, cx = NONE, cz = NONE;
        if (block != null) {
            pair(detail, "block", block.block());
            pair(detail, "be", block.blockEntity());
            pair(detail, "face", block.face());
            if (block.dim().equals(dim)) {
                x = block.pos().getX(); y = block.pos().getY(); z = block.pos().getZ();
                cx = x >> 4; cz = z >> 4;
            } else {
                pair(detail, "blockDim", block.dim());
            }
        }
        tap.offer(new ItemJournalEvent(kind, id, now, thread(), dim, x, y, z, cx, cz, null,
                type, NONE, null, NONE, NONE, null, null, menu.containerId, NONE, NONE, null,
                null, null, null, null, null, null, null, clip(detail.toString(), 1000)));
    }

    /** Appends {@code key=value}; ';' and '=' in values become '_', control characters are dropped. */
    private static void pair(StringBuilder out, String key, String value) {
        if (value == null || value.isEmpty()) return;
        if (out.length() > 0) out.append(';');
        out.append(key).append('=');
        for (int i = 0; i < value.length() && i < 200; i++) {
            char c = value.charAt(i);
            if (c == ';' || c == '=') out.append('_');
            else if (c >= 0x20 && c != 0x7f) out.append(c);
        }
    }

    // ---- world ---------------------------------------------------------------------------------

    private void chunk(net.minecraft.world.level.LevelAccessor accessor, ChunkPos pos, String state) {
        if (!(accessor instanceof Level level) || interestingChunks.isEmpty()) return;
        String dim = level.dimension().location().toString();
        Long seen = interestingChunks.get(dim + "|" + pos.x + "|" + pos.z);
        if (seen == null || server.getTickCount() - seen > INTERESTING_TICKS) return;
        tap.offer(new ItemJournalEvent("CHUNK", null, server.getTickCount(), thread(), dim, NONE, NONE, NONE, pos.x, pos.z,
                state, null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null, null, null, null, null, null, null, null, null));
    }

    private void heartbeat() {
        long now = server.getTickCount();
        interestingChunks.values().removeIf(tick -> now - tick > INTERESTING_TICKS);
        interestingBlocks.values().removeIf(seen -> now - seen.tick() > INTERESTING_TICKS);
        if (lastMutation.size() > 8192) lastMutation.clear();
        lastClicks.values().removeIf(click -> now - click.tick() > 20);
        tap.offer(new ItemJournalEvent("HEARTBEAT", null, now, thread(), null, NONE, NONE, NONE, NONE, NONE, null,
                null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null, null, null, null, null, null, null, null, null));
    }

    private void command(CommandEvent event) {
        var results = event.getParseResults();
        String text = results.getReader().getString().strip();
        if (text.startsWith("/")) text = text.substring(1);
        String root = text.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        root = root.substring(root.lastIndexOf(':') + 1);
        if (PRIVATE_COMMANDS.contains(root)) text = root + " …";
        var source = results.getContext().getSource();
        UUID player = source.getEntity() instanceof ServerPlayer sp ? sp.getUUID() : null;
        String actor = source.getTextName().replaceAll("[^A-Za-z0-9_]", "");
        if (actor.isEmpty()) actor = "console";
        tap.offer(new ItemJournalEvent("COMMAND", player, server.getTickCount(), thread(), null, NONE, NONE, NONE, NONE, NONE,
                null, null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null, null, null,
                actor.length() > 40 ? actor.substring(0, 40) : actor, clean("/" + text), null, null, null, null));
    }

    /** WARN and ERROR lines from every logger. Re-entrant calls (logging from inside) are ignored. */
    private final class JournalAppender extends AbstractAppender {
        private final ThreadLocal<Boolean> inside = ThreadLocal.withInitial(() -> false);

        JournalAppender() {
            super("NestWorldItemJournal", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override public void append(LogEvent event) {
            if (!live || inside.get() || !event.getLevel().isMoreSpecificThan(org.apache.logging.log4j.Level.WARN)) return;
            inside.set(true);
            try {
                String message = event.getMessage().getFormattedMessage();
                if (event.getThrown() != null) message += "\n" + event.getThrown();
                tap.offer(new ItemJournalEvent("LOG", null, server.getTickCount(), clip(event.getThreadName(), 64), null,
                        NONE, NONE, NONE, NONE, NONE, null, null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null,
                        event.getLevel().isMoreSpecificThan(org.apache.logging.log4j.Level.ERROR) ? "ERROR" : "WARN", clip(event.getLoggerName(), 120),
                        null, clean(message), null, null, null, null));
            } catch (RuntimeException ignored) {
                // logging must keep working
            } finally {
                inside.set(false);
            }
        }
    }

    // ---- helpers -------------------------------------------------------------------------------

    private static String itemId(ItemStack stack) {
        var key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return key == null ? "unknown" : key.toString();
    }

    private static String nbtHash(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null) return null;
        String text = tag.toString();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            digest.update(bytes, 0, Math.min(bytes.length, 65_536));
            digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest.digest(), 0, 8);
        } catch (NoSuchAlgorithmException impossible) {
            return null;
        }
    }

    private static String thread() { return clip(Thread.currentThread().getName(), 64); }

    private static String clip(String value, int limit) {
        if (value == null) return null;
        return value.length() > limit ? value.substring(0, limit) : value;
    }

    /** Removes control characters except newline and tab; caps the length. */
    static String clean(String value) {
        if (value == null) return null;
        StringBuilder out = new StringBuilder(Math.min(value.length(), TEXT));
        for (int i = 0; i < value.length() && out.length() < TEXT; i++) {
            char c = value.charAt(i);
            if (c == '\n' || c == '\t' || (c >= 0x20 && c != 0x7f)) out.append(c);
        }
        return out.toString();
    }

    @Override public void close() {
        live = false;
        if (active == this) active = null;
        try {
            ((org.apache.logging.log4j.core.Logger) LogManager.getRootLogger()).removeAppender(appender);
            appender.stop();
        } catch (RuntimeException ignored) {
            // logging configuration may already be shut down
        }
        for (Object listener : registered.keySet()) MinecraftForge.EVENT_BUS.unregister(listener);
        registered.clear();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.connection == null) continue;
            Channel channel = player.connection.connection.channel();
            if (channel != null) channel.eventLoop().execute(() -> {
                if (channel.pipeline().get(HANDLER) != null) channel.pipeline().remove(HANDLER);
            });
        }
    }
}
