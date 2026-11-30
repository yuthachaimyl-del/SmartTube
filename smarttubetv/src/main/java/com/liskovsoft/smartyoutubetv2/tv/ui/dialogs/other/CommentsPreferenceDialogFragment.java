package com.liskovsoft.smartyoutubetv2.tv.ui.dialogs.other;

import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.DialogPreference;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.liskovsoft.mediaserviceinterfaces.data.CommentGroup;
import com.liskovsoft.mediaserviceinterfaces.data.CommentItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.CommentsReceiver;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.CommentsReceiver.Backup;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.CommentsReceiver.Callback;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.preference.LeanbackPreferenceDialogFragment;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.chat.ChatItemMessage;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.chat.CommentRow;
import com.liskovsoft.smartyoutubetv2.tv.util.ViewUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * Comments dialog. Car build: a plain list (picture, name • date • likes, text, replies), the same look and
 * size as the second screen's comments, instead of chat bubbles.
 */
public class CommentsPreferenceDialogFragment extends LeanbackPreferenceDialogFragment {
    private boolean mIsTransparent;
    private CommentsReceiver mCommentsReceiver;
    private CharSequence mDialogTitle;
    private CommentGroup mCurrentGroup;
    private final List<CommentItem> mItems = new ArrayList<>();
    private boolean mStarted;
    private boolean mLoading;
    private int mFirstVisible;
    private Adapter mAdapter;
    private RecyclerView mList;
    private Context mAppContext;

    public static class CommentsBackup implements Backup {
        public CommentsBackup(List<ChatItemMessage> backupMessages, ChatItemMessage focusedMessage, CommentGroup currentGroup) {
            this.backupMessages = backupMessages;
            this.focusedMessage = focusedMessage;
            this.currentGroup = currentGroup;
        }

        /** Car build: the comments in the order they came. */
        public List<CommentItem> comments() {
            List<CommentItem> out = new ArrayList<>();
            if (backupMessages != null) {
                for (int i = backupMessages.size() - 1; i >= 0; i--) {
                    ChatItemMessage m = backupMessages.get(i);
                    if (m != null && m.getCommentItem() != null) {
                        out.add(m.getCommentItem());
                    }
                }
            }
            return out;
        }

        public final List<ChatItemMessage> backupMessages;
        public final ChatItemMessage focusedMessage;
        public final CommentGroup currentGroup;
    }

    public static CommentsPreferenceDialogFragment newInstance(CommentsReceiver commentsReceiver, String key) {
        final Bundle args = new Bundle(1);
        args.putString(ARG_KEY, key);

        final CommentsPreferenceDialogFragment
                fragment = new CommentsPreferenceDialogFragment();
        fragment.setArguments(args);
        fragment.mCommentsReceiver = commentsReceiver;

        return fragment;
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (savedInstanceState == null) {
            final DialogPreference preference = getPreference();
            mDialogTitle = preference.getDialogTitle();
        }
    }

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        final View view = inflater.inflate(R.layout.chat_preference_fragment, container,
                false);
        mAppContext = view.getContext().getApplicationContext();

