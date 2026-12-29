/*
 * Copyright (C) 2020 The Android Open Source Project
 * Modified by the ArkUI Project in 2026 for interrupted app launch handoffs.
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

import static android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD;
import static android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.app.ActivityManager.RunningTaskInfo;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Matrix;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.util.ArrayMap;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.RemoteAnimationTarget;
import android.view.Surface;
import android.view.SurfaceControl;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import com.android.launcher3.DeviceProfile;
import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.dagger.LauncherAppComponent;
import com.android.launcher3.dagger.LauncherAppSingleton;
import com.android.launcher3.util.AllModulesMinusWMProxy;
import com.android.launcher3.util.DisplayController;
import com.android.launcher3.util.DisplayController.Info;
import com.android.launcher3.util.NavigationMode;
import com.android.launcher3.util.RotationUtils;
import com.android.launcher3.util.SandboxApplication;
import com.android.launcher3.util.WindowBounds;
import com.android.launcher3.util.window.CachedDisplayInfo;
import com.android.launcher3.util.window.WindowManagerProxy;
import com.android.quickstep.FallbackActivityInterface;
import com.android.quickstep.util.SurfaceTransaction.MockProperties;

import dagger.BindsInstance;
import dagger.Component;

import org.hamcrest.Description;
import org.hamcrest.TypeSafeMatcher;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.List;

@SmallTest
@RunWith(AndroidJUnit4.class)
public class TaskViewSimulatorTest {

    @Rule public final SandboxApplication app = new SandboxApplication();

    @Test
    public void taskProperlyScaled_portrait_noRotation_sameInsets1() {
        new TaskMatrixVerifier()
                .withLauncherSize(1200, 2450)
                .withDensityDpi(420)
                .withInsets(new Rect(0, 80, 0, 120))
                .verifyNoTransforms();
    }

    @Test
    public void taskProperlyScaled_portrait_noRotation_sameInsets2() {
        new TaskMatrixVerifier()
                .withLauncherSize(1200, 2450)
                .withDensityDpi(420)
                .withInsets(new Rect(55, 80, 55, 120))
                .verifyNoTransforms();
    }

    @Test
    public void taskProperlyScaled_landscape_noRotation_sameInsets1() {
        new TaskMatrixVerifier()
                .withLauncherSize(2450, 1250)
                .withDensityDpi(420)
                .withInsets(new Rect(0, 80, 0, 40))
                .verifyNoTransforms();
    }

    @Test
    public void taskProperlyScaled_landscape_noRotation_sameInsets2() {
        new TaskMatrixVerifier()
                .withLauncherSize(2450, 1250)
                .withDensityDpi(420)
                .withInsets(new Rect(0, 80, 120, 0))
                .verifyNoTransforms();
    }

    @Test
    public void taskProperlyScaled_landscape_noRotation_sameInsets3() {
        new TaskMatrixVerifier()
                .withLauncherSize(2450, 1250)
                .withDensityDpi(420)
                .withInsets(new Rect(55, 80, 55, 120))
                .verifyNoTransforms();
    }

    @Test
    public void taskProperlyScaled_landscape_rotated() {
        new TaskMatrixVerifier()
                .withLauncherSize(1200, 2450)
                .withDensityDpi(420)
                .withInsets(new Rect(0, 80, 0, 120))
                .withAppBounds(
                        new Rect(0, 0, 2450, 1200),
                        new Rect(0, 80, 0, 120),
                        Surface.ROTATION_90)
                .verifyNoTransforms();
    }

    @Test
    public void launchToGesture_portrait_preservesVisibleCardAndTopContent() {
        new TaskMatrixVerifier()
                .withLauncherSize(1200, 2450)
                .withDensityDpi(420)
                .withInsets(new Rect(0, 80, 0, 120))
                .verifyTopAnchoredLaunchHandoff();
    }

    @Test
    public void openingSnapshot_nextSwipeKeepsTaskIdentityAndReleasesFrozenFrame() {
        new TaskMatrixVerifier()
                .withLauncherSize(1200, 2450)
                .withDensityDpi(420)
                .withInsets(new Rect(0, 80, 0, 120))
                .verifyOpeningSnapshotHandoff(false);
    }

    @Test
    public void openingSnapshot_replacedAfterInputSelectionReleasesCurrentOwner() {
        new TaskMatrixVerifier()
                .withLauncherSize(1200, 2450)
                .withDensityDpi(420)
                .withInsets(new Rect(0, 80, 0, 120))
                .verifyOpeningSnapshotHandoff(true);
    }

    @Test
    public void closingSnapshot_doesNotClaimNextDesktopSwipe() {
        new TaskMatrixVerifier()
                .withLauncherSize(1200, 2450)
                .withDensityDpi(420)
                .withInsets(new Rect(0, 80, 0, 120))
                .verifyClosingSnapshotIsNotOpening();
    }

    @Test
    public void cancelledReturn_doesNotSeedNextLaunch() {
        new TaskMatrixVerifier()
                .withLauncherSize(1200, 2450)
                .withDensityDpi(420)
                .withInsets(new Rect(0, 80, 0, 120))
                .verifyCancelledReturn();
    }

    @Test
    public void reopenLandedIcon_usesScrolledAndScaledPage() {
        new TaskMatrixVerifier()
                .withLauncherSize(1200, 2450)
                .withDensityDpi(420)
                .withInsets(new Rect(0, 80, 0, 120))
                .verifyLandedIconHandoff();
    }

    private class TaskMatrixVerifier extends TransformParams {

        private Point mDisplaySize = new Point();
        private int mDensityDpi = DisplayMetrics.DENSITY_DEFAULT;
        private Rect mDisplayInsets = new Rect();
        private Rect mAppBounds = new Rect();
        private Rect mLauncherInsets = new Rect();

        private Rect mAppInsets;

        private int mAppRotation = -1;
        private DeviceProfile mDeviceProfile;
        private RectF mExpectedVisibleBounds;

        TaskMatrixVerifier withLauncherSize(int width, int height) {
            mDisplaySize.set(width, height);
            if (mAppBounds.isEmpty()) {
                mAppBounds.set(0, 0, width, height);
            }
            return this;
        }

        TaskMatrixVerifier withDensityDpi(int densityDpi) {
            mDensityDpi = densityDpi;
            return this;
        }

        TaskMatrixVerifier withInsets(Rect insets) {
            mDisplayInsets.set(insets);
            mLauncherInsets.set(insets);
            return this;
        }

        TaskMatrixVerifier withAppBounds(Rect bounds, Rect insets, int appRotation) {
            mAppBounds.set(bounds);
            mAppInsets = insets;
            mAppRotation = appRotation;
            return this;
        }

        void verifyNoTransforms() {
            TaskViewSimulator tvs = createSimulator();
            tvs.fullScreenProgress.value = 1;
            tvs.recentsViewScale.value = tvs.getFullScreenScale();
            tvs.apply(this);
        }

        void verifyTopAnchoredLaunchHandoff() {
            final TaskViewSimulator tvs = createSimulator();
            final RunningTaskInfo taskInfo = new RunningTaskInfo();
            taskInfo.taskId = 42;
            taskInfo.configuration.windowConfiguration.setActivityType(ACTIVITY_TYPE_STANDARD);
            taskInfo.configuration.windowConfiguration.setWindowingMode(WINDOWING_MODE_FULLSCREEN);
            final RemoteAnimationTarget target = new RemoteAnimationTarget(taskInfo.taskId,
                    RemoteAnimationTarget.MODE_OPENING, new SurfaceControl(), false,
                    new Rect(), mAppInsets, 0, new Point(), mAppBounds, mAppBounds,
                    taskInfo.configuration.windowConfiguration, false, null, mAppBounds,
                    taskInfo, false);
            tvs.setPreview(target, null);
            tvs.fullScreenProgress.value = 1;
            tvs.recentsViewScale.value = tvs.getFullScreenScale();

            final RectF launchCard = new RectF(280, 600, 920, 1400);
            final AppWindowAnimationState.Session opening =
                    AppWindowAnimationState.beginOpening(target, mDeviceProfile);
            try {
                opening.record(launchCard, .4f /* openness */, 24f /* cornerRadius */,
                        0f /* verticalCropAnchor */);
                final AppWindowAnimationState.GestureHandoff handoff =
                        AppWindowAnimationState.takeForGesture(taskInfo.taskId);
                Assert.assertNotNull(handoff);
                tvs.setGestureHandoff(handoff);
                mExpectedVisibleBounds = new RectF(launchCard);
                tvs.apply(this);

                // Taking over a partially opened app must keep its displayed card, then move
                // with the finger without restoring a centered crop that clips the app title.
                tvs.recentsViewSecondaryTranslation.value = -120f;
                mExpectedVisibleBounds.offset(0, -120f);
                tvs.apply(this);
            } finally {
                opening.finish();
                target.leash.release();
            }
        }

        void verifyOpeningSnapshotHandoff(boolean captureBeforeReplacement) {
            final TaskViewSimulator tvs = createSimulator();
            final RunningTaskInfo taskInfo = new RunningTaskInfo();
            taskInfo.taskId = 43;
            taskInfo.displayId = Display.DEFAULT_DISPLAY;
            taskInfo.configuration.windowConfiguration.setActivityType(ACTIVITY_TYPE_STANDARD);
            taskInfo.configuration.windowConfiguration.setWindowingMode(WINDOWING_MODE_FULLSCREEN);
            final RemoteAnimationTarget target = new RemoteAnimationTarget(taskInfo.taskId,
                    RemoteAnimationTarget.MODE_OPENING, new SurfaceControl(), false,
                    new Rect(), mAppInsets, 0, new Point(), mAppBounds, mAppBounds,
                    taskInfo.configuration.windowConfiguration, false, null, mAppBounds,
                    taskInfo, false);
            final AppWindowAnimationState.Session opening =
                    AppWindowAnimationState.beginOpening(target, mDeviceProfile);
            AppWindowAnimationState.Session continuation = null;
            final int[] pauseCount = {0};
            final int[] releaseCount = {0};
            try {
                final RectF launchCard = new RectF(280, 600, 920, 1400);
                opening.record(launchCard, .4f, 24f, 0f);
                AppWindowAnimationState.GestureHandoff handoff = captureBeforeReplacement
                        ? AppWindowAnimationState.captureOpeningForGesture(Display.DEFAULT_DISPLAY)
                        : null;
                continuation = opening.continueWith(() -> releaseCount[0]++,
                        () -> pauseCount[0]++);
                Assert.assertNotNull(continuation);
                opening.cancel();
                opening.finish();
                if (!captureBeforeReplacement) {
                    handoff = AppWindowAnimationState.captureOpeningForGesture(
                            Display.DEFAULT_DISPLAY);
                }
                Assert.assertNotNull(handoff);
                Assert.assertSame(taskInfo, handoff.getTaskInfo());
                // The launch continued between DOWN and crossing the gesture threshold.
                launchCard.inset(-32f, -48f);
                continuation.record(launchCard, .55f, 20f, 0f);
                handoff.takeOver();
                AppWindowAnimationState.Pose pose = handoff.getPose(taskInfo.taskId,
                        mDeviceProfile);
                Assert.assertNotNull(pose);
                Assert.assertEquals(launchCard, pose.rect);
                Assert.assertEquals(0f, pose.sizeVelocity.length(), 0f);
                handoff.takeOver();
                Assert.assertEquals(1, pauseCount[0]);
                Assert.assertEquals(0, releaseCount[0]);
                Assert.assertTrue(continuation.isGestureOwned());
                Assert.assertNull(handoff.getOpeningTargets());

                // A snapshot has no live launch leash, but still seeds the new gesture's pose.
                tvs.setPreview(target, null);
                tvs.fullScreenProgress.value = 1;
                tvs.recentsViewScale.value = tvs.getFullScreenScale();
                tvs.setGestureHandoff(handoff);
                mExpectedVisibleBounds = new RectF(launchCard);
                tvs.apply(this);

                handoff.releaseTargets();
                handoff.finish();
                Assert.assertEquals(1, releaseCount[0]);
                Assert.assertNull(AppWindowAnimationState.captureOpeningForGesture(
                        Display.DEFAULT_DISPLAY));
            } finally {
                if (continuation != null) continuation.finish();
                opening.finish();
                target.leash.release();
            }
        }

        void verifyClosingSnapshotIsNotOpening() {
            createSimulator();
            final AppWindowAnimationState.Session closing =
                    AppWindowAnimationState.begin(44, mDeviceProfile);
            AppWindowAnimationState.Session continuation = null;
            try {
                closing.record(new RectF(280, 600, 920, 1400), .4f, 24f);
                continuation = closing.continueWith(() -> { }, () -> { });
                Assert.assertNotNull(continuation);
                closing.cancel();
                closing.finish();
                Assert.assertNull(AppWindowAnimationState.captureOpeningForGesture(
                        Display.DEFAULT_DISPLAY));
            } finally {
                if (continuation != null) continuation.finish();
                closing.finish();
            }
        }

        void verifyCancelledReturn() {
            createSimulator();
            AppWindowAnimationState.Session closing =
                    AppWindowAnimationState.begin(45, mDeviceProfile);
            closing.record(new RectF(200, 400, 600, 1200), .5f, 24f);
            closing.cancel();
            closing.finish();
            AppWindowAnimationState.Session next = AppWindowAnimationState.begin(45, mDeviceProfile);
            try {
                Assert.assertNull(next.previous);
            } finally {
                next.finish();
            }
        }

        void verifyLandedIconHandoff() {
            createSimulator();
            RunningTaskInfo task = new RunningTaskInfo();
            task.taskId = 46;
            RemoteAnimationTarget target = new RemoteAnimationTarget(task.taskId,
                    RemoteAnimationTarget.MODE_OPENING, new SurfaceControl(), false,
                    new Rect(), mAppInsets, 0, new Point(), mAppBounds, mAppBounds,
                    task.configuration.windowConfiguration, false, null, mAppBounds, task, false);
            Matrix page = new Matrix();
            page.setScale(.5f, .5f);
            page.postTranslate(-20f, 50f);
            AppWindowAnimationState.Session closing =
                    AppWindowAnimationState.begin(task.taskId, mDeviceProfile);
            AppWindowAnimationState.Session tail = null;
            AppWindowAnimationState.Session opening = null;
            int[] releases = {0};
            try {
                closing.record(new RectF(200, 400, 300, 500), 0f, 50f);
                tail = closing.continueWith(() -> releases[0]++, () -> { });
                Assert.assertNotNull(tail);
                closing.cancel();
                closing.finish();
                Assert.assertTrue(tail.isActive());
                opening = AppWindowAnimationState.beginOpening(target, mDeviceProfile, page);
                Assert.assertEquals(1, releases[0]);
                Assert.assertNotNull(opening.previous);
                Assert.assertEquals(new RectF(80, 250, 130, 300), opening.previous.rect);
                Assert.assertEquals(25f, opening.previous.cornerRadius, .001f);
            } finally {
                if (opening != null) opening.finish();
                if (tail != null) tail.finish();
                closing.finish();
                target.leash.release();
            }
        }

        private TaskViewSimulator createSimulator() {
            DisplayController mockController = mock(DisplayController.class);

            app.initDaggerComponent(
                    DaggerTaskViewSimulatorTest_TaskViewSimulatorTestComponent.builder()
                            .bindDisplayController(mockController));
            int rotation = mDisplaySize.x > mDisplaySize.y
                    ? Surface.ROTATION_90 : Surface.ROTATION_0;
            CachedDisplayInfo cdi = new CachedDisplayInfo(mDisplaySize, rotation);
            WindowBounds wm = new WindowBounds(
                    new Rect(0, 0, mDisplaySize.x, mDisplaySize.y),
                    mDisplayInsets);
            List<WindowBounds> allBounds = new ArrayList<>(4);
            for (int i = 0; i < 4; i++) {
                Rect boundsR = new Rect(wm.bounds);
                Rect insetsR = new Rect(wm.insets);

                RotationUtils.rotateRect(insetsR, RotationUtils.deltaRotation(rotation, i));
                RotationUtils.rotateRect(boundsR, RotationUtils.deltaRotation(rotation, i));
                boundsR.set(0, 0, Math.abs(boundsR.width()), Math.abs(boundsR.height()));
                allBounds.add(new WindowBounds(boundsR, insetsR));
            }

            WindowManagerProxy wmProxy = mock(WindowManagerProxy.class);
            doReturn(cdi).when(wmProxy).getDisplayInfo(any());
            doReturn(wm).when(wmProxy).getRealBounds(any(), any());
            doReturn(NavigationMode.NO_BUTTON).when(wmProxy).getNavigationMode(any());

            ArrayMap<CachedDisplayInfo, List<WindowBounds>> perDisplayBoundsCache =
                    new ArrayMap<>();
            perDisplayBoundsCache.put(cdi.normalize(wmProxy), allBounds);

            Configuration configuration = new Configuration();
            configuration.densityDpi = mDensityDpi;
            DisplayManager displayManager = app.getSystemService(DisplayManager.class);
            Assert.assertNotNull(displayManager);
            Display display = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
            Assert.assertNotNull(display);
            Context configurationContext = app.createDisplayContext(display)
                    .createConfigurationContext(configuration);
            Assert.assertSame(app, configurationContext.getApplicationContext());

            DisplayController.Info info = new Info(
                    configurationContext, false, wmProxy, perDisplayBoundsCache, mDensityDpi);
            when(mockController.getInfo()).thenReturn(info);

            mDeviceProfile = InvariantDeviceProfile.INSTANCE.get(app)
                    .getBestMatch(mAppBounds.width(), mAppBounds.height(), rotation);
            mDeviceProfile.updateInsets(mLauncherInsets);

            TaskViewSimulator tvs = new TaskViewSimulator(configurationContext,
                    FallbackActivityInterface.INSTANCE, false, 0);
            tvs.setDp(mDeviceProfile);

            int launcherRotation = info.rotation;
            if (mAppRotation < 0) {
                mAppRotation = launcherRotation;
            }

            tvs.getOrientationState().update(launcherRotation, mAppRotation);
            if (mAppInsets == null) {
                mAppInsets = new Rect(mLauncherInsets);
            }
            tvs.setPreviewBounds(mAppBounds, mAppInsets);
            return tvs;
        }

        @Override
        public SurfaceTransaction createSurfaceParams(BuilderProxy proxy) {
            RecordingSurfaceTransaction transaction = new RecordingSurfaceTransaction();
            proxy.onBuildTargetParams(
                    transaction.mockProperties, mock(RemoteAnimationTarget.class), this);
            return transaction;
        }

        @Override
        public void applySurfaceParams(SurfaceTransaction params) {
            Assert.assertTrue(params instanceof RecordingSurfaceTransaction);
            MockProperties p = ((RecordingSurfaceTransaction) params).mockProperties;

            if (mExpectedVisibleBounds != null) {
                RectF visibleBounds = new RectF(p.windowCrop);
                p.matrix.mapRect(visibleBounds);
                Assert.assertEquals(mExpectedVisibleBounds.left, visibleBounds.left, 1f);
                Assert.assertEquals(mExpectedVisibleBounds.top, visibleBounds.top, 1f);
                Assert.assertEquals(mExpectedVisibleBounds.right, visibleBounds.right, 1f);
                Assert.assertEquals(mExpectedVisibleBounds.bottom, visibleBounds.bottom, 1f);
                Assert.assertEquals(0, p.windowCrop.top);
                float[] titlePoint = { mAppBounds.exactCenterX(), mAppInsets.top + 40f };
                p.matrix.mapPoints(titlePoint);
                Assert.assertTrue(mExpectedVisibleBounds.contains(titlePoint[0], titlePoint[1]));
                return;
            }

            // Verify that the task position remains the same
            RectF newAppBounds = new RectF(mAppBounds);
            p.matrix.mapRect(newAppBounds);
            Assert.assertThat(newAppBounds, new AlmostSame(mAppBounds));

            System.err.println("Bounds mapped: " + mAppBounds + " => " + newAppBounds);
        }
    }

    private static class AlmostSame extends TypeSafeMatcher<RectF>  {

        // Allow .1% error margin to account for float to int conversions
        private final float mErrorFactor = .001f;
        private final Rect mExpected;

        AlmostSame(Rect expected) {
            mExpected = expected;
        }

        @Override
        protected boolean matchesSafely(RectF item) {
            float errorWidth = mErrorFactor * mExpected.width();
            float errorHeight = mErrorFactor * mExpected.height();
            return Math.abs(item.left - mExpected.left) < errorWidth
                    && Math.abs(item.top - mExpected.top) < errorHeight
                    && Math.abs(item.right - mExpected.right) < errorWidth
                    && Math.abs(item.bottom - mExpected.bottom) < errorHeight;
        }

        @Override
        public void describeTo(Description description) {
            description.appendValue(mExpected);
        }
    }

    @LauncherAppSingleton
    @Component(modules = {AllModulesMinusWMProxy.class})
    interface TaskViewSimulatorTestComponent extends LauncherAppComponent {

        @Component.Builder
        interface Builder extends LauncherAppComponent.Builder {

            @BindsInstance
            Builder bindDisplayController(DisplayController controller);

            TaskViewSimulatorTestComponent build();
        }
    }
}
