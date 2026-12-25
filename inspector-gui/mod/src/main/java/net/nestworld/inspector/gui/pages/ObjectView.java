package net.nestworld.inspector.gui.pages;

import java.util.Map;
import net.nestworld.inspector.gui.Host;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Page;
import net.nestworld.inspector.gui.Tab;
import net.nestworld.inspector.gui.logic.Names;
import net.nestworld.inspector.gui.logic.Place;
import net.nestworld.inspector.gui.ui.Flow;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Num;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.model.ActionDescriptor;
import net.nestworld.inspector.sdk.world.TaskQuery;
import net.nestworld.inspector.sdk.world.WorldObject;
import net.nestworld.inspector.sdk.world.WorldObjectRef;

/** One machine, group or network: who owns its work, who runs it now, and what is not known about it. */
abstract class ObjectView extends Page {
    ObjectView(Hub hub) { super(hub); }

    /** The block the client sees at a machine's place; the demo's places are invented and lie in no world. */
    private Host.Seen seen(WorldObjectRef ref) {
        Place p = session().isDemo() || ref.kind() != WorldObjectRef.Kind.MACHINE ? null : Place.of(ref.id());
        return p == null || p.chunk() ? null : hub.host.seen(p.dimension(), p.x(), p.y(), p.z());
    }

    /** "Hopper 100 64 -330" where the client sees the block, "Machine 100 64 -330" elsewhere. */
    protected String objectName(WorldObjectRef ref) {
        Host.Seen s = seen(ref);
        return s == null || s.machine().isEmpty() ? Names.object(ui.say, ref) : s.name() + " " + Place.of(ref.id()).text();
    }

    /** @param type block-entity id when known (needed to pin one machine) */
    protected int object(WorldObject o, String type, boolean toMap, int x, int y, int w) {
        ui.icon(switch (o.state()) { case "RUNNING" -> Icon.OK; case "QUARANTINE" -> Icon.BAD; case "WAITING" -> Icon.WARN; default -> Icon.NONE; }, x, y + 1,
                switch (o.state()) { case "RUNNING" -> Theme.MINT; case "QUARANTINE" -> Theme.RED_TEXT; case "WAITING" -> Theme.AMBER; default -> Theme.FAINT; });
        ui.line(objectName(o.ref()), new Rect(x + 12, y - 1, w - 12, 10), Theme.INK, 0, true);
        y += 13;
        y = pair(t("object.state"), ui.say.or("state." + o.state(), o.state()), x, y, w);
        y = pair(t("object.measured"), o.measured().isKnown() ? num.measure(o.measured()) : t("object.unmeasured"), o.measured().isKnown() ? Theme.INK : Theme.FAINT, x, y, w);
        if (o.mode() != null && !o.mode().isEmpty()) y = pair(t("object.mode"), ui.say.or("mode." + o.mode(), o.mode()), x, y, w);
        if (o.regionId() != Integer.MIN_VALUE) y = pair(t("object.region"), "#" + o.regionId() + " " + Names.dim(o.dimension()), x, y, w);
        if (o.resourceOwner() != null && !o.resourceOwner().isEmpty()) y = pair(t("object.owner"), Names.owner(ui.say, o.resourceOwner()), x, y, w);
        if (o.pool() != null && !o.pool().isEmpty()) y = pair(t("object.pool"), ui.say.or("pool." + o.pool(), Names.thread(o.pool())), x, y, w);
        y = pair(t("object.now"), o.currentExecutor() == null ? Num.NONE : Names.thread(o.currentExecutor().name()), x, y, w);
        if (o.lastFinishedRun() != null && o.lastFinishedRun().executor() != null) {
            WorldObject.Run r = o.lastFinishedRun();
            y = pair(t("object.last"), t("object.last.value", num.ms(r.duration()), Names.thread(r.executor().name())), x, y, w);
        }
        if (o.waitingSinceMillis() > 0) y = pair(t("object.waiting"), num.span(Math.max(0, (session().sourceNow() - o.waitingSinceMillis()) / 1000)), Theme.AMBER, x, y, w);
        if (o.totalBlocks() > 1) y = pair(t("object.blocks"), num.whole(o.totalBlocks()), x, y, w);
        if (!o.distribution().isEmpty()) {
            y = heading(t("object.shares"), x, y + 6, w);
            for (WorldObject.Share s : o.distribution()) {
                y = pair(Names.thread(s.executor().name()), num.measure(s.share()), x, y, w);
                ui.bar(new Rect(x, y - 2, w, 1), s.share().orElse(Double.NaN), Theme.MUTED);
                y += 2;
            }
        }
        if (!o.migrations().isEmpty()) {
            y = heading(t("object.moves"), x, y + 6, w);
            int n = 0;
            for (WorldObject.Migration m : o.migrations()) {
                if (++n > 5) break;
                String to = m.to() == null ? Num.NONE : Names.thread(m.to().name()), from = m.from() == null ? Num.NONE : Names.thread(m.from().name());
                ui.line(num.clock(m.millis()) + "  " + t("object.move", from, to), new Rect(x, y, w, 10), Theme.MUTED);
                ui.tip(new Rect(x, y, w, 10), net.nestworld.inspector.gui.logic.Said.known(ui.say, m.reason()));
                y += 12;
            }
        }
        return buttons(o, type, toMap, x, y + 4, w);
    }

