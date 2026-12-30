package com.asterion.nexus;

import android.app.*;
import android.view.*;
import android.widget.*;
import com.openlocal.office.core.SeekableZip;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** The existing archive Find surface. Path lookup remains metadata-only;
 * choosing Text incrementally searches complete verified member text in
 * the exact archive's private derived cache. No member is extracted. */
final class NexusZipPathSearch {
    @FunctionalInterface interface Guard{void verify()throws Exception;}
    static AlertDialog show(Activity host,NexusZipBrowser archive,Executor executor,BooleanSupplier live,
                            Guard guard,IntConsumer jump){
        return show(host,archive,executor,live,guard,jump,null,null,null);
    }
    static AlertDialog show(Activity host,NexusZipBrowser archive,Executor executor,BooleanSupplier live,
                            Guard guard,IntConsumer jump,Consumer<SeekableZip.PathHit> openText){
        return show(host,archive,executor,live,guard,jump,openText,null,null);
    }
    static AlertDialog show(Activity host,NexusZipBrowser archive,Executor executor,BooleanSupplier live,
                            Guard guard,IntConsumer jump,Consumer<SeekableZip.PathHit> openText,String parentWitness,
                            BiConsumer<NexusZipTextCatalogue.Hit,String> openMatch){
        boolean contentAvailable=NexusArchiveMemberText.witness(parentWitness)&&openMatch!=null;
        LinearLayout body=new LinearLayout(host);body.setOrientation(LinearLayout.VERTICAL);
        int padding=(int)(16*host.getResources().getDisplayMetrics().density);body.setPadding(padding,padding,padding,0);
        RadioGroup population=new RadioGroup(host);population.setOrientation(LinearLayout.HORIZONTAL);
        RadioButton paths=new RadioButton(host),texts=new RadioButton(host);
        paths.setId(View.generateViewId());texts.setId(View.generateViewId());paths.setText("Paths");texts.setText("Text");
        population.addView(paths);population.addView(texts);population.check(paths.getId());
        if(contentAvailable)body.addView(population);
        EditText query=new EditText(host);query.setSingleLine(true);query.setHint("Find an archive path");
        query.setSaveEnabled(false);query.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        query.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        body.addView(query);
        Button find=new Button(host);find.setText("Find");body.addView(find);
        TextView status=new TextView(host);body.addView(status);
        ListView list=new ListView(host);body.addView(list,new LinearLayout.LayoutParams(-1,Math.max(180,(int)(host.getResources().getDisplayMetrics().heightPixels*0.35))));
        LinearLayout nav=new LinearLayout(host);Button prev=new Button(host),next=new Button(host);
        prev.setText("Previous");next.setText("Next");nav.addView(prev);nav.addView(next);body.addView(nav);
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle(contentAvailable?"Find in archive":"Find archive path")
            .setView(body).setNegativeButton("Close",null).create();
        class Search{
            int generation;long cursor,forward=-1;String key="";
            NexusZipTextCatalogue.Position textCursor=NexusZipTextCatalogue.Position.START,textForward;
            boolean content;
            android.os.CancellationSignal pending;Future<?> running;
            void cancel(){generation++;if(pending!=null){pending.cancel();pending=null;}if(running!=null){running.cancel(true);running=null;}}
            final ArrayDeque<Long> back=new ArrayDeque<>();
            final ArrayDeque<NexusZipTextCatalogue.Position> textBack=new ArrayDeque<>();
            boolean current(int request){return generation==request&&dialog.isShowing()&&live.getAsBoolean()&&!host.isDestroyed();}
            void reset(){
                key=query.getText().toString().trim();cursor=0;back.clear();textBack.clear();textCursor=NexusZipTextCatalogue.Position.START;
                read(true);
            }
            void dispatch(Runnable task){
                if(executor instanceof ExecutorService worker)running=worker.submit(task);else executor.execute(task);
            }
            void read(boolean initial){
                cancel();int request=generation;String term=key;
                android.os.CancellationSignal signal=new android.os.CancellationSignal();pending=signal;
                prev.setEnabled(false);next.setEnabled(false);list.setEnabled(false);
                if(content){
                    if(!NexusArchiveMemberText.canFind(term)){
                        status.setText("Enter a word or phrase to search verified archive text.");list.setAdapter(null);return;
                    }
                    readText(request,term,signal,initial);return;
                }
                long after=cursor;status.setText("Searching archive paths…");
                dispatch(()->{
                    List<SeekableZip.PathHit> hits;
                    try{guard.verify();signal.throwIfCanceled();hits=archive.find(term,after,37,signal);guard.verify();signal.throwIfCanceled();}
                    catch(Exception unavailable){host.runOnUiThread(()->{if(current(request))status.setText("Archive directory unavailable");});return;}
                    boolean more=hits.size()>36;if(more)hits=new ArrayList<>(hits.subList(0,36));
                    List<SeekableZip.PathHit> results=List.copyOf(hits);long following=more?results.get(results.size()-1).ordinal():-1;
                    host.runOnUiThread(()->{
                        if(!current(request))return;
                        forward=following;List<String> labels=new ArrayList<>(results.size());
                        for(var hit:results)labels.add(NexusArchiveInspection.literal(hit.path())+"\n"+
                            android.text.format.Formatter.formatFileSize(host,hit.bytes()));
                        list.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_list_item_1,labels));
                        list.setOnItemClickListener((parent,view,index,id)->{
                            if(!current(request))return;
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
            void readText(int request,String term,android.os.CancellationSignal signal,boolean initial){
                final NexusZipTextCatalogue.Position after=textCursor;
                status.setText("Searching verified archive text…");
                dispatch(()->{
                    try{
                        guard.verify();signal.throwIfCanceled();
                        try(NexusZipTextCatalogue catalogue=NexusZipTextCatalogue.open(host,parentWitness,archive.files())){
                            NexusZipTextCatalogue.Coverage coverage=catalogue.coverage(false);
                            // Only a new explicit Find retries deferred
                            // members after the initial complete inventory.
                            String paused="";
                            if(initial&&coverage.finished()&&coverage.deferred()>0)try{
                                coverage=catalogue.advance(archive,guard,signal,true);
                            }catch(Exception unavailable){
                                signal.throwIfCanceled();guard.verify();coverage=catalogue.coverage(false);
                                paused="\nRetry paused; prior verified text retained.";
                            }
                            List<NexusZipTextCatalogue.Hit> hits=catalogue.find(archive,term,after,37,guard,signal);
                            while(hits.size()<37&&!coverage.finished()&&!coverage.busy()){
                                signal.throwIfCanceled();
                                long before=coverage.inspected();
                                try{coverage=catalogue.advance(archive,guard,signal,false);}
                                catch(Exception unavailable){
                                    signal.throwIfCanceled();guard.verify();coverage=catalogue.coverage(false);
                                    // A genuine storage/transport interruption
                                    // cannot erase already verified matches.
                                    paused="\nIndexing paused; retry Find when the original and space are available.";
                                    hits=catalogue.find(archive,term,after,37,guard,signal);break;
                                }
                                final String progress=coverage.label();
                                host.runOnUiThread(()->{if(current(request))status.setText("Indexing archive text…\n"+progress);});
                                if(coverage.inspected()<=before&&!coverage.busy())break;
                                hits=catalogue.find(archive,term,after,37,guard,signal);
                            }
                            final NexusZipTextCatalogue.Coverage completed=coverage;
                            final String interruption=paused;
                            boolean more=hits.size()>36;if(more)hits=new ArrayList<>(hits.subList(0,36));
                            final List<NexusZipTextCatalogue.Hit> results=List.copyOf(hits);
                            final NexusZipTextCatalogue.Position following=!results.isEmpty()&&(more||!completed.finished())?
                                results.get(results.size()-1).position():null;
                            guard.verify();signal.throwIfCanceled();
                            host.runOnUiThread(()->{
                                if(!current(request))return;
                                textForward=following;List<String> labels=new ArrayList<>(results.size());
                                for(var hit:results)labels.add(NexusArchiveInspection.literal(hit.path())+" · Page "+(hit.position().page()+1)+
                                    "\n"+hit.match().anchor().excerpt());
                                list.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_list_item_1,labels));
                                list.setOnItemClickListener((parent,view,index,id)->{
                                    if(!current(request))return;
                                    NexusZipTextCatalogue.Hit selected=results.get(index);dialog.dismiss();openMatch.accept(selected,term);
                                });
                                status.setText((results.isEmpty()?"No matching verified text shown":results.size()+" matching text results")+
                                    "\n"+completed.label()+interruption);
                                list.setEnabled(true);prev.setEnabled(!textBack.isEmpty());next.setEnabled(textForward!=null);
                            });
                        }
                    }catch(Exception unavailable){
                        host.runOnUiThread(()->{if(current(request))status.setText("Archive text index incomplete or unavailable. Verified prior work retained; retry Find.");});
                    }
                });
            }
        }
        Search search=new Search();
        population.setOnCheckedChangeListener((group,checked)->{
            search.cancel();search.content=contentAvailable&&checked==texts.getId();query.setHint(search.content?"Find member text":"Find an archive path");search.reset();
        });
        find.setOnClickListener(v->search.reset());
        query.setOnEditorActionListener((v,action,event)->{
            if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)return false;search.reset();return true;
        });query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH|android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        prev.setOnClickListener(v->{
            if(search.content){if(!search.textBack.isEmpty()){search.textCursor=search.textBack.pop();search.read(false);}}
            else if(!search.back.isEmpty()){search.cursor=search.back.pop();search.read(false);}
        });
        next.setOnClickListener(v->{
            if(search.content){
                if(search.textForward!=null){search.textBack.push(search.textCursor);search.textCursor=search.textForward;search.read(false);}
            }else if(search.forward>=0){search.back.push(search.cursor);search.cursor=search.forward;search.read(false);}
        });
        dialog.setOnDismissListener(ignored->search.cancel());
        dialog.show();if(dialog.getWindow()!=null)dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        search.reset();return dialog;
    }
}
