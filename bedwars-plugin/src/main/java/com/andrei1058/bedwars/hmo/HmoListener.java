package com.andrei1058.bedwars.hmo;

import com.andrei1058.bedwars.BedWars;
import com.andrei1058.bedwars.api.arena.GameState;
import com.andrei1058.bedwars.api.arena.IArena;
import com.andrei1058.bedwars.api.arena.NextEvent;
import com.andrei1058.bedwars.api.arena.team.ITeam;
import com.andrei1058.bedwars.api.events.gameplay.GameEndEvent;
import com.andrei1058.bedwars.api.events.gameplay.GameStateChangeEvent;
import com.andrei1058.bedwars.api.events.gameplay.NextEventChangeEvent;
import com.andrei1058.bedwars.api.events.player.PlayerBedBreakEvent;
import com.andrei1058.bedwars.api.events.player.PlayerJoinArenaEvent;
import com.andrei1058.bedwars.api.events.player.PlayerKillEvent;
import com.andrei1058.bedwars.api.events.player.PlayerLeaveArenaEvent;
import com.andrei1058.bedwars.api.events.player.PlayerReJoinEvent;
import com.andrei1058.bedwars.api.events.server.ArenaDisableEvent;
import com.andrei1058.bedwars.api.events.server.ArenaRestartEvent;
import com.andrei1058.bedwars.api.events.team.TeamEliminatedEvent;
import com.andrei1058.bedwars.api.language.Language;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;

/**
 * 监听局内事件，驱动 HMO 消息记录与自动计分。
 */
public class HmoListener implements Listener {

    private final HmoManager manager;

