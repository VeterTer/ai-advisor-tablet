package dev.aiadvisor.tablet.fan;

import java.util.regex.Pattern;

/** A soundtrack is a local resource identifier, never a URL, file path or executable instruction. */
public final class FanMusic {
    private static final Pattern TRACK=Pattern.compile("[a-z0-9_.-]{1,60}:music(?:_disc)?[./][a-z0-9_.-]+(?:/[a-z0-9_.-]+)*");
    private FanMusic(){}
    public static String select(String value){
        if(value==null||value.length()>166||value.contains(".."))return "";
        return value.equals("vanilla")||TRACK.matcher(value).matches()?value:"";
    }
}
