package com.andrei1058.bedwars.hmo;

import com.andrei1058.bedwars.BedWars;
import com.andrei1058.bedwars.api.configuration.ConfigManager;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 管理 plugins/HMO-Bedwars/hmo.yml 配置文件。
 */
public class HmoConfig extends ConfigManager {

    public static final String PATH_ENABLED = "enabled";
    public static final String PATH_RECORDING_ENABLED = "recording.enabled";
    public static final String PATH_RECORDING_OUTPUT_DIR = "recording.output-dir";
    public static final String PATH_RECORDING_STRIP_COLOR = "recording.strip-color-in-log";
    public static final String PATH_RECORDING_PRE_GAME = "recording.record-pre-game";
    public static final String PATH_RECORDING_CAPTURE_PACKETS = "recording.capture-outbound-chat-packets";
    public static final String PATH_RECORDING_DEDUP_WINDOW_MS = "recording.packet-dedup-window-ms";
    public static final String PATH_RECORDING_IGNORE_REGEX = "recording.ignore-regex";

    public static final String PATH_SCORING_ENABLED = "scoring.enabled";
    public static final String PATH_SCORING_BROADCAST_END = "scoring.broadcast-summary-on-end";
    public static final String PATH_SCORING_LOG_CONSOLE = "scoring.log-summary-to-console";
    public static final String PATH_SCORING_AWARD_ON_DRAW = "scoring.award-placement-on-draw";
    public static final String PATH_SCORING_EVENT_BED_BREAK = "scoring.events.bed-break";
    public static final String PATH_SCORING_EVENT_FINAL_KILL = "scoring.events.final-kill";
    public static final String PATH_SCORING_EVENT_REGULAR_KILL = "scoring.events.regular-kill";
    public static final String PATH_SCORING_EVENT_DISCONNECT_FINAL = "scoring.events.disconnect-final-kill";
    public static final String PATH_SCORING_ELIMINATION_DEFAULT = "scoring.elimination-order.default";
    public static final String PATH_SCORING_ELIMINATION_BY_COUNT = "scoring.elimination-order.by-team-count";
    public static final String PATH_SCORING_ELIMINATION_BY_GROUP = "scoring.elimination-order.by-group";
    public static final String PATH_SCORING_WINNER_BONUS = "scoring.winner-bonus";

    private volatile boolean enabled;
    private volatile boolean recordingEnabled;
    private volatile boolean scoringEnabled;
    private volatile boolean captureOutboundChatPackets;
    private volatile boolean stripColorInLog;
    private volatile boolean recordPreGame;
    private volatile long packetDedupWindowMs;
    private volatile String outputDir;
    private volatile List<Pattern> ignorePatterns = Collections.emptyList();

    private volatile boolean broadcastSummaryOnEnd;
    private volatile boolean logSummaryToConsole;
    private volatile boolean awardPlacementOnDraw;
    private volatile double bedBreakPoints;
    private volatile double finalKillPoints;
    private volatile double regularKillPoints;
    private volatile double disconnectFinalKillPoints;
    private volatile double winnerBonusPoints;

    public HmoConfig() {
        super(BedWars.plugin, "hmo", BedWars.plugin.getDataFolder().getPath());
        initDefaults();
        refreshCache();
    }

