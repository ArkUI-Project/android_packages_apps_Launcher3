/*
 * Copyright (C) 2019 The Android Open Source Project
 * Modified by the ArkUI Project in 2026 to coalesce frames and preserve them on cancellation.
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
package com.android.quickstep.util;


import static java.lang.annotation.RetentionPolicy.SOURCE;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.Choreographer;

import androidx.annotation.IntDef;
import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.DynamicAnimation.OnAnimationEndListener;
import androidx.dynamicanimation.animation.FloatPropertyCompat;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.launcher3.DeviceProfile;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.anim.DesktopAnimationSettings;
import com.android.launcher3.anim.IosHomeMotion;
import com.android.launcher3.anim.WindowMotion;
import com.android.launcher3.util.DynamicResource;
import com.android.quickstep.RemoteAnimationTargets.ReleaseCheck;
import com.android.systemui.plugins.ResourceProvider;

import java.lang.annotation.Retention;
import java.util.ArrayList;
import java.util.List;


/**
 * Applies spring forces to animate from a starting rect to a target rect,
 * while providing update callbacks to the caller.
 */
public class RectFSpringAnim extends ReleaseCheck {

    private static final FloatPropertyCompat<RectFSpringAnim> RECT_CENTER_X =
            new FloatPropertyCompat<RectFSpringAnim>("rectCenterXSpring") {
                @Override
                public float getValue(RectFSpringAnim anim) {
                    return anim.mCurrentCenterX;
                }

                @Override
                public void setValue(RectFSpringAnim anim, float currentCenterX) {
                    anim.mCurrentCenterX = currentCenterX;
                    anim.scheduleUpdate();
                }
            };

    private static final FloatPropertyCompat<RectFSpringAnim> RECT_Y =
            new FloatPropertyCompat<RectFSpringAnim>("rectYSpring") {
                @Override
                public float getValue(RectFSpringAnim anim) {
                    return anim.mCurrentY;
                }

                @Override
                public void setValue(RectFSpringAnim anim, float y) {
                    anim.mCurrentY = y;
                    anim.scheduleUpdate();
                }
            };

    private static final FloatPropertyCompat<RectFSpringAnim> RECT_SCALE_PROGRESS =
            new FloatPropertyCompat<RectFSpringAnim>("rectScaleProgress") {
                @Override
                public float getValue(RectFSpringAnim object) {
                    return object.mCurrentScaleProgress;
                }

                @Override
                public void setValue(RectFSpringAnim object, float value) {
                    object.mCurrentScaleProgress = value;
                    object.scheduleUpdate();
                }
            };

    private final RectF mStartRect;
    private final RectF mTargetRect;
    private final RectF mCurrentRect = new RectF();
    private final List<OnUpdateListener> mOnUpdateListeners = new ArrayList<>();
    private final List<Animator.AnimatorListener> mAnimatorListeners = new ArrayList<>();

    private float mCurrentCenterX;
    private float mCurrentY;
    // If true, tracking the bottom of the rects, else tracking the top.
    private float mCurrentScaleProgress;
    private SpringAnimation mRectXSpring;
    private SpringAnimation mRectYSpring;
    private SpringAnimation mRectScaleAnim;
    private boolean mAnimsStarted;
    private boolean mCancelled;
    private boolean mRectXAnimEnded;
    private boolean mRectYAnimEnded;
    private boolean mRectScaleAnimEnded;
    private boolean mUpdatePending;
    private final Choreographer mChoreographer = Choreographer.getInstance();
    private final Runnable mFrameUpdate = () -> {
        mUpdatePending = false;
        onUpdate();
    };
    @Nullable private DesktopAnimationSettings mMotion;
    @Nullable private ValueAnimator mHomeAnimator;
    private WindowMotion mHomeX, mHomeY, mHomeSize, mHomeWidth;
    private float mHomeElapsed;
    private float mCurrentWidthProgress;
    private float mInitialWidthVelocity = Float.NaN;
    private float mInitialSizeVelocity = Float.NaN;
    private float mMinimumSizeProgress;
    private boolean mHasInitialVelocity;
    @Nullable private Runnable mOnCancelContinuation;

    public void setOnCancelContinuation(Runnable continuation) {
        mOnCancelContinuation = continuation;
    }

