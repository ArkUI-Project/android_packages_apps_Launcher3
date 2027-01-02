/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.launcher3.popup

import android.content.Context
import android.os.Trace
import android.view.View
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.AppWidgetResizeFrame
import com.android.launcher3.dragndrop.LauncherDragController
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.widget.LauncherAppWidgetHostView

/**
 * Controller for home screen items: folders, app pairs, widgets, and file system based items. This
 * controller does not handle apps or app shortcuts. This controller handles actions for the popups
 * such as showing and dismissing them.
 */
class PopupControllerForExtraHomeScreenItems<T>(
    private val popupDataRepository: PopupDataRepository,
    private val dragController: LauncherDragController,
) : PopupController<T> where T : Context, T : ActivityContext {
    override fun show(view: View): Popup {
        val container: PopupContainer<T>
        val activityContext: T = ActivityContext.lookupContext(view.context) as T
        val itemInfo = view.tag as ItemInfo
        try {
            Trace.beginSection("showPopupMenu")
            container =
                PopupContainer.create(
                    context = view.context,
                    originalView = view,
                    itemInfo = itemInfo,
                )
            dragController.addDragListener(container)
            val actions = popupDataRepository.getAllSupportedPopupActions(itemInfo).orEmpty()
            if (view is FolderIcon && activityContext is Launcher) {
                val locked = view.mInfo.isPrivacyLocked
                // Keep edits behind authentication while still supporting workspace drag.
                fun folderAction(icon: Int, label: Int, run: () -> Unit) =
                    PopupData(icon, label, PopupCategory.SYSTEM_SHORTCUT) { _, _, _ ->
                        container.close(false)
                        dragController.cancelDrag()
                        view.post { if (view.isAttachedToWindow) run() }
                    }
                val open = folderAction(R.drawable.ic_create_new_folder, R.string.folder_action_open) {
                    view.folder.animateOpen()
                }
                val toggle = folderAction(
                    R.drawable.ic_protected_locked,
                    if (locked) R.string.folder_action_unlock else R.string.folder_action_lock,
                ) { view.togglePrivacyLock() }
                val items = if (locked) listOf(open, toggle) else listOf(open, toggle) + actions
                container.showForSystemShortcuts(items, activityContext, view)
            } else if (actions.isNotEmpty()) {
                container.showForSystemShortcuts(actions, activityContext, view)
            }
            showResizeFrameIfNeeded(activityContext, itemInfo, view)
        } finally {
            logEvent(activityContext.statsLogManager, itemInfo.itemType, PopupEvent.OPEN)
            Trace.endSection()
        }
        return container
    }

    private fun showResizeFrameIfNeeded(
        activityContext: ActivityContext,
        itemInfo: ItemInfo,
        view: View,
    ) {
        val cellLayout = activityContext.getCellLayout(itemInfo.container, itemInfo.screenId)
        val resizeStrategy = DefaultPopupResizeStrategy()
        if (resizeStrategy.shouldShowResizeFrame(itemInfo, view, cellLayout)) {
            AppWidgetResizeFrame.showForWidget(view as LauncherAppWidgetHostView?, cellLayout)
        }
    }

    override fun dismiss() {}
}
