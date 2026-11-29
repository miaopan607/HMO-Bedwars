package com.andrei1058.bedwars.hmo;

import com.andrei1058.bedwars.api.arena.GameState;
import com.andrei1058.bedwars.api.arena.IArena;
import com.andrei1058.bedwars.api.arena.team.ITeam;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Pattern;

/**
 * 单个竞技场对局的记录与计分会话。
 */
public class HmoMatchSession {

    private static final DateTimeFormatter MATCH_ID_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneId.systemDefault());
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");

    private final String matchId;
    private final String arenaName;
    private final String worldName;
    private final String arenaGroup;
    private final int maxInTeam;
    private final long startTimeMillis;
    private final boolean startedMidGame;

    private final ConcurrentLinkedQueue<HmoMessageEntry> messages = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, Long> recentMessageDedup = new ConcurrentHashMap<>();

    // 线程安全的状态与成员镜像，供异步聊天线程与 Netty 线程无锁读取
    private volatile GameState currentState;
    private final ConcurrentHashMap<UUID, String> playerTeams = new ConcurrentHashMap<>();
    private final Set<UUID> spectators = ConcurrentHashMap.newKeySet();

    private final Map<String, HmoScoreEntry.TeamScore> teamScores = new LinkedHashMap<>();
    private final List<String> eliminationOrder = new ArrayList<>();

    private volatile boolean recordingUsed;
    private volatile boolean scoringUsed;
    private volatile boolean finalized;
    private long endTimeMillis;
    private String endReason = "NORMAL";
    private String winnerTeamName;

    // 结算时在主线程冻结的规则快照，供异步写盘线程安全读取
    private double ruleBedBreak;
    private double ruleFinalKill;
    private double ruleDisconnectFinalKill;
    private double ruleRegularKill;
    private double ruleWinnerBonus;
    private List<Double> appliedEliminationPoints = Collections.emptyList();

    public HmoMatchSession(IArena arena, boolean startedMidGame) {
        this.startTimeMillis = System.currentTimeMillis();
        this.arenaName = arena.getArenaName();
        this.worldName = arena.getWorldName();
        this.arenaGroup = arena.getGroup() == null ? "Default" : arena.getGroup();
        this.maxInTeam = arena.getMaxInTeam();
        this.currentState = arena.getStatus();
        this.startedMidGame = startedMidGame;
        String safeWorld = worldName.replaceAll("[^a-zA-Z0-9._-]", "_");
        String shortId = UUID.randomUUID().toString().substring(0, 4);
        this.matchId = MATCH_ID_FORMATTER.format(Instant.ofEpochMilli(startTimeMillis))
                + "_" + safeWorld + "_" + shortId;
    }

    public GameState getCurrentState() {
        return currentState;
    }

    public void setCurrentState(GameState currentState) {
        if (currentState != null) {
            this.currentState = currentState;
        }
    }

    public int getMaxInTeam() {
        return maxInTeam;
    }

    public void markSpectator(UUID playerId, boolean spectator) {
        if (playerId == null) return;
        if (spectator) {
            spectators.add(playerId);
            playerTeams.remove(playerId);
        } else {
            spectators.remove(playerId);
        }
    }

    public boolean isSpectator(UUID playerId) {
        return playerId != null && spectators.contains(playerId);
    }

    public String getPlayerTeamName(UUID playerId) {
        return playerId == null ? null : playerTeams.get(playerId);
    }

    public void removePlayerTracking(UUID playerId) {
        if (playerId == null) return;
        playerTeams.remove(playerId);
        spectators.remove(playerId);
    }

    /**
     * 在主线程对局开始或局中补建会话时，记录所有实际参战队伍及成员镜像（排除空队）。
     */
    public synchronized void snapshotParticipatingTeams(IArena arena) {
        if (arena == null) return;
        this.currentState = arena.getStatus();
        for (Player spec : arena.getSpectators()) {
            if (spec != null) {
                spectators.add(spec.getUniqueId());
            }
        }
        for (ITeam team : arena.getTeams()) {
            if (team == null) continue;
            boolean hasMembers = !team.getMembers().isEmpty();
            @SuppressWarnings("deprecation")
            boolean hadCachedMembers = team.getMembersCache() != null && !team.getMembersCache().isEmpty();
            if (!hasMembers && !hadCachedMembers) continue;

            HmoScoreEntry.TeamScore score = ensureTeam(team);
            for (Player member : team.getMembers()) {
                if (member != null) {
                    score.getOrCreatePlayer(member.getUniqueId(), member.getName());
                    playerTeams.put(member.getUniqueId(), team.getName());
                    spectators.remove(member.getUniqueId());
                }
            }
            @SuppressWarnings("deprecation")
            List<Player> cached = team.getMembersCache();
            if (cached != null) {
                for (Player member : cached) {
                    if (member != null) {
                        score.getOrCreatePlayer(member.getUniqueId(), member.getName());
                    }
                }
            }
        }
    }

    public synchronized HmoScoreEntry.TeamScore ensureTeam(ITeam team) {
        if (team == null) return null;
        HmoScoreEntry.TeamScore existing = teamScores.get(team.getName());
        if (existing != null) return existing;
        String colorName = team.getColor() == null ? "WHITE" : team.getColor().name();
        String chatColor = team.getColor() == null || team.getColor().chat() == null
                ? ""
                : team.getColor().chat().toString();
        HmoScoreEntry.TeamScore created = new HmoScoreEntry.TeamScore(team.getName(), colorName, chatColor);
        teamScores.put(team.getName(), created);
        return created;
    }

    /**
     * 记录一条局内消息，并按时间窗去重，避免多玩家广播或双轨重复录入。
     */
    public void recordMessage(HmoMessageEntry.Category category, String rawText, HmoConfig config, boolean dedup) {
        if (rawText == null) return;
        String stripped = ChatColor.stripColor(rawText);
        if (stripped == null) stripped = "";
        String trimmedPlain = stripped.trim();
        if (trimmedPlain.isEmpty()) return;
        if (config != null && config.shouldIgnoreMessage(trimmedPlain)) return;

        long now = System.currentTimeMillis();
        long window = config == null ? 300L : config.getPacketDedupWindowMs();
        String dedupKey = normalizeForDedup(trimmedPlain);

        if (dedup && window > 0L) {
            Long prev = recentMessageDedup.get(dedupKey);
            if (prev != null && (now - prev) <= window) {
                return;
            }
        }
        if (window > 0L) {
            recentMessageDedup.put(dedupKey, now);
            cleanupDedupCacheIfNeeded(now, window);
        }

        recordingUsed = true;
        messages.add(new HmoMessageEntry(now, category, rawText, stripped));
    }

    /**
     * 仅登记去重窗口（事件层已记录结构化消息时，防止紧随其后的出站聊天包重复记录）。
     */
    public void markDedupOnly(String text, HmoConfig config) {
        if (text == null || config == null) return;
        long window = config.getPacketDedupWindowMs();
        if (window <= 0L) return;
        String stripped = ChatColor.stripColor(text);
        if (stripped == null || stripped.trim().isEmpty()) return;
        recentMessageDedup.put(normalizeForDedup(stripped.trim()), System.currentTimeMillis());
    }

    private void cleanupDedupCacheIfNeeded(long now, long window) {
        if (recentMessageDedup.size() <= 128) return;
        long expireBefore = now - Math.max(window * 4L, 2000L);
        recentMessageDedup.entrySet().removeIf(entry -> entry.getValue() < expireBefore);
    }

    private static String normalizeForDedup(String text) {
        return MULTI_SPACE.matcher(text).replaceAll(" ").trim();
    }

    public synchronized void recordBedBreak(ITeam killerTeam, Player breaker, double points) {
        if (killerTeam == null) return;
        scoringUsed = true;
        HmoScoreEntry.TeamScore score = ensureTeam(killerTeam);
        UUID playerId = breaker == null ? null : breaker.getUniqueId();
        String playerName = breaker == null ? null : breaker.getName();
        score.recordBedBreak(playerId, playerName, points);
    }

    public synchronized void recordFinalKill(ITeam killerTeam, Player killer, double points, boolean disconnectKill) {
        if (killerTeam == null) return;
        scoringUsed = true;
        HmoScoreEntry.TeamScore score = ensureTeam(killerTeam);
        UUID playerId = killer == null ? null : killer.getUniqueId();
        String playerName = killer == null ? null : killer.getName();
        score.recordFinalKill(playerId, playerName, points, disconnectKill);
    }

    public synchronized void recordRegularKill(ITeam killerTeam, Player killer, double points) {
        if (killerTeam == null) return;
        scoringUsed = true;
        HmoScoreEntry.TeamScore score = ensureTeam(killerTeam);
        UUID playerId = killer == null ? null : killer.getUniqueId();
        String playerName = killer == null ? null : killer.getName();
        score.recordRegularKill(playerId, playerName, points);
    }

    /**
     * 记录队伍被团灭的先后顺序，返回是否为首次记录。
     */
    public synchronized boolean recordTeamEliminated(ITeam team) {
        if (team == null) return false;
        ensureTeam(team);
        if (eliminationOrder.contains(team.getName())) {
            return false;
        }
        eliminationOrder.add(team.getName());
        HmoScoreEntry.TeamScore score = teamScores.get(team.getName());
        if (score != null) {
            score.setEliminationOrder(eliminationOrder.size());
        }
        return true;
    }

    /**
     * 结算本局最终团灭顺位得分与获胜附加分，并冻结规则快照。
     */
    public synchronized List<HmoScoreEntry.TeamScore> finalizeSession(
            IArena arena,
            HmoConfig config,
            ITeam winnerTeam,
            String reason,
            boolean applyScoring) {
        if (finalized) {
            return getSortedTeamScores();
        }
        this.finalized = true;
        this.endTimeMillis = System.currentTimeMillis();
        this.endReason = reason == null ? "NORMAL" : reason;
        this.winnerTeamName = winnerTeam == null ? null : winnerTeam.getName();

        this.ruleBedBreak = config.getBedBreakPoints();
        this.ruleFinalKill = config.getFinalKillPoints();
        this.ruleDisconnectFinalKill = config.getDisconnectFinalKillPoints();
        this.ruleRegularKill = config.getRegularKillPoints();
        this.ruleWinnerBonus = config.getWinnerBonusPoints();

        if (teamScores.isEmpty() && arena != null) {
            snapshotParticipatingTeams(arena);
        }

        if (applyScoring && !teamScores.isEmpty()) {
            scoringUsed = true;
            applyPlacementScoring(arena, config, winnerTeam);
        }

        return getSortedTeamScores();
    }

    private void applyPlacementScoring(IArena arena, HmoConfig config, ITeam winnerTeam) {
        if (winnerTeam != null) {
            // 先确保获胜队已入表，再按准确的参战队伍数解析顺位表
            ensureTeam(winnerTeam);
        }
        int totalTeams = teamScores.size();
        List<Double> orderTable = config.resolveEliminationOrderPoints(arenaGroup, totalTeams);
        this.appliedEliminationPoints = new ArrayList<>(orderTable);
        double winnerBonus = this.ruleWinnerBonus;

        if (winnerTeam != null) {
            for (String teamName : teamScores.keySet()) {
                if (!teamName.equals(winnerTeam.getName()) && !eliminationOrder.contains(teamName)) {
                    eliminationOrder.add(teamName);
                }
            }
            eliminationOrder.remove(winnerTeam.getName());
            eliminationOrder.add(winnerTeam.getName());

            int size = eliminationOrder.size();
            int nonWinnerMaxIndex = orderTable.size() >= 2 ? orderTable.size() - 2 : 0;
            for (int i = 0; i < size; i++) {
                String teamName = eliminationOrder.get(i);
                HmoScoreEntry.TeamScore score = teamScores.get(teamName);
                if (score == null) continue;

                boolean isWin = teamName.equals(winnerTeam.getName());
                score.setWinner(isWin);
                score.setEliminationOrder(i + 1);
                score.setPlacementRank(size - i);

                double placementPts = isWin
                        ? orderTable.get(orderTable.size() - 1)
                        : orderTable.get(Math.min(i, nonWinnerMaxIndex));
                score.setPlacementPoints(placementPts);
                if (isWin && winnerBonus != 0.0) {
                    score.setWinnerBonusPoints(winnerBonus);
                }
            }
            return;
        }

        // 无明确获胜队伍（平局或强制结束）
        if (config.isAwardPlacementOnDraw()) {
            List<String> remaining = new ArrayList<>();
            for (String teamName : teamScores.keySet()) {
                if (!eliminationOrder.contains(teamName)) {
                    remaining.add(teamName);
                }
            }
            if (arena != null) {
                remaining.sort(Comparator.comparingInt(name -> {
                    ITeam t = arena.getTeam(name);
                    return t == null ? 0 : t.getMembers().size();
                }));
            }
            eliminationOrder.addAll(remaining);

            int size = eliminationOrder.size();
            for (int i = 0; i < size; i++) {
                HmoScoreEntry.TeamScore score = teamScores.get(eliminationOrder.get(i));
                if (score == null) continue;
                score.setEliminationOrder(i + 1);
                score.setPlacementRank(size - i);
                score.setPlacementPoints(orderTable.get(Math.min(i, orderTable.size() - 1)));
            }
        } else {
            for (int i = 0; i < eliminationOrder.size(); i++) {
                HmoScoreEntry.TeamScore score = teamScores.get(eliminationOrder.get(i));
                if (score != null) {
                    score.setEliminationOrder(i + 1);
                    score.setPlacementRank(totalTeams - i);
                }
            }
        }
    }

    public synchronized List<HmoScoreEntry.TeamScore> getSortedTeamScores() {
        List<HmoScoreEntry.TeamScore> list = new ArrayList<>(teamScores.values());
        list.sort(Comparator
                .comparingDouble(HmoScoreEntry.TeamScore::getTotalPoints).reversed()
                .thenComparingInt(s -> s.getPlacementRank() == 0 ? Integer.MAX_VALUE : s.getPlacementRank())
                .thenComparing(HmoScoreEntry.TeamScore::getTeamName));
        return list;
    }

    public String getMatchId() {
        return matchId;
    }

    public String getArenaName() {
        return arenaName;
    }

    public String getWorldName() {
        return worldName;
    }

    public String getArenaGroup() {
        return arenaGroup;
    }

    public long getStartTimeMillis() {
        return startTimeMillis;
    }

    public long getEndTimeMillis() {
        return endTimeMillis;
    }

    public boolean isStartedMidGame() {
        return startedMidGame;
    }

    public boolean isRecordingUsed() {
        return recordingUsed;
    }

    public boolean isScoringUsed() {
        return scoringUsed;
    }

    public String getEndReason() {
        return endReason;
    }

    public String getWinnerTeamName() {
        return winnerTeamName;
    }

    public double getRuleBedBreak() {
        return ruleBedBreak;
    }

    public double getRuleFinalKill() {
        return ruleFinalKill;
    }

    public double getRuleDisconnectFinalKill() {
        return ruleDisconnectFinalKill;
    }

    public double getRuleRegularKill() {
        return ruleRegularKill;
    }

    public double getRuleWinnerBonus() {
        return ruleWinnerBonus;
    }

    public List<HmoMessageEntry> snapshotMessages() {
        return new ArrayList<>(messages);
    }

    public int getMessageCount() {
        return messages.size();
    }

    public synchronized List<String> getEliminationOrder() {
        return new ArrayList<>(eliminationOrder);
    }

    public synchronized List<Double> getAppliedEliminationPoints() {
        return new ArrayList<>(appliedEliminationPoints);
    }
}
