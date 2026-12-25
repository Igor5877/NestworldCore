package net.nestworld.inspector.client;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.nestworld.inspector.model.Fmt;
import net.nestworld.inspector.model.GraphMath;
import net.nestworld.inspector.model.InspectorModel;
import net.nestworld.inspector.model.Layout;
import net.nestworld.inspector.model.NbtText;
import net.nestworld.inspector.model.Views;

/**
 * The inspector screen: nine sections with capability-aware controls. Rendering only — the data and its parsing live in
 * {@link InspectorModel} / {@link Views}, the geometry in {@link Layout} / {@link GraphMath} (unit-tested).
 */
@OnlyIn(Dist.CLIENT)
public final class InspectorScreen extends Screen {
    public static final String[] TABS = {"overview", "dims", "mods", "memory", "pins", "addons", "drops", "machines", "settings"};
    static final int WHITE = 0xFFFFFFFF, GRAY = 0xFFAAAAAA, HEAD = 0xFFFF8585, BAD = 0xFFFF6666, GOOD = 0xFF66DD66, PANEL = 0xFF19191E;
    static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    static int tab;            // remembered while the game runs
    static int tier;           // 0 = 10 min, 1 = 2 h, 2 = 24 h
    static String selectedDim = "minecraft:overworld";
    static int selectedRegion = Integer.MIN_VALUE;
    private int scroll, pointerX, pointerY;
    private final long[] lastRequest = new long[16];
    private Layout.Window win;
    private String tip="";
    private boolean raw, sortByCost;
    private String pinFilter="";
    private EditBox pinSearch;
    private int selectedTick=-1;
    private CompoundTag selectedKey;
    private long selectedRevision;
    private String scope, draft="";
    private EditBox valueBox;
    private boolean typed;

    private Layout.Rect content;
    private final List<Object[]> clickRows = new ArrayList<>();   // {Rect, Runnable}
    private EditBox pinBox, search;
    private boolean ready, writable;
    static boolean machinesOpen() { return "machines".equals(TABS[tab]); }
    private int lineH;

    /** Where Escape leads back to; null: the game. */
    private final net.minecraft.client.gui.screens.Screen parent;

    public InspectorScreen() { this(null); }

    public InspectorScreen(net.minecraft.client.gui.screens.Screen parent) {
        super(Component.translatable("nestworld_inspector.title"));
        this.parent = parent;
    }

    @Override public void onClose() { minecraft.setScreen(parent); }

    static InspectorModel model() { return ClientInspector.MODEL; }

    static String tr(String key) { return Component.translatable("nestworld_inspector." + key).getString(); }