    /** Continue the same motion clock on a snapshot, without retaining remote lifecycle callbacks. */
    public @Nullable ValueAnimator createContinuation(OnUpdateListener listener) {
        if (!isRunning() || mHomeAnimator == null || mHomeElapsed >= mMotion.homeDuration) {
            return null;
        }
        final float elapsed = mHomeElapsed;
        final float startWidth = mStartRect.width(), startHeight = mStartRect.height();
        final RectF rect = new RectF();
        ValueAnimator tail = ValueAnimator.ofFloat(elapsed, mMotion.homeDuration);
        tail.setDuration(Math.max(1L, Math.round(mMotion.homeDuration - elapsed)));
        tail.setInterpolator(com.android.app.animation.Interpolators.LINEAR);
        tail.addUpdateListener(animation -> {
            float time = (float) animation.getAnimatedValue();
            // The source is cancelled, so its target-change callback no longer retargets
            // the springs. Retarget at the last displayed time, just like live frames.
            mHomeX.retarget(mTargetRect.centerX(), mHomeElapsed);
            mHomeY.retarget(mTargetRect.centerY(), mHomeElapsed);
            mHomeElapsed = time;
            float endWidth = mTargetRect.width(), endHeight = mTargetRect.height();
            float curve = mMotion.homeInterpolator.getInterpolation(time / mMotion.homeDuration);
            float x = time >= mMotion.homeDuration ? mTargetRect.centerX()
                    : mMotion.isIos ? mHomeX.value(time) : mHomeX.value(time, curve);
            float y = time >= mMotion.homeDuration ? mTargetRect.centerY()
                    : mMotion.isIos ? mHomeY.value(time) : mHomeY.value(time, curve);
            float size = mHomeSize.value(time);
            float width = boundSizeProgress(mHomeWidth.value(time), startWidth, endWidth);
            float boundedSize = boundSizeProgress(size, startHeight, endHeight);
            float halfWidth = Utilities.mapRange(width, startWidth, endWidth) / 2f;
            float halfHeight = Utilities.mapRange(boundedSize, startHeight, endHeight) / 2f;
            rect.set(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight);
            listener.onUpdate(rect, Utilities.boundToRange(size, 0f, 1f));
        });
        return tail;
    }

    /** Size velocity from the interrupted frame, in pixels/ms. */
    public void setInitialSizeVelocity(float widthVelocity, float heightVelocity) {
        mHasInitialVelocity = true;
        float distance = mTargetRect.height() - mStartRect.height();
        mInitialSizeVelocity = Math.abs(distance) < 1f ? 0f : heightVelocity / distance;
        float widthDistance = mTargetRect.width() - mStartRect.width();
        mInitialWidthVelocity = Math.abs(widthDistance) < 1f ? 0f : widthVelocity / widthDistance;
    }

    /** Uneased release clock for background effects; geometry may settle sooner or overshoot. */
    public float getTimelineProgress() {
        return Utilities.boundToRange(mMotion == null ? mCurrentScaleProgress
                : mHomeElapsed / mMotion.homeDuration, 0f, 1f);
    }

    private float boundSizeProgress(float progress, float start, float end) {
        float max = mMotion != null && mMotion.isIos && start > end
                ? 1f + end * .08f / (start - end) : 1f;
        return Utilities.boundToRange(progress, mMinimumSizeProgress, max);
    }

    /** Only app/home callers opt in; split, PiP and taskbar springs retain their own tuning. */
    public void setMotionSettings(DesktopAnimationSettings motion) {
        mMotion = motion;
        if (!mAnimsStarted) mCurrentY = mStartRect.centerY();
    }

    private void scheduleUpdate() {
        if (!mUpdatePending && !isEnded() && !mCancelled) {
            mUpdatePending = true;
            // X, Y and size springs tick independently in CALLBACK_ANIMATION. Commit their
            // combined frame once in the phase between animations and traversal. Posting to
            // traversal itself can run after ViewRoot's draw and delay the surface by a frame.
            mChoreographer.postCallback(Choreographer.CALLBACK_INSETS_ANIMATION, mFrameUpdate, null);
        }
    }

    private void removePendingUpdate() {
        mChoreographer.removeCallbacks(Choreographer.CALLBACK_INSETS_ANIMATION, mFrameUpdate, null);
        mUpdatePending = false;
    }

    /**
     * Indicates which part of the start & target rects we are interpolating between.
     */
    public static final int TRACKING_TOP = 0;
    public static final int TRACKING_CENTER = 1;
    public static final int TRACKING_BOTTOM = 2;

