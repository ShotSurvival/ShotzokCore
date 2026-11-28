package com.shotzok.events;

import java.util.ArrayList;
import java.util.List;

public final class EventPreset {
    private String id;
    private String name;
    private String themeId;
    private Long seed;
    private int startRadius;
    private int minimumRadius;
    private int shrinkDelaySeconds;
    private int shrinkBlocks;
    private int shrinkIntervalSeconds;
    private String kitId;
    private int minimumPlayers;
    private int maximumPlayers;
    private int maximumWinners;
    private int joinSeconds;
    private boolean allowEnderPearls;
    private boolean allowBlockBreak;
    private boolean allowBlockPlace;
    private int disconnectGraceSeconds;
    private DisconnectPolicy disconnectPolicy;
    private final List<String> winnerCommands;

    public EventPreset(String id, String name, String themeId, Long seed, int startRadius, int minimumRadius,
                       int shrinkDelaySeconds, int shrinkBlocks, int shrinkIntervalSeconds, String kitId,
                       int minimumPlayers, int maximumPlayers, int maximumWinners, int joinSeconds,
                       boolean allowEnderPearls, boolean allowBlockBreak, boolean allowBlockPlace,
                       int disconnectGraceSeconds, DisconnectPolicy disconnectPolicy, List<String> winnerCommands) {
        this.id = clean(id);
        this.name = name == null ? "" : name.trim();
        this.themeId = clean(themeId);
        this.seed = seed;
        this.startRadius = startRadius;
        this.minimumRadius = minimumRadius;
        this.shrinkDelaySeconds = shrinkDelaySeconds;
        this.shrinkBlocks = shrinkBlocks;
        this.shrinkIntervalSeconds = shrinkIntervalSeconds;
        this.kitId = clean(kitId);
        this.minimumPlayers = minimumPlayers;
        this.maximumPlayers = maximumPlayers;
        this.maximumWinners = maximumWinners;
        this.joinSeconds = joinSeconds;
        this.allowEnderPearls = allowEnderPearls;
        this.allowBlockBreak = allowBlockBreak;
        this.allowBlockPlace = allowBlockPlace;
        this.disconnectGraceSeconds = disconnectGraceSeconds;
        this.disconnectPolicy = disconnectPolicy == null ? DisconnectPolicy.ELIMINATE : disconnectPolicy;
        this.winnerCommands = new ArrayList<>(winnerCommands == null ? List.of() : winnerCommands);
    }

    public EventPreset copy() {
        return new EventPreset(id, name, themeId, seed, startRadius, minimumRadius, shrinkDelaySeconds,
                shrinkBlocks, shrinkIntervalSeconds, kitId, minimumPlayers, maximumPlayers, maximumWinners,
                joinSeconds, allowEnderPearls, allowBlockBreak, allowBlockPlace, disconnectGraceSeconds,
                disconnectPolicy, winnerCommands);
    }

    public String id() { return id; }
    public void setId(String id) { this.id = clean(id); }
    public String name() { return name; }
    public void setName(String name) { this.name = name == null ? "" : name.trim(); }
    public String themeId() { return themeId; }
    public void setThemeId(String themeId) { this.themeId = clean(themeId); }
    public Long seed() { return seed; }
    public void setSeed(Long seed) { this.seed = seed; }
    public int startRadius() { return startRadius; }
    public void setStartRadius(int startRadius) { this.startRadius = startRadius; }
    public int minimumRadius() { return minimumRadius; }
    public void setMinimumRadius(int minimumRadius) { this.minimumRadius = minimumRadius; }
    public int shrinkDelaySeconds() { return shrinkDelaySeconds; }
    public void setShrinkDelaySeconds(int value) { this.shrinkDelaySeconds = value; }
    public int shrinkBlocks() { return shrinkBlocks; }
    public void setShrinkBlocks(int value) { this.shrinkBlocks = value; }
    public int shrinkIntervalSeconds() { return shrinkIntervalSeconds; }
    public void setShrinkIntervalSeconds(int value) { this.shrinkIntervalSeconds = value; }
    public String kitId() { return kitId; }
    public void setKitId(String kitId) { this.kitId = clean(kitId); }
    public int minimumPlayers() { return minimumPlayers; }
    public void setMinimumPlayers(int value) { this.minimumPlayers = value; }
    public int maximumPlayers() { return maximumPlayers; }
    public void setMaximumPlayers(int value) { this.maximumPlayers = value; }
    public int maximumWinners() { return maximumWinners; }
    public void setMaximumWinners(int value) { this.maximumWinners = value; }
    public int joinSeconds() { return joinSeconds; }
    public void setJoinSeconds(int value) { this.joinSeconds = value; }
    public boolean allowEnderPearls() { return allowEnderPearls; }
    public void setAllowEnderPearls(boolean value) { this.allowEnderPearls = value; }
    public boolean allowBlockBreak() { return allowBlockBreak; }
    public void setAllowBlockBreak(boolean value) { this.allowBlockBreak = value; }
    public boolean allowBlockPlace() { return allowBlockPlace; }
    public void setAllowBlockPlace(boolean value) { this.allowBlockPlace = value; }
    public int disconnectGraceSeconds() { return disconnectGraceSeconds; }
    public void setDisconnectGraceSeconds(int value) { this.disconnectGraceSeconds = value; }
    public DisconnectPolicy disconnectPolicy() { return disconnectPolicy; }
    public void setDisconnectPolicy(DisconnectPolicy value) {
        this.disconnectPolicy = value == null ? DisconnectPolicy.ELIMINATE : value;
    }
    public List<String> winnerCommands() { return List.copyOf(winnerCommands); }
    public void setWinnerCommands(List<String> commands) {
        winnerCommands.clear();
        if (commands != null) {
            commands.stream().map(String::trim).filter(value -> !value.isBlank()).forEach(winnerCommands::add);
        }
    }
    public void addWinnerCommand(String command) {
        if (command != null && !command.trim().isBlank()) {
            winnerCommands.add(command.trim().replaceFirst("^/+", ""));
        }
    }
    public void removeWinnerCommand(int index) {
        if (index >= 0 && index < winnerCommands.size()) {
            winnerCommands.remove(index);
        }
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
