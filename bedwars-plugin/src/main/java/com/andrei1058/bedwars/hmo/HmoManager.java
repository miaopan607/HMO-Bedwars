package com.andrei1058.bedwars.hmo;

import com.andrei1058.bedwars.BedWars;
import com.andrei1058.bedwars.api.arena.GameState;
import com.andrei1058.bedwars.api.arena.IArena;
import com.andrei1058.bedwars.api.arena.team.ITeam;
import com.andrei1058.bedwars.api.language.Language;
import com.andrei1058.bedwars.api.language.Messages;
import com.andrei1058.bedwars.arena.Arena;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * HMO 局内消息记录与自动计分总管理器。
 */
public class HmoManager {

    private final HmoConfig config;
    private final ConcurrentHashMap<String, HmoMatchSession> activeSessions = new ConcurrentHashMap<>();
    // 玩家 UUID -> 所在竞技场 worldName 的并发安全索引，供异步聊天与 Netty 线程无锁查找
    private final ConcurrentHashMap<UUID, String> playerWorldIndex = new ConcurrentHashMap<>();

    public HmoManager() {
        this.config = new HmoConfig();
    }

    public HmoConfig getConfig() {
        return config;
    }

    public void refreshConfiguration() {
        config.refreshCache();
        if (config.isEnabled()) {
            bootstrapRunningArenas();
        }
    }

    public boolean isFeatureEnabled() {
        return config.isEnabled();
    }

    public boolean isRecordingEnabled() {
        return config.isRecordingEnabled();
    }

    public boolean isScoringEnabled() {
        return config.isScoringEnabled();
    }

    public boolean isRecordingActive() {
        return config.isRecordingActive();
    }

    public boolean isScoringActive() {
        return config.isScoringActive();
    }

    public boolean isPacketCaptureActive() {
        return config.isRecordingActive() && config.isCaptureOutboundChatPackets();
    }

    public boolean shouldRecordState(GameState state) {
        if (state == GameState.waiting || state == GameState.starting) {
            return config.isRecordPreGame();
        }
        return true;
    }

    public void setFeatureEnabled(boolean value) {
        config.setFeatureEnabled(value);
        if (value) {
            bootstrapRunningArenas();
        }
    }

    public void setRecordingEnabled(boolean value) {
        config.setRecordingEnabled(value);
        if (value && config.isEnabled()) {
            bootstrapRunningArenas();
        }
    }

    public void setScoringEnabled(boolean value) {
        config.setScoringEnabled(value);
        if (value && config.isEnabled()) {
            bootstrapRunningArenas();
        }
    }

    /**
     * 若在对局进行中才开启功能，为当前正在 playing 的竞技场补建会话与玩家索引（主线程调用）。
     */
    public void bootstrapRunningArenas() {
        for (IArena arena : Arena.getArenas()) {
            if (arena != null && arena.getStatus() == GameState.playing) {
                getOrCreateSession(arena, true);
                indexArenaPlayers(arena);
            }
        }
    }

    public void indexArenaPlayers(IArena arena) {
        if (arena == null) return;
        String world = arena.getWorldName();
        for (Player p : arena.getPlayers()) {
            if (p != null) playerWorldIndex.put(p.getUniqueId(), world);
        }
        for (Player p : arena.getSpectators()) {
            if (p != null) playerWorldIndex.put(p.getUniqueId(), world);
        }
    }

    public void trackPlayer(Player player, IArena arena) {
        if (player == null || arena == null) return;
        playerWorldIndex.put(player.getUniqueId(), arena.getWorldName());
    }

    public void untrackPlayer(Player player) {
        if (player == null) return;
        playerWorldIndex.remove(player.getUniqueId());
    }

    private void clearWorldPlayers(String worldName) {
        if (worldName == null) return;
        playerWorldIndex.entrySet().removeIf(entry -> worldName.equals(entry.getValue()));
    }

    public HmoMatchSession getSession(IArena arena) {
        if (arena == null) return null;
        return activeSessions.get(arena.getWorldName());
    }

    /**
     * 线程安全地按玩家 UUID 获取其当前活跃会话（供异步聊天与 Netty 线程使用）。
     */
    public HmoMatchSession getSessionForPlayer(UUID playerId) {
        if (playerId == null) return null;
        String world = playerWorldIndex.get(playerId);
        return world == null ? null : activeSessions.get(world);
    }

    public HmoMatchSession getOrCreateSession(IArena arena, boolean startedMidGame) {
        if (arena == null) return null;
        return activeSessions.computeIfAbsent(arena.getWorldName(), key -> {
            HmoMatchSession session = new HmoMatchSession(arena, startedMidGame);
            if (arena.getStatus() == GameState.playing) {
                session.snapshotParticipatingTeams(arena);
            }
            indexArenaPlayers(arena);
            return session;
        });
    }

