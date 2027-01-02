/*
 * Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.widget;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.test.InstrumentationTestCase;

import com.android.launcher3.Launcher;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Verify discovery and host ownership using temporary IDs only. */
public final class WidgetStackTest extends InstrumentationTestCase {
    public void testRegisteredStackSizes() {
        Context context = getInstrumentation().getTargetContext();
        List<AppWidgetProviderInfo> providers = AppWidgetManager.getInstance(context)
                .getInstalledProvidersForPackage(context.getPackageName(), Process.myUserHandle());
        Set<String> sizes = providers.stream()
                .filter(info -> ArkStackProvider.isStack(context, info))
                .map(info -> info.targetCellWidth + "x" + info.targetCellHeight)
                .collect(Collectors.toSet());
        assertEquals(Set.of("2x2", "4x2", "4x4"), sizes);
    }

    public void testDeletingStackReleasesMembers() throws Throwable {
        Context context = getInstrumentation().getTargetContext();
        if (Launcher.ACTIVITY_TRACKER.getCreatedContext() == null) {
            getInstrumentation().startActivitySync(new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .setComponent(new ComponentName(context,
                            "com.android.launcher3.uioverrides.QuickstepLauncher"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        runTestOnUiThread(() -> {
            Launcher launcher = Launcher.ACTIVITY_TRACKER.getCreatedContext();
            LauncherWidgetHolder holder = launcher.getAppWidgetHolder();
            int owner = holder.allocateAppWidgetId();
            int member = holder.allocateAppWidgetId();
            try {
                assertTrue(owner > 0 && member > 0 && owner != member);
                ArkStackProvider.save(context, owner, List.of(owner, member, member), member);
                assertEquals(List.of(member), ArkStackProvider.members(context, owner));
                assertTrue(ArkStackProvider.retained(context, member));
                holder.deleteAppWidgetId(owner);
                assertFalse(ArkStackProvider.retained(context, member));
                assertTrue(Arrays.stream(holder.getAppWidgetIds())
                        .noneMatch(id -> id == owner || id == member));
            } finally {
                for (int id : holder.getAppWidgetIds()) {
                    if (id == owner || id == member) holder.deleteAppWidgetId(id);
                }
                ArkStackProvider.prefs(context).edit().remove("stack:" + owner)
                        .remove("current:" + owner).apply();
            }
        });
    }
}
