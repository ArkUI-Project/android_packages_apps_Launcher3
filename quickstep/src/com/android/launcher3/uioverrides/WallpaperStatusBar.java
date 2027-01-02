/*
 * Copyright (C) 2026 The ArkUI Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.uioverrides;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;

import android.app.WallpaperColors;
import android.app.WallpaperManager;
import android.graphics.RectF;
import android.util.Log;

import com.android.launcher3.R;
import com.android.launcher3.util.SystemUiController;
import com.android.launcher3.util.Themes;

import java.util.List;

/**
 * Chooses dark or light status bar icons by the strip of the wallpaper behind them. The theme of the
 * launcher goes by the whole picture, so a picture that is only bright at the top would get white icons.
 */
final class WallpaperStatusBar implements WallpaperManager.LocalWallpaperColorConsumer {
    private static final String TAG = "WallpaperStatusBar";
    /** The edges are left out: a region that ends exactly at a page's edge has no width there. */
    private static final RectF STRIP = new RectF(0.02f, 0f, 0.98f, 0.05f);
    /** White icons have less than 2.4:1 contrast on anything brighter. */
    private static final float BRIGHT = 0.4f;

    private final QuickstepLauncher mLauncher;
    private final WallpaperManager mWallpaperManager;

    WallpaperStatusBar(QuickstepLauncher launcher) {
        mLauncher = launcher;
        mWallpaperManager = launcher.getSystemService(WallpaperManager.class);
        try {
            mWallpaperManager.addOnColorsChangedListener(
                    this, List.of(STRIP), WallpaperManager.FLAG_SYSTEM);
        } catch (RuntimeException e) {
            Log.w(TAG, "no colours of the wallpaper's top, the theme decides", e);
        }
    }

    void destroy() {
        mWallpaperManager.removeOnColorsChangedListener(this);
    }

    @Override
    public void onColorsChanged(RectF area, WallpaperColors colors) {
        if (colors == null) return;
        final boolean bright = colors.getPrimaryColor().luminance() > BRIGHT;
        MAIN_EXECUTOR.execute(() -> apply(bright));
    }

    private void apply(boolean bright) {
        if (mLauncher.isDestroyed()) return;
        final boolean darkText = Themes.getAttrBoolean(mLauncher, R.attr.isWorkspaceDarkText);
        mLauncher.getSystemUiController().updateUiState(SystemUiController.UI_STATE_BASE_WINDOW,
                (darkText ? SystemUiController.FLAG_LIGHT_NAV : SystemUiController.FLAG_DARK_NAV)
                | (bright ? SystemUiController.FLAG_LIGHT_STATUS
                        : SystemUiController.FLAG_DARK_STATUS));
        mLauncher.getRootView().getSysUiScrim().setTopScrimAllowed(!bright);
    }
}
