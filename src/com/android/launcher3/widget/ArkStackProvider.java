// SPDX-License-Identifier: Apache-2.0
package com.android.launcher3.widget;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.Toast;

import com.android.launcher3.Launcher;
import com.android.launcher3.R;

import java.util.ArrayList;
import java.util.List;

public class ArkStackProvider extends AppWidgetProvider {
    public static final class Square extends ArkStackProvider {}
    public static final class Wide extends ArkStackProvider {}
    public static final class Large extends ArkStackProvider {}

    static final int CONFIG = 0x4a71;
    static final int LIMIT = 8;

    static boolean isStack(Context context, AppWidgetProviderInfo info) {
        if (info == null || info.provider == null
                || !context.getPackageName().equals(info.provider.getPackageName())) return false;
        String name = info.provider.getClassName();
        return Square.class.getName().equals(name) || Wide.class.getName().equals(name)
                || Large.class.getName().equals(name);
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("ark_widget_stacks", Context.MODE_PRIVATE);
    }

    static ArrayList<Integer> members(Context c, int owner) {
        ArrayList<Integer> result = new ArrayList<>();
        String value = prefs(c).getString("stack:" + owner, "");
        for (String part : value.split(",")) {
            if (part.isEmpty()) continue;
            try {
                int id = Integer.parseInt(part);
                if (id > 0 && id != owner && !result.contains(id)) result.add(id);
            } catch (NumberFormatException ignored) { }
            if (result.size() == LIMIT) break;
        }
        return result;
    }

    static void save(Context c, int owner, List<Integer> ids, int selected) {
        prefs(c).edit().putString("stack:" + owner, android.text.TextUtils.join(",", ids))
                .putInt("current:" + owner, selected).apply();
    }

    public static boolean retained(Context c, int id) {
        SharedPreferences p = prefs(c);
        if (p.getInt("pending", -1) == id) return true;
        for (String key : p.getAll().keySet()) {
            if (!key.startsWith("stack:")) continue;
            try {
                if (members(c, Integer.parseInt(key.substring(6))).contains(id)) return true;
            } catch (NumberFormatException ignored) {
                // A malformed preference must not interrupt host ID cleanup.
            }
        }
        return false;
    }

    static void release(Context c, LauncherWidgetHolder holder, int owner) {
        SharedPreferences p = prefs(c);
        if (!p.contains("stack:" + owner)) return;
        ArrayList<Integer> ids = members(c, owner);
        p.edit().remove("stack:" + owner).remove("current:" + owner).apply();
        for (int id : ids) holder.deleteAppWidgetId(id);
    }

    public static boolean result(Launcher launcher, int request, int code) {
        if (request != CONFIG) return false;
        SharedPreferences p = prefs(launcher);
        int id = p.getInt("pending", -1);
        int owner = p.getInt("owner", -1);
        if (id <= 0) return true;
        p.edit().remove("pending").remove("owner").apply();
        AppWidgetManager manager = AppWidgetManager.getInstance(launcher);
        ArrayList<Integer> ids = members(launcher, owner);
        if (code == Activity.RESULT_OK && ids.size() < LIMIT
                && isStack(launcher, manager.getAppWidgetInfo(owner))
                && manager.getAppWidgetInfo(id) != null) {
            ids.add(id);
            save(launcher, owner, ids, id);
        } else {
            launcher.getAppWidgetHolder().deleteAppWidgetId(id);
            if (code == Activity.RESULT_OK) {
                Toast.makeText(launcher, R.string.ark_stack_error, Toast.LENGTH_SHORT).show();
            }
        }
        LauncherAppWidgetHostView host = launcher.getWorkspace().getWidgetForAppWidgetId(owner);
        if (host != null && host.getChildAt(0) instanceof ArkWidgetStack stack) stack.reload();
        return true;
    }
}
