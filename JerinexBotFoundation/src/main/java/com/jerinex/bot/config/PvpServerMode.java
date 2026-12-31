package com.jerinex.bot.config;

public final class PvpServerMode {
    private static volatile boolean enabled;
    private PvpServerMode() {}
    public static boolean isEnabled() { return enabled; }
    public static void setEnabled(boolean value) { enabled = value; }
}
