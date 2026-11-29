package com.andrei1058.bedwars.hmo;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 队伍与玩家的多维度计分明细数据结构。
 */
public final class HmoScoreEntry {

    private HmoScoreEntry() {
    }

    /**
     * 队伍与玩家共用的事件得分基础结构。
     */
    public abstract static class EventScore {
        protected int bedBreakCount;
        protected double bedBreakPoints;
        protected int finalKillCount;
        protected double finalKillPoints;
        protected int disconnectFinalKillCount;
        protected double disconnectFinalKillPoints;
        protected int regularKillCount;
        protected double regularKillPoints;

        protected void addBedBreak(double points) {
            this.bedBreakCount++;
            this.bedBreakPoints += points;
        }

        protected void addFinalKill(double points, boolean disconnectKill) {
            if (disconnectKill) {
                this.disconnectFinalKillCount++;
                this.disconnectFinalKillPoints += points;
            } else {
                this.finalKillCount++;
                this.finalKillPoints += points;
            }
        }

        protected void addRegularKill(double points) {
            this.regularKillCount++;
            this.regularKillPoints += points;
        }

        public int getBedBreakCount() {
            return bedBreakCount;
        }

        public double getBedBreakPoints() {
            return bedBreakPoints;
        }

        public int getFinalKillCount() {
            return finalKillCount;
        }

        public double getFinalKillPoints() {
            return finalKillPoints;
        }

        public int getDisconnectFinalKillCount() {
            return disconnectFinalKillCount;
        }

        public double getDisconnectFinalKillPoints() {
            return disconnectFinalKillPoints;
        }

        public int getTotalFinalKillCount() {
            return finalKillCount + disconnectFinalKillCount;
        }

        public double getTotalFinalKillPoints() {
            return finalKillPoints + disconnectFinalKillPoints;
        }

        public int getRegularKillCount() {
            return regularKillCount;
        }

        public double getRegularKillPoints() {
            return regularKillPoints;
        }

        public double getTotalPoints() {
            return bedBreakPoints + finalKillPoints + disconnectFinalKillPoints + regularKillPoints;
        }
    }

    public static class PlayerScore extends EventScore {
        private final UUID uuid;
        private String name;

        public PlayerScore(UUID uuid, String name) {
            this.uuid = uuid;
            this.name = name == null ? uuid.toString() : name;
        }

        public UUID getUuid() {
            return uuid;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            if (name != null && !name.isEmpty()) {
                this.name = name;
            }
        }
    }

    public static class TeamScore extends EventScore {
        private final String teamName;
        private final String colorName;
        private final String chatColor;
        private final Map<UUID, PlayerScore> players = new LinkedHashMap<>();

        // 团灭顺位（1 = 第一个被团灭；0 = 未记录）
        private int eliminationOrder;
        // 最终排名（1 = 第一名/获胜队伍；0 = 平局/未结算）
        private int placementRank;
        private double placementPoints;
        private double winnerBonusPoints;
        private boolean winner;

        public TeamScore(String teamName, String colorName, String chatColor) {
            this.teamName = teamName;
            this.colorName = colorName;
            this.chatColor = chatColor == null ? "" : chatColor;
        }

        public String getTeamName() {
            return teamName;
        }

        public String getColorName() {
            return colorName;
        }

        public String getChatColor() {
            return chatColor;
        }

        public PlayerScore getOrCreatePlayer(UUID uuid, String name) {
            PlayerScore score = players.get(uuid);
            if (score == null) {
                score = new PlayerScore(uuid, name);
                players.put(uuid, score);
            } else {
                score.setName(name);
            }
            return score;
        }

        public Map<UUID, PlayerScore> getPlayers() {
            return Collections.unmodifiableMap(players);
        }

        public void recordBedBreak(UUID playerId, String playerName, double points) {
            addBedBreak(points);
            if (playerId != null) {
                getOrCreatePlayer(playerId, playerName).addBedBreak(points);
            }
        }

        public void recordFinalKill(UUID playerId, String playerName, double points, boolean disconnectKill) {
            addFinalKill(points, disconnectKill);
            if (playerId != null) {
                getOrCreatePlayer(playerId, playerName).addFinalKill(points, disconnectKill);
            }
        }

        public void recordRegularKill(UUID playerId, String playerName, double points) {
            addRegularKill(points);
            if (playerId != null) {
                getOrCreatePlayer(playerId, playerName).addRegularKill(points);
            }
        }

        public int getEliminationOrder() {
            return eliminationOrder;
        }

        public void setEliminationOrder(int eliminationOrder) {
            this.eliminationOrder = eliminationOrder;
        }

        public int getPlacementRank() {
            return placementRank;
        }

        public void setPlacementRank(int placementRank) {
            this.placementRank = placementRank;
        }

        public double getPlacementPoints() {
            return placementPoints;
        }

        public void setPlacementPoints(double placementPoints) {
            this.placementPoints = placementPoints;
        }

        public double getWinnerBonusPoints() {
            return winnerBonusPoints;
        }

        public void setWinnerBonusPoints(double winnerBonusPoints) {
            this.winnerBonusPoints = winnerBonusPoints;
        }

        public boolean isWinner() {
            return winner;
        }

        public void setWinner(boolean winner) {
            this.winner = winner;
        }

        @Override
        public double getTotalPoints() {
            return super.getTotalPoints() + placementPoints + winnerBonusPoints;
        }
    }
}
