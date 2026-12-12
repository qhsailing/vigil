package com.vigil.app;

import android.content.Context;
import android.text.Layout;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/**
 * Adaptive single-row / stacked layout for {@link VigilToast}: wraps short feedback into a compact
 * pill and automatically stacks the action button onto an end-aligned second row on narrow
 * viewports (e.g. 320dp + 1.3x font scale) or long copy so text never clips or overlaps.
 */
public final class VigilToastContentLayout extends ViewGroup {
    private static final int INLINE_MESSAGE_MIN_WIDTH_DP = 148;
    private static final float INLINE_ACTION_MAX_WIDTH_RATIO = 0.42f;
    private static final int MAX_INLINE_MESSAGE_LINES = 2;
    private static final int MAX_PLAIN_MESSAGE_LINES = 10;
    private static final int MAX_STACKED_MESSAGE_LINES = 10;

    private final int iconGapPx;
    private final int actionGapPx;
    private final int stackedGapPx;
    private final int inlineMinMsgWidthPx;
    private final int multiLineIconTopOffsetPx;
    private final int padStartPx;
    private final int plainPadEndPx;
    private final int actionPadEndPx;
    private final int plainVerticalPadPx;
    private final int plainMinHeightPx;
    private final int actionVerticalPadPx;
    private final int stackedPadBottomPx;

    private View iconView;
    private TextView messageView;
    private View actionView;
    private boolean stackedMode;

    public VigilToastContentLayout(Context context) {
        this(context, null);
    }

    public VigilToastContentLayout(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public VigilToastContentLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        float density = context.getResources().getDisplayMetrics().density;
        iconGapPx = Math.round(10f * density);
        actionGapPx = Math.round(6f * density);
        stackedGapPx = Math.round(2f * density);
        inlineMinMsgWidthPx = Math.round(INLINE_MESSAGE_MIN_WIDTH_DP * density);
        multiLineIconTopOffsetPx = Math.round(2f * density);
        padStartPx = Math.round(16f * density);
        plainPadEndPx = Math.round(16f * density);
        actionPadEndPx = Math.round(6f * density);
        plainVerticalPadPx = Math.round(12f * density);
        plainMinHeightPx = Math.round(48f * density);
        actionVerticalPadPx = Math.round(2f * density);
        stackedPadBottomPx = Math.round(4f * density);
    }

    private void ensureChildren() {
        if (iconView == null) iconView = findViewById(R.id.vigilToastIcon);
        if (messageView == null) messageView = findViewById(R.id.vigilToastMessage);
        if (actionView == null) actionView = findViewById(R.id.vigilToastAction);
    }

    boolean isStackedForTest() {
        return stackedMode;
    }

    private static int totalEllipsisCount(Layout layout) {
        if (layout == null) return 0;
        int sum = 0;
        for (int i = 0; i < layout.getLineCount(); i++) {
            sum += layout.getEllipsisCount(i);
        }
        return sum;
    }

