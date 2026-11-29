package com.andrei1058.bedwars.hmo;

import com.andrei1058.bedwars.BedWars;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.logging.Level;

/**
 * 负责将单局原始消息写为纯文本/Minecraft格式 .log 文件，以及将多维度计分结果写为 .json 文件。
 */
public final class HmoRecordWriter {

    private static final DateTimeFormatter ISO_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private HmoRecordWriter() {
    }

    public static void writeAll(HmoMatchSession session, HmoConfig config, boolean writeMessages, boolean writeScores) {
        if (session == null || config == null) return;
        if (!writeMessages && !writeScores) return;

        File dir = new File(BedWars.plugin.getDataFolder(), config.getOutputDir());
        if (!dir.exists() && !dir.mkdirs()) {
            BedWars.plugin.getLogger().warning("[HMO] 无法创建记录目录: " + dir.getAbsolutePath());
            return;
        }

        if (writeMessages) {
            writeMessageLog(dir, session, config);
        }
        if (writeScores) {
            writeScoreJson(dir, session, config);
        }
    }

    private static void writeMessageLog(File dir, HmoMatchSession session, HmoConfig config) {
        File file = new File(dir, session.getMatchId() + ".log");
        boolean stripColor = config.isStripColorInLog();
        List<HmoMessageEntry> messages = session.snapshotMessages();

        try (BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {
            writer.write("# MatchId: " + session.getMatchId());
            writer.newLine();
            writer.write("# Arena: " + session.getArenaName() + " (Group: " + session.getArenaGroup() + ")");
            writer.newLine();
            writer.write("# StartTime: " + formatTimestamp(session.getStartTimeMillis()));
            writer.newLine();
            writer.write("# EndTime: " + formatTimestamp(session.getEndTimeMillis()));
            writer.newLine();
            writer.write("# EndReason: " + session.getEndReason());
            writer.newLine();
            if (session.isStartedMidGame()) {
                writer.write("# Note: Started mid-game");
                writer.newLine();
            }
            writer.write("# Messages: " + messages.size());
            writer.newLine();
            writer.write("------------------------------------------------------------");
            writer.newLine();

            for (HmoMessageEntry entry : messages) {
                writer.write(entry.toLogLine(stripColor));
                writer.newLine();
            }
        } catch (IOException ex) {
            BedWars.plugin.getLogger().log(Level.WARNING, "[HMO] 写入局内消息日志失败: " + file.getName(), ex);
        }
    }

    private static void writeScoreJson(File dir, HmoMatchSession session, HmoConfig config) {
        File file = new File(dir, session.getMatchId() + "_score.json");
        JsonObject root = buildScoreJson(session, config);

        try (BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {
            writer.write(GSON.toJson(root));
        } catch (IOException ex) {
            BedWars.plugin.getLogger().log(Level.WARNING, "[HMO] 写入计分 JSON 失败: " + file.getName(), ex);
        }
    }

    public static JsonObject buildScoreJson(HmoMatchSession session, HmoConfig config) {
        JsonObject root = new JsonObject();
        root.addProperty("matchId", session.getMatchId());
        root.addProperty("arena", session.getArenaName());
        root.addProperty("world", session.getWorldName());
        root.addProperty("group", session.getArenaGroup());
        root.addProperty("startedMidGame", session.isStartedMidGame());
        root.addProperty("startTime", formatTimestamp(session.getStartTimeMillis()));
        root.addProperty("endTime", formatTimestamp(session.getEndTimeMillis()));
        root.addProperty("endReason", session.getEndReason());
        if (session.getWinnerTeamName() != null) {
            root.addProperty("winnerTeam", session.getWinnerTeamName());
        } else {
            root.add("winnerTeam", null);
        }

        // 记录本局生效的计分规则快照（直接从会话冻结值读取，避免并发读 YamlConfiguration）
        JsonObject rules = new JsonObject();
        rules.addProperty("bedBreak", session.getRuleBedBreak());
        rules.addProperty("finalKill", session.getRuleFinalKill());
        rules.addProperty("disconnectFinalKill", session.getRuleDisconnectFinalKill());
        rules.addProperty("regularKill", session.getRuleRegularKill());
        rules.addProperty("winnerBonus", session.getRuleWinnerBonus());
        JsonArray orderPtsArray = new JsonArray();
        for (Double pts : session.getAppliedEliminationPoints()) {
            orderPtsArray.add(new JsonPrimitive(pts));
        }
        rules.add("eliminationOrderPoints", orderPtsArray);
        root.add("rules", rules);

        // 队伍团灭先后顺序
        JsonArray elimOrder = new JsonArray();
        for (String teamName : session.getEliminationOrder()) {
            elimOrder.add(new JsonPrimitive(teamName));
        }
        root.add("eliminationOrder", elimOrder);

        // 各队伍总分与各维度分点明细
        JsonArray teamsArray = new JsonArray();
        for (HmoScoreEntry.TeamScore team : session.getSortedTeamScores()) {
            JsonObject teamObj = new JsonObject();
            teamObj.addProperty("team", team.getTeamName());
            teamObj.addProperty("color", team.getColorName());
            teamObj.addProperty("winner", team.isWinner());
            teamObj.addProperty("eliminationOrder", team.getEliminationOrder());
            teamObj.addProperty("placementRank", team.getPlacementRank());
            teamObj.addProperty("totalPoints", round2(team.getTotalPoints()));

            JsonObject breakdown = buildEventBreakdown(team);
            breakdown.addProperty("placementPoints", round2(team.getPlacementPoints()));
            breakdown.addProperty("winnerBonusPoints", round2(team.getWinnerBonusPoints()));
            teamObj.add("breakdown", breakdown);

            JsonArray playersArray = new JsonArray();
            for (HmoScoreEntry.PlayerScore ps : team.getPlayers().values()) {
                JsonObject playerObj = new JsonObject();
                playerObj.addProperty("uuid", ps.getUuid().toString());
                playerObj.addProperty("name", ps.getName());
                playerObj.addProperty("totalPoints", round2(ps.getTotalPoints()));
                playerObj.add("breakdown", buildEventBreakdown(ps));
                playersArray.add(playerObj);
            }
            teamObj.add("players", playersArray);
            teamsArray.add(teamObj);
        }
        root.add("teams", teamsArray);
        return root;
    }

    private static JsonObject buildEventBreakdown(HmoScoreEntry.EventScore score) {
        JsonObject breakdown = new JsonObject();
        breakdown.addProperty("bedBreakCount", score.getBedBreakCount());
        breakdown.addProperty("bedBreakPoints", round2(score.getBedBreakPoints()));
        breakdown.addProperty("finalKillCount", score.getFinalKillCount());
        breakdown.addProperty("finalKillPoints", round2(score.getFinalKillPoints()));
        breakdown.addProperty("disconnectFinalKillCount", score.getDisconnectFinalKillCount());
        breakdown.addProperty("disconnectFinalKillPoints", round2(score.getDisconnectFinalKillPoints()));
        breakdown.addProperty("regularKillCount", score.getRegularKillCount());
        breakdown.addProperty("regularKillPoints", round2(score.getRegularKillPoints()));
        return breakdown;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String formatTimestamp(long millis) {
        if (millis <= 0L) return "";
        return ISO_FORMATTER.format(Instant.ofEpochMilli(millis));
    }
}
