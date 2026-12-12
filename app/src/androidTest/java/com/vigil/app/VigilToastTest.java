package com.vigil.app;

import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.LocaleList;
import android.os.SystemClock;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class VigilToastTest {
    private Instrumentation in;
    private Context c;
    private MainActivity activity;

    @Before
    public void setUp() {
        in = InstrumentationRegistry.getInstrumentation();
        c = in.getTargetContext();
        VigilToast.animationsEnabledOverrideForTest = false;
        VigilToast.durationOverrideMsForTest = null;
        VigilToast.recommendedTimeoutOverrideMsForTest = null;
        VigilToast.touchExplorationOverrideForTest = null;
        Intent intent = new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(UpdateRuntime.EXTRA_SUPPRESS_AUTO_UPDATE_PROMPT, true);
        activity = (MainActivity) in.startActivitySync(intent);
        in.waitForIdleSync();
    }

    @After
    public void tearDown() {
        VigilToast.animationsEnabledOverrideForTest = null;
        VigilToast.durationOverrideMsForTest = null;
        VigilToast.recommendedTimeoutOverrideMsForTest = null;
        VigilToast.touchExplorationOverrideForTest = null;
        if (activity != null) {
            in.runOnMainSync(() -> {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    VigilToast.dismissFor(activity);
                    activity.finish();
                }
            });
            in.waitForIdleSync();
        }
    }

    @Test
    public void topPositionRespectsStatusBarCutoutInsetsAndPassesOutsideTouchesThrough() {
        AtomicBoolean outsideClicked = new AtomicBoolean(false);
        AtomicReference<VigilToast.DismissReason> tapDismissReason = new AtomicReference<>();
        in.runOnMainSync(() -> {
            activity.selectTab(R.id.nav_connection);
            View diagBtn = activity.ui(R.id.diagBtn);
            diagBtn.setOnClickListener(v -> outsideClicked.set(true));
            VigilToast toast = VigilToast.builder(activity)
                    .setMessage(R.string.gms_guard_repair_done)
                    .setTone(VigilToast.Tone.SUCCESS)
                    .setTopAnchor(activity.ui(R.id.toolbarContainer))
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            tapDismissReason.set(reason);
                        }
                    })
                    .show();
            assertNotNull(toast);
            assertTrue(toast.isShowing());
        });
        in.waitForIdleSync();

        final float[] diagCenter = new float[2];
        in.runOnMainSync(() -> {
            View card = activity.ui(R.id.vigilToastCard);
            View toolbar = activity.ui(R.id.toolbarContainer);
            assertNotNull(card);
            assertTrue(card.isShown());
            int[] cardPos = new int[2];
            int[] toolbarPos = new int[2];
            card.getLocationInWindow(cardPos);
            toolbar.getLocationInWindow(toolbarPos);
            int toolbarBottom = toolbarPos[1] + toolbar.getHeight();
            int minGapPx = Math.round(8f * activity.getResources().getDisplayMetrics().density);
            assertTrue("Anchored top toast must sit below toolbarContainer: cardTop="
                            + cardPos[1] + " toolbarBottom=" + toolbarBottom,
                    cardPos[1] >= toolbarBottom + minGapPx - 2);
            assertTrue("Top toast must remain in upper half",
                    cardPos[1] + card.getHeight() < activity.getWindow().getDecorView().getHeight() / 2);

            View overlay = activity.ui(R.id.vigilToastOverlay);
            assertNotNull(overlay);
            // Outside touch over toolbar or below card must return false from overlay dispatchTouchEvent.
            long now = SystemClock.uptimeMillis();
            MotionEvent aboveDown = MotionEvent.obtain(
                    now, now, MotionEvent.ACTION_DOWN, overlay.getWidth() / 2f, Math.max(1f, toolbarBottom / 2f), 0);
            MotionEvent belowDown = MotionEvent.obtain(
                    now, now, MotionEvent.ACTION_DOWN, overlay.getWidth() / 2f, card.getBottom() + 40f, 0);
            try {
                assertFalse("Overlay must not intercept touches over the toolbar above the toast",
                        overlay.dispatchTouchEvent(aboveDown));
                assertFalse("Overlay must not intercept touches below the toast card",
                        overlay.dispatchTouchEvent(belowDown));
            } finally {
                aboveDown.recycle();
                belowDown.recycle();
            }

            View diagBtn = activity.ui(R.id.diagBtn);
            int[] diagPos = new int[2];
            diagBtn.getLocationOnScreen(diagPos);
            diagCenter[0] = diagPos[0] + diagBtn.getWidth() / 2f;
            diagCenter[1] = diagPos[1] + diagBtn.getHeight() / 2f;
        });

        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, diagCenter[0], diagCenter[1], 0);
        MotionEvent up = MotionEvent.obtain(downTime, downTime + 40L, MotionEvent.ACTION_UP, diagCenter[0], diagCenter[1], 0);
        try {
            in.sendPointerSync(down);
            in.sendPointerSync(up);
        } finally {
            down.recycle();
            up.recycle();
        }
        in.waitForIdleSync();
        assertTrue("Touches outside top toast must reach underlying controls", outsideClicked.get());

        // Light tap on non-button toast body dismisses with MANUAL reason.
        in.runOnMainSync(() -> {
            View overlay = activity.ui(R.id.vigilToastOverlay);
            View card = activity.ui(R.id.vigilToastCard);
            float cx = card.getLeft() + card.getWidth() / 2f;
            float cy = card.getTop() + card.getHeight() / 2f;
            long t = SystemClock.uptimeMillis();
            MotionEvent td = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0);
            MotionEvent tu = MotionEvent.obtain(t, t + 30L, MotionEvent.ACTION_UP, cx, cy, 0);
            try {
                overlay.dispatchTouchEvent(td);
                overlay.dispatchTouchEvent(tu);
            } finally {
                td.recycle();
                tu.recycle();
            }
            assertEquals(VigilToast.DismissReason.MANUAL, tapDismissReason.get());
            assertNull(VigilToast.activeFor(activity));
        });
    }

    @Test
    public void allFourTonesRenderDistinctBadgesLiveRegionAndDismissAccessibilityAction() {
        Set<Integer> badgeBgColors = new HashSet<>();
        for (VigilToast.Tone tone : VigilToast.Tone.values()) {
            AtomicReference<VigilToast.DismissReason> dismissedReason = new AtomicReference<>();
            in.runOnMainSync(() -> {
                VigilToast toast = VigilToast.builder(activity)
                        .setMessage("Tone test: " + tone.name())
                        .setTone(tone)
                        .setCallback(new VigilToast.Callback() {
                            @Override
                            public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                                dismissedReason.set(reason);
                            }
                        })
                        .show();
                assertNotNull(toast);
                assertEquals(tone, toast.getTone());
                View card = toast.getView();
                ImageView icon = card.findViewById(R.id.vigilToastIcon);
                assertNotNull(icon.getDrawable());
                assertNotNull(icon.getBackgroundTintList());
                badgeBgColors.add(icon.getBackgroundTintList().getDefaultColor());
                assertTrue("Toast card must be screen-reader focusable for TalkBack ACTION_DISMISS",
                        ViewCompat.isScreenReaderFocusable(card));
                assertEquals(ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE,
                        ViewCompat.getAccessibilityLiveRegion(card));

                AccessibilityNodeInfoCompat nodeInfo = AccessibilityNodeInfoCompat.obtain();
                try {
                    ViewCompat.onInitializeAccessibilityNodeInfo(card, nodeInfo);
                    assertTrue("Toast card must be dismissable for accessibility", nodeInfo.isDismissable());
                    boolean hasDismissAction = false;
                    for (AccessibilityNodeInfoCompat.AccessibilityActionCompat action : nodeInfo.getActionList()) {
                        if (action.getId() == AccessibilityNodeInfoCompat.ACTION_DISMISS) {
                            hasDismissAction = true;
                            break;
                        }
                    }
                    assertTrue("Toast card must expose ACTION_DISMISS", hasDismissAction);
                } finally {
                    nodeInfo.recycle();
                }

                assertTrue(ViewCompat.performAccessibilityAction(card, AccessibilityNodeInfoCompat.ACTION_DISMISS, null));
                assertEquals(VigilToast.DismissReason.MANUAL, dismissedReason.get());
                assertFalse(toast.isShowing());
            });
        }
        assertEquals("All four tones must produce distinct badge container colors",
                VigilToast.Tone.values().length, badgeBgColors.size());

        // WARNING / ERROR and long messages default to DURATION_LONG_MS for readability.
        in.runOnMainSync(() -> {
            VigilToast warn = VigilToast.show(activity, R.string.shizuku_grant_success_restricted_warning, VigilToast.Tone.WARNING);
            assertNotNull(warn);
            assertEquals(VigilToast.DURATION_LONG_MS, warn.getDurationMs());
            warn.dismissImmediate();
        });

        // Touch exploration (TalkBack) skips alpha=0 enter animation so live region announces immediately.
        VigilToast.animationsEnabledOverrideForTest = true;
        VigilToast.touchExplorationOverrideForTest = true;
        in.runOnMainSync(() -> {
            VigilToast tbToast = VigilToast.show(activity, "TalkBack announcement", VigilToast.Tone.INFO);
            assertNotNull(tbToast);
            assertEquals(1f, tbToast.getView().getAlpha(), 0.001f);
            assertEquals(0f, tbToast.getView().getTranslationY(), 0.001f);
            tbToast.dismissImmediate();
        });
        VigilToast.touchExplorationOverrideForTest = null;
        VigilToast.animationsEnabledOverrideForTest = false;

        // Verify AccessibilityManager timeout extension and Integer.MAX_VALUE no-overflow handling.
        VigilToast.recommendedTimeoutOverrideMsForTest = 15_000;
        in.runOnMainSync(() -> {
            VigilToast extended = VigilToast.show(activity, "Extended timeout", VigilToast.Tone.INFO);
            assertNotNull(extended);
            assertEquals(VigilToast.DURATION_DEFAULT_MS, extended.getDurationMs());
            assertEquals(15_000, extended.getEffectiveDurationMs());
            extended.dismissImmediate();
        });

        VigilToast.recommendedTimeoutOverrideMsForTest = Integer.MAX_VALUE;
        in.runOnMainSync(() -> {
            VigilToast sticky = VigilToast.builder(activity)
                    .setMessage("Sticky a11y toast")
                    .setTone(VigilToast.Tone.WARNING)
                    .setDurationMs(8_000)
                    .setAction(R.string.gms_guard_reset_alert_action, v -> { })
                    .show();
            assertNotNull(sticky);
            assertTrue(sticky.isNoAutoTimeout());
            assertEquals(Integer.MAX_VALUE, sticky.getEffectiveDurationMs());
            assertEquals(Long.MAX_VALUE, sticky.getRemainingDurationMs());
            assertTrue(sticky.isShowing());
            sticky.dismissImmediate();
        });
    }

    @Test
    public void compact320dpLargeFont13xAndRtlWrapActionWithoutClippingOrEllipsis() {
        Locale[] locales = {
                Locale.US,
                Locale.SIMPLIFIED_CHINESE,
                Locale.TRADITIONAL_CHINESE,
                Locale.forLanguageTag("ar")
        };
        for (Locale locale : locales) {
            Configuration config = new Configuration(c.getResources().getConfiguration());
            config.setLocales(new LocaleList(locale));
            config.screenWidthDp = 320;
            config.smallestScreenWidthDp = 320;
            config.fontScale = 1.3f;
            Context cfgCtx = new ContextThemeWrapper(c.createConfigurationContext(config), R.style.AppTheme);
            float density = cfgCtx.getResources().getDisplayMetrics().density;
            int maxWidthPx = Math.round((320f - 32f) * density); // 320dp screen minus 16dp start/end margins
            int minTouchPx = Math.round(48f * density);

            View card = LayoutInflater.from(cfgCtx).inflate(R.layout.view_vigil_toast, null, false);
            card.setLayoutDirection(
                    "ar".equals(locale.getLanguage()) ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
            ImageView icon = card.findViewById(R.id.vigilToastIcon);
            TextView msg = card.findViewById(R.id.vigilToastMessage);
            MaterialButton action = card.findViewById(R.id.vigilToastAction);
            icon.setImageResource(R.drawable.ic_toast_warning);
            msg.setText(cfgCtx.getString(R.string.gms_guard_reset_alert_message));
            action.setText(cfgCtx.getString(R.string.gms_guard_reset_alert_action));
            action.setVisibility(View.VISIBLE);

            int widthSpec = View.MeasureSpec.makeMeasureSpec(maxWidthPx, View.MeasureSpec.EXACTLY);
            int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            card.measure(widthSpec, heightSpec);
            card.layout(0, 0, card.getMeasuredWidth(), card.getMeasuredHeight());

            assertTrue("Card width must fit 320dp container for " + locale, card.getMeasuredWidth() <= maxWidthPx);
            assertTrue("Action touch height must be >= 48dp for " + locale, action.getMeasuredHeight() >= minTouchPx);
            assertNotNull("Message layout must exist for " + locale, msg.getLayout());
            for (int i = 0; i < msg.getLayout().getLineCount(); i++) {
                assertEquals("Message must not ellipsize on line " + i + " for " + locale,
                        0, msg.getLayout().getEllipsisCount(i));
            }
            if (action.getLayout() != null) {
                for (int i = 0; i < action.getLayout().getLineCount(); i++) {
                    assertEquals("Action label must not ellipsize for " + locale,
                            0, action.getLayout().getEllipsisCount(i));
                }
            }
            Rect iconRect = new Rect(icon.getLeft(), icon.getTop(), icon.getRight(), icon.getBottom());
            Rect msgRect = new Rect(msg.getLeft(), msg.getTop(), msg.getRight(), msg.getBottom());
            Rect actionRect = new Rect(action.getLeft(), action.getTop(), action.getRight(), action.getBottom());
            assertFalse("Icon and message must not overlap for " + locale, Rect.intersects(iconRect, msgRect));
            assertFalse("Icon and action must not overlap for " + locale, Rect.intersects(iconRect, actionRect));
            assertFalse("Message and action must not overlap for " + locale, Rect.intersects(msgRect, actionRect));

            // Also verify longest plain warning message (118-char EN) never ellipsizes at 320dp + 1.3x.
            action.setVisibility(View.GONE);
            msg.setText(cfgCtx.getString(R.string.shizuku_grant_success_restricted_warning));
            card.measure(widthSpec, heightSpec);
            card.layout(0, 0, card.getMeasuredWidth(), card.getMeasuredHeight());
            assertNotNull(msg.getLayout());
            for (int i = 0; i < msg.getLayout().getLineCount(); i++) {
                assertEquals("Longest warning must not ellipsize at 320dp+1.3x for " + locale,
                        0, msg.getLayout().getEllipsisCount(i));
            }
        }
    }

    @Test
    public void swipeUpAndHorizontalSwipeDismissWithSwipeReasonAndZeroScaleSettlesImmediately() {
        // 1) Swipe upward dismisses with DismissReason.SWIPE
        AtomicReference<VigilToast.DismissReason> upReason = new AtomicReference<>();
        in.runOnMainSync(() -> {
            VigilToast toast = VigilToast.builder(activity)
                    .setMessage("Swipe up to dismiss")
                    .setTone(VigilToast.Tone.INFO)
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            upReason.set(reason);
                        }
                    })
                    .show();
            assertNotNull(toast);
            assertEquals(1f, toast.getView().getAlpha(), 0.001f);
            assertEquals(0f, toast.getView().getTranslationY(), 0.001f);
        });
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            View overlay = activity.ui(R.id.vigilToastOverlay);
            View card = activity.ui(R.id.vigilToastCard);
            float cx = card.getLeft() + card.getWidth() / 2f;
            float cy = card.getTop() + card.getHeight() / 2f;
            dispatchDrag(overlay, cx, cy, cx, cy - Math.max(120f, card.getHeight()));
            assertEquals(VigilToast.DismissReason.SWIPE, upReason.get());
            assertNull(VigilToast.activeFor(activity));
            assertNull(activity.ui(R.id.vigilToastOverlay));
        });

        // 2) Horizontal swipe dismisses with DismissReason.SWIPE
        AtomicReference<VigilToast.DismissReason> horizReason = new AtomicReference<>();
        in.runOnMainSync(() -> {
            VigilToast toast = VigilToast.builder(activity)
                    .setMessage("Swipe right to dismiss")
                    .setTone(VigilToast.Tone.WARNING)
                    .setAction(R.string.gms_guard_reset_alert_action, v -> { })
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            horizReason.set(reason);
                        }
                    })
                    .show();
            assertNotNull(toast);
        });
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            View overlay = activity.ui(R.id.vigilToastOverlay);
            View card = activity.ui(R.id.vigilToastCard);
            float cx = card.getLeft() + card.getWidth() / 2f;
            float cy = card.getTop() + card.getHeight() / 2f;
            dispatchDrag(overlay, cx, cy, cx + card.getWidth() * 0.5f, cy);
            assertEquals(VigilToast.DismissReason.SWIPE, horizReason.get());
            assertNull(VigilToast.activeFor(activity));
            assertNull(activity.ui(R.id.vigilToastOverlay));
        });

        // 3) Multi-touch pointer handoff must not jump or falsely swipe-dismiss when primary finger lifts.
        AtomicReference<VigilToast.DismissReason> multiTouchReason = new AtomicReference<>();
        in.runOnMainSync(() -> {
            VigilToast toast = VigilToast.builder(activity)
                    .setMessage("Multi-touch safety")
                    .setTone(VigilToast.Tone.INFO)
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            multiTouchReason.set(reason);
                        }
                    })
                    .show();
            assertNotNull(toast);
        });
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            View overlay = activity.ui(R.id.vigilToastOverlay);
            View card = activity.ui(R.id.vigilToastCard);
            float leftX = card.getLeft() + 24f;
            float rightX = card.getRight() - 24f;
            float cy = card.getTop() + card.getHeight() / 2f;
            long t = SystemClock.uptimeMillis();

            MotionEvent.PointerProperties p0 = new MotionEvent.PointerProperties();
            p0.id = 0; p0.toolType = MotionEvent.TOOL_TYPE_FINGER;
            MotionEvent.PointerProperties p1 = new MotionEvent.PointerProperties();
            p1.id = 1; p1.toolType = MotionEvent.TOOL_TYPE_FINGER;
            MotionEvent.PointerCoords c0 = new MotionEvent.PointerCoords();
            c0.x = leftX; c0.y = cy; c0.pressure = 1f; c0.size = 1f;
            MotionEvent.PointerCoords c1 = new MotionEvent.PointerCoords();
            c1.x = rightX; c1.y = cy; c1.pressure = 1f; c1.size = 1f;

            MotionEvent down0 = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN,
                    1, new MotionEvent.PointerProperties[]{p0}, new MotionEvent.PointerCoords[]{c0},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            MotionEvent down1 = MotionEvent.obtain(t, t + 10L,
                    MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    2, new MotionEvent.PointerProperties[]{p0, p1}, new MotionEvent.PointerCoords[]{c0, c1},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            MotionEvent up0 = MotionEvent.obtain(t, t + 20L,
                    MotionEvent.ACTION_POINTER_UP | (0 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    2, new MotionEvent.PointerProperties[]{p0, p1}, new MotionEvent.PointerCoords[]{c0, c1},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            MotionEvent move1 = MotionEvent.obtain(t, t + 30L, MotionEvent.ACTION_MOVE,
                    1, new MotionEvent.PointerProperties[]{p1}, new MotionEvent.PointerCoords[]{c1},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            MotionEvent up1 = MotionEvent.obtain(t, t + 40L, MotionEvent.ACTION_UP,
                    1, new MotionEvent.PointerProperties[]{p1}, new MotionEvent.PointerCoords[]{c1},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            try {
                overlay.dispatchTouchEvent(down0);
                overlay.dispatchTouchEvent(down1);
                overlay.dispatchTouchEvent(up0);
                overlay.dispatchTouchEvent(move1);
                overlay.dispatchTouchEvent(up1);
            } finally {
                down0.recycle(); down1.recycle(); up0.recycle(); move1.recycle(); up1.recycle();
            }
            assertNull("Secondary pointer handoff + UP must not trigger false swipe or tap dismiss", multiTouchReason.get());
            VigilToast active = VigilToast.activeFor(activity);
            assertNotNull(active);
            assertTrue(active.isShowing());
            active.dismissImmediate();
        });

        // 4) Closing host dialog mid-swipe exit animation must preserve SWIPE reason (not overwrite with DETACHED).
        VigilToast.animationsEnabledOverrideForTest = true;
        AtomicReference<VigilToast.DismissReason> midExitReason = new AtomicReference<>();
        AtomicReference<BottomSheetDialog> animSheetRef = new AtomicReference<>();
        in.runOnMainSync(() -> {
            BottomSheetDialog sheet = new BottomSheetDialog(activity);
            sheet.setContentView(R.layout.bottom_sheet_app_details);
            sheet.show();
            animSheetRef.set(sheet);
            VigilToast.builder(sheet, activity)
                    .setMessage("Mid-exit swipe")
                    .setTone(VigilToast.Tone.WARNING)
                    .setAnimateEnter(false)
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            midExitReason.set(reason);
                        }
                    })
                    .show();
        });
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            BottomSheetDialog sheet = animSheetRef.get();
            View overlay = sheet.getWindow().getDecorView().findViewById(R.id.vigilToastOverlay);
            View card = sheet.getWindow().getDecorView().findViewById(R.id.vigilToastCard);
            float cx = card.getLeft() + card.getWidth() / 2f;
            float cy = card.getTop() + card.getHeight() / 2f;
            dispatchDrag(overlay, cx, cy, cx + card.getWidth() * 0.6f, cy);
            // Immediately close dialog while 160ms swipe exit animation is still running.
            sheet.dismiss();
        });
        in.waitForIdleSync();
        assertEquals(VigilToast.DismissReason.SWIPE, midExitReason.get());

        // 5) Touch hold during enter animation pauses timeout beyond 220ms enter + 500ms duration, invokes onShown once,
        //    and resuming on long-hold release eventually fires TIMEOUT.
        final int[] shownCount = {0};
        AtomicReference<VigilToast.DismissReason> enterHoldReason = new AtomicReference<>();
        AtomicReference<VigilToast> enterHoldToastRef = new AtomicReference<>();
        in.runOnMainSync(() -> {
            VigilToast toast = VigilToast.builder(activity)
                    .setMessage("Hold during enter")
                    .setTone(VigilToast.Tone.INFO)
                    .setDurationMs(500)
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onShown(VigilToast t) {
                            shownCount[0]++;
                        }

                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            enterHoldReason.set(reason);
                        }
                    })
                    .show();
            assertNotNull(toast);
            enterHoldToastRef.set(toast);
        });
        long layoutDeadline = SystemClock.elapsedRealtime() + 500L;
        while (SystemClock.elapsedRealtime() < layoutDeadline) {
            final boolean[] laidOut = {false};
            in.runOnMainSync(() -> {
                View card = activity.findViewById(R.id.vigilToastCard);
                laidOut[0] = card != null && card.getHeight() > 0;
            });
            if (laidOut[0]) break;
            SystemClock.sleep(10L);
        }
        in.runOnMainSync(() -> {
            View overlay = activity.findViewById(R.id.vigilToastOverlay);
            View card = activity.findViewById(R.id.vigilToastCard);
            float cx = card.getLeft() + card.getTranslationX() + card.getWidth() / 2f;
            float cy = card.getTop() + card.getTranslationY() + card.getHeight() / 2f;
            long downTime = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cx, cy, 0);
            try {
                overlay.dispatchTouchEvent(down);
            } finally {
                down.recycle();
            }
        });
        // Wait beyond both the 220ms enter animation and 500ms duration while held: must still stay showing!
        SystemClock.sleep(900L);
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            assertTrue("Toast held during enter animation must stay showing", enterHoldToastRef.get().isShowing());
            assertEquals("onShown must fire once when enter finishes", 1, shownCount[0]);
            assertNull("Must not time out while held", enterHoldReason.get());
            // Releasing after >= longPressTimeout must resume timeout instead of tap-dismissing immediately.
            View overlay = activity.findViewById(R.id.vigilToastOverlay);
            View card = activity.findViewById(R.id.vigilToastCard);
            float cx = card.getLeft() + card.getTranslationX() + card.getWidth() / 2f;
            float cy = card.getTop() + card.getTranslationY() + card.getHeight() / 2f;
            long now = SystemClock.uptimeMillis();
            MotionEvent up = MotionEvent.obtain(now - 600L, now, MotionEvent.ACTION_UP, cx, cy, 0);
            try {
                overlay.dispatchTouchEvent(up);
            } finally {
                up.recycle();
            }
            assertTrue("Long hold release must resume timer rather than instant tap-dismiss",
                    enterHoldToastRef.get().isShowing());
            assertEquals("onShown must still be exactly once after release", 1, shownCount[0]);
        });
        long timeoutDeadline = SystemClock.elapsedRealtime() + 2_500L;
        while (SystemClock.elapsedRealtime() < timeoutDeadline) {
            if (enterHoldReason.get() != null) break;
            SystemClock.sleep(30L);
        }
        in.waitForIdleSync();
        assertEquals("Resumed timer after long hold must fire TIMEOUT",
                VigilToast.DismissReason.TIMEOUT, enterHoldReason.get());
        assertFalse(enterHoldToastRef.get().isShowing());
        VigilToast.animationsEnabledOverrideForTest = false;
    }

    @Test
    public void rapidConsecutiveTriggersReplaceCleanlyAndDialogOrActivityTeardownLeavesZeroViews() {
        List<VigilToast.DismissReason> firstReasons = new ArrayList<>();
        List<VigilToast.DismissReason> secondReasons = new ArrayList<>();
        AtomicReference<VigilToast> thirdRef = new AtomicReference<>();

        in.runOnMainSync(() -> {
            VigilToast t1 = VigilToast.builder(activity)
                    .setMessage("First")
                    .setTone(VigilToast.Tone.INFO)
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            firstReasons.add(reason);
                        }
                    })
                    .show();
            VigilToast t2 = VigilToast.builder(activity)
                    .setMessage("Second")
                    .setTone(VigilToast.Tone.SUCCESS)
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            secondReasons.add(reason);
                        }
                    })
                    .show();
            VigilToast t3 = VigilToast.builder(activity)
                    .setMessage("Third")
                    .setTone(VigilToast.Tone.ERROR)
                    .show();
            assertNotNull(t1);
            assertNotNull(t2);
            assertNotNull(t3);
            thirdRef.set(t3);

            assertEquals(1, firstReasons.size());
            assertEquals(VigilToast.DismissReason.REPLACED, firstReasons.get(0));
            assertEquals(1, secondReasons.size());
            assertEquals(VigilToast.DismissReason.REPLACED, secondReasons.get(0));
            assertSame(t3, VigilToast.activeFor(activity));
            assertEquals(1, countOverlays(activity.findViewById(android.R.id.content)));

            // Re-entrant toast triggered from inside onDismissed(REPLACED) must still leave only one overlay.
            AtomicReference<VigilToast> reentrantRef = new AtomicReference<>();
            VigilToast t4 = VigilToast.builder(activity)
                    .setMessage("Fourth")
                    .setTone(VigilToast.Tone.INFO)
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            if (reason == VigilToast.DismissReason.REPLACED) {
                                reentrantRef.set(VigilToast.show(activity, "Re-entrant winner", VigilToast.Tone.SUCCESS));
                            }
                        }
                    })
                    .show();
            assertNotNull(t4);
            VigilToast t5 = VigilToast.show(activity, "Fifth replaced reentrantly", VigilToast.Tone.WARNING);
            assertNotNull(t5);
            assertNotNull(reentrantRef.get());
            assertSame("Re-entrant toast must win cleanly", reentrantRef.get(), VigilToast.activeFor(activity));
            assertFalse("Superseded toast must not stay showing", t5.isShowing());
            assertEquals("Re-entrant replacement must leave exactly 1 overlay",
                    1, countOverlays(activity.findViewById(android.R.id.content)));
            thirdRef.set(reentrantRef.get());
        });

        // Verify BottomSheetDialog teardown detaches cleanly AND blocks re-entrant show into the detaching host.
        AtomicReference<VigilToast.DismissReason> dialogReason = new AtomicReference<>();
        AtomicReference<VigilToast> reentrantDetachToastRef = new AtomicReference<>();
        AtomicReference<BottomSheetDialog> sheetRef = new AtomicReference<>();
        in.runOnMainSync(() -> {
            BottomSheetDialog sheet = new BottomSheetDialog(activity);
            sheet.setContentView(R.layout.bottom_sheet_app_details);
            sheet.show();
            sheetRef.set(sheet);
            VigilToast dialogToast = VigilToast.builder(sheet, activity)
                    .setMessage("Inside sheet")
                    .setTone(VigilToast.Tone.WARNING)
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            dialogReason.set(reason);
                            if (reason == VigilToast.DismissReason.DETACHED) {
                                reentrantDetachToastRef.set(VigilToast.builder(sheet, null)
                                        .setMessage("Must not reattach to detaching sheet")
                                        .setTone(VigilToast.Tone.ERROR)
                                        .show());
                            }
                        }
                    })
                    .show();
            assertNotNull(dialogToast);
            assertTrue(dialogToast.isHostedInDialog());
            assertSame(dialogToast, VigilToast.activeFor(sheet));
        });
        in.waitForIdleSync();
        in.runOnMainSync(() -> sheetRef.get().dismiss());
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            assertEquals(VigilToast.DismissReason.DETACHED, dialogReason.get());
            assertNull("Re-entrant show during DETACHED must not attach to detaching dialog",
                    reentrantDetachToastRef.get());
            assertNull(VigilToast.activeFor(sheetRef.get()));
        });

        // Verify compact AlertDialog falls back to Activity so auto-dismissing buttons never swallow error toasts.
        AtomicReference<AlertDialog> alertRef = new AtomicReference<>();
        AtomicReference<VigilToast> alertFallbackRef = new AtomicReference<>();
        in.runOnMainSync(() -> {
            AlertDialog alert = new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.adb_grant_title)
                    .setMessage(R.string.adb_grant_copy_failed)
                    .setPositiveButton(R.string.done_action, null)
                    .show();
            alertRef.set(alert);
            VigilToast fallbackToast = VigilToast.builder(alert, activity)
                    .setMessage(R.string.page_missing)
                    .setTone(VigilToast.Tone.ERROR)
                    .setTopAnchor(activity.ui(R.id.toolbarContainer))
                    .show();
            assertNotNull(fallbackToast);
            assertFalse("Compact AlertDialog must fall back to Activity host", fallbackToast.isHostedInDialog());
            assertNull(VigilToast.activeFor(alert));
            assertSame(fallbackToast, VigilToast.activeFor(activity));
            alertFallbackRef.set(fallbackToast);
            thirdRef.set(fallbackToast);
            alert.dismiss();
        });
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            assertTrue("Activity-hosted toast must remain visible after compact AlertDialog dismisses",
                    alertFallbackRef.get().isShowing());
            assertSame(alertFallbackRef.get(), VigilToast.activeFor(activity));
        });

        // Verify Activity finish/destroy cleans up remaining toast with zero leaked overlays.
        final MainActivity target = activity;
        in.runOnMainSync(target::finish);
        long deadline = SystemClock.elapsedRealtime() + 5_000L;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!thirdRef.get().isShowing() && target.isDestroyed()) break;
            SystemClock.sleep(50L);
        }
        assertFalse("Activity teardown must dismiss active top toast", thirdRef.get().isShowing());
        activity = null;
    }

    private static int countOverlays(ViewGroup host) {
        if (host == null) return 0;
        int count = 0;
        for (int i = 0; i < host.getChildCount(); i++) {
            if (host.getChildAt(i).getId() == R.id.vigilToastOverlay) count++;
        }
        return count;
    }

    private static void dispatchDrag(View target, float startX, float startY, float endX, float endY) {
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0);
        target.dispatchTouchEvent(down);
        down.recycle();
        int steps = 6;
        for (int i = 1; i <= steps; i++) {
            float f = i / (float) steps;
            float x = startX + (endX - startX) * f;
            float y = startY + (endY - startY) * f;
            MotionEvent move = MotionEvent.obtain(downTime, downTime + i * 16L, MotionEvent.ACTION_MOVE, x, y, 0);
            target.dispatchTouchEvent(move);
            move.recycle();
        }
        MotionEvent up = MotionEvent.obtain(
                downTime, downTime + (steps + 1) * 16L, MotionEvent.ACTION_UP, endX, endY, 0);
        target.dispatchTouchEvent(up);
        up.recycle();
    }
}
