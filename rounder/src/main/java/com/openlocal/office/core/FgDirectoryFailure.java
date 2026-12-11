package com.openlocal.office.core;

import java.io.IOException;

/** A listing error is evidence about that request, not proof that an account
 * expired or a directory was deleted. Never infer access from cached rows. */
final class FgDirectoryFailure {
    interface LiveRoot { void verify() throws Exception; }

    static final class UnavailablePage extends IOException {
        UnavailablePage(){super("Folder unavailable (-9); root access verified");}
    }

    static Exception classify(String path,Exception failure,LiveRoot root)throws Exception {
        if(path==null||!path.startsWith("/")||"/".equals(path)||
            !(failure instanceof FgTeraboxClient.MetadataFailure))return failure;
        FgTeraboxClient.MetadataFailure rejected=(FgTeraboxClient.MetadataFailure)failure;
        if(rejected.providerCode!=-9||!"directory listing".equals(rejected.operation))return failure;
        // Exactly one live probe. A denial, rate limit, transport failure,
        // cancellation or scope change must stop this scan, not defer a page.
        root.verify();
        return new UnavailablePage();
    }
}
