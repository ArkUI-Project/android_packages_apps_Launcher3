/*
 * Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Android 17 to share the desktop mode, Ask AI and recents preferences.
 */
package com.android.launcher3.settings;

import static android.Manifest.permission.WRITE_SECURE_SETTINGS;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

import com.android.launcher3.settings.RecentsPreferences.Parameter;

/** Restricted bridge to Launcher's backed-up preferences. */
public final class DesktopSettingsProvider extends ContentProvider {
    private static final String STANDARD = "pref_standard_desktop";
    private static final String ASK_AI = "pref_show_ask_ai";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String key, Bundle extras) {
        // ContentProvider.call does not enforce the manifest permission for us.
        getContext().enforceCallingOrSelfPermission(WRITE_SECURE_SETTINGS,
                "Desktop settings require system Settings access");
        final long token = Binder.clearCallingIdentity();
        try {
            SharedPreferences prefs = RecentsPreferences.preferences(getContext());
            switch (method) {
                case "get_preferences":
                    break;
                case "set_preference":
                    put(prefs.edit(), key, extras == null ? null : extras.get("value"));
                    break;
                case "reset_recents_preferences":
                    SharedPreferences.Editor edit = prefs.edit()
                            .remove(RecentsPreferences.STACKED).remove(ASK_AI).remove(STANDARD);
                    for (Parameter param : Parameter.values()) edit.remove(param.key);
                    edit.apply();
                    break;
                default:
                    throw new IllegalArgumentException("Unknown desktop setting method");
            }
            Bundle result = new Bundle();
            result.putBoolean(STANDARD, prefs.getBoolean(STANDARD, false));
            result.putBoolean(ASK_AI, prefs.getBoolean(ASK_AI, true));
            result.putBoolean(RecentsPreferences.STACKED,
                    prefs.getBoolean(RecentsPreferences.STACKED, true));
            for (Parameter param : Parameter.values()) {
                result.putBundle(param.key, param.describe(prefs));
            }
            return result;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static void put(SharedPreferences.Editor editor, String key, Object value) {
        if ((RecentsPreferences.STACKED.equals(key) || ASK_AI.equals(key) || STANDARD.equals(key))
                && value instanceof Boolean enabled) {
            editor.putBoolean(key, enabled).apply();
            return;
        }
        for (Parameter param : Parameter.values()) {
            if (param.key.equals(key) && value instanceof Integer v
                    && v >= param.min && v <= param.max && (v - param.min) % param.step == 0) {
                editor.putInt(key, v).apply();
                return;
            }
        }
        throw new IllegalArgumentException("Unsupported desktop preference or value");
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
            String[] args, String sortOrder) { throw new UnsupportedOperationException(); }
    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }
    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
    @Override public String getType(Uri uri) { return null; }
}
