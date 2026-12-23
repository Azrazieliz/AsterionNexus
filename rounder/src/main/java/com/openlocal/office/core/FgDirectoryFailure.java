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
        if(!"directory listing".equals(rejected.operation))return failure;
        return classifyLocation(rejected,root);
    }

    /** Metadata and directory endpoints can reject one location while the
     * account still works. Ask the exact authorised root, not the folder. */
    static Exception classifyLocation(FgTeraboxClient.MetadataFailure rejected,LiveRoot root)throws Exception{
        if(!rejected.sessionExpired||
            !("directory listing".equals(rejected.operation)||"file metadata".equals(rejected.operation)))
            return rejected;
        root.verify();
        return new UnavailablePage(rejected.providerCode);
    }
}
