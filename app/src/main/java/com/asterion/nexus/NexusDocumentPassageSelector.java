package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.CancellationSignal;
import android.widget.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Select literal text from an actual reader section, including long streamed
 * chapters. A private leased UTF-16 projection enables bounded text display;
 * no complete section need fit in one Android text control. */
final class NexusDocumentPassageSelector {
    private static final int VIEWPORT=16_384;
    private NexusDocumentPassageSelector(){}
    record Selection(String text,long utf16Offset){}
    static void open(Activity host,NexusDocumentComprehension.SectionProvider provider,int section,Consumer<Selection> selected){open(host,provider,section,selected,null);}
    static void inspect(Activity host,NexusDocumentComprehension.SectionProvider provider,NexusDocumentComprehension.Citation citation){
        if(citation.source().isEmpty())return;
        open(host,provider,citation.section(),null,citation);
    }
    private static void open(Activity host,NexusDocumentComprehension.SectionProvider provider,int section,Consumer<Selection> selected,NexusDocumentComprehension.Citation citation){
        if(host.isFinishing()||host.isDestroyed())return;
        ExecutorService worker=Executors.newSingleThreadExecutor();CancellationSignal stop=new CancellationSignal();
        LinearLayout root=new LinearLayout(host);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(16,12,16,12);
        TextView status=new TextView(host);status.setText("Preparing the exact source passage…");root.addView(status);
        EditText text=new EditText(host);text.setSingleLine(false);text.setKeyListener(null);text.setTextIsSelectable(true);text.setMinLines(6);text.setMaxLines(18);root.addView(text,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout navigation=new LinearLayout(host);Button prev=new Button(host),next=new Button(host);prev.setText("Previous text");next.setText("Next text");
        navigation.addView(prev,new LinearLayout.LayoutParams(0,-2,1));navigation.addView(next,new LinearLayout.LayoutParams(0,-2,1));root.addView(navigation);
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle(citation==null?"Select source passage":"Inspect cited source passage").setView(root).setNegativeButton(citation==null?"Cancel":"Close",null).setPositiveButton(citation==null?"Use selection":"Close",null).create();
        class State {NexusSpreadsheetStream.Scratch scratch;File source;long characters,offset,citedStart=-1,citedEnd=-1;Window window;boolean closed,loading;}
        State state=new State();
        class Viewport {
            void buttons(){boolean available=state.window!=null&&!state.loading&&!state.closed;prev.setEnabled(available&&state.offset>0);next.setEnabled(available&&state.window.end()<state.characters);dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(citation!=null||available);}
            void render(long requested){
                if(state.closed||state.source==null||state.loading)return;state.loading=true;buttons();
                worker.submit(()->{try{
                    provider.verify();Window value;
                    try(RandomAccessFile file=new RandomAccessFile(state.source,"r")){value=window(file,requested);}
                    stop.throwIfCanceled();provider.verify();host.runOnUiThread(()->{
                        if(state.closed||host.isDestroyed())return;state.window=value;state.offset=value.start();state.loading=false;text.setText(value.text());
                        if(citation!=null&&state.citedStart<value.end()&&state.citedEnd>value.start())text.setSelection((int)Math.max(0,state.citedStart-value.start()),(int)Math.min(value.text().length(),state.citedEnd-value.start()));
                        status.setText("Source characters "+(value.start()+1)+"–"+value.end()+" of "+state.characters+(citation==null?" · select exact text":" · exact source citation"));buttons();
                    });
                }catch(Exception e){host.runOnUiThread(()->{if(!state.closed){state.loading=false;status.setText("Source passage unavailable; reopen the original.");buttons();}});}});
            }
        }
        Viewport viewport=new Viewport();
        dialog.setOnDismissListener(ignored->{state.closed=true;stop.cancel();
            // Queue cleanup after the preparing/read worker so a late-created
            // scratch lease cannot escape final cleanup. Interrupt it only
            // through the cancellation signal and checked stream callbacks.
            worker.submit(()->{if(state.scratch!=null)try{state.scratch.close();}catch(IOException ignoredClose){}});worker.shutdown();});
        dialog.setOnShowListener(ignored->{viewport.buttons();prev.setOnClickListener(v->viewport.render(Math.max(0,state.offset-VIEWPORT)));next.setOnClickListener(v->{if(state.window!=null)viewport.render(state.window.end());});
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{if(citation!=null){dialog.dismiss();return;}int a=text.getSelectionStart(),b=text.getSelectionEnd();if(a<0||b<0||a==b){status.setText("Long-press and select the source words first.");return;}
                String value=text.getText().subSequence(Math.min(a,b),Math.max(a,b)).toString();if(value.isBlank())return;selected.accept(new Selection(value,state.window.start()+Math.min(a,b)));dialog.dismiss();});
            worker.submit(()->{try{
                provider.verify();stop.throwIfCanceled();state.scratch=new NexusSpreadsheetStream.Scratch(host.getApplicationContext(),"document-passages");
                state.source=new File(state.scratch.directory,"section.utf16");long[] chars={0};
                NexusDocumentPassageLocation locator=citation==null?null:NexusDocumentPassageLocation.atCodePoint(citation.source(),citation.startCodePoint());
                try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(state.source)))){
                    provider.read(section,chunk->{stop.throwIfCanceled();try{
                        NexusSpreadsheetStream.available(state.scratch.directory);out.writeChars(chunk);chars[0]=Math.addExact(chars[0],chunk.length());if(locator!=null)locator.accept(chunk);
                    }catch(IOException failure){throw new UncheckedIOException(failure);}});
                }
                provider.verify();stop.throwIfCanceled();state.characters=chars[0];
                if(locator!=null){var match=locator.result();if(match==null)throw new IOException("Citation does not match this section's exact source location. Open the source section instead.");
                    state.citedStart=match.utf16Offset();state.citedEnd=Math.addExact(state.citedStart,citation.source().length());}
                long requested=state.citedStart<0?0:Math.max(0,state.citedStart-1024);
                host.runOnUiThread(()->{if(!state.closed&&!host.isDestroyed())viewport.render(requested);});
            }catch(Exception broken){host.runOnUiThread(()->{if(!state.closed)status.setText(broken.getMessage()==null?"Could not prepare exact source text.":broken.getMessage());});}});
        });dialog.show();
    }
    record Window(long start,long end,String text){}
    static Window window(RandomAccessFile file,long requested)throws IOException{
        long length=file.length();if((length&1L)!=0L)throw new IOException("Truncated source projection");long total=length/2;
        long start=Math.max(0,Math.min(requested,total));if(start>0&&start<total){file.seek(start*2);if(Character.isLowSurrogate(file.readChar()))start--;}
        long end=Math.min(total,start+VIEWPORT);if(end<total&&end>start){file.seek((end-1)*2);if(Character.isHighSurrogate(file.readChar()))end--;}
        StringBuilder text=new StringBuilder((int)(end-start));file.seek(start*2);for(long at=start;at<end;at++)text.append(file.readChar());
        return new Window(start,end,text.toString());
    }
}
