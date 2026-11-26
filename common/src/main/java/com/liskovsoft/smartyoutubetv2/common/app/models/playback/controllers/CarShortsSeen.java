package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * PiloTube (car): Shorts already played, so going on to the next Short skips the ones seen before.
 * Keeps the last {@link #MAX} ids in prefs "pilotube_car" (survives a restart of the head unit).
 */
final class CarShortsSeen {
    private static final String PREFS = "pilotube_car";
    private static final String KEY = "shorts_seen";
    private static final int MAX = 1000;
    private static Set<String> sSeen;

    private CarShortsSeen() {
    }

    private static synchronized Set<String> load(Context context) {
        if (sSeen == null) {
            sSeen = new LinkedHashSet<>();
            String data = prefs(context).getString(KEY, null);
            if (!TextUtils.isEmpty(data)) {
                for (String id : data.split(",")) {
                    if (!id.isEmpty()) {
                        sSeen.add(id);
                    }
                }
            }
        }
        return sSeen;
    }

    static synchronized boolean isSeen(Context context, String videoId) {
        return context != null && videoId != null && load(context).contains(videoId);
    }

    static synchronized void markSeen(Context context, String videoId) {
        if (context == null || videoId == null) {
            return;
        }
        Set<String> seen = load(context);
        seen.remove(videoId); // re-add at the end (newest)
        seen.add(videoId);
        if (seen.size() > MAX) {
            List<String> all = new ArrayList<>(seen);
            seen.clear();
            seen.addAll(all.subList(all.size() - MAX, all.size()));
        }
        prefs(context).edit().putString(KEY, TextUtils.join(",", seen)).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
