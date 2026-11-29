package com.andrei1058.bedwars.hmo;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 单条局内消息记录。
 */
public class HmoMessageEntry {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    public enum Category {
        GAME_START,
        GAME_END,
        GAME_EVENT,
        CHAT_TEAM,
        CHAT_SHOUT,
        CHAT_SPECTATOR,
        CHAT_WAITING,
        CHAT_POST_GAME,
        KILL,
        FINAL_KILL,
        BED_BREAK,
        TEAM_ELIMINATED,
        JOIN,
        LEAVE,
        REJOIN,
        SYSTEM
    }

    private final long timestampMillis;
    private final Category category;
    private final String rawText;
    private final String plainText;

    public HmoMessageEntry(long timestampMillis, Category category, String rawText, String plainText) {
        this.timestampMillis = timestampMillis;
        this.category = category == null ? Category.SYSTEM : category;
        this.rawText = rawText == null ? "" : rawText;
        this.plainText = plainText == null ? "" : plainText;
    }

    public String toLogLine(boolean stripColor) {
        String time = TIME_FORMATTER.format(Instant.ofEpochMilli(timestampMillis));
        return "[" + time + "] [" + category.name() + "] " + (stripColor ? plainText : rawText);
    }
}
