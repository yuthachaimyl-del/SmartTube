package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.chat;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.liskovsoft.mediaserviceinterfaces.data.CommentItem;

/**
 * Car build: one comment as a plain row (picture, name • date • likes, the text, replies) - the same
 * look as the second screen's comments list, easy to read at arm's length.
 */
public final class CommentRow {
    /** Pixels per size unit: the second screen shows comments at 1.9 px per unit (160 dpi screens). */
    public static final float UNIT_PX = 1.9f;

    private final LinearLayout mRow;
    private final ImageView mAvatar;
    private final TextView mHead;
    private final TextView mText;
    private final TextView mReplies;
    private final float mUnit;

    public CommentRow(Context ctx, float unitPx) {
        mUnit = unitPx;
        mRow = new LinearLayout(ctx);
        mRow.setOrientation(LinearLayout.HORIZONTAL);
        mRow.setPadding(px(8), px(12), px(8), px(12));
        mRow.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        StateListDrawable s = new StateListDrawable();
        GradientDrawable pressed = new GradientDrawable();
        pressed.setCornerRadius(px(10));
        pressed.setColor(0x33FFFFFF);
        GradientDrawable focused = new GradientDrawable();
        focused.setCornerRadius(px(10));
        focused.setColor(0x22FFFFFF);
        s.addState(new int[] {android.R.attr.state_pressed}, pressed);
        s.addState(new int[] {android.R.attr.state_focused}, focused);
        mRow.setBackground(s);
        mRow.setFocusable(true);

        mAvatar = new ImageView(ctx);
        GradientDrawable ph = new GradientDrawable();
        ph.setShape(GradientDrawable.OVAL);
        ph.setColor(0xFF3A3F4F);
        mAvatar.setBackground(ph);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(px(40), px(40));
        alp.rightMargin = px(14);
        mRow.addView(mAvatar, alp);

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        mHead = text(ctx, 18, 0xFFB8BCC8);
        mHead.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(mHead);
        mText = text(ctx, 19, Color.WHITE);
        mText.setPadding(0, px(4), 0, 0);
        mText.setLineSpacing(0, 1.1f);
        texts.addView(mText);
        mReplies = text(ctx, 17, 0xFF6EA8FF);
        mReplies.setPadding(0, px(6), 0, 0);
        texts.addView(mReplies);
        mRow.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    }

    public LinearLayout view() {
        return mRow;
    }

    /** @return true when the comment has replies to open */
    public boolean bind(CommentItem c) {
        StringBuilder head = new StringBuilder();
        part(head, c.getAuthorName());
        part(head, c.getPublishedDate());
        part(head, c.getLikeCount() != null ? "👍 " + c.getLikeCount() : null);
        part(head, c.isLiked() ? "คุณถูกใจแล้ว" : null);
        mHead.setText(head);
        mText.setText(c.getMessage() != null ? c.getMessage() : "");
        mText.setVisibility(c.getMessage() != null ? android.view.View.VISIBLE : android.view.View.GONE);
        boolean replies = !c.isEmpty() && c.getNestedCommentsKey() != null;
        mReplies.setText("💬 " + (c.getReplyCount() != null ? c.getReplyCount() : "ดูการตอบกลับ"));
        mReplies.setVisibility(replies ? android.view.View.VISIBLE : android.view.View.GONE);
        mAvatar.setImageDrawable(null);
        if (c.getAuthorPhoto() != null) {
            try {
                com.bumptech.glide.Glide.with(mRow.getContext().getApplicationContext())
                        .load(c.getAuthorPhoto()).circleCrop().into(mAvatar);
            } catch (Throwable ignored) {
            }
        }
        return replies;
    }

    private TextView text(Context ctx, float size, int color) {
        TextView t = new TextView(ctx);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        return t;
    }

    private int px(float v) {
        return Math.round(v * mUnit);
    }

    private static void part(StringBuilder sb, CharSequence s) {
        if (s == null || s.length() == 0) {
            return;
        }
        if (sb.length() > 0) {
            sb.append("  •  ");
        }
        sb.append(s);
    }
}
