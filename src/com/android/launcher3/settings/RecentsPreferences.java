/*
 * Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Adapted from Launcher3 DesktopAnimationSettings for Android 17.
 */
package com.android.launcher3.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;

import com.android.launcher3.LauncherFiles;

/** The A16 preference keys are retained for restored home-screen backups. */
public final class RecentsPreferences {
    public static final String STACKED = "pref_stacked_recents";

    enum Parameter {
        SPACING("stack_spacing", 28, 10, 60, 1, "%"),
        SCALE("stack_scale_step", 25, 0, 100, 1, "‰"),
        START("swipe_target_start", 32, 20, 60, 1, "%"),
        RANGE("swipe_target_range", 10, 5, 25, 1, "%"),
        FADE("swipe_target_fade", 100, 30, 300, 10, "ms");

        final String key;
        final int initial;
        final int min;
        final int max;
        final int step;
        final String unit;

        Parameter(String name, int initial, int min, int max, int step, String unit) {
            key = "pref_motion_" + name;
            this.initial = initial;
            this.min = min;
            this.max = max;
            this.step = step;
            this.unit = unit;
        }

        int read(SharedPreferences prefs) {
            // A restored value may predate the discrete slider's step size.
            int clamped = Math.max(min, Math.min(max, prefs.getInt(key, initial)));
            return min + Math.round((clamped - min) / (float) step) * step;
        }

        Bundle describe(SharedPreferences prefs) {
            Bundle spec = new Bundle();
            spec.putInt("min", min);
            spec.putInt("max", max);
            spec.putInt("step", step);
            spec.putString("unit", unit);
            spec.putInt("value", read(prefs));
            return spec;
        }
    }

    public final boolean stacked;
    public final float stackSpacing;
    public final float stackScaleStep;
    public final float swipeTargetStart;
    public final float swipeTargetRange;
    public final int swipeTargetFade;

    public static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(LauncherFiles.SHARED_PREFERENCES_KEY,
                Context.MODE_PRIVATE);
    }

    public RecentsPreferences(SharedPreferences prefs) {
        stacked = prefs.getBoolean(STACKED, true);
        stackSpacing = Parameter.SPACING.read(prefs) / 100f;
        stackScaleStep = Parameter.SCALE.read(prefs) / 1000f;
        swipeTargetStart = Parameter.START.read(prefs) / 100f;
        swipeTargetRange = Parameter.RANGE.read(prefs) / 100f;
        swipeTargetFade = Parameter.FADE.read(prefs);
    }

    public static boolean affectsStack(String key) {
        return key == null || STACKED.equals(key) || Parameter.SPACING.key.equals(key)
                || Parameter.SCALE.key.equals(key);
    }
}