    @Retention(SOURCE)
    @IntDef(value = {TRACKING_TOP,
                    TRACKING_CENTER,
                    TRACKING_BOTTOM})
    public @interface Tracking{}

    @Tracking
    public final int mTracking;
    protected final float mStiffnessX;
    protected final float mStiffnessY;
    protected final float mDampingX;
    protected final float mDampingY;
    protected final float mRectStiffness;

    public RectFSpringAnim(SpringConfig config) {
        mStartRect = config.startRect;
        mTargetRect = config.targetRect;
        mCurrentCenterX = mStartRect.centerX();

        setCanRelease(true);

        mTracking = config.tracking;
        mStiffnessX = config.stiffnessX;
        mStiffnessY = config.stiffnessY;
        mDampingX = config.dampingX;
        mDampingY = config.dampingY;
        mRectStiffness = config.rectStiffness;

        mCurrentY = getTrackedYFromRect(mStartRect);
    }

    public RectF getTargetRect() {
        return mTargetRect;
    }

    private float getTrackedYFromRect(RectF rect) {
        switch (mMotion == null ? mTracking : TRACKING_CENTER) {
            case TRACKING_TOP:
                return rect.top;
            case TRACKING_BOTTOM:
                return rect.bottom;
            case TRACKING_CENTER:
            default:
                return rect.centerY();
        }
    }

    public void onTargetPositionChanged() {
        if (isEnded()) {
            return;
        }
        if (mHomeAnimator != null) {
            mHomeX.retarget(mTargetRect.centerX(), mHomeElapsed);
            mHomeY.retarget(mTargetRect.centerY(), mHomeElapsed);
            return;
        }

        if (mRectXSpring != null) {
            mRectXSpring.animateToFinalPosition(mTargetRect.centerX());
            mRectXAnimEnded = false;
        }

        if (mRectYSpring != null) {
            switch (mMotion == null ? mTracking : TRACKING_CENTER) {
                case TRACKING_TOP:
                    mRectYSpring.animateToFinalPosition(mTargetRect.top);
                    break;
                case TRACKING_BOTTOM:
                    mRectYSpring.animateToFinalPosition(mTargetRect.bottom);
                    break;
                case TRACKING_CENTER:
                    mRectYSpring.animateToFinalPosition(mTargetRect.centerY());
                    break;
            }
            mRectYAnimEnded = false;
        }
    }

    public void addOnUpdateListener(OnUpdateListener onUpdateListener) {
        mOnUpdateListeners.add(onUpdateListener);
    }

    public void addAnimatorListener(Animator.AnimatorListener animatorListener) {
        mAnimatorListeners.add(animatorListener);
    }

