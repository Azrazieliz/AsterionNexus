package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.CancellationSignal;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** The reader's existing Find-in-document interaction for a member which
 * deliberately has no independent Library identity. The complete verified
 * temporary projection supplies the actual text; no fake registry row,
 * permanent original, network query or cross-member match is created. */
final class NexusArchiveMemberFind {
    private static final int PAGE=12;
    private NexusArchiveMemberFind(){}
    static AlertDialog show(Activity host,NexusOfficeTextStream text,ExecutorService worker,BooleanSupplier live,
                            NexusZipPathSearch.Guard guard,Consumer<NexusArchiveMemberText.Hit> jump){
        LinearLayout panel=new LinearLayout(host);panel.setOrientation(LinearLayout.VERTICAL);
        int pad=Math.round(host.getResources().getDisplayMetrics().density*14);
        panel.setPadding(pad,0,pad,0);
        EditText input=new EditText(host);input.setSingleLine(true);input.setHint("Word or phrase");
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setSaveEnabled(false);input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);panel.addView(input);
        TextView status=new TextView(host);status.setText("Find in this verified archive member.");panel.addView(status);
        LinearLayout nav=new LinearLayout(host);Button before=new Button(host),after=new Button(host);
        before.setText("Earlier");after.setText("Later");
        nav.addView(before,new LinearLayout.LayoutParams(0,-2,1f));nav.addView(after,new LinearLayout.LayoutParams(0,-2,1f));panel.addView(nav);
        ScrollView scroll=new ScrollView(host);LinearLayout results=new LinearLayout(host);results.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(results);panel.addView(scroll,new LinearLayout.LayoutParams(-1,pad*16));
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle("Find in this document").setView(panel)
            .setNegativeButton("Close",null).setPositiveButton("Find",null).create();
        class Search {
            int generation;CancellationSignal signal;Future<?> running;
            void clear(){
                results.removeAllViews();before.setVisibility(View.GONE);after.setVisibility(View.GONE);
                before.setOnClickListener(null);after.setOnClickListener(null);
            }
            void cancel(){
                generation++;if(signal!=null){signal.cancel();signal=null;}
                if(running!=null){running.cancel(true);running=null;}
            }
            boolean current(int request,CancellationSignal check){
                return generation==request&&signal==check&&!check.isCanceled()&&dialog.isShowing()&&live.getAsBoolean()&&
                    !host.isDestroyed()&&!host.isFinishing();
            }
            void search(int first,int until,boolean reverse,NexusArchiveMemberText.Hit selected){
                cancel();clear();
                String query=input.getText().toString().trim();
                if(!NexusArchiveMemberText.canFind(query)){
                    input.setError("Enter a word or phrase of up to "+NexusPlainBoundary.LIMIT+" characters.");
                    status.setText("Search stays on this phone.");return;
                }
                int request=generation;CancellationSignal check=new CancellationSignal();signal=check;
                status.setText(selected==null?"Searching member text…":"Checking this match…");
                running=worker.submit(()->{
                    try{
                        guard.verify();check.throwIfCanceled();
                        if(selected!=null){
                            NexusArchiveMemberText.Hit exact=NexusArchiveMemberText.findPage(text,selected.page(),query,check);
                            guard.verify();check.throwIfCanceled();
                            if(!selected.equals(exact))throw new java.io.IOException("Archive member match changed");
                            host.runOnUiThread(()->{
                                if(!current(request,check))return;
                                dialog.dismiss();jump.accept(exact);
                            });return;
                        }
                        List<NexusArchiveMemberText.Hit> hits=NexusArchiveMemberText.find(text,query,first,until,reverse,PAGE+1,check);
                        boolean more=hits.size()>PAGE;
                        if(more)hits.remove(PAGE);if(reverse)Collections.reverse(hits);
                        guard.verify();check.throwIfCanceled();
                        host.runOnUiThread(()->{
                            if(!current(request,check))return;
                            status.setText(hits.isEmpty()?"No matching member text.":"One result per matching page.");
                            if(hits.isEmpty())return;
                            if(reverse?more:first>0){
                                before.setVisibility(View.VISIBLE);
                                before.setOnClickListener(v->{if(current(request,check))search(0,hits.get(0).page(),true,null);});
                            }
                            if(reverse?until<text.count():more){
                                after.setVisibility(View.VISIBLE);
                                after.setOnClickListener(v->{if(current(request,check))search(hits.get(hits.size()-1).page()+1,text.count(),false,null);});
                            }
                            for(var hit:hits){
                                Button choice=new Button(host);choice.setAllCaps(false);
                                choice.setGravity(android.view.Gravity.START|android.view.Gravity.CENTER_VERTICAL);
                                choice.setText("Page "+(hit.page()+1)+(hit.anchor().crossesSection()?" → "+(hit.page()+2):"")+"\n"+hit.anchor().excerpt());
                                choice.setOnClickListener(v->{if(current(request,check))search(0,text.count(),false,hit);});
                                results.addView(choice,new LinearLayout.LayoutParams(-1,-2));
                            }
                            scroll.scrollTo(0,0);
                        });
                    }catch(Exception unavailable){host.runOnUiThread(()->{
                        if(current(request,check))status.setText("The archive member or match is unavailable. Reopen the original and retry.");
                    });}
                });
            }
        }
        Search search=new Search();search.clear();
        dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b->search.search(0,text.count(),false,null)));
        input.setOnEditorActionListener((v,action,event)->{
            if(action!=EditorInfo.IME_ACTION_SEARCH)return false;
            search.search(0,text.count(),false,null);return true;
        });
        android.text.TextWatcher edits=new android.text.TextWatcher(){
            @Override public void onTextChanged(CharSequence s,int start,int count,int after){search.cancel();search.clear();status.setText("Find in this verified archive member.");}
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            @Override public void afterTextChanged(android.text.Editable s){}
        };
        input.addTextChangedListener(edits);
        dialog.setOnDismissListener(d->{search.cancel();input.removeTextChangedListener(edits);input.setText("");search.clear();});
        dialog.show();if(dialog.getWindow()!=null)dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        return dialog;
    }
}
