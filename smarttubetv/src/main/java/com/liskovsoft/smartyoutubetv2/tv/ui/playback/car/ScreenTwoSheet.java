package com.liskovsoft.smartyoutubetv2.tv.ui.playback.car;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.leanback.widget.Action;
import androidx.leanback.widget.PlaybackControlsRow;

import com.liskovsoft.mediaserviceinterfaces.data.CommentGroup;
import com.liskovsoft.mediaserviceinterfaces.data.CommentItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.CommentsReceiver;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionCategory;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.car.CarState;
import com.liskovsoft.smartyoutubetv2.tv.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Car build: the second screen's "options" sheet. Shows every player button of the main screen
 * (quality, subtitles, like, subscribe, repeat, ...) and the dialogs they open, right on the second screen.
 */
final class ScreenTwoSheet implements CarState.DialogSink {
    interface Host {
        List<Action> actions();
        void click(Action action);
        void longClick(Action action);
        void openChannel();
        void openSearch();
        /** Where the video goes while comments are open (pixels in the root); null = full screen again. */
        void setVideoArea(android.graphics.Rect area);
    }

    private static final int PAGE_ACTIONS = 0;
    private static final int PAGE_DIALOG = 1;
    private static final int PAGE_CATEGORY = 2;

    private static final class Page {
        final int kind;
        final CharSequence title;
        final List<OptionCategory> categories;
        final OptionCategory category;

        Page(int kind, CharSequence title, List<OptionCategory> categories, OptionCategory category) {
            this.kind = kind;
            this.title = title;
            this.categories = categories;
            this.category = category;
        }

        // comments page: its list stays while a reply page is open on top
        LinearLayout commentsBox;
        TextView commentsFooter;
        CommentsReceiver receiver;
        CommentGroup group;
        final List<CommentItem> comments = new ArrayList<>();
        boolean loading;
        int scrollY;

        boolean isComments() {
            return category != null && category.type == OptionCategory.TYPE_COMMENTS;
        }
    }

    private Page mRendered;

    private final Context mCtx;
    private final Host mHost;
    private final FrameLayout mScrim;
    private final TextView mTitle;
    private final TextView mBack;
    private final LinearLayout mBody;
    private final ScrollView mScroll;
    private final List<Page> mPages = new ArrayList<>();
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private Runnable mOnClosed;
    private int mVersion; // bumps on every page change (nested dialogs while a click runs)

