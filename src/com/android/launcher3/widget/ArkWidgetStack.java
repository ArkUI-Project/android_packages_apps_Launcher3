// SPDX-License-Identifier: Apache-2.0
package com.android.launcher3.widget;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Context;
import android.graphics.Canvas;
import android.os.Process;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.android.launcher3.CellLayout;
import com.android.launcher3.Launcher;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.model.data.LauncherAppWidgetInfo;

import java.util.ArrayList;
import java.util.Collections;

public final class ArkWidgetStack extends FrameLayout {
    private final Launcher launcher;
    private final LauncherAppWidgetHostView host;
    private final AppWidgetManager manager;
    private final int owner;
    private final int slop;
    private final float density;
    private final ArrayList<Integer> ids = new ArrayList<>();
    private int current;
    private float downX, downY, offset, lateral;
    private boolean dragging, blocked;
    private VelocityTracker tracker;
    private ValueAnimator animation;
    private AlertDialog dialog;

    ArkWidgetStack(Launcher launcher, LauncherAppWidgetHostView host) {
        super(launcher);
        this.launcher = launcher;
        this.host = host;
        owner = host.getAppWidgetId();
        manager = AppWidgetManager.getInstance(launcher);
        density = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(launcher).getScaledTouchSlop();
        setClickable(true);
    }

    private LauncherAppWidgetInfo info() {
        return (LauncherAppWidgetInfo) host.getTag();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(() -> {
            if (isAttachedToWindow() && host.getTag() instanceof LauncherAppWidgetInfo) reload();
        });
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        recycle();
        if (dialog != null) dialog.dismiss();
        super.onDetachedFromWindow();
    }

    private void save(int selected) {
        ArkStackProvider.save(launcher, owner, ids, selected);
    }

