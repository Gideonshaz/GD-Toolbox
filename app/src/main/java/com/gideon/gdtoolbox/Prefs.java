package com.gideon.gdtoolbox;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * App-side settings. Stored under the module package so the Xposed hook can read
 * them via XSharedPreferences (LSPosed makes this prefs file readable to the hook).
 */
public final class Prefs {
    public static final String FILE = "config";
    public static final String KEY_PTT = "ptt_mode"; // true = send our audio as a voice note

    private Prefs() {}

    public static SharedPreferences get(Context ctx) {
        // MODE_WORLD_READABLE is deprecated but LSPosed tolerates it for XSharedPreferences.
        try {
            //noinspection deprecation
            return ctx.getSharedPreferences(FILE, Context.MODE_WORLD_READABLE);
        } catch (SecurityException e) {
            return ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        }
    }

    public static boolean isPtt(Context ctx) {
        return get(ctx).getBoolean(KEY_PTT, true);
    }

    public static void setPtt(Context ctx, boolean on) {
        get(ctx).edit().putBoolean(KEY_PTT, on).apply();
    }

    // ===== Mock GPS spot (stored as Strings to keep full precision) =====
    public static final String KEY_MOCK_LAT = "mock_lat";
    public static final String KEY_MOCK_LNG = "mock_lng";
    public static final String KEY_MOCK_ERR = "mock_err";

    public static boolean hasSpot(Context ctx) {
        return getSpot(ctx) != null;
    }

    /** Returns {lat, lng} or null if nothing saved. */
    public static Double[] getSpot(Context ctx) {
        SharedPreferences sp = get(ctx);
        String la = sp.getString(KEY_MOCK_LAT, null);
        String lo = sp.getString(KEY_MOCK_LNG, null);
        if (la == null || lo == null) return null;
        try {
            return new Double[]{Double.valueOf(la), Double.valueOf(lo)};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static void setSpot(Context ctx, double lat, double lng) {
        get(ctx).edit()
                .putString(KEY_MOCK_LAT, String.valueOf(lat))
                .putString(KEY_MOCK_LNG, String.valueOf(lng))
                .apply();
    }

    public static String getMockError(Context ctx) {
        return get(ctx).getString(KEY_MOCK_ERR, "");
    }

    public static void setMockError(Context ctx, String msg) {
        get(ctx).edit().putString(KEY_MOCK_ERR, msg == null ? "" : msg).apply();
    }
}