    private void initDefaults() {
        YamlConfiguration yml = getYml();
        yml.options().header(
                "HMO-Bedwars 局内消息记录与多维度自动计分配置\n"
                        + "enabled: 总开关，默认关闭，可使用 /bw hmo toggle 实时切换\n"
                        + "recording.enabled: 局内消息记录独立开关（输出纯文本/Minecraft格式 .log 文件）\n"
                        + "scoring.enabled: 自动计分独立开关（输出结构化 .json 计分文件）\n"
                        + "scoring.elimination-order: 按队伍团灭顺序得分，下标 0 为最先被团灭的队伍，末项为最后存活/获胜队伍\n"
        );

        yml.addDefault(PATH_ENABLED, false);
        yml.addDefault(PATH_RECORDING_ENABLED, true);
        yml.addDefault(PATH_RECORDING_OUTPUT_DIR, "hmo-records");
        yml.addDefault(PATH_RECORDING_STRIP_COLOR, true);
        yml.addDefault(PATH_RECORDING_PRE_GAME, false);
        yml.addDefault(PATH_RECORDING_CAPTURE_PACKETS, false);
        yml.addDefault(PATH_RECORDING_DEDUP_WINDOW_MS, 300);
        yml.addDefault(PATH_RECORDING_IGNORE_REGEX, Collections.emptyList());

        yml.addDefault(PATH_SCORING_ENABLED, true);
        yml.addDefault(PATH_SCORING_BROADCAST_END, true);
        yml.addDefault(PATH_SCORING_LOG_CONSOLE, true);
        yml.addDefault(PATH_SCORING_AWARD_ON_DRAW, false);

        yml.addDefault(PATH_SCORING_EVENT_BED_BREAK, 2.0);
        yml.addDefault(PATH_SCORING_EVENT_FINAL_KILL, 1.0);
        yml.addDefault(PATH_SCORING_EVENT_REGULAR_KILL, 0.0);
        yml.addDefault(PATH_SCORING_EVENT_DISCONNECT_FINAL, 1.0);

        yml.addDefault(PATH_SCORING_ELIMINATION_DEFAULT, Arrays.asList(0.0, 2.0, 4.0, 8.0));
        yml.addDefault(PATH_SCORING_ELIMINATION_BY_COUNT + ".2", Arrays.asList(0.0, 4.0));
        yml.addDefault(PATH_SCORING_ELIMINATION_BY_COUNT + ".4", Arrays.asList(0.0, 2.0, 4.0, 8.0));
        yml.addDefault(PATH_SCORING_ELIMINATION_BY_COUNT + ".8", Arrays.asList(0.0, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 8.0));
        if (!yml.contains(PATH_SCORING_ELIMINATION_BY_GROUP)) {
            yml.createSection(PATH_SCORING_ELIMINATION_BY_GROUP);
        }
        yml.addDefault(PATH_SCORING_WINNER_BONUS, 0.0);

        yml.options().copyDefaults(true);
        save();
    }