    public HmoListener(HmoManager manager) {
        this.manager = manager;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGameStateChange(GameStateChangeEvent event) {
        IArena arena = event.getArena();
        if (arena == null) return;
        GameState newState = event.getNewState();

        HmoMatchSession existing = manager.getSession(arena);
        if (existing != null) {
            existing.setCurrentState(newState);
        }

        if (newState == GameState.playing) {
            if (!manager.isFeatureEnabled()) return;
            HmoMatchSession session = manager.getOrCreateSession(arena, false);
            if (existing != null) {
                session.snapshotParticipatingTeams(arena);
                manager.indexArenaPlayers(arena);
            }
            if (manager.isRecordingActive()) {
                session.recordMessage(
                        HmoMessageEntry.Category.GAME_START,
                        "游戏开始 | 竞技场: " + arena.getArenaName() + " | 参战人数: " + arena.getPlayers().size(),
                        manager.getConfig(),
                        false
                );
            }
            return;
        }

        if ((newState == GameState.waiting || newState == GameState.starting)
                && manager.isRecordingActive()
                && manager.getConfig().isRecordPreGame()) {
            manager.getOrCreateSession(arena, false);
            return;
        }

        if (newState == GameState.restarting && existing != null
                && !BedWars.isShuttingDown() && BedWars.plugin.isEnabled()) {
            // 若对局以平局/强制结束/全员离开进入 restarting 而未触发 GameEndEvent，下一 tick 趁 Arena 与玩家仍在场内兜底结算
            Bukkit.getScheduler().runTask(BedWars.plugin, () -> {
                HmoMatchSession current = manager.getSession(arena);
                if (current == null || current != existing) return;
                completeSession(arena, current, null);
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAsyncChat(AsyncPlayerChatEvent event) {
        if (!manager.isRecordingActive()) return;
        Player player = event.getPlayer();
        // 仅通过线程安全索引读取已存在会话，绝不在异步线程触碰 Arena 非线程安全集合或新建会话
        HmoMatchSession session = manager.getSessionForPlayer(player.getUniqueId());
        if (session == null || !manager.shouldRecordState(session.getCurrentState())) return;

        HmoMessageEntry.Category category = resolveChatCategory(session, player, event);
        String rendered = formatChatMessage(event.getFormat(), player.getDisplayName(), event.getMessage());
        session.recordMessage(category, rendered, manager.getConfig(), false);
        session.markDedupOnly(rendered, manager.getConfig());
    }

    private HmoMessageEntry.Category resolveChatCategory(HmoMatchSession session, Player player, AsyncPlayerChatEvent event) {
        GameState status = session.getCurrentState();
        if (status == GameState.waiting || status == GameState.starting) {
            return HmoMessageEntry.Category.CHAT_WAITING;
        }
        if (status == GameState.restarting) {
            return HmoMessageEntry.Category.CHAT_POST_GAME;
        }
        if (session.isSpectator(player.getUniqueId())) {
            return HmoMessageEntry.Category.CHAT_SPECTATOR;
        }
        String senderTeam = session.getPlayerTeamName(player.getUniqueId());
        if (senderTeam != null && session.getMaxInTeam() > 1 && !event.getRecipients().isEmpty()) {
            boolean teamOnly = true;
            for (Player recipient : event.getRecipients()) {
                if (recipient == null) continue;
                String recTeam = session.getPlayerTeamName(recipient.getUniqueId());
                if (!senderTeam.equals(recTeam)) {
                    teamOnly = false;
                    break;
                }
            }
            return teamOnly ? HmoMessageEntry.Category.CHAT_TEAM : HmoMessageEntry.Category.CHAT_SHOUT;
        }
        return HmoMessageEntry.Category.CHAT_SHOUT;
    }

    private static String formatChatMessage(String format, String displayName, String message) {
        if (format == null || format.isEmpty()) {
            return displayName + ": " + message;
        }
        try {
            return String.format(format, displayName, message);
        } catch (Exception ex) {
            return displayName + ": " + message;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBedBreak(PlayerBedBreakEvent event) {
        IArena arena = event.getArena();
        if (arena == null || arena.getStatus() != GameState.playing || !manager.isFeatureEnabled()) return;
        HmoMatchSession session = manager.getOrCreateSession(arena, false);
        Player breaker = event.getPlayer();
        ITeam breakerTeam = event.getPlayerTeam();

        if (manager.isRecordingActive()) {
            String rendered = renderBedBreakMessage(event, breaker);
            session.recordMessage(HmoMessageEntry.Category.BED_BREAK, rendered, manager.getConfig(), false);
            markBedBreakDedupAllLanguages(session, arena, event);
        }

        if (manager.isScoringActive() && breakerTeam != null) {
            session.recordBedBreak(breakerTeam, breaker, manager.getConfig().getBedBreakPoints());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerKill(PlayerKillEvent event) {
        IArena arena = event.getArena();
        if (arena == null || arena.getStatus() != GameState.playing || !manager.isFeatureEnabled()) return;
        HmoMatchSession session = manager.getOrCreateSession(arena, false);
        PlayerKillEvent.PlayerKillCause cause = event.getCause();
        boolean isFinal = cause != null && cause.isFinalKill();
        boolean isDisconnect = cause != null && cause.isPvpLogOut();
        Player victim = event.getVictim();

        if (isFinal && victim != null) {
            session.markSpectator(victim.getUniqueId(), true);
        }

        if (manager.isRecordingActive()) {
            String rendered = renderKillMessage(event, victim);
            HmoMessageEntry.Category category = isFinal
                    ? HmoMessageEntry.Category.FINAL_KILL
                    : HmoMessageEntry.Category.KILL;
            session.recordMessage(category, rendered, manager.getConfig(), false);
            markKillDedupAllLanguages(session, arena, event);
        }

        if (manager.isScoringActive()) {
            Player killer = event.getKiller();
            ITeam killerTeam = event.getKillerTeam();
            if (killer != null && killerTeam != null && (victim == null || !killer.getUniqueId().equals(victim.getUniqueId()))) {
                if (isFinal) {
                    double pts = isDisconnect
                            ? manager.getConfig().getDisconnectFinalKillPoints()
                            : manager.getConfig().getFinalKillPoints();
                    session.recordFinalKill(killerTeam, killer, pts, isDisconnect);
                } else {
                    session.recordRegularKill(killerTeam, killer, manager.getConfig().getRegularKillPoints());
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTeamEliminated(TeamEliminatedEvent event) {
        IArena arena = event.getArena();
        ITeam team = event.getTeam();
        if (arena == null || team == null || arena.getStatus() != GameState.playing || !manager.isFeatureEnabled()) {
            return;
        }
        HmoMatchSession session = manager.getOrCreateSession(arena, false);

        if (session.recordTeamEliminated(team) && manager.isRecordingActive()) {
            String text = "队伍团灭 | " + team.getName() + "（第 " + session.getEliminationOrder().size() + " 支被淘汰）";
            session.recordMessage(HmoMessageEntry.Category.TEAM_ELIMINATED, text, manager.getConfig(), false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinArenaEvent event) {
        IArena arena = event.getArena();
        if (event.isCancelled() || arena == null) return;

        manager.trackPlayer(event.getPlayer(), arena);
        HmoMatchSession session = manager.getSession(arena);
        if (session == null && manager.isRecordingActive() && manager.shouldRecordState(arena.getStatus())) {
            GameState status = arena.getStatus();
            if (status == GameState.playing || status == GameState.waiting || status == GameState.starting) {
                session = manager.getOrCreateSession(arena, status == GameState.playing);
            }
        }
        if (session == null) return;

        session.markSpectator(event.getPlayer().getUniqueId(), event.isSpectator());
        if (manager.isRecordingActive() && manager.shouldRecordState(arena.getStatus())) {
            String role = event.isSpectator() ? "旁观者" : "玩家";
            session.recordMessage(
                    HmoMessageEntry.Category.JOIN,
                    role + " " + event.getPlayer().getName() + " 加入对局",
                    manager.getConfig(),
                    false
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerLeave(PlayerLeaveArenaEvent event) {
        IArena arena = event.getArena();
        manager.untrackPlayer(event.getPlayer());
        if (arena == null) return;
        HmoMatchSession session = manager.getSession(arena);
        if (session == null) return;

        session.removePlayerTracking(event.getPlayer().getUniqueId());
        if (manager.isRecordingActive() && manager.shouldRecordState(arena.getStatus())) {
            String role = event.isSpectator() ? "旁观者" : "玩家";
            session.recordMessage(
                    HmoMessageEntry.Category.LEAVE,
                    role + " " + event.getPlayer().getName() + " 离开/掉线",
                    manager.getConfig(),
                    false
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerReJoin(PlayerReJoinEvent event) {
        IArena arena = event.getArena();
        if (event.isCancelled() || arena == null) return;
        manager.trackPlayer(event.getPlayer(), arena);

        HmoMatchSession session = manager.getSession(arena);
        if (session == null) return;
        session.snapshotParticipatingTeams(arena);
        if (manager.isRecordingActive()) {
            session.recordMessage(
                    HmoMessageEntry.Category.REJOIN,
                    "玩家 " + event.getPlayer().getName() + " 重新连接回对局",
                    manager.getConfig(),
                    false
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onNextEventChange(NextEventChangeEvent event) {
        IArena arena = event.getArena();
        if (arena == null || !manager.isRecordingActive()) return;
        HmoMatchSession session = manager.getSession(arena);
        if (session == null) return;
        NextEvent oldEvent = event.getOldEvent();
        NextEvent newEvent = event.getNewEvent();
        String text = "阶段推进 | " + (oldEvent == null ? "NONE" : oldEvent.name())
                + " -> " + (newEvent == null ? "NONE" : newEvent.name());
        session.recordMessage(HmoMessageEntry.Category.GAME_EVENT, text, manager.getConfig(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGameEnd(GameEndEvent event) {
        IArena arena = event.getArena();
        if (arena == null) return;
        HmoMatchSession session = manager.getSession(arena);
        if (session == null) return;

        completeSession(arena, session, event.getTeamWinner());
    }

    private void completeSession(IArena arena, HmoMatchSession session, ITeam winner) {
        if (manager.isRecordingActive()) {
            String winnerName = winner == null ? "无（平局/强制结束）" : winner.getName();
            session.recordMessage(
                    HmoMessageEntry.Category.GAME_END,
                    "游戏结束 | 获胜队伍: " + winnerName,
                    manager.getConfig(),
                    false
            );
        }
        String reason = winner == null ? "DRAW_OR_FORCED" : "NORMAL";
        manager.finishSession(arena, winner, reason, true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onArenaRestart(ArenaRestartEvent event) {
        if (event.getWorldName() == null) return;
        manager.finishSessionByWorldName(event.getWorldName(), "DRAW_OR_FORCED", true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onArenaDisable(ArenaDisableEvent event) {
        if (event.getWorldName() == null) return;
        manager.finishSessionByWorldName(event.getWorldName(), "ARENA_DISABLED", true);
    }

    private void markBedBreakDedupAllLanguages(HmoMatchSession session, IArena arena, PlayerBedBreakEvent event) {
        if (event.getMessage() == null) return;
        java.util.Set<String> seenLangs = new java.util.HashSet<>();
        for (Player receiver : arena.getPlayers()) {
            if (receiver == null) continue;
            Language lang = Language.getPlayerLanguage(receiver);
            if (seenLangs.add(lang.getIso())) {
                session.markDedupOnly(renderBedBreakMessage(event, receiver), manager.getConfig());
            }
        }
        for (Player receiver : arena.getSpectators()) {
            if (receiver == null) continue;
            Language lang = Language.getPlayerLanguage(receiver);
            if (seenLangs.add(lang.getIso())) {
                session.markDedupOnly(renderBedBreakMessage(event, receiver), manager.getConfig());
            }
        }
    }

    private void markKillDedupAllLanguages(HmoMatchSession session, IArena arena, PlayerKillEvent event) {
        if (event.getMessage() == null) return;
        java.util.Set<String> seenLangs = new java.util.HashSet<>();
        for (Player receiver : arena.getPlayers()) {
            if (receiver == null) continue;
            Language lang = Language.getPlayerLanguage(receiver);
            if (seenLangs.add(lang.getIso())) {
                session.markDedupOnly(renderKillMessage(event, receiver), manager.getConfig());
            }
        }
        for (Player receiver : arena.getSpectators()) {
            if (receiver == null) continue;
            Language lang = Language.getPlayerLanguage(receiver);
            if (seenLangs.add(lang.getIso())) {
                session.markDedupOnly(renderKillMessage(event, receiver), manager.getConfig());
            }
        }
    }

    private static String renderBedBreakMessage(PlayerBedBreakEvent event, Player viewer) {
        Player breaker = event.getPlayer();
        ITeam breakerTeam = event.getPlayerTeam();
        ITeam victimTeam = event.getVictimTeam();
        if (event.getMessage() != null && viewer != null && breaker != null && breakerTeam != null && victimTeam != null) {
            try {
                String template = event.getMessage().apply(viewer);
                if (template != null && !template.isEmpty()) {
                    Language lang = Language.getPlayerLanguage(viewer);
                    return template
                            .replace("{PlayerColor}", breakerTeam.getColor().chat().toString())
                            .replace("{PlayerName}", breaker.getDisplayName())
                            .replace("{PlayerTeamName}", breakerTeam.getDisplayName(lang))
                            .replace("{TeamColor}", victimTeam.getColor().chat().toString())
                            .replace("{TeamName}", victimTeam.getDisplayName(lang));
                }
            } catch (Exception ignored) {
                // 回退到默认摘要格式
            }
        }
        String pName = breaker == null ? "Unknown" : breaker.getName();
        String bTeam = breakerTeam == null ? "?" : breakerTeam.getName();
        String vTeam = victimTeam == null ? "?" : victimTeam.getName();
        return pName + "(" + bTeam + ") 破坏了 " + vTeam + " 的床";
    }

    private static String renderKillMessage(PlayerKillEvent event, Player viewer) {
        Player victim = event.getVictim();
        Player killer = event.getKiller();
        ITeam victimTeam = event.getVictimTeam();
        ITeam killerTeam = event.getKillerTeam();
        if (event.getMessage() != null && viewer != null && victim != null) {
            try {
                String template = event.getMessage().apply(viewer);
                if (template != null && !template.isEmpty()) {
                    Language lang = Language.getPlayerLanguage(viewer);
                    String rendered = template.replace("{PlayerName}", victim.getDisplayName());
                    if (victimTeam != null) {
                        rendered = rendered
                                .replace("{PlayerColor}", victimTeam.getColor().chat().toString())
                                .replace("{PlayerTeamName}", victimTeam.getDisplayName(lang));
                    }
                    if (killer != null) {
                        rendered = rendered.replace("{KillerName}", killer.getDisplayName());
                    }
                    if (killerTeam != null) {
                        rendered = rendered
                                .replace("{KillerColor}", killerTeam.getColor().chat().toString())
                                .replace("{KillerTeamName}", killerTeam.getDisplayName(lang));
                    }
                    return rendered;
                }
            } catch (Exception ignored) {
                // 回退到默认摘要格式
            }
        }
        String vName = victim == null ? "Unknown" : victim.getName();
        String kName = killer == null ? "环境/虚空" : killer.getName();
        String cause = event.getCause() == null ? "UNKNOWN" : event.getCause().name();
        return vName + " 被 " + kName + " 击杀 (" + cause + ")";
    }
}