    /**
     * Starts the fling/spring animation.
     * @param context The activity context.
     * @param velocityPxPerMs Velocity of swipe in px/ms.
     */
    public void start(Context context, @Nullable DeviceProfile profile, PointF velocityPxPerMs) {
        if (mCancelled || isEnded()) {
            return;
        }
        if (mMotion != null) {
            if (profile != null && mStartRect.width() > mTargetRect.width()
                    && mStartRect.height() > mTargetRect.height()) {
                // Catching an opening window may briefly keep growing before it reverses.
                // Preserve that momentum, bounded by fullscreen rather than the handoff size.
                mMinimumSizeProgress = Math.min(0f, Math.max(
                        (profile.getDeviceProperties().getWidthPx() - mStartRect.width())
                                / (mTargetRect.width() - mStartRect.width()),
                        (profile.getDeviceProperties().getHeightPx() - mStartRect.height())
                                / (mTargetRect.height() - mStartRect.height())));
            }
            startHomeAnimation(velocityPxPerMs);
            return;
        }
        // Only tell caller that we ended if both x and y animations have ended.
        OnAnimationEndListener onXEndListener = ((animation, canceled, centerX, velocityX) -> {
            mRectXAnimEnded = true;
            maybeOnEnd();
        });
        OnAnimationEndListener onYEndListener = ((animation, canceled, centerY, velocityY) -> {
            mRectYAnimEnded = true;
            maybeOnEnd();
        });

        float xVelocityPxPerS = velocityPxPerMs.x * 1000;
        float yVelocityPxPerS = velocityPxPerMs.y * 1000;
        float startX = mCurrentCenterX;
        float endX = mTargetRect.centerX();
        float startY = mCurrentY;
        float endY = getTrackedYFromRect(mTargetRect);
        float minVisibleChange = Math.abs(1f / mStartRect.height());

        ResourceProvider rp = DynamicResource.provider(context);
        long minVelocityXPxPerS = rp.getInt(R.dimen.swipe_up_min_velocity_x_px_per_s);
        long maxVelocityXPxPerS = rp.getInt(R.dimen.swipe_up_max_velocity_x_px_per_s);
        long minVelocityYPxPerS = rp.getInt(R.dimen.swipe_up_min_velocity_y_px_per_s);
        long maxVelocityYPxPerS = rp.getInt(R.dimen.swipe_up_max_velocity_y_px_per_s);
        float fallOffFactor = rp.getFloat(R.dimen.swipe_up_max_velocity_fall_off_factor);

        // We want the actual initial velocity to never dip below the minimum, and to taper off
        // once it's above the soft cap so that we can prevent the window from flying off
        // screen, while maintaining a natural feel.
        xVelocityPxPerS = adjustVelocity(
                xVelocityPxPerS, minVelocityXPxPerS, maxVelocityXPxPerS, fallOffFactor);
        yVelocityPxPerS = adjustVelocity(
                yVelocityPxPerS, minVelocityYPxPerS, maxVelocityYPxPerS, fallOffFactor);

        float stiffnessX = rp.getFloat(R.dimen.swipe_up_rect_x_stiffness);
        float dampingX = rp.getFloat(R.dimen.swipe_up_rect_x_damping_ratio);
        mRectXSpring =
                new SpringAnimation(this, RECT_CENTER_X)
                        .setSpring(
                                new SpringForce(endX)
                                        .setStiffness(stiffnessX)
                                        .setDampingRatio(dampingX)
                        ).setStartValue(startX)
                        .setStartVelocity(xVelocityPxPerS)
                        .addEndListener(onXEndListener);

        float stiffnessY = rp.getFloat(R.dimen.swipe_up_rect_y_stiffness);
        float dampingY = rp.getFloat(R.dimen.swipe_up_rect_y_damping_ratio);
        mRectYSpring =
                new SpringAnimation(this, RECT_Y)
                        .setSpring(
                                new SpringForce(endY)
                                        .setStiffness(stiffnessY)
                                        .setDampingRatio(dampingY)
                        )
                        .setStartValue(startY)
                        .setStartVelocity(yVelocityPxPerS)
                        .addEndListener(onYEndListener);

        float stiffnessZ = rp.getFloat(R.dimen.swipe_up_rect_scale_stiffness_v2);
        float dampingZ = rp.getFloat(R.dimen.swipe_up_rect_scale_damping_ratio_v2);
        mRectScaleAnim =
                new SpringAnimation(this, RECT_SCALE_PROGRESS)
                        .setSpring(
                                new SpringForce(1f)
                                        .setStiffness(stiffnessZ)
                                        .setDampingRatio(dampingZ))
                        .setStartVelocity(velocityPxPerMs.y * minVisibleChange)
                        .setMaxValue(1f)
                        .setMinimumVisibleChange(minVisibleChange)
                        .addEndListener((animation, canceled, value, velocity) -> {
                            mRectScaleAnimEnded = true;
                            maybeOnEnd();
                        });

        setCanRelease(false);
        mAnimsStarted = true;

        mRectXSpring.start();
        mRectYSpring.start();

        mRectScaleAnim.start();
        for (Animator.AnimatorListener animatorListener : mAnimatorListeners) {
            animatorListener.onAnimationStart(null);
        }
    }

