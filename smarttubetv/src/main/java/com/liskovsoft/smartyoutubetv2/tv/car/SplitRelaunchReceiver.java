package com.liskovsoft.smartyoutubetv2.tv.car;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.util.Log;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;

import java.util.List;

/**
 * PiloTube (car): PilotCar sends an ordered broadcast before it reopens the app in another split pane
 * (extras l/t/r/b = new bounds). Result data: "same" = already there, a watch URL (with time) to resume,
 * "" = nothing playing, "none" = app not running. The app's tasks are closed so the relaunch starts clean.
 */
public class SplitRelaunchReceiver extends BroadcastReceiver {
    public static final String ACTION = "org.smarttube.car.SPLIT_RELAUNCH";
    private static final String TAG = "PiloSplit";

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            Rect target = new Rect(intent.getIntExtra("l", 0), intent.getIntExtra("t", 0),
                    intent.getIntExtra("r", 0), intent.getIntExtra("b", 0));
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.AppTask> tasks = am != null ? am.getAppTasks() : null;
            if (tasks == null || tasks.isEmpty()) {
                setResultData("none");
                return;
            }

            PlaybackPresenter playback = PlaybackPresenter.instance(context);
            Activity activity = playback.getActivity();
            if (activity != null && !activity.isFinishing() && Build.VERSION.SDK_INT >= 30) {
                Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
                if (Math.abs(bounds.left - target.left) < 12 && Math.abs(bounds.right - target.right) < 12) {
                    setResultData("same");
                    return;
                }
            }

            String url = "";
            Video video = playback.getVideo();
            if (video != null && video.videoId != null && playback.getPlayer() != null) {
                url = "https://www.youtube.com/watch?v=" + video.videoId + "&t=" + Math.max(0L, playback.getPlayer().getPositionMs() / 1000);
            }
            Log.i(TAG, "relaunch at " + target + " with " + url);
            setResultData(url);

            for (ActivityManager.AppTask task : tasks) {
                try {
                    task.finishAndRemoveTask();
                } catch (Exception ignored) {
                    // the task may already be gone
                }
            }
        } catch (Throwable e) {
            Log.e(TAG, "relaunch failed", e);
            setResultData("none");
        }
    }
}
