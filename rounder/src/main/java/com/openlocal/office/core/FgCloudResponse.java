package com.openlocal.office.core;

/** Only response metadata: never authorizes or relaxes a selected read. */
final class FgCloudResponse {
    enum Action { VALIDATE, DEFER, REFRESH_LINK, RETRY_ROUTE }

    private FgCloudResponse() {}

    private static boolean transientEdge(int status) {
        return status==502||status==503||status==504;
    }

    static boolean hasCooldown(int status,String retryAfter) {
        return status==429||(transientEdge(status)&&retryAfter!=null);
    }

    static Action beforeBody(int status,String retryAfter,boolean firstAttempt,boolean exact) {
        // Retry-After wins even on the last allowed local attempt and on
        // older unpinned reads. It changes no file or account permissions.
        if(hasCooldown(status,retryAfter))return Action.DEFER;
        if(!firstAttempt)return Action.VALIDATE;
        if(status==401||status==403||status==404||status==410)return Action.REFRESH_LINK;
        return exact&&transientEdge(status)?Action.RETRY_ROUTE:Action.VALIDATE;
    }
}
