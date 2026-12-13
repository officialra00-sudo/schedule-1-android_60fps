package com.schedule1.recomp;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.GameManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import java.util.Locale;

/**
 * Graphics & performance settings (FPS cap, render resolution, quality level, LOD, textures,
 * shadows, FPS overlay) with device profiles. Values are stored in the launcher prefs, passed to
 * the :game process as intent extras and enforced natively at the Unity iCall boundary
 * (runtime/s1_il2cpp_so.c, s1_gfx_*), so the game's own settings menu cannot undo them.
 */
final class GraphicsSettings {
    private static final String TAG = "ScheduleI-Recomp";

    /* Profiles (stored as ids, not spinner positions). */
    static final String PROFILE_AUTO     = "auto";
    static final String PROFILE_LEGION   = "legion_tab5";
    static final String PROFILE_BALANCED = "balanced";
    static final String PROFILE_PERF     = "performance";
    static final String PROFILE_QUALITY  = "quality";
    static final String PROFILE_BATTERY  = "battery";
    static final String PROFILE_CUSTOM   = "custom";
    static final String[] PROFILE_IDS = {
        PROFILE_AUTO, PROFILE_LEGION, PROFILE_BALANCED, PROFILE_PERF, PROFILE_QUALITY, PROFILE_BATTERY, PROFILE_CUSTOM
    };

    /* Option values in spinner order (labels: gfx_*_labels string-arrays, EN + DE). */
    static final int FPS_MAX = -1; /* resolved to the display's highest refresh rate */
    static final int[] FPS_VALUES     = {0, 30, 45, 60, 90, 120, FPS_MAX};
    static final int[] SCALE_VALUES   = {100, 85, 75, 67, 60, 50};
    static final int[] QUALITY_VALUES = {-1, 0, 1, 2, 3};
    static final int[] LOD_VALUES     = {0, 50, 75, 100, 150, 200}; /* lodBias x100, 0 = game default */
    static final int[] TEX_VALUES     = {-1, 0, 1, 2};

    private static final String K_PROFILE = "gfx_profile";
    private static final String K_FPS     = "gfx_fps";
    private static final String K_SCALE   = "gfx_scale";
    private static final String K_QUALITY = "gfx_quality";
    private static final String K_LOD     = "gfx_lod";
    private static final String K_TEX     = "gfx_tex";
    private static final String K_SHADOWS = "gfx_shadows";
    private static final String K_OVERLAY = "gfx_fps_overlay";

    static final class Config {
        String profile = PROFILE_AUTO;
        int fps = 60;
        int scalePct = 75;
        int quality = -1;
        int lodX100 = 0;
        int texLimit = -1;
        boolean shadows = true;
        boolean fpsOverlay = false;

        Config copy() {
            Config c = new Config();
            c.profile = profile; c.fps = fps; c.scalePct = scalePct; c.quality = quality;
            c.lodX100 = lodX100; c.texLimit = texLimit; c.shadows = shadows; c.fpsOverlay = fpsOverlay;
            return c;
        }

        String describe() {
            return String.format(Locale.US,
                "profile=%s fps=%s scale=%d%% quality=%s lodBias=%s textures=%s shadows=%s overlay=%s",
                profile, fps == 0 ? "game" : (fps == FPS_MAX ? "max" : String.valueOf(fps)), scalePct,
                quality < 0 ? "game" : String.valueOf(quality),
                lodX100 <= 0 ? "game" : String.format(Locale.US, "%.2f", lodX100 / 100f),
                texLimit < 0 ? "game" : ("1/" + (1 << texLimit)),
                shadows ? "on" : "off", fpsOverlay ? "on" : "off");
        }
    }

    private GraphicsSettings() {}

    /* ---------------- Device detection ---------------- */

    /**
     * Lenovo Legion Tab Gen 5 (8.8", 3040x1904, 165 Hz, Snapdragon 8 Elite Gen 5 / Adreno 840).
     * Gen 4 shares panel and class of SoC, so the same tuning applies. Detected by vendor + panel
     * geometry instead of model codes, which differ per region (Legion Tab vs. Legion Y700).
     */
    static boolean isLegionTab3k(Context ctx) {
        String man = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(Locale.US);
        String model = Build.MODEL == null ? "" : Build.MODEL.toLowerCase(Locale.US);
        if (!man.contains("lenovo")) return false;
        if (model.contains("legion") && model.contains("gen 5")) return true;
        int[] panel = nativePanelSize(ctx);
        int lo = Math.min(panel[0], panel[1]), hi = Math.max(panel[0], panel[1]);
        return hi == 3040 && lo == 1904;
    }

