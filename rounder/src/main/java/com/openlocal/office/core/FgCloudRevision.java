package com.openlocal.office.core;

/** TeraBox listings report Unix seconds; indexed metadata stores milliseconds.
 * Existing playback and preview records may contain either historical unit.
 * Only plausible modern Unix-second values are interpreted as legacy seconds.
 */
public final class FgCloudRevision {
    private FgCloudRevision(){}
    public static long fromProviderSeconds(long seconds){
        return seconds>0 && seconds<=Long.MAX_VALUE/1000L ? seconds*1000L : 0L;
    }
    public static long canonicalMillis(long value){
        return value>=1_000_000_000L && value<100_000_000_000L ? fromProviderSeconds(value):value;
    }
    public static boolean matchesProviderSeconds(long seconds,long persisted){
        return seconds==0 || persisted==0 ||
            (seconds>0&&persisted>0&&(persisted==seconds||persisted==fromProviderSeconds(seconds)));
    }
}
