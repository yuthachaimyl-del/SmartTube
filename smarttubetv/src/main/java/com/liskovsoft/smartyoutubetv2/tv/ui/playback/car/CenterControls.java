package com.liskovsoft.smartyoutubetv2.tv.ui.playback.car;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.exoplayer2.SimpleExoPlayer;

/**
 * Car build: YouTube-app style round buttons shown with the player controls:
 * previous video, back 10 s, play/pause, forward 10 s, next video. Big enough for a finger.
 * They sit at the very bottom of the screen (easier to reach in the car than the middle or the top):
 * inside the player controls row, under its two rows of small buttons (car_center_controls_dock).
 */
public final class CenterControls {
    public interface Host {
        boolean isControlsShown();
        SimpleExoPlayer getPlayer();
        void onUserAction(); // keep the controls on screen a bit longer
        void onSync();       // called a few times a second (auto-hide of the floating buttons)
    }

    private static final long SEEK_MS = 10_000;
    private static final int SMALL_DP = 76, BIG_DP = 96, BUTTON_GAP_DP = 22;
    private static final int BAR_TOP_GAP_DP = 6, ROW_BOTTOM_GAP_DP = 2;

    private final Activity mActivity;
    private final ViewGroup mRoot;
    private final Host mHost;
    private final LinearLayout mBar;
    private final TextView mPlayPause;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mStopped;

    private final Runnable mSync = new Runnable() {
        @Override
        public void run() {
            if (mStopped) {
                return;
            }
            sync();
            mHandler.postDelayed(this, 250);
        }
    };

    public CenterControls(Activity activity, ViewGroup root, Host host) {
        mActivity = activity;
        mRoot = root;
        mHost = host;
        mBar = new LinearLayout(activity);
        mBar.setOrientation(LinearLayout.HORIZONTAL);
        mBar.setGravity(Gravity.CENTER);
        mBar.addView(button("|◀◀", SMALL_DP, v -> sendKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)));
        mBar.addView(button("↺ 10", SMALL_DP, v -> seekBy(-SEEK_MS)));
        mPlayPause = button("❚❚", BIG_DP, v -> playPause());
        mBar.addView(mPlayPause);
        mBar.addView(button("10 ↻", SMALL_DP, v -> seekBy(SEEK_MS)));
        mBar.addView(button("▶▶|", SMALL_DP, v -> next()));
        // the bar is put into the player controls row as soon as that row is on screen (see dock())
    }

    /**
     * Puts the bar into the bottom of the player controls row (the row is created late and can be created again).
     * In a narrow split-screen pane the bar is scaled down to fit.
     */
    private void dock() {
        View dock = mRoot.findViewById(com.liskovsoft.smartyoutubetv2.tv.R.id.car_center_controls_dock);
        if (!(dock instanceof ViewGroup)) {
            return;
        }
        if (mBar.getParent() != dock) {
            if (mBar.getParent() instanceof ViewGroup) {
                ((ViewGroup) mBar.getParent()).removeView(mBar);
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(BAR_TOP_GAP_DP);
            ((ViewGroup) dock).addView(mBar, lp);
            // the row keeps a gap under its small buttons: not needed under the big ones, they go as low as they can
            View row = (View) dock.getParent();
            if (row != null) {
                row.setPadding(row.getPaddingLeft(), row.getPaddingTop(), row.getPaddingRight(), dp(ROW_BOTTOM_GAP_DP));
            }
        }
        int room = dock.getWidth() - dp(12);
        int need = dp(4 * (SMALL_DP + 2 * BUTTON_GAP_DP) + BIG_DP + 2 * BUTTON_GAP_DP);
        float scale = room > 0 && need > room ? Math.max(0.5f, room / (float) need) : 1f;
        if (mBar.getWidth() > 0) {
            mBar.setPivotX(mBar.getWidth() / 2f);
            mBar.setPivotY(mBar.getHeight() / 2f);
        }
        if (Math.abs(mBar.getScaleX() - scale) > 0.01f) {
            mBar.setScaleX(scale);
            mBar.setScaleY(scale);
        }
    }

    private int dp(float v) {
        return Math.round(v * mActivity.getResources().getDisplayMetrics().density);
    }

    private TextView button(String text, int sizeDp, View.OnClickListener click) {
        TextView b = new TextView(mActivity);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(sizeDp * 0.32f));
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x88000000);
        bg.setStroke(dp(1.5f), 0x66FFFFFF);
        b.setBackground(bg);
        b.setFocusable(false);
        b.setOnClickListener(v -> {
            click.onClick(v);
            mHost.onUserAction();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        lp.leftMargin = lp.rightMargin = dp(BUTTON_GAP_DP);
        b.setLayoutParams(lp);
        return b;
    }

    public void start() {
        mStopped = false;
        mHandler.removeCallbacks(mSync);
        mHandler.post(mSync);
    }

    public void stop() {
        mStopped = true;
        mHandler.removeCallbacks(mSync);
    }

    private void sync() {
        mHost.onSync();
        // second-screen mode: the main screen is the remote, keep the controls on screen
        boolean keep = DualScreen.isActive();
        com.liskovsoft.smartyoutubetv2.common.car.CarState.sKeepControls = keep;
        if (keep && !mHost.isControlsShown() && mHost.getPlayer() != null) {
            mHost.onUserAction();
        }
        boolean show = mHost.isControlsShown() && mHost.getPlayer() != null;
        if (show) {
            dock(); // part of the controls row: shown, hidden and scrolled away together with it
            mPlayPause.setText(mHost.getPlayer().getPlayWhenReady() ? "❚❚" : "▶");
        }
    }

    private void seekBy(long deltaMs) {
        SimpleExoPlayer p = mHost.getPlayer();
        if (p == null) {
            return;
        }
        long dur = p.getDuration();
        long pos = Math.max(0, p.getCurrentPosition() + deltaMs);
        if (dur > 0) {
            pos = Math.min(pos, dur - 1000);
        }
        p.seekTo(pos);
    }

    private void playPause() {
        sendKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
    }

    private void next() {
        sendKey(KeyEvent.KEYCODE_MEDIA_NEXT);
    }

    private void sendKey(int code) {
        mActivity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        mActivity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }
}
