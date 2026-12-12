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
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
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
    public void bottomPositionCentersCompactPillAboveNavAndPassesOutsideTouchesThrough() {
        AtomicBoolean outsideClicked = new AtomicBoolean(false);
        AtomicReference<VigilToast.DismissReason> tapDismissReason = new AtomicReference<>();
        in.runOnMainSync(() -> {
            activity.selectTab(R.id.nav_connection);
            View diagBtn = activity.ui(R.id.diagBtn);
            diagBtn.setOnClickListener(v -> outsideClicked.set(true));
            VigilToast toast = VigilToast.builder(activity)
                    .setMessage(R.string.about_version_copied)
                    .setTone(VigilToast.Tone.SUCCESS)
                    .setBottomAnchor(activity.ui(R.id.bottomNav))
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
            View bottomNav = activity.ui(R.id.bottomNav);
            View overlay = activity.ui(R.id.vigilToastOverlay);
            assertNotNull(card);
            assertNotNull(bottomNav);
            assertNotNull(overlay);
            assertTrue(card.isShown());

            float density = activity.getResources().getDisplayMetrics().density;
            int[] cardPos = new int[2];
            int[] navPos = new int[2];
            card.getLocationInWindow(cardPos);
            bottomNav.getLocationInWindow(navPos);
            int minGapPx = Math.round(12f * density);
            int cardBottom = cardPos[1] + card.getHeight();
            assertTrue("Anchored bottom toast must sit >= 12dp above bottomNav: cardBottom="
                            + cardBottom + " navTop=" + navPos[1],
                    cardBottom <= navPos[1] - minGapPx + 2);
            assertTrue("Bottom toast must sit in lower half of screen",
                    cardPos[1] > activity.getWindow().getDecorView().getHeight() / 2);

            assertTrue("Single-line pill must meet 48dp touch height target: cardH=" + card.getHeight(),
                    card.getHeight() >= Math.round(48f * density) - 1);
            assertTrue("Short message must render as compact centered pill rather than full width: cardW="
                            + card.getWidth() + " overlayW=" + overlay.getWidth(),
                    card.getWidth() < overlay.getWidth() - Math.round(64f * density));
            float cardCenterX = card.getLeft() + card.getWidth() / 2f;
            float safeCenterX = overlay.getPaddingLeft()
                    + (overlay.getWidth() - overlay.getPaddingLeft() - overlay.getPaddingRight()) / 2f;
            assertTrue("Compact pill must be horizontally centered within safe bounds: cardCenter="
                            + cardCenterX + " safeCenter=" + safeCenterX,
                    Math.abs(cardCenterX - safeCenterX) <= 2f);

            // Outside touches above, below, left, and right of the pill must return false from overlay.
            long now = SystemClock.uptimeMillis();
            MotionEvent aboveDown = MotionEvent.obtain(
                    now, now, MotionEvent.ACTION_DOWN, overlay.getWidth() / 2f, Math.max(1f, card.getTop() / 2f), 0);
            MotionEvent belowDown = MotionEvent.obtain(
                    now, now, MotionEvent.ACTION_DOWN, overlay.getWidth() / 2f,
                    Math.min(overlay.getHeight() - 1f, card.getBottom() + 20f), 0);
            MotionEvent leftDown = MotionEvent.obtain(
                    now, now, MotionEvent.ACTION_DOWN, Math.max(1f, card.getLeft() / 2f),
                    card.getTop() + card.getHeight() / 2f, 0);
            MotionEvent rightDown = MotionEvent.obtain(
                    now, now, MotionEvent.ACTION_DOWN, (card.getRight() + overlay.getWidth()) / 2f,
                    card.getTop() + card.getHeight() / 2f, 0);
            try {
                assertFalse("Overlay must not intercept touches above the toast pill",
                        overlay.dispatchTouchEvent(aboveDown));
                assertFalse("Overlay must not intercept touches below the toast pill (over bottomNav)",
                        overlay.dispatchTouchEvent(belowDown));
                assertFalse("Overlay must not intercept touches to the left of the compact pill",
                        overlay.dispatchTouchEvent(leftDown));
                assertFalse("Overlay must not intercept touches to the right of the compact pill",
                        overlay.dispatchTouchEvent(rightDown));
            } finally {
                aboveDown.recycle();
                belowDown.recycle();
                leftDown.recycle();
                rightDown.recycle();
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
        assertTrue("Touches outside bottom toast must reach underlying controls", outsideClicked.get());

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
    public void allFourTonesRenderSoftTonalContrastLiveRegionAndDismissAccessibilityAction() {
        Set<Integer> liveBgColors = new HashSet<>();
        for (VigilToast.Tone tone : VigilToast.Tone.values()) {
            AtomicReference<VigilToast.DismissReason> dismissedReason = new AtomicReference<>();
            in.runOnMainSync(() -> {
                VigilToast toast = VigilToast.builder(activity)
                        .setMessage("Tone test: " + tone.name())
                        .setTone(tone)
                        .setAction(R.string.gms_guard_reset_alert_action, v -> { })
                        .setCallback(new VigilToast.Callback() {
                            @Override
                            public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                                dismissedReason.set(reason);
                            }
                        })
                        .show();
                assertNotNull(toast);
                assertEquals(tone, toast.getTone());
                MaterialCardView card = (MaterialCardView) toast.getView();
                assertEquals("Soft tonal M3 pill must have zero stroke width", 0, card.getStrokeWidth());
                int bgColor = card.getCardBackgroundColor().getDefaultColor();
                liveBgColors.add(bgColor);

                ImageView icon = card.findViewById(R.id.vigilToastIcon);
                TextView msg = card.findViewById(R.id.vigilToastMessage);
                MaterialButton actionBtn = card.findViewById(R.id.vigilToastAction);
                assertNotNull(icon.getDrawable());
                assertNull("Outlined semantic icon must not have circular badge background", icon.getBackground());
                assertNotNull(ImageViewCompat.getImageTintList(icon));
                int iconTint = ImageViewCompat.getImageTintList(icon).getDefaultColor();
                int msgColor = msg.getCurrentTextColor();
                int actionColor = actionBtn.getCurrentTextColor();

                assertTrue("Message text contrast must meet WCAG AA (>= 4.5) for " + tone,
                        ColorUtils.calculateContrast(msgColor, bgColor) >= 4.5);
                assertTrue("Icon tint contrast must meet WCAG AA (>= 4.5) for " + tone,
                        ColorUtils.calculateContrast(iconTint, bgColor) >= 4.5);
                assertTrue("Action button text contrast must meet WCAG AA (>= 4.5) for " + tone,
                        ColorUtils.calculateContrast(actionColor, bgColor) >= 4.5);

                assertTrue("Toast card must be screen-reader focusable for TalkBack ACTION_DISMISS",
                        ViewCompat.isScreenReaderFocusable(card));
                assertEquals(ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE,
                        ViewCompat.getAccessibilityLiveRegion(card));

                AccessibilityNodeInfoCompat nodeInfo = AccessibilityNodeInfoCompat.obtain();
                try {
                    ViewCompat.onInitializeAccessibilityNodeInfo(card, nodeInfo);
                    assertTrue("Toast card must be dismissable for accessibility", nodeInfo.isDismissable());
                    boolean hasDismissAction = false;
                    boolean hasClickAction = false;
                    for (AccessibilityNodeInfoCompat.AccessibilityActionCompat action : nodeInfo.getActionList()) {
                        if (action.getId() == AccessibilityNodeInfoCompat.ACTION_DISMISS) {
                            hasDismissAction = true;
                        } else if (action.getId() == AccessibilityNodeInfoCompat.ACTION_CLICK) {
                            hasClickAction = true;
                        }
                    }
                    assertTrue("Toast card must expose ACTION_DISMISS", hasDismissAction);
                    assertTrue("Toast card must expose ACTION_CLICK", hasClickAction);
                    if (tone == VigilToast.Tone.WARNING) {
                        assertEquals(activity.getString(R.string.toast_tone_warning),
                                String.valueOf(nodeInfo.getStateDescription()));
                    } else if (tone == VigilToast.Tone.ERROR) {
                        assertEquals(activity.getString(R.string.toast_tone_error),
                                String.valueOf(nodeInfo.getStateDescription()));
                    } else {
                        assertNull(nodeInfo.getStateDescription());
                    }
                } finally {
                    nodeInfo.recycle();
                }

                assertTrue(ViewCompat.performAccessibilityAction(card, AccessibilityNodeInfoCompat.ACTION_DISMISS, null));
                assertEquals(VigilToast.DismissReason.MANUAL, dismissedReason.get());
                assertFalse(toast.isShowing());
            });
        }
        assertEquals("All four tones must produce distinct pill background colors",
                VigilToast.Tone.values().length, liveBgColors.size());

        // Verify both explicit light (UI_MODE_NIGHT_NO) and dark (UI_MODE_NIGHT_YES) palettes deterministically.
        int[] nightModes = {Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES};
        for (int nightMode : nightModes) {
            Configuration config = new Configuration(c.getResources().getConfiguration());
            config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightMode;
            Context modeCtx = new ContextThemeWrapper(c.createConfigurationContext(config), R.style.AppTheme);
            boolean isLight = nightMode == Configuration.UI_MODE_NIGHT_NO;
            Set<Integer> modeBgColors = new HashSet<>();
            for (VigilToast.Tone tone : VigilToast.Tone.values()) {
                VigilToast.TonePalette palette = VigilToast.resolveTonePalette(modeCtx, tone);
                modeBgColors.add(palette.bgColor);
                double lum = ColorUtils.calculateLuminance(palette.bgColor);
                if (isLight) {
                    assertTrue("Light tonal pill must stay light (luminance > 0.5, not inverted black) for "
                            + tone + ", got " + lum, lum > 0.5);
                } else {
                    assertTrue("Dark tonal pill must stay dark (luminance < 0.2) for "
                            + tone + ", got " + lum, lum < 0.2);
                }
                assertTrue("Palette text contrast must be >= 4.5 for " + tone + " nightMode=" + nightMode,
                        ColorUtils.calculateContrast(palette.textColor, palette.bgColor) >= 4.5);
                assertTrue("Palette accent contrast must be >= 4.5 for " + tone + " nightMode=" + nightMode,
                        ColorUtils.calculateContrast(palette.accentColor, palette.bgColor) >= 4.5);
            }
            assertEquals("All four tones must have distinct tonal surfaces in nightMode=" + nightMode,
                    VigilToast.Tone.values().length, modeBgColors.size());
        }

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
        int[] widthModes = {View.MeasureSpec.AT_MOST, View.MeasureSpec.EXACTLY};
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
            VigilToastContentLayout contentLayout = card.findViewById(R.id.vigilToastContent);
            ImageView icon = card.findViewById(R.id.vigilToastIcon);
            TextView msg = card.findViewById(R.id.vigilToastMessage);
            MaterialButton action = card.findViewById(R.id.vigilToastAction);
            icon.setImageResource(R.drawable.ic_toast_warning);
            msg.setText(cfgCtx.getString(R.string.gms_guard_reset_alert_message));
            action.setText(cfgCtx.getString(R.string.gms_guard_reset_alert_action));
            action.setVisibility(View.VISIBLE);

            int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            for (int widthMode : widthModes) {
                int widthSpec = View.MeasureSpec.makeMeasureSpec(maxWidthPx, widthMode);
                card.measure(widthSpec, heightSpec);
                card.layout(0, 0, card.getMeasuredWidth(), card.getMeasuredHeight());

                assertTrue("Card width must fit 320dp container for " + locale, card.getMeasuredWidth() <= maxWidthPx);
                assertTrue("Long warning with action must stack at 320dp+1.3x for " + locale,
                        contentLayout.isStackedForTest());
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
                assertTrue("Children must remain inside content bounds for " + locale,
                        iconRect.left >= 0 && iconRect.right <= contentLayout.getWidth()
                                && msgRect.left >= 0 && msgRect.right <= contentLayout.getWidth()
                                && actionRect.left >= 0 && actionRect.right <= contentLayout.getWidth()
                                && actionRect.bottom <= contentLayout.getHeight());
                boolean isRtl = "ar".equals(locale.getLanguage());
                if (isRtl) {
                    assertTrue("RTL icon must sit to the right of message", iconRect.left >= msgRect.right);
                    assertTrue("RTL stacked action must align to left end edge",
                            actionRect.left < contentLayout.getWidth() / 2);
                } else {
                    assertTrue("LTR icon must sit to the left of message", iconRect.right <= msgRect.left);
                    assertTrue("LTR stacked action must align to right end edge",
                            actionRect.right > contentLayout.getWidth() / 2);
                }
            }

            // Directly exercise VigilToastContentLayout under EXACTLY, UNSPECIFIED, and tight height AT_MOST (72dp).
            int exactContentSpec = View.MeasureSpec.makeMeasureSpec(maxWidthPx, View.MeasureSpec.EXACTLY);
            contentLayout.measure(exactContentSpec, heightSpec);
            assertEquals(maxWidthPx, contentLayout.getMeasuredWidth());
            contentLayout.measure(
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    heightSpec);
            assertTrue(contentLayout.getMeasuredWidth() > 0 && contentLayout.getMeasuredHeight() > 0);
            int[] tightHeightsDp = {72, 40};
            for (int tightDp : tightHeightsDp) {
                int tightHeightPx = Math.round(tightDp * density);
                contentLayout.measure(
                        View.MeasureSpec.makeMeasureSpec(maxWidthPx, View.MeasureSpec.AT_MOST),
                        View.MeasureSpec.makeMeasureSpec(tightHeightPx, View.MeasureSpec.AT_MOST));
                contentLayout.layout(0, 0, contentLayout.getMeasuredWidth(), contentLayout.getMeasuredHeight());
                assertTrue("Tight height (" + tightDp + "dp) must keep stacked action inside bounds for " + locale
                                + ": actionBottom=" + action.getBottom() + " layoutH=" + contentLayout.getHeight(),
                        action.getTop() >= 0 && action.getBottom() <= contentLayout.getHeight());
                assertTrue("Tight height (" + tightDp + "dp) must keep message above action row without overlap for "
                                + locale + ": msgBottom=" + msg.getBottom() + " actionTop=" + action.getTop(),
                        msg.getBottom() <= action.getTop());
                if (tightDp >= 72) {
                    assertTrue("72dp height bound must preserve >= 48dp action height for " + locale,
                            action.getHeight() >= minTouchPx);
                }
            }

            // Also verify longest plain warning message (118-char EN) never ellipsizes at 320dp + 1.3x.
            int atMostSpec = View.MeasureSpec.makeMeasureSpec(maxWidthPx, View.MeasureSpec.AT_MOST);
            action.setVisibility(View.GONE);
            msg.setText(cfgCtx.getString(R.string.shizuku_grant_success_restricted_warning));
            card.measure(atMostSpec, heightSpec);
            card.layout(0, 0, card.getMeasuredWidth(), card.getMeasuredHeight());
            assertTrue(card.getMeasuredWidth() <= maxWidthPx);
            assertNotNull(msg.getLayout());
            for (int i = 0; i < msg.getLayout().getLineCount(); i++) {
                assertEquals("Longest warning must not ellipsize at 320dp+1.3x for " + locale,
                        0, msg.getLayout().getEllipsisCount(i));
            }

            // Verify short copy wraps tightly under AT_MOST instead of expanding to full width.
            msg.setText(cfgCtx.getString(R.string.about_version_copied));
            card.measure(atMostSpec, heightSpec);
            card.layout(0, 0, card.getMeasuredWidth(), card.getMeasuredHeight());
            assertTrue("Short copy under AT_MOST must be narrower than maxWidthPx for " + locale
                            + ": measured=" + card.getMeasuredWidth() + " max=" + maxWidthPx,
                    card.getMeasuredWidth() < maxWidthPx);
        }
    }

    @Test
    public void swipeDownAndHorizontalSwipeDismissWhileSwipeUpIsIgnoredAndZeroScaleSettlesImmediately() {
        // 1) Upward swipe starting on action button cancels press without clicking or moving pill;
        //    upward swipe on body is also ignored; downward swipe dismisses with DismissReason.SWIPE.
        AtomicBoolean actionClicked = new AtomicBoolean(false);
        AtomicReference<VigilToast.DismissReason> verticalReason = new AtomicReference<>();
        AtomicReference<VigilToast> verticalToastRef = new AtomicReference<>();
        in.runOnMainSync(() -> {
            VigilToast toast = VigilToast.builder(activity)
                    .setMessage("Swipe down to dismiss")
                    .setTone(VigilToast.Tone.INFO)
                    .setAction(R.string.gms_guard_reset_alert_action, v -> actionClicked.set(true))
                    .setBottomAnchor(activity.ui(R.id.bottomNav))
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            verticalReason.set(reason);
                        }
                    })
                    .show();
            assertNotNull(toast);
            assertEquals(1f, toast.getView().getAlpha(), 0.001f);
            assertEquals(0f, toast.getView().getTranslationY(), 0.001f);
            verticalToastRef.set(toast);
        });
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            View overlay = activity.ui(R.id.vigilToastOverlay);
            View card = activity.ui(R.id.vigilToastCard);
            View actionBtn = card.findViewById(R.id.vigilToastAction);
            int[] overlayLoc = new int[2];
            int[] actionLoc = new int[2];
            overlay.getLocationInWindow(overlayLoc);
            actionBtn.getLocationInWindow(actionLoc);
            float ax = (actionLoc[0] - overlayLoc[0]) + actionBtn.getWidth() / 2f;
            float ayStart = (actionLoc[1] - overlayLoc[1]) + actionBtn.getHeight() - 4f;
            float ayEnd = (actionLoc[1] - overlayLoc[1]) + 4f;
            dispatchDrag(overlay, ax, ayStart, ax, ayEnd);
        });
        // Drain posted View.PerformClick runnables on main Looper before asserting action button was cancelled.
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            View overlay = activity.ui(R.id.vigilToastOverlay);
            View card = activity.ui(R.id.vigilToastCard);
            assertFalse("Short upward swipe inside action button must cancel click", actionClicked.get());
            assertNull("Upward swipe on action button must not dismiss bottom pill", verticalReason.get());
            assertTrue("Toast must stay showing after upward swipe on action button",
                    verticalToastRef.get().isShowing());
            assertEquals("Upward swipe on action button must keep pill stationary",
                    0f, card.getTranslationY(), 0.001f);

            float cx = card.getLeft() + card.getWidth() / 2f;
            float cy = card.getTop() + card.getHeight() / 2f;
            dispatchDrag(overlay, cx, cy, cx, cy - Math.max(120f, card.getHeight() + 40f));
            assertNull("Upward swipe must not dismiss bottom-anchored pill", verticalReason.get());
            assertTrue("Toast must remain showing after upward swipe", verticalToastRef.get().isShowing());
            assertEquals("Upward swipe must not displace bottom pill", 0f, card.getTranslationY(), 0.001f);

            dispatchDrag(overlay, cx, cy, cx, cy + Math.max(120f, card.getHeight()));
            assertEquals(VigilToast.DismissReason.SWIPE, verticalReason.get());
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

        // 3) Multi-touch pointer handoff (both on idle axis and right after intercepting AXIS_DOWN over action button
        //    during non-zero enter translationY) must not inherit animation offset or falsely swipe-dismiss.
        AtomicReference<VigilToast.DismissReason> multiTouchReason = new AtomicReference<>();
        in.runOnMainSync(() -> {
            VigilToast toast = VigilToast.builder(activity)
                    .setMessage("Multi-touch safety")
                    .setTone(VigilToast.Tone.INFO)
                    .setAction(R.string.gms_guard_reset_alert_action, v -> { })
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
            View actionBtn = card.findViewById(R.id.vigilToastAction);
            // Simulate mid-enter positive translationY (exceeding dismiss threshold) before any drag offset occurs.
            float enterOffset = Math.max(80f, card.getHeight() * 0.5f);
            card.setTranslationY(enterOffset);
            int[] overlayLoc = new int[2];
            int[] actionLoc = new int[2];
            overlay.getLocationInWindow(overlayLoc);
            actionBtn.getLocationInWindow(actionLoc);
            float actionX = (actionLoc[0] - overlayLoc[0]) + actionBtn.getWidth() / 2f;
            float actionY = (actionLoc[1] - overlayLoc[1]) + actionBtn.getHeight() / 2f;
            float leftX = card.getLeft() + 24f;
            float slopStep = android.view.ViewConfiguration.get(activity).getScaledTouchSlop() + 2f;
            long t = SystemClock.uptimeMillis();

            MotionEvent.PointerProperties p0 = new MotionEvent.PointerProperties();
            p0.id = 0; p0.toolType = MotionEvent.TOOL_TYPE_FINGER;
            MotionEvent.PointerProperties p1 = new MotionEvent.PointerProperties();
            p1.id = 1; p1.toolType = MotionEvent.TOOL_TYPE_FINGER;
            MotionEvent.PointerCoords c0Down = new MotionEvent.PointerCoords();
            c0Down.x = actionX; c0Down.y = actionY; c0Down.pressure = 1f; c0Down.size = 1f;
            MotionEvent.PointerCoords c0Intercept = new MotionEvent.PointerCoords();
            c0Intercept.x = actionX; c0Intercept.y = actionY + slopStep; c0Intercept.pressure = 1f; c0Intercept.size = 1f;
            MotionEvent.PointerCoords c1 = new MotionEvent.PointerCoords();
            c1.x = leftX; c1.y = actionY; c1.pressure = 1f; c1.size = 1f;
            MotionEvent.PointerCoords c1Slight = new MotionEvent.PointerCoords();
            c1Slight.x = leftX; c1Slight.y = actionY + 2f; c1Slight.pressure = 1f; c1Slight.size = 1f;

            // Press on action button -> add second finger -> move primary slightly down to intercept AXIS_DOWN
            // -> lift primary before any onTouchEvent MOVE writes dragOffsetY -> release secondary with tiny move.
            MotionEvent down0 = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN,
                    1, new MotionEvent.PointerProperties[]{p0}, new MotionEvent.PointerCoords[]{c0Down},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            MotionEvent down1 = MotionEvent.obtain(t, t + 10L,
                    MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    2, new MotionEvent.PointerProperties[]{p0, p1}, new MotionEvent.PointerCoords[]{c0Down, c1},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            MotionEvent moveIntercept = MotionEvent.obtain(t, t + 20L, MotionEvent.ACTION_MOVE,
                    2, new MotionEvent.PointerProperties[]{p0, p1}, new MotionEvent.PointerCoords[]{c0Intercept, c1},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            MotionEvent up0 = MotionEvent.obtain(t, t + 30L,
                    MotionEvent.ACTION_POINTER_UP | (0 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    2, new MotionEvent.PointerProperties[]{p0, p1}, new MotionEvent.PointerCoords[]{c0Intercept, c1},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            MotionEvent move1 = MotionEvent.obtain(t, t + 40L, MotionEvent.ACTION_MOVE,
                    1, new MotionEvent.PointerProperties[]{p1}, new MotionEvent.PointerCoords[]{c1Slight},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            MotionEvent up1 = MotionEvent.obtain(t, t + 50L, MotionEvent.ACTION_UP,
                    1, new MotionEvent.PointerProperties[]{p1}, new MotionEvent.PointerCoords[]{c1Slight},
                    0, 0, 1f, 1f, 0, 0, 0, 0);
            try {
                overlay.dispatchTouchEvent(down0);
                overlay.dispatchTouchEvent(down1);
                overlay.dispatchTouchEvent(moveIntercept);
                overlay.dispatchTouchEvent(up0);
                overlay.dispatchTouchEvent(move1);
                overlay.dispatchTouchEvent(up1);
            } finally {
                down0.recycle(); down1.recycle(); moveIntercept.recycle(); up0.recycle(); move1.recycle(); up1.recycle();
            }
            assertNull("Pointer handoff right after AXIS_DOWN intercept during enter animation must not swipe-dismiss",
                    multiTouchReason.get());
            VigilToast active = VigilToast.activeFor(activity);
            assertNotNull(active);
            assertTrue(active.isShowing());
            active.dismissImmediate();
        });

        // 4) Closing host dialog mid-swipe exit animation must preserve SWIPE reason (not overwrite with DETACHED).
        VigilToast.animationsEnabledOverrideForTest = true;
        AtomicReference<VigilToast.DismissReason> midExitReason = new AtomicReference<>();
        AtomicReference<BottomSheetDialog> animSheetRef = new AtomicReference<>();
        AtomicReference<VigilToast> midExitToastRef = new AtomicReference<>();
        in.runOnMainSync(() -> {
            BottomSheetDialog sheet = new BottomSheetDialog(activity);
            sheet.setContentView(R.layout.bottom_sheet_app_details);
            sheet.show();
            animSheetRef.set(sheet);
            VigilToast toast = VigilToast.builder(sheet, activity)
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
            midExitToastRef.set(toast);
        });
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            BottomSheetDialog sheet = animSheetRef.get();
            View overlay = sheet.getWindow().getDecorView().findViewById(R.id.vigilToastOverlay);
            View card = sheet.getWindow().getDecorView().findViewById(R.id.vigilToastCard);
            float cx = card.getLeft() + card.getWidth() / 2f;
            float cy = card.getTop() + card.getHeight() / 2f;
            dispatchDrag(overlay, cx, cy, cx + card.getWidth() * 0.6f, cy);
            assertTrue("Toast must be mid-exit animation before dialog dismiss",
                    midExitToastRef.get().isDismissingForTest());
            // Immediately close dialog while swipe exit animation is still active.
            sheet.dismiss();
        });
        in.waitForIdleSync();
        assertEquals(VigilToast.DismissReason.SWIPE, midExitReason.get());

        // 5) Touch hold during enter animation pauses timeout beyond enter + 500ms duration, invokes onShown once,
        //    and resuming on long-hold release eventually fires TIMEOUT (deterministic even when animator scale is 0).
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
            // Measure/layout overlay synchronously before the first animation frame completes so ACTION_DOWN
            // deterministically lands while enter animation is still pending (even under disable-animations=true).
            ViewGroup content = activity.findViewById(android.R.id.content);
            View overlay = activity.findViewById(R.id.vigilToastOverlay);
            overlay.measure(
                    View.MeasureSpec.makeMeasureSpec(content.getWidth(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(content.getHeight(), View.MeasureSpec.AT_MOST));
            overlay.layout(0, content.getHeight() - overlay.getMeasuredHeight(),
                    overlay.getMeasuredWidth(), content.getHeight());
            assertEquals("Enter animation must still be in progress before ACTION_DOWN", 0, shownCount[0]);
            View card = activity.findViewById(R.id.vigilToastCard);
            float cx = card.getLeft() + card.getTranslationX() + card.getWidth() / 2f;
            float cy = card.getTop() + card.getTranslationY() + card.getHeight() / 2f;
            long downTime = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cx, cy, 0);
            try {
                assertTrue("Touch down on toast card must be accepted", overlay.dispatchTouchEvent(down));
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

        // Re-entrant animated dismiss() on the newly attached toast from inside previous.onDismissed(REPLACED)
        // must complete exit animation cleanly (MANUAL callback once, zero stuck overlays).
        List<VigilToast.DismissReason> reentrantDismissReasons = new ArrayList<>();
        AtomicReference<VigilToast> reentrantDismissedRef = new AtomicReference<>();
        VigilToast.animationsEnabledOverrideForTest = true;
        in.runOnMainSync(() -> {
            VigilToast prev = VigilToast.builder(activity)
                    .setMessage("Previous before animated reentrant dismiss")
                    .setTone(VigilToast.Tone.INFO)
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            if (reason == VigilToast.DismissReason.REPLACED) {
                                VigilToast incoming = VigilToast.activeFor(activity);
                                if (incoming != null) incoming.dismiss();
                            }
                        }
                    })
                    .show();
            assertNotNull(prev);
            VigilToast incoming = VigilToast.builder(activity)
                    .setMessage("Dismissed reentrantly during replace")
                    .setTone(VigilToast.Tone.WARNING)
                    .setCallback(new VigilToast.Callback() {
                        @Override
                        public void onDismissed(VigilToast t, VigilToast.DismissReason reason) {
                            reentrantDismissReasons.add(reason);
                        }
                    })
                    .show();
            assertNotNull(incoming);
            assertTrue("Incoming toast dismissed in REPLACED callback must remain dismissing, not restart enter",
                    incoming.isDismissingForTest() || !incoming.isShowing());
            reentrantDismissedRef.set(incoming);
        });
        long reentrantDeadline = SystemClock.elapsedRealtime() + 2_000L;
        while (SystemClock.elapsedRealtime() < reentrantDeadline) {
            if (!reentrantDismissedRef.get().isShowing()) break;
            SystemClock.sleep(25L);
        }
        in.waitForIdleSync();
        in.runOnMainSync(() -> {
            assertFalse("Re-entrantly dismissed toast must not get stuck on screen",
                    reentrantDismissedRef.get().isShowing());
            assertEquals(1, reentrantDismissReasons.size());
            assertEquals(VigilToast.DismissReason.MANUAL, reentrantDismissReasons.get(0));
            assertNull(VigilToast.activeFor(activity));
            assertEquals(0, countOverlays(activity.findViewById(android.R.id.content)));
        });
        VigilToast.animationsEnabledOverrideForTest = false;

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
                    .setBottomAnchor(activity.ui(R.id.bottomNav))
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
        assertFalse("Activity teardown must dismiss active bottom toast", thirdRef.get().isShowing());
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
