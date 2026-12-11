package com.mica.browser.app;

/**
 * Production back priority shared by both MainActivity entry points.
 * Actions are queried lazily: a consumed stage must not inspect or mutate lower layers.
 * This class has no Android dependency; testing it does not test Activity wiring or gestures.
 */
public final class BackNavigation {
    public enum Stage { FULLSCREEN, SHEET, TABS, READING, WEB_HISTORY, HOME }

    public interface Actions {
        /** Inspect this stage and perform its action only when it can consume back. */
        boolean tryConsume(Stage stage);
    }

    private static final Stage[] ORDER = Stage.values();

    private BackNavigation() {}

    public static boolean dispatch(Actions actions) {
        for (Stage stage : ORDER) {
            if (actions.tryConsume(stage)) return true;
        }
        return false;
    }
}
