package com.asterion.nexus;

import java.io.IOException;

/** Transient player state, not a Library history entry or a new file grant.
 * A matching filename or producer alone cannot inherit another take's seek. */
record NexusGeneratedAudioBinding(String profile,String locator,String producer,String revision,
                                  String sha,long bytes) {
    String admit(String restored)throws IOException{
        String identity="generated-audio/1:"+profile+":"+locator+":"+producer+":"+revision+":"+sha+":"+bytes;
        if(restored!=null&&!restored.equals(identity))
            throw new IOException("This retained audio result changed. Reopen it from Results.");
        return identity;
    }
}
