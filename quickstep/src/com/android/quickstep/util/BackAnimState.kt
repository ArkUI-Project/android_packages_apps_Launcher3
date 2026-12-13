/*
 * Copyright (C) 2024 The Android Open Source Project
 * Modified by the ArkUI Project in 2026 for window-animation completion and handoff.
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

package com.android.quickstep.util

import android.animation.AnimatorSet
import android.content.Context
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherAnimationRunner.AnimationResult
import com.android.launcher3.LauncherState
import com.android.launcher3.anim.AnimatorListeners.forEndCallback
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.util.RunnableList

/** Interface to represent animation for back to Launcher transition */
interface BackAnimState {

    fun addOnAnimCompleteCallback(r: Runnable)

    fun applyToAnimationResult(result: AnimationResult, c: Context)

    fun start(stateManager: StateManager<LauncherState, Launcher>)

    /** Shell aborted the transition. No visual continuation should outlive it. */
    fun cancel()
}

class AnimatorBackState(private val springAnim: RectFSpringAnim?, private val anim: AnimatorSet?) :
    BackAnimState {

    override fun addOnAnimCompleteCallback(r: Runnable) {
        val animWait = RunnableList()
        if (springAnim != null) {
            if (springAnim.isEnded) animWait.executeAllAndDestroy()
            else springAnim.addAnimatorListener(forEndCallback(animWait::executeAllAndDestroy))
        } else {
            anim?.addListener(forEndCallback(animWait::executeAllAndDestroy))
                ?: animWait.executeAllAndDestroy()
        }
        animWait.add(r)
    }

    override fun applyToAnimationResult(result: AnimationResult, c: Context) {
        // The window has its own clock. All-apps content may finish sooner, but Shell must
        // retain the closing surface until the window completes or is explicitly cancelled.
        springAnim?.takeUnless { it.isEnded }?.let { windowAnimation ->
            val finishWindow = result.deferFinish(windowAnimation::cancel)
            windowAnimation.addAnimatorListener(forEndCallback(finishWindow))
        }
        result.setAnimation(anim, c)
    }

    override fun start(stateManager: StateManager<LauncherState, Launcher>) {
        if (anim != null) {
            // The transition manager may already have registered this exact AnimatorSet.
            // Transfer its registration; cancelling it here sets its duration to zero.
            stateManager.setCurrentAnimation(anim, anim)
        }
        anim?.start()
    }

    override fun cancel() {
        springAnim?.cancelWithoutContinuation()
        anim?.cancel()
    }
}

class AlreadyStartedBackAnimState(
    private val onEndCallback: RunnableList,
    private val onCancel: Runnable,
) : BackAnimState {

    override fun addOnAnimCompleteCallback(r: Runnable) {
        onEndCallback.add(r)
    }

    override fun applyToAnimationResult(result: AnimationResult, c: Context) {
        addOnAnimCompleteCallback(result::onAnimationFinished)
    }

    override fun start(stateManager: StateManager<LauncherState, Launcher>) {}

    override fun cancel() = onCancel.run()
}