    /** Physical panel size in pixels (largest supported mode of the default display). */
    static int[] nativePanelSize(Context ctx) {
        int w = 0, h = 0;
        try {
            Display d = defaultDisplay(ctx);
            if (d != null) {
                for (Display.Mode m : d.getSupportedModes()) {
                    if ((long) m.getPhysicalWidth() * m.getPhysicalHeight() > (long) w * h) {
                        w = m.getPhysicalWidth();
                        h = m.getPhysicalHeight();
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "nativePanelSize failed: " + t);
        }
        if (w <= 0 || h <= 0) {
            android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            w = dm.widthPixels;
            h = dm.heightPixels;
        }
        return new int[] {w, h};
    }

    /** 16 GB class devices report ~15 GB, 12 GB devices ~11.5 GB. Unknown counts as too little. */
    static boolean hasRamForFullTextures(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.totalMem >= 14L * 1024 * 1024 * 1024;
        } catch (Throwable t) {
            Log.w(TAG, "hasRamForFullTextures failed: " + t);
            return false;
        }
    }

    static float maxRefreshRate(Context ctx) {
        float best = 60f;
        try {
            Display d = defaultDisplay(ctx);
            if (d != null) for (Display.Mode m : d.getSupportedModes()) best = Math.max(best, m.getRefreshRate());
        } catch (Throwable ignored) {}
        return best;
    }

    private static Display defaultDisplay(Context ctx) {
        if (ctx instanceof Activity) {
            Display d = activityDisplay((Activity) ctx);
            if (d != null) return d;
        }
        android.hardware.display.DisplayManager dm =
            (android.hardware.display.DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        return dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
    }

    @SuppressWarnings("deprecation")
    private static Display activityDisplay(Activity a) {
        try {
            if (Build.VERSION.SDK_INT >= 30) return a.getDisplay();
            return a.getWindowManager().getDefaultDisplay(); /* minSdk 29 */
        } catch (Throwable t) {
            return null;
        }
    }

    /** Android 13+ Game Dashboard / Legion Space game mode (battery / performance / standard). */
    static int systemGameMode(Context ctx) {
        if (Build.VERSION.SDK_INT < 33) return 0;
        try {
            GameManager gm = ctx.getSystemService(GameManager.class);
            return gm != null ? gm.getGameMode() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /* ---------------- Profiles ---------------- */

    /** Resolves "auto" to a concrete profile id for this device. */
    static String resolveAuto(Context ctx) {
        int gm = systemGameMode(ctx);
        if (gm == 3 /* GameManager.GAME_MODE_BATTERY */) return PROFILE_BATTERY;
        if (isLegionTab3k(ctx)) return PROFILE_LEGION;
        if (gm == 2 /* GameManager.GAME_MODE_PERFORMANCE */) return PROFILE_PERF;
        return PROFILE_BALANCED;
    }

    /** Fills the detail values of a profile (keeps overlay flag and profile id). */
    static void applyProfile(Context ctx, Config c, String profile) {
        String p = PROFILE_AUTO.equals(profile) ? resolveAuto(ctx) : profile;
        switch (p) {
            case PROFILE_LEGION:
                /* Locked 60 FPS on a 120 Hz mode (even frame pacing, low touch latency),
                 * ~2036x1274 render target: still sharp at 408 ppi, ~55% fewer pixels than 3K.
                 * High quality, shadows on. Full-res textures only with 16 GB RAM: on the 12 GB model
                 * the game then needs ~10 GB (5.5 GB of it GPU memory), so kswapd keeps a big core busy
                 * and the frame rate collapses to 11-33 FPS. */
                set(c, 60, 67, 2, 0, hasRamForFullTextures(ctx) ? 0 : 1, true);
                break;
            case PROFILE_PERF:
                set(c, 90, 67, 1, 0, -1, true);
                break;
            case PROFILE_QUALITY:
                set(c, 60, 85, 3, 150, 0, true);
                break;
            case PROFILE_BATTERY:
                set(c, 30, 60, 0, 75, 1, false);
                break;
            case PROFILE_BALANCED:
                set(c, 60, 75, -1, 0, -1, true);
                break;
            default:
                break; /* custom: keep values */
        }
        c.profile = profile;
    }

    private static void set(Config c, int fps, int scale, int quality, int lod, int tex, boolean shadows) {
        c.fps = fps; c.scalePct = scale; c.quality = quality; c.lodX100 = lod; c.texLimit = tex; c.shadows = shadows;
    }

    /* ---------------- Persistence ---------------- */

    static Config load(Context ctx, SharedPreferences p) {
        Config c = new Config();
        c.profile = p.getString(K_PROFILE, PROFILE_AUTO);
        c.fpsOverlay = p.getBoolean(K_OVERLAY, false);
        if (PROFILE_CUSTOM.equals(c.profile)) {
            c.fps = p.getInt(K_FPS, 60);
            c.scalePct = p.getInt(K_SCALE, 75);
            c.quality = p.getInt(K_QUALITY, -1);
            c.lodX100 = p.getInt(K_LOD, 0);
            c.texLimit = p.getInt(K_TEX, -1);
            c.shadows = p.getBoolean(K_SHADOWS, true);
        } else {
            applyProfile(ctx, c, c.profile); /* presets are always re-derived (device / game mode) */
        }
        return c;
    }

    static void save(SharedPreferences p, Config c) {
        p.edit()
            .putString(K_PROFILE, c.profile)
            .putInt(K_FPS, c.fps)
            .putInt(K_SCALE, c.scalePct)
            .putInt(K_QUALITY, c.quality)
            .putInt(K_LOD, c.lodX100)
            .putInt(K_TEX, c.texLimit)
            .putBoolean(K_SHADOWS, c.shadows)
            .putBoolean(K_OVERLAY, c.fpsOverlay)
            .apply();
    }

    static void putExtras(Intent i, Config c) {
        i.putExtra("s1_gfx_profile", c.profile);
        i.putExtra("s1_gfx_fps", c.fps);
        i.putExtra("s1_gfx_scale", c.scalePct);
        i.putExtra("s1_gfx_quality", c.quality);
        i.putExtra("s1_gfx_lod", c.lodX100);
        i.putExtra("s1_gfx_tex", c.texLimit);
        i.putExtra("s1_gfx_shadows", c.shadows);
        i.putExtra("s1_gfx_overlay", c.fpsOverlay);
    }

    /** Returns null if the launcher sent no graphics settings (keeps old behaviour). */
    static Config fromIntent(Intent i) {
        if (i == null || !i.hasExtra("s1_gfx_fps")) return null;
        Config c = new Config();
        c.profile = i.getStringExtra("s1_gfx_profile");
        c.fps = i.getIntExtra("s1_gfx_fps", 0);
        c.scalePct = i.getIntExtra("s1_gfx_scale", 100);
        c.quality = i.getIntExtra("s1_gfx_quality", -1);
        c.lodX100 = i.getIntExtra("s1_gfx_lod", 0);
        c.texLimit = i.getIntExtra("s1_gfx_tex", -1);
        c.shadows = i.getBooleanExtra("s1_gfx_shadows", true);
        c.fpsOverlay = i.getBooleanExtra("s1_gfx_overlay", false);
        return c;
    }

    static int indexOf(int[] values, int v, int fallback) {
        for (int k = 0; k < values.length; ++k) if (values[k] == v) return k;
        return fallback;
    }

    static int indexOf(String[] values, String v) {
        for (int k = 0; k < values.length; ++k) if (values[k].equals(v)) return k;
        return 0;
    }

    /* ---------------- Game-side application ---------------- */

    /** Effective FPS target for the native side (0 = game default). */
    static int effectiveFps(Context ctx, Config c) {
        if (c.fps == FPS_MAX) return Math.round(maxRefreshRate(ctx));
        return Math.max(0, c.fps);
    }

    /**
     * Picks the display mode for the FPS target: same resolution as the current mode, refresh an
     * integer multiple of the FPS (no judder, e.g. 60 FPS on a 165 Hz panel would stutter).
     * >= 45 FPS: highest such multiple (a late frame costs 1/120 s instead of 1/60 s);
     * < 45 FPS: lowest such multiple (battery). Uncapped: highest refresh.
     */
    static void applyDisplayMode(Activity a, int fps) {
        try {
            Display d = activityDisplay(a);
            if (d == null) return;
            Display.Mode cur = d.getMode();
            Display.Mode best = null;
            for (Display.Mode m : d.getSupportedModes()) {
                if (m.getPhysicalWidth() != cur.getPhysicalWidth() || m.getPhysicalHeight() != cur.getPhysicalHeight()) continue;
                float r = m.getRefreshRate();
                if (fps <= 0) {
                    if (best == null || r > best.getRefreshRate()) best = m;
                    continue;
                }
                float ratio = r / fps;
                if (ratio < 0.98f || Math.abs(ratio - Math.round(ratio)) > 0.02f) continue;
                if (best == null
                        || (fps >= 45 && r > best.getRefreshRate())
                        || (fps < 45 && r < best.getRefreshRate())) best = m;
            }
            if (best == null) return;
            WindowManager.LayoutParams lp = a.getWindow().getAttributes();
            lp.preferredDisplayModeId = best.getModeId();
            a.getWindow().setAttributes(lp);
            Log.i(TAG, "[gfx] display mode " + best.getPhysicalWidth() + "x" + best.getPhysicalHeight()
                + " @ " + best.getRefreshRate() + " Hz for target " + fps + " FPS");
        } catch (Throwable t) {
            Log.w(TAG, "[gfx] applyDisplayMode failed: " + t);
        }
    }
}
