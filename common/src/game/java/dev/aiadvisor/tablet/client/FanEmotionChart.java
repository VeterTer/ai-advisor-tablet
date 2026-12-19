package dev.aiadvisor.tablet.client;

import dev.aiadvisor.tablet.fan.FanEmotions;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/** A categorical mood plot and an independent relationship trend. Gaps are unknown values. */
final class FanEmotionChart {
    private static final int[] MOOD_COLORS={
        0xffa5b9cb,0xfffbb0e6,0xffff8ec6,0xffffc777,0xffffe086,0xffc69bfa,0xffff867d,0xffb0a4fe
    };
    private static final int MUTED=0xff9bb0c8, AFFINITY=0xffef8cc4, LINES=0xff34465f, BACK=0xff0c1421;
    private FanEmotionChart() {}

    static void draw(GuiGraphics g,Font font,int left,int top,int right,int bottom,int mouseX,int mouseY,
                     List<FanEmotions.Point> points){
        if(points.isEmpty()){
            int y=top+7;
            for(var line:font.split(Component.translatable("fan.ai_advisor_tablet.chart.empty"),Math.max(34,right-left-6))){
                if(y+9>=bottom)break;
                g.drawString(font,line,left+3,y,MUTED,false);
                y+=11;
            }
            return;
        }
        int split=top+(bottom-top)/2;
        if(split-top<24)return;
        chart(g,font,left,top,right,split-2,mouseX,mouseY,points,false);
        chart(g,font,left,split+1,right,bottom,mouseX,mouseY,points,true);
    }

    private static void chart(GuiGraphics g,Font font,int left,int top,int right,int bottom,int mouseX,int mouseY,
                              List<FanEmotions.Point> points,boolean relationship){
        int y0=top+13,y1=bottom-4,x0=left+6,x1=right-7;
        if(y1<=y0||x1<=x0)return;
        int color=relationship?AFFINITY:MOOD_COLORS[0];
        String axis=relationship?"relationship":"mood";
        var title=Component.translatable("fan.ai_advisor_tablet.chart."+axis).getString();
        g.drawString(font,font.plainSubstrByWidth(title,right-left-4),left+2,top+1,color,false);
        g.fill(left,y0-2,right,bottom,BACK);
        int lanes=relationship?FanEmotions.Relationship.values().length:MOOD_COLORS.length;
        for(int level=0;level<lanes;level++){
            int y=y1-(y1-y0)*level/(lanes-1);
            g.hLine(x0,x1,y,LINES);
        }
        int lastX=-1,lastY=0;
        Component tooltip=null;
        for(int i=0;i<points.size();i++){
            var point=points.get(i);
            var v=relationship?point.relationship():point.mood();
            if(v==null){lastX=-1;continue;}
            int x=points.size()==1?(x0+x1)/2:x0+(x1-x0)*i/(points.size()-1);
            int y=y1-(y1-y0)*v.ordinal()/(lanes-1);
            if(relationship&&lastX>=0){
                int px=Math.max(1,x-lastX);
                for(int col=lastX;col<x;col++){
                    int row=lastY+(y-lastY)*(col-lastX)/px;
                    int next=lastY+(y-lastY)*(col+1-lastX)/px;
                    g.vLine(col,Math.min(row,next),Math.max(row,next),AFFINITY);
                }
            }
            g.fill(x-2,y-2,x+3,y+3,relationship?AFFINITY:MOOD_COLORS[v.ordinal()]);
            if(Math.abs(mouseX-x)<=5&&Math.abs(mouseY-y)<=5){
                String key=relationship?point.relationship().key():point.mood().key();
                tooltip=Component.translatable("fan.ai_advisor_tablet."+axis+"."+key);
            }
            lastX=x;lastY=y;
        }
        if(relationship && points.stream().noneMatch(p->p.relationship()!=null)){
            String empty=Component.translatable("fan.ai_advisor_tablet.chart.no_relationship").getString();
            g.drawString(font,font.plainSubstrByWidth(empty,Math.max(1,x1-x0-3)),x0+1,(y0+y1)/2-3,MUTED,false);
        }
        if(tooltip!=null)g.renderTooltip(font,tooltip,mouseX,mouseY);
    }
}