    private int buttons(WorldObject o, String type, boolean toMap, int x, int y, int w) {
        Flow f = new Flow(x, y, x + w, Ui.BUTTON);
        Place p = Place.of(o.ref().id());
        boolean here = !session().isDemo() && hub.host.here() != null && hub.host.here().dimension().equals(o.dimension()) && !(o.blocks().isEmpty() && o.boxes().isEmpty());
        boolean lit = hub.host.highlighted(o);
        String s = t(lit ? "object.unlight" : "object.light");
        Rect b = f.take(ui.buttonWidth(Icon.EYE, s));
        if (ui.button(b, Icon.EYE, s, Ui.Look.PLAIN, here, lit)) hub.leave(() -> hub.host.highlight(o));
        if (!here) ui.tip(b, t(session().isDemo() ? "object.light.demo" : "object.light.far"));
        if (toMap && p != null) {
            s = t("reg.map");
            if (ui.button(f.take(ui.buttonWidth(s)), s)) hub.open(Tab.MAP, p);
        }
        if (o.groupId() != null && o.ref().kind() != WorldObjectRef.Kind.GROUP && hub.allowed(Tab.TASKS)) {
            s = t("object.group");
            if (ui.button(f.take(ui.buttonWidth(s)), s)) hub.open(Tab.TASKS, new TaskQuery(TaskQuery.View.GROUPS, null, TaskQuery.Sort.DURATION, net.nestworld.inspector.sdk.model.PageRequest.first(100)));
        }
        if (o.networkId() != null && hub.allowed(Tab.TASKS)) {
            s = t("object.network");
            if (ui.button(f.take(ui.buttonWidth(s)), s)) hub.open(Tab.TASKS, new TaskQuery(TaskQuery.View.NETWORKS, null, TaskQuery.Sort.DURATION, net.nestworld.inspector.sdk.model.PageRequest.first(100)));
        }
        if (type == null) { Host.Seen k = seen(o.ref()); if (k != null) type = k.machine(); }           // the pin asks for the type the player sees
        if (p != null && !p.chunk() && type != null && !type.isEmpty()) pinButton(f, p, type, "MAIN".equals(o.mode()));
        return f.bottom() + 4;
    }

    /** One machine to MAIN until the restart, or back. */
    protected void pinButton(Flow f, Place p, String type, boolean pinned) {
        ActionDescriptor a = action("core.pin.position");
        if (a == null) return;
        String s = t(pinned ? "pin.remove" : "pin.machine");
        Rect b = f.take(ui.buttonWidth(s));
        if (ui.button(b, s, Ui.Look.PLAIN, offered(b, a)))
            hub.act(t(pinned ? "pin.remove.title" : "pin.machine.title"), s, a.id(), Map.of("dimension", p.dimension(), "x", "" + p.x(), "y", "" + p.y(), "z", "" + p.z(),
                    "expectType", type, "op", pinned ? "remove" : "add"), null);
    }
}
