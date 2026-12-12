package com.vigil.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.widget.ImageViewCompat;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Unified Material 3 top-floating notification capsule for all in-app transient feedback.
 * Supports Activities (anchored below top bar) and Dialogs/BottomSheetDialogs, edge-to-edge
 * system-bar and cutout insets, pass-through outside touches, tap/swipe dismiss, multi-touch
 * safety, reduced-motion, and AccessibilityManager timeouts.
 */
public final class VigilToast {
    public static final int DURATION_SHORT_MS = 2_500;
    public static final int DURATION_DEFAULT_MS = 3_500;
    public static final int DURATION_LONG_MS = 8_000;

    private static final int LONG_MESSAGE_CHAR_THRESHOLD = 80;
    private static final int MAX_CARD_WIDTH_DP = 520;
    private static final long ENTER_DURATION_MS = 220L;
    private static final long REPLACE_ENTER_DURATION_MS = 150L;
    private static final long EXIT_DURATION_MS = 160L;
    private static final long SETTLE_DURATION_MS = 150L;
    private static final long MIN_RESUME_TIMEOUT_MS = 1_000L;
    private static final Interpolator EMPHASIZED_DECELERATE = new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    private static final Interpolator EMPHASIZED_ACCELERATE = new PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f);

    static volatile Boolean animationsEnabledOverrideForTest;
    static volatile Integer durationOverrideMsForTest;
    static volatile Integer recommendedTimeoutOverrideMsForTest;
    static volatile Boolean touchExplorationOverrideForTest;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final WeakHashMap<ViewGroup, VigilToast> ACTIVE_BY_HOST = new WeakHashMap<>();
    private static final Set<ViewGroup> DETACHING_HOSTS = Collections.newSetFromMap(new WeakHashMap<>());

    public enum Tone {
        INFO,
        SUCCESS,
        WARNING,
        ERROR
    }

    public enum DismissReason {
        TIMEOUT,
        SWIPE,
        ACTION,
        REPLACED,
        MANUAL,
        DETACHED
    }

    public interface Callback {
        default void onShown(VigilToast toast) {}
        default void onDismissed(VigilToast toast, DismissReason reason) {}
    }

    public static VigilToast show(Activity activity, @StringRes int messageRes, Tone tone) {
        if (activity == null) return null;
        return builder(activity).setMessage(messageRes).setTone(tone).show();
    }

    public static VigilToast show(Activity activity, CharSequence message, Tone tone) {
        if (activity == null) return null;
        return builder(activity).setMessage(message).setTone(tone).show();
    }

    public static VigilToast show(
            Dialog dialog, Activity fallbackActivity, @StringRes int messageRes, Tone tone) {
        Context ctx = fallbackActivity != null ? fallbackActivity : (dialog != null ? dialog.getContext() : null);
        if (ctx == null) return null;
        return builder(dialog, fallbackActivity).setMessage(ctx.getString(messageRes)).setTone(tone).show();
    }

    public static VigilToast show(
            Dialog dialog, Activity fallbackActivity, CharSequence message, Tone tone) {
        return builder(dialog, fallbackActivity).setMessage(message).setTone(tone).show();
    }

    public static Builder builder(Activity activity) {
        return new Builder(null, activity);
    }

    public static Builder builder(Dialog dialog, Activity fallbackActivity) {
        return new Builder(dialog, fallbackActivity);
    }

    public static VigilToast activeFor(Activity activity) {
        ViewGroup host = resolveActivityHostForCleanup(activity);
        if (host == null) return null;
        VigilToast active = ACTIVE_BY_HOST.get(host);
        return (active != null && active.isShowing()) ? active : null;
    }

    public static VigilToast activeFor(Dialog dialog) {
        ViewGroup host = resolveDialogHostForCleanup(dialog);
        if (host == null) return null;
        VigilToast active = ACTIVE_BY_HOST.get(host);
        return (active != null && active.isShowing()) ? active : null;
    }

    public static void dismissFor(Activity activity) {
        ViewGroup host = resolveActivityHostForCleanup(activity);
        if (host == null) return;
        VigilToast active = ACTIVE_BY_HOST.get(host);
        if (active != null) active.dismissImmediate(DismissReason.DETACHED);
    }

    public static void dismissFor(Dialog dialog) {
        ViewGroup host = resolveDialogHostForCleanup(dialog);
        if (host == null) return;
        VigilToast active = ACTIVE_BY_HOST.get(host);
        if (active != null) active.dismissImmediate(DismissReason.DETACHED);
    }

    static boolean areAnimationsEnabled() {
        Boolean override = animationsEnabledOverrideForTest;
        return override != null ? override : ValueAnimator.areAnimatorsEnabled();
    }

    static boolean isTouchExplorationEnabled(Context context) {
        Boolean override = touchExplorationOverrideForTest;
        if (override != null) return override;
        try {
            AccessibilityManager am = context.getSystemService(AccessibilityManager.class);
            return am != null && am.isTouchExplorationEnabled();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static int computeEffectiveDurationMs(Context context, int requestedMs, boolean hasAction) {
        int base = Math.max(1, requestedMs);
        Integer testOverride = recommendedTimeoutOverrideMsForTest;
        if (testOverride != null) {
            return Math.max(base, testOverride);
        }
        try {
            AccessibilityManager am = context.getSystemService(AccessibilityManager.class);
            if (am != null) {
                int flags = AccessibilityManager.FLAG_CONTENT_TEXT
                        | (hasAction ? AccessibilityManager.FLAG_CONTENT_CONTROLS : 0);
                int recommended = am.getRecommendedTimeoutMillis(base, flags);
                if (recommended > base) {
                    return recommended;
                }
            }
        } catch (RuntimeException ignored) { }
        return base;
    }

    private static ViewGroup resolveActivityHostForShow(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        ViewGroup host = resolveActivityHostForCleanup(activity);
        if (host == null || DETACHING_HOSTS.contains(host)) return null;
        return host;
    }

    private static ViewGroup resolveActivityHostForCleanup(Activity activity) {
        if (activity == null) return null;
        Window window = activity.getWindow();
        if (window == null) return null;
        View content = activity.findViewById(android.R.id.content);
        if (content instanceof FrameLayout) {
            return (ViewGroup) content;
        }
        View decor = window.getDecorView();
        return decor instanceof ViewGroup ? (ViewGroup) decor : null;
    }

    private static boolean isFullScreenDialogHost(Dialog dialog) {
        if (dialog instanceof BottomSheetDialog) return true;
        Window window = dialog.getWindow();
        if (window == null) return false;
        WindowManager.LayoutParams attrs = window.getAttributes();
        return attrs != null
                && attrs.width == ViewGroup.LayoutParams.MATCH_PARENT
                && attrs.height == ViewGroup.LayoutParams.MATCH_PARENT;
    }

    private static ViewGroup resolveDialogHostForShow(Dialog dialog) {
        if (dialog == null || !dialog.isShowing() || !isFullScreenDialogHost(dialog)) return null;
        ViewGroup host = resolveDialogHostForCleanup(dialog);
        if (host == null || DETACHING_HOSTS.contains(host)) return null;
        return host;
    }

    private static ViewGroup resolveDialogHostForCleanup(Dialog dialog) {
        if (dialog == null) return null;
        Window window = dialog.getWindow();
        if (window == null) return null;
        View content = window.findViewById(android.R.id.content);
        if (content instanceof FrameLayout) {
            return (ViewGroup) content;
        }
        View decor = window.getDecorView();
        return decor instanceof ViewGroup ? (ViewGroup) decor : null;
    }

    public static final class Builder {
        private final Dialog dialog;
        private final Activity fallbackActivity;
        private CharSequence message;
        private int messageRes;
        private Tone tone = Tone.INFO;
        private int durationMs = DURATION_DEFAULT_MS;
        private boolean durationExplicit;
        private boolean exactDurationExplicit;
        private long exactRemainingMs;
        private boolean exactNoAutoTimeout;
        private CharSequence actionLabel;
        private int actionLabelRes;
        private View.OnClickListener actionListener;
        private Callback callback;
        private View topAnchor;
        private boolean animateEnter = true;

        private Builder(Dialog dialog, Activity fallbackActivity) {
            this.dialog = dialog;
            this.fallbackActivity = fallbackActivity;
        }

        public Builder setMessage(@StringRes int resId) {
            this.messageRes = resId;
            this.message = null;
            return this;
        }

        public Builder setMessage(CharSequence text) {
            this.message = text;
            this.messageRes = 0;
            return this;
        }

        public Builder setTone(Tone tone) {
            this.tone = tone != null ? tone : Tone.INFO;
            return this;
        }

        public Builder setDurationMs(int durationMs) {
            this.durationMs = Math.max(500, durationMs);
            this.durationExplicit = true;
            this.exactDurationExplicit = false;
            return this;
        }

        Builder setExactDurationForMigration(long remainingMs, boolean noAutoTimeout) {
            this.exactDurationExplicit = true;
            this.exactNoAutoTimeout = noAutoTimeout;
            this.exactRemainingMs = noAutoTimeout
                    ? Long.MAX_VALUE
                    : Math.max(500L, Math.min(Integer.MAX_VALUE - 1L, remainingMs));
            return this;
        }

        public Builder setAction(@StringRes int labelRes, View.OnClickListener listener) {
            this.actionLabelRes = labelRes;
            this.actionLabel = null;
            this.actionListener = listener;
            return this;
        }

        public Builder setAction(CharSequence label, View.OnClickListener listener) {
            this.actionLabel = label;
            this.actionLabelRes = 0;
            this.actionListener = listener;
            return this;
        }

        public Builder setCallback(Callback callback) {
            this.callback = callback;
            return this;
        }

        public Builder setTopAnchor(View topAnchor) {
            this.topAnchor = topAnchor;
            return this;
        }

        public Builder setAnimateEnter(boolean animateEnter) {
            this.animateEnter = animateEnter;
            return this;
        }

        public VigilToast show() {
            ViewGroup host = resolveDialogHostForShow(dialog);
            boolean hostedInDialog = host != null;
            if (host == null) {
                host = resolveActivityHostForShow(fallbackActivity);
            }
            if (host == null) return null;

            Context themedContext = fallbackActivity != null ? fallbackActivity : host.getContext();
            CharSequence resolvedMessage = message != null
                    ? message
                    : (messageRes != 0 ? themedContext.getString(messageRes) : null);
            if (TextUtils.isEmpty(resolvedMessage)) return null;

            CharSequence resolvedAction = actionLabel != null
                    ? actionLabel
                    : (actionLabelRes != 0 ? themedContext.getString(actionLabelRes) : null);
            boolean hasAction = !TextUtils.isEmpty(resolvedAction);

            int requestedDuration;
            int effectiveDuration;
            if (exactDurationExplicit) {
                requestedDuration = durationExplicit ? durationMs
                        : (exactNoAutoTimeout ? DURATION_LONG_MS : (int) exactRemainingMs);
                effectiveDuration = exactNoAutoTimeout ? Integer.MAX_VALUE : (int) exactRemainingMs;
            } else {
                boolean needsLongDuration = hasAction
                        || tone == Tone.WARNING
                        || tone == Tone.ERROR
                        || weightedCharLength(resolvedMessage) >= LONG_MESSAGE_CHAR_THRESHOLD;
                requestedDuration = durationExplicit
                        ? durationMs
                        : (durationOverrideMsForTest != null
                                ? Math.max(100, durationOverrideMsForTest)
                                : (needsLongDuration ? DURATION_LONG_MS : DURATION_DEFAULT_MS));
                effectiveDuration = computeEffectiveDurationMs(themedContext, requestedDuration, hasAction);
            }

            boolean effectiveAnimateEnter = animateEnter && !isTouchExplorationEnabled(themedContext);
            View effectiveTopAnchor = hostedInDialog ? null : topAnchor;

            VigilToast toast = new VigilToast(
                    themedContext,
                    host,
                    hostedInDialog,
                    effectiveTopAnchor,
                    resolvedMessage,
                    tone,
                    requestedDuration,
                    effectiveDuration,
                    resolvedAction,
                    actionListener,
                    callback,
                    effectiveAnimateEnter);
            toast.attachAndShow();
            return toast;
        }
    }

    private final Context themedContext;
    private final ViewGroup hostContainer;
    private final boolean hostedInDialog;
    private final View topAnchor;
    private final Tone tone;
    private final int requestedDurationMs;
    private final int effectiveDurationMs;
    private final boolean noAutoTimeout;
    private final Callback callback;
    private final boolean animateEnter;
    private final ToastHostLayout overlay;
    private final MaterialCardView card;

    private boolean shownNotified;
    private boolean touchPaused;
    private boolean dismissing;
    private boolean dismissed;
    private DismissReason pendingDismissReason;
    private long remainingTimeoutMs;
    private long timeoutDeadlineElapsed;
    private final Runnable timeoutRunnable = () -> dismissWithAnimation(DismissReason.TIMEOUT, 0f, -dp(24));

    private VigilToast(
            Context themedContext,
            ViewGroup hostContainer,
            boolean hostedInDialog,
            View topAnchor,
            CharSequence message,
            Tone tone,
            int requestedDurationMs,
            int effectiveDurationMs,
            CharSequence actionLabel,
            View.OnClickListener actionListener,
            Callback callback,
            boolean animateEnter) {
        this.themedContext = themedContext;
        this.hostContainer = hostContainer;
        this.hostedInDialog = hostedInDialog;
        this.topAnchor = topAnchor;
        this.tone = tone;
        this.requestedDurationMs = requestedDurationMs;
        this.effectiveDurationMs = effectiveDurationMs;
        this.noAutoTimeout = effectiveDurationMs == Integer.MAX_VALUE;
        this.remainingTimeoutMs = noAutoTimeout ? Long.MAX_VALUE : effectiveDurationMs;
        this.callback = callback;
        this.animateEnter = animateEnter;

        this.overlay = new ToastHostLayout(themedContext, this);
        this.overlay.setId(R.id.vigilToastOverlay);
        this.card = (MaterialCardView) LayoutInflater.from(themedContext)
                .inflate(R.layout.view_vigil_toast, overlay, false);
        bindCard(message, actionLabel, actionListener);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        overlay.addView(card, cardLp);
    }

    private void bindCard(
            CharSequence message,
            CharSequence actionLabel,
            View.OnClickListener actionListener) {
        boolean dark = ThemeHelper.isDark(themedContext);
        int bgColor = MaterialColors.getColor(
                themedContext,
                dark ? com.google.android.material.R.attr.colorSurfaceContainerHighest
                        : com.google.android.material.R.attr.colorSurfaceContainerLowest,
                dark ? 0xFF2E3138 : Color.WHITE);
        int outlineVariant = MaterialColors.getColor(
                themedContext,
                com.google.android.material.R.attr.colorOutlineVariant,
                dark ? 0xFF44474E : 0xFFC4C6D0);

        int iconRes;
        int badgeBgColor;
        int badgeFgColor;
        int toneAccentColor;
        float strokeBlendRatio = 0.28f;
        switch (tone) {
            case SUCCESS:
                iconRes = R.drawable.ic_check;
                badgeBgColor = MaterialColors.harmonizeWithPrimary(
                        themedContext, ContextCompat.getColor(themedContext, R.color.md_status_ok_container));
                badgeFgColor = MaterialColors.harmonizeWithPrimary(
                        themedContext, ContextCompat.getColor(themedContext, R.color.md_on_status_ok_container));
                toneAccentColor = MaterialColors.harmonizeWithPrimary(
                        themedContext, ContextCompat.getColor(themedContext, R.color.md_status_ok));
                break;
            case WARNING:
                iconRes = R.drawable.ic_toast_warning;
                badgeBgColor = MaterialColors.harmonizeWithPrimary(
                        themedContext, ContextCompat.getColor(themedContext, R.color.md_status_warning_container));
                badgeFgColor = MaterialColors.harmonizeWithPrimary(
                        themedContext, ContextCompat.getColor(themedContext, R.color.md_on_status_warning_container));
                toneAccentColor = MaterialColors.harmonizeWithPrimary(
                        themedContext, ContextCompat.getColor(themedContext, R.color.md_status_warning));
                strokeBlendRatio = 0.40f;
                break;
            case ERROR:
                iconRes = R.drawable.ic_toast_error;
                badgeBgColor = MaterialColors.getColor(
                        themedContext, com.google.android.material.R.attr.colorErrorContainer, 0xFFFFDAD6);
                badgeFgColor = MaterialColors.getColor(
                        themedContext, com.google.android.material.R.attr.colorOnErrorContainer, 0xFF410002);
                toneAccentColor = MaterialColors.getColor(
                        themedContext, androidx.appcompat.R.attr.colorError, 0xFFBA1A1A);
                strokeBlendRatio = 0.40f;
                break;
            case INFO:
            default:
                iconRes = R.drawable.ic_toast_info;
                badgeBgColor = MaterialColors.getColor(
                        themedContext, com.google.android.material.R.attr.colorPrimaryContainer, 0xFFD3E3FD);
                badgeFgColor = MaterialColors.getColor(
                        themedContext, com.google.android.material.R.attr.colorOnPrimaryContainer, 0xFF041E49);
                toneAccentColor = MaterialColors.getColor(
                        themedContext, androidx.appcompat.R.attr.colorPrimary, 0xFF0B57D0);
                break;
        }

        int blendedStroke = MaterialColors.layer(outlineVariant, toneAccentColor, strokeBlendRatio);
        card.setCardBackgroundColor(bgColor);
        card.setStrokeColor(blendedStroke);

        ImageView iconView = card.findViewById(R.id.vigilToastIcon);
        iconView.setImageResource(iconRes);
        iconView.setBackgroundTintList(ColorStateList.valueOf(badgeBgColor));
        ImageViewCompat.setImageTintList(iconView, ColorStateList.valueOf(badgeFgColor));

        TextView msgView = card.findViewById(R.id.vigilToastMessage);
        msgView.setText(message);

        MaterialButton actionBtn = card.findViewById(R.id.vigilToastAction);
        if (!TextUtils.isEmpty(actionLabel)) {
            actionBtn.setText(actionLabel);
            actionBtn.setVisibility(View.VISIBLE);
            actionBtn.setOnClickListener(v -> {
                if (dismissed || dismissing) return;
                dismissImmediate(DismissReason.ACTION);
                if (actionListener != null) {
                    actionListener.onClick(v);
                }
            });
        } else {
            actionBtn.setVisibility(View.GONE);
            actionBtn.setOnClickListener(null);
        }

        ViewCompat.setScreenReaderFocusable(card, true);
        ViewCompat.setAccessibilityLiveRegion(card, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE);
        final String dismissLabel = themedContext.getString(R.string.about_close_action);
        ViewCompat.setAccessibilityDelegate(card, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setDismissable(true);
                info.addAction(AccessibilityNodeInfoCompat.ACTION_DISMISS);
                info.addAction(new AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                        AccessibilityNodeInfoCompat.ACTION_CLICK, dismissLabel));
            }

            @Override
            public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == AccessibilityNodeInfoCompat.ACTION_DISMISS
                        || action == AccessibilityNodeInfoCompat.ACTION_CLICK) {
                    dismiss();
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
    }

    private void attachAndShow() {
        VigilToast previous = ACTIVE_BY_HOST.get(hostContainer);
        boolean replacing = previous != null && !previous.dismissed;
        if (previous != null) {
            previous.detachWithoutCallback();
        }

        ACTIVE_BY_HOST.put(hostContainer, this);
        ViewGroup.LayoutParams hostLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        hostContainer.addView(overlay, hostLp);
        overlay.bringToFront();
        overlay.applyCurrentInsets(null);
        ViewCompat.requestApplyInsets(overlay);

        if (previous != null) {
            previous.fireDismissCallback(DismissReason.REPLACED);
        }
        // Re-entrancy guard: if previous's onDismissed callback already replaced or dismissed this toast, stop here.
        if (dismissed || ACTIVE_BY_HOST.get(hostContainer) != this) {
            return;
        }

        if (!animateEnter || !areAnimationsEnabled()) {
            card.setAlpha(1f);
            card.setTranslationX(0f);
            card.setTranslationY(0f);
            notifyShownAndStartTimeout();
            return;
        }

        card.setAlpha(replacing ? 0.4f : 0f);
        card.setTranslationX(0f);
        card.setTranslationY(replacing ? -dp(10) : -dp(24));
        card.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(replacing ? REPLACE_ENTER_DURATION_MS : ENTER_DURATION_MS)
                .setInterpolator(EMPHASIZED_DECELERATE)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        card.animate().setListener(null);
                        if (!dismissed && !dismissing) {
                            notifyShownAndStartTimeout();
                        }
                    }
                })
                .start();
    }

    private void ensureShownNotified() {
        if (dismissed || dismissing || shownNotified) return;
        shownNotified = true;
        if (callback != null) {
            callback.onShown(this);
        }
    }

    private void notifyShownAndStartTimeout() {
        if (dismissed || dismissing) return;
        ensureShownNotified();
        if (!touchPaused) {
            startTimeout();
        }
    }

    private void startTimeout() {
        MAIN.removeCallbacks(timeoutRunnable);
        if (dismissed || dismissing || touchPaused || noAutoTimeout) {
            timeoutDeadlineElapsed = 0L;
            return;
        }
        long delay = Math.max(1L, remainingTimeoutMs);
        timeoutDeadlineElapsed = SystemClock.elapsedRealtime() + delay;
        MAIN.postDelayed(timeoutRunnable, delay);
    }

    void onTouchHoldStart() {
        touchPaused = true;
        MAIN.removeCallbacks(timeoutRunnable);
        if (!noAutoTimeout && timeoutDeadlineElapsed > 0L) {
            remainingTimeoutMs = Math.max(MIN_RESUME_TIMEOUT_MS, timeoutDeadlineElapsed - SystemClock.elapsedRealtime());
            timeoutDeadlineElapsed = 0L;
        }
    }

    void onTouchHoldEnd() {
        if (!touchPaused) return;
        touchPaused = false;
        if (dismissed || dismissing) return;
        notifyShownAndStartTimeout();
    }

    public boolean isShowing() {
        return !dismissed && overlay.getParent() == hostContainer;
    }

    public boolean isHostedInDialog() {
        return hostedInDialog;
    }

    public boolean isNoAutoTimeout() {
        return noAutoTimeout;
    }

    public Tone getTone() {
        return tone;
    }

    public int getDurationMs() {
        return requestedDurationMs;
    }

    public int getEffectiveDurationMs() {
        return effectiveDurationMs;
    }

    public long getRemainingDurationMs() {
        if (noAutoTimeout) return Long.MAX_VALUE;
        if (timeoutDeadlineElapsed > 0L) {
            return Math.max(0L, timeoutDeadlineElapsed - SystemClock.elapsedRealtime());
        }
        return Math.max(0L, remainingTimeoutMs);
    }

    public View getView() {
        return card;
    }

    public void dismiss() {
        dismissWithAnimation(DismissReason.MANUAL, 0f, -dp(24));
    }

    public void dismissImmediate() {
        dismissImmediate(DismissReason.MANUAL);
    }

    void dismissWithAnimation(DismissReason reason, float targetTx, float targetTy) {
        if (dismissed || dismissing) return;
        freezeRemainingTimeout();
        MAIN.removeCallbacks(timeoutRunnable);
        if (!areAnimationsEnabled()) {
            dismissImmediate(reason);
            return;
        }
        dismissing = true;
        pendingDismissReason = reason;
        card.animate().setListener(null);
        card.animate().cancel();
        card.animate()
                .alpha(0f)
                .translationX(targetTx)
                .translationY(targetTy)
                .setDuration(EXIT_DURATION_MS)
                .setInterpolator(EMPHASIZED_ACCELERATE)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        card.animate().setListener(null);
                        finishDismiss(reason, false);
                    }
                })
                .start();
    }

    void dismissImmediate(DismissReason reason) {
        if (dismissed) return;
        DismissReason effectiveReason = (dismissing && pendingDismissReason != null)
                ? pendingDismissReason : reason;
        freezeRemainingTimeout();
        MAIN.removeCallbacks(timeoutRunnable);
        card.animate().setListener(null);
        card.animate().cancel();
        finishDismiss(effectiveReason, false);
    }

    void onOverlayDetachedFromWindow() {
        if (dismissed) return;
        DismissReason effectiveReason = (dismissing && pendingDismissReason != null)
                ? pendingDismissReason : DismissReason.DETACHED;
        freezeRemainingTimeout();
        MAIN.removeCallbacks(timeoutRunnable);
        card.animate().setListener(null);
        card.animate().cancel();
        finishDismiss(effectiveReason, true);
    }

    private void freezeRemainingTimeout() {
        if (!noAutoTimeout && timeoutDeadlineElapsed > 0L) {
            remainingTimeoutMs = Math.max(0L, timeoutDeadlineElapsed - SystemClock.elapsedRealtime());
            timeoutDeadlineElapsed = 0L;
        }
    }

    private void detachWithoutCallback() {
        if (dismissed) return;
        freezeRemainingTimeout();
        dismissed = true;
        dismissing = false;
        pendingDismissReason = null;
        MAIN.removeCallbacks(timeoutRunnable);
        card.animate().setListener(null);
        card.animate().cancel();
        overlay.cleanupListenersAndTracker();
        if (ACTIVE_BY_HOST.get(hostContainer) == this) {
            ACTIVE_BY_HOST.remove(hostContainer);
        }
        if (overlay.getParent() == hostContainer) {
            hostContainer.removeView(overlay);
        }
    }

    private void fireDismissCallback(DismissReason reason) {
        if (callback != null) {
            callback.onDismissed(this, reason);
        }
    }

    private void finishDismiss(DismissReason reason, boolean fromDetach) {
        if (dismissed) return;
        dismissed = true;
        dismissing = false;
        pendingDismissReason = null;
        MAIN.removeCallbacks(timeoutRunnable);
        overlay.cleanupListenersAndTracker();
        if (ACTIVE_BY_HOST.get(hostContainer) == this) {
            ACTIVE_BY_HOST.remove(hostContainer);
        }
        if (overlay.getParent() == hostContainer) {
            if (fromDetach) {
                hostContainer.post(() -> {
                    if (overlay.getParent() == hostContainer) {
                        hostContainer.removeView(overlay);
                    }
                });
            } else {
                hostContainer.removeView(overlay);
            }
        }
        if (fromDetach) {
            DETACHING_HOSTS.add(hostContainer);
            try {
                fireDismissCallback(reason);
            } finally {
                DETACHING_HOSTS.remove(hostContainer);
            }
        } else {
            fireDismissCallback(reason);
        }
    }

    private static int weightedCharLength(CharSequence text) {
        if (text == null) return 0;
        int weight = 0;
        for (int i = 0; i < text.length(); i++) {
            weight += text.charAt(i) >= 0x2E80 ? 2 : 1;
        }
        return weight;
    }

    private int dp(int value) {
        return Math.round(value * themedContext.getResources().getDisplayMetrics().density);
    }

    private static final class ToastHostLayout extends FrameLayout {
        private static final int AXIS_NONE = 0;
        private static final int AXIS_HORIZONTAL = 1;
        private static final int AXIS_UP = 2;

        private final VigilToast owner;
        private final int touchSlop;
        private final int minFlingVelocity;
        private final int maxCardWidthPx;
        private final int sideMarginPx;
        private final int topGapPx;
        private final int bottomShadowPadPx;
        private final int minUpDismissPx;
        private final OnLayoutChangeListener anchorLayoutListener;

        private boolean touchActiveOnCard;
        private boolean multiTouchOccurred;
        private int activePointerId = MotionEvent.INVALID_POINTER_ID;
        private int dragAxis = AXIS_NONE;
        private float downX;
        private float downY;
        private VelocityTracker velocityTracker;

        ToastHostLayout(Context context, VigilToast owner) {
            super(context);
            this.owner = owner;
            ViewConfiguration vc = ViewConfiguration.get(context);
            this.touchSlop = vc.getScaledTouchSlop();
            this.minFlingVelocity = vc.getScaledMinimumFlingVelocity();
            float density = context.getResources().getDisplayMetrics().density;
            this.maxCardWidthPx = Math.round(MAX_CARD_WIDTH_DP * density);
            this.sideMarginPx = Math.round(16f * density);
            this.topGapPx = Math.round(8f * density);
            this.bottomShadowPadPx = Math.round(16f * density);
            this.minUpDismissPx = Math.round(24f * density);

            setClickable(false);
            setFocusable(false);
            setClipChildren(false);
            setClipToPadding(false);
            ViewCompat.setTranslationZ(this, 24f * density);
            setPadding(sideMarginPx, topGapPx, sideMarginPx, bottomShadowPadPx);

            ViewCompat.setOnApplyWindowInsetsListener(this, (v, insets) -> {
                applyCurrentInsets(insets);
                return insets;
            });
            addOnAttachStateChangeListener(new OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    applyCurrentInsets(null);
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    owner.onOverlayDetachedFromWindow();
                }
            });
            addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
                    applyCurrentInsets(null);
                }
            });
            if (owner.topAnchor != null) {
                anchorLayoutListener = (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (t != ot || b != ob) applyCurrentInsets(null);
                };
                owner.topAnchor.addOnLayoutChangeListener(anchorLayoutListener);
            } else {
                anchorLayoutListener = null;
            }
        }

        void cleanupListenersAndTracker() {
            recycleVelocityTracker();
            if (owner.topAnchor != null && anchorLayoutListener != null) {
                owner.topAnchor.removeOnLayoutChangeListener(anchorLayoutListener);
            }
        }

        void applyCurrentInsets(WindowInsetsCompat incoming) {
            int mask = WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout();
            Insets dispatched = incoming != null ? incoming.getInsets(mask) : Insets.NONE;
            WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(owner.hostContainer);
            Insets rootSafe = rootInsets != null ? rootInsets.getInsets(mask) : dispatched;

            int hostTopInWin = 0;
            int hostLeftInWin = 0;
            int hostRightGapInWin = 0;
            View rootView = owner.hostContainer.getRootView();
            if (rootView != null && rootView.getWidth() > 0
                    && owner.hostContainer.isLaidOut() && owner.hostContainer.getWidth() > 0) {
                int[] hostLoc = new int[2];
                int[] rootLoc = new int[2];
                owner.hostContainer.getLocationInWindow(hostLoc);
                rootView.getLocationInWindow(rootLoc);
                hostTopInWin = Math.max(0, hostLoc[1] - rootLoc[1]);
                hostLeftInWin = Math.max(0, hostLoc[0] - rootLoc[0]);
                hostRightGapInWin = Math.max(0,
                        (rootLoc[0] + rootView.getWidth()) - (hostLoc[0] + owner.hostContainer.getWidth()));
            }

            Insets baseSafe;
            if (rootInsets != null && rootView != null && rootView.getWidth() > 0
                    && owner.hostContainer.isLaidOut() && owner.hostContainer.getWidth() > 0) {
                baseSafe = rootSafe;
            } else {
                baseSafe = incoming != null ? dispatched : rootSafe;
                hostTopInWin = 0;
                hostLeftInWin = 0;
                hostRightGapInWin = 0;
            }

            int safeTop = Math.max(0, baseSafe.top - hostTopInWin);
            int safeLeft = Math.max(0, baseSafe.left - hostLeftInWin);
            int safeRight = Math.max(0, baseSafe.right - hostRightGapInWin);

            if (owner.topAnchor != null
                    && !owner.hostedInDialog
                    && owner.topAnchor.isShown()
                    && owner.topAnchor.getHeight() > 0
                    && owner.topAnchor.getWindowToken() != null
                    && owner.topAnchor.getWindowToken() == owner.hostContainer.getWindowToken()) {
                int[] anchorLoc = new int[2];
                int[] hostLoc = new int[2];
                owner.topAnchor.getLocationInWindow(anchorLoc);
                owner.hostContainer.getLocationInWindow(hostLoc);
                int anchorBottomInHost = Math.max(0, (anchorLoc[1] + owner.topAnchor.getHeight()) - hostLoc[1]);
                safeTop = Math.max(safeTop, anchorBottomInHost);
            }

            int nextLeft = safeLeft + sideMarginPx;
            int nextTop = safeTop + topGapPx;
            int nextRight = safeRight + sideMarginPx;
            if (getPaddingLeft() != nextLeft || getPaddingTop() != nextTop
                    || getPaddingRight() != nextRight || getPaddingBottom() != bottomShadowPadPx) {
                setPadding(nextLeft, nextTop, nextRight, bottomShadowPadPx);
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                int avail = Math.max(0, MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight());
                int desiredCardWidth = avail > maxCardWidthPx ? maxCardWidthPx : ViewGroup.LayoutParams.MATCH_PARENT;
                ViewGroup.LayoutParams lp = owner.card.getLayoutParams();
                if (lp != null && lp.width != desiredCardWidth) {
                    lp.width = desiredCardWidth;
                    owner.card.setLayoutParams(lp);
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }

        private boolean isPointInsideCard(float x, float y) {
            float left = owner.card.getLeft() + owner.card.getTranslationX();
            float top = owner.card.getTop() + owner.card.getTranslationY();
            float right = owner.card.getRight() + owner.card.getTranslationX();
            float bottom = owner.card.getBottom() + owner.card.getTranslationY();
            return x >= left && x <= right && y >= top && y <= bottom;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            if (owner.dismissed || owner.dismissing) return false;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                touchActiveOnCard = isPointInsideCard(ev.getX(), ev.getY());
                multiTouchOccurred = ev.getPointerCount() > 1;
                if (!touchActiveOnCard) return false;
            } else if (!touchActiveOnCard) {
                return false;
            } else if (action == MotionEvent.ACTION_POINTER_DOWN
                    || action == MotionEvent.ACTION_POINTER_UP
                    || ev.getPointerCount() > 1) {
                multiTouchOccurred = true;
            }
            boolean handled = super.dispatchTouchEvent(ev);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                touchActiveOnCard = false;
                multiTouchOccurred = false;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                if (velocityTracker != null) {
                    recycleVelocityTracker();
                    owner.onTouchHoldEnd();
                }
            }
            return handled;
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (owner.dismissed || owner.dismissing || !touchActiveOnCard) return false;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                dragAxis = AXIS_NONE;
                activePointerId = ev.getPointerId(0);
                downX = ev.getX(0);
                downY = ev.getY(0);
                owner.onTouchHoldStart();
                resetVelocityTracker(ev);
                return false;
            }
            if (action == MotionEvent.ACTION_POINTER_UP) {
                handleSecondaryPointerUp(ev);
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                int idx = ev.findPointerIndex(activePointerId);
                if (idx < 0) return false;
                if (velocityTracker != null) velocityTracker.addMovement(ev);
                float dx = ev.getX(idx) - downX;
                float dy = ev.getY(idx) - downY;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                    dragAxis = AXIS_HORIZONTAL;
                    cancelCardAnimatorForDrag();
                    return true;
                }
                if (dy < -touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                    dragAxis = AXIS_UP;
                    cancelCardAnimatorForDrag();
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean performClick() {
            super.performClick();
            if (!owner.dismissed && !owner.dismissing) {
                owner.dismiss();
                return true;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (owner.dismissed || owner.dismissing || !touchActiveOnCard) return false;
            int action = ev.getActionMasked();
            if (velocityTracker == null) {
                resetVelocityTracker(ev);
            } else {
                velocityTracker.addMovement(ev);
            }
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    return true;
                case MotionEvent.ACTION_POINTER_UP:
                    handleSecondaryPointerUp(ev);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int idx = ev.findPointerIndex(activePointerId);
                    if (idx < 0) return true;
                    float dx = ev.getX(idx) - downX;
                    float dy = ev.getY(idx) - downY;
                    if (dragAxis == AXIS_NONE) {
                        if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                            dragAxis = AXIS_HORIZONTAL;
                            cancelCardAnimatorForDrag();
                        } else if (dy < -touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                            dragAxis = AXIS_UP;
                            cancelCardAnimatorForDrag();
                        }
                    }
                    if (dragAxis == AXIS_HORIZONTAL) {
                        owner.card.setTranslationX(dx);
                        owner.card.setTranslationY(0f);
                        float width = Math.max(1f, owner.card.getWidth());
                        float progress = Math.min(1f, Math.abs(dx) / (width * 0.7f));
                        owner.card.setAlpha(Math.max(0.15f, 1f - progress * 0.85f));
                    } else if (dragAxis == AXIS_UP) {
                        float clampedDy = Math.min(0f, dy);
                        owner.card.setTranslationX(0f);
                        owner.card.setTranslationY(clampedDy);
                        float height = Math.max(minUpDismissPx * 2f, owner.card.getHeight());
                        float progress = Math.min(1f, Math.abs(clampedDy) / height);
                        owner.card.setAlpha(Math.max(0.15f, 1f - progress * 0.85f));
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    int idx = ev.findPointerIndex(activePointerId);
                    float upX = idx >= 0 ? ev.getX(idx) : ev.getX();
                    float upY = idx >= 0 ? ev.getY(idx) : ev.getY();
                    float dx = upX - downX;
                    float dy = upY - downY;
                    float vx = 0f;
                    float vy = 0f;
                    if (velocityTracker != null && activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        velocityTracker.computeCurrentVelocity(1000);
                        vx = velocityTracker.getXVelocity(activePointerId);
                        vy = velocityTracker.getYVelocity(activePointerId);
                    }
                    recycleVelocityTracker();
                    int finishedAxis = dragAxis;
                    dragAxis = AXIS_NONE;
                    activePointerId = MotionEvent.INVALID_POINTER_ID;

                    if (action == MotionEvent.ACTION_UP && finishedAxis == AXIS_HORIZONTAL) {
                        float width = Math.max(1f, owner.card.getWidth());
                        boolean farEnough = Math.abs(dx) >= width * 0.30f;
                        boolean fastEnough = Math.abs(dx) > touchSlop
                                && Math.signum(vx) == Math.signum(dx)
                                && Math.abs(vx) >= minFlingVelocity;
                        if (farEnough || fastEnough) {
                            float targetX = dx >= 0f ? width : -width;
                            owner.dismissWithAnimation(DismissReason.SWIPE, targetX, 0f);
                            return true;
                        }
                    } else if (action == MotionEvent.ACTION_UP && finishedAxis == AXIS_UP) {
                        float threshold = Math.max(minUpDismissPx, owner.card.getHeight() * 0.30f);
                        boolean farEnough = dy <= -threshold;
                        boolean fastEnough = dy < -touchSlop && vy <= -minFlingVelocity;
                        if (farEnough || fastEnough) {
                            float targetY = -Math.max(minUpDismissPx * 2f, owner.card.getHeight());
                            owner.dismissWithAnimation(DismissReason.SWIPE, 0f, targetY);
                            return true;
                        }
                    } else if (action == MotionEvent.ACTION_UP
                            && finishedAxis == AXIS_NONE
                            && !multiTouchOccurred
                            && Math.abs(dx) <= touchSlop
                            && Math.abs(dy) <= touchSlop
                            && (ev.getEventTime() - ev.getDownTime()) < ViewConfiguration.getLongPressTimeout()
                            && isPointInsideCard(upX, upY)) {
                        // Quick single-finger tap on non-button toast body dismisses it; long hold or multi-touch resumes timer.
                        performClick();
                        return true;
                    }

                    if (finishedAxis != AXIS_NONE) {
                        settleCardBack();
                    }
                    owner.onTouchHoldEnd();
                    return true;
                }
                default:
                    return true;
            }
        }

        private void handleSecondaryPointerUp(MotionEvent ev) {
            int liftedIndex = ev.getActionIndex();
            int liftedId = ev.getPointerId(liftedIndex);
            if (liftedId != activePointerId) return;
            int newIndex = liftedIndex == 0 ? 1 : 0;
            if (newIndex < ev.getPointerCount()) {
                activePointerId = ev.getPointerId(newIndex);
                downX = ev.getX(newIndex) - owner.card.getTranslationX();
                downY = ev.getY(newIndex) - owner.card.getTranslationY();
                if (velocityTracker != null) {
                    velocityTracker.clear();
                }
            }
        }

        private void cancelCardAnimatorForDrag() {
            owner.card.animate().setListener(null);
            owner.card.animate().cancel();
            owner.ensureShownNotified();
        }

        private void settleCardBack() {
            if (!areAnimationsEnabled()) {
                owner.card.setTranslationX(0f);
                owner.card.setTranslationY(0f);
                owner.card.setAlpha(1f);
                return;
            }
            owner.card.animate().setListener(null);
            owner.card.animate().cancel();
            owner.card.animate()
                    .translationX(0f)
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(SETTLE_DURATION_MS)
                    .setInterpolator(EMPHASIZED_DECELERATE)
                    .start();
        }

        private void resetVelocityTracker(MotionEvent ev) {
            recycleVelocityTracker();
            velocityTracker = VelocityTracker.obtain();
            velocityTracker.addMovement(ev);
        }

        void recycleVelocityTracker() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }
    }
}
