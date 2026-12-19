package dev.aiadvisor.tablet.client;

import dev.aiadvisor.tablet.fan.FanDialogue;
import dev.aiadvisor.tablet.fan.JoyMeter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** Cosmetic only; no network packet, setting, or world effect. */
public final class FanPortrait {
    private static final ResourceLocation TEXTURE=ResourceLocation.tryParse("ai_advisor_tablet:textures/gui/rika_happy.png");
    private static JoyMeter meter=new JoyMeter();
    private static ClientPacketListener connection;
    private static long until;

    private FanPortrait() {}

    public static void react(FanDialogue.Mood mood){
        refresh();
        if(connection!=null&&meter.react(mood))until=System.nanoTime()+5_000_000_000L;
    }

    private static void refresh(){
        var current=Minecraft.getInstance().getConnection();
        if(current!=connection){connection=current;meter=new JoyMeter();until=0;}
    }

    public static void render(GuiGraphics g,int right,int top,int bottom){
        refresh();
        long remaining=until-System.nanoTime();
        if(remaining<=0||bottom-top<60)return;
        int x=right-60,y=top+4+(int)Math.min(7,Math.max(0,(remaining-4_700_000_000L)/45_000_000L));
        g.pose().pushPose();
        g.pose().translate(0,0,300);
        g.fill(x-2,y-2,x+50,y+58,0xfff1a2ce);
        g.fill(x-1,y-1,x+49,y+57,0xff30152f);
        g.blit(TEXTURE,x,y,0,0,48,48,48,48);
        g.drawCenteredString(Minecraft.getInstance().font,Component.translatable("fan.ai_advisor_tablet.portrait"),
            x+24,y+48,0xffffdaee);
        g.pose().popPose();
    }
}
