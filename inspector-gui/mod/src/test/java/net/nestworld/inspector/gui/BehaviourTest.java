package net.nestworld.inspector.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.model.InspectorModel;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.demo.DemoScenario;
import net.nestworld.inspector.sdk.model.MachinePinState;
import net.nestworld.inspector.sdk.model.Profile;
import net.nestworld.inspector.sdk.spi.Request;
import org.junit.jupiter.api.Test;

/** What happens when somebody uses the panel. */
class BehaviourTest {
    private static final int W = 960, H = 600;

    private static Preview demo(Profile p) { return new Preview("uk_ua", DemoScenario.NORMAL, p, W, H); }

    private static boolean shows(Preview v, String start) { return v.frame(-1, -1).texts.stream().anyMatch(t -> t.s().startsWith(start)); }

    /** Presses the text that was drawn last: with a dialog open that is the one in the dialog. */
    private static void pressLast(Preview v, String text) {
        ImageCanvas.Text hit = null;
        for (ImageCanvas.Text t : v.frame(-1, -1).texts) if (t.s().equals(text)) hit = t;
        assertNotNull(hit, "nothing says " + text);
        v.press(hit.x() + hit.w() / 2, hit.y() + hit.h() / 2);
        v.run(2, 0);
    }

    private static List<String> pins(Preview v) {
        Live<MachinePinState> l = v.hub.session().data.peek(new Request.Pins());
        assertTrue(l != null && l.has());
        return l.value().mods().stream().filter(MachinePinState.Pin::inspectorOwned).map(MachinePinState.Pin::id).toList();
    }

    @Test
    void nothingChangesWithoutAConfirmation() {
        Preview v = demo(Profile.ADMINISTRATOR);
        v.hub.open(Tab.MACHINES);
        v.run(3, 0);
        pressLast(v, "Закріплення");
        v.run(3, 0);
        List<String> before = pins(v);
        pressLast(v, "Закріпити мод");
        assertTrue(v.hub.dialogOpen() && shows(v, "Що станеться") && shows(v, "Підтвердження діє"), "the preview comes first");
        pressLast(v, "Скасувати");
        assertFalse(v.hub.dialogOpen());
        v.run(12, 0);
        assertEquals(before, pins(v), "cancelled: nothing happened");
        pressLast(v, "Закріпити мод");
        pressLast(v, "Закріпити мод");
        assertTrue(shows(v, "Сервер підтвердив зміну"), "the server's answer is shown");
        v.run(12, 0);
        assertEquals(before.size() + 1, pins(v).size());
        assertTrue(v.hub.escape());
        pressLast(v, "Відкріпити");
        assertTrue(shows(v, "Демо: Закріплення з Inspector зникне") && !shows(v, "Демо: Механізми цього мода"), "removing does not promise the opposite: " + v.frame(-1, -1).texts.stream().map(ImageCanvas.Text::s).toList());
    }

    @Test
    void escapeLeavesTheDialogBeforeThePanel() {
        Preview v = demo(Profile.ADMINISTRATOR);
        v.hub.open(Tab.MACHINES);
        v.run(3, 0);
        pressLast(v, "Закріплення");
        pressLast(v, "Закріпити мод");
        assertTrue(v.hub.escape());
        assertFalse(v.hub.dialogOpen());
    }

    @Test
    void aPlayerSeesNoPagesOfTheStaff() {
        Preview v = demo(Profile.PLAYER);
        v.run(3, 0);
        assertFalse(v.hub.allowed(Tab.SETTINGS) || v.hub.allowed(Tab.TASKS) || v.hub.allowed(Tab.REGIONS));
        assertTrue(v.hub.allowed(Tab.HELP) && v.hub.allowed(Tab.OVERVIEW));
    }

    @Test
    void withoutAServerThereIsOnlyHelpAndTheWayToTheDemo() {
        TestHost h = new TestHost("uk_ua");
        h.prefs.put("tab", "COMMANDS");
        Preview v = new Preview(h, W, H) { @Override void pass(long millis) { host.now += millis; } };
        v.run(2, 0);
        for (Tab t : Tab.values()) assertEquals(t == Tab.HELP, v.hub.allowed(t), t.name());
        pressLast(v, "Відкрити демо");
        assertTrue(v.hub.session().isDemo());
    }

    /** The game closes the screen while a button is being drawn: the frame must not start the streams again. */
    @Test
    void aClosedPanelLeavesNoStreams() {
        DemoProvider p = new DemoProvider();
        p.controls().profile(Profile.ADMINISTRATOR);
        TestHost h = new TestHost("uk_ua", Inspector.create(p, Runnable::run));
        h.now = p.controls().now();
        Preview v = new Preview(h, W, H) { @Override void pass(long millis) { p.controls().advance(millis); host.now += millis; } };
        h.onClose = v.hub::rest;
        for (Tab t : new Tab[] {Tab.OVERVIEW, Tab.MAP, Tab.TASKS, Tab.HISTORY}) {
            v.hub.open(t);
            v.run(3, 0);
            assertTrue(v.hub.session().data.streams() > 0, t + " is live while open");
            h.closed = false;
            v.hub.ui.mouseDown(941, 18, 0);
            v.frame(941, 18);
            v.hub.ui.mouseUp(0);
            if (!h.closed) v.frame(941, 18);
            assertTrue(h.closed, "the cross closes the panel");
            assertEquals(0, v.hub.session().data.streams(), t + " goes on in the background");
        }
        v.run(3, 0);
        v.hub.rest();
        v.hub.session().data.stream(new Request.Overview());                             // a page that draws on after somebody else closed the screen
        assertEquals(0, v.hub.session().data.streams());
        v.run(1, 0);
        assertTrue(v.hub.session().data.streams() > 0, "opened again, it lives again");
    }

    @Test
    void theServersLimitsAreKept() {
        Preview v = demo(Profile.ADMINISTRATOR);
        for (int round = 0; round < 3; round++) for (Tab t : Tab.values()) {
            v.hub.open(t);
            for (int i = 0; i < 4; i++) {
                v.pass(100);
                v.frame(-1, -1);
                assertTrue(v.hub.session().data.streams() <= 7, t + ": " + v.hub.session().data.streams() + " streams");
                assertTrue(v.hub.session().data.flying() <= 3, t + ": " + v.hub.session().data.flying() + " requests at once");
            }
        }
    }

    @Test
    void theModTellsItsOwnVersion() throws Exception {
        String toml = Files.readString(Path.of("src/main/resources/META-INF/mods.toml"));
        assertTrue(toml.contains("version=\"" + InspectorModel.CLIENT_VERSION + "\""), "mods.toml and CLIENT_VERSION differ");
    }
}