    /**
     * 从当前 YamlConfiguration 刷新热点缓存字段。
     */
    public void refreshCache() {
        YamlConfiguration yml = getYml();
        this.enabled = yml.getBoolean(PATH_ENABLED, false);
        this.recordingEnabled = yml.getBoolean(PATH_RECORDING_ENABLED, true);
        this.scoringEnabled = yml.getBoolean(PATH_SCORING_ENABLED, true);
        this.captureOutboundChatPackets = yml.getBoolean(PATH_RECORDING_CAPTURE_PACKETS, false);
        this.stripColorInLog = yml.getBoolean(PATH_RECORDING_STRIP_COLOR, true);
        this.recordPreGame = yml.getBoolean(PATH_RECORDING_PRE_GAME, false);
        this.packetDedupWindowMs = Math.max(0L, yml.getLong(PATH_RECORDING_DEDUP_WINDOW_MS, 300L));
        String dir = yml.getString(PATH_RECORDING_OUTPUT_DIR, "hmo-records");
        this.outputDir = (dir == null || dir.trim().isEmpty()) ? "hmo-records" : dir.trim();

        this.broadcastSummaryOnEnd = yml.getBoolean(PATH_SCORING_BROADCAST_END, true);
        this.logSummaryToConsole = yml.getBoolean(PATH_SCORING_LOG_CONSOLE, true);
        this.awardPlacementOnDraw = yml.getBoolean(PATH_SCORING_AWARD_ON_DRAW, false);
        this.bedBreakPoints = yml.getDouble(PATH_SCORING_EVENT_BED_BREAK, 2.0);
        this.finalKillPoints = yml.getDouble(PATH_SCORING_EVENT_FINAL_KILL, 1.0);
        this.regularKillPoints = yml.getDouble(PATH_SCORING_EVENT_REGULAR_KILL, 0.0);
        this.disconnectFinalKillPoints = yml.getDouble(PATH_SCORING_EVENT_DISCONNECT_FINAL, 1.0);
        this.winnerBonusPoints = yml.getDouble(PATH_SCORING_WINNER_BONUS, 0.0);

        List<Pattern> compiled = new ArrayList<>();
        for (String expr : yml.getStringList(PATH_RECORDING_IGNORE_REGEX)) {
            if (expr == null || expr.isEmpty()) continue;
            try {
                compiled.add(Pattern.compile(expr));
            } catch (PatternSyntaxException ex) {
                BedWars.plugin.getLogger().warning("[HMO] 无效的 ignore-regex 正则表达式，已跳过: " + expr);
            }
        }
        this.ignorePatterns = Collections.unmodifiableList(compiled);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isRecordingEnabled() {
        return recordingEnabled;
    }

    public boolean isScoringEnabled() {
        return scoringEnabled;
    }

    public boolean isRecordingActive() {
        return enabled && recordingEnabled;
    }

    public boolean isScoringActive() {
        return enabled && scoringEnabled;
    }

    public boolean isCaptureOutboundChatPackets() {
        return captureOutboundChatPackets;
    }

    public boolean isStripColorInLog() {
        return stripColorInLog;
    }

    public boolean isRecordPreGame() {
        return recordPreGame;
    }

    public long getPacketDedupWindowMs() {
        return packetDedupWindowMs;
    }

    public String getOutputDir() {
        return outputDir;
    }

    public boolean shouldIgnoreMessage(String plainText) {
        if (plainText == null || plainText.trim().isEmpty()) return true;
        for (Pattern pattern : ignorePatterns) {
            if (pattern.matcher(plainText).find()) {
                return true;
            }
        }
        return false;
    }

    public boolean isBroadcastSummaryOnEnd() {
        return broadcastSummaryOnEnd;
    }

    public boolean isLogSummaryToConsole() {
        return logSummaryToConsole;
    }

    public boolean isAwardPlacementOnDraw() {
        return awardPlacementOnDraw;
    }

    public double getBedBreakPoints() {
        return bedBreakPoints;
    }

    public double getFinalKillPoints() {
        return finalKillPoints;
    }

    public double getRegularKillPoints() {
        return regularKillPoints;
    }

    public double getDisconnectFinalKillPoints() {
        return disconnectFinalKillPoints;
    }

    public double getWinnerBonusPoints() {
        return winnerBonusPoints;
    }

    /**
     * 按优先级解析团灭顺位得分表：by-group -> by-team-count -> default。
     */
    public List<Double> resolveEliminationOrderPoints(String arenaGroup, int participatingTeamCount) {
        YamlConfiguration yml = getYml();

        if (arenaGroup != null && !arenaGroup.isEmpty()) {
            ConfigurationSection groupSection = yml.getConfigurationSection(PATH_SCORING_ELIMINATION_BY_GROUP);
            if (groupSection != null) {
                for (String key : groupSection.getKeys(false)) {
                    if (key.equalsIgnoreCase(arenaGroup)) {
                        List<Double> groupList = readDoubleList(groupSection, key);
                        if (!groupList.isEmpty()) return groupList;
                    }
                }
            }
        }

        ConfigurationSection countSection = yml.getConfigurationSection(PATH_SCORING_ELIMINATION_BY_COUNT);
        if (countSection != null) {
            String key = String.valueOf(participatingTeamCount);
            if (countSection.contains(key)) {
                List<Double> countList = readDoubleList(countSection, key);
                if (!countList.isEmpty()) return countList;
            }
        }

        List<Double> defaultList = readDoubleList(yml, PATH_SCORING_ELIMINATION_DEFAULT);
        if (!defaultList.isEmpty()) return defaultList;
        return Arrays.asList(0.0, 2.0, 4.0, 8.0);
    }

    private static List<Double> readDoubleList(ConfigurationSection section, String path) {
        List<?> raw = section.getList(path);
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<Double> result = new ArrayList<>(raw.size());
        for (Object item : raw) {
            if (item instanceof Number) {
                double val = ((Number) item).doubleValue();
                if (Double.isFinite(val)) result.add(val);
            } else if (item != null) {
                try {
                    double val = Double.parseDouble(String.valueOf(item).trim());
                    if (Double.isFinite(val)) result.add(val);
                } catch (NumberFormatException ignored) {
                    // 跳过无法解析的项
                }
            }
        }
        return result;
    }

    public void setFeatureEnabled(boolean value) {
        set(PATH_ENABLED, value);
        this.enabled = value;
        syncReloadServiceSnapshot();
    }

    public void setRecordingEnabled(boolean value) {
        set(PATH_RECORDING_ENABLED, value);
        this.recordingEnabled = value;
        syncReloadServiceSnapshot();
    }

    public void setScoringEnabled(boolean value) {
        set(PATH_SCORING_ENABLED, value);
        this.scoringEnabled = value;
        syncReloadServiceSnapshot();
    }

    private void syncReloadServiceSnapshot() {
        if (BedWars.configurationReloadService != null) {
            BedWars.configurationReloadService.syncManagedConfig("hmo.yml", this);
        }
    }

    /**
     * 格式化分数显示：整数去掉 .0，小数最多保留两位。
     */
    public static String formatPoints(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(Locale.ROOT, "%.2f", value).replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
