package com.openlocal.office.core;

/** An app-owned, seekable original must never fall back to a cache copy. */
final class FgMediaOriginalPolicy {
    private FgMediaOriginalPolicy(){}
    static boolean keepsOriginal(String app,String scheme,String authority){
        return "content".equals(scheme)&&
            ((app+".library").equals(authority)||(app+".generated-content").equals(authority));
    }
}
