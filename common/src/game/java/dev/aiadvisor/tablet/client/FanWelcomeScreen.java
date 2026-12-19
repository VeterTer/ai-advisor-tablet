package dev.aiadvisor.tablet.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;

/** First-entry consent, accepted by a real player command, never by the model; closing chooses dialogue only. */
public final class FanWelcomeScreen extends Screen {
    private static ClientPacketListener pending;
    private static boolean pendingWorldOption;
    private final ClientPacketListener owner;
    private final boolean worldOption;

    private FanWelcomeScreen(ClientPacketListener owner,boolean worldOption){
        super(Component.translatable("fan.ai_advisor_tablet.welcome"));
        this.owner=owner;
        this.worldOption=worldOption;
    }

    public static void request(boolean worldOption){pending=Minecraft.getInstance().getConnection();pendingWorldOption=worldOption;}

    public static void pump(){
        if(pending==null)return;
        Minecraft mc=Minecraft.getInstance();
        if(mc.getConnection()!=pending){pending=null;return;}
        if(mc.level==null||mc.player==null||mc.screen!=null)return;
        var connection=pending;
        pending=null;
        mc.setScreen(new FanWelcomeScreen(connection,pendingWorldOption));
    }

    @Override protected void init(){
        int span=Math.min(280,width-30),x=(width-span)/2, y=height/2;
        addRenderableWidget(Button.builder(Component.translatable("fan.ai_advisor_tablet.welcome.off"),b->choose("quiet on"))
            .bounds(x,y+34,span,20).build());
        addRenderableWidget(Button.builder(Component.translatable("fan.ai_advisor_tablet.welcome.on"),b->choose("quiet off"))
            .bounds(x,y+59,span,20).build());
        if(worldOption)addRenderableWidget(Button.builder(Component.translatable("fan.ai_advisor_tablet.welcome.world"),b->choose("world on"))
            .bounds(x,y+83,span,20).build());
    }

    private void choose(String command){
        Minecraft mc=Minecraft.getInstance();
        if(mc.getConnection()==owner)owner.sendCommand("aifan "+command);
        mc.setScreen(null);
    }

    @Override public void onClose(){choose("quiet on");}
    @Override public boolean isPauseScreen(){return false;}

    @Override public void render(GuiGraphics g,int mx,int my,float dt){
        int half=Math.min(160,(width-12)/2),y=height/2;
        g.fill(0,0,width,height,0xcf100a1b);
        g.fill(width/2-half,y-75,width/2+half,y+(worldOption?111:86),0xff2b1835);
        g.fill(width/2-half,y-75,width/2+half,y-73,0xfff8a9da);
        g.drawCenteredString(font,title,width/2,y-59,0xfff8a9da);
        g.drawCenteredString(font,Component.translatable("fan.ai_advisor_tablet.welcome.adult"),width/2,y-46,0xffffc884);
        var lines=font.split(Component.translatable(worldOption?"fan.ai_advisor_tablet.welcome.help_world":"fan.ai_advisor_tablet.welcome.help"),Math.max(25,half*2-24));
        int by=y-32;
        for(var line:lines){
            if(by>=y+30)break;
            g.drawCenteredString(font,line,width/2,by,0xffece1f1);
            by+=11;
        }
        super.render(g,mx,my,dt);
    }
}
