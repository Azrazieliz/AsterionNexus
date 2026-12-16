package com.asterion.nexus;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.widget.*;
import com.openlocal.office.core.FgSearchIndex;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.*;

/** Owner-authorized SAF roots: existing Rounder TeraBox or local/provider folders. */
public final class NexusSourcesActivity extends Activity {
    private static final int PICK=7201, BG=NexusViewRoles.CANVAS,PANEL=NexusViewRoles.PANEL,
        TEXT=NexusViewRoles.TEXT,MUTED=NexusViewRoles.MUTED,GOLD=NexusViewRoles.ACCENT;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private NexusSourceRegistry sourceRegistry;
    private FgSearchIndex index;
    private LinearLayout list;
    private TextView status;
    private int dp(int x){return (int)(getResources().getDisplayMetrics().density*x+.5f);}
    private GradientDrawable surface(){
        GradientDrawable d=new GradientDrawable();d.setColor(PANEL);
        d.setCornerRadius(dp(14));d.setStroke(dp(1),NexusViewRoles.BORDER);return d;
    }
    private TextView text(String value,int sp,boolean strong){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(Math.max(12,sp));
        t.setTextColor(strong?TEXT:MUTED);
        if(strong)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;
    }
    private LinearLayout.LayoutParams space(int top){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(top);return p;
    }
    private TextView button(String title,Runnable run){
        TextView t=text(title,14,true);t.setGravity(Gravity.CENTER);
        t.setPadding(dp(13),dp(13),dp(13),dp(13));t.setMinHeight(dp(52));
        t.setBackground(surface());NexusViewRoles.action(t);t.setClickable(true);
        t.setContentDescription(title);t.setOnClickListener(v->run.run());return t;
    }
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        sourceRegistry=new NexusSourceRegistry(this);
        index=new FgSearchIndex(this,new FgSearchIndex.Listener(){
            @Override public void onResult(String json){}
            @Override public void onProgress(String json){
                runOnUiThread(()->{
                    try{
                        JSONObject p=new JSONObject(json);
                        status.setText((p.optBoolean("building")?"Indexing":"Indexed")+
                            " · "+p.optLong("indexed")+" items");
                    }catch(Exception ignored){}
                });
            }
        },tree->new NexusSourceRegistry(getApplicationContext()).connections().get(tree));
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20),dp(26),dp(20),dp(32));scroll.addView(content);
        NexusViewRoles.install(this,scroll);
        content.addView(text("Connected folders",23,true),space(12));
        content.addView(text("Use folders granted through Android’s document picker, including the existing Rounder cloud provider. The original source remains in place.",13,false),space(12));
        content.addView(button("Add folder",()->{
            Intent choose=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            choose.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            try{startActivityForResult(choose,PICK);}
            catch(RuntimeException unavailable){status.setText("The Android folder picker is unavailable.");}
        }),space(20));
        status=text("Inspecting access grants",13,false);content.addView(status,space(18));
        list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        content.addView(list,space(14));
    }
    @SuppressWarnings("deprecation") @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=PICK||result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();
        status.setText("Connecting folder…");
        worker.execute(()->{
            String message;
            try{
                sourceRegistry.connectReadOnly(uri);
                try{
                    index.ensure(uri,false);
                    message="Folder connected";
                }catch(RuntimeException interrupted){message="Folder connected. Retry metadata indexing below.";}
            }catch(RuntimeException failure){message="Folder access unavailable. Choose the folder again.";}
            final String resultText=message;
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing())return;
                status.setText(resultText);refresh();
            });
        });
    }
    private int refreshId;
    private void refresh(){
        int ticket=++refreshId;
        list.removeAllViews();
        worker.execute(()->{
            try{
                Map<Uri,String> roots=sourceRegistry.connections();
                runOnUiThread(()->{
                    if(ticket==refreshId&&!isFinishing()&&!isDestroyed())show(roots);
                });
            }catch(RuntimeException unavailable){
                runOnUiThread(()->{
                    if(ticket==refreshId&&!isFinishing()&&!isDestroyed())
                        list.addView(button("Cannot read connected folders · Retry",this::refresh),space(12));
                });
            }
        });
    }
    private void show(Map<Uri,String> roots){
        list.removeAllViews();
        if("Inspecting access grants".contentEquals(status.getText()))
            status.setText(roots.size()+" folders connected");
        if(roots.isEmpty()){list.addView(text("No document trees connected",14,false),space(9));return;}
        for(Map.Entry<Uri,String> entry:roots.entrySet()){
            Uri uri=entry.getKey();
            String epoch=entry.getValue();
            String name;
            try{name=NexusDeviceRootLabel.Companion.of(uri).getFull();}
            catch(RuntimeException invalid){continue;}
            LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(dp(15),dp(16),dp(15),dp(16));panel.setBackground(surface());
            panel.addView(text(name,15,true));
            TextView browse=button("Browse",()->{
                Intent intent=new Intent(this,NexusSafBrowserActivity.class);
                intent.putExtra("tree",uri.toString());intent.putExtra("connection",epoch);startActivity(intent);
            });panel.addView(browse,space(12));
            TextView update=button("Reindex metadata",()->sourceAction(uri,epoch,false));
            panel.addView(update,space(9));
            TextView remove=button("Remove connection",()->{
                new AlertDialog.Builder(this).setTitle("Remove source access?")
                    .setMessage(name+"\n\nDisconnect this folder and its subfolders. No files are deleted.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Remove",(d,w)->sourceAction(uri,epoch,true)).show();
            });panel.addView(remove,space(9));
            list.addView(panel,space(11));
        }
    }
    private void sourceAction(Uri uri,String epoch,boolean remove){
        worker.execute(()->{
            boolean ok;
            try{
                if(remove)sourceRegistry.disconnect(uri,epoch);
                else{
                    if(!epoch.equals(sourceRegistry.connections().get(uri)))throw new SecurityException();
                    index.ensure(uri,true);
                }
                ok=true;
            }catch(RuntimeException failure){ok=false;}
            final boolean succeeded=ok;
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed())return;
                status.setText(!succeeded?"Folder access changed. Check the connected folder.":
                    remove?"Source access removed":"Source metadata reindex requested");
                refresh();
            });
        });
    }
    @Override protected void onResume(){super.onResume();refresh();}
    @Override protected void onDestroy(){worker.shutdownNow();index.close();super.onDestroy();}
}
