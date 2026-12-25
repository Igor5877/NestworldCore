package net.nestworld.inspector.examples;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.commands.RawCommandsPacketReader;
import net.nestworld.inspector.sdk.internal.Json;
import net.nestworld.inspector.sdk.network.NetworkProvider;
import net.nestworld.inspector.sdk.spi.CommandTreeSource;
import net.nestworld.inspector.sdk.spi.Transport;

/**
 * TEST TOOLING (not part of the SDK API): connects the NetworkProvider to a frame bridge — a protocol bot that is
 * logged into a real server as a modded client and relays the {@code nestworld:inspect} channel over TCP.
 * Wire: [byte kind][int length][payload]; kind 0 = Inspector frame, 1 = control text (UTF-8), 2 = raw commands packet body.
 * Control from the bridge: "JOIN &lt;server&gt;", "PARSERS &lt;json list&gt;", "LEAVE". To the bridge: "DEOP", "SCENARIO &lt;label&gt;".
 * Inside the game the client mod's ForgeTransport replaces all of this.
 */
final class BridgeConnection implements Transport, CommandTreeSource, net.nestworld.inspector.sdk.spi.CommandSender {
    private final Socket socket;
    private final DataOutputStream out;
    private volatile Consumer<byte[]> receiver = b -> { };
    private final CopyOnWriteArrayList<Consumer<CommandTree>> treeListeners = new CopyOnWriteArrayList<>();
    private volatile List<String> parsers = List.of();
    private volatile CommandTree tree;
    private long treeRevision;
    private NetworkProvider provider;

    private BridgeConnection(Socket s) throws IOException {
        this.socket = s;
        this.out = new DataOutputStream(s.getOutputStream());
    }

    static BridgeConnection connect(String host, int port) throws IOException {
        BridgeConnection b = new BridgeConnection(new Socket(host, port));
        NetworkProvider.Options o = new NetworkProvider.Options();
        o.commandTree = b;
        o.commandSender = b;
        o.docs = net.nestworld.inspector.sdk.commands.CommandDocs.bundledCore();
        o.clientName = "nestworld-inspector-sdk-tour";
        b.provider = new NetworkProvider(b, o);
        Thread t = new Thread(b::readLoop, "bridge-reader");
        t.setDaemon(true);
        t.start();
        return b;
    }

    NetworkProvider provider() { return provider; }

    Tour.Driver driver() {
        return new Tour.Driver() {
            @Override public void switchScenario(String label) { control("SCENARIO " + label); }
            @Override public void revokeAccess() { control("DEOP"); }
            @Override public void pass(long millis) { Tour.sleep(millis); }
        };
    }

    private void readLoop() {
        try (DataInputStream in = new DataInputStream(socket.getInputStream())) {
            while (true) {
                int kind = in.readUnsignedByte();
                int len = in.readInt();
                if (len < 0 || len > (8 << 20)) throw new IOException("bad length " + len);
                byte[] p = in.readNBytes(len);
                if (kind == 0) receiver.accept(p);
                else if (kind == 1) onControl(new String(p, StandardCharsets.UTF_8));
                else if (kind == 2) onCommands(p);
            }
        } catch (IOException e) {
            provider.onLeave();
        }
    }

    private void onControl(String c) {
        if (c.startsWith("JOIN ")) provider.onJoin(c.substring(5), "minecraft:overworld", true);
        else if (c.startsWith("NAME ")) provider.setPlayerName(c.substring(5));
        else if (c.startsWith("PARSERS ")) {
            List<String> l = new ArrayList<>();
            for (Object o : Json.arr(Json.parse(c.substring(8)))) l.add(String.valueOf(o));
            parsers = l;
        } else if (c.equals("LEAVE")) provider.onLeave();
    }

    private void onCommands(byte[] body) {
        try {
            CommandTree t = RawCommandsPacketReader.read(body, parsers.isEmpty() ? net.nestworld.inspector.sdk.commands.ArgumentCatalog.VANILLA_1_20_1 : parsers, ++treeRevision);
            tree = t;
            for (Consumer<CommandTree> l : treeListeners) l.accept(t);
        } catch (IOException e) {
            System.out.println("[bridge] commands packet not decoded: " + e.getMessage());
        }
    }

    private synchronized boolean write(int kind, byte[] p) {
        try {
            out.writeByte(kind);
            out.writeInt(p.length);
            out.write(p);
            out.flush();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    void control(String text) { write(1, text.getBytes(StandardCharsets.UTF_8)); }

    @Override
    public boolean send(byte[] frame) { return write(0, frame); }

    /** The bot sends the line as its own chat command (normal player path, the bot's own rights). */
    @Override
    public boolean sendAsPlayer(String commandLine) {
        control("CMD " + commandLine);
        return true;
    }

    @Override
    public void setReceiver(Consumer<byte[]> r) { receiver = r; }

    @Override
    public CommandTree current() { return tree; }

    @Override
    public void onChange(Consumer<CommandTree> l) { treeListeners.add(l); }
}
