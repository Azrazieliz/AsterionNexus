package com.openlocal.office.core;

import java.io.IOException;

/** A listing error is evidence about that request, not proof that an account
 * expired or a directory was deleted. Never infer access from cached rows. */
final class FgDirectoryFailure {
    interface LiveRoot { void verify() throws Exception; }

    static final class UnavailablePage extends IOException {
        UnavailablePage(int code){super("Folder unavailable ("+code+"); root access verified");}
    }

    static Exception classify(String path,Exception failure,LiveRoot root)throws Exception {
        if(path==null||!path.startsWith("/")||"/".equals(path)||
            !(failure instanceof FgTeraboxClient.MetadataFailure))return failure;
        FgTeraboxClient.MetadataFailure rejected=(FgTeraboxClient.MetadataFailure)failure;
        // Both -9 and 2 can reject this location while the very same
        // saved account can still enumerate its root. Keep -6 as a session failure.
        if((rejected.providerCode!=-9&&rejected.providerCode!=2)||
                !"directory listing".equals(rejected.operation))return failure;
        // Exactly one live probe. A denial, rate limit, transport failure,
        // cancellation or scope change must stop this scan, not defer a page.
        root.verify();
        return new UnavailablePage(rejected.providerCode);
    }
}
