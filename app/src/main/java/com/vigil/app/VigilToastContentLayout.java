package com.vigil.app;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/**
 * Adaptive single-row / stacked layout for {@link VigilToast}: keeps badge, message, and optional
 * pill action compact inline on standard widths, and automatically wraps the action button to an
 * end-aligned second row on narrow viewports (e.g. 320dp + 1.3x font scale) or long copy so text
 * never clips or overlaps.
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
    private final int horizontalPadPx;
    private final int plainVerticalPadPx;
    private final int actionInsetVerticalPadPx;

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
        iconGapPx = Math.round(12f * density);
        actionGapPx = Math.round(10f * density);
        stackedGapPx = Math.round(6f * density);
        inlineMinMsgWidthPx = Math.round(INLINE_MESSAGE_MIN_WIDTH_DP * density);
        multiLineIconTopOffsetPx = Math.round(2f * density);
        horizontalPadPx = Math.round(14f * density);
        plainVerticalPadPx = Math.round(12f * density);
        actionInsetVerticalPadPx = Math.round(6f * density);
    }

    private void ensureChildren() {
        if (iconView == null) iconView = findViewById(R.id.vigilToastIcon);
        if (messageView == null) messageView = findViewById(R.id.vigilToastMessage);
        if (actionView == null) actionView = findViewById(R.id.vigilToastAction);
    }

    boolean isStackedForTest() {
        return stackedMode;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        ensureChildren();
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        boolean hasWidthBound = widthMode != MeasureSpec.UNSPECIFIED;
        int availWidth = hasWidthBound
                ? Math.max(0, widthSize - horizontalPadPx * 2)
                : Integer.MAX_VALUE;

        boolean hasIcon = iconView != null && iconView.getVisibility() != GONE;
        boolean hasMessage = messageView != null && messageView.getVisibility() != GONE;
        boolean hasAction = actionView != null && actionView.getVisibility() != GONE;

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
            int actionMaxW = hasWidthBound ? availWidth : Integer.MAX_VALUE;
            int actionWSpec = hasWidthBound
                    ? MeasureSpec.makeMeasureSpec(actionMaxW, MeasureSpec.AT_MOST)
                    : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            actionView.measure(actionWSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            actionW = actionView.getMeasuredWidth();
            actionH = actionView.getMeasuredHeight();
        }

        stackedMode = false;
        int msgW = 0;
        int msgH = 0;

        if (hasAction) {
            boolean canTryInline = !hasWidthBound
                    || ((availWidth - leadingSpan - actionGapPx - actionW) >= inlineMinMsgWidthPx
                            && actionW <= Math.round(availWidth * INLINE_ACTION_MAX_WIDTH_RATIO));
            if (canTryInline && hasMessage) {
                int inlineMsgMaxW = hasWidthBound
                        ? Math.max(0, availWidth - leadingSpan - actionGapPx - actionW)
                        : Integer.MAX_VALUE;
                messageView.setMaxLines(MAX_STACKED_MESSAGE_LINES);
                int msgWSpec = hasWidthBound
                        ? MeasureSpec.makeMeasureSpec(inlineMsgMaxW, MeasureSpec.AT_MOST)
                        : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                messageView.measure(msgWSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int lines = messageView.getLineCount();
                if (lines <= MAX_INLINE_MESSAGE_LINES) {
                    msgW = messageView.getMeasuredWidth();
                    msgH = messageView.getMeasuredHeight();
                } else {
                    stackedMode = true;
                }
            } else if (!canTryInline) {
                stackedMode = true;
            }

            if (stackedMode && hasMessage) {
                int stackedMsgMaxW = hasWidthBound ? Math.max(0, availWidth - leadingSpan) : Integer.MAX_VALUE;
                messageView.setMaxLines(MAX_STACKED_MESSAGE_LINES);
                int msgWSpec = hasWidthBound
                        ? MeasureSpec.makeMeasureSpec(stackedMsgMaxW, MeasureSpec.AT_MOST)
                        : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                messageView.measure(msgWSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                msgW = messageView.getMeasuredWidth();
                msgH = messageView.getMeasuredHeight();
            }
        } else if (hasMessage) {
            int plainMsgMaxW = hasWidthBound ? Math.max(0, availWidth - leadingSpan) : Integer.MAX_VALUE;
            messageView.setMaxLines(MAX_PLAIN_MESSAGE_LINES);
            int msgWSpec = hasWidthBound
                    ? MeasureSpec.makeMeasureSpec(plainMsgMaxW, MeasureSpec.AT_MOST)
                    : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            messageView.measure(msgWSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            msgW = messageView.getMeasuredWidth();
            msgH = messageView.getMeasuredHeight();
        }

        int padTop;
        int padBottom;
        int contentHeight;
        int desiredContentWidth;

        if (!hasAction) {
            padTop = plainVerticalPadPx;
            padBottom = plainVerticalPadPx;
            contentHeight = Math.max(iconH, msgH);
            desiredContentWidth = leadingSpan + msgW;
        } else if (stackedMode) {
            padTop = plainVerticalPadPx;
            padBottom = actionInsetVerticalPadPx;
            int topRowHeight = Math.max(iconH, msgH);
            contentHeight = topRowHeight + stackedGapPx + actionH;
            desiredContentWidth = Math.max(leadingSpan + msgW, actionW);
        } else {
            padTop = actionInsetVerticalPadPx;
            padBottom = actionInsetVerticalPadPx;
            contentHeight = Math.max(Math.max(iconH, msgH), actionH);
            desiredContentWidth = leadingSpan + msgW + (hasMessage ? actionGapPx : 0) + actionW;
        }

        int measuredWidth = widthMode == MeasureSpec.EXACTLY
                ? widthSize
                : hasWidthBound
                        ? Math.min(widthSize, desiredContentWidth + horizontalPadPx * 2)
                        : (desiredContentWidth + horizontalPadPx * 2);
        int measuredHeight = resolveSize(padTop + contentHeight + padBottom, heightMeasureSpec);
        setMeasuredDimension(measuredWidth, measuredHeight);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        ensureChildren();
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int width = r - l;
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
            int padTop = plainVerticalPadPx;
            int rowH = Math.max(iconH, msgH);
            int msgLines = hasMessage ? messageView.getLineCount() : 0;
            int iconTop = msgLines > MAX_INLINE_MESSAGE_LINES
                    ? (padTop + multiLineIconTopOffsetPx)
                    : (padTop + (rowH - iconH) / 2);
            int msgTop = padTop + (rowH - msgH) / 2;
            layoutLeadingAndMessage(rtl, width, iconW, iconH, iconTop, msgW, msgH, msgTop, leadingSpan, hasIcon, hasMessage);
        } else if (stackedMode) {
            int padTop = plainVerticalPadPx;
            int topRowH = Math.max(iconH, msgH);
            int msgLines = hasMessage ? messageView.getLineCount() : 0;
            int iconTop = msgLines > MAX_INLINE_MESSAGE_LINES
                    ? (padTop + multiLineIconTopOffsetPx)
                    : (padTop + (topRowH - iconH) / 2);
            int msgTop = padTop + (topRowH - msgH) / 2;
            layoutLeadingAndMessage(rtl, width, iconW, iconH, iconTop, msgW, msgH, msgTop, leadingSpan, hasIcon, hasMessage);

            int actionTop = padTop + topRowH + stackedGapPx;
            int actionLeft = rtl ? horizontalPadPx : (width - horizontalPadPx - actionW);
            actionView.layout(actionLeft, actionTop, actionLeft + actionW, actionTop + actionH);
        } else {
            int padTop = actionInsetVerticalPadPx;
            int rowH = Math.max(Math.max(iconH, msgH), actionH);
            int iconTop = padTop + (rowH - iconH) / 2;
            int msgTop = padTop + (rowH - msgH) / 2;
            layoutLeadingAndMessage(rtl, width, iconW, iconH, iconTop, msgW, msgH, msgTop, leadingSpan, hasIcon, hasMessage);

            int actionTop = padTop + (rowH - actionH) / 2;
            int actionLeft = rtl ? horizontalPadPx : (width - horizontalPadPx - actionW);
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
            int start = horizontalPadPx;
            if (hasIcon) {
                iconView.layout(start, iconTop, start + iconW, iconTop + iconH);
            }
            if (hasMessage) {
                int msgLeft = start + leadingSpan;
                messageView.layout(msgLeft, msgTop, msgLeft + msgW, msgTop + msgH);
            }
        } else {
            int end = width - horizontalPadPx;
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
