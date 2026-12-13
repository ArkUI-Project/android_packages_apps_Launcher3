/*
 * Modified by the ArkUI Project in 2026 for window deformation and icon landing rebound.
 * Copyright (C) 2019 The Android Open Source Project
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
package com.android.launcher3.views;

import static android.view.Gravity.LEFT;

import static com.android.app.animation.Interpolators.LINEAR;
import static com.android.launcher3.Utilities.getFullDrawable;
import static com.android.launcher3.Utilities.mapToRange;
import static com.android.launcher3.graphics.PreloadIconDelegate.newPendingIcon;
import static com.android.launcher3.icons.BitmapInfo.FLAG_CUSTOM_SHAPE;
import static com.android.launcher3.icons.BitmapInfo.FLAG_FULL_BLEED;
import static com.android.launcher3.util.Executors.MODEL_EXECUTOR;
import static com.android.launcher3.views.FloatingIconViewCompanion.setPropertiesVisible;

import android.animation.Animator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.util.Pair;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver.OnGlobalLayoutListener;
import android.view.ViewTreeObserver.OnPreDrawListener;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.annotation.WorkerThread;

import com.android.launcher3.BubbleTextView;
import com.android.launcher3.DeviceProfile;
import com.android.launcher3.InsettableFrameLayout;
import com.android.launcher3.Launcher;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.anim.DesktopAnimationSettings;
import com.android.launcher3.anim.IosWindowShape;
import com.android.launcher3.dragndrop.DragLayer;
import com.android.launcher3.folder.FolderIcon;
import com.android.launcher3.graphics.PreloadIconDelegate;
import com.android.launcher3.icons.FastBitmapDrawable;
import com.android.launcher3.icons.IconNormalizer;
import com.android.launcher3.icons.IconShape;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.model.data.ItemInfoWithIcon;
import com.android.launcher3.popup.SystemShortcut;
import com.android.launcher3.shortcuts.DeepShortcutView;
import com.android.launcher3.util.AsyncView;

import java.util.function.Supplier;

/**
 * A view that is created to look like another view with the purpose of creating fluid animations.
 */
