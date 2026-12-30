package com.asterion.nexus;

import android.app.*;
import android.view.*;
import android.widget.*;
import com.openlocal.office.core.SeekableZip;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** Existing archive listing's path-only search. It never extracts a member
 * or changes the original or its Library metadata. */
final class NexusZipPathSearch {
    @FunctionalInterface interface Guard{void verify()throws Exception;}
    static AlertDialog show(Activity host,NexusZipBrowser archive,Executor executor,BooleanSupplier live,
                            Guard guard,IntConsumer jump){
        return show(host,archive,executor,live,guard,jump,null);
    }
    static AlertDialog show(Activity host,NexusZipBrowser archive,Executor executor,BooleanSupplier live,
                            Guard guard,IntConsumer jump,Consumer<SeekableZip.PathHit> openText){
        LinearLayout body=new LinearLayout(host);body.setOrientation(LinearLayout.VERTICAL);
        int padding=(int)(16*host.getResources().getDisplayMetrics().density);body.setPadding(padding,padding,padding,0);
        EditText query=new EditText(host);query.setSingleLine(true);query.setHint("Find an archive path");body.addView(query);
        Button find=new Button(host);find.setText("Find");body.addView(find);
        TextView status=new TextView(host);body.addView(status);
        ListView list=new ListView(host);body.addView(list,new LinearLayout.LayoutParams(-1,Math.max(180,(int)(host.getResources().getDisplayMetrics().heightPixels*0.35))));
        LinearLayout nav=new LinearLayout(host);Button prev=new Button(host),next=new Button(host);
        prev.setText("Previous");next.setText("Next");nav.addView(prev);nav.addView(next);body.addView(nav);
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle("Find archive path").setView(body).setNegativeButton("Close",null).create();
        class Search{
            int generation;long cursor,forward=-1;String key="";
            android.os.CancellationSignal pending;
            void cancel(){generation++;if(pending!=null){pending.cancel();pending=null;}}
            final ArrayDeque<Long> back=new ArrayDeque<>();
            void reset(){key=query.getText().toString().trim();cursor=0;back.clear();read();}
            void read(){
                cancel();int request=generation;long after=cursor;String term=key;
                android.os.CancellationSignal signal=new android.os.CancellationSignal();pending=signal;
                status.setText("Searching archive paths…");prev.setEnabled(false);next.setEnabled(false);list.setEnabled(false);
                executor.execute(()->{
                    List<SeekableZip.PathHit> hits;
                    try{guard.verify();signal.throwIfCanceled();hits=archive.find(term,after,37,signal);guard.verify();signal.throwIfCanceled();}
                    catch(Exception unavailable){
                        host.runOnUiThread(()->{if(generation==request&&dialog.isShowing())status.setText("Archive directory unavailable");});return;
                    }
                    boolean more=hits.size()>36;if(more)hits=new ArrayList<>(hits.subList(0,36));
                    List<SeekableZip.PathHit> results=List.copyOf(hits);long following=more?results.get(results.size()-1).ordinal():-1;
                    host.runOnUiThread(()->{
                        if(generation!=request||!dialog.isShowing()||!live.getAsBoolean())return;
                        forward=following;List<String> labels=new ArrayList<>(results.size());
                        for(var hit:results)labels.add(NexusArchiveInspection.literal(hit.path())+"\n"+
                            android.text.format.Formatter.formatFileSize(host,hit.bytes()));
                        list.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_list_item_1,labels));
                        list.setOnItemClickListener((parent,view,index,id)->{
                            if(generation!=request||!live.getAsBoolean())return;
                            SeekableZip.PathHit selected=results.get(index);
                            if(openText!=null&&NexusArchiveMemberText.kind(selected.path())!=null){
                                dialog.dismiss();openText.accept(selected);return;
                            }
                            long target=(selected.ordinal()-1)/100L;
                            if(target>Integer.MAX_VALUE)return;
                            dialog.dismiss();jump.accept((int)target);
                        });
                        status.setText(results.isEmpty()?"No matching paths":results.size()+" matching paths shown");
                        list.setEnabled(true);prev.setEnabled(!back.isEmpty());next.setEnabled(forward>=0);
                    });
                });
            }
        }
        Search search=new Search();
        find.setOnClickListener(v->search.reset());
        query.setOnEditorActionListener((v,action,event)->{
            if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)return false;search.reset();return true;
        });query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        prev.setOnClickListener(v->{if(!search.back.isEmpty()){search.cursor=search.back.pop();search.read();}});
        next.setOnClickListener(v->{if(search.forward>=0){search.back.push(search.cursor);search.cursor=search.forward;search.read();}});
        dialog.setOnDismissListener(ignored->search.cancel());
        dialog.show();search.reset();return dialog;
    }
}