    private void startHomeAnimation(PointF velocity) {
        final boolean handoff = mHasInitialVelocity || velocity.x != 0f || velocity.y != 0f;
        mHomeX = new WindowMotion(mCurrentCenterX, mTargetRect.centerX(),
                handoff ? velocity.x : Float.NaN, mMotion.homeDuration,
                mMotion.isIos ? IosHomeMotion.center(mCurrentCenterX, mTargetRect.centerX(),
                        mTargetRect.width(), true) : mMotion.homeInterpolator,
                mMotion.positionStiffness, mMotion.positionDamping);
        mHomeY = new WindowMotion(mCurrentY, mTargetRect.centerY(),
                handoff ? velocity.y : Float.NaN, mMotion.homeDuration,
                mMotion.isIos ? IosHomeMotion.center(mCurrentY, mTargetRect.centerY(),
                        mTargetRect.height(), false) : mMotion.homeInterpolator,
                mMotion.positionStiffness, mMotion.positionDamping);
        float sizeVelocity = mInitialSizeVelocity;
        if (!Float.isFinite(sizeVelocity) && handoff) {
            sizeVelocity = Math.max(0f, -velocity.y)
                    / Math.max(1f, mStartRect.height() - mTargetRect.height());
        }
        mHomeSize = new WindowMotion(0f, 1f, sizeVelocity, mMotion.homeHeightDuration,
                mMotion.isIos ? IosHomeMotion.height(mStartRect.height(), mTargetRect.height())
                        : mMotion.homeSizeInterpolator,
                mMotion.sizeStiffness, mMotion.sizeDamping);
        mHomeWidth = new WindowMotion(0f, 1f,
                Float.isFinite(mInitialWidthVelocity) ? mInitialWidthVelocity : sizeVelocity,
                mMotion.homeWidthDuration,
                mMotion.isIos ? IosHomeMotion.width(mStartRect.width(), mTargetRect.width())
                        : mMotion.homeSizeInterpolator,
                mMotion.sizeStiffness, mMotion.sizeDamping);
        mHomeAnimator = ValueAnimator.ofFloat(0f, 1f);
        mHomeAnimator.setDuration(mMotion.homeDuration);
        mHomeAnimator.setInterpolator(com.android.app.animation.Interpolators.LINEAR);
        mHomeAnimator.addUpdateListener(animator -> {
            mHomeElapsed = animator.getAnimatedFraction() * mMotion.homeDuration;
            float progress = mMotion.homeInterpolator.getInterpolation(animator.getAnimatedFraction());
            mCurrentCenterX = mMotion.isIos ? mHomeX.value(mHomeElapsed)
                    : mHomeX.value(mHomeElapsed, progress);
            mCurrentY = mMotion.isIos ? mHomeY.value(mHomeElapsed)
                    : mHomeY.value(mHomeElapsed, progress);
            mCurrentScaleProgress = mHomeSize.value(mHomeElapsed);
            mCurrentWidthProgress = mHomeWidth.value(mHomeElapsed);
            // One frame updates position, size, rotation, icon and blur together.
            onUpdate();
        });
        mHomeAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mCancelled) return;
                mRectXAnimEnded = mRectYAnimEnded = mRectScaleAnimEnded = true;
                maybeOnEnd();
            }
        });
        mAnimsStarted = true;
        setCanRelease(false);
        for (Animator.AnimatorListener listener : mAnimatorListeners) {
            listener.onAnimationStart(null);
        }
        if (!mCancelled) {
            // Replace the simulator's preparation transaction in the same frame, including
            // a release from a small-window hover, before the animator's first vsync pulse.
            onUpdate();
            if (!mCancelled) mHomeAnimator.start();
        }
    }

    public void end() {
        if (mCancelled || isEnded()) return;
        removePendingUpdate();
        if (mHomeAnimator != null) {
            if (mAnimsStarted && !mCancelled) mHomeAnimator.end();
            return;
        }
        if (mAnimsStarted) {
            if (mRectXSpring.canSkipToEnd()) {
                mRectXSpring.skipToEnd();
            }
            if (mRectYSpring.canSkipToEnd()) {
                mRectYSpring.skipToEnd();
            }
            if (mRectScaleAnim.canSkipToEnd()) {
                mRectScaleAnim.skipToEnd();
            }
            mCurrentScaleProgress = mRectScaleAnim.getSpring().getFinalPosition();
            mCurrentCenterX = mTargetRect.centerX();
            mCurrentY = getTrackedYFromRect(mTargetRect);

        }

        mRectXAnimEnded = true;
        mRectYAnimEnded = true;
        mRectScaleAnimEnded = true;
        maybeOnEnd();
    }

    public boolean isEnded() {
        return mRectXAnimEnded && mRectYAnimEnded && mRectScaleAnimEnded;
    }

    public boolean isRunning() {
        return mAnimsStarted && !mCancelled;
    }

    private void onUpdate() {
        onUpdate(false);
    }

    private void onUpdate(boolean finalFrame) {
        if (isEnded() && !finalFrame) {
            // Prevent further updates from being called. This can happen between callbacks for
            // ending the x/y/scale animations.
            return;
        }

        if (!mOnUpdateListeners.isEmpty()) {
            float progress = Utilities.boundToRange(mCurrentScaleProgress, 0f, 1f);
            float sizeProgress = mMotion == null ? progress
                    : boundSizeProgress(mCurrentScaleProgress,
                            mStartRect.height(), mTargetRect.height());
            float widthProgress = mMotion == null ? sizeProgress
                    : boundSizeProgress(mCurrentWidthProgress,
                            mStartRect.width(), mTargetRect.width());
            float currentWidth = Utilities.mapRange(widthProgress, mStartRect.width(),
                    mTargetRect.width());
            float currentHeight = Utilities.mapRange(sizeProgress, mStartRect.height(),
                    mTargetRect.height());
            switch (mMotion == null ? mTracking : TRACKING_CENTER) {
                case TRACKING_TOP:
                    mCurrentRect.set(mCurrentCenterX - currentWidth / 2,
                            mCurrentY,
                            mCurrentCenterX + currentWidth / 2,
                            mCurrentY + currentHeight);
                    break;
                case TRACKING_BOTTOM:
                    mCurrentRect.set(mCurrentCenterX - currentWidth / 2,
                            mCurrentY - currentHeight,
                            mCurrentCenterX + currentWidth / 2,
                            mCurrentY);
                    break;
                case TRACKING_CENTER:
                    mCurrentRect.set(mCurrentCenterX - currentWidth / 2,
                            mCurrentY - currentHeight / 2,
                            mCurrentCenterX + currentWidth / 2,
                            mCurrentY + currentHeight / 2);
                    break;
            }
            for (OnUpdateListener onUpdateListener : mOnUpdateListeners) {
                onUpdateListener.onUpdate(mCurrentRect, progress);
            }
        }
    }

    private void maybeOnEnd() {
        if (mAnimsStarted && isEnded()) {
            // Emit the final combined frame before releasing the remote surface.
            removePendingUpdate();
            mAnimsStarted = false;
            if (mHomeAnimator == null) onUpdate(true);
            setCanRelease(true);
            for (Animator.AnimatorListener animatorListener : mAnimatorListeners) {
                animatorListener.onAnimationEnd(null);
            }
        }
    }

    /** Abort a return to Home when the gesture was cancelled and the app stays open. */
    public void cancelWithoutContinuation() {
        mOnCancelContinuation = null;
        cancel();
    }

    public void cancel() {
        if (mCancelled || isEnded()) return;
        if (mOnCancelContinuation != null) {
            Runnable continuation = mOnCancelContinuation;
            mOnCancelContinuation = null;
            continuation.run();
        }
        mCancelled = true;
        removePendingUpdate();
        // Stop before callbacks: floating-view cleanup can call end() reentrantly. A new
        // gesture must not receive a final, icon-sized frame from the cancelled animation.
        mAnimsStarted = false;
        mRectXAnimEnded = true;
        mRectYAnimEnded = true;
        mRectScaleAnimEnded = true;
        for (Animator.AnimatorListener listener : mAnimatorListeners) {
            listener.onAnimationCancel(null);
        }
        if (mHomeAnimator != null) {
            mHomeAnimator.cancel();
        } else {
            if (mRectXSpring != null) mRectXSpring.cancel();
            if (mRectYSpring != null) mRectYSpring.cancel();
            if (mRectScaleAnim != null) mRectScaleAnim.cancel();
        }
        for (OnUpdateListener listener : mOnUpdateListeners) {
            listener.onCancel();
        }
        setCanRelease(true);
        for (Animator.AnimatorListener listener : mAnimatorListeners) {
            listener.onAnimationEnd(null);
        }
    }

    /**
     * Modify the given velocity so that it's never below the minimum value, and falls off by the
     * given factor once it goes above the maximum value.
     * In order for the max soft cap to be enforced, the fall-off factor must be >1.
     */
    private static float adjustVelocity(float velocity, long min, long max, float factor) {
        float sign = Math.signum(velocity);
        float magnitude = Math.abs(velocity);

        // If the absolute velocity is less than the min, bump it up.
        if (magnitude < min) {
            return min * sign;
        }

        // If the absolute velocity falls between min and max, or the fall-off factor is invalid,
        // do nothing.
        if (magnitude <= max || factor <= 1) {
            return velocity;
        }

        // Scale the excess velocity by the fall-off factor.
        float excess = magnitude - max;
        float scaled = (float) Math.pow(excess, 1f / factor);
        return (max + scaled) * sign;
    }

    public interface OnUpdateListener {
        /**
         * Called when an update is made to the animation.
         * @param currentRect The rect of the window.
         * @param progress [0, 1] The progress of the rect scale animation.
         */
        void onUpdate(RectF currentRect, float progress);

        default void onCancel() { }
    }

    private abstract static class SpringConfig {
        protected RectF startRect;
        protected RectF targetRect;
        protected @Tracking int tracking;
        protected float stiffnessX;
        protected float stiffnessY;
        protected float dampingX;
        protected float dampingY;
        protected float rectStiffness;
        protected float minVisChange;
        protected int maxVelocityPxPerS;

        private SpringConfig(Context context, RectF start, RectF target) {
            startRect = start;
            targetRect = target;

            ResourceProvider rp = DynamicResource.provider(context);
            minVisChange = rp.getDimension(R.dimen.swipe_up_fling_min_visible_change);
            maxVelocityPxPerS = (int) rp.getDimension(R.dimen.swipe_up_max_velocity);
        }
    }

    /**
     * Standard spring configuration parameters.
     */
    public static class DefaultSpringConfig extends SpringConfig {

        public DefaultSpringConfig(Context context, DeviceProfile deviceProfile,
                RectF startRect, RectF targetRect) {
            super(context, startRect, targetRect);

            ResourceProvider rp = DynamicResource.provider(context);
            tracking = getDefaultTracking(deviceProfile);
            stiffnessX = rp.getFloat(R.dimen.swipe_up_rect_xy_stiffness);
            stiffnessY = rp.getFloat(R.dimen.swipe_up_rect_xy_stiffness);
            dampingX = rp.getFloat(R.dimen.swipe_up_rect_xy_damping_ratio);
            dampingY = rp.getFloat(R.dimen.swipe_up_rect_xy_damping_ratio);

            this.startRect = startRect;
            this.targetRect = targetRect;

            // Increase the stiffness for devices where we want the window size to transform
            // quicker.
            boolean shouldUseHigherStiffness = deviceProfile != null
                    && (deviceProfile.getDeviceProperties().isLandscape() || deviceProfile.getDeviceProperties().isTablet());
            rectStiffness = shouldUseHigherStiffness
                    ? rp.getFloat(R.dimen.swipe_up_rect_scale_higher_stiffness)
                    : rp.getFloat(R.dimen.swipe_up_rect_scale_stiffness);
        }

        private @Tracking int getDefaultTracking(@Nullable DeviceProfile deviceProfile) {
            @Tracking int tracking;
            if (deviceProfile == null) {
                tracking = startRect.bottom < targetRect.bottom
                        ? TRACKING_BOTTOM
                        : TRACKING_TOP;
            } else {
                int heightPx = deviceProfile.getDeviceProperties().getHeightPx();
                Rect padding = deviceProfile.mWorkspaceProfile.getWorkspacePadding();

                final float topThreshold = heightPx / 3f;
                final float bottomThreshold = deviceProfile.getDeviceProperties().getHeightPx() - padding.bottom;

                if (targetRect.bottom > bottomThreshold) {
                    tracking = TRACKING_CENTER;
                } else if (targetRect.top < topThreshold) {
                    tracking = TRACKING_TOP;
                } else {
                    tracking = TRACKING_CENTER;
                }
            }
            return tracking;
        }
    }

    /**
     * Spring configuration parameters for Taskbar/Hotseat items on devices that have a taskbar.
     */
    public static class TaskbarHotseatSpringConfig extends SpringConfig {

        public TaskbarHotseatSpringConfig(Context context, RectF start, RectF target) {
            super(context, start, target);

            ResourceProvider rp = DynamicResource.provider(context);
            tracking = TRACKING_CENTER;
            stiffnessX = rp.getFloat(R.dimen.taskbar_swipe_up_rect_x_stiffness);
            stiffnessY = rp.getFloat(R.dimen.taskbar_swipe_up_rect_y_stiffness);
            dampingX = rp.getFloat(R.dimen.taskbar_swipe_up_rect_x_damping);
            dampingY = rp.getFloat(R.dimen.taskbar_swipe_up_rect_y_damping);
            rectStiffness = rp.getFloat(R.dimen.taskbar_swipe_up_rect_scale_stiffness);
        }
    }

}
