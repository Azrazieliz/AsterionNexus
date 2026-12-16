package com.asterion.nexus;

import android.app.Activity;
import android.content.*;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.widget.*;
import com.openlocal.office.core.FgSearchIndex;
import java.util.*;
import java.util.concurrent.*;

/** Paged, read-only DocumentsProvider browser, including existing Rounder accounts. */
public final class NexusSafBrowserActivity extends Activity {
    private static final int BACK=NexusViewRoles.CANVAS,PANEL=NexusViewRoles.PANEL,
        WHITE=NexusViewRoles.TEXT,GRAY=NexusViewRoles.MUTED,GOLD=NexusViewRoles.ACCENT;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private record Location(String id,String name,int page,int scroll){}
    private record Trail(Uri tree,String epoch,Location current,ArrayDeque<Location> parents,boolean verifyJump){}
    private final ArrayDeque<Location> parents=new ArrayDeque<>();
    private android.os.CancellationSignal signal;
    private String currentName,epoch;
    private boolean verifyJump,refreshOnReturn;
    private ScrollView scroller;
    private int restoreScroll;
    private Uri tree;
    private String documentId;
    private int page=0,request=0;
    private LinearLayout results;
    private TextView status,location;
    private int dp(int x){return (int)(getResources().getDisplayMetrics().density*x+.5f);}
    private GradientDrawable surface(){
        GradientDrawable d=new GradientDrawable();d.setColor(PANEL);
        d.setStroke(dp(1),NexusViewRoles.BORDER);d.setCornerRadius(dp(14));return d;
    }
    private TextView text(String s,int size,boolean strong){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);
        t.setTextColor(strong?WHITE:GRAY);
        if(strong)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;
    }
    private LinearLayout.LayoutParams space(int top){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(top);return p;
    }
    private TextView button(String label,Runnable handler){
        TextView t=text(label,14,true);t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(52));t.setPadding(dp(13),dp(13),dp(13),dp(13));
        t.setBackground(surface());NexusViewRoles.action(t);t.setClickable(true);
        t.setOnClickListener(v->handler.run());return t;
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);getWindow().setStatusBarColor(BACK);getWindow().setNavigationBarColor(BACK);
        String selected=getIntent().getStringExtra("tree");
        if(selected==null){finish();return;}
        tree=Uri.parse(selected);
        try{
            documentId=DocumentsContract.getTreeDocumentId(tree);
            epoch=getIntent().getStringExtra("connection");
            currentName=NexusDeviceRootLabel.Companion.of(tree).getFull();
            String specified=getIntent().getStringExtra("documentId");
            if(specified!=null&&!specified.equals(documentId)){
                verifyJump=true;
                documentId=specified;
                currentName=getIntent().getStringExtra("folderLabel");
                if(currentName==null)currentName="Selected folder";
            }
            if(getLastNonConfigurationInstance() instanceof Trail retained&&tree.equals(retained.tree())&&
                    (epoch==null||epoch.equals(retained.epoch()))){
                epoch=retained.epoch();parents.addAll(retained.parents());verifyJump=retained.verifyJump();
                Location last=retained.current();
                documentId=last.id();currentName=last.name();page=last.page();restoreScroll=last.scroll();
            }
        }catch(Exception ex){finish();return;}
        scroller=new ScrollView(this);scroller.setFillViewport(true);
        scroller.setBackgroundColor(BACK);
        LinearLayout root=new LinearLayout(this);root.setPadding(dp(20),dp(26),dp(20),dp(34));
        root.setOrientation(LinearLayout.VERTICAL);scroller.addView(root);NexusViewRoles.install(this,scroller);
        root.addView(text("Source browser",23,true),space(12));
        location=text(currentName,13,false);root.addView(location,space(10));
        LinearLayout navigation=new LinearLayout(this);navigation.setOrientation(LinearLayout.HORIZONTAL);
        TextView up=button("Up",this::up);
        LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(0,-2,1);l.rightMargin=dp(8);
        navigation.addView(up,l);
        navigation.addView(button("Refresh",this::refresh),
            new LinearLayout.LayoutParams(0,-2,1));
        root.addView(navigation,space(17));
        status=text("Reading folder",13,false);root.addView(status,space(18));
        results=new LinearLayout(this);results.setOrientation(LinearLayout.VERTICAL);
        root.addView(results,space(12));refresh();
    }
    /** A search may start inside a tree. The result is not a new grant:
     * check the exact root, its retained epoch and that root's index. */
    private String requireConnection(String expected){
        String current=new NexusSourceRegistry(this).connections().get(tree);
        if(current==null||expected!=null&&!expected.equals(current))
            throw new SecurityException("The selected source changed");
        return current;
    }
    private void refresh(){
        if(results==null||isFinishing()||isDestroyed())return;
        if(signal!=null)signal.cancel();
        final android.os.CancellationSignal read=signal=new android.os.CancellationSignal();
        final int seq=++request;
        final String parent=documentId;
        final int requested=page;
        final String expected=epoch;
        final boolean verifyStart=verifyJump;
        location.setText(currentName);
        results.removeAllViews();
        status.setText("Reading page "+(page+1));
        io.submit(()->{
            try{
                final String checked=requireConnection(expected);
                if(verifyStart){
                    FgSearchIndex verify=new FgSearchIndex(this,new FgSearchIndex.Listener(){
                        public void onResult(String s){}
                        public void onProgress(String s){}
                    },uri->new NexusSourceRegistry(getApplicationContext()).connections().get(uri));
                    try{
                        if(!verify.contains(tree,parent))throw new SecurityException("The selected folder changed");
                    }finally{verify.close();}
                }
                read.throwIfCanceled();
                DevicePage entries=NexusDevicePaging.read(this,tree,parent,requested,read);
                requireConnection(checked);
                runOnUiThread(()->{
                    if(seq!=request||read.isCanceled()||isFinishing()||isDestroyed())return;
                    epoch=checked;verifyJump=false;
                    show(entries.getRows(),entries.getMore());
                    status.setText(entries.getRows().size()+" items · page "+(requested+1));
                    int y=restoreScroll;
                    restoreScroll=0;
                    scroller.post(()->{if(seq==request)scroller.scrollTo(0,y);});
                });
            }catch(Exception error){
                runOnUiThread(()->{
                    if(seq!=request||read.isCanceled()||isFinishing()||isDestroyed())return;
                    status.setText(error instanceof SecurityException?"Folder access changed. Reopen this source.":
                        "This page is not ready. Check the connection and retry.");
                    results.addView(button("Retry this page",this::refresh),space(12));
                    if(page>0)results.addView(button("Previous page",()->{page--;refresh();}),space(12));
                    scroller.scrollTo(0,0);
                });
            }
        });
    }

    /** Do not infer identity from a displayed leaf, or substitute another
     * account or revision after the listing or search result was produced. */
    static void confirm(Context c,Uri tree,String epoch,Uri child,String name,String mime,long size,long modified,
                        android.os.CancellationSignal signal){
        NexusSourceRegistry registry=new NexusSourceRegistry(c);
        if(epoch==null||!epoch.equals(registry.connections().get(tree))||
            !tree.getAuthority().equals(child.getAuthority())||
            !DocumentsContract.getTreeDocumentId(tree).equals(DocumentsContract.getTreeDocumentId(child)))
            throw new SecurityException("The selected source changed");
        String[] fields={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED};
        try(Cursor row=c.getContentResolver().query(child,fields,null,null,null,signal)){
            if(row==null||!row.moveToFirst()||
                row.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING,false)||
                row.getExtras().getString(DocumentsContract.EXTRA_ERROR)!=null||
                !DocumentsContract.getDocumentId(child).equals(row.getString(row.getColumnIndexOrThrow(fields[0])))||
                !name.equals(row.getString(row.getColumnIndexOrThrow(fields[1])))||
                !mime.equals(row.getString(row.getColumnIndexOrThrow(fields[2]))))
                throw new IllegalStateException("Refresh the changed entry");
            int bytes=row.getColumnIndex(fields[3]),time=row.getColumnIndex(fields[4]);
            if(size>=0&&(bytes<0||row.isNull(bytes)||row.getLong(bytes)!=size)||
                modified>0&&(time<0||row.isNull(time)||row.getLong(time)!=modified)||row.moveToNext())
                throw new IllegalStateException("The selected revision changed");
        }
        if(!epoch.equals(registry.connections().get(tree)))throw new SecurityException("Folder access changed");
    }
    private void open(DeviceChild item){
        if(signal!=null)signal.cancel();
        int seq=++request;
        android.os.CancellationSignal read=signal=new android.os.CancellationSignal();
        String connection=epoch;
        status.setText("Checking the selected original…");
        io.submit(()->{
            try{
                confirm(this,tree,connection,item.getUri(),item.getName(),item.getMime(),item.getSize(),item.getModified(),read);
                runOnUiThread(()->{
                    if(seq!=request||read.isCanceled()||isFinishing()||isDestroyed())return;
                    try{
                        NexusFileOpen.open(this,item.getUri(),item.getMime(),item.getName());
                    }catch(RuntimeException failure){status.setText("Cannot open this file. Check its format and access.");}
                });
            }catch(Exception failure){
                runOnUiThread(()->{
                    if(seq==request&&!read.isCanceled()&&!isFinishing()&&!isDestroyed())
                        status.setText("The selected original changed or is unavailable. Refresh this page.");
                });
            }
        });
    }
    private void show(List<DeviceChild> files,boolean more){
        results.removeAllViews();
        for(DeviceChild file:files){
            boolean folder=file.getFolder();
            LinearLayout item=new LinearLayout(this);item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(dp(16),dp(16),dp(16),dp(16));item.setBackground(surface());
            item.setMinimumHeight(dp(70));item.setClickable(true);item.setFocusable(true);
            item.addView(text(file.getName(),16,true));
            item.addView(text(folder?"Folder":file.getMime()+
                (file.getSize()<0?"":" · "+file.getSize()/1024+" KiB"),12,false),space(7));
            item.setOnClickListener(v->{
                if(folder){
                    for(Location old:parents)if(old.id().equals(file.getId())){
                        status.setText("This folder links to an earlier parent.");return;
                    }
                    parents.push(new Location(documentId,currentName,page,scroller.getScrollY()));
                    documentId=file.getId();currentName=file.getName();page=0;restoreScroll=0;refresh();
                }else open(file);
            });
            results.addView(item,space(9));
        }
        LinearLayout navigation=new LinearLayout(this);navigation.setOrientation(LinearLayout.HORIZONTAL);
        if(page>0){
            TextView previous=button("Previous",()->{page--;refresh();});
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);
            p.rightMargin=dp(8);navigation.addView(previous,p);
        }
        if(more){
            navigation.addView(button("Next",()->{page++;refresh();}),
                new LinearLayout.LayoutParams(0,-2,1));
        }
        if(navigation.getChildCount()>0)results.addView(navigation,space(18));
        if(files.isEmpty())results.addView(text(page==0?"Folder empty":"End of folder",14,false),space(10));
    }
    private void up(){
        if(parents.isEmpty()){finish();return;}
        Location previous=parents.pop();
        documentId=previous.id();currentName=previous.name();page=previous.page();restoreScroll=previous.scroll();
        refresh();
    }
    @Override public Object onRetainNonConfigurationInstance(){
        if(scroller==null)return null;
        return new Trail(tree,epoch,new Location(documentId,currentName,page,scroller.getScrollY()),new ArrayDeque<>(parents),verifyJump);
    }
    @Override public void onBackPressed(){up();}
    @Override protected void onPause(){
        if(signal!=null)signal.cancel();
        request++;refreshOnReturn=true;
        super.onPause();
    }
    @Override protected void onResume(){
        super.onResume();
        if(refreshOnReturn&&scroller!=null){
            refreshOnReturn=false;restoreScroll=scroller.getScrollY();refresh();
        }
    }
    @Override protected void onDestroy(){
        if(signal!=null)signal.cancel();
        io.shutdownNow();super.onDestroy();
    }
}
