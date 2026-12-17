package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.*;
import java.io.*;
import java.util.concurrent.*;

/** Owner-selected exact replacement only; no automatic deletion or remote
 * provider access. Damaged bytes are retained by the original store. */
public final class NexusRecoveryActivity extends Activity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private NexusRegistry.Item item;
    private NexusRegistry registry;
    private TextView status;
    private Button pick;
    private boolean running;
    private final java.util.concurrent.atomic.AtomicBoolean abandoned=new java.util.concurrent.atomic.AtomicBoolean();
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        registry=new NexusRegistry(this);
        String unavailable=null;
        try{
            item=NexusSelectedLocalRecovery.select(this,getIntent().getData(),getIntent().getStringExtra("sha256"),
                state==null?null:state.getString("selected_location"));
        }catch(Exception changed){
            unavailable=changed.getMessage()==null?"Reopen the original from Library":changed.getMessage();
        }
        LinearLayout layout=new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(20*getResources().getDisplayMetrics().density);
        layout.setPadding(pad,pad,pad,pad);
        TextView title=new TextView(this);title.setTextSize(20);title.setText(item==null?"Original recovery":item.displayName);
        TextView identity=new TextView(this);
        if(item!=null)identity.setText("Expected SHA-256\n"+item.sha256+"\n"+item.length+" bytes");
        status=new TextView(this);status.setText(unavailable==null?"Checking original bytes…":unavailable);
        pick=new Button(this);pick.setText("Select exact replacement copy");pick.setEnabled(false);
        pick.setOnClickListener(v->{
            Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.setType("*/*");intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try{startActivityForResult(intent,47);}
            catch(android.content.ActivityNotFoundException e){status.setText("No document picker available");}
        });
        layout.addView(title);
        if(item!=null)layout.addView(identity);
        layout.addView(status);
        if(item!=null)layout.addView(pick);
        title.setAccessibilityHeading(true);
        identity.setTextIsSelectable(true);
        identity.setTextColor(NexusViewRoles.MUTED);
        identity.setPadding(0,pad,0,pad);
        status.setPadding(0,0,0,pad);
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        android.widget.ScrollView scroll=new android.widget.ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(layout);
        NexusViewRoles.install(this,scroll);
        if(item!=null)check();
    }
    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);
        if(item!=null)state.putString("selected_location",item.registeredSelectionKey());
    }
    private void check(){
        worker.execute(()->{
            try{
                boolean valid=registry.verifySelectedLocalOriginal(item);
                runOnUiThread(()->{
                    if(isDestroyed())return;
                    status.setText(valid?"Exact recorded bytes verified. Format/decoder integrity not assessed.":"Recorded bytes missing or changed. Select a byte-identical verified copy.");
                    pick.setEnabled(!valid&&!running);
                });
            }catch(Exception e){runOnUiThread(()->{if(!isDestroyed()){status.setText("Verification unavailable: "+e.getMessage());pick.setEnabled(false);}});}
        });
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=47||result!=RESULT_OK||data==null||data.getData()==null||running||item==null)return;
        Uri replacement=data.getData();
        if((data.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION)==0||!canReadReplacement(replacement)){
            status.setText("Nexus cannot read that exact replacement. Choose it again in the picker.");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Restore recorded bytes?")
            .setMessage("The selected copy must match the exact recorded length and SHA-256. If the original is damaged, its current bytes will be retained in the private recovery journal before replacement.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Verify and restore",(dialog,which)->restore(replacement)).show();
    }
    private boolean canReadReplacement(Uri uri){
        return !abandoned.get()&&"content".equals(uri.getScheme())&&
            checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION)==android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
    private void restore(Uri uri){
        running=true;pick.setEnabled(false);status.setText("Verifying replacement copy…");
        worker.execute(()->{
            String job="nexus-recovery-v2:"+item.locationId+":"+item.sha256;
            try{
                registry.requireLocalRecoveryRow(item);
                if(!canReadReplacement(uri))throw new IOException("Replacement access expired; choose it again");
                registry.job(job,"QUEUED",0,null);registry.job(job,"RECEIVING",0,null);
                NexusOriginalStore.Recovery result;
                try(InputStream input=getContentResolver().openInputStream(uri)){
                    if(input==null)throw new IOException("Selected copy unavailable");
                    result=registry.recoverSelectedLocalOriginal(item,input,()->canReadReplacement(uri));
                }
                registry.job(job,"VERIFIED",item.length,null);registry.job(job,"INDEXED",item.length,null);
                String message=result.alreadyVerified?"Original already matches recorded bytes."
                    :"Exact original restored and readback verified. "+(result.retainedDamage!=null?"Damaged bytes retained.":"Original had been missing.");
                runOnUiThread(()->{
                    if(isDestroyed())return;running=false;status.setText(message);pick.setEnabled(false);
                });
            }catch(Exception e){
                try{registry.job(job,"FAILED",0,e.getClass().getSimpleName());}catch(Exception ignored){}
                boolean current;
                try{registry.requireLocalRecoveryRow(item);current=true;}catch(Exception changed){current=false;}
                final boolean canRetry=current;
                runOnUiThread(()->{
                    if(!isDestroyed()){
                        running=false;status.setText("Recovery not certified: "+e.getMessage());pick.setEnabled(canRetry);
                    }
                });
            }
        });
    }
    @Override protected void onDestroy(){abandoned.set(true);worker.shutdownNow();super.onDestroy();}
}
