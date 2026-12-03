package tech.limeng.meetingnotes.saver;

import android.content.Context;
import android.content.SharedPreferences;

/** 开关和「最近存了什么」。界面和通知都从这里读 */
final class Prefs {
    private Prefs() {
    }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("saver", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return p(c).getBoolean("enabled", true);
    }

    static void setEnabled(Context c, boolean on) {
        p(c).edit().putBoolean("enabled", on).apply();
    }

    static void recordSaved(Context c, String name) {
        // 存成了一次，之前那条「被拒的来源」就不用再挂在界面上
        p(c).edit().putString("lastName", name).putLong("lastAt", System.currentTimeMillis()).remove("refused").apply();
    }

    static String lastName(Context c) {
        return p(c).getString("lastName", null);
    }

    static long lastAt(Context c) {
        return p(c).getLong("lastAt", 0);
    }

    static void recordRefused(Context c, String origin) {
        p(c).edit().putString("refused", origin).apply();
    }

    static String refused(Context c) {
        return p(c).getString("refused", null);
    }
}
