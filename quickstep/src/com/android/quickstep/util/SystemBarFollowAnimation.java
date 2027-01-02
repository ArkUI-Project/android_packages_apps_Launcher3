/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package com.android.quickstep.util;

import static android.view.WindowManager.LayoutParams.TYPE_STATUS_BAR;

import android.graphics.Rect;
import android.view.RemoteAnimationTarget;
import android.view.SurfaceControl;

import com.android.wm.shell.shared.compat.AnimatedSurface;

/** Keep the real status bar inside the app crop in the same transaction as the app. */
public final class SystemBarFollowAnimation {
    private SystemBarFollowAnimation() { }

    // Launch and widget animations use AnimatedSurface on Android 17.
    public static SurfaceTransaction.SurfaceProperties forTarget(SurfaceTransaction transaction,
            AnimatedSurface[] nonApps, AnimatedSurface app) {
        if (nonApps != null && app.rotationChange == 0) {
            for (AnimatedSurface bar : nonApps) {
                if (bar.windowType == TYPE_STATUS_BAR && bar.taskId == app.taskId) {
                    return fit(transaction, app.leash, bar.leash, bar.screenSpaceBounds.width());
                }
            }
        }
        return transaction.forSurface(app.leash);
    }

    // Recents and back-to-home springs still receive RemoteAnimationTarget arrays.
    public static SurfaceTransaction.SurfaceProperties forTarget(SurfaceTransaction transaction,
            RemoteAnimationTarget[] nonApps, RemoteAnimationTarget app) {
        if (nonApps != null && app.rotationChange == 0) {
            for (RemoteAnimationTarget bar : nonApps) {
                if (bar.windowType == TYPE_STATUS_BAR && bar.taskId == app.taskId) {
                    return fit(transaction, app.leash, bar.leash, bar.screenSpaceBounds.width());
                }
            }
        }
        return transaction.forSurface(app.leash);
    }

    private static SurfaceTransaction.SurfaceProperties fit(SurfaceTransaction transaction,
            SurfaceControl app, SurfaceControl bar, int sourceWidth) {
        if (sourceWidth <= 0 || !app.isValid()) return transaction.forSurface(app);
        return transaction.new SurfaceProperties(app) {
            @Override public SurfaceTransaction.SurfaceProperties setWindowCrop(Rect crop) {
                super.setWindowCrop(crop);
                // Only the local transform changes. The child inherits app scale and alpha.
                if (bar.isValid() && crop != null && !crop.isEmpty()) {
                    float scale = crop.width() / (float) sourceWidth;
                    transaction.getTransaction().setMatrix(bar, scale, 0, 0, scale)
                            .setPosition(bar, crop.left, crop.top);
                }
                return this;
            }
        };
    }
}
