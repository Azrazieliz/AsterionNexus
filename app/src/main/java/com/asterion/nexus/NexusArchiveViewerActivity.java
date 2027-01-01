package com.asterion.nexus;

/** Ordinary read-only opening for native archive formats that aren't a
 * comic or seekable ZIP reader. The original's existing access remains
 * authoritative and no package is executed. */
public final class NexusArchiveViewerActivity extends android.app.Activity {
    private String usageSession=NexusUsageEvidence.session();
    private boolean usageChosen;
    private final java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
    @Override public void onCreate(android.os.Bundle state){
        super.onCreate(state);
        if(state!=null){usageSession=state.getString("nexus-owner-usage-session",usageSession);usageChosen=state.getBoolean("nexus-owner-usage-chosen",false);}
        android.net.Uri uri=getIntent().getData();
        if(uri==null){finish();return;}
        String title=getIntent().getStringExtra("title");
        if(title==null||title.isBlank())title="Archive";
        String mime=NexusFileOpen.resolveMime(getIntent().getType(),title);
        if(!NexusArchiveOperation.supported(mime,title)){finish();return;}
        NexusArchiveOperation.inspectOnly(this,uri,title,mime,cancelled,()->{
            if(NexusFileOpen.reviewInspection(this)||cancelled.get()||isFinishing()||isDestroyed())return;
            if(!usageChosen){usageChosen=true;NexusUsageEvidence.observe(getApplicationContext(),uri,null,"archive","choose",usageSession,-1L,-1L,false);}
            NexusUsageEvidence.observe(getApplicationContext(),uri,null,"archive","view-interaction",usageSession,-1L,-1L,false);
        });
    }
    @Override public void onSaveInstanceState(android.os.Bundle state){super.onSaveInstanceState(state);state.putString("nexus-owner-usage-session",usageSession);state.putBoolean("nexus-owner-usage-chosen",usageChosen);}
    @Override public void onDestroy(){cancelled.set(true);super.onDestroy();}
}
