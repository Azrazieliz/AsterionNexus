package com.openlocal.office.core;

import java.util.ArrayList;
import java.util.List;

/** Video types accepted by the TeraBox browser and its retained filename search. */
final class FgTeraboxVideoFormats {
    private static final String[][] TYPES = {
        {".mp4", "video/mp4"}, {".webm", "video/webm"}, {".mkv", "video/x-matroska"},
        {".mov", "video/quicktime"}, {".m4v", "video/mp4"}, {".avi", "video/x-msvideo"},
        {".mpg", "video/mpeg"}, {".mpeg", "video/mpeg"},
    };
    private FgTeraboxVideoFormats() {}

    static String mime(String lowerName) {
        for (String[] type : TYPES) if (lowerName.endsWith(type[0])) return type[1];
        return null;
    }

    static String retainedSearchFilter(List<String> args) {
        // The retained name is already Locale.ROOT lowercase, like mime's
        // input. Legacy catalogues stored some valid videos as kind='file'.
        // Filter using the same suffixes before sorting and paging, keeping
        // directory navigation and leaving every stored observation intact.
        List<String> conditions = new ArrayList<>();
        conditions.add("o.folder=1");
        for (String[] type : TYPES) {
            conditions.add("o.needle GLOB ?");
            args.add("*" + type[0]);
        }
        return "(" + String.join(" OR ", conditions) + ")";
    }
}
