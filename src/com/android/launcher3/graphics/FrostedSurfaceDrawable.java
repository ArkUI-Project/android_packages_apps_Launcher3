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

package com.android.launcher3.graphics;

import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewTreeObserver;

import com.android.launcher3.R;
import androidx.core.graphics.ColorUtils;


/** A tonal Material surface with a live, independently rendered blurred backdrop. */
public class FrostedSurfaceDrawable extends GradientDrawable
        implements View.OnAttachStateChangeListener {

    /** Quickstep supplies the platform compositor; SDK-only launcher variants use tonal fill. */
    public interface Backdrop {
        boolean isEnabled();
        default boolean isSuppressed() {
            return false;
        }
        void draw(Canvas canvas, Rect bounds, float radius, float[] radii, int alpha);
        void hide();
        void close();
    }

    public interface BackdropFactory {
        Backdrop create(View owner);
    }

    private static final String ADVANCED_MATERIAL_SETTING = "arkui_advanced_material";

    private static BackdropFactory sBackdropFactory;

    private final View mOwner;
    private final float mDensity;
    private Context mThemeContext;
    private int mSurfaceColorRes;
    private ViewTreeObserver mThemeObserver;
    private final ViewTreeObserver.OnPreDrawListener mThemeListener = () -> {
        refreshThemeColor();
        return true;
    };
    private ContentObserver mMaterialObserver;
    private Backdrop mBackdrop;
    private int mSurfaceColor;
    private float mTintOpacity = 1f;
    private boolean mBlurred;
    private boolean mSuppressed;
    private boolean mAdvancedMaterial;
    private float[] mRadii;
    private boolean mDisposed;

    public static void setBackdropFactory(BackdropFactory factory) {
        sBackdropFactory = factory;
    }

    public FrostedSurfaceDrawable(View owner, int surfaceColor, float radius) {
        mOwner = owner;
        mDensity = owner.getResources().getDisplayMetrics().density;
        mAdvancedMaterial = readAdvancedMaterial();
        setCornerRadius(radius);
        setColor(surfaceColor);
        owner.addOnAttachStateChangeListener(this);
        if (owner.isAttachedToWindow()) {
            attachMaterialObserver();
            attachBackdrop();
        }
    }

    /** Uses the host's system theme even when the owner belongs to a RemoteViews provider. */
    public static FrostedSurfaceDrawable forSystemTheme(
            View owner, Context themeContext, float radius) {
        return forSystemTheme(owner, themeContext, radius, R.color.arkui_widget_surface);
    }

    /** Widgets keep a light dynamic palette even when the launcher switches to night mode. */
    public static FrostedSurfaceDrawable forSystemTheme(
            View owner, Context themeContext, float radius, int colorRes) {
        FrostedSurfaceDrawable surface = new FrostedSurfaceDrawable(owner,
                themeContext.getColor(colorRes), radius);
        surface.mSurfaceColorRes = colorRes;
        surface.mThemeContext = themeContext;
        if (owner.isAttachedToWindow()) surface.attachThemeObserver();
        return surface;
    }

    private void refreshThemeColor() {
        if (mThemeContext == null) return;
        int color = mThemeContext.getColor(mSurfaceColorRes);
        if (color != mSurfaceColor) setColor(color);
    }

    private void attachThemeObserver() {
        if (mDisposed || mThemeContext == null || mThemeObserver != null) return;
        refreshThemeColor();
        // A retained RemoteViews background may have a cached RenderNode after theme changes.
        mThemeObserver = mOwner.getViewTreeObserver();
        mThemeObserver.addOnPreDrawListener(mThemeListener);
    }

    @Override
    public void setColor(int color) {
        mSurfaceColor = color;
        updateFill();
    }

    /** Changes the tint strength without reducing the independent backdrop blur. */
    public void setTintOpacity(float opacity) {
        mTintOpacity = Math.max(0f, Math.min(1f, opacity));
        updateFill();
    }

    private boolean readAdvancedMaterial() {
        return Settings.Global.getInt(
                mOwner.getContext().getContentResolver(), ADVANCED_MATERIAL_SETTING, 1) != 0;
    }

    private void attachMaterialObserver() {
        if (mDisposed || mMaterialObserver != null) return;
        boolean next = readAdvancedMaterial();
        if (next != mAdvancedMaterial) {
            mAdvancedMaterial = next;
            updateFill();
        }
        mMaterialObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                boolean enabled = readAdvancedMaterial();
                if (enabled != mAdvancedMaterial) {
                    mAdvancedMaterial = enabled;
                    updateFill();
                    mOwner.invalidate();
                }
            }
        };
        mOwner.getContext().getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(ADVANCED_MATERIAL_SETTING), false, mMaterialObserver);
    }

    private void updateFill() {
        boolean dark = ColorUtils.calculateLuminance(mSurfaceColor | 0xff000000) < .35;
        int alpha = mBlurred
                ? (mAdvancedMaterial ? (dark ? 104 : 84) : (dark ? 184 : 156))
                : 242;
        super.setColor(ColorUtils.setAlphaComponent(mSurfaceColor,
                Math.round(alpha * mTintOpacity)));
        if (mSuppressed) {
            // Suppress the crisp glass rim when an ancestor (e.g. Workspace during Overview)
            // applies a RenderEffect blur so no sharp outline floats over recents cards.
            super.setStroke(0, Color.TRANSPARENT);
        } else {
            super.setStroke(Math.max(1, Math.round(mDensity * .5f)),
                    ColorUtils.setAlphaComponent(Color.WHITE,
                            mBlurred && mAdvancedMaterial ? (dark ? 48 : 124) : (dark ? 28 : 72)));
        }
    }

    @Override
    public void setCornerRadii(float[] radii) {
        mRadii = radii == null ? null : radii.clone();
        super.setCornerRadii(radii);
    }

    @Override
    public void setCornerRadius(float radius) {
        mRadii = null;
        super.setCornerRadius(radius);
    }

    @Override
    public void setBounds(int left, int top, int right, int bottom) {
        // Circular clock faces keep their shape even when resized to a rectangular grid area.
        if (getShape() == OVAL) {
            int size = Math.min(right - left, bottom - top);
            left += (right - left - size) / 2;
            top += (bottom - top - size) / 2;
            right = left + size;
            bottom = top + size;
        }
        super.setBounds(left, top, right, bottom);
    }

    @Override
    public void draw(Canvas canvas) {
        // Detached widget previews do not have a pre-draw observer.
        if (mThemeObserver == null) refreshThemeColor();
        if (!isVisible() || getAlpha() == 0) {
            if (mBackdrop != null) mBackdrop.hide();
            return;
        }
        boolean blurred = mBackdrop != null && mBackdrop.isEnabled()
                && canvas.isHardwareAccelerated();
        boolean suppressed = mBackdrop != null && mBackdrop.isSuppressed();
        if (blurred != mBlurred || suppressed != mSuppressed) {
            mBlurred = blurred;
            mSuppressed = suppressed;
            updateFill();
        }
        if (blurred && !suppressed) {
            float radius = getShape() == OVAL ? getBounds().width() / 2f : getCornerRadius();
            mBackdrop.draw(canvas, getBounds(), radius, mRadii, getAlpha());
        } else if (mBackdrop != null) {
            mBackdrop.hide();
        }
        super.draw(canvas);
    }

    @Override
    public void setAlpha(int alpha) {
        if (alpha == 0 && mBackdrop != null) mBackdrop.hide();
        super.setAlpha(alpha);
    }

    @Override
    public boolean setVisible(boolean visible, boolean restart) {
        if (!visible && mBackdrop != null) mBackdrop.hide();
        return super.setVisible(visible, restart);
    }

    private void attachBackdrop() {
        if (!mDisposed && mBackdrop == null && sBackdropFactory != null) {
            mBackdrop = sBackdropFactory.create(mOwner);
            mOwner.invalidate();
        }
    }

    @Override
    public void onViewAttachedToWindow(View view) {
        attachThemeObserver();
        attachMaterialObserver();
        attachBackdrop();
    }

    @Override
    public void onViewDetachedFromWindow(View view) {
        if (mThemeObserver != null && mThemeObserver.isAlive()) {
            mThemeObserver.removeOnPreDrawListener(mThemeListener);
        }
        mThemeObserver = null;
        if (mMaterialObserver != null) {
            mOwner.getContext().getContentResolver().unregisterContentObserver(mMaterialObserver);
            mMaterialObserver = null;
        }
        if (mBackdrop != null) {
            mBackdrop.close();
            mBackdrop = null;
        }
    }

    /** Release listeners when a RemoteViews update replaces this surface. */
    public void dispose() {
        mDisposed = true;
        onViewDetachedFromWindow(mOwner);
        mOwner.removeOnAttachStateChangeListener(this);
    }
}
