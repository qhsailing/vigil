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
import androidx.core.graphics.ColorUtils;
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
 * Unified Material 3 bottom-centered soft tonal pill for all in-app transient feedback.
 * Supports Activities (anchored above bottom navigation) and fullscreen BottomSheetDialogs,
 * edge-to-edge system-bar/IME/cutout insets, pass-through outside touches, tap/swipe dismiss,
 * multi-touch safety, reduced-motion, WCAG AA contrast guarantees, and AccessibilityManager
 * timeouts.
 */
public final class VigilToast {
    public static final int DURATION_SHORT_MS = 2_500;
    public static final int DURATION_DEFAULT_MS = 3_500;
    public static final int DURATION_LONG_MS = 8_000;

    private static final int LONG_MESSAGE_CHAR_THRESHOLD = 80;
    private static final int MAX_CARD_WIDTH_DP = 520;
    private static final int ENTER_EXIT_OFFSET_DP = 12;
    private static final int REPLACE_OFFSET_DP = 8;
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
        private View bottomAnchor;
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

        public Builder setBottomAnchor(View bottomAnchor) {
            this.bottomAnchor = bottomAnchor;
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
            View effectiveBottomAnchor = hostedInDialog ? null : bottomAnchor;

            VigilToast toast = new VigilToast(
                    themedContext,
                    host,
                    hostedInDialog,
                    effectiveBottomAnchor,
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
    private final View bottomAnchor;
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
    private final Runnable timeoutRunnable = () -> dismissWithAnimation(DismissReason.TIMEOUT, 0f, dp(ENTER_EXIT_OFFSET_DP));

    private VigilToast(
            Context themedContext,
            ViewGroup hostContainer,
            boolean hostedInDialog,
            View bottomAnchor,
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
        this.bottomAnchor = bottomAnchor;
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
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        overlay.addView(card, cardLp);
    }

    static final class TonePalette {
        final int iconRes;
        final int bgColor;
        final int textColor;
        final int accentColor;

        TonePalette(int iconRes, int bgColor, int textColor, int accentColor) {
            this.iconRes = iconRes;
            this.bgColor = bgColor;
            this.textColor = textColor;
            this.accentColor = accentColor;
        }
    }

    static TonePalette resolveTonePalette(Context context, Tone tone) {
        Tone effectiveTone = tone != null ? tone : Tone.INFO;
        boolean dark = ThemeHelper.isDark(context);
        int baseSurface = MaterialColors.getColor(
                context,
                com.google.android.material.R.attr.colorSurfaceContainerHighest,
                dark ? 0xFF2E3138 : 0xFFE2E4EC);

        int iconRes;
        int semanticContainer;
        int onSemanticContainer;
        int toneAccent;
        float containerRatio;
        float accentRatio;
        switch (effectiveTone) {
            case SUCCESS:
                iconRes = R.drawable.ic_toast_success;
                semanticContainer = MaterialColors.harmonizeWithPrimary(
                        context, ContextCompat.getColor(context, R.color.md_status_ok_container));
                onSemanticContainer = MaterialColors.harmonizeWithPrimary(
                        context, ContextCompat.getColor(context, R.color.md_on_status_ok_container));
                toneAccent = MaterialColors.harmonizeWithPrimary(
                        context, ContextCompat.getColor(context, R.color.md_status_ok));
                containerRatio = dark ? 0.42f : 0.55f;
                accentRatio = 0.50f;
                break;
            case WARNING:
                iconRes = R.drawable.ic_toast_warning;
                semanticContainer = MaterialColors.harmonizeWithPrimary(
                        context, ContextCompat.getColor(context, R.color.md_status_warning_container));
                onSemanticContainer = MaterialColors.harmonizeWithPrimary(
                        context, ContextCompat.getColor(context, R.color.md_on_status_warning_container));
                toneAccent = MaterialColors.harmonizeWithPrimary(
                        context, ContextCompat.getColor(context, R.color.md_status_warning));
                containerRatio = dark ? 0.45f : 0.60f;
                accentRatio = dark ? 0.55f : 0.40f;
                break;
            case ERROR:
                iconRes = R.drawable.ic_toast_error;
                semanticContainer = MaterialColors.getColor(
                        context,
                        com.google.android.material.R.attr.colorErrorContainer,
                        dark ? 0xFF93000A : 0xFFFFDAD6);
                onSemanticContainer = MaterialColors.getColor(
                        context,
                        com.google.android.material.R.attr.colorOnErrorContainer,
                        dark ? 0xFFFFDAD6 : 0xFF410002);
                toneAccent = MaterialColors.getColor(
                        context,
                        androidx.appcompat.R.attr.colorError,
                        dark ? 0xFFFFB4AB : 0xFFBA1A1A);
                containerRatio = dark ? 0.40f : 0.60f;
                accentRatio = dark ? 0.55f : 0.45f;
                break;
            case INFO:
            default:
                iconRes = R.drawable.ic_toast_info;
                semanticContainer = MaterialColors.getColor(
                        context,
                        com.google.android.material.R.attr.colorSecondaryContainer,
                        dark ? 0xFF3E4759 : 0xFFD8E3F8);
                onSemanticContainer = MaterialColors.getColor(
                        context,
                        com.google.android.material.R.attr.colorOnSecondaryContainer,
                        dark ? 0xFFDCE2F9 : 0xFF101C2B);
                toneAccent = MaterialColors.getColor(
                        context,
                        androidx.appcompat.R.attr.colorPrimary,
                        dark ? 0xFFA8C7FA : 0xFF0B57D0);
                containerRatio = dark ? 0.72f : 0.65f;
                accentRatio = 0.50f;
                break;
        }

        int windowSurface = ColorUtils.setAlphaComponent(
                MaterialColors.getColor(
                        context,
                        com.google.android.material.R.attr.colorSurface,
                        dark ? 0xFF121318 : 0xFFFAF9FC),
                255);
        int opaqueBase = ColorUtils.compositeColors(baseSurface, windowSurface);
        int opaqueSemantic = ColorUtils.compositeColors(semanticContainer, opaqueBase);
        int bgColor = ColorUtils.setAlphaComponent(
                MaterialColors.layer(opaqueBase, opaqueSemantic, containerRatio), 255);
        int textColor = ensureMinContrast(onSemanticContainer, bgColor, onSemanticContainer, 4.5);
        int rawAccent = MaterialColors.layer(textColor, toneAccent, accentRatio);
        int accentColor = ensureMinContrast(rawAccent, bgColor, textColor, 4.5);
        return new TonePalette(iconRes, bgColor, textColor, accentColor);
    }

    private void bindCard(
            CharSequence message,
            CharSequence actionLabel,
            View.OnClickListener actionListener) {
        TonePalette palette = resolveTonePalette(themedContext, tone);

        card.setCardBackgroundColor(palette.bgColor);
        card.setStrokeWidth(0);

        ImageView iconView = card.findViewById(R.id.vigilToastIcon);
        iconView.setImageResource(palette.iconRes);
        ImageViewCompat.setImageTintList(iconView, ColorStateList.valueOf(palette.accentColor));

        TextView msgView = card.findViewById(R.id.vigilToastMessage);
        msgView.setText(message);
        msgView.setTextColor(palette.textColor);

        MaterialButton actionBtn = card.findViewById(R.id.vigilToastAction);
        if (!TextUtils.isEmpty(actionLabel)) {
            actionBtn.setText(actionLabel);
            actionBtn.setTextColor(palette.accentColor);
            actionBtn.setRippleColor(ColorStateList.valueOf(ColorUtils.setAlphaComponent(palette.accentColor, 31)));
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
        final String toneStateLabel = tone == Tone.WARNING
                ? themedContext.getString(R.string.toast_tone_warning)
                : (tone == Tone.ERROR ? themedContext.getString(R.string.toast_tone_error) : null);
        ViewCompat.setAccessibilityDelegate(card, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setDismissable(true);
                if (toneStateLabel != null) {
                    info.setStateDescription(toneStateLabel);
                }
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
                Gravity.BOTTOM);
        hostContainer.addView(overlay, hostLp);
        overlay.bringToFront();
        overlay.applyCurrentInsets(null);
        ViewCompat.requestApplyInsets(overlay);

        if (previous != null) {
            previous.fireDismissCallback(DismissReason.REPLACED);
        }
        // Re-entrancy guard: if previous's onDismissed callback already replaced or dismissed this toast, stop here.
        if (dismissed || dismissing || ACTIVE_BY_HOST.get(hostContainer) != this) {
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
        card.setTranslationY(replacing ? dp(REPLACE_OFFSET_DP) : dp(ENTER_EXIT_OFFSET_DP));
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

    boolean isDismissingForTest() {
        return dismissing;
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
        dismissWithAnimation(DismissReason.MANUAL, 0f, dp(ENTER_EXIT_OFFSET_DP));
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

    private static int ensureMinContrast(int candidateFg, int bg, int fallbackOnContainer, double minRatio) {
        int opaqueBg = ColorUtils.setAlphaComponent(bg, 255);
        int opaqueCandidate = ColorUtils.compositeColors(candidateFg, opaqueBg);
        if (ColorUtils.calculateContrast(opaqueCandidate, opaqueBg) >= minRatio) {
            return opaqueCandidate;
        }
        int opaqueFallback = ColorUtils.compositeColors(fallbackOnContainer, opaqueBg);
        for (int step = 1; step <= 8; step++) {
            int blended = ColorUtils.blendARGB(opaqueCandidate, opaqueFallback, step / 8f);
            if (ColorUtils.calculateContrast(blended, opaqueBg) >= minRatio) {
                return blended;
            }
        }
        if (ColorUtils.calculateContrast(opaqueFallback, opaqueBg) >= minRatio) {
            return opaqueFallback;
        }
        return ColorUtils.calculateContrast(Color.BLACK, opaqueBg)
                >= ColorUtils.calculateContrast(Color.WHITE, opaqueBg)
                ? Color.BLACK : Color.WHITE;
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
        private static final int AXIS_DOWN = 2;
        private static final int AXIS_UP_IGNORED = 3;

        private final VigilToast owner;
        private final int touchSlop;
        private final int minFlingVelocity;
        private final int maxCardWidthPx;
        private final int sideMarginPx;
        private final int topShadowPadPx;
        private final int bottomGapPx;
        private final int minBottomPadPx;
        private final int minDownDismissPx;
        private final OnLayoutChangeListener hostLayoutListener;
        private final OnLayoutChangeListener anchorLayoutListener;

        private boolean touchActiveOnCard;
        private boolean multiTouchOccurred;
        private int activePointerId = MotionEvent.INVALID_POINTER_ID;
        private int dragAxis = AXIS_NONE;
        private float downX;
        private float downY;
        private float dragOffsetX;
        private float dragOffsetY;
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
            this.topShadowPadPx = Math.round(16f * density);
            this.bottomGapPx = Math.round(12f * density);
            this.minBottomPadPx = Math.round(16f * density);
            this.minDownDismissPx = Math.round(24f * density);

            setClickable(false);
            setFocusable(false);
            setClipChildren(false);
            setClipToPadding(false);
            ViewCompat.setTranslationZ(this, 24f * density);
            setPadding(sideMarginPx, topShadowPadPx, sideMarginPx, minBottomPadPx);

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
            hostLayoutListener = (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                applyCurrentInsets(null);
            };
            owner.hostContainer.addOnLayoutChangeListener(hostLayoutListener);
            if (owner.bottomAnchor != null) {
                anchorLayoutListener = (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (t != ot || b != ob) applyCurrentInsets(null);
                };
                owner.bottomAnchor.addOnLayoutChangeListener(anchorLayoutListener);
            } else {
                anchorLayoutListener = null;
            }
        }

        void cleanupListenersAndTracker() {
            recycleVelocityTracker();
            owner.hostContainer.removeOnLayoutChangeListener(hostLayoutListener);
            if (owner.bottomAnchor != null && anchorLayoutListener != null) {
                owner.bottomAnchor.removeOnLayoutChangeListener(anchorLayoutListener);
            }
        }

        void applyCurrentInsets(WindowInsetsCompat incoming) {
            int mask = WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.ime()
                    | WindowInsetsCompat.Type.displayCutout();
            Insets dispatched = incoming != null ? incoming.getInsets(mask) : Insets.NONE;
            WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(owner.hostContainer);
            Insets rootSafe = rootInsets != null ? rootInsets.getInsets(mask) : dispatched;

            int hostLeftInWin = 0;
            int hostRightGapInWin = 0;
            int hostBottomGapInWin = 0;
            View rootView = owner.hostContainer.getRootView();
            boolean hostMeasurable = rootView != null && rootView.getWidth() > 0 && rootView.getHeight() > 0
                    && owner.hostContainer.isAttachedToWindow()
                    && owner.hostContainer.getWidth() > 0
                    && owner.hostContainer.getHeight() > 0;
            if (hostMeasurable) {
                int[] hostLoc = new int[2];
                int[] rootLoc = new int[2];
                owner.hostContainer.getLocationInWindow(hostLoc);
                rootView.getLocationInWindow(rootLoc);
                int contentLeftInWin = hostLoc[0] + owner.hostContainer.getPaddingLeft();
                int contentRightInWin = hostLoc[0] + owner.hostContainer.getWidth() - owner.hostContainer.getPaddingRight();
                int contentBottomInWin = hostLoc[1] + owner.hostContainer.getHeight() - owner.hostContainer.getPaddingBottom();
                hostLeftInWin = Math.max(0, contentLeftInWin - rootLoc[0]);
                hostRightGapInWin = Math.max(0, (rootLoc[0] + rootView.getWidth()) - contentRightInWin);
                hostBottomGapInWin = Math.max(0, (rootLoc[1] + rootView.getHeight()) - contentBottomInWin);
            }

            Insets baseSafe;
            if (rootInsets != null && hostMeasurable) {
                baseSafe = rootSafe;
            } else {
                baseSafe = incoming != null ? dispatched : rootSafe;
                hostLeftInWin = 0;
                hostRightGapInWin = 0;
                hostBottomGapInWin = 0;
            }

            int safeLeft = Math.max(0, baseSafe.left - hostLeftInWin);
            int safeRight = Math.max(0, baseSafe.right - hostRightGapInWin);
            int safeBottom = Math.max(0, baseSafe.bottom - hostBottomGapInWin);

            if (owner.bottomAnchor != null
                    && !owner.hostedInDialog
                    && owner.bottomAnchor.isShown()
                    && owner.bottomAnchor.getHeight() > 0
                    && owner.hostContainer.getHeight() > 0
                    && owner.bottomAnchor.getWindowToken() != null
                    && owner.bottomAnchor.getWindowToken() == owner.hostContainer.getWindowToken()) {
                int[] anchorLoc = new int[2];
                int[] hostLoc = new int[2];
                owner.bottomAnchor.getLocationInWindow(anchorLoc);
                owner.hostContainer.getLocationInWindow(hostLoc);
                int hostContentBottomInWin = hostLoc[1]
                        + owner.hostContainer.getHeight() - owner.hostContainer.getPaddingBottom();
                int anchorClearance = Math.max(0, hostContentBottomInWin - anchorLoc[1]);
                safeBottom = Math.max(safeBottom, anchorClearance);
            }

            int nextLeft = safeLeft + sideMarginPx;
            int nextRight = safeRight + sideMarginPx;
            int nextBottom = Math.max(safeBottom + bottomGapPx, minBottomPadPx);
            if (getPaddingLeft() != nextLeft || getPaddingTop() != topShadowPadPx
                    || getPaddingRight() != nextRight || getPaddingBottom() != nextBottom) {
                setPadding(nextLeft, topShadowPadPx, nextRight, nextBottom);
            }
        }

        @Override
        protected void measureChildWithMargins(
                View child,
                int parentWidthMeasureSpec,
                int widthUsed,
                int parentHeightMeasureSpec,
                int heightUsed) {
            if (child == owner.card && MeasureSpec.getMode(parentWidthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                MarginLayoutParams lp = (MarginLayoutParams) child.getLayoutParams();
                int avail = Math.max(0, MeasureSpec.getSize(parentWidthMeasureSpec)
                        - getPaddingLeft() - getPaddingRight()
                        - lp.leftMargin - lp.rightMargin - widthUsed);
                int cappedAvail = Math.min(avail, maxCardWidthPx);
                int childWidthSpec = MeasureSpec.makeMeasureSpec(cappedAvail, MeasureSpec.AT_MOST);
                int childHeightSpec = getChildMeasureSpec(
                        parentHeightMeasureSpec,
                        getPaddingTop() + getPaddingBottom() + lp.topMargin + lp.bottomMargin + heightUsed,
                        lp.height);
                child.measure(childWidthSpec, childHeightSpec);
                return;
            }
            super.measureChildWithMargins(child, parentWidthMeasureSpec, widthUsed, parentHeightMeasureSpec, heightUsed);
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
                dragOffsetX = 0f;
                dragOffsetY = 0f;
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
                if (dy > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                    dragAxis = AXIS_DOWN;
                    cancelCardAnimatorForDrag();
                    return true;
                }
                if (dy < -touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                    // Intercept upward swipe so child action buttons receive ACTION_CANCEL instead of false click.
                    dragAxis = AXIS_UP_IGNORED;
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
                        } else if (dy > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                            dragAxis = AXIS_DOWN;
                            cancelCardAnimatorForDrag();
                        } else if (dy < -touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                            dragAxis = AXIS_UP_IGNORED;
                        }
                    }
                    if (dragAxis == AXIS_HORIZONTAL) {
                        dragOffsetX = dx;
                        dragOffsetY = 0f;
                        owner.card.setTranslationX(dx);
                        owner.card.setTranslationY(0f);
                        float width = Math.max(1f, owner.card.getWidth());
                        float progress = Math.min(1f, Math.abs(dx) / (width * 0.7f));
                        owner.card.setAlpha(Math.max(0.15f, 1f - progress * 0.85f));
                    } else if (dragAxis == AXIS_DOWN) {
                        float clampedDy = Math.max(0f, dy);
                        dragOffsetX = 0f;
                        dragOffsetY = clampedDy;
                        owner.card.setTranslationX(0f);
                        owner.card.setTranslationY(clampedDy);
                        float height = Math.max(minDownDismissPx * 2f, owner.card.getHeight());
                        float progress = Math.min(1f, clampedDy / height);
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
                    dragOffsetX = 0f;
                    dragOffsetY = 0f;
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
                    } else if (action == MotionEvent.ACTION_UP && finishedAxis == AXIS_DOWN) {
                        float threshold = Math.max(minDownDismissPx, owner.card.getHeight() * 0.30f);
                        boolean farEnough = dy >= threshold;
                        boolean fastEnough = dy > touchSlop && vy >= minFlingVelocity;
                        if (farEnough || fastEnough) {
                            float targetY = Math.max(minDownDismissPx * 2f, owner.card.getHeight());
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

                    if (finishedAxis == AXIS_HORIZONTAL || finishedAxis == AXIS_DOWN) {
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
                downX = dragAxis == AXIS_HORIZONTAL
                        ? (ev.getX(newIndex) - dragOffsetX)
                        : ev.getX(newIndex);
                downY = dragAxis == AXIS_DOWN
                        ? (ev.getY(newIndex) - dragOffsetY)
                        : ev.getY(newIndex);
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