    public int getActiveSessionCount() {
        return activeSessions.size();
    }

    /**
     * 供 PacketInterceptor 在 Netty 线程中回调，补抓所有发往局内聊天栏的系统消息。
     * 仅写入已存在会话，绝不在 Netty 线程触碰非线程安全的 Arena 集合或新建会话。
     */
    public void onOutboundChatPacket(Player player, String rawText, byte position) {
        if (!isPacketCaptureActive() || position == 2) return;
        if (player == null || rawText == null || rawText.isEmpty()) return;

        HmoMatchSession session = getSessionForPlayer(player.getUniqueId());
        if (session == null || !shouldRecordState(session.getCurrentState())) return;
        session.recordMessage(HmoMessageEntry.Category.SYSTEM, rawText, config, true);
    }

    /**
     * 结算并落盘指定竞技场的会话。
     */
    public void finishSession(IArena arena, ITeam winner, String reason, boolean asyncWrite) {
        if (arena == null) return;
        String worldName = arena.getWorldName();
        HmoMatchSession session = activeSessions.remove(worldName);
        clearWorldPlayers(worldName);
        finalizeAndPersist(session, arena, winner, reason, isScoringActive(), asyncWrite);
    }

    /**
     * 按世界名兜底结算并落盘尚未结束的会话（用于 ArenaRestartEvent / ArenaDisableEvent）。
     */
    public void finishSessionByWorldName(String worldName, String reason, boolean asyncWrite) {
        if (worldName == null || worldName.isEmpty()) return;
        HmoMatchSession session = activeSessions.remove(worldName);
        clearWorldPlayers(worldName);
        finalizeAndPersist(session, null, null, reason, isScoringActive(), asyncWrite);
    }

    /**
     * 插件关闭时同步落盘所有尚未结束的会话。
     */
    public void shutdown() {
        List<Map.Entry<String, HmoMatchSession>> remaining = new ArrayList<>(activeSessions.entrySet());
        activeSessions.clear();
        playerWorldIndex.clear();
        for (Map.Entry<String, HmoMatchSession> entry : remaining) {
            HmoMatchSession session = entry.getValue();
            if (session != null && session.getCurrentState() == GameState.restarting) {
                IArena arena = Arena.getArenaByIdentifier(entry.getKey());
                finalizeAndPersist(session, arena, null, "DRAW_OR_FORCED", isScoringActive(), false);
            } else {
                finalizeAndPersist(session, null, null, "SERVER_SHUTDOWN", false, false);
            }
        }
    }

    private void finalizeAndPersist(
            HmoMatchSession session,
            IArena arena,
            ITeam winner,
            String reason,
            boolean applyScoring,
            boolean asyncWrite) {
        if (session == null) return;

        List<HmoScoreEntry.TeamScore> sortedScores = session.finalizeSession(arena, config, winner, reason, applyScoring);
        if (applyScoring && !sortedScores.isEmpty()) {
            if (arena != null && config.isBroadcastSummaryOnEnd()) {
                broadcastSummary(arena, sortedScores);
            }
            if (config.isLogSummaryToConsole()) {
                logSummaryToConsole(session, sortedScores);
            }
        }

        boolean writeLog = session.isRecordingUsed() && session.getMessageCount() > 0;
        boolean writeScoreJson = session.isScoringUsed() && !sortedScores.isEmpty();
        if (!writeLog && !writeScoreJson) return;

        if (asyncWrite && !BedWars.isShuttingDown() && BedWars.plugin.isEnabled()) {
            Bukkit.getScheduler().runTaskAsynchronously(BedWars.plugin,
                    () -> HmoRecordWriter.writeAll(session, config, writeLog, writeScoreJson));
        } else {
            HmoRecordWriter.writeAll(session, config, writeLog, writeScoreJson);
        }
    }

    /**
     * 向指定接收者发送格式化计分汇总（局末播报与 /bw hmo scores 共用）。
     */
    public void sendScoreSummary(CommandSender receiver, List<HmoScoreEntry.TeamScore> scores) {
        sendScoreSummary(receiver, null, scores);
    }