    ScreenTwoSheet(Context ctx, FrameLayout root, Host host) {
        mCtx = ctx;
        mHost = host;

        mScrim = new FrameLayout(ctx);
        mScrim.setBackgroundColor(0x99000000);
        mScrim.setVisibility(View.GONE);
        mScrim.setElevation(dp(30));
        mScrim.setOnClickListener(v -> closeAll());

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true); // taps on the card don't close it
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2181C2A);
        bg.setCornerRadius(dp(18));
        card.setBackground(bg);
        card.setPadding(0, dp(6), 0, dp(10));

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(6), 0, dp(6), 0);
        mBack = headerButton("‹", v -> goBackInternal(true));
        header.addView(mBack, new LinearLayout.LayoutParams(dp(60), dp(60)));
        mTitle = new TextView(ctx);
        mTitle.setTextColor(Color.WHITE);
        mTitle.setTypeface(Typeface.DEFAULT_BOLD);
        mTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(22));
        mTitle.setSingleLine(true);
        mTitle.setEllipsize(TextUtils.TruncateAt.END);
        mTitle.setPadding(dp(8), 0, dp(8), 0);
        header.addView(mTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        header.addView(headerButton("✕", v -> closeAll()), new LinearLayout.LayoutParams(dp(60), dp(60)));
        card.addView(header);

        mScroll = new ScrollView(ctx);
        mBody = new LinearLayout(ctx);
        mBody.setOrientation(LinearLayout.VERTICAL);
        mBody.setPadding(dp(14), 0, dp(14), 0);
        mScroll.addView(mBody, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(mScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        mScroll.getViewTreeObserver().addOnScrollChangedListener(this::onScrolled);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        mCard = card;
        mScrim.addView(card, cardLp);
        root.addView(mScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != mRootW || b - t != mRootH) {
                mRootW = r - l;
                mRootH = b - t;
                v.post(this::applyLayout);
            }
        });
    }

    private final LinearLayout mCard;
    private int mRootW, mRootH;
    private boolean mSide; // comments: list on the right, the video on the left

    /**
     * Comments sit on the right and the video moves to the left, so neither covers the other.
     * Other dialogs keep the centered card over the dimmed video.
     */
    private void applyLayout() {
        boolean side = false;
        if (isShown()) {
            for (Page p : mPages) {
                side |= p.isComments();
            }
        }
        int w = mRootW, h = mRootH;
        if (w <= 0 || h <= 0) {
            return;
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mCard.getLayoutParams();
        FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) mScrim.getLayoutParams();
        if (side) {
            int cw = Math.min(w - dp(200), Math.max(dp(620), Math.round(w * 0.46f)));
            lp.width = cw;
            lp.height = h - dp(16);
            lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            lp.rightMargin = dp(8);
            // only the right part: the video on the left stays visible and can still be touched
            slp.width = cw + dp(16);
            slp.gravity = Gravity.END;
            mScrim.setBackgroundColor(Color.TRANSPARENT);
            mHost.setVideoArea(new android.graphics.Rect(0, 0, w - cw - dp(16), h));
        } else {
            lp.width = Math.min(w - dp(32), Math.max(dp(560), Math.round(w * 0.62f)));
            lp.height = h - dp(40);
            lp.gravity = Gravity.CENTER;
            lp.rightMargin = 0;
            slp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            slp.gravity = Gravity.NO_GRAVITY;
            mScrim.setBackgroundColor(0x99000000);
            if (mSide) {
                mHost.setVideoArea(null);
            }
        }
        mSide = side;
        mCard.setLayoutParams(lp);
        mScrim.setLayoutParams(slp);
    }

    private int dp(float v) {
        return Math.round(v * mCtx.getResources().getDisplayMetrics().density);
    }

    private TextView headerButton(String text, View.OnClickListener click) {
        TextView b = new TextView(mCtx);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(28));
        b.setOnClickListener(click);
        return b;
    }

    boolean isShown() {
        return mScrim.getVisibility() == View.VISIBLE;
    }

    /** The player buttons page (same buttons as the main screen). */
    void openActions() {
        for (Page p : mPages) {
            dropPage(p);
        }
        mRendered = null;
        mPages.clear();
        mPages.add(new Page(PAGE_ACTIONS, "ตัวเลือกวิดีโอ", null, null));
        mVersion++;
        mScrim.setVisibility(View.VISIBLE);
        render();
    }

    void release() {
        mHandler.removeCallbacksAndMessages(null);
        for (Page p : mPages) {
            dropPage(p);
        }
        if (isOpen()) {
            dialogClosed();
        }
    }

    // ---- CarState.DialogSink ----

    @Override
    public boolean isOpen() {
        if (!isShown()) {
            return false;
        }
        for (Page p : mPages) {
            if (p.kind != PAGE_ACTIONS) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void show(CharSequence title, List<OptionCategory> categories, Runnable onClosed) {
        mOnClosed = onClosed;
        mPages.add(new Page(PAGE_DIALOG, title, categories, null));
        mVersion++;
        mScrim.setVisibility(View.VISIBLE);
        // one category of a list: show its items directly
        if (categories != null && categories.size() == 1 && isList(categories.get(0))) {
            OptionCategory c = categories.get(0);
            mPages.set(mPages.size() - 1, new Page(PAGE_DIALOG, title != null ? title : c.title, categories, c));
        } else if (categories != null && categories.size() == 1 && categories.get(0) != null
                && categories.get(0).type == OptionCategory.TYPE_COMMENTS) {
            boolean reply = false;
            for (Page p : mPages) {
                reply |= p.isComments();
            }
            mPages.set(mPages.size() - 1, new Page(PAGE_DIALOG, reply ? "การตอบกลับ" : "ความคิดเห็น", categories,
                    categories.get(0)));
        }
        render();
    }

    @Override
    public void goBack() {
        goBackInternal(true);
    }

    @Override
    public void close() {
        // the app closes its dialog (e.g. after a quality was picked): back to the video
        hideAll();
    }

    // ---- pages ----

    private void closeAll() {
        hideAll();
    }

    /** A comments page is gone: its list stops getting comments. */
    private static void dropPage(Page p) {
        if (p != null && p.receiver != null) {
            p.receiver.setCallback(null);
            p.receiver = null;
        }
    }

    private void hideAll() {
        boolean wasDialog = isOpen();
        for (Page p : mPages) {
            dropPage(p);
        }
        mRendered = null;
        mPages.clear();
        mVersion++;
        mScrim.setVisibility(View.GONE);
        mBody.removeAllViews();
        applyLayout();
        if (wasDialog) {
            dialogClosed();
        }
    }

    private void dialogClosed() {
        Runnable r = mOnClosed;
        mOnClosed = null;
        if (r != null) {
            r.run();
        }
    }

    private void goBackInternal(boolean user) {
        if (mPages.isEmpty()) {
            hideAll();
            return;
        }
        boolean wasDialog = isOpen();
        Page gone = mPages.remove(mPages.size() - 1);
        dropPage(gone);
        if (gone == mRendered) {
            mRendered = null;
        }
        mVersion++;
        if (mPages.isEmpty()) {
            mScrim.setVisibility(View.GONE);
            mBody.removeAllViews();
            applyLayout();
            if (wasDialog) {
                dialogClosed();
            }
            return;
        }
        if (wasDialog && !isOpen()) {
            dialogClosed();
        }
        render();
    }

    private static boolean isList(OptionCategory c) {
        return c.type == OptionCategory.TYPE_RADIO_LIST || c.type == OptionCategory.TYPE_CHECKBOX_LIST
                || c.type == OptionCategory.TYPE_STRING_LIST || c.type == OptionCategory.TYPE_LONG_TEXT;
    }

    private void render() {
        if (mRendered != null) {
            mRendered.scrollY = mScroll.getScrollY();
        }
        mBody.removeAllViews();
        mRendered = null;
        if (mPages.isEmpty()) {
            return;
        }
        Page p = mPages.get(mPages.size() - 1);
        mRendered = p;
        applyLayout();
        mTitle.setText(p.title != null ? p.title : "");
        mBack.setVisibility(mPages.size() > 1 ? View.VISIBLE : View.INVISIBLE);
        if (p.isComments()) {
            renderComments(p);
            final int y = p.scrollY;
            mScroll.post(() -> mScroll.scrollTo(0, y));
            return;
        }
        if (p.kind == PAGE_ACTIONS) {
            renderActions();
        } else if (p.category != null) {
            renderItems(p.category, p.kind == PAGE_CATEGORY);
        } else if (p.categories != null) {
            for (OptionCategory c : p.categories) {
                renderCategory(c);
            }
        }
        mScroll.scrollTo(0, 0);
    }

    // ---- comments (opened from this screen: shown here, not on the main screen)

    /** Comments text on the second screen: as big as the main screen's comments (measured on the car: ~36 px). */
    private static final float CM = 1.9f;

    private void renderComments(Page p) {
        if (p.commentsBox == null) {
            buildComments(p);
        } else if (p.loading && p.group != null) {
            p.loading = false; // a reply page took over the loading: tap "ดูเพิ่ม" / scroll to go on
            updateFooter(p);
        }
        ViewGroup parent = (ViewGroup) p.commentsBox.getParent();
        if (parent != null) {
            parent.removeView(p.commentsBox);
        }
        mBody.addView(p.commentsBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void buildComments(Page p) {
        LinearLayout box = new LinearLayout(mCtx);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView footer = text("กำลังโหลด…", 19 * CM, 0xFFAAAAAA);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(18), 0, dp(18));
        footer.setOnClickListener(v -> loadMore(p));
        box.addView(footer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        p.commentsBox = box;
        p.commentsFooter = footer;
        OptionItem item = p.category.options != null && !p.category.options.isEmpty() ? p.category.options.get(0) : null;
        CommentsReceiver receiver = item != null ? item.getCommentsReceiver() : null;
        if (receiver == null) {
            footer.setText("ไม่มีความคิดเห็น");
            return;
        }
        p.receiver = receiver;
        p.loading = true;
        receiver.setCallback(new CommentsReceiver.Callback() {
            @Override
            public void onCommentGroup(CommentGroup group) {
                mHandler.post(() -> addGroup(p, group));
            }

            @Override
            public void onBackup(CommentsReceiver.Backup backup) {
                mHandler.post(() -> {
                    if (backup instanceof com.liskovsoft.smartyoutubetv2.tv.ui.dialogs.other.CommentsPreferenceDialogFragment.CommentsBackup) {
                        com.liskovsoft.smartyoutubetv2.tv.ui.dialogs.other.CommentsPreferenceDialogFragment.CommentsBackup b =
                                (com.liskovsoft.smartyoutubetv2.tv.ui.dialogs.other.CommentsPreferenceDialogFragment.CommentsBackup) backup;
                        p.loading = false;
                        for (CommentItem c : b.comments()) {
                            addComment(p, c);
                        }
                        p.group = b.currentGroup;
                        updateFooter(p);
                    } else {
                        addGroup(p, null);
                    }
                });
            }

            @Override
            public void onSync(CommentItem c) {
                mHandler.post(() -> syncComment(p, c));
            }
        });
        receiver.onStart();
    }

    private void addGroup(Page p, CommentGroup group) {
        if (p.receiver == null) {
            return; // the page was closed
        }
        p.loading = false;
        if (group != null && group.getComments() != null) {
            for (CommentItem c : group.getComments()) {
                addComment(p, c);
            }
            p.group = group;
        }
        updateFooter(p);
        // a short list that can go on (e.g. a few replies): load the rest right away
        if (group != null && p.comments.size() <= 10 && group.getNextCommentsKey() != null) {
            loadMore(p);
        }
    }

    private void addComment(Page p, CommentItem c) {
        if (c == null || (c.getMessage() == null && c.getAuthorName() == null)) {
            return;
        }
        p.comments.add(c);
        p.commentsBox.addView(commentRow(p, c), p.commentsBox.getChildCount() - 1); // the footer stays last
    }

    private void syncComment(Page p, CommentItem c) {
        if (c == null || c.getId() == null || p.commentsBox == null) {
            return;
        }
        for (int i = 0; i < p.comments.size(); i++) {
            if (c.getId().equals(p.comments.get(i).getId())) {
                p.comments.set(i, c);
                p.commentsBox.removeViewAt(i);
                p.commentsBox.addView(commentRow(p, c), i);
                return;
            }
        }
    }

    private void updateFooter(Page p) {
        TextView f = p.commentsFooter;
        if (f == null) {
            return;
        }
        boolean more = p.group != null && p.group.getNextCommentsKey() != null;
        if (p.loading) {
            f.setText("กำลังโหลด…");
            f.setVisibility(View.VISIBLE);
        } else if (more) {
            f.setText("ดูเพิ่ม  ⌄");
            f.setVisibility(View.VISIBLE);
        } else if (p.comments.isEmpty()) {
            f.setText("ไม่มีความคิดเห็น");
            f.setVisibility(View.VISIBLE);
        } else {
            f.setVisibility(View.GONE);
        }
    }

    private void loadMore(Page p) {
        if (p.loading || p.receiver == null || p.group == null || p.group.getNextCommentsKey() == null) {
            return;
        }
        p.loading = true;
        updateFooter(p);
        p.receiver.onLoadMore(p.group);
    }

    /** Scrolled near the end of the comments: load the next ones. */
    private void onScrolled() {
        Page p = mRendered;
        if (p == null || !p.isComments() || mScroll.getChildCount() == 0) {
            return;
        }
        int left = mScroll.getChildAt(0).getBottom() - (mScroll.getScrollY() + mScroll.getHeight());
        if (left < dp(500)) {
            loadMore(p);
        }
    }

    private View commentRow(Page p, CommentItem c) {
        LinearLayout r = new LinearLayout(mCtx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(dp(10), dp(12 * CM), dp(10), dp(12 * CM));
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        GradientDrawable pressed = new GradientDrawable();
        pressed.setCornerRadius(dp(10));
        pressed.setColor(0x33FFFFFF);
        s.addState(new int[] {android.R.attr.state_pressed}, pressed);
        r.setBackground(s);

        ImageView avatar = new ImageView(mCtx);
        GradientDrawable ph = new GradientDrawable();
        ph.setShape(GradientDrawable.OVAL);
        ph.setColor(0xFF3A3F4F);
        avatar.setBackground(ph);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(40 * CM), dp(40 * CM));
        alp.rightMargin = dp(14 * CM);
        r.addView(avatar, alp);
        if (c.getAuthorPhoto() != null) {
            try {
                com.bumptech.glide.Glide.with(mCtx.getApplicationContext()).load(c.getAuthorPhoto()).circleCrop().into(avatar);
            } catch (Throwable ignored) {
            }
        }

        LinearLayout texts = new LinearLayout(mCtx);
        texts.setOrientation(LinearLayout.VERTICAL);
        StringBuilder head = new StringBuilder();
        appendPart(head, c.getAuthorName());
        appendPart(head, c.getPublishedDate());
        appendPart(head, c.getLikeCount() != null ? "👍 " + c.getLikeCount() : null);
        appendPart(head, c.isLiked() ? "คุณถูกใจแล้ว" : null);
        TextView h = text(head, 18 * CM, 0xFFB8BCC8);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(h);
        if (c.getMessage() != null) {
            TextView m = text(c.getMessage(), 19 * CM, Color.WHITE);
            m.setPadding(0, dp(4 * CM), 0, 0);
            m.setLineSpacing(0, 1.1f);
            texts.addView(m);
        }
        boolean replies = !c.isEmpty() && c.getNestedCommentsKey() != null;
        if (replies) {
            TextView rp = text("💬 " + (c.getReplyCount() != null ? c.getReplyCount() : "ดูการตอบกลับ"), 17 * CM, 0xFF6EA8FF);
            rp.setPadding(0, dp(6 * CM), 0, 0);
            texts.addView(rp);
        }
        r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        r.setOnClickListener(v -> {
            if (replies && p.receiver != null) {
                p.receiver.onCommentClicked(c); // the replies open as a new page here
            }
        });
        r.setOnLongClickListener(v -> {
            if (p.receiver != null && c.getNestedCommentsKey() != null) {
                p.receiver.onCommentLongClicked(c); // like / unlike
            }
            return true;
        });
        return r;
    }

    private static void appendPart(StringBuilder sb, CharSequence part) {
        if (part == null || part.length() == 0) {
            return;
        }
        if (sb.length() > 0) {
            sb.append("  •  ");
        }
        sb.append(part);
    }

    // the main screen's player buttons as big tiles
    private void renderActions() {
        List<Action> actions = new ArrayList<>();
        for (Action a : mHost.actions()) {
            if (a.getId() != R.id.action_pip) { // picture-in-picture makes no sense on the second screen
                actions.add(a);
            }
        }
        if (actions.isEmpty()) {
            mBody.addView(text("ยังไม่มีปุ่ม (รอวิดีโอเริ่มเล่นก่อน)", 18, 0xFFAAAAAA));
            return;
        }
        int perRow = 4;
        LinearLayout row = null;
        for (int i = 0; i < actions.size(); i++) {
            if (i % perRow == 0) {
                row = new LinearLayout(mCtx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                mBody.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            row.addView(tile(actions.get(i)), new LinearLayout.LayoutParams(0, dp(124), 1));
        }
        for (int i = actions.size() % perRow; i != 0 && i < perRow; i++) {
            row.addView(new View(mCtx), new LinearLayout.LayoutParams(0, dp(124), 1));
        }
    }

    private View tile(Action a) {
        LinearLayout t = new LinearLayout(mCtx);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6), dp(8), dp(6), dp(8));
        boolean on = a instanceof PlaybackControlsRow.MultiAction && ((PlaybackControlsRow.MultiAction) a).getIndex() == 1
                && a instanceof com.liskovsoft.smartyoutubetv2.tv.ui.playback.actions.TwoStateAction;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(on ? 0x553D7BFF : 0x22FFFFFF);
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        GradientDrawable pressed = new GradientDrawable();
        pressed.setCornerRadius(dp(14));
        pressed.setColor(0x55FFFFFF);
        s.addState(new int[] {android.R.attr.state_pressed}, pressed);
        s.addState(new int[] {}, bg);
        t.setBackground(s);
        ImageView icon = new ImageView(mCtx);
        Drawable d = a.getIcon();
        if (d != null && d.getConstantState() != null) {
            icon.setImageDrawable(d.getConstantState().newDrawable(mCtx.getResources()).mutate());
        } else {
            icon.setImageDrawable(d);
        }
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        t.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
        CharSequence label = a.getLabel1();
        if (label == null || label.length() == 0) {
            label = a.getLabel2();
        }
        TextView l = text(label != null ? label : "", 15, Color.WHITE);
        l.setGravity(Gravity.CENTER);
        l.setMaxLines(2);
        l.setPadding(0, dp(6), 0, 0);
        t.addView(l);
        LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        FrameLayout box = new FrameLayout(mCtx);
        box.setPadding(dp(5), dp(5), dp(5), dp(5));
        box.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        t.setOnClickListener(v -> onActionClicked(a, false));
        t.setOnLongClickListener(v -> {
            onActionClicked(a, true);
            return true;
        });
        return box;
    }

    /** A player button pressed in the second screen's controls (same handling as the tiles here). */
    void clickAction(Action a, boolean longClick) {
        onActionClicked(a, longClick);
    }

    private void onActionClicked(Action a, boolean longClick) {
        long id = a.getId();
        if (id == R.id.action_channel && !longClick) {
            hideAll();
            mHost.openChannel();
            return;
        }
        if (id == R.id.action_search && !longClick) {
            hideAll();
            mHost.openSearch();
            return;
        }
        int version = mVersion;
        CarState.armDialog(4_000); // a dialog it opens comes here, not to the main screen
        if (longClick) {
            mHost.longClick(a);
        } else {
            mHost.click(a);
        }
        // toggles (like, subscribe, repeat, ...) change their icon: refresh if still on this page
        mHandler.postDelayed(() -> {
            if (mVersion == version && isShown() && !mPages.isEmpty()
                    && mPages.get(mPages.size() - 1).kind == PAGE_ACTIONS) {
                render();
            }
        }, 400);
    }

    // a category inside a dialog with several categories
    private void renderCategory(OptionCategory c) {
        if (c.options == null || c.options.isEmpty()) {
            return;
        }
        if (c.type == OptionCategory.TYPE_SINGLE_SWITCH) {
            OptionItem item = c.options.get(0);
            mBody.addView(row((item.isSelected() ? "☑  " : "☐  ") + item.getTitle(), item.getDescription(), false,
                    () -> item.onSelect(!item.isSelected())));
        } else if (c.type == OptionCategory.TYPE_SINGLE_BUTTON) {
            OptionItem item = c.options.get(0);
            mBody.addView(row(item.getTitle(), item.getDescription(), false, () -> item.onSelect(true)));
        } else if (c.type == OptionCategory.TYPE_LONG_TEXT) {
            mBody.addView(text(c.title != null ? c.title : "", 18, 0xFFCCCCCC));
            mBody.addView(text(c.options.get(0).getTitle(), 18, Color.WHITE));
        } else {
            mBody.addView(row(c.title, selectedText(c), true, () -> {
                mPages.add(new Page(PAGE_CATEGORY, c.title, null, c));
                mVersion++;
                render();
            }));
        }
    }

    private static CharSequence selectedText(OptionCategory c) {
        if (c.type != OptionCategory.TYPE_RADIO_LIST && c.type != OptionCategory.TYPE_CHECKBOX_LIST) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (OptionItem o : c.options) {
            if (o.isSelected() && o.getTitle() != null) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(o.getTitle());
            }
        }
        return sb.length() > 0 ? sb : null;
    }

    // the items of one list
    private void renderItems(OptionCategory c, boolean subPage) {
        if (c.type == OptionCategory.TYPE_LONG_TEXT) {
            for (OptionItem o : c.options) {
                mBody.addView(text(o.getTitle(), 19, Color.WHITE));
            }
            return;
        }
        for (OptionItem o : c.options) {
            String mark = c.type == OptionCategory.TYPE_RADIO_LIST ? (o.isSelected() ? "◉  " : "○  ")
                    : c.type == OptionCategory.TYPE_CHECKBOX_LIST ? (o.isSelected() ? "☑  " : "☐  ") : "";
            mBody.addView(row(mark + (o.getTitle() != null ? o.getTitle() : ""), o.getDescription(), false, () -> {
                if (c.type == OptionCategory.TYPE_RADIO_LIST) {
                    for (OptionItem other : c.options) {
                        if (other != o) {
                            UiOptionItem.setChecked(other, false);
                        }
                    }
                    o.onSelect(true);
                } else if (c.type == OptionCategory.TYPE_CHECKBOX_LIST) {
                    boolean sel = !o.isSelected();
                    if (sel && o.getRadio() != null) {
                        for (OptionItem r : o.getRadio()) {
                            r.onSelect(false);
                        }
                    }
                    o.onSelect(sel);
                } else {
                    o.onSelect(true);
                }
            }, subPage && c.type == OptionCategory.TYPE_RADIO_LIST));
        }
    }

    private View row(CharSequence title, CharSequence sub, boolean arrow, Runnable click) {
        return row(title, sub, arrow, click, false);
    }

    /** @param popAfter radio pick inside a sub-list: go back to the dialog's main list (like the main screen) */
    private View row(CharSequence title, CharSequence sub, boolean arrow, Runnable click, boolean popAfter) {
        LinearLayout r = new LinearLayout(mCtx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(64));
        r.setPadding(dp(14), dp(10), dp(14), dp(10));
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        GradientDrawable pressed = new GradientDrawable();
        pressed.setCornerRadius(dp(10));
        pressed.setColor(0x33FFFFFF);
        s.addState(new int[] {android.R.attr.state_pressed}, pressed);
        r.setBackground(s);
        LinearLayout texts = new LinearLayout(mCtx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(title != null ? title : "", 20, Color.WHITE));
        if (sub != null && sub.length() > 0) {
            TextView st = text(sub, 16, 0xFFAAAAAA);
            st.setMaxLines(2);
            st.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(st);
        }
        r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (arrow) {
            r.addView(text("›", 28, 0xFFAAAAAA));
        }
        r.setOnClickListener(v -> {
            int version = mVersion;
            click.run();
            if (mVersion != version || !isShown()) {
                return; // a new dialog page was opened, or the dialog was closed by the app
            }
            if (popAfter) {
                mPages.remove(mPages.size() - 1);
                mVersion++;
            }
            render();
        });
        return r;
    }

    private TextView text(CharSequence s, float sizeDp, int color) {
        TextView t = new TextView(mCtx);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(sizeDp));
        return t;
    }
}
