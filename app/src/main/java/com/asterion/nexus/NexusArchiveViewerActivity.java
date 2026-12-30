package com.asterion.nexus;

/** Ordinary read-only opening for native archive formats that aren't a
 * comic or seekable ZIP reader. The original's existing access remains
 * authoritative and no package is executed. */
public final class NexusArchiveViewerActivity extends android.app.Activity {
    private final java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
    @Override public void onCreate(android.os.Bundle state){
        super.onCreate(state);
        android.net.Uri uri=getIntent().getData();
        if(uri==null){finish();return;}
        String title=getIntent().getStringExtra("title");
        if(title==null||title.isBlank())title="Archive";
        String mime=NexusFileOpen.resolveMime(getIntent().getType(),title);
        if(!NexusArchiveOperation.supported(mime,title)){finish();return;}
        NexusArchiveOperation.inspectOnly(this,uri,title,mime,cancelled);
    }
    @Override public void onDestroy(){cancelled.set(true);super.onDestroy();}
}
