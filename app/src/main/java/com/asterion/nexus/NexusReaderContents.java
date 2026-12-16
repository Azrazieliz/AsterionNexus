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

    private static final class Chapters extends BaseAdapter {
        final BookArchive book;
        Rows rows;
        Chapters(BookArchive book){this.book=book;rows=new Rows(book.chapterCount(),null);}
        @Override public int getCount(){return rows.count();}
        @Override public long getItemId(int position){return rows.chapter(position);}
        @Override public boolean hasStableIds(){return true;}
        @Override public String getItem(int position){
            int chapter=rows.chapter(position);
            return (chapter+1)+" · "+visible(book.chapterTitle(chapter));
        }
        @Override public View getView(int position,View recycled,ViewGroup parent){
            TextView label=recycled instanceof TextView t?t:(TextView)LayoutInflater.from(parent.getContext())
                .inflate(android.R.layout.simple_list_item_1,parent,false);
            label.setMaxLines(3);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setText(getItem(position));
            label.setTag(rows);
            return label;
        }
        void replace(Rows value){rows=value;notifyDataSetChanged();}
    }

    static AlertDialog show(Activity host,BookArchive book,int current,ExecutorService worker,IntConsumer select){
        Chapters adapter=new Chapters(book);
        EditText search=new EditText(host);
        search.setSingleLine(true);
        search.setHint("Find chapter");
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        ListView list=new ListView(host);
        list.setAdapter(adapter);
        TextView status=new TextView(host);
        int inset=(int)(host.getResources().getDisplayMetrics().density*12);
        status.setPadding(inset,0,inset,0);
        LinearLayout body=new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(search,new LinearLayout.LayoutParams(-1,-2));
        body.addView(status,new LinearLayout.LayoutParams(-1,-2));
        body.addView(list,new LinearLayout.LayoutParams(-1,(int)(host.getResources().getDisplayMetrics().density*320)));
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle("Contents")
            .setView(body).setNegativeButton("Close",null).create();
        int total=book.chapterCount();
        status.setText(total+" chapters");
        Handler main=new Handler(Looper.getMainLooper());
        class Filter implements TextWatcher {
            Future<?> reading;
            int generation;
            void cancel(){
                generation++;
                main.removeCallbacksAndMessages(null);
                if(reading!=null){reading.cancel(true);reading=null;}
            }
            void deliver(int request,Rows rows){
                if(request!=generation||!dialog.isShowing()||host.isFinishing()||host.isDestroyed())return;
                reading=null;
                if(rows==null){status.setText("Could not search chapters. Clear the filter to browse.");return;}
                status.setText(rows.count()==0?"No matching chapters":rows.count()+" of "+total+" chapters");
                adapter.replace(rows);
                list.setSelection(rows.positions()==null?Math.max(current,0):0);
            }
            @Override public void onTextChanged(CharSequence text,int start,int before,int added){
                cancel();
                int request=generation;
                if(text.length()==0){deliver(request,new Rows(total,null));return;}
                adapter.replace(new Rows(0,null));
                if(text.length()>512){status.setText("Use a shorter chapter title.");return;}
                String query=text.toString();
                status.setText("Searching titles…");
                main.postDelayed(()->{
                    if(request!=generation||!dialog.isShowing())return;
                    try{
                        reading=worker.submit(()->{
                            try{
                                Rows found=matching(total,book::chapterTitle,query,Thread.currentThread()::isInterrupted);
                                main.post(()->deliver(request,found));
                            }catch(InterruptedException cancelled){Thread.currentThread().interrupt();}
                            catch(RuntimeException unavailable){main.post(()->deliver(request,null));}
                        });
                    }catch(RejectedExecutionException closed){deliver(request,null);}
                },180L);
            }
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            @Override public void afterTextChanged(Editable s){}
        }
        Filter filter=new Filter();
        search.addTextChangedListener(filter);
        dialog.setOnDismissListener(d->{
            search.removeTextChangedListener(filter);
            filter.cancel();
            search.setText("");
            adapter.replace(new Rows(0,null));
        });
        list.setOnItemClickListener((parent,row,at,id)->{
            int chapter=adapter.rows.chapter(at);
            if(chapter>=0&&id==chapter&&row.getTag()==adapter.rows){
                dialog.dismiss();select.accept(chapter);
            }
        });
        dialog.show();
        if(current>=0&&current<total)list.setSelection(current);
        return dialog;
    }
}
