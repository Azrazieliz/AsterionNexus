package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.openlocal.office.core.BookArchive;
import com.openlocal.office.core.FgFilenameSearch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** The spine remains authoritative: a title is display text, never the
 * location of a chapter. Filtering reads only the parsed title catalogue. */
final class NexusReaderContents {
    private NexusReaderContents(){}
    record Rows(int count,int[] positions){
        int chapter(int at){
            if(at<0||at>=count)return -1;
            return positions==null?at:positions[at];
        }
    }
    static Rows matching(int size,IntFunction<String> titles,String query,BooleanSupplier stop)
            throws InterruptedException {
        if(size<0)throw new IllegalArgumentException();
        if(FgFilenameSearch.needle(query).isEmpty())return new Rows(size,null);
        FgFilenameSearch.Prepared search=new FgFilenameSearch.Prepared(query);
        int[] matches=new int[size];
        int count=0;
        for(int i=0;i<size;i++){
            if(stop.getAsBoolean())throw new InterruptedException();
            if(search.rank((i+1)+" · "+titles.apply(i))>=0)matches[count++]=i;
        }
        return new Rows(count,matches);
    }
    static String visible(String title){
        // A malformed navigation document can use an entire chapter as its
        // label. Do not hand that text to Android's main-thread layout.
        if(title==null)return "";
        if(title.length()<=320)return title;
        int end=Character.isHighSurrogate(title.charAt(319))?319:320;
        return title.substring(0,end)+"…";
    }

    /** The ordinary contents dialog uses exact disk-backed spine windows,
     * not the historical complete int[] of all title matches. */
    static AlertDialog show(Activity host,BookArchive book,int current,ExecutorService worker,IntConsumer select){
        final int PAGE=120,total=book.chapterCount();
        EditText search=new EditText(host);search.setSingleLine(true);search.setHint("Find chapter");
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        ListView list=new ListView(host);TextView status=new TextView(host);
        int inset=(int)(host.getResources().getDisplayMetrics().density*12);
        status.setPadding(inset,0,inset,0);
        LinearLayout body=new LinearLayout(host);body.setOrientation(LinearLayout.VERTICAL);
        body.addView(search,new LinearLayout.LayoutParams(-1,-2));body.addView(status,new LinearLayout.LayoutParams(-1,-2));
        body.addView(list,new LinearLayout.LayoutParams(-1,(int)(host.getResources().getDisplayMetrics().density*320)));
        LinearLayout controls=new LinearLayout(host);android.widget.Button previous=new android.widget.Button(host),next=new android.widget.Button(host);
        previous.setText("Previous");next.setText("Next");controls.addView(previous);controls.addView(next);body.addView(controls);
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle("Contents").setView(body).setNegativeButton("Close",null).create();
        Handler main=new Handler(Looper.getMainLooper());
        class Filter implements TextWatcher {
            Future<?> reading;android.os.CancellationSignal signal;int generation;
            String key="";int after=Math.max(-1,(Math.max(0,current)/PAGE)*PAGE-1),forward=-1;
            java.util.ArrayDeque<Integer> back=new java.util.ArrayDeque<>();
            void cancel(){
                generation++;main.removeCallbacksAndMessages(null);
                if(signal!=null){signal.cancel();signal=null;}
                if(reading!=null){reading.cancel(true);reading=null;}
            }
            void fetch(boolean debounce){
                cancel();int request=generation,start=after;String term=key;
                android.os.CancellationSignal selected=new android.os.CancellationSignal();signal=selected;
                previous.setEnabled(false);next.setEnabled(false);list.setEnabled(false);
                status.setText(term.isBlank()?"Reading contents…":"Searching titles…");
                Runnable launch=()->{
                    if(request!=generation||!dialog.isShowing())return;
                    try{
                        reading=worker.submit(()->{
                            try{
                                java.util.List<BookArchive.ContentsRow> found=book.contentsPage(term,start,PAGE+1,selected);
                                boolean more=found.size()>PAGE;
                                if(more)found=new java.util.ArrayList<>(found.subList(0,PAGE));
                                java.util.List<BookArchive.ContentsRow> rows=java.util.List.copyOf(found);
                                main.post(()->deliver(request,rows,more));
                            }catch(RuntimeException unavailable){
                                main.post(()->{if(request==generation&&dialog.isShowing())status.setText("Chapter contents unavailable");});
                            }
                        });
                    }catch(RejectedExecutionException closed){status.setText("Chapter contents unavailable");}
                };
                if(debounce)main.postDelayed(launch,180L);else launch.run();
            }
            void deliver(int request,java.util.List<BookArchive.ContentsRow> rows,boolean more){
                if(request!=generation||!dialog.isShowing()||host.isFinishing()||host.isDestroyed())return;
                reading=null;signal=null;
                forward=more?rows.get(rows.size()-1).position():-1;
                java.util.ArrayList<String> labels=new java.util.ArrayList<>(rows.size());int selection=0;
                for(int i=0;i<rows.size();i++){
                    BookArchive.ContentsRow row=rows.get(i);
                    labels.add((row.position()+1)+" · "+visible(row.title()));
                    if(key.isBlank()&&row.position()==current)selection=i;
                }
                list.setAdapter(new android.widget.ArrayAdapter<>(host,android.R.layout.simple_list_item_1,labels));
                list.setSelection(selection);list.setEnabled(true);
                status.setText(rows.isEmpty()?"No matching chapters":key.isBlank()?
                    (rows.get(0).position()+1)+"–"+(rows.get(rows.size()-1).position()+1)+" of "+total+" chapters":
                    rows.size()+" matching chapters shown"+(more?" · more available":""));
                previous.setEnabled(!back.isEmpty()||key.isBlank()&&after>=0);next.setEnabled(forward>=0);
                list.setOnItemClickListener((parent,row,at,id)->{
                    if(request!=generation||at<0||at>=rows.size())return;
                    int chapter=rows.get(at).position();dialog.dismiss();select.accept(chapter);
                });
            }
            @Override public void onTextChanged(CharSequence value,int start,int before,int added){
                key=value.toString();after=-1;back.clear();fetch(true);
            }
            @Override public void beforeTextChanged(CharSequence value,int start,int count,int after){}
            @Override public void afterTextChanged(Editable value){}
        }
        Filter filter=new Filter();search.addTextChangedListener(filter);
        previous.setOnClickListener(v->{
            if(!filter.back.isEmpty())filter.after=filter.back.pop();
            else if(filter.key.isBlank()&&filter.after>=0)filter.after=Math.max(-1,filter.after-PAGE);
            else return;
            filter.fetch(false);
        });
        next.setOnClickListener(v->{
            if(filter.forward<0)return;filter.back.push(filter.after);filter.after=filter.forward;filter.fetch(false);
        });
        dialog.setOnDismissListener(d->{search.removeTextChangedListener(filter);filter.cancel();});
        dialog.show();filter.fetch(false);return dialog;
    }
}
