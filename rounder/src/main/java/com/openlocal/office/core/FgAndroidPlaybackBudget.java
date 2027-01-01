package com.openlocal.office.core;

import android.app.ActivityManager;
import android.content.Context;

/** Read actual heap and device memory at player construction. */
final class FgAndroidPlaybackBudget {
    private FgAndroidPlaybackBudget() {}
    static int targetBytes(Context context, boolean preview) {
        Runtime runtime = Runtime.getRuntime();
        long available = 0L, threshold = 0L;
        ActivityManager manager = (ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
        if (manager != null) {
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            manager.getMemoryInfo(info);
            available = info.availMem;
            threshold = info.threshold;
        }
        return FgPlaybackMemoryBudget.targetBytes(runtime.maxMemory(), runtime.totalMemory(),
                runtime.freeMemory(), available, threshold, preview);
    }
}
