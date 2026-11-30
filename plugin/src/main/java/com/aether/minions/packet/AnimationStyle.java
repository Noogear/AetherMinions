package com.aether.minions.packet;

/**
 * Declarative animation motion profiles for virtual minion primary entities.
 */
public enum AnimationStyle {
    SWING,
    CHOP,
    CAST,
    HARVEST,
    FEED,
    INSPECT,
    NONE;

    public static AnimationStyle fromStrategy(String strategyId) {
        if (strategyId == null) {
            return SWING;
        }
        return switch (strategyId.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "lumberjack" -> CHOP;
            case "fisher" -> CAST;
            case "farmer", "collector" -> HARVEST;
            case "feeder" -> FEED;
            case "seller" -> INSPECT;
            default -> SWING;
        };
    }
}