    void reload() {
        stop();
        recycle();
        if (dialog != null) dialog.dismiss();
        removeAllViews();
        ids.clear();
        int selected = ArkStackProvider.prefs(launcher).getInt("current:" + owner, -1);
        for (int id : ArkStackProvider.members(launcher, owner)) {
            AppWidgetProviderInfo raw = manager.getAppWidgetInfo(id);
            if (raw == null || ArkStackProvider.isStack(launcher, raw)) continue;
            LauncherAppWidgetProviderInfo provider =
                    LauncherAppWidgetProviderInfo.fromProviderInfo(launcher, raw);
            AppWidgetHostView card = launcher.getAppWidgetHolder().createView(id, provider);
            if (card.getParent() instanceof ViewGroup parent) parent.removeView(card);
            LauncherAppWidgetInfo item = new LauncherAppWidgetInfo(id, provider.provider);
            item.user = provider.getProfile();
            item.spanX = info().spanX;
            item.spanY = info().spanY;
            card.setTag(item);
            card.setAccessibilityDelegate(null);
            card.setSaveFromParentEnabled(false);
            ids.add(id);
            addView(card, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            card.post(() -> {
                if (card.getParent() == this && getWidth() > 0 && getHeight() > 0) {
                    int x = Math.round(getWidth() / density);
                    int y = Math.round(getHeight() / density);
                    card.updateAppWidgetSize(null, x, y, x, y);
                }
            });
        }
        current = Math.max(0, ids.indexOf(selected));
        if (ids.isEmpty()) {
            View add = inflate(launcher, R.layout.ark_stack_empty, null);
            add.setOnClickListener(v -> choose());
            addView(add);
        }
        present();
    }

    private void present() {
        offset = lateral = 0;
        int depth = Math.min(2, Math.max(0, ids.size() - 1));
        setPadding(0, 0, 0, Math.round(depth * 3 * density));
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).setVisibility(i == current ? VISIBLE : INVISIBLE);
        }
        invalidate();
    }

    private void toast(int res) {
        Toast.makeText(launcher, res, Toast.LENGTH_SHORT).show();
    }

    private void choose() {
        if (!Utilities.isWorkspaceEditAllowed(launcher)) return;
        if (ids.size() >= ArkStackProvider.LIMIT) {
            toast(R.string.ark_stack_limit);
            return;
        }
        ArrayList<LauncherAppWidgetProviderInfo> choices = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        for (AppWidgetProviderInfo raw : manager.getInstalledProvidersForProfile(Process.myUserHandle())) {
            if ((raw.widgetCategory & AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN) == 0
                    || (raw.widgetFeatures & AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER) != 0
                    || ArkStackProvider.isStack(launcher, raw)) continue;
            LauncherAppWidgetProviderInfo p =
                    LauncherAppWidgetProviderInfo.fromProviderInfo(launcher, raw);
            if (!p.isMinSizeFulfilled() || p.spanX != info().spanX || p.spanY != info().spanY) continue;
            choices.add(p);
            names.add(p.loadLabel(launcher.getPackageManager()) + "  ·  " + p.spanX + " × " + p.spanY);
        }
        if (names.isEmpty()) {
            toast(R.string.ark_stack_none);
            return;
        }
        dialog = new AlertDialog.Builder(launcher).setTitle(R.string.ark_stack_more)
                .setItems(names.toArray(new String[0]), (d, i) -> bind(choices.get(i)))
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    public static ArkWidgetStack target(CellLayout layout, int[] cell, float[] center, View source) {
        if (!(source instanceof LauncherAppWidgetHostView) || cell[0] < 0 || cell[1] < 0) return null;
        View dest = layout.getChildAt(cell[0], cell[1]);
        if (!(dest instanceof LauncherAppWidgetHostView outer)
                || !(outer.getChildAt(0) instanceof ArkWidgetStack stack)
                || !(outer.getTag() instanceof LauncherAppWidgetInfo anchor)
                || !(source instanceof LauncherAppWidgetHostView widget)
                || source instanceof PendingAppWidgetHostView
                || !(source.getTag() instanceof LauncherAppWidgetInfo item)
                || item.appWidgetId <= 0 || !Process.myUserHandle().equals(item.user)
                || widget.getAppWidgetInfo() == null
                || ArkStackProvider.isStack(source.getContext(), widget.getAppWidgetInfo())
                || item.spanX != anchor.spanX || item.spanY != anchor.spanY
                || stack.ids.size() >= ArkStackProvider.LIMIT
                || stack.ids.contains(item.appWidgetId)) return null;
        int[] midpoint = new int[2];
        layout.regionToCenterPoint(anchor.cellX, anchor.cellY, anchor.spanX, anchor.spanY, midpoint);
        return Math.hypot(center[0] - midpoint[0], center[1] - midpoint[1]) < 42 * stack.density
                ? stack : null;
    }

    public void adopt(LauncherAppWidgetInfo item) {
        ids.add(item.appWidgetId);
        save(item.appWidgetId);
        // Preserve the binding when removing the old desktop row.
        launcher.getModelWriter().deleteItemFromDatabase(item, "Move widget into stack");
        reload();
        setScaleX(.94f);
        setScaleY(.94f);
        animate().scaleX(1f).scaleY(1f).setDuration(190).start();
    }

    private void bind(LauncherAppWidgetProviderInfo p) {
        LauncherWidgetHolder holder = launcher.getAppWidgetHolder();
        int id = holder.allocateAppWidgetId();
        if (id <= 0) {
            toast(R.string.ark_stack_error);
            return;
        }
        android.content.SharedPreferences prefs = ArkStackProvider.prefs(launcher);
        int old = prefs.getInt("pending", -1);
        if (old > 0) holder.deleteAppWidgetId(old);
        prefs.edit().putInt("pending", id).putInt("owner", owner).apply();
        try {
            if (!manager.bindAppWidgetIdIfAllowed(id, p.getProfile(), p.provider, null)) {
                ArkStackProvider.result(launcher, ArkStackProvider.CONFIG, Activity.RESULT_CANCELED);
                toast(R.string.ark_stack_error);
                return;
            }
            if (p.configure != null) {
                holder.startConfigActivity(launcher, id, ArkStackProvider.CONFIG);
                return;
            }
        } catch (SecurityException | IllegalArgumentException e) {
            ArkStackProvider.result(launcher, ArkStackProvider.CONFIG, Activity.RESULT_CANCELED);
            toast(R.string.ark_stack_error);
            return;
        }
        ArkStackProvider.result(launcher, ArkStackProvider.CONFIG, Activity.RESULT_OK);
    }

    boolean edit() {
        if (!Utilities.isWorkspaceEditAllowed(launcher)
                || dialog != null && dialog.isShowing()) return true;
        host.cancelLongPress();
        if (getChildAt(current) != null) getChildAt(current).cancelLongPress();
        recycle();
        stop();
        present();
        ArrayList<String> rows = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            AppWidgetProviderInfo p = manager.getAppWidgetInfo(ids.get(i));
            rows.add((i == current ? "● " : "") + (i + 1) + " · "
                    + (p == null ? "—" : p.loadLabel(launcher.getPackageManager())));
        }
        rows.add(getResources().getString(R.string.ark_stack_more));
        if (!ids.isEmpty()) rows.add(getResources().getString(R.string.ark_stack_split));
        dialog = new AlertDialog.Builder(launcher).setTitle(R.string.ark_stack_edit)
                .setItems(rows.toArray(new String[0]), (d, index) -> {
                    if (index < ids.size()) options(index);
                    else if (index == ids.size()) choose();
                    else move(-1);
                }).setNegativeButton(android.R.string.cancel, null).show();
        return true;
    }

    private void options(int index) {
        int id = ids.get(index);
        String[] labels = {getResources().getString(R.string.ark_stack_show),
                getResources().getString(R.string.ark_stack_up),
                getResources().getString(R.string.ark_stack_down),
                getResources().getString(R.string.ark_stack_move),
                getResources().getString(R.string.ark_stack_delete)};
        dialog = new AlertDialog.Builder(launcher).setItems(labels, (d, which) -> {
            if (which == 3) {
                move(index);
            } else if (which == 4) {
                dialog = new AlertDialog.Builder(launcher).setTitle(R.string.ark_stack_confirm)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok, (confirm, button) -> {
                            ids.remove(Integer.valueOf(id));
                            save(ids.isEmpty() ? -1 : ids.get(Math.min(index, ids.size() - 1)));
                            launcher.getAppWidgetHolder().deleteAppWidgetId(id);
                            reload();
                        }).show();
            } else {
                if (which != 0) Collections.swap(ids, index,
                        Math.floorMod(index + (which == 1 ? -1 : 1), ids.size()));
                save(id);
                reload();
                if (which != 0) edit();
            }
        }).show();
    }

    private void move(int index) {
        LauncherAppWidgetInfo anchor = info();
        if (!(host.getParent() instanceof View parent)
                || !(parent.getParent() instanceof CellLayout page)) return;
        ArrayList<Integer> moving = index < 0 ? new ArrayList<>(ids) : new ArrayList<>();
        if (index >= 0) moving.add(ids.get(index));
        ArrayList<int[]> places = new ArrayList<>();
        int sx = anchor.spanX, sy = anchor.spanY;
        boolean dissolve = moving.size() == ids.size();
        if (dissolve) places.add(new int[]{anchor.cellX, anchor.cellY});
        boolean[][] taken = new boolean[page.getCountX()][page.getCountY()];
        for (int y = 0; y <= page.getCountY() - sy; y++) {
            candidate: for (int x = 0; x <= page.getCountX() - sx; x++) {
                for (int i = x; i < x + sx; i++) for (int j = y; j < y + sy; j++) {
                    if (taken[i][j] || page.isOccupied(i, j)) continue candidate;
                }
                places.add(new int[]{x, y});
                for (int i = x; i < x + sx; i++) for (int j = y; j < y + sy; j++) {
                    taken[i][j] = true;
                }
            }
        }
        if (places.size() < moving.size()) {
            toast(R.string.ark_stack_full);
            return;
        }
        ArrayList<LauncherAppWidgetInfo> items = new ArrayList<>();
        for (int id : moving) {
            AppWidgetProviderInfo p = manager.getAppWidgetInfo(id);
            if (p == null) {
                toast(R.string.ark_stack_error);
                return;
            }
            LauncherAppWidgetInfo item = new LauncherAppWidgetInfo(id, p.provider);
            item.user = p.getProfile();
            item.spanX = sx;
            item.spanY = sy;
            items.add(item);
        }
        removeAllViews();
        ids.removeAll(moving);
        save(ids.isEmpty() ? -1 : ids.get(0));
        if (dissolve) launcher.removeItem(host, anchor, true, "Unstack widgets");
        for (int i = 0; i < items.size(); i++) {
            LauncherAppWidgetInfo item = items.get(i);
            int[] pos = places.get(i);
            launcher.getModelWriter().addItemToDatabase(item, anchor.container,
                    anchor.screenId, pos[0], pos[1]);
            launcher.bindAppWidget(item);
        }
        if (!dissolve) reload();
    }

    private boolean scrollable(View view, float x, float y, int direction) {
        if (view.canScrollVertically(direction)) return true;
        if (view instanceof ViewGroup group) {
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View child = group.getChildAt(i);
                float cx = x + view.getScrollX() - child.getX();
                float cy = y + view.getScrollY() - child.getY();
                if (child.isShown() && cx >= 0 && cy >= 0 && cx < child.getWidth()
                        && cy < child.getHeight() && scrollable(child, cx, cy, direction)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (ids.size() < 2) return super.dispatchTouchEvent(e);
        if (animation != null && e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // Finish the pending selection before dispatching a tap to a live RemoteViews child.
            animation.end();
        }
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            recycle();
            stop();
            present();
            downX = e.getX();
            downY = e.getY();
            blocked = dragging = false;
            tracker = VelocityTracker.obtain();
            // Keep the host's long-press helper able to see MOVE/UP and cancel a tap.
            // Intercept is disabled only after a vertical card swipe is detected.
        }
        if (tracker == null) return super.dispatchTouchEvent(e);
        tracker.addMovement(e);
        float dy = e.getY() - downY;
        if (e.getPointerCount() > 1) blocked = true;
        if (!blocked && !dragging && action == MotionEvent.ACTION_MOVE) {
            float dx = Math.abs(e.getX() - downX);
            if (dx > slop * 2 && dx > Math.abs(dy) * 1.75f) {
                blocked = true;
                getParent().requestDisallowInterceptTouchEvent(false);
            } else if (Math.abs(dy) > Math.max(slop, 12 * density)) {
                blocked = scrollable(getChildAt(current), downX, downY, dy < 0 ? 1 : -1);
                if (!blocked) {
                    dragging = true;
                    MotionEvent cancel = MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    host.cancelLongPress();
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            }
        }
        if (dragging && action == MotionEvent.ACTION_MOVE) {
            lateral = (float) Math.tanh((e.getX() - downX) / Math.max(1, getWidth()))
                    * getWidth() * .15f;
            offset = (float) Math.tanh(dy / Math.max(1, getHeight()));
            invalidate();
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean handled = dragging;
            if (handled) {
                tracker.computeCurrentVelocity(1000);
                float v = tracker.getYVelocity();
                boolean commit = !blocked && action == MotionEvent.ACTION_UP
                        && (Math.abs(dy) >= getHeight() * .5f + 25 * density
                            || Math.abs(dy) > 12 * density && Math.abs(v) >= 1000 * density
                            && v * dy > 0)
                        && v * dy >= -500 * density * Math.abs(dy);
                settle(commit ? (dy < 0 ? -1 : 1) : 0);
            }
            recycle();
            if (handled) return true;
        }
        return dragging || super.dispatchTouchEvent(e);
    }

    private void recycle() {
        if (tracker != null) tracker.recycle();
        tracker = null;
        dragging = false;
    }

    private int next(float direction) {
        return Math.floorMod(current + (direction < 0 ? 1 : -1), ids.size());
    }

    private void stop() {
        if (animation != null) {
            animation.removeAllListeners();
            animation.cancel();
            animation = null;
        }
    }

    private void settle(int target) {
        stop();
        float startX = lateral;
        animation = ValueAnimator.ofFloat(offset, target);
        animation.setDuration((long) (130 + Math.abs(target - offset) * 130));
        animation.setInterpolator(new PathInterpolator(.18f, .82f, .24f, 1f));
        animation.addUpdateListener(a -> {
            offset = (float) a.getAnimatedValue();
            lateral = startX * (1f - a.getAnimatedFraction());
            invalidate();
        });
        animation.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                animation = null;
                if (target != 0 && !ids.isEmpty()) {
                    current = next(target);
                    save(ids.get(current));
                }
                present();
            }
        });
        animation.start();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (ids.size() < 2 || getChildCount() != ids.size()) {
            super.dispatchDraw(canvas);
            return;
        }
        float t = Math.min(1f, Math.abs(offset));
        boolean down = offset > 0;
        int count = ids.size();
        int incoming = next(down ? 1 : -1);
        if (count > 2) {
            int third = Math.floorMod(current + (down ? -2 : 2), count);
            drawLayer(canvas, third, 2f, 0, 0, .6f);
        }
        // Pulling down lifts the previous card over the front, pushing up lifts the front.
        float lift = (float) Math.sin(Math.PI * t);
        if (down) {
            drawLayer(canvas, current, t, lateral, .09f * lift, 1f);
            drawLayer(canvas, incoming, 1 - t, -lateral, -.67f * lift, 1f);
        } else {
            drawLayer(canvas, incoming, 1 - t, lateral * .1f, -.05f * lift, 1f);
            drawLayer(canvas, current, t, lateral, -.72f * lift, 1f);
        }
    }

    private void drawLayer(Canvas canvas, int index, float depth, float x, float y, float alpha) {
        float width = getWidth(), height = getHeight() - getPaddingBottom();
        boolean wide = width > height * 1.4f;
        boolean rear = depth > 1;
        float spread = Math.min(1f, depth);
        float shiftX = rear ? (wide ? -24 : -12) : (wide ? 14 : 6);
        float shiftY = rear ? 3 : (wide ? -6 : -10);
        float tilt = rear ? (wide ? -3 : -5) : 3;
        float scale = 1 - spread * (rear ? .09f : .05f);
        int checkpoint = canvas.save();
        canvas.translate(x + shiftX * density * spread, y * height + shiftY * density * spread);
        canvas.rotate(tilt * spread + x * 12 / Math.max(1f, width), width / 2, height / 2);
        canvas.scale(scale, scale, width / 2, height / 2);
        if (alpha < 1f) canvas.saveLayerAlpha(0, 0, width, height, (int) (255 * alpha));
        drawChild(canvas, getChildAt(index), getDrawingTime());
        canvas.restoreToCount(checkpoint);
    }
}