        // Car build: no clip title above the comments - more room for the comments themselves
        View titleBox = view.findViewById(R.id.decor_title_container);
        if (titleBox != null) {
            titleBox.setVisibility(View.GONE);
        }
        // the video takes the part of the window beside this list, whatever the window's shape
        view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.post(() -> placeVideo(v)));

        // the chat bubbles list -> a plain list of comment rows (same as the second screen)
        View bubbles = view.findViewById(R.id.messagesList);
        ViewGroup parent = (ViewGroup) bubbles.getParent();
        int index = parent.indexOfChild(bubbles);
        parent.removeView(bubbles);
        mList = new RecyclerView(view.getContext());
        mList.setLayoutManager(new LinearLayoutManager(view.getContext()));
        mList.setPadding(px(6), px(4), px(6), px(4));
        mList.setClipToPadding(false);
        mAdapter = new Adapter();
        mList.setAdapter(mAdapter);
        parent.addView(mList, index, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        mList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
                if (lm != null && lm.findLastVisibleItemPosition() >= mAdapter.getItemCount() - 4) {
                    loadMore();
                }
            }
        });

        if (mCommentsReceiver == null) {
            return view;
        }

        mCommentsReceiver.setCallback(new Callback() {
            @Override
            public void onCommentGroup(CommentGroup commentGroup) {
                mLoading = false;
                if (commentGroup != null && commentGroup.getComments() != null) {
                    for (CommentItem c : commentGroup.getComments()) {
                        if (c != null && (c.getMessage() != null || c.getAuthorName() != null)) {
                            mItems.add(c);
                        }
                    }
                    mCurrentGroup = commentGroup;
                }
                mAdapter.notifyDataSetChanged();
                // a short list that can go on (e.g. a few replies): load the rest right away
                if (mItems.size() <= 10 && mCurrentGroup != null && mCurrentGroup.getNextCommentsKey() != null) {
                    loadMore();
                }
            }

            @Override
            public void onBackup(Backup backup) {
                mLoading = false;
                if (backup instanceof CommentsBackup) {
                    CommentsBackup b = (CommentsBackup) backup;
                    mItems.clear();
                    mItems.addAll(b.comments());
                    mCurrentGroup = b.currentGroup;
                    int pos = 0;
                    if (b.focusedMessage != null && b.focusedMessage.getCommentItem() != null) {
                        pos = Math.max(0, mItems.indexOf(b.focusedMessage.getCommentItem()));
                    }
                    mAdapter.notifyDataSetChanged();
                    mList.scrollToPosition(pos);
                } else {
                    mAdapter.notifyDataSetChanged();
                }
            }

            @Override
            public void onSync(CommentItem commentItem) {
                if (commentItem == null || commentItem.getId() == null) {
                    return;
                }
                for (int i = 0; i < mItems.size(); i++) {
                    if (commentItem.getId().equals(mItems.get(i).getId())) {
                        mItems.set(i, commentItem);
                        mAdapter.notifyItemChanged(i);
                        return;
                    }
                }
            }
        });

        if (!mStarted) {
            mStarted = true;
            mLoading = true;
            mCommentsReceiver.onStart();
        } else {
            mAdapter.notifyDataSetChanged();
            mList.scrollToPosition(mFirstVisible);
        }

        if (mIsTransparent) {
            // Enable transparent shadow outline on parent (R.id.settings_preference_fragment_container)
            ViewUtil.enableTransparentDialog(getActivity(), getParentFragment().getView());
            // Enable transparency on child fragment itself (isn't attached to parent yet)
            ViewUtil.enableTransparentDialog(getActivity(), view);
        }

        if (PlayerTweaksData.instance(getActivity()).isCommentsPlacedLeft()) {
            ViewUtil.enableLeftDialog(getActivity(), container);
        }

        return view;
    }

    private int mPlacedLeft = -1, mPlacedRight = -1;

    private void placeVideo(View pane) {
        View root = pane.getRootView();
        if (root == null || root.getWidth() <= 0 || pane.getWidth() <= 0 || !pane.isAttachedToWindow()) {
            return;
        }
        // a narrow window (split screen): the list takes a bit over half, the video keeps the rest
        View box = root.findViewById(R.id.settings_preference_fragment_container);
        if (box != null && box.getWidth() > root.getWidth() * 0.6f && box.getLayoutParams() != null) {
            ViewGroup.LayoutParams lp = box.getLayoutParams();
            lp.width = Math.round(root.getWidth() * 0.56f);
            box.setLayoutParams(lp);
            return; // laid out again -> comes back here
        }
        int[] loc = new int[2];
        pane.getLocationInWindow(loc);
        int left = loc[0], right = loc[0] + pane.getWidth(), w = root.getWidth(), h = root.getHeight();
        if (left == mPlacedLeft && right == mPlacedRight) {
            return;
        }
        mPlacedLeft = left;
        mPlacedRight = right;
        android.graphics.Rect area = left >= w - right ? new android.graphics.Rect(0, 0, left, h)
                : new android.graphics.Rect(right, 0, w, h);
        if (area.width() > w / 5) {
            com.liskovsoft.smartyoutubetv2.common.car.CarState.setMainVideoArea(area);
        }
    }

    private void loadMore() {
        if (mLoading || mCommentsReceiver == null || mCurrentGroup == null || mCurrentGroup.getNextCommentsKey() == null) {
            return;
        }
        mLoading = true;
        if (mList != null) {
            mList.post(() -> mAdapter.notifyItemChanged(mItems.size())); // the footer: loading
        }
        mCommentsReceiver.onLoadMore(mCurrentGroup);
    }

    private static int px(float v) {
        return Math.round(v * CommentRow.UNIT_PX);
    }

    public void enableTransparent(boolean enable) {
        mIsTransparent = enable;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (mList != null && mList.getLayoutManager() instanceof LinearLayoutManager) {
            mFirstVisible = Math.max(0, ((LinearLayoutManager) mList.getLayoutManager()).findFirstVisibleItemPosition());
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (mCommentsReceiver != null && !mItems.isEmpty() && mAppContext != null) {
            // same backup as before: messages newest-first, so CommentsBackup.comments() gives them in order
            List<ChatItemMessage> messages = new ArrayList<>();
            for (int i = mItems.size() - 1; i >= 0; i--) {
                messages.add(ChatItemMessage.from(mAppContext, mItems.get(i)));
            }
            int f = Math.min(Math.max(0, mFirstVisible), mItems.size() - 1);
            ChatItemMessage focused = messages.get(mItems.size() - 1 - f);
            mCommentsReceiver.onFinish(new CommentsBackup(messages, focused, mCurrentGroup));
        }
    }

    private static final int TYPE_ROW = 0;
    private static final int TYPE_FOOTER = 1;

    private final class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override
        public int getItemViewType(int position) {
            return position < mItems.size() ? TYPE_ROW : TYPE_FOOTER;
        }

        @Override
        public int getItemCount() {
            return mItems.size() + 1;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            if (viewType == TYPE_ROW) {
                CommentRow row = new CommentRow(parent.getContext(), CommentRow.UNIT_PX);
                row.view().setTag(row);
                row.view().setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                return new RecyclerView.ViewHolder(row.view()) { };
            }
            TextView t = new TextView(parent.getContext());
            t.setTextColor(0xFFAAAAAA);
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(19));
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, px(18), 0, px(18));
            t.setFocusable(true);
            t.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            t.setOnClickListener(v -> loadMore());
            return new RecyclerView.ViewHolder(t) { };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (getItemViewType(position) == TYPE_FOOTER) {
                TextView t = (TextView) holder.itemView;
                boolean more = mCurrentGroup != null && mCurrentGroup.getNextCommentsKey() != null;
                if (mLoading) {
                    t.setText("กำลังโหลด…");
                } else if (more) {
                    t.setText("ดูเพิ่ม  ⌄");
                } else if (mItems.isEmpty()) {
                    t.setText("ไม่มีความคิดเห็น");
                } else {
                    t.setText("");
                }
                return;
            }
            CommentItem c = mItems.get(position);
            CommentRow row = (CommentRow) holder.itemView.getTag();
            boolean replies = row.bind(c);
            holder.itemView.setOnClickListener(v -> {
                if (replies && mCommentsReceiver != null) {
                    mCommentsReceiver.onCommentClicked(c);
                }
            });
            holder.itemView.setOnLongClickListener(v -> {
                if (mCommentsReceiver != null && c.getNestedCommentsKey() != null) {
                    mCommentsReceiver.onCommentLongClicked(c);
                }
                return true;
            });
        }
    }
}
