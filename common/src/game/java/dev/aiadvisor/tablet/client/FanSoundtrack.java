package dev.aiadvisor.tablet.client;

import dev.aiadvisor.tablet.fan.FanMusic;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import org.lwjgl.glfw.GLFW;

/** Replaces only local Music-category playback and leaves the user's volume settings untouched. */
public final class FanSoundtrack {
    public static final KeyMapping RESTORE=new KeyMapping("key.ai_advisor_tablet.music.restore",
        GLFW.GLFW_KEY_U,"key.categories.ai_advisor_tablet");
    private static ClientPacketListener connection;
    private static ResourceLocation selected;
    private static volatile SimpleSoundInstance track;
    private static boolean activeOnce;
    private static int startGrace;
    private FanSoundtrack(){}

    public static void request(String input){
        var mc=Minecraft.getInstance();
        String accepted=FanMusic.select(input);
        if(accepted.equals("vanilla")){stop(mc);return;}
        if(accepted.isEmpty()||mc.level==null||mc.getConnection()==null)return;
        ResourceLocation resource=ResourceLocation.tryParse(accepted);
        if(resource==null||resource.equals(selected)||!mc.getSoundManager().getAvailableSounds().contains(resource))return;
        stop(mc);
        connection=mc.getConnection();
        selected=resource;
        play(mc);
    }

    private static void play(Minecraft mc){
        mc.getMusicManager().stopPlaying();
        track=SimpleSoundInstance.forMusic(SoundEvent.createVariableRangeEvent(selected));
        activeOnce=false;
        startGrace=60;
        mc.getSoundManager().play(track);
    }

    public static void tick(){
        var mc=Minecraft.getInstance();
        boolean restore=false;
        while(RESTORE.consumeClick())restore=true;
        if(restore||mc.getConnection()!=connection||mc.level==null){stop(mc);return;}
        if(track==null||selected==null)return;
        if(mc.isPaused())return;
        if(mc.getSoundManager().isActive(track)){activeOnce=true;return;}
        if(activeOnce){
            if(mc.getSoundManager().getAvailableSounds().contains(selected))play(mc);else stop(mc);
        }else if(--startGrace<=0)stop(mc);
    }

    public static boolean suppressMusic(SoundInstance original) {
        SoundInstance ours=track;
        return ours!=null&&original!=null&&original!=ours&&original.getSource()==SoundSource.MUSIC;
    }

    private static void stop(Minecraft mc){
        if(track!=null)mc.getSoundManager().stop(track);
        track=null;
        selected=null;
        connection=null;
        activeOnce=false;
        startGrace=0;
    }
}