    @Override
    protected void init() {
        lineH = font.lineHeight + 2;
        win=Layout.window(width,height);
        content=win.body();
        var rail=win.rail();
        var frame=win.frame();
        lineH=content.h()>260?15:12;
        for(int i=0;i<TABS.length;i++) {
            final int idx=i;
            int y=i==8?rail.bottom()-win.step()-2:rail.y()+3+i*win.step();
            var label=Component.translatable("nestworld_inspector.tab."+TABS[i]);
            InkButton b=new InkButton(label,a->select(idx)).icon(i).bounds(rail.x()+2,y,rail.w()-4,win.step()-1);
            if (rail.w()<font.width(label)+26) b.setTooltip(net.minecraft.client.gui.components.Tooltip.create(label));
            b.active=i!=tab;
            addRenderableWidget(b);
        }
        addRenderableWidget(new InkButton(Component.literal("X"),b->onClose()).icon(9).bounds(frame.right()-23,frame.y()+3,18,17));
        pinSearch=valueBox=null;
        typed=model().supports("settings.list");
        pinBox = search = null;
        InspectorModel m = model();
        ready = m.state() == InspectorModel.State.READY;
        writable = m.canWrite();
        if (!ready) return;
        if (frame.w()>550) {
            var watch=new InkButton(Component.literal(tr(m.watch?"ui.watchOn":"ui.watchOff")),b->{
                m.watch=!m.watch;
                b.setMessage(Component.literal(tr(m.watch?"ui.watchOn":"ui.watchOff")));
            }).bounds(frame.right()-213,frame.y()+3,112,17);
            watch.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(tr("ui.watchHelp"))));
            addRenderableWidget(watch);
        }
        switch (TABS[tab]) {
            case "overview", "memory" -> {
                String[] names = {"10m", "2h", "24h"};
                for (int t = 0; t < 3; t++) {
                    final int tt = t;
                    Button b = new InkButton(Component.translatable("nestworld_inspector.tier." + names[t]), x -> {
                        tier = tt;
                        lastRequest[1] = 0;
                        rebuildWidgets();
                    }).bounds(content.right() - (3 - t) * 44, content.y(), 42, 16).build();
                    b.active = t != tier;
                    addRenderableWidget(b);
                }
            }
            case "machines" -> {
                int x = content.x(), y = content.y(), w = content.w() - 174;
                search = new EditBox(font, x + 2, y + 2, w - 6, 16, Component.literal(tr("machines.search")));
                search.setMaxLength(80);
                search.setHint(Component.literal(tr("machines.search")));
                search.setValue(Machines.query);
                search.setResponder(value -> { Machines.query = value; scroll = 0; });
                addRenderableWidget(search);
                addRenderableWidget(new InkButton(Component.literal(tr("machines." + Machines.FILTERS[Machines.filter])), b -> {
                    Machines.filter = (Machines.filter + 1) % Machines.FILTERS.length;
                    b.setMessage(Component.literal(tr("machines." + Machines.FILTERS[Machines.filter])));
                    scroll = 0;
                }).bounds(x+w, y, 90, 20).build());
                addRenderableWidget(new InkButton(radiusLabel(), b -> {
                    Machines.radius = Machines.radius == 8 ? 1 : Machines.radius * 2;
                    b.setMessage(radiusLabel());
                    scroll = 0;
                }).bounds(x+w+92, y, 82, 20).build());
            }
            case "settings" -> settingsWidgets(m);
            case "drops" -> addRenderableWidget(new InkButton(Component.literal(tr(sortByCost?"ui.largest":"ui.latest")), b->{
                sortByCost=!sortByCost;scroll=0;rebuildWidgets();
            }).bounds(content.right()-88,content.y(),88,16));
            case "pins" -> {
                pinSearch=new EditBox(font,content.right()-172,content.y()+1,96,14,Component.literal(tr("ui.find")));
                pinSearch.setValue(pinFilter);
                pinSearch.setHint(Component.literal(tr("ui.find")));
                pinSearch.setResponder(v->{pinFilter=v;scroll=0;});
                addRenderableWidget(pinSearch);
                if (m.canWrite()) {
                    pinBox = new EditBox(font, content.x(), content.bottom() - 18, content.w()-130, 16, Component.translatable("nestworld_inspector.pins.ns"));
                    pinBox.setMaxLength(64);
                    pinBox.setHint(Component.translatable("nestworld_inspector.pins.ns"));
                    addRenderableWidget(pinBox);
                    addRenderableWidget(new InkButton(Component.translatable("nestworld_inspector.pins.add"), x -> {
                        String ns = pinBox.getValue().trim();
                        if (!ns.isEmpty()) m.pinSession(ns, true);
                    }).primary().bounds(content.right()-124, content.bottom() - 18, 124, 16).build());
                }
                addRenderableWidget(new InkButton(Component.translatable("nestworld_inspector.refresh"), x -> lastRequest[4] = 0)
                        .bounds(content.right() - 70, content.y(), 70, 16).build());
            }
            case "addons" -> {
                addRenderableWidget(new InkButton(Component.literal(tr(raw?"ui.summary":"ui.raw")), b->{raw=!raw;scroll=0;rebuildWidgets();})
                        .bounds(content.x(),content.y(),100,16));
                addRenderableWidget(new InkButton(Component.literal(tr("refresh")),b->{lastRequest[5]=lastRequest[6]=0;})
                        .bounds(content.right()-72,content.y(),72,16));
            }
            default -> { }
        }
    }

    private void select(int idx) {
        selectedKey=null;
        tab = idx;
        scroll = 0;
        java.util.Arrays.fill(lastRequest, 0);
        rebuildWidgets();
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void tick() {
        InspectorModel m = model();
        if (typed!=m.supports("settings.list") || ready != (m.state() == InspectorModel.State.READY) || writable != m.canWrite()) rebuildWidgets();
        if (pinSearch!=null)pinSearch.tick();
        if (valueBox!=null)valueBox.tick();
        if (pinBox != null) pinBox.tick();
        if (search != null) search.tick();
        if (m.state() != InspectorModel.State.READY) return;
        long now = System.currentTimeMillis();
        if(m.interrupted(now))return;
        switch (TABS[tab]) {
            case "overview", "memory" -> every(1, now, tier == 0 ? 5000 : 30_000, () -> m.requestHistory(tier));
            case "mods" -> every(2, now, 2000, () -> m.request("mods", null));
            case "pins" -> every(4, now, 15_000, () -> m.request("pins", null));
            case "addons" -> {
                every(5, now, 30_000, () -> m.request("addons", null));
                every(6, now, 5000, () -> m.request("domains", null));
            }
            case "settings" -> { if(typed && selectedKey==null) every(8,now,15000,m::listSettings); }
            case "drops" -> every(7, now, 5000, () -> m.request("spikes", null));
            default -> { }
        }
    }

    private void every(int slot, long now, long periodMs, Runnable r) {
        if (now - lastRequest[slot] >= periodMs) {
            lastRequest[slot] = now;
            r.run();
        }
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        scroll = Math.max(0, scroll - (int) Math.signum(delta) * 3);
        return true;
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (super.mouseClicked(x, y, button)) return true;
        if (button != 0) return false;
        for (Object[] row : clickRows) {
            if (((Layout.Rect) row[0]).contains(x, y)) {
                ((Runnable) row[1]).run();
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ render

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        g.fill(0, 0, this.width, this.height, 0xAF060609);   // opaque backdrop: the world (and the overlay lines) must not show through
        pointerX=mx; pointerY=my;
        clickRows.clear();
        tip=""; frame(g,model());
        g.enableScissor(content.x()-2,content.y()-2,content.right()+4,content.bottom()+2);
        InspectorModel m = model();
        if (m.state() != InspectorModel.State.READY) {
            renderState(g, m);
        } else {
            switch (TABS[tab]) {
                case "settings" -> settings(g,m);
                case "overview" -> overview(g, m, mx, my);
                case "dims" -> dims(g, m);
                case "mods" -> mods(g, m, mx, my);
                case "memory" -> memory(g, m);
                case "pins" -> pins(g, m, mx, my);
                case "addons" -> addons(g, m);
                case "drops" -> drops(g, m);
                case "machines" -> machines(g, m, mx, my);
                default -> { }
            }
        }
        g.disableScissor();
        statusBar(g, m);
        super.render(g, mx, my, pt);
        if (!tip.isEmpty()) g.renderTooltip(font,font.split(Component.literal(tip), Math.min(300,width-32)),mx,my);
    }

    private void renderState(GuiGraphics g, InspectorModel m) {
        int y = content.y() + 10;
        g.drawCenteredString(font, ClientInspector.stateText(m.state()), width / 2, y, HEAD);
        y += lineH * 2;
        for (String k : new String[] {"nestworld_inspector.help.1", "nestworld_inspector.help.2", "nestworld_inspector.help.3"}) {
            g.drawCenteredString(font, Component.translatable(k), width / 2, y, GRAY);
            y += lineH;
        }
    }

    private void frame(GuiGraphics g,InspectorModel m) {
        var f=win.frame(); var rail=win.rail(); var bar=win.status();
        InkButton.box(g,f.x()-2,f.y()-2,f.w()+4,f.h()+4,0xFF070709);
        panel(g,f.x(),f.y(),f.w(),f.h(),0xFF121216);
        panel(g,rail.x(),rail.y(),rail.w(),rail.h(),PANEL);
        panel(g,content.x()-5,content.y()-5,content.w()+10,content.h()+10,PANEL);
        panel(g,bar.x(),bar.y(),bar.w(),bar.h(),PANEL);
        InkButton.box(g,f.x()+8,f.y()+5,14,14,InkButton.RED);
        InkButton.glyph(g,10,f.x()+12,f.y()+8,WHITE);
        text(g,"NestWorld  ·  Inspector "+InspectorModel.CLIENT_VERSION,f.x()+27,f.y()+8,WHITE);
        String page=tr("tab."+TABS[tab]);
        if(f.w()>420)text(g,page,f.x()+186,f.y()+8,HEAD);
        String op="OP "+m.op()+"   /   v"+m.protocol();
        text(g,op,f.right()-30-font.width(op),f.y()+8,GRAY);
        g.fill(f.x()+6,f.y()+22,f.right()-6,f.y()+23,InkButton.RED);
        if(rail.h()>win.step()*9+18)g.fill(rail.x()+6,rail.bottom()-win.step()-8,rail.right()-6,rail.bottom()-win.step()-7,InkButton.EDGE);
    }

    private void panel(GuiGraphics g,int x,int y,int w,int h,int color) {
        InkButton.box(g,x,y,w,h,InkButton.EDGE);
        InkButton.box(g,x+1,y+1,w-2,h-2,color);
    }

    private void statusBar(GuiGraphics g, InspectorModel m) {
        long now=System.currentTimeMillis();
        var r=win.status();
        String err=m.lastError(now);
        String msg=err.isEmpty()?m.lastResult():err;
        String health=ClientInspector.health(m,now);
        boolean warn=m.interrupted(now);
        if (warn) msg=m.overview()==null?tr("ui.noSample"):tr("ui.last");
        if (msg.isEmpty()) msg=m.core();
        int color=warn?BAD:m.state()!=InspectorModel.State.READY?GRAY:
                m.overview()==null?GRAY:m.overview().tps()<18?AMBER:GOOD;
        int max=msg.isEmpty()?r.w()-20:r.w()*3/5-16;
        g.fill(r.x()+6,r.y()+8,r.x()+11,r.y()+13,color);
        text(g,fit(health,max),r.x()+16,r.y()+6,color);
        String shown=fit(msg,r.w()*2/5-10);
        text(g,shown,r.right()-6-font.width(shown),r.y()+6,warn?AMBER:!err.isEmpty()?BAD:GRAY);
        if (r.contains(pointerX,pointerY) && !msg.isBlank()) tip=health+" · "+msg+(warn?"\n"+tr("ui.freeze"):"");
    }

    private void scrollBar(GuiGraphics g,int y,int h,int first,int count,int shown) {
        if (shown<=0 || count<=shown || h<8) return;
        int x=content.right()+1;
        int thumb=Math.max(6,h*shown/count);
        int top=y+(h-thumb)*first/(count-shown);
        g.fill(x,y,x+2,y+h,InkButton.EDGE);
        g.fill(x,top,x+2,top+thumb,InkButton.RED);
    }
    /** {@code s} cut to {@code px} pixels with an ellipsis. */
    String fit(String s, int px) {
        if (font.width(s) <= px) return s;
        return font.plainSubstrByWidth(s, Math.max(0, px - font.width("…"))) + "…";
    }

    /** One table row: each value clipped to its column; columns start at x and have the given pixel widths. */
    private int cells(GuiGraphics g, int x, int y, int[] widths, int color, String... vals) {
        int cx = x;
        for (int i = 0; i < vals.length && i < widths.length; i++) {
            g.drawString(font, fit(vals[i], widths[i] - 4), cx, y, color, false);
            cx += widths[i];
        }
        return y + lineH;
    }

    /** Column widths as fractions of {@code total}. */
    static int[] cols(int total, double... f) {
        int[] w = new int[f.length];
        for (int i = 0; i < f.length; i++) w[i] = (int) (total * f[i]);
        return w;
    }

    private int text(GuiGraphics g, Component c, int x, int y, int color) {
        g.drawString(font, c, x, y, color, false);
        return y + lineH;
    }

    /** A region that was never split spans the whole (practically unbounded) dimension: say so instead of raw limits. */
    private static boolean unbounded(Views.Region r) {
        return (long) r.maxCX() - r.minCX() > 100_000L || (long) r.maxCZ() - r.minCZ() > 100_000L;
    }

    private String regionBounds(Views.Region r) {
        if (unbounded(r)) return tr("dims.whole_dim");
        return r.minCX() + ".." + r.maxCX() + ", " + r.minCZ() + ".." + r.maxCZ();
    }

    private String regionSize(Views.Region r) {
        return unbounded(r) ? "—" : String.valueOf(r.chunks());
    }

    private int text(GuiGraphics g, String s, int x, int y, int color) {
        g.drawString(font, s, x, y, color, false);
        return y + lineH;
    }

    // ------------------------------------------------------------------ overview

    private static final int MINT=0xFF60E3B0, SKY=0xFFFF8085, LILAC=0xFFE6DFEB,
            AMBER=0xFFFFBB68, INK=0xFF212126, MUTED=0xFFB5B5C0;

    private void card(GuiGraphics g, Layout.Rect r, String name, String value, String note,
                      int accent, int target, int mx, int my) {
        boolean hover = r.contains(mx,my);
        g.fill(r.x(),r.y(),r.right(),r.bottom(),hover ? 0xFF392124 : INK);
        g.fill(r.x(),r.y(),r.x()+2,r.bottom(),accent);
        int x=r.x()+6, y=r.y()+4, w=r.w()-11;
        text(g,fit(name,w-9),x,y,MUTED);
        text(g,">",r.right()-10,y,accent);
        float scale = r.h() >= 52 && font.width(value)*1.5f <= w ? 1.5f : 1f;
        g.pose().pushPose();
        g.pose().translate(x,y+lineH+1,0);
        g.pose().scale(scale,scale,1);
        text(g,fit(value,(int)(w/scale)),0,0,accent);
        g.pose().popPose();
        if (r.h() >= 44) text(g,fit(note,w),x,r.bottom()-lineH-2,MUTED);
        clickRows.add(new Object[]{r,(Runnable) () -> select(target)});
    }

    private void overview(GuiGraphics g, InspectorModel m, int mx, int my) {
        Views.Overview o = m.overview();
        int x=content.x(), y=content.y(), w=content.w();
        if (o == null) {
            text(g,fit(tr("waiting_data"),w-136),x,y+3,GRAY);
            return;
        }
        boolean stale=m.interrupted(System.currentTimeMillis());
        String caption = tr("dash.up")+" "+Fmt.duration(o.uptimeS());
        text(g,fit(stale ? tr("ui.last") : caption,w-136),x+2,y+4,stale ? AMBER : SKY);
        if(stale && m.lastActive()!=null) o=m.lastActive();
        var layout=Layout.dashboard(content);
        var tiles=layout.cards();
        var heap=o.heap();
        card(g,tiles.get(0),"TPS",Fmt.f1(o.tps())+" / 20",tr("tab.dims"),o.tps()<18 ? BAD : MINT,1,mx,my);
        card(g,tiles.get(1),"MSPT",Fmt.f2(o.mspt())+" ms",tr("dash.peak")+" "+Fmt.f1(o.msptMax())+" ms",o.mspt()>50 ? BAD : SKY,2,mx,my);
        card(g,tiles.get(2),"Java Heap",Fmt.pct(heap.fraction()),Fmt.memory(heap.usedMb(),heap.maxMb()),
                stale ? MUTED : GraphMath.heapColor(heap.usedMb(),heap.maxMb()),3,mx,my);
        card(g,tiles.get(3),tr("dash.slow"),""+o.longTicks10m(),tr("tab.drops"),AMBER,6,mx,my);
        var plot=layout.plot();
        var side=layout.side();
        Views.History h=m.history(tier);
        int ph=plot.h(), pw=plot.w(), py=plot.y();
        if (ph>=36) {
            int tpsH=ph>=88 ? Math.max(30,ph/4) : 0;
            int gh=ph-(tpsH>0 ? tpsH+5 : 0);
            graph(g,h==null?new float[0]:h.get("mspt"),h==null?null:h.get("msptMax"),x,py,pw,gh,50f,
                    Component.translatable("nestworld_inspector.graph.mspt"),Plot.MSPT);
            if (tpsH>0) graph(g,h==null?new float[0]:h.get("tps"),null,x,py+gh+5,pw,tpsH,20f,
                    Component.translatable("nestworld_inspector.graph.tps"),Plot.TPS);
        }
        int sx=side.x()+6, sw=side.w()-12, sy=side.y()+5;
        g.fill(side.x(),side.y(),side.right(),side.bottom(),INK);
        g.enableScissor(side.x(),side.y(),side.right(),side.bottom());
        try {
            List<String> lines=new ArrayList<>();
            List<Integer> colors=new ArrayList<>();
            java.util.function.BiConsumer<String,Integer> add=(label,color)->{lines.add(label);colors.add(color);};
            if(stale) {
                add.accept(ClientInspector.health(m,System.currentTimeMillis()),BAD);
                for(var note:font.getSplitter().splitLines(tr(m.silence(System.currentTimeMillis())>3500?"ui.stallHint":"ui.proof"),sw,net.minecraft.network.chat.Style.EMPTY))
                    add.accept(note.getString(),AMBER);
            }
            boolean onlyLegacy=!o.alerts().isEmpty() && o.alerts().stream().allMatch(Views.Alert::legacyGrowth);
            add.accept(onlyLegacy ? tr("mem.notice") : Component.translatable("nestworld_inspector.ov.alerts",o.alerts().size()).getString(),
                    o.alerts().isEmpty()?MINT:onlyLegacy?AMBER:BAD);
            for (var a:o.alerts()) {
                for (var line:font.getSplitter().splitLines(ClientInspector.alertText(a).getString(),sw,net.minecraft.network.chat.Style.EMPTY))
                    add.accept(line.getString(),a.legacyGrowth()?AMBER:BAD);
            }
            if (o.time()>0) add.accept(tr("ui.time")+"  "+HMS.format(Instant.ofEpochMilli(o.time())),MUTED);
            add.accept(tr("dash.online")+"  "+o.players().size(),SKY);
            for (var p:o.players()) add.accept(p.name()+"  "+Fmt.dim(p.dim())+"  "+p.x()+" "+p.y()+" "+p.z()
                    +(p.region()==Integer.MIN_VALUE ? "" : "  #"+p.region()),WHITE);
            add.accept("",GRAY);
            add.accept(tr("dash.tick"),LILAC);
            if (o.kpi()!=null) {
                var k=o.kpi();
                add.accept(tr("dash.serial")+"  "+Fmt.f2(k.serialMs())+" ms  ·  "+Fmt.pct(k.fraction()),WHITE);
                add.accept(tr("dash.parallel")+"  "+Fmt.f2(k.parallelMs())+" ms",WHITE);
                add.accept(tr("dash.wait")+"  "+Fmt.f2(k.waitMs())+" ms",WHITE);
            }
            if (heap.afterGcHeapOnly()) add.accept(tr("dash.gc")+"  "+Fmt.memory(heap.afterGcMb(),-1),MUTED);
            else add.accept(tr("mem.legacyShort"),MUTED);
            if (heap.containerUsedMb()>=0)
                add.accept(tr("mem.container")+"  "+Fmt.memory(heap.containerUsedMb(),heap.containerLimitMb()),WHITE);
            add.accept("",GRAY);
            add.accept(tr("tab.dims"),SKY);
            for (var d:o.dims()) add.accept(Fmt.dim(d.id())+"  "+Fmt.f2(d.ms())+" ms  ·  "+d.chunks()+" "+tr("dash.chunks"),WHITE);
            int stride=lineH+(side.h()>260?4:1);
            int n=Math.max(1,(side.h()-9)/stride);
            scroll=Layout.clampScroll(scroll,lines.size(),n);
            for (int i=scroll;i<Math.min(lines.size(),scroll+n);i++,sy+=stride)
                text(g,fit(lines.get(i),sw),sx,sy,colors.get(i));
            if (lines.size()>n) {
                int top=side.y()+scroll*side.h()/lines.size();
                g.fill(side.right()-2,top,side.right(),top+n*side.h()/lines.size(),SKY);
            }
        } finally { g.disableScissor(); }
    }

    private enum Plot { MSPT, TPS, HEAP, POOLS }

    /** Unknown limits and mixed pools use an independent axis, never a percentage of Xmx. */
    private void graph(GuiGraphics g, float[] v, float[] maxV, int x, int y, int w, int h, float budget, Component title, Plot plot) {
        if (w<1 || h<1) return;
        boolean loadColors=plot==Plot.MSPT;
        boolean memoryPlot=plot==Plot.HEAP || plot==Plot.POOLS;
        int headerY=y;
        g.fill(x, y, x + w, y + h, 0xFF101014);
        float peak = GraphMath.max(maxV != null && maxV.length > 0 ? maxV : v);
        float top = loadColors ? GraphMath.niceMax(peak, 5f) : budget>0 ? budget : GraphMath.niceMax(peak,1);
        if (h >= (memoryPlot ? 28 : 48)) {
            String axis=Float.isFinite(peak) ? "0–"+(memoryPlot ? (int)top+" MiB" : Fmt.f1(top)) : "";
            int ax=x+w-4-font.width(axis);
            text(g,fit(title.getString(),ax-x-8),x+4,y+3,WHITE);
            text(g,axis,ax,y+3,MUTED);
            y+=14;
            h-=14;
            if (memoryPlot && !Float.isFinite(peak)) {
                text(g,fit(tr("mem.noHistory"),w-8),x+4,y+(h-9)/2,MUTED);
                return;
            }
        }
        for (int q=1;q<=3;q++) g.fill(x,y+h*q/4,x+w,y+h*q/4+1,0xFF2B2B31);
        g.fill(x, y + h - 1, x + w, y + h, 0xFF2A2F38);
        float[][] cols = GraphMath.columns(v, w);
        float[][] mcols = maxV == null ? null : GraphMath.columns(maxV, w);
        int prevY = -1;
        for (int i = 0; i < w; i++) {
            float mean = cols[2][i];
            if (Float.isNaN(mean)) { prevY = -1; continue; }
            int yy = GraphMath.y(mean, top, h);
            if (loadColors) {
                int col = GraphMath.loadColor(mean);
                if (mcols != null && !Float.isNaN(mcols[1][i])) {
                    int my = GraphMath.y(mcols[1][i], top, h);
                    if (my < yy) g.fill(x + i, y + my, x + i + 1, y + yy, (GraphMath.loadColor(mcols[1][i]) & 0x00FFFFFF) | 0x50000000);
                }
                g.fill(x + i, y + yy, x + i + 1, y + h, col);
            } else {
                int color=switch (plot) {
                    case HEAP -> GraphMath.heapColor(mean,budget);
                    case POOLS -> MUTED;
                    default -> mean<18 ? BAD : 0xFF7FC4FF;
                };
                g.fill(x + i, y + yy, x + i + 1, y + h, (color & 0xFFFFFF) | 0x30000000);
                int from = prevY < 0 ? yy : Math.min(prevY, yy), to = prevY < 0 ? yy : Math.max(prevY, yy);
                g.fill(x + i, y + from, x + i + 1, y + Math.min(h, to + 2), color);
                prevY = yy;
            }
        }
        if (budget <= top && loadColors) {
            int by = y + GraphMath.y(budget, top, h);
            for (int i = 0; i < w; i += 4) g.fill(x + i, by, x + i + 2, by + 1, 0xC0FFFFFF);
        }
        if (headerY==y)
            g.drawString(font, fit(title.getString() + "  0–" + Fmt.f1(top), w - 4), x + 2, y + 2, WHITE, true);
        int index = pointerX-x;
        if (index>=0 && index<w && pointerY>=y && pointerY<y+h && Float.isFinite(cols[2][index])) {
            String unit=loadColors ? " ms" : memoryPlot ? " MiB" : " TPS";
            String tip=Fmt.f2(cols[2][index])+unit;
            if (plot==Plot.HEAP && budget>0) tip+="  "+Fmt.pct(cols[2][index]/budget);
            if (mcols!=null && Float.isFinite(mcols[1][index]))
                tip+="  ·  "+tr("dash.peak")+" "+Fmt.f2(mcols[1][index])+unit;
            tip=fit(tip,w-10);
            int tw=font.width(tip)+8, tx=Math.max(x, Math.min(pointerX+6,x+w-tw));
            g.fill(pointerX,y,pointerX+1,y+h,0x99FFFFFF);
            g.fill(tx,headerY,tx+tw,headerY+14,0xFF343442);
            text(g,tip,tx+4,headerY+3,WHITE);
        }
        String span = Component.translatable("nestworld_inspector.tier." + new String[] {"10m", "2h", "24h"}[tier]).getString();
        g.drawString(font, span, x + w - font.width(span) - 2, y + h - lineH, GRAY, true);
    }

    // ------------------------------------------------------------------ dimensions & regions

    private void dims(GuiGraphics g, InspectorModel m) {
        Views.Overview o = m.overview();
        int x = content.x() + 2, y = content.y() + 2;
        if (o == null) {
            text(g, Component.translatable("nestworld_inspector.waiting_data"), x, y, GRAY);
            return;
        }
        int[] dw = cols(content.w() - 4, 0.40, 0.15, 0.12, 0.13, 0.20);
        y = cells(g, x, y, dw, HEAD, tr("dims.col.dim"), tr("dims.col.ms"), tr("dims.col.players"), tr("dims.col.chunks"),
                tr("dims.col.regions"));
        for (Views.Dim d : o.dims()) {
            boolean sel = d.id().equals(selectedDim);
            Layout.Rect row = new Layout.Rect(content.x(), y - 1, content.w(), lineH);
            if (sel || row.contains(pointerX,pointerY)) g.fill(row.x(),row.y(),row.right(),row.bottom(),sel?0xFF482128:0xFF303036);
            y = cells(g, x, y, dw, GraphMath.loadColor(d.ms()), d.id(), Fmt.f2(d.ms()), String.valueOf(d.players()),
                    String.valueOf(d.chunks()), d.managed() ? d.regions() + " / " + d.freeRunning() : tr("dims.main_only"));
            final String id = d.id();
            clickRows.add(new Object[] {row, (Runnable) () -> { selectedDim = id; selectedRegion = Integer.MIN_VALUE; scroll = 0; }});
            if (y > content.y() + content.h() / 3) break;
        }
        y += 4;
        Views.Dim sd = null;
        for (Views.Dim d : o.dims()) if (d.id().equals(selectedDim)) sd = d;
        if (sd != null && !sd.phases().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sd.phases().entrySet().stream().sorted((a, b) -> Float.compare(b.getValue(), a.getValue())).limit(6)
                    .forEach(e -> sb.append(e.getKey()).append(' ').append(Fmt.f2(e.getValue())).append("  "));
            y = text(g, Component.translatable("nestworld_inspector.dims.phases", Fmt.dim(sd.id())), x, y, HEAD);
            y = text(g, fit(sb.toString(), content.w() - 8), x + 4, y, WHITE);
        }
        Views.DimRegions dr = null;
        for (Views.DimRegions d : m.regions()) if (d.id().equals(selectedDim)) dr = d;
        if (dr == null) {
            text(g, Component.translatable("nestworld_inspector.dims.not_managed"), x, y, GRAY);
            return;
        }
        List<Views.Region> rs = new ArrayList<>(dr.regions());
        rs.sort(Comparator.comparingDouble(rr -> -rr.ms()));
        y = text(g, Component.translatable("nestworld_inspector.dims.regions", rs.size(), dr.band()), x, y, HEAD);
        int[] rw = cols(content.w() - 14, 0.10, 0.32, 0.12, 0.14, 0.18, 0.14);
        y = cells(g, x + 10, y, rw, GRAY, "id", tr("dims.col.bounds"), tr("dims.col.chunks"), tr("dims.col.ms"), tr("dims.col.mode"),
                tr("dims.col.entities"));
        int detailH = selectedRegion == Integer.MIN_VALUE ? 0 : 3 * lineH;
        int rows = Math.max(1, (content.bottom() - y - detailH) / lineH);
        int first = Layout.clampScroll(scroll, rs.size(), rows);
        Views.Region sel = null;
        for (int i = first; i < rs.size() && y < content.bottom() - detailH - lineH + 2; i++) {
            Views.Region r = rs.get(i);
            Layout.Rect row = new Layout.Rect(content.x(), y - 1, content.w(), lineH);
            if (r.id() == selectedRegion) { g.fill(row.x(), row.y(), row.right(), row.bottom(), 0xFF482128); sel = r; }
            g.fill(x, y, x + 6, y + 7, GraphMath.regionColor(r.id()));
            y = cells(g, x + 10, y, rw, GraphMath.loadColor(r.ms()), "#" + r.id(), regionBounds(r), regionSize(r), Fmt.f2(r.ms()), tr(r.freeRunning() ? "free" : "barrier"),
                    String.valueOf(r.entities()));
            final int id = r.id();
            clickRows.add(new Object[] {row, (Runnable) () -> selectedRegion = id});
        }
        if (sel == null) for (Views.Region r : rs) if (r.id() == selectedRegion) sel = r;
        if (sel != null) {
            int dy = content.bottom() - detailH + 2;
            dy = text(g, Component.translatable("nestworld_inspector.dims.detail", sel.id(), sel.minCX() << 4, sel.minCZ() << 4,
                    (sel.maxCX() << 4) + 15, (sel.maxCZ() << 4) + 15), x, dy, HEAD);
            if (m.op() >= 2 && "minecraft:overworld".equals(selectedDim)) {
                Layout.Rect btn = new Layout.Rect(x, dy - 1, font.width(Component.translatable("nestworld_inspector.goto")) + 8, lineH);
                g.fill(btn.x(), btn.y(), btn.right(), btn.bottom(), 0xFF65272D);
                text(g, Component.translatable("nestworld_inspector.goto"), x + 4, dy, WHITE);
                final int id = sel.id();
                clickRows.add(new Object[] {btn, (Runnable) () -> command("nestworld goto region " + id)});
            }
        }
    }

    private void command(String cmd) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.connection != null) {
            mc.player.connection.sendCommand(cmd);
            onClose();
        }
    }

    // ------------------------------------------------------------------ mods

    private void mods(GuiGraphics g, InspectorModel m, int mx, int my) {
        Views.Mods d = m.mods();
        int x = content.x() + 2, y = content.y() + 2;
        if (d == null) {
            text(g, Component.translatable("nestworld_inspector.waiting_data"), x, y, GRAY);
            return;
        }
        if (d.warming()) {
            y = text(g, Component.translatable("nestworld_inspector.mods.warming"), x, y, GRAY);
        } else {
            y = text(g, Component.translatable("nestworld_inspector.mods.window", d.seconds(), Fmt.f1(d.mainTickMs())), x, y, HEAD);
        }
        List<Layout.Rect> cols = Layout.columns(new Layout.Rect(content.x(), y, content.w(), content.bottom() - y), 3, 8);
        rowsColumn(g, cols.get(0), Component.translatable("nestworld_inspector.mods.main_mod"), d.mainMods(), true);
        rowsColumn(g, cols.get(1), Component.translatable("nestworld_inspector.mods.main_type"), d.mainTypes(), true);
        Layout.Rect c = cols.get(2);
        int cy = text(g, fit(tr("mods.hot"), c.w() - 2), c.x(), c.y(), HEAD);
        for (Views.Hot h : d.hot()) {
            if (cy > c.y() + c.h() / 2) break;
            String s = Fmt.dim(h.dim()) + " " + h.cx() + "," + h.cz() + "  " + Fmt.f1(h.ms()) + " ms";
            boolean canTp = m.op() >= 2 && "minecraft:overworld".equals(h.dim());
            String tp = tr("goto_short");
            cy = text(g, fit(s, c.w() - 4 - (canTp ? font.width(tp) + 8 : 0)), c.x() + 2, cy, WHITE);
            if (canTp) {
                Layout.Rect btn = new Layout.Rect(c.right() - font.width(tp) - 6, cy - lineH - 1, font.width(tp) + 6, lineH);
                g.fill(btn.x(), btn.y(), btn.right(), btn.bottom(), 0xFF65272D);
                g.drawString(font, tp, btn.x() + 3, btn.y() + 1, WHITE, false);
                clickRows.add(new Object[] {btn, (Runnable) () -> command("nestworld goto chunk " + h.cx() + " " + h.cz())});
            }
        }
        cy += 4;
        cy = text(g, fit(tr("mods.all"), c.w() - 2), c.x(), cy, HEAD);
        List<Views.Row> all = new ArrayList<>();
        for (Views.Row r : d.allBlockEntity()) all.add(new Views.Row(r.key() + " (" + tr("pins.kind.be") + ")", r.ms(), r.share(), r.count()));
        for (Views.Row r : d.allEntity()) all.add(new Views.Row(r.key() + " (" + tr("pins.kind.entity") + ")", r.ms(), r.share(), r.count()));
        all.sort(Comparator.comparingDouble(r -> -r.ms()));
        for (Views.Row r : all) {
            if (cy > c.bottom() - lineH) break;
            cy = text(g, fit(r.key() + "  " + Fmt.f1(r.ms() / 1000f) + " s", c.w() - 4), c.x() + 2, cy, GRAY);
        }
    }

    private void rowsColumn(GuiGraphics g, Layout.Rect c, Component title, List<Views.Row> rows, boolean share) {
        int y = text(g, fit(title.getString(), c.w() - 2), c.x(), c.y(), HEAD);
        if (rows.isEmpty()) y = text(g, fit(tr("mods.none"), c.w() - 4), c.x() + 2, y, GRAY);
        float maxMs = 0;
        for (Views.Row r : rows) maxMs = Math.max(maxMs, r.ms());
        int n = Math.max(1, (c.bottom() - y) / lineH);
        int first = Layout.clampScroll(scroll, rows.size(), n);
        for (int i = first; i < rows.size() && y < c.bottom() - lineH + 2; i++) {
            Views.Row r = rows.get(i);
            if(pointerX>=c.x() && pointerX<c.right() && pointerY>=y && pointerY<y+lineH)tip=r.key()+" · "+Fmt.f2(r.ms())+" ms";
            int bar = maxMs <= 0 ? 0 : (int) (r.ms() / maxMs * (c.w() - 4));
            g.fill(c.x(), y - 1, c.x() + bar, y + lineH - 2, 0x60BD303A);
            String val = share ? Fmt.pct(r.share()) + "  " + Fmt.f1(r.ms()) + " ms" : Fmt.f1(r.ms()) + " ms";
            g.drawString(font, fit(r.key(), c.w() - font.width(val) - 8), c.x() + 2, y, WHITE, false);
            g.drawString(font, val, c.right() - font.width(val) - 2, y, WHITE, false);
            y += lineH;
        }
    }

    // ------------------------------------------------------------------ memory

    private void memory(GuiGraphics g, InspectorModel m) {
        Views.Overview o = m.overview();
        int x = content.x(), y = content.y(), w = content.w();
        if (o == null) {
            text(g, fit(tr("waiting_data"), w-136), x, y+4, MUTED);
            return;
        }
        var heap = o.heap();
        boolean stale = m.interrupted(System.currentTimeMillis());
        boolean fixed = heap.afterGcHeapOnly();
        boolean pressure = o.alerts().stream().anyMatch(a -> a.key().equals("containerPressure"));
        boolean trend = o.alerts().stream().anyMatch(a -> a.key().equals("heapTrend"));
        int accent = stale ? MUTED : GraphMath.heapColor(heap.usedMb(), heap.maxMb());
        String title = "Java Heap  "+Fmt.pct(heap.fraction());
        if (stale) title = tr("ui.last")+"  "+title;
        text(g,fit(title,w-137),x+2,y+4,stale ? AMBER : accent);
        y+=19;
        g.fill(x,y,x+w,y+3,InkButton.EDGE);
        if (Float.isFinite(heap.fraction()))
            g.fill(x,y,x+Math.round(w*Math.min(1,heap.fraction())),y+3,accent);
        y+=7;

        String used = tr("ui.used")+"  "+Fmt.memory(heap.usedMb(),heap.maxMb());
        String committed = tr("ui.allocated")+"  "+Fmt.memory(heap.committedMb(),-1);
        y=memoryRow(g,y,used,committed,WHITE,tr("mem.usageHelp"));
        if (fixed) {
            String last = heap.afterGcMb()<0 ? tr("mem.noGc") : Fmt.memory(heap.afterGcMb(),-1);
            if (heap.afterGcAgeMs()>=0)
                last+="  ·  "+Component.translatable("nestworld_inspector.mem.ago",Fmt.duration(heap.afterGcAgeMs()/1000)).getString();
            y=memoryRow(g,y,tr("dash.gc")+"  "+last,trend ? tr("mem.rising") : "",
                    trend ? AMBER : WHITE,tr("mem.gcHelp"));
        } else {
            y=memoryRow(g,y,tr("mem.legacy"),"",AMBER,tr("mem.legacyHelp"));
        }
        if (heap.nonHeapUsedMb()>=0 || heap.rssMb()>=0) {
            y=memoryRow(g,y,tr("mem.nonHeap")+"  "+Fmt.memory(heap.nonHeapUsedMb(),-1),
                    tr("mem.rss")+"  "+Fmt.memory(heap.rssMb(),-1),WHITE,tr("mem.processHelp"));
        }
        if (heap.containerUsedMb()>=0 || heap.containerLimitMb()>0 || pressure) {
            String container = tr("mem.container")+"  "+Fmt.memory(heap.containerUsedMb(),heap.containerLimitMb());
            String cache = heap.containerInactiveFileMb()<0 ? "" : tr("mem.cache")+"  "+Fmt.memory(heap.containerInactiveFileMb(),-1);
            if (pressure) container=tr("mem.pressure")+"  "+Fmt.memory(heap.containerUsedMb(),heap.containerLimitMb());
            int workingSet=heap.workingSetEstimateMb();
            String estimate=workingSet<0 ? "" : tr("mem.workingSet")+"  ~"+Fmt.memory(workingSet,heap.containerLimitMb());
            String help=tr("mem.containerHelp");
            boolean showEstimate=workingSet>=0 && content.h()>=220;
            y=memoryRow(g,y,container,cache,pressure ? BAD : WHITE,showEstimate || estimate.isEmpty() ? help : estimate+"\n"+help);
            if (showEstimate) {
                String pct=heap.containerLimitMb()>0 ? Fmt.pct((float) workingSet / heap.containerLimitMb()) : "";
                y=memoryRow(g,y,estimate,pct,pressure ? BAD : MUTED,help);
            }
        }
        String gc=Component.translatable("nestworld_inspector.mem.gc",counter(heap.gcCount()),counter(heap.oldGcCount()),
                heap.gcPauseMsTotal()<0 ? "—" : Fmt.f1(heap.gcPauseMsTotal()/1000f)).getString();
        y=memoryRow(g,y,gc,"",MUTED,tr("mem.pauseHelp"))+3;

        Views.History history=m.history(tier);
        int gh=(content.bottom()-y-4)/2;
        graph(g,history==null ? new float[0] : history.get("heapUsedMb"),null,x,y,w,gh,heap.maxMb(),
                Component.translatable("nestworld_inspector.graph.heap_used"),Plot.HEAP);
        String after = fixed ? tr("graph.after_gc") : tr("mem.pools");
        if (!fixed && heap.legacyPoolSumMb()>=0) after+="   "+Fmt.memory(heap.legacyPoolSumMb(),-1);
        graph(g,history==null ? new float[0] : history.get("heapAfterGcMb"),null,x,y+gh+4,w,gh,
                fixed ? heap.maxMb() : -1,Component.literal(after),fixed ? Plot.HEAP : Plot.POOLS);
    }

    private static String counter(long n) { return n<0 ? "—" : Long.toString(n); }

    private int memoryRow(GuiGraphics g, int y, String left, String right, int color, String help) {
        int w=content.w()-6, x=content.x()+3;
        int rw=right.isEmpty() ? 0 : Math.min(w/2,font.width(right)+7);
        text(g,fit(left,w-rw),x,y,color);
        if (rw>0) {
            String r=fit(right,rw-7);
            text(g,r,x+w-font.width(r),y,color);
        }
        if (pointerX>=x && pointerX<x+w && pointerY>=y && pointerY<y+lineH)
            tip=left+(right.isEmpty() ? "" : "\n"+right)+"\n"+help;
        return y+lineH;
    }

    // ------------------------------------------------------------------ pins

    private boolean supportsPosition(boolean remove) {
        if (model().protocol()>=2) return model().may("pinPos");
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.getCommands().findNode(List.of("nestworld","bepolicy",
                remove ? "unpinpos" : "pinpos","pos")) != null;
    }

    private void confirmPosition(String dim, Views.Be block, boolean remove) {
        Minecraft mc = Minecraft.getInstance();
        var pos = net.minecraft.core.BlockPos.of(block.pos());
        var connection = mc.getConnection();
        var level = mc.level;
        if (level == null || !dim.equals(level.dimension().location().toString())) return;
        String cmd = "nestworld bepolicy " + (remove ? "unpinpos " : "pinpos ")
                + pos.getX()+" "+pos.getY()+" "+pos.getZ();
        mc.setScreen(new net.minecraft.client.gui.screens.ConfirmScreen(ok -> {
            mc.setScreen(this);
            if (!ok) return;
            if (mc.getConnection() != connection || mc.level != level || model().op() < 4
                    || model().state() != InspectorModel.State.READY || !supportsPosition(remove)
                    || !level.hasChunkAt(pos) || level.getBlockEntity(pos) == null
                    || !block.type().equals(String.valueOf(net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE
                            .getKey(level.getBlockEntity(pos).getType())))) {
                if (mc.player != null) mc.player.displayClientMessage(Component.translatable("nestworld_inspector.machines.changed"),false);
                onClose();
                return;
            }
            if (model().interrupted(System.currentTimeMillis())) return;
            if (model().protocol()>=2) model().pinPosition(dim,pos.getX(),pos.getY(),pos.getZ(),block.type(),remove);
            else command(cmd);
        }, Component.translatable(remove ? "nestworld_inspector.machines.release" : "nestworld_inspector.machines.confirm"),
           Component.literal(block.type()+" · "+dim+" · "+pos.toShortString()+(model().protocol()>=2?"":"  /"+cmd))));
    }

    private Component radiusLabel() {
        return Component.translatable("nestworld_inspector.machines.radius", Machines.radius);
    }

    private void machines(GuiGraphics g, InspectorModel m, int mx, int my) {
        int x = content.x()+2, y = content.y()+24, w = content.w()-4;
        Views.Near near = Machines.source;
        if (near == null || near.r() != Machines.radius) {
            text(g, tr("waiting_data"), x, y, GRAY);
            return;
        }
        List<Views.Be> list = Machines.filtered();
        String summary = list.size() + "/" + Machines.rows.size() + "   " + tr("machines.local") + Machines.local;
        y = text(g, fit(summary, w), x, y, WHITE);
        if (near.truncated()) y = text(g, fit(tr("machines.partial"), w), x, y, HEAD);
        boolean allowPin = m.op() >= 4 && supportsPosition(false);
        boolean allowUnpin = m.op() >= 4 && supportsPosition(true);
        int tableW = w - (allowPin || allowUnpin ? 68 : 0);
        boolean wide = tableW >= 460;
        int[] widths = wide ? cols(tableW,.39,.14,.22,.25) : cols(tableW,.45,.18,.37);
        y = cells(g,x,y,widths,HEAD,tr("machines.block"),tr("machines.domain"),"X  Y  Z",tr("pins.col.why"));
        int n = Math.max(0,(content.bottom()-y-lineH*2)/lineH);
        scroll = Layout.clampScroll(scroll,list.size(),n);
        String hover = "";
        for (int i=scroll; i<list.size() && i<scroll+n; i++) {
            Views.Be b = list.get(i);
            var pos = net.minecraft.core.BlockPos.of(b.pos());
            String why = b.reason()==10 ? tr("machines.missing") : tr("reason."+Views.reasonKey(b.reason()));
            Layout.Rect row = new Layout.Rect(x,y-1,w,lineH);
            boolean over = row.contains(mx,my);
            if (over || i%2==0) g.fill(x,y-1,x+w,y+lineH-1,over ? 0xFF482128 : 0xFF222227);
            int color = Machines.unknown(b) ? GRAY : b.reason()==7 ? 0xFFFF77DD : b.domain()==Views.NONE ? 0xFF6AC5FF : GOOD;
            y = cells(g,x+1,y,widths,color,b.type(),Machines.domain(b),pos.toShortString(),why);
            if (over) hover = b.type()+"  ·  "+why;
            boolean remove = b.reason() == 5;
            if (!Machines.unknown(b) && (remove ? allowUnpin : allowPin && b.domain() != Views.NONE)) {
                Layout.Rect button = new Layout.Rect(x+tableW,y-lineH-1,67,lineH);
                g.fill(button.x(),button.y(),button.right(),button.bottom(),button.contains(mx,my) ? 0xFFAC3037 : 0xFF482128);
                text(g,fit(tr(remove ? "machines.unpin" : "machines.pin"),63),button.x()+2,button.y()+1,WHITE);
                clickRows.add(new Object[]{button,(Runnable) () -> confirmPosition(near.dim(),b,remove)});
            }
            int sep = b.type().indexOf(':');
            if (m.canWrite() && sep>0) clickRows.add(new Object[]{new Layout.Rect(x,row.y(),tableW,lineH),(Runnable) () -> {
                select(4);
                if (pinBox != null) pinBox.setValue(b.type().substring(0,sep));
            }});
        }
        scrollBar(g,content.bottom()-2*lineH-n*lineH,n*lineH,scroll,list.size(),n);
        if (list.isEmpty()) text(g, tr("machines.empty"),x,y,GRAY);
        text(g,fit(hover,w),x,content.bottom()-2*lineH,WHITE);
        text(g,fit(tr(m.canWrite() ? "machines.action" : "machines.help"),w),x,content.bottom()-lineH,HEAD);
    }

    private void pins(GuiGraphics g, InspectorModel m, int mx, int my) {
        String detail = "";
        Views.Pins p = m.pins();
        int x = content.x() + 2, y = content.y() + 2;
        text(g,fit(tr("ui.pinHelp"),content.w()-184),x,y,HEAD);
        y+=19;
        if (p == null) {
            text(g, Component.translatable("nestworld_inspector.waiting_data"), x, y, GRAY);
            return;
        }
        if (!p.error().isEmpty()) y = text(g, p.error(), x, y, BAD);
        List<Object[]> rows = new ArrayList<>();   // {kind, Pin}
        for (Views.Pin pin : p.mods()) rows.add(new Object[] {"mod", pin});
        for (Views.Pin pin : p.blockEntities()) rows.add(new Object[] {"be", pin});
        for (Views.Pin pin : p.entities()) rows.add(new Object[] {"entity", pin});
        y = text(g, fit(Component.translatable("nestworld_inspector.pins.header", p.mods().size(), p.blockEntities().size(),
                p.entities().size(), p.positionPins()).getString(), content.w() - 4), x, y, HEAD);
        String needle=pinFilter.strip().toLowerCase(java.util.Locale.ROOT);
        rows.removeIf(r->!r[1].toString().toLowerCase(java.util.Locale.ROOT).contains(needle));
        int[] pw = cols(content.w() - 52, 0.12, 0.38, 0.19, 0.31);
        y = cells(g, x, y, pw, GRAY, tr("pins.col.kind"), tr("pins.col.id"), tr("pins.col.origin"), tr("pins.col.why"));
        int bottom = content.bottom() - (m.canWrite() ? 22 : 0) - lineH;
        int n = Math.max(1, (bottom - y) / lineH);
        int first = Layout.clampScroll(scroll, rows.size(), n);
        for (int i = first; i < rows.size() && y < bottom - lineH + 2; i++) {
            String kind = (String) rows.get(i)[0];
            Views.Pin pin = (Views.Pin) rows.get(i)[1];
            String why = !pin.session().isEmpty() ? pin.session() : pin.auto().isEmpty() ? "" : "auto: " + pin.auto();
            boolean hovered=my>=y-1 && my<y+lineH-1 && mx>=x && mx<content.right();
            String reason=tr(pin.inspectorOwned()?"ui.manual":!pin.session().isEmpty()?"ui.guard":!pin.auto().isEmpty()?"ui.auto":pin.origin().contains("world")?"ui.world":"ui.config");
            if(hovered) {
                detail=pin.id()+" · "+reason;
                tip=detail+"\n"+why+(pin.inspectorOwned()?"":"\n"+tr("ui.protected"));
            }
            if(hovered || i%2==0)g.fill(x,y-1,content.right(),y+lineH-1,hovered?0xFF422329:0xFF222227);
            cells(g,x+1,y+1,pw,pin.inspectorOwned()?MINT:WHITE,tr("pins.kind."+kind),pin.id(),pin.origin(),reason);
            if (m.canWrite() && pin.inspectorOwned()) {
                String rm = Component.translatable("nestworld_inspector.pins.remove").getString();
                Layout.Rect btn = new Layout.Rect(content.right() - font.width(rm) - 8, y - 1, font.width(rm) + 6, lineH);
                g.fill(btn.x(), btn.y(), btn.right(), btn.bottom(), 0x80804040);
                g.drawString(font, rm, btn.x() + 3, btn.y() + 1, WHITE, false);
                final String id = pin.id();
                clickRows.add(new Object[] {btn, (Runnable) () -> m.pinSession(id, false)});
            }
            y += lineH;
        }
        scrollBar(g,bottom-n*lineH,n*lineH,first,rows.size(),n);
        text(g,fit(detail,content.w()-4),x,bottom,WHITE);
    }

    // ------------------------------------------------------------------ addons (+ execution domains)

    private void rawAddons(GuiGraphics g, InspectorModel m) {
        List<String> lines = new ArrayList<>();
        lines.add("§e" + Component.translatable("nestworld_inspector.addons.domains").getString());
        for (String s : m.domains()) lines.add("  " + s);
        CompoundTag a = m.addons();
        if (a == null) {
            lines.add(Component.translatable("nestworld_inspector.waiting_data").getString());
        } else {
            CompoundTag sec = a.getCompound("sections");
            List<String> ids = new ArrayList<>(sec.getAllKeys());
            java.util.Collections.sort(ids);
            lines.add("§e" + Component.translatable("nestworld_inspector.addons.sections", ids.size(), a.getInt("hidden"),
                    Fmt.f1(a.getFloat("tookMs"))).getString());
            if (ids.isEmpty()) lines.add("  " + Component.translatable("nestworld_inspector.addons.none").getString());
            for (String id : ids) {
                lines.add("§b" + id);
                for (String l : NbtText.lines(sec.getCompound(id), 200)) lines.add("  " + l);
            }
        }
        int x = content.x() + 2, y = content.y() + 20;
        int n = Math.max(1, (content.bottom() - y) / lineH);
        int first = Layout.clampScroll(scroll, lines.size(), n);
        for (int i = first; i < lines.size() && y < content.bottom() - lineH + 2; i++) {
            if(pointerY>=y && pointerY<y+lineH)tip=lines.get(i);
            y = text(g, fit(lines.get(i), content.w() - 4), x, y, WHITE);
        }
    }

    // ------------------------------------------------------------------ why it dropped

    private int wrap(GuiGraphics g,String value,int x,int y,int w,int color) {
        for (var line:font.split(Component.literal(value),w)) {
            g.drawString(font,line,x,y,color,false);
            y+=11;
        }
        return y;
    }

    private void listCard(GuiGraphics g,int x,int y,int w,int h,String title,String subtitle,int color,Runnable action) {
        Layout.Rect r=new Layout.Rect(x,y,w,h-3);
        boolean hover=r.contains(pointerX,pointerY);
        InkButton.box(g,x,y,w,h-3,hover?0xFF382026:0xFF242429);
        g.fill(x+1,y+3,x+3,y+h-6,color);
        text(g,fit(title,w-14),x+8,y+4,WHITE);
        text(g,fit(subtitle,w-14),x+8,y+16,color);
        if (hover) tip=title+" · "+subtitle;
        if (action!=null) clickRows.add(new Object[]{r,action});
    }

    private static String metric(List<String> lines,String prefix,String key) {
        for (String l:lines) if(l.stripLeading().startsWith(prefix))
            for(String token:l.split("\\s+")) if(token.startsWith(key+"=")) return token.substring(key.length()+1);
        return "—";
    }

    private void addons(GuiGraphics g,InspectorModel m) {
        if (raw) {rawAddons(g,m);return;}
        int x=content.x(),y=content.y()+23,w=content.w();
        var a=m.addons();
        var ds=m.domains();
        List<String[]> cards=new ArrayList<>();
        cards.add(new String[]{tr("ui.main"),tr("ui.mean")+" "+metric(ds,"MAIN mspt","mean")+" ms   ·   P95 "+metric(ds,"MAIN mspt","p95")+" ms"});
        cards.add(new String[]{tr("ui.work"),tr("ui.workers")+" "+metric(ds,"keyed pool","workers")+"   ·   "+tr("ui.jobs")+" "+metric(ds,"keyed pool","jobs")});
        cards.add(new String[]{tr("ui.queue"),tr("ui.pending")+" "+metric(ds,"domains ","pending")+"   ·   "+tr("ui.blocked")+" "+metric(ds,"domains ","awaitsBlocked")});
        if(a!=null) {
            var sections=a.getCompound("sections");
            for(String id:new java.util.TreeSet<>(sections.getAllKeys())) {
                var info=sections.getCompound(id).getCompound("addon");
                String status=info.contains("ae2Pinned") ? tr(info.getBoolean("ae2Pinned")?"ui.aeMain":"ui.aeFree") : tr("ui.report");
                cards.add(new String[]{id.equals("report.ae2.netdiag")?"Applied Energistics 2":id,status});
            }
        }
        int nc=w>=440?2:1, cw=(w-4*(nc-1))/nc;
        int n=Math.max(1,(content.bottom()-y-24)/33), count=(cards.size()+nc-1)/nc;
        scroll=Layout.clampScroll(scroll,count,n);
        for(int i=scroll*nc;i<Math.min(cards.size(),(scroll+n)*nc);i++) {
            var v=cards.get(i);
            listCard(g,x+i%nc*(cw+4),y+33*(i/nc-scroll),cw,33,v[0],v[1],i<3?MUTED:MINT,()->{raw=true;scroll=0;rebuildWidgets();});
        }
        scrollBar(g,y,n*33,scroll,count,n);
        if (a!=null) wrap(g,tr("ui.onlyReports"),x,Math.min(content.bottom()-23,y+count*33+5),w,GRAY);
    }

    private void drops(GuiGraphics g,InspectorModel m) {
        var s=m.spikes();
        int x=content.x(),y=content.y()+3,w=content.w();
        if(s==null){text(g,tr("waiting_data"),x,y,GRAY);return;}
        var list=new ArrayList<>(s.ticks());
        if(sortByCost) list.sort(Comparator.comparingDouble(t->-t.ms()));
        text(g,fit(tr("ui.events")+"  > "+s.thresholdMs()+" ms   ·   "+list.size(),w-90),x,y,WHITE);
        y+=19;
        if(list.isEmpty()){text(g,tr("drops.none"),x,y,GOOD);return;}
        int side=w>=430?w/3:0, main=w-side-(side>0?7:0);
        int n=Math.max(1,(content.bottom()-y)/33);
        scroll=Layout.clampScroll(scroll,list.size(),n);
        var chosen=list.stream().filter(t->t.tick()==selectedTick).findFirst().orElse(list.get(0));
        for(int i=scroll;i<Math.min(scroll+n,list.size());i++){
            var t=list.get(i);
            String top=t.top().isEmpty()?"—":t.top()+"  "+t.topMs()+" ms";
            String title=HMS.format(Instant.ofEpochMilli(t.time()))+"    #"+t.tick()+"     "+Fmt.f1(t.ms())+" ms";
            listCard(g,x,y,main,33,title,tr("ui.second")+"  "+top,t==chosen?HEAD:t.ms()>=100?AMBER:MUTED,()->selectedTick=t.tick());
            if(pointerY>=y && pointerY<y+31 && pointerX>=x && pointerX<x+main)
                tip=title+"\n"+tr("ui.second")+" "+top+"\n"+tr("ui.context")+"\n"+t.phase()+" "+Fmt.f1(t.phaseMs())+" ms   GC "+t.gcMs()+" ms";
            y+=33;
        }
        if(side>0){
            int xx=content.right()-side, yy=content.y()+22;
            panel(g,xx,yy,side,content.bottom()-yy,INK);
            xx+=6; yy+=7;
            yy=text(g,"#"+chosen.tick()+"  ·  "+Fmt.f1(chosen.ms())+" ms",xx,yy,HEAD);
            yy=wrap(g,tr("ui.second")+" "+chosen.top()+" "+chosen.topMs(),xx,yy+4,side-12,WHITE);
            yy=wrap(g,tr("ui.context"),xx,yy+5,side-12,AMBER);
            if(!chosen.dim().isEmpty())yy=wrap(g,Fmt.dim(chosen.dim())+" · "+chosen.phase()+" "+Fmt.f1(chosen.phaseMs())+" ms",xx,yy+5,side-12,MUTED);
            if(!chosen.gc().isEmpty())wrap(g,"GC "+chosen.gc()+" "+chosen.gcMs()+" ms",xx,yy+4,side-12,MUTED);
        }
        scrollBar(g,content.y()+22,n*33,scroll,list.size(),n);
    }

    private void option(String label,int x,int y,int w,Runnable action,boolean primary){
        InkButton button=new InkButton(Component.literal(label),b->action.run()).bounds(x,y,w,17);
        if(primary)button.primary();
        addRenderableWidget(button);
    }

    private void settingsWidgets(InspectorModel m) {
        int x=content.x(), y=content.y(), w=content.w(), bottom=content.bottom();
        if(!typed){
            option(tr("tab.pins"),x,bottom-18,100,()->select(4),true);
            option(tr("tab.machines"),x+104,bottom-18,108,()->select(7),false);
            return;
        }
        if(selectedKey==null) {
            option(tr("refresh"),x+w-80,y,80,()->lastRequest[8]=0,false);
            return;
        }
        option(tr("ui.back"),x,y,64,()->select(8),false);
        var key=selectedKey;
        var modes=InspectorModel.strings(key,"modes");
        if(key.getBoolean("readOnly") || modes.isEmpty() || !m.may("settings.apply"))return;
        int editY=bottom-41;
        option(tr("ui."+scope),x,editY,105,()->{
            if(modes.size()>1){scope=scope.equals("session")?"persistent":"session"; rebuildWidgets();}
        },false);
        List<String> values="bool".equals(key.getString("type"))?List.of("true","false"):InspectorModel.strings(key,"enum");
        if(values.isEmpty()){
            valueBox=new EditBox(font,x+111,editY+1,w-114,15,Component.literal(key.getString("key")));
            valueBox.setMaxLength(256);
            valueBox.setValue(draft);
            valueBox.setResponder(v->draft=v);
            addRenderableWidget(valueBox);
        }else{
            option(displayValue(draft),x+109,editY,w-109,()->{
                draft=values.get((values.indexOf(draft)+1)%values.size());
                rebuildWidgets();
            },false);
        }
        int bw=(w-6)/3;
        if(m.supports("settings.validate"))option(tr("ui.check"),x,bottom-18,bw,()->submit("validate"),false);
        if(m.may("settings.reset"))option(tr("ui.reset"),x+bw+3,bottom-18,bw,()->submit("reset"),false);
        option(tr("ui.apply"),x+2*bw+6,bottom-18,bw,()->submit("apply"),true);
    }

    private String displayValue(String value){
        return value.equals("true")?tr("ui.on"):value.equals("false")?tr("ui.off"):value;
    }

    private void submit(String action) {
        var m=model();
        var key=selectedKey;
        var settings=m.settings();
        String value=draft, mode=scope;
        long revision=selectedRevision;
        var connection=minecraft.getConnection();
        Runnable send=()->{
            if(connection!=minecraft.getConnection() || m.settings()!=settings || m.interrupted(System.currentTimeMillis())
                    || !m.change(action,key,value,mode,revision)){
                m.localError(tr("ui.badEdit"));
                m.listSettings();
                select(8);
                return;
            }
            if(!action.equals("validate"))select(8);
        };
        if(action.equals("validate")){send.run();return;}
        String dest=action.equals("reset")?tr("ui.reset")+" "+key.getString("default"):displayValue(value);
        String prompt=key.getString("key")+"   "+displayValue(key.getString("value"))+" → "+dest+" · "+tr("ui."+mode)
                +" · "+tr(key.getBoolean("restartOnly")?"ui.restart":"ui.now");
        minecraft.setScreen(new net.minecraft.client.gui.screens.ConfirmScreen(ok->{
            minecraft.setScreen(this);
            if(ok)send.run();
        },Component.literal(tr("ui."+action)),Component.literal(prompt)));
    }

    private String settingName(CompoundTag key) {
        String k="nestworld.setting."+key.getString("key");
        return net.minecraft.client.resources.language.I18n.exists(k)?Component.translatable(k).getString():key.getString("key");
    }

    private void settings(GuiGraphics g,InspectorModel m){
        int x=content.x(),y=content.y()+4,w=content.w();
        if(!typed) {
            y=text(g,tr("ui.legacy"),x,y,HEAD);
            wrap(g,tr("ui.legacyHelp"),x,y+6,w,WHITE);
            return;
        }
        var data=m.settings();
        if(data==null){text(g,tr("waiting_data"),x,y,GRAY);return;}
        if(selectedKey==null){
            var keys=data.getList("keys",10);
            text(g,fit(tr("ui.server")+"  ·  "+keys.size(),w-85),x,y,WHITE);
            int nc=w>=500?2:1,cw=(w-5*(nc-1))/nc;
            y+=19;
            int count=(keys.size()+nc-1)/nc,n=Math.max(1,(content.bottom()-y)/33);
            scroll=Layout.clampScroll(scroll,count,n);
            for(int i=scroll*nc;i<Math.min(keys.size(),(scroll+n)*nc);i++) {
                var k=keys.getCompound(i);
                String status=tr(k.getBoolean("readOnly")?"ui.read":k.getBoolean("restartOnly")?"ui.restart":"ui.now");
                String value=displayValue(k.getString("value"))+(k.contains("pending")?" → "+displayValue(k.getString("pending")):"");
                listCard(g,x+i%nc*(cw+5),y+33*(i/nc-scroll),cw,33,settingName(k),value+"   ·   "+status,
                        k.getBoolean("readOnly")?GRAY:k.getBoolean("restartOnly")?AMBER:MINT,()->{
                    selectedKey=k.copy();selectedRevision=data.getLong("revision");
                    var modes=InspectorModel.strings(k,"modes");
                    scope=modes.contains("session")?"session":"persistent";
                    draft=k.getString("value");scroll=0;rebuildWidgets();
                });
            }
            scrollBar(g,y,n*33,scroll,count,n);
            return;
        }
        var k=selectedKey;
        text(g,fit(settingName(k),w-70),x+70,y,WHITE);
        y+=19;
        List<String> details=new ArrayList<>();
        details.add(k.getString("key")+"   ·   "+tr("ui.source")+" "+k.getString("source"));
        details.add(tr("ui.current")+" "+displayValue(k.getString("value"))+"   ·   "+tr("ui.default")+" "+displayValue(k.getString("default")));
        if(k.contains("pending"))details.add(tr("ui.restart")+"  →  "+displayValue(k.getString("pending")));
        if(k.contains("min")||k.contains("max"))details.add(tr("ui.range")+" "+k.getString("min")+" … "+k.getString("max"));
        details.add(tr(k.getBoolean("restartOnly")?"ui.restart":"ui.now"));
        var unavailable=k.getCompound("unavailable");
        for(String mode:unavailable.getAllKeys()){
            String reason=unavailable.getString(mode);
            if(!reason.equals("restart_only")) details.add(tr("ui."+mode)+" · "+switch(reason){
                case "overridden_by_jvm" -> tr("ui.jvm");
                case "permission" -> tr("ui.read");
                default -> reason;
            });
        }
        details.add(k.getString("desc")); details.add(k.getString("note"));
        var rows=new ArrayList<net.minecraft.util.FormattedCharSequence>();
        for(String d:details)rows.addAll(font.split(Component.literal(d),w-6));
        int n=Math.max(1,(content.bottom()-y-(k.getBoolean("readOnly")?0:44))/12);
        scroll=Layout.clampScroll(scroll,rows.size(),n);
        for(int i=scroll;i<Math.min(rows.size(),scroll+n);i++,y+=12)g.drawString(font,rows.get(i),x+2,y,i==1?MINT:MUTED,false);
    }
}
