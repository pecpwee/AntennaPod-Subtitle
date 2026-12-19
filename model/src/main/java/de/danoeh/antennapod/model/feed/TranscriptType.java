package de.danoeh.antennapod.model.feed;

import java.util.Locale;

public enum TranscriptType {
    JSON(4, "application/json"),
    VTT(3, "text/vtt"),
    SRT(2, "application/srt"),
    TEXT(1, "text/plain"),
    NONE(0, "");

    public final int priority;
    public final String canonicalMime;

    TranscriptType(int priority, String canonicalMime) {
        this.priority = priority;
        this.canonicalMime = canonicalMime;
    }

    public static TranscriptType fromMime(String type) {
        if (type == null) {
            return NONE;
        }
        int separator = type.indexOf(';');
        String mime = separator < 0 ? type : type.substring(0, separator);
        return switch (mime.trim().toLowerCase(Locale.ROOT)) {
            case "application/json" -> JSON;
            case "text/vtt" -> VTT;
            case "application/srt", "application/srr", "application/x-subrip" -> SRT;
            case "text/plain" -> TEXT;
            default -> NONE;
        };
    }
}
