package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.os.CancellationSignal;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

/** Searches the private chapter projection only. Never creates an index,
 * changes a grant, opens a different URI, or submits the query to a site. */
final class NexusReaderFind {
    private static final int PAGE=12;
    private final Activity host;
    private final Uri original;
    private final String sha;
    private final int sections;
    private volatile int searchSections;
    private final boolean projected;
    private final ExecutorService worker;
    interface MatchJump {void accept(NexusRegistry.Item selected,NexusBookIndex.Hit hit,NexusBookIndex.Anchor anchor,String query);}
    private final MatchJump jump;
    private final AlertDialog dialog;
    private final EditText input;
    private final TextView status;
    private final ScrollView scroll;
    private final LinearLayout results;
    private final Button before,after;
    private Future<?> running;
    private CancellationSignal active;
    private String selectedKey;

    NexusReaderFind(Activity host,Uri original,String sha,String openedKey,int sections,ExecutorService worker,
                    BiConsumer<Integer,NexusBookIndex.Anchor> jump){
        this(host,original,sha,openedKey,sections,false,worker,(item,hit,anchor,query)->jump.accept(hit.chapter,anchor));
    }
    NexusReaderFind(Activity host,Uri original,String sha,String openedKey,int sections,boolean projected,ExecutorService worker,
                    MatchJump jump){
        this.host=host;this.original=original;this.sha=sha;this.sections=projected?Integer.MAX_VALUE:sections;
        this.searchSections=this.sections;this.projected=projected;
        this.worker=worker;this.jump=jump;this.selectedKey=openedKey;
        int pad=Math.round(host.getResources().getDisplayMetrics().density*14);
        LinearLayout panel=new LinearLayout(host);panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(pad,0,pad,0);
        input=new EditText(host);
        input.setSingleLine(true);input.setHint("Word or phrase");
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setSaveEnabled(false);input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);panel.addView(input);
        status=new TextView(host);status.setText("Search the private text index. One result per matching section.");
        panel.addView(status);
        LinearLayout nav=new LinearLayout(host);
        before=new Button(host);before.setText("Earlier");
        after=new Button(host);after.setText("Later");
        nav.addView(before,new LinearLayout.LayoutParams(0,-2,1f));
        nav.addView(after,new LinearLayout.LayoutParams(0,-2,1f));panel.addView(nav);
        scroll=new ScrollView(host);
        results=new LinearLayout(host);results.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(results);panel.addView(scroll,new LinearLayout.LayoutParams(-1,pad*16));
        clear();
        dialog=new AlertDialog.Builder(host).setTitle("Find in this book").setView(panel)
            .setNegativeButton("Close",null).setPositiveButton("Find",null).create();
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener(button->run(0,sections,false,null)));
        input.setOnEditorActionListener((v,action,event)->{
            if(action!=EditorInfo.IME_ACTION_SEARCH)return false;
            run(0,sections,false,null);return true;
        });
        TextWatcher edits=new TextWatcher(){
            @Override public void onTextChanged(CharSequence s,int start,int count,int after){
                cancel();clear();status.setText("One result per matching indexed section.");
            }
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            @Override public void afterTextChanged(Editable s){}
        };
        input.addTextChangedListener(edits);
        dialog.setOnDismissListener(d->{cancel();input.removeTextChangedListener(edits);input.setText("");clear();});
    }
    AlertDialog show(){dialog.show();return dialog;}
    private void cancel(){
        if(active!=null){active.cancel();active=null;}
        if(running!=null){running.cancel(true);running=null;}
    }
    private void clear(){
        results.removeAllViews();
        before.setVisibility(View.GONE);after.setVisibility(View.GONE);
        before.setOnClickListener(null);after.setOnClickListener(null);
    }
    private boolean current(CancellationSignal signal){
        return active==signal&&!signal.isCanceled()&&dialog.isShowing()&&!host.isDestroyed()&&!host.isFinishing();
    }

    private NexusRegistry.Item selected()throws IOException{
        NexusRegistry.Item item=NexusReaderActivity.registeredOriginal(host,original,sha);
        if(!NexusBookIndex.privateTextSupported(item.mime,item.displayName))throw new IOException("Selected book unavailable");
        return item;
    }

    static boolean same(NexusBookIndex.Hit hit,NexusBookIndex.Anchor anchor,int sections){
        return anchor!=null&&hit.chapter>=0&&hit.chapter<sections&&hit.boundary==anchor.crossesSection()&&
            (!hit.boundary||hit.chapter+1<sections)&&hit.excerpt!=null&&hit.excerpt.equals(anchor.excerpt());
    }

    private void run(int first,int until,boolean reverse,NexusBookIndex.Hit chosen){
        cancel();clear();
        String query=input.getText().toString().trim();
        if(query.isBlank()||query.length()>NexusPlainBoundary.LIMIT||query.indexOf(0)>=0){
            input.setError("Enter a word or phrase of up to "+NexusPlainBoundary.LIMIT+" characters.");
            status.setText("Search stays on this phone.");return;
        }
        CancellationSignal signal=new CancellationSignal();active=signal;
        String expected=selectedKey;
        status.setText(chosen==null?"Searching indexed text…":"Checking this match…");
        running=worker.submit(()->{
            try{
                signal.throwIfCanceled();
                NexusRegistry.Item item=selected();
                String key=item.registeredSelectionKey();
                if(expected!=null&&!expected.equals(key))throw new IOException();
                NexusBookIndex index=new NexusBookIndex(host);
                // The number of indexed cell-field chunks is independent
                // of the current native grid viewport count.
                int exactSections=projected?index.documentSections(item):sections;
                if(exactSections<=0){
                    String coverage=index.status(sha,signal);
                    host.runOnUiThread(()->{if(current(signal))status.setText(coverage+"\nNo verified spreadsheet text sections yet.");});
                    return;
                }
                if(chosen!=null){
                    if(chosen.location!=item.locationId||!item.sha256.equals(chosen.sha256)||!index.canOpenPrivateMatch(item))throw new IOException();
                    NexusBookIndex.Anchor exact=index.resolveHit(sha,chosen.chapter,query);
                    signal.throwIfCanceled();
                    if(!same(chosen,exact,exactSections)||!key.equals(selected().registeredSelectionKey()))throw new IOException();
                    host.runOnUiThread(()->{
                        if(!current(signal))return;
                        active=null;running=null;dialog.dismiss();jump.accept(item,chosen,exact,query);
                    });
                    return;
                }
                int end=Math.min(until,exactSections);
                List<NexusBookIndex.Hit> found=first>=end?new java.util.ArrayList<>():
                    index.inside(item,query,first,end,reverse,PAGE+1,signal);
                boolean more=found.size()>PAGE;
                if(more)found.remove(PAGE);
                if(reverse)Collections.reverse(found);
                String coverage=index.status(sha,signal);
                signal.throwIfCanceled();
                if(!key.equals(selected().registeredSelectionKey()))throw new IOException();
                host.runOnUiThread(()->{
                    if(!current(signal))return;
                    selectedKey=key;searchSections=exactSections;
                    showPage(found,reverse?more:first>0,reverse?end<exactSections:more,coverage,signal);
                });
            }catch(Exception changed){
                host.runOnUiThread(()->{
                    if(current(signal))status.setText("The selection or index changed, or the match is unavailable. Search again or reopen this book.");
                });
            }
        });
    }
    private void showPage(List<NexusBookIndex.Hit> hits,boolean earlier,boolean later,String coverage,CancellationSignal signal){
        clear();
        status.setText(coverage+(hits.isEmpty()?"\nNo matching indexed sections on this page.":""));
        if(hits.isEmpty())return;
        if(earlier){
            before.setVisibility(View.VISIBLE);
            before.setOnClickListener(v->{if(current(signal))run(0,hits.get(0).chapter,true,null);});
        }
        if(later){
            after.setVisibility(View.VISIBLE);
            after.setOnClickListener(v->{if(current(signal))run(hits.get(hits.size()-1).chapter+1,searchSections,false,null);});
        }
        for(NexusBookIndex.Hit hit:hits){
            Button choice=new Button(host);
            choice.setAllCaps(false);choice.setGravity(android.view.Gravity.START|android.view.Gravity.CENTER_VERTICAL);
            choice.setText("Section "+(hit.chapter+1)+(hit.boundary?" → "+(hit.chapter+2):"")+"\n"+hit.excerpt);
            choice.setOnClickListener(v->{if(current(signal))run(0,sections,false,hit);});
            results.addView(choice,new LinearLayout.LayoutParams(-1,-2));
        }
        scroll.scrollTo(0,0);
    }
}