public class FloatingIconView extends FrameLayout implements
        Animator.AnimatorListener, OnGlobalLayoutListener, OnPreDrawListener, FloatingView {

    // Only an unclaimed preload is shared. Each animation owns its load after binding.
    private static @Nullable IconLoadResult sIconLoadResult;

    public static final float SHAPE_PROGRESS_DURATION = 0.10f;
    private final RectF mTmpRect = new RectF();
    private final float[] mTargetPoints = new float[4];

    private Runnable mEndRunnable;

    private final Launcher mLauncher;
    private final boolean mIsRtl;

    private boolean mIsOpening;
    private boolean mIsAnimationContinuing;
    private @Nullable View mContinuationHost;
    private final Matrix mContinuationTransform = new Matrix();
    private @Nullable ViewGroup mLandingHost;
    private @Nullable Drawable mLandingDrawable;
    private final Matrix mLandingTransform = new Matrix();
    private final RectF mLandingStartBounds = new RectF();
    private float mLandingStartTime;

    private IconLoadResult mIconLoadResult;

    private View mBtvDrawable;

    private ClipIconView mClipIconView;
    private @Nullable Drawable mBadge;

    // A view whose visibility should update in sync with mOriginalIcon.
    private @Nullable AsyncView mMatchVisibilityView;

    // A view that will fade out as the animation progresses.
    private @Nullable AsyncView mFadeOutView;

    private View mOriginalIcon;
    private RectF mPositionOut;
    private Runnable mOnTargetChangeRunnable;

    private final Rect mTargetIconBounds = new Rect();

    private ListenerView mListenerView;
    private Runnable mFastFinishRunnable;

    private float mIconOffsetY;
    private final IosWindowShape mIosShape = new IosWindowShape();
    private final Matrix mIosDeformation = new Matrix();
    private final RectF mIosBounds = new RectF();
    private boolean mUseIosReturnGeometry;

    public FloatingIconView(Context context) {
        this(context, null);
    }

    public FloatingIconView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public FloatingIconView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mLauncher = Launcher.getLauncher(context);
        mIsRtl = Utilities.isRtl(getResources());
        mListenerView = new ListenerView(context, attrs);
        mClipIconView = new ClipIconView(context, attrs);
        mBtvDrawable = new ImageView(context, attrs);
        addView(mBtvDrawable);
        addView(mClipIconView);
        setWillNotDraw(false);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!mIsOpening) {
            getViewTreeObserver().addOnPreDrawListener(this);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnPreDrawListener(this);
        super.onDetachedFromWindow();
    }

    /**
     * Positions this view to match the size and location of {@code rect}.
     */
    public void update(float alpha, RectF rect, float progress, float shapeProgressStart,
            float cornerRadius, boolean isOpening) {
        update(alpha, rect, progress, shapeProgressStart, cornerRadius, isOpening, 0, progress);
    }

    public void update(float alpha, RectF rect, float progress, float shapeProgressStart,
            float cornerRadius, boolean isOpening, int taskViewDrawAlpha) {
        update(alpha, rect, progress, shapeProgressStart, cornerRadius, isOpening,
                taskViewDrawAlpha, progress);
    }

    /**
     * Positions this view to match the size and location of {@code rect}.
     * <p>
     * @param alpha The alpha[0, 1] of the entire floating view.
     * @param progress A value from [0, 1] that represents the animation progress.
     * @param shapeProgressStart The progress value at which to start the shape reveal.
     * @param cornerRadius The corner radius of {@code rect}.
     * @param isOpening True if view is used for app open animation, false for app close animation.
     * @param taskViewDrawAlpha the drawn {@link com.android.quickstep.views.TaskView} alpha
     * @param timelineProgress Monotonic animation time, independent of size overshoot.
     */
    public void update(float alpha, RectF rect, float progress, float shapeProgressStart,
            float cornerRadius, boolean isOpening, int taskViewDrawAlpha, float timelineProgress) {
        if (mOriginalIcon == null) return;
        if (!isOpening && alpha >= 1f && taskViewDrawAlpha == 0 && mLandingDrawable == null) {
            attachToLandingLayer(timelineProgress);
        }
        if (mLandingDrawable != null) updateLandingTransform(timelineProgress);
        // The non-running task home animation has some very funky first few frames because this
        // FIV hasn't fully laid out. During those frames, hide this FIV and continue drawing the
        // TaskView directly while transforming it in the place of this FIV. However, if we fade
        // the TaskView at all, we need to display this FIV regardless.
        setAlpha(isLaidOut() || taskViewDrawAlpha < 255 ? alpha : 0f);
        mClipIconView.update(rect, progress, shapeProgressStart, cornerRadius, isOpening, this,
                mLauncher.getDeviceProfile(), taskViewDrawAlpha, mUseIosReturnGeometry);
        invalidateAnimationLayer();

        // The alpha goes from 1 to 0 when progress is 0 and 0.15 respectively.
        // This value minimizes view display time while still allowing the view to fade out.
        if (mFadeOutView != null) {
            mFadeOutView.postAlpha(
                    1 - Math.min(1f, mapToRange(progress, 0, 0.15f, 0, 1, LINEAR)));
        }
    }

    /** Rotate the animated icon around the same visible center as its app window. */
    public void setAppRotation(float degrees, RectF bounds) {
        if (mOriginalIcon == null || bounds.isEmpty()) return;
        // ClipIconView.update positions/scales about (0, 0). Changing the pivot also changes
        // scaling, so compensate for that translation before adding the rotation.
        final float pivotX = bounds.width() / (2f * getScaleX());
        final float pivotY = bounds.height() / (2f * getScaleY());
        setPivotX(pivotX);
        setPivotY(pivotY);
        setTranslationX(getTranslationX() + pivotX * (getScaleX() - 1f));
        setTranslationY(getTranslationY() + pivotY * (getScaleY() - 1f));
        setRotation(degrees);
        invalidateAnimationLayer();
    }

    /** Keep the icon's content and outline on the same perspective plane as the app card. */
    public void setAppDeformation(float amount, RectF bounds) {
        if (mOriginalIcon == null) return;
        if (amount == 0f) {
            if (mIosDeformation.isIdentity()) return;
            mIosDeformation.reset();
        } else {
            mIosBounds.set(0f, 0f, bounds.width() / Math.max(.001f, getScaleX()),
                    bounds.height() / Math.max(.001f, getScaleY()));
            mIosDeformation.set(mIosShape.matrix(mIosBounds, amount, mIsOpening));
        }
        invalidate();
        invalidateAnimationLayer();
    }

    /**
     * Sets a {@link com.android.quickstep.views.TaskView} that will draw a
     * {@link com.android.quickstep.views.TaskView} within the {@code mClipIconView} clip bounds
     */
    public void setOverlayArtist(ClipIconView.TaskViewArtist taskViewArtist) {
        mClipIconView.setTaskViewArtist(taskViewArtist);
    }

    @Override
    public void onAnimationEnd(Animator animator) {
        if (mIsAnimationContinuing) return;
        if (mEndRunnable != null) {
            mEndRunnable.run();
        } else {
            // End runnable also ends the reveal animator, so we manually handle it here.
            mClipIconView.endReveal();
        }
    }

    /**
     * Sets the size and position of this view to match {@code v}.
     * <p>
     * @param v The view to copy
     * @param positionOut Rect that will hold the size and position of v.
     */
    private void matchPositionOf(Launcher launcher, View v, boolean isOpening, RectF positionOut) {
        getLocationBoundsForView(launcher, v, isOpening, positionOut, mTargetIconBounds,
                mTargetPoints);
        final InsettableFrameLayout.LayoutParams lp = new InsettableFrameLayout.LayoutParams(
                Math.round(positionOut.width()),
                Math.round(positionOut.height()));
        updatePosition(positionOut, lp);
        setLayoutParams(lp);

        // For code simplicity, we always layout the child views using Gravity.LEFT
        // and manually handle RTL for FloatingIconView when positioning it on the screen.
        mClipIconView.setLayoutParams(new FrameLayout.LayoutParams(lp.width, lp.height, LEFT));
        mBtvDrawable.setLayoutParams(new FrameLayout.LayoutParams(lp.width, lp.height, LEFT));
    }

    private void updatePosition(RectF pos, InsettableFrameLayout.LayoutParams lp) {
        mPositionOut.set(pos);
        lp.ignoreInsets = true;
        // Position the floating view exactly on top of the original
        lp.topMargin = Math.round(pos.top);
        if (mIsRtl) {
            lp.setMarginStart(Math.round(mLauncher.getDeviceProfile().getDeviceProperties().getWidthPx() - pos.right));
        } else {
            lp.setMarginStart(Math.round(pos.left));
        }
        // Set the properties here already to make sure they are available when running the first
        // animation frame.
        int left = mIsRtl
                ? mLauncher.getDeviceProfile().getDeviceProperties().getWidthPx() - lp.getMarginStart() - lp.width
                : lp.getMarginStart();
        int oldLeft = getLeft();
        int oldTop = getTop();
        layout(left, lp.topMargin, left + lp.width, lp.topMargin + lp.height);
        if (isAttachedToWindow()) {
            // Keep the displayed frame fixed when a target moves or an adaptive icon loads.
            setTranslationX(getTranslationX() + oldLeft - getLeft());
            setTranslationY(getTranslationY() + oldTop - getTop());
        }
    }

    private static void getLocationBoundsForView(Launcher launcher, View v, boolean isOpening,
            RectF outRect) {
        getLocationBoundsForView(launcher, v, isOpening, outRect, new Rect());
    }

    /**
     * Gets the location bounds of a view and returns the overall rotation.
     * - For DeepShortcutView, we return the bounds of the icon view.
     * - For BubbleTextView, we return the icon bounds.
     */
    public static void getLocationBoundsForView(Launcher launcher, View v, boolean isOpening,
            RectF outRect, Rect outViewBounds) {
        getLocationBoundsForView(launcher, v, isOpening, outRect, outViewBounds, null);
    }

    private static void getLocationBoundsForView(Launcher launcher, View v, boolean isOpening,
            RectF outRect, Rect outViewBounds, @Nullable float[] points) {
        // ArkUI: preview targets retain their displayed translation and scale on app return.
        boolean ignoreTransform = !isOpening && v.getId() != R.id.folder_preview_app;
        if (v instanceof DeepShortcutView dsv) {
            v = dsv.getIconView();
            ignoreTransform = false;
        } else if (v.getParent() instanceof DeepShortcutView dsv) {
            v = dsv.getIconView();
            ignoreTransform = false;
        } else if (v instanceof BubbleTextHolder bth) {
            v = bth.getBubbleText();
            ignoreTransform = false;
        }
        if (v == null) {
            return;
        }

        if (v instanceof BubbleTextView) {
            ((BubbleTextView) v).getIconBounds(outViewBounds);
        } else if (v instanceof FolderIcon) {
            ((FolderIcon) v).getPreviewBounds(outViewBounds);
        } else {
            outViewBounds.set(0, 0, v.getWidth(), v.getHeight());
        }

        Utilities.getBoundsForViewInDragLayer(launcher.getDragLayer(), v, outViewBounds,
                ignoreTransform, points, outRect);
    }

    /**
     * Loads the icon and saves the results to {@link #sIconLoadResult}.
     * <p>
     * Runs onIconLoaded callback (if any), which signifies that the FloatingIconView is
     * ready to display the icon. Otherwise, the FloatingIconView will grab the results when its
     * initialized.
     * <p>
     * @param originalView The View that the FloatingIconView will replace.
     * @param info ItemInfo of the originalView
     * @param pos The position of the view.
     * @param btvIcon The drawable of the BubbleTextView. May be null if original view is not a BTV
     * @param outIconLoadResult We store the icon results into this object.
     */
    @WorkerThread
    @SuppressWarnings("WrongThread")
    private static void getIconResult(Launcher l, View originalView, ItemInfo info, RectF pos,
            @Nullable Drawable btvIcon, IconLoadResult outIconLoadResult) {
        Drawable drawable;
        boolean supportsAdaptiveIcons = !info.isDisabled(); // Use original icon for disabled icons.

        Drawable badge = null;
        if (info instanceof SystemShortcut) {
            if (originalView instanceof ImageView iv) {
                drawable = iv.getDrawable();
            } else if (originalView instanceof DeepShortcutView dsv) {
                drawable = dsv.getIconView().getBackground();
            } else {
                drawable = originalView.getBackground();
            }
        } else if (btvIcon instanceof FastBitmapDrawable fbd
                && fbd.getDelegate() instanceof PreloadIconDelegate) {
            // Force the progress bar to display.
            drawable = btvIcon;
        } else if (originalView instanceof ImageView) {
            drawable = ((ImageView) originalView).getDrawable();
        } else {
            int width = (int) pos.width();
            int height = (int) pos.height();
            Pair<AdaptiveIconDrawable, Drawable> fullIcon = null;
            if (supportsAdaptiveIcons) {
                boolean shouldThemeIcon = (btvIcon instanceof FastBitmapDrawable fbd)
                        && fbd.isCreatedForTheme();
                fullIcon = getFullDrawable(l, info, width, height, shouldThemeIcon);
            } else if (!(originalView instanceof BubbleTextView)) {
                fullIcon = getFullDrawable(l, info, width, height, true /* shouldThemeIcon */);
            }

            if (fullIcon != null) {
                drawable = fullIcon.first;
                badge = fullIcon.second;
            } else {
                drawable = btvIcon;
            }
        }

        drawable = cloneDrawable(drawable);
        int iconOffset = getOffsetForIconBounds(l, drawable, pos);
        // Clone right away as we are on the background thread instead of blocking the
        // main thread later
        Drawable btvClone = cloneDrawable(btvIcon);
        synchronized (outIconLoadResult) {
            if (outIconLoadResult.cancelled) return;
            outIconLoadResult.btvDrawable = () -> btvClone;
            outIconLoadResult.drawable = drawable;
            outIconLoadResult.badge = badge;
            outIconLoadResult.iconOffset = iconOffset;
            outIconLoadResult.isIconLoaded = true;
            if (outIconLoadResult.onIconLoaded != null) {
                l.getMainExecutor().execute(outIconLoadResult.onIconLoaded);
                outIconLoadResult.onIconLoaded = null;
            }
        }
    }

    private static @Nullable Drawable cloneDrawable(@Nullable Drawable drawable) {
        Drawable.ConstantState state = drawable == null ? null : drawable.getConstantState();
        return state == null ? null : state.newDrawable();
    }

    /**
     * Sets the drawables of the {@code originalView} onto this view.
     * <p>
     * @param drawable The drawable of the original view.
     * @param badge The badge of the original view.
     * @param iconOffset The amount of offset needed to match this view with the original view.
     */
    @UiThread
    private void setIcon(@Nullable Drawable drawable, @Nullable Drawable badge,
            @Nullable Supplier<Drawable> btvIcon, int iconOffset, boolean usingCustomShape) {
        final DeviceProfile dp = mLauncher.getDeviceProfile();
        final InsettableFrameLayout.LayoutParams lp =
                (InsettableFrameLayout.LayoutParams) getLayoutParams();
        mBadge = badge;
        mClipIconView.setIcon(drawable, iconOffset, lp, mIsOpening, usingCustomShape, dp);
        if (drawable instanceof AdaptiveIconDrawable) {
            // ClipIconView already expanded these layout params to the display aspect ratio.
            updatePosition(mPositionOut, lp);
            setLayoutParams(lp);

            final LayoutParams clipViewLp = (LayoutParams) mClipIconView.getLayoutParams();
            if (mBadge != null) {
                Rect badgeBounds = new Rect(0, 0, clipViewLp.width, clipViewLp.height);
                FastBitmapDrawable.setBadgeBounds(mBadge, badgeBounds);
            }
            clipViewLp.width = lp.width;
            clipViewLp.height = lp.height;
            mClipIconView.setLayoutParams(clipViewLp);
        }

        setOriginalDrawableBackground(btvIcon);
        invalidate();
        invalidateAnimationLayer();
    }

    /**
     * Draws the drawable of the BubbleTextView behind ClipIconView
     * <p>
     * This is used to:
     * - Have icon displayed while Adaptive Icon is loading
     * - Displays the built in shadow to ensure a clean handoff
     * <p>
     * Allows nullable as this may be cleared when drawing is deferred to ClipIconView.
     */
    private void setOriginalDrawableBackground(@Nullable Supplier<Drawable> btvIcon) {
        if (!mIsOpening) {
            mBtvDrawable.setBackground(btvIcon == null ? null : btvIcon.get());
        }
    }

    /**
     * Returns true if the icon is different from main app icon
     */
    public boolean isDifferentFromAppIcon() {
        return mIconLoadResult == null ? false : mIconLoadResult.isThemed;
    }

    /**
     * Checks if the icon result is loaded. If true, we set the icon immediately. Else, we add a
     * callback to set the icon once the icon result is loaded.
     */
    private void checkIconResult() {
        IconLoadResult result = mIconLoadResult;
        synchronized (result) {
            if (!result.isIconLoaded) {
                result.onIconLoaded = () -> applyIcon(result);
                return;
            }
        }
        applyIcon(result);
    }

    private void applyIcon(IconLoadResult result) {
        // The worker may have posted this callback before the view was retired or reused.
        if (result != mIconLoadResult || result.cancelled || mOriginalIcon == null) return;
        setIcon(result.drawable, result.badge, result.btvDrawable, result.iconOffset,
                result.usingCustomShape);
        setVisibility(VISIBLE);
        updateViewsVisibility(false);
    }

    @WorkerThread
    @SuppressWarnings("WrongThread")
    private static int getOffsetForIconBounds(Launcher l, Drawable drawable, RectF position) {
        if (!(drawable instanceof AdaptiveIconDrawable)) {
            return 0;
        }
        int blurSizeOutline =
                l.getResources().getDimensionPixelSize(R.dimen.blur_size_medium_outline);

        Rect bounds = new Rect(0, 0, (int) position.width() + blurSizeOutline,
                (int) position.height() + blurSizeOutline);
        bounds.inset(blurSizeOutline / 2, blurSizeOutline / 2);
        Utilities.scaleRectAboutCenter(bounds, IconNormalizer.ICON_VISIBLE_AREA_FACTOR);

        bounds.inset(
                (int) (-bounds.width() * AdaptiveIconDrawable.getExtraInsetFraction()),
                (int) (-bounds.height() * AdaptiveIconDrawable.getExtraInsetFraction())
        );

        return bounds.left;
    }

    @Override
    public void draw(Canvas canvas) {
        // The view stays attached for layout and icon loading. Its pixels belong to its app's
        // continuation, or to the original workspace page once only the icon remains.
        if (mContinuationHost == null && mLandingDrawable == null) super.draw(canvas);
    }

    public void drawAnimationContinuation(Canvas canvas) {
        if (!mIsAnimationContinuing || mContinuationHost == null || mLandingDrawable != null) return;
        int save = canvas.save();
        canvas.concat(mContinuationTransform);
        drawInParent(canvas);
        canvas.restoreToCount(save);
    }

    private void drawInParent(Canvas canvas) {
        if (getVisibility() != VISIBLE || getAlpha() <= 0f) return;
        int save = canvas.save();
        canvas.translate(getLeft(), getTop());
        canvas.concat(getMatrix());
        if (getAlpha() < 1f) {
            canvas.saveLayerAlpha(0f, 0f, getWidth(), getHeight(),
                    Math.round(255f * getAlpha()));
        }
        super.draw(canvas);
        canvas.restoreToCount(save);
    }

    private boolean mapParentTo(View target, Matrix result) {
        if (!(getParent() instanceof View parent)) return false;
        Matrix sourceToScreen = new Matrix();
        Matrix targetToScreen = new Matrix();
        parent.transformMatrixToGlobal(sourceToScreen);
        target.transformMatrixToGlobal(targetToScreen);
        if (!targetToScreen.invert(result)) return false;
        result.preConcat(sourceToScreen);
        return true;
    }

    /** Map the stored spring pose through the page's current scroll and workspace scale. */
    public static @Nullable Matrix getLandingTransform(View icon) {
        if (icon == null || !(icon.getTag(R.id.floating_icon_owner) instanceof FloatingIconView owner)
                || owner.mLandingHost == null || !owner.mLandingHost.isAttachedToWindow()
                || !(owner.getParent() instanceof View parent)) return null;
        Matrix transform = new Matrix();
        owner.mLandingHost.transformMatrixToGlobal(transform);
        parent.transformMatrixToLocal(transform);
        transform.preConcat(owner.mLandingTransform);
        return transform;
    }

    private void attachToLandingLayer(float timelineProgress) {
        if (mOriginalIcon == null || !mOriginalIcon.isAttachedToWindow()
                || !(mOriginalIcon.getParent() instanceof ViewGroup host)
                || !mapParentTo(host, mLandingTransform)) return;
        // Preserve the transfer frame in page coordinates. Subsequent page scrolls carry
        // the icon directly instead of making the spring chase a moving destination.
        mLandingHost = host;
        mLandingStartTime = timelineProgress;
        mLandingTransform.mapRect(mLandingStartBounds, mPositionOut);
        mLandingDrawable = new Drawable() {
            @Override public void draw(Canvas canvas) {
                int save = canvas.save();
                canvas.concat(mLandingTransform);
                drawInParent(canvas);
                canvas.restoreToCount(save);
            }
            @Override public void setAlpha(int alpha) { }
            @Override public void setColorFilter(@Nullable ColorFilter filter) { }
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
        mLandingDrawable.setBounds(0, 0, host.getWidth(), host.getHeight());
        host.getOverlay().add(mLandingDrawable);
        invalidate();
    }

    private void updateLandingTransform(float time) {
        // The initial inverse transform includes the workspace zoom at transfer time.
        // Let it settle to the icon's actual local bounds before revealing the real view.
        if (time <= mLandingStartTime || mLandingStartTime >= 1f || mPositionOut.isEmpty()
                || mLandingHost == null
                || mOriginalIcon.getParent() != mLandingHost
                || !(mOriginalIcon instanceof BubbleTextView || mOriginalIcon instanceof FolderIcon)
                || mTargetIconBounds.isEmpty()) return;
        mTmpRect.set(mTargetIconBounds);
        mOriginalIcon.getMatrix().mapRect(mTmpRect);
        mTmpRect.offset(mOriginalIcon.getLeft() - mLandingHost.getScrollX(),
                mOriginalIcon.getTop() - mLandingHost.getScrollY() + mIconOffsetY);
        float t = (time - mLandingStartTime) / (1f - mLandingStartTime);
        t = t * t * (3f - 2f * t);
        mTmpRect.set(Utilities.mapRange(t, mLandingStartBounds.left, mTmpRect.left),
                Utilities.mapRange(t, mLandingStartBounds.top, mTmpRect.top),
                Utilities.mapRange(t, mLandingStartBounds.right, mTmpRect.right),
                Utilities.mapRange(t, mLandingStartBounds.bottom, mTmpRect.bottom));
        mLandingTransform.setRectToRect(mPositionOut, mTmpRect, Matrix.ScaleToFit.FILL);
    }

    private void invalidateAnimationLayer() {
        if (mLandingDrawable != null) mLandingDrawable.invalidateSelf();
        if (mContinuationHost != null) mContinuationHost.invalidate();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        int save = canvas.save();
        canvas.concat(mIosDeformation);
        super.dispatchDraw(canvas);
        if (mBadge != null) {
            mBadge.draw(canvas);
        }
        canvas.restoreToCount(save);
    }

    /**
     * Sets a runnable that is called after a call to {@link #fastFinish()}.
     */
    public void setFastFinishRunnable(Runnable runnable) {
        mFastFinishRunnable = runnable;
    }

    /** Keep the closing icon alive after its remote window has been released. */
    public void startAnimationContinuation(View host) {
        mIsAnimationContinuing = true;
        if (mapParentTo(host, mContinuationTransform)) mContinuationHost = host;
        invalidate();
        mFastFinishRunnable = null;
        mOnTargetChangeRunnable = null;
        // The visual tail must not participate in the next launch's floating-view cleanup.
        if (mListenerView.getParent() instanceof ViewGroup parent) {
            parent.removeView(mListenerView);
        }
    }

    public void endAnimationContinuation() {
        mIsAnimationContinuing = false;
        fastFinish();
    }

    /** The live session has been replaced. A transferred icon belongs to its snapshot. */
    public void onWindowReplaced() {
        if (!mIsAnimationContinuing) releaseIcon();
    }

    @Override
    public void fastFinish() {
        if (mIsAnimationContinuing) return;
        Runnable end = mEndRunnable;
        if (mFastFinishRunnable != null) {
            Runnable finish = mFastFinishRunnable;
            mFastFinishRunnable = null;
            // Cancellation can re-enter fastFinish through an animation factory's cleanup.
            finish.run();
            // finish() may hand this icon to a snapshot instead of ending its visual tail.
            if (mIsAnimationContinuing || end != mEndRunnable) return;
        }
        if (end != null) end.run();
    }

    @Override
    public void onAnimationStart(Animator animator) {
        if (mOriginalIcon == null) return;
        if ((mIconLoadResult != null && mIconLoadResult.isIconLoaded)
                || (!mIsOpening && mBtvDrawable.getBackground() != null)) {
            // No need to wait for icon load since we can display the BubbleTextView drawable.
            setVisibility(View.VISIBLE);
        }
        if (!mIsOpening) {
            // When closing an app, we want the item on the workspace to be invisible immediately
            updateViewsVisibility(false  /* isVisible */);
        }
        if (mFadeOutView != null) {
            mFadeOutView.postForceHideDotRingAsFloatingIconViewCompanion(true);
        }
    }

    @Override
    public void onAnimationCancel(Animator animator) {}

    @Override
    public void onAnimationRepeat(Animator animator) {}

    @Override
    public void setPositionOffsetY(float y) {
        mIconOffsetY = y;
        onGlobalLayout();
    }

    @Override
    public boolean onPreDraw() {
        // Paging and workspace scale change without a layout pass. Follow the visible icon
        // every frame so the returning app can settle while another gesture moves Home.
        onGlobalLayout();
        return true;
    }

    @Override
    public void onGlobalLayout() {
        if (mLandingDrawable != null) return;
        if (mOriginalIcon != null && mOriginalIcon.isAttachedToWindow() && mPositionOut != null) {
            getLocationBoundsForView(mLauncher, mOriginalIcon, mIsOpening, mTmpRect,
                    mTargetIconBounds, mTargetPoints);
            mTmpRect.offset(0, mIconOffsetY);
            if (!mTmpRect.isEmpty() && !mTmpRect.equals(mPositionOut)) {
                updatePosition(mTmpRect, (InsettableFrameLayout.LayoutParams) getLayoutParams());
                if (mOnTargetChangeRunnable != null) {
                    mOnTargetChangeRunnable.run();
                }
            }
        }
    }

    public void setOnTargetChangeListener(Runnable onTargetChangeListener) {
        mOnTargetChangeRunnable = onTargetChangeListener;
    }

    /**
     * Loads the icon drawable on a worker thread to reduce latency between swapping views.
     */
    @UiThread
    public static IconLoadResult fetchIcon(Launcher l, View v, ItemInfo info, boolean isOpening) {
        RectF position = new RectF();
        getLocationBoundsForView(l, v, isOpening, position);

        final FastBitmapDrawable btvIcon;
        final Supplier<Drawable> btvDrawableSupplier;
        if (v instanceof BubbleTextView btv) {
            if (info instanceof ItemInfoWithIcon iiwi && iiwi.shouldShowPendingIcon()) {
                btvIcon = newPendingIcon(iiwi, l, btv.getIconCreationFlagsForInfo(iiwi));
                btvDrawableSupplier = () -> btvIcon;
            } else {
                btvIcon = btv.getIcon();
                // Clone when needed
                btvDrawableSupplier = () -> cloneDrawable(btvIcon);
            }
        } else {
            btvIcon = null;
            btvDrawableSupplier = null;
        }

        boolean isThemed = false;
        boolean usingCustomShape = false;
        if (btvIcon != null) {
            isThemed = btvIcon.isThemed();
            usingCustomShape = (btvIcon.creationFlags & FLAG_CUSTOM_SHAPE) != 0;
        }

        IconLoadResult result = new IconLoadResult(info, isThemed, usingCustomShape);
        result.btvDrawable = btvDrawableSupplier;

        resetIconLoadResult();
        sIconLoadResult = result;
        MODEL_EXECUTOR.getHandler().postAtFrontOfQueue(() -> {
            if (result.cancelled) return;
            getIconResult(l, v, info, position, btvIcon, result);
        });

        return result;
    }

    /**
     * Resets the static icon load result used for preloading the icon for a launching app.
     */
    public static void resetIconLoadResult() {
        if (sIconLoadResult != null) sIconLoadResult.cancelled = true;
        sIconLoadResult = null;
    }

    /**
     * Creates a floating icon view for {@code originalView}.
     * <p>
     * @param originalView The view to copy
     * @param visibilitySyncView A view whose visibility should update in sync with originalView.
     * @param fadeOutView A view that will fade out as the animation progresses.
     * @param hideOriginal If true, it will hide {@code originalView} while this view is visible.
     *                     Else, we will not draw anything in this view.
     * @param positionOut Rect that will hold the size and position of v.
     * @param isOpening True if this view replaces the icon for app open animation.
     */
    public static FloatingIconView getFloatingIconView(Launcher launcher, View originalView,
            @Nullable AsyncView visibilitySyncView, @Nullable AsyncView fadeOutView,
            boolean hideOriginal, RectF positionOut, boolean isOpening) {
        final DragLayer dragLayer = launcher.getDragLayer();
        ViewGroup parent = (ViewGroup) dragLayer.getParent();
        FloatingIconView view = launcher.getViewCache().getView(R.layout.floating_icon_view,
                launcher, parent);
        view.recycle();

        // Init properties before getting the drawable.
        view.mIsOpening = isOpening;
        view.mUseIosReturnGeometry = !isOpening && DesktopAnimationSettings.read(launcher).isIos;
        view.mOriginalIcon = originalView;
        view.mMatchVisibilityView = visibilitySyncView;
        view.mFadeOutView = fadeOutView;
        view.mPositionOut = positionOut;
        if (hideOriginal) {
            if (originalView.getTag(R.id.floating_icon_owner) instanceof FloatingIconView old) {
                old.releaseIcon();
            }
            originalView.setTag(R.id.floating_icon_owner, view);
        }

        // Get the drawable on the background thread
        boolean shouldLoadIcon = originalView.getTag() instanceof ItemInfo && hideOriginal;
        if (shouldLoadIcon) {
            if (sIconLoadResult != null && sIconLoadResult.itemInfo == originalView.getTag()) {
                view.mIconLoadResult = sIconLoadResult;
            } else {
                view.mIconLoadResult = fetchIcon(launcher, originalView,
                        (ItemInfo) originalView.getTag(), isOpening);
            }
            sIconLoadResult = null;
            view.setOriginalDrawableBackground(view.mIconLoadResult.btvDrawable);
        } else {
            resetIconLoadResult();
        }

        // Match the position of the original view.
        view.matchPositionOf(launcher, originalView, isOpening, positionOut);

        // We need to add it to the overlay, but keep it invisible until animation starts..
        view.setVisibility(View.INVISIBLE);

        parent.addView(view);
        dragLayer.addView(view.mListenerView);
        view.mListenerView.setListener(view::fastFinish);
        view.mListenerView.setCloseOnTouch(isOpening);

        view.mEndRunnable = () -> {
            view.mEndRunnable = null;
            view.releaseIcon();
            view.finish(dragLayer);
        };

        // Must be called after matchPositionOf so that we know what size to load.
        // Must be called after the fastFinish listener and end runnable is created so that
        // the icon is not left in a hidden state.
        if (shouldLoadIcon) {
            view.checkIconResult();
        }

        return view;
    }

    /** Stop drawing a superseded icon without recycling a view still held by its animator. */
    private void releaseIcon() {
        if (mOriginalIcon == null) return;
        if (mIconLoadResult != null) mIconLoadResult.cancelled = true;
        setVisibility(INVISIBLE);
        invalidateAnimationLayer();
        if (mFadeOutView != null) {
            mFadeOutView.postAlpha(1f);
            mFadeOutView.postForceHideDotRingAsFloatingIconViewCompanion(false);
        }
        if (mOriginalIcon.getTag(R.id.floating_icon_owner) == this) {
            updateViewsVisibility(true);
            mOriginalIcon.setTag(R.id.floating_icon_owner, null);
        }
        mOriginalIcon = null;
        mMatchVisibilityView = null;
        mFadeOutView = null;
    }

    private void updateViewsVisibility(boolean isVisible) {
        if (mOriginalIcon == null || mOriginalIcon.getTag(R.id.floating_icon_owner) != this) return;
        setPropertiesVisible(mOriginalIcon, isVisible);
        if (mMatchVisibilityView != null) {
            mMatchVisibilityView.postVisibilityAsFloatingIconViewCompanion(isVisible);
        }
    }

    private void finish(DragLayer dragLayer) {
        ((ViewGroup) dragLayer.getParent()).removeView(this);
        dragLayer.removeView(mListenerView);
        recycle();
        mLauncher.getViewCache().recycleView(R.layout.floating_icon_view, this);
    }

    private void recycle() {
        if (mLandingHost != null && mLandingDrawable != null) {
            mLandingHost.getOverlay().remove(mLandingDrawable);
        }
        mLandingHost = null;
        mLandingDrawable = null;
        mLandingTransform.reset();
        mContinuationHost = null;
        mContinuationTransform.reset();
        mIosDeformation.reset();
        mUseIosReturnGeometry = false;
        setRotation(0);
        setPivotX(0);
        setPivotY(0);
        setTranslationX(0);
        setTranslationY(0);
        setScaleX(1);
        setScaleY(1);
        setAlpha(1);
        mEndRunnable = null;
        mIsOpening = false;
        mIsAnimationContinuing = false;
        mPositionOut = null;
        mListenerView.setListener(null);
        mListenerView.setCloseOnTouch(true);
        mOriginalIcon = null;
        mOnTargetChangeRunnable = null;
        mBadge = null;
        mIconLoadResult = null;
        mClipIconView.recycle();
        mBtvDrawable.setBackground(null);
        mFastFinishRunnable = null;
        mIconOffsetY = 0;
        mMatchVisibilityView = null;
        mFadeOutView = null;
    }

    private static class IconLoadResult {
        final ItemInfo itemInfo;
        final boolean isThemed;
        final boolean usingCustomShape;
        volatile Supplier<Drawable> btvDrawable;
        Drawable drawable;
        Drawable badge;
        int iconOffset;
        Runnable onIconLoaded;
        volatile boolean isIconLoaded;
        volatile boolean cancelled;

        IconLoadResult(ItemInfo itemInfo, boolean isThemed, boolean usingCustomShape) {
            this.itemInfo = itemInfo;
            this.isThemed = isThemed;
            this.usingCustomShape = usingCustomShape;
        }
    }
}
