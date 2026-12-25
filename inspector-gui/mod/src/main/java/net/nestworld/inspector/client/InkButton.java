package net.nestworld.inspector.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

/** Cut corners, one-pixel border and monochrome 7x7 navigation glyphs. */
final class InkButton extends Button {
    static final int RED=0xFFEC383D, EDGE=0xFF35353C, SURFACE=0xFF19191E, DIM=0xFFAAAAB4;
    private static final int[][] GLYPHS={
        {8,28,62,107,42,42,62},{28,99,93,65,93,99,28},{34,42,42,42,107,127,0},
        {42,127,65,93,65,127,42},{62,20,20,62,8,8,8},{8,28,8,107,127,34,62},
        {8,20,20,42,34,73,127},{28,34,93,85,93,34,28},{8,42,127,99,127,42,8},
        {65,34,20,8,20,34,65},{65,97,81,81,73,69,65}
    };
    int icon=-1;
    boolean primary;
    InkButton(Component label, OnPress action) {
        super(0,0,10,10,label,action,DEFAULT_NARRATION);
    }
    InkButton bounds(int x,int y,int w,int h) { setPosition(x,y);setWidth(w);setHeight(h);return this; }
    InkButton icon(int index) {icon=index;return this;}
    InkButton primary() {primary=true;return this;}
    InkButton build(){return this;}
    static void box(GuiGraphics g,int x,int y,int w,int h,int col) {
        if(w<3 || h<3)return;
        g.fill(x+1,y,x+w-1,y+h,col);
        g.fill(x,y+1,x+1,y+h-1,col);
        g.fill(x+w-1,y+1,x+w,y+h-1,col);
    }
    static void glyph(GuiGraphics g,int index,int x,int y,int col) {
        for(int r=0;r<7;r++) for(int c=0;c<7;c++)
            if((GLYPHS[index][r] & (64>>c))!=0) g.fill(x+c,y+r,x+c+1,y+r+1,col);
    }
    @Override public void renderWidget(GuiGraphics g,int mx,int my,float partial) {
        int x=getX(),y=getY(),w=getWidth(),h=getHeight();
        var font=Minecraft.getInstance().font;
        boolean nav=icon>=0 && icon<9, hover=isHoveredOrFocused();
        int fg=active && !hover && nav?DIM:0xFFF4F3F6;
        int bg=!active?0xFF381A20:hover?0xFF38383F:nav?SURFACE:0xFF25252B;
        if(primary && active) bg=hover?0xFFFF5558:0xFFD93036;
        box(g,x,y,w,h,!active?RED:hover?0xFF63636D:bg);
        box(g,x+1,y+1,w-2,h-2,bg);
        if(!active)g.fill(x+1,y+2,x+3,y+h-2,RED);
        boolean compact=nav && w<60;
        if(icon>=0)glyph(g,icon,nav&&!compact?x+7:x+(w-7)/2,y+(h-7)/2,active?fg:0xFFFF6668);
        if(icon==9 || compact)return;
        String s=getMessage().getString();
        int limit=w-(nav?22:6);
        if(font.width(s)>limit)s=font.plainSubstrByWidth(s,Math.max(0,limit-font.width("…")))+"…";
        g.drawString(font,s,nav?x+19:x+(w-font.width(s))/2,y+(h-8)/2,fg,false);
    }
}
