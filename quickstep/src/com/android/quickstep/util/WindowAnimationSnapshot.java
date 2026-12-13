/*
 * Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.quickstep.util;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.SurfaceControl;
import android.view.View;
import android.window.ScreenCaptureInternal;

import androidx.annotation.Nullable;

import com.android.launcher3.views.FloatingIconView;

import java.util.ArrayList;
import java.util.function.ObjIntConsumer;

/**
 * A short-lived visual tail when Shell hands the live window to a newer transition. Captures once,
 * asynchronously, and draws the remaining original motion in Launcher's non-interactive overlay.
 * It never holds up the next app launch and never writes to the old app leash after cancellation.
 */
public final class WindowAnimationSnapshot extends Drawable
        implements View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
    private static final int MAX_CAPTURE_EDGE = 1080;
    private static final int MAX_RUNNING = 3;
    private static final long GESTURE_HANDOFF_TIMEOUT_MS = 5_000;
    private static final ArrayList<WindowAnimationSnapshot> sRunning = new ArrayList<>();

    private final View mHost;
    private final int mHostWidth, mHostHeight;
    private final Rect mCaptureBounds;
    private final RectF mDrawBounds;
    private final Matrix mMatrix = new Matrix();
    private final Path mClip = new Path();
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private AppWindowAnimationState.Session mSession;
    private @Nullable Bitmap mBitmap;
    private @Nullable ValueAnimator mAnimator;
    private @Nullable FloatingIconView mIcon;
    private long mContinuationTime;
    private long mContinuationPlayTime;
    // Native capture keeps a weak reference to the consumer; retain it until the reply.
    private @Nullable ObjIntConsumer<ScreenCaptureInternal.ScreenshotHardwareBuffer> mCaptureReply;
    private @Nullable ScreenCaptureInternal.ScreenCaptureListener mCaptureListener;
    private boolean mClosed;
    private boolean mPausedForGesture;
    private boolean mCaptureFailed;
    private final Runnable mTimeout = this::close;

    public WindowAnimationSnapshot(View host, SurfaceControl leash, Rect captureBounds,
            AppWindowAnimationState.Session session) {
        this(host, leash, captureBounds, session, null);
    }

    public WindowAnimationSnapshot(View host, SurfaceControl leash, Rect captureBounds,
            AppWindowAnimationState.Session session, @Nullable SurfaceControl liveStatusBar) {
        mHost = host;
        mHostWidth = host.getWidth();
        mHostHeight = host.getHeight();
        mCaptureBounds = new Rect(captureBounds);
        mDrawBounds = new RectF(captureBounds);
        mSession = session;
        setBounds(0, 0, mHostWidth, mHostHeight);
        if (!ValueAnimator.areAnimatorsEnabled() || !host.isAttachedToWindow()) {
            mClosed = true;
            return;
        }
        if (!leash.isValid() || captureBounds.isEmpty()) {
            mCaptureFailed = true;
            return;
        }
        mCaptureReply = (buffer, status) -> MAIN_EXECUTOR.execute(() -> {
            mCaptureReply = null;
            mCaptureListener = null;
            if (buffer == null) {
                onCaptureFailed();
                return;
            }
            try {
                if (!mClosed && status == 0 && !buffer.containsSecureLayers()) {
                    mBitmap = buffer.asBitmap();
                }
            } finally {
                if (buffer.getHardwareBuffer() != null) buffer.getHardwareBuffer().close();
            }
            if (mBitmap == null) onCaptureFailed();
            else startContinuation();
        });
        mCaptureListener = new ScreenCaptureInternal.ScreenCaptureListener(mCaptureReply);
        float scale = Math.min(1f, (float) MAX_CAPTURE_EDGE
                / Math.max(captureBounds.width(), captureBounds.height()));
        try {
            int status = ScreenCaptureInternal.captureLayers(
                    new ScreenCaptureInternal.LayerCaptureArgs.Builder(leash)
                            .setSourceCrop(mCaptureBounds).setFrameScale(scale)
                            // The original bar returns to its display parent during handoff.
                            // A bitmap continuation must never retain a copied set of glyphs.
                            .setExcludeLayers(liveStatusBar == null ? null
                                    : new SurfaceControl[] {liveStatusBar}).build(),
                    mCaptureListener);
            if (status != 0) onCaptureFailed();
        } catch (IllegalArgumentException | SecurityException e) {
            // The live task may have disappeared while Shell was handing it over.
            onCaptureFailed();
        }
    }

    private void onCaptureFailed() {
        // A closing icon can still finish its own motion without app pixels.
        mCaptureFailed = true;
        if (mAnimator != null && mIcon == null) close();
    }

    public void continueAnimation(RectFSpringAnim source,
            RectFSpringAnim.OnUpdateListener update, @Nullable FloatingIconView icon) {
        continueAnimation(source.createContinuation(update), 0L, icon);
    }

    public void continueAnimation(@Nullable ValueAnimator tail, long playTime) {
        continueAnimation(tail, playTime, null);
    }

    private void continueAnimation(@Nullable ValueAnimator tail, long playTime,
            @Nullable FloatingIconView icon) {
        if (mClosed || (mCaptureFailed && icon == null) || !mSession.isActive()
                || !mHost.isAttachedToWindow() || !mHost.isShown()
                || mHost.getWidth() != mHostWidth || mHost.getHeight() != mHostHeight
                || tail == null || playTime >= tail.getDuration()) {
            close();
            return;
        }
        AppWindowAnimationState.Session continuation = mSession.continueWith(
                this::close, this::pauseForGesture);
        if (continuation == null) {
            close();
            return;
        }
        mSession = continuation;
        mAnimator = tail;
        // setCurrentPlayTime dispatches an update synchronously. Transfer the icon first.
        mIcon = icon;
        if (icon != null) icon.startAnimationContinuation(mHost);
        mContinuationTime = SystemClock.uptimeMillis();
        mContinuationPlayTime = playTime;
        while (sRunning.size() >= MAX_RUNNING) sRunning.get(0).close();
        sRunning.add(this);
        mHost.addOnAttachStateChangeListener(this);
        mHost.addOnLayoutChangeListener(this);
        mHost.getOverlay().add(this);
        // A backgrounded Launcher may stop producing animation frames. Do not retain its
        // bitmap until the next time the user returns to Home.
        mHost.postDelayed(mTimeout, Math.round((tail.getDuration() - playTime)
                * Math.max(1f, ValueAnimator.getDurationScale())) + 100L);
        tail.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                close();
            }
        });
        if (mIcon == null && mBitmap == null) {
            // Initialize the held frame in case a gesture pauses us before capture completes.
            tail.setCurrentPlayTime(playTime);
        } else {
            // Keep the icon moving even while a capture is in flight.
            startContinuation();
        }
    }

    private void startContinuation() {
        if (mClosed || mPausedForGesture || (mBitmap == null && mIcon == null)
                || mAnimator == null || mAnimator.isStarted()) return;
        float durationScale = ValueAnimator.getDurationScale();
        if (!mSession.isActive() || durationScale <= 0f) {
            close();
            return;
        }
        long playTime = mContinuationPlayTime + Math.round(
                (SystemClock.uptimeMillis() - mContinuationTime) / durationScale);
        if (playTime >= mAnimator.getDuration()) {
            close();
            return;
        }
        mAnimator.setCurrentPlayTime(playTime);
        mAnimator.start();
    }

    private void pauseForGesture() {
        if (mClosed) return;
        mPausedForGesture = true;
        if (mAnimator != null) mAnimator.pause();
        // The original animation deadline may expire before Shell delivers the new leash.
        // Gesture release normally removes the frozen frame; retain a bounded fallback.
        mHost.removeCallbacks(mTimeout);
        mHost.postDelayed(mTimeout, GESTURE_HANDOFF_TIMEOUT_MS);
    }

    /** The matrix and crop use the same app coordinates as the live surface transaction. */
    public void update(Matrix appToHome, Rect crop, float cornerRadius, float alpha,
            RectF homeRect, float openness, float homeCornerRadius) {
        update(appToHome, crop, cornerRadius, alpha, homeRect, openness, homeCornerRadius,
                Float.NaN);
    }

    public void update(Matrix appToHome, Rect crop, float cornerRadius, float alpha,
            RectF homeRect, float openness, float homeCornerRadius, float verticalCropAnchor) {
        if (!isContinuing()) return;
        mMatrix.set(appToHome);
        mClip.rewind();
        mClip.addRoundRect(crop.left, crop.top, crop.right, crop.bottom,
                cornerRadius, cornerRadius, Path.Direction.CW);
        mPaint.setAlpha(Math.round(255f * LandscapeAppAnimation.boundProgress(alpha)));
        mSession.record(homeRect, openness, homeCornerRadius, verticalCropAnchor);
        invalidateSelf();
    }

    public boolean isContinuing() {
        return !mClosed && mAnimator != null;
    }

    public void onSourceFinished() {
        if (!isContinuing()) close();
    }

    private void close() {
        if (mClosed) return;
        mClosed = true;
        mHost.removeCallbacks(mTimeout);
        if (mAnimator != null) {
            mAnimator.cancel();
            mAnimator = null;
            mSession.finish();
        }
        mHost.getOverlay().remove(this);
        mHost.removeOnAttachStateChangeListener(this);
        mHost.removeOnLayoutChangeListener(this);
        sRunning.remove(this);
        // Dropping the hardware bitmap releases our reference without recycling a buffer
        // which RenderThread may still be reading from the preceding frame.
        mBitmap = null;
        FloatingIconView icon = mIcon;
        mIcon = null;
        if (icon != null) icon.endAnimationContinuation();
    }

    @Override
    public void draw(Canvas canvas) {
        if (!isContinuing()) return;
        if (mBitmap != null && mPaint.getAlpha() != 0) {
            int save = canvas.save();
            canvas.concat(mMatrix);
            canvas.clipPath(mClip);
            canvas.drawBitmap(mBitmap, null, mDrawBounds, mPaint);
            canvas.restoreToCount(save);
        }
        if (mIcon != null) mIcon.drawAnimationContinuation(canvas);
    }

    @Override
    public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }

    @Override
    public void setColorFilter(@Nullable ColorFilter filter) { mPaint.setColorFilter(filter); }

    @Override
    public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override
    public void onViewAttachedToWindow(View view) { }

    @Override
    public void onViewDetachedFromWindow(View view) { close(); }

    @Override
    public void onLayoutChange(View view, int left, int top, int right, int bottom,
            int oldLeft, int oldTop, int oldRight, int oldBottom) {
        if (right - left != mHostWidth || bottom - top != mHostHeight) close();
    }
}