    private static void tightenMultiLineMessageWidth(TextView tv, int origWidthSpec) {
        Layout layout = tv.getLayout();
        if (layout == null || layout.getLineCount() <= 1) return;
        int prevLines = layout.getLineCount();
        int prevEllipsis = totalEllipsisCount(layout);
        float maxLineWidth = 0f;
        for (int i = 0; i < prevLines; i++) {
            maxLineWidth = Math.max(maxLineWidth, layout.getLineWidth(i));
        }
        int tightWidth = (int) Math.ceil(maxLineWidth)
                + tv.getTotalPaddingLeft() + tv.getTotalPaddingRight() + 2;
        if (tightWidth > 0 && tightWidth < tv.getMeasuredWidth()) {
            tv.measure(
                    MeasureSpec.makeMeasureSpec(tightWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            if (tv.getLineCount() != prevLines || totalEllipsisCount(tv.getLayout()) != prevEllipsis) {
                tv.measure(origWidthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            }
        }
    }

    private static void clampMessageHeightToBudget(TextView tv, int widthSpec, int maxHeightPx, boolean tightenWidth) {
        if (tv.getMeasuredHeight() <= maxHeightPx) return;
        Layout layout = tv.getLayout();
        int totalPadV = tv.getTotalPaddingTop() + tv.getTotalPaddingBottom();
        int allowedLines = 1;
        if (layout != null && layout.getLineCount() > 0) {
            int availTextH = Math.max(0, maxHeightPx - totalPadV);
            int fitting = 0;
            for (int i = 0; i < layout.getLineCount(); i++) {
                if (layout.getLineBottom(i) <= availTextH) {
                    fitting = i + 1;
                } else {
                    break;
                }
            }
            allowedLines = Math.max(1, fitting);
        } else {
            int lineH = Math.max(1, tv.getLineHeight());
            allowedLines = Math.max(1, (maxHeightPx - totalPadV) / lineH);
        }
        tv.setMaxLines(allowedLines);
        tv.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        if (tightenWidth) {
            tightenMultiLineMessageWidth(tv, widthSpec);
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        ensureChildren();
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        boolean hasWidthBound = widthMode != MeasureSpec.UNSPECIFIED;
        int heightMode = MeasureSpec.getMode(heightMeasureSpec);
        int heightSize = MeasureSpec.getSize(heightMeasureSpec);
        boolean hasHeightBound = heightMode != MeasureSpec.UNSPECIFIED;

        boolean hasIcon = iconView != null && iconView.getVisibility() != GONE;
        boolean hasMessage = messageView != null && messageView.getVisibility() != GONE;
        boolean hasAction = actionView != null && actionView.getVisibility() != GONE;

        int plainAvailWidth = hasWidthBound
                ? Math.max(0, widthSize - padStartPx - plainPadEndPx)
                : Integer.MAX_VALUE;
        int actionAvailWidth = hasWidthBound
                ? Math.max(0, widthSize - padStartPx - actionPadEndPx)
                : Integer.MAX_VALUE;

        int iconW = 0;
        int iconH = 0;
        if (hasIcon) {
            LayoutParams lp = iconView.getLayoutParams();
            int wSpec = lp != null && lp.width > 0
                    ? MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY)
                    : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            int hSpec = lp != null && lp.height > 0
                    ? MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
                    : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            iconView.measure(wSpec, hSpec);
            iconW = iconView.getMeasuredWidth();
            iconH = iconView.getMeasuredHeight();
        }

        int leadingSpan = hasIcon ? (iconW + iconGapPx) : 0;
        int actionW = 0;
        int actionH = 0;
        if (hasAction) {
            int actionWSpec = hasWidthBound
                    ? MeasureSpec.makeMeasureSpec(actionAvailWidth, MeasureSpec.AT_MOST)
                    : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            int actionHSpec = hasHeightBound
                    ? MeasureSpec.makeMeasureSpec(heightSize, MeasureSpec.AT_MOST)
                    : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            actionView.measure(actionWSpec, actionHSpec);
            actionW = actionView.getMeasuredWidth();
            actionH = actionView.getMeasuredHeight();
        }

        stackedMode = false;
        int msgW = 0;
        int msgH = 0;

        if (hasAction) {
            boolean canTryInline = !hasWidthBound
                    || ((actionAvailWidth - leadingSpan - actionGapPx - actionW) >= inlineMinMsgWidthPx
                            && actionW <= Math.round(actionAvailWidth * INLINE_ACTION_MAX_WIDTH_RATIO));
            if (canTryInline && hasMessage) {
                int inlineMsgMaxW = hasWidthBound
                        ? Math.max(0, actionAvailWidth - leadingSpan - actionGapPx - actionW)
                        : Integer.MAX_VALUE;
                messageView.setMaxLines(MAX_STACKED_MESSAGE_LINES);
                int msgWSpec = hasWidthBound
                        ? MeasureSpec.makeMeasureSpec(inlineMsgMaxW, MeasureSpec.AT_MOST)
                        : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                messageView.measure(msgWSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int lines = messageView.getLineCount();
                if (lines <= MAX_INLINE_MESSAGE_LINES) {
                    if (hasWidthBound) tightenMultiLineMessageWidth(messageView, msgWSpec);
                    if (hasHeightBound) {
                        int msgBudget = Math.max(0, heightSize - plainVerticalPadPx * 2);
                        clampMessageHeightToBudget(messageView, msgWSpec, msgBudget, hasWidthBound);
                    }
                    msgW = messageView.getMeasuredWidth();
                    msgH = messageView.getMeasuredHeight();
                } else {
                    stackedMode = true;
                }
            } else if (!canTryInline) {
                stackedMode = true;
            }

            if (stackedMode && hasMessage) {
                int stackedMsgMaxW = hasWidthBound
                        ? Math.max(0, plainAvailWidth - leadingSpan)
                        : Integer.MAX_VALUE;
                messageView.setMaxLines(MAX_STACKED_MESSAGE_LINES);
                int msgWSpec = hasWidthBound
                        ? MeasureSpec.makeMeasureSpec(stackedMsgMaxW, MeasureSpec.AT_MOST)
                        : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                messageView.measure(msgWSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                if (hasWidthBound) tightenMultiLineMessageWidth(messageView, msgWSpec);
                if (hasHeightBound) {
                    int msgBudget = Math.max(
                            0, heightSize - plainVerticalPadPx - stackedGapPx - actionH - stackedPadBottomPx);
                    clampMessageHeightToBudget(messageView, msgWSpec, msgBudget, hasWidthBound);
                }
                msgW = messageView.getMeasuredWidth();
                msgH = messageView.getMeasuredHeight();
            }
        } else if (hasMessage) {
            int plainMsgMaxW = hasWidthBound
                    ? Math.max(0, plainAvailWidth - leadingSpan)
                    : Integer.MAX_VALUE;
            messageView.setMaxLines(MAX_PLAIN_MESSAGE_LINES);
            int msgWSpec = hasWidthBound
                    ? MeasureSpec.makeMeasureSpec(plainMsgMaxW, MeasureSpec.AT_MOST)
                    : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            messageView.measure(msgWSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            if (hasWidthBound) tightenMultiLineMessageWidth(messageView, msgWSpec);
            if (hasHeightBound) {
                int msgBudget = Math.max(0, heightSize - plainVerticalPadPx * 2);
                clampMessageHeightToBudget(messageView, msgWSpec, msgBudget, hasWidthBound);
            }
            msgW = messageView.getMeasuredWidth();
            msgH = messageView.getMeasuredHeight();
        }

        int totalHeight;
        int desiredOuterWidth;

        if (!hasAction) {
            int contentHeight = Math.max(iconH, msgH);
            totalHeight = Math.max(plainMinHeightPx, plainVerticalPadPx + contentHeight + plainVerticalPadPx);
            desiredOuterWidth = padStartPx + leadingSpan + msgW + plainPadEndPx;
        } else if (stackedMode) {
            int topRowHeight = Math.max(iconH, msgH);
            totalHeight = plainVerticalPadPx + topRowHeight + stackedGapPx + actionH + stackedPadBottomPx;
            int topRowOuterW = padStartPx + leadingSpan + msgW + plainPadEndPx;
            int bottomRowOuterW = padStartPx + actionW + actionPadEndPx;
            desiredOuterWidth = Math.max(topRowOuterW, bottomRowOuterW);
        } else {
            int textHeightWithPad = Math.max(iconH, msgH) + plainVerticalPadPx * 2;
            int actionHeightWithPad = actionH + actionVerticalPadPx * 2;
            totalHeight = Math.max(textHeightWithPad, actionHeightWithPad);
            desiredOuterWidth = padStartPx + leadingSpan + msgW
                    + (hasMessage ? actionGapPx : 0) + actionW + actionPadEndPx;
        }

        int measuredWidth = widthMode == MeasureSpec.EXACTLY
                ? widthSize
                : hasWidthBound
                        ? Math.min(widthSize, desiredOuterWidth)
                        : desiredOuterWidth;
        int measuredHeight = resolveSize(totalHeight, heightMeasureSpec);
        setMeasuredDimension(measuredWidth, measuredHeight);
    }

    private int multiLineIconTop(int msgTop, int iconH) {
        Layout layout = messageView != null ? messageView.getLayout() : null;
        if (layout != null && layout.getLineCount() > 0) {
            int firstLineCenter = msgTop + messageView.getTotalPaddingTop()
                    + (layout.getLineTop(0) + layout.getLineBottom(0)) / 2;
            return Math.max(0, firstLineCenter - iconH / 2);
        }
        return msgTop + multiLineIconTopOffsetPx;
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        ensureChildren();
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int width = r - l;
        int height = b - t;
        boolean hasIcon = iconView != null && iconView.getVisibility() != GONE;
        boolean hasMessage = messageView != null && messageView.getVisibility() != GONE;
        boolean hasAction = actionView != null && actionView.getVisibility() != GONE;

        int iconW = hasIcon ? iconView.getMeasuredWidth() : 0;
        int iconH = hasIcon ? iconView.getMeasuredHeight() : 0;
        int msgW = hasMessage ? messageView.getMeasuredWidth() : 0;
        int msgH = hasMessage ? messageView.getMeasuredHeight() : 0;
        int actionW = hasAction ? actionView.getMeasuredWidth() : 0;
        int actionH = hasAction ? actionView.getMeasuredHeight() : 0;
        int leadingSpan = hasIcon ? (iconW + iconGapPx) : 0;

        if (!hasAction) {
            int msgLines = hasMessage ? messageView.getLineCount() : 0;
            int msgTop = Math.max(0, (height - msgH) / 2);
            int iconTop = msgLines > MAX_INLINE_MESSAGE_LINES
                    ? multiLineIconTop(msgTop, iconH)
                    : Math.max(0, (height - iconH) / 2);
            layoutLeadingAndMessage(rtl, width, iconW, iconH, iconTop, msgW, msgH, msgTop, leadingSpan, hasIcon, hasMessage);
        } else if (stackedMode) {
            int effectiveActionH = Math.min(actionH, height);
            int actionBottom = Math.min(height, Math.max(effectiveActionH, height - stackedPadBottomPx));
            int actionTop = Math.max(0, actionBottom - effectiveActionH);
            int topRowSpace = Math.max(0, actionTop - stackedGapPx);
            int topRowH = Math.min(topRowSpace, Math.max(iconH, msgH));
            int padTop = Math.min(plainVerticalPadPx, Math.max(0, topRowSpace - topRowH));
            int msgLines = hasMessage ? messageView.getLineCount() : 0;
            int clampedMsgH = Math.min(msgH, Math.max(0, topRowSpace - padTop));
            int clampedIconH = Math.min(iconH, Math.max(0, topRowSpace - padTop));
            int msgTop = padTop + Math.max(0, (topRowH - clampedMsgH) / 2);
            int iconTop = msgLines > MAX_INLINE_MESSAGE_LINES
                    ? Math.min(Math.max(0, topRowSpace - clampedIconH), multiLineIconTop(msgTop, clampedIconH))
                    : (padTop + Math.max(0, (topRowH - clampedIconH) / 2));
            layoutLeadingAndMessage(rtl, width, iconW, clampedIconH, iconTop, msgW, clampedMsgH, msgTop, leadingSpan, hasIcon, hasMessage);

            int actionLeft = rtl ? actionPadEndPx : (width - actionPadEndPx - actionW);
            actionView.layout(actionLeft, actionTop, actionLeft + actionW, actionTop + effectiveActionH);
        } else {
            int iconTop = Math.max(0, (height - iconH) / 2);
            int msgTop = Math.max(0, (height - msgH) / 2);
            layoutLeadingAndMessage(rtl, width, iconW, iconH, iconTop, msgW, msgH, msgTop, leadingSpan, hasIcon, hasMessage);

            int actionTop = Math.max(0, (height - actionH) / 2);
            int actionLeft = rtl ? actionPadEndPx : (width - actionPadEndPx - actionW);
            actionView.layout(actionLeft, actionTop, actionLeft + actionW, actionTop + actionH);
        }
    }

    private void layoutLeadingAndMessage(
            boolean rtl,
            int width,
            int iconW,
            int iconH,
            int iconTop,
            int msgW,
            int msgH,
            int msgTop,
            int leadingSpan,
            boolean hasIcon,
            boolean hasMessage) {
        if (!rtl) {
            int start = padStartPx;
            if (hasIcon) {
                iconView.layout(start, iconTop, start + iconW, iconTop + iconH);
            }
            if (hasMessage) {
                int msgLeft = start + leadingSpan;
                messageView.layout(msgLeft, msgTop, msgLeft + msgW, msgTop + msgH);
            }
        } else {
            int end = width - padStartPx;
            if (hasIcon) {
                iconView.layout(end - iconW, iconTop, end, iconTop + iconH);
            }
            if (hasMessage) {
                int msgRight = end - leadingSpan;
                messageView.layout(msgRight - msgW, msgTop, msgRight, msgTop + msgH);
            }
        }
    }
}