    /**
     * 向指定接收者发送格式化计分汇总，支持按玩家语言解析竞技场队伍本地化名称。
     */
    public void sendScoreSummary(CommandSender receiver, IArena arena, List<HmoScoreEntry.TeamScore> scores) {
        Player player = receiver instanceof Player ? (Player) receiver : null;
        Language lang = player != null ? Language.getPlayerLanguage(player) : Language.getDefaultLanguage();
        boolean isChinese = lang != null && lang.getIso() != null
                && lang.getIso().toLowerCase(java.util.Locale.ROOT).startsWith("zh");
        boolean showRegularKill = config.getRegularKillPoints() != 0.0;
        if (!showRegularKill) {
            for (HmoScoreEntry.TeamScore team : scores) {
                if (team.getRegularKillPoints() != 0.0) {
                    showRegularKill = true;
                    break;
                }
            }
        }

        sendMultiline(receiver, Language.getMsg(player, Messages.HMO_SCORE_SUMMARY_HEADER));
        int rank = 1;
        for (HmoScoreEntry.TeamScore team : scores) {
            String displayTeamName = resolveTeamDisplayName(arena, lang, team.getTeamName());
            String winnerMark = team.isWinner() ? " §6★" : "";
            String regularKillSegment = "";
            if (showRegularKill) {
                String label = isChinese ? "击杀" : "Kill";
                regularKillSegment = " | " + label + ": "
                        + HmoConfig.formatPoints(team.getRegularKillPoints());
            }
            String line = Language.getMsg(player, Messages.HMO_SCORE_SUMMARY_LINE)
                    .replace("{rank}", String.valueOf(rank++))
                    .replace("{teamColor}", team.getChatColor())
                    .replace("{teamName}", displayTeamName)
                    .replace("{winnerMark}", winnerMark)
                    .replace("{total}", HmoConfig.formatPoints(team.getTotalPoints()))
                    .replace("{bed}", HmoConfig.formatPoints(team.getBedBreakPoints()))
                    .replace("{bedCount}", String.valueOf(team.getBedBreakCount()))
                    .replace("{finalKill}", HmoConfig.formatPoints(team.getTotalFinalKillPoints()))
                    .replace("{finalKillCount}", String.valueOf(team.getTotalFinalKillCount()))
                    .replace("{regularKill}", HmoConfig.formatPoints(team.getRegularKillPoints()))
                    .replace("{regularKillCount}", String.valueOf(team.getRegularKillCount()))
                    .replace("{regularKillSegment}", regularKillSegment)
                    .replace("{placement}", HmoConfig.formatPoints(team.getPlacementPoints() + team.getWinnerBonusPoints()));
            receiver.sendMessage(line);
        }
        sendMultiline(receiver, Language.getMsg(player, Messages.HMO_SCORE_SUMMARY_FOOTER));
    }

    private static void sendMultiline(CommandSender receiver, String message) {
        if (message == null || message.isEmpty()) return;
        for (String part : message.split("\n", -1)) {
            receiver.sendMessage(part);
        }
    }

    private static String resolveTeamDisplayName(IArena arena, Language lang, String fallbackName) {
        if (arena != null && lang != null && fallbackName != null) {
            ITeam team = arena.getTeam(fallbackName);
            if (team != null) {
                String localized = team.getDisplayName(lang);
                if (localized != null && !localized.isEmpty()) {
                    return localized;
                }
            }
        }
        return fallbackName == null ? "" : fallbackName;
    }

    private void broadcastSummary(IArena arena, List<HmoScoreEntry.TeamScore> scores) {
        List<Player> receivers = new ArrayList<>(arena.getPlayers());
        receivers.addAll(arena.getSpectators());
        for (Player receiver : receivers) {
            if (receiver != null && receiver.isOnline()) {
                sendScoreSummary(receiver, arena, scores);
            }
        }
    }

    private void logSummaryToConsole(HmoMatchSession session, List<HmoScoreEntry.TeamScore> scores) {
        BedWars.plugin.getLogger().info("[HMO] 对局计分结算: " + session.getMatchId()
                + " (Arena=" + session.getArenaName() + ", Reason=" + session.getEndReason() + ")");
        int rank = 1;
        for (HmoScoreEntry.TeamScore team : scores) {
            BedWars.plugin.getLogger().info(String.format(
                    "[HMO] #%d %s | 总分=%s (挖床=%s[%d], 终杀=%s[%d], 普通击杀=%s[%d], 顺位=%s, 胜场加分=%s)",
                    rank++,
                    team.getTeamName(),
                    HmoConfig.formatPoints(team.getTotalPoints()),
                    HmoConfig.formatPoints(team.getBedBreakPoints()),
                    team.getBedBreakCount(),
                    HmoConfig.formatPoints(team.getTotalFinalKillPoints()),
                    team.getTotalFinalKillCount(),
                    HmoConfig.formatPoints(team.getRegularKillPoints()),
                    team.getRegularKillCount(),
                    HmoConfig.formatPoints(team.getPlacementPoints()),
                    HmoConfig.formatPoints(team.getWinnerBonusPoints())
            ));
        }
    }
}
