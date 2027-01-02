package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.os.CancellationSignal;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;
import java.util.function.Consumer;

/** A contextual, read-only document session. Work and evidence are scoped to
 * the exact reader source; neither questions nor extracted text become global
 * Gallery search entries. Closing the dialogue cancels its own work only. */
public final class NexusDocumentReaderActions {
    private NexusDocumentReaderActions(){}
    @FunctionalInterface interface Analyzer {
        NexusDocumentComprehension.Result analyze(int first,int last,String question,String prior,String detail,CancellationSignal stop)throws Exception;
    }
    public static void show(Activity host, Uri source, String mime, String title, String sha,
                            int page, int count, boolean ask, IntConsumer citation){
        Objects.requireNonNull(source);Objects.requireNonNull(sha);
        open(host,title,page,count,ask,(first,last,question,prior,detail,stop)->{
            NexusRegistry.Item original=NexusReaderActivity.registeredOriginal(host.getApplicationContext(),source,sha);
            var result=NexusDocumentComprehension.analyze(host.getApplicationContext(),original,first,last,question,prior,detail,stop);
            if(!original.registeredSelectionKey().equals(NexusReaderActivity.registeredOriginal(host.getApplicationContext(),source,sha).registeredSelectionKey()))
                throw new IOException("Opened document changed during analysis. Reopen it and retry.");
            return result;
        },citation,null,null);
    }
    public static void showDirect(Activity host,String title,int page,int count,boolean ask,
            NexusDocumentComprehension.SectionProvider provider,IntConsumer citation){
        Objects.requireNonNull(provider);
        open(host,title,page,count,ask,(first,last,question,prior,detail,stop)->
            NexusDocumentComprehension.analyze(host.getApplicationContext(),provider,first,last,question,prior,detail,stop),citation,provider,null);
    }
    /** The complete spreadsheet analysis follows the exact indexed cell
     * sequence. Current visual pages and selected passages use the reader
     * projection rather than confusing cell ordinals with its grid pages. */
    public static void showGrid(Activity host,Uri source,String title,String sha,int page,int count,boolean ask,
            NexusDocumentComprehension.SectionProvider direct,IntConsumer pageCitation,Consumer<NexusDocumentComprehension.Citation> cellCitation){
        open(host,title,page,count,ask,(first,last,question,prior,detail,stop)->{
            if(first!=-1)return NexusDocumentComprehension.analyze(host.getApplicationContext(),direct,first,last,question,prior,detail,stop);
            NexusRegistry.Item original=NexusReaderActivity.registeredOriginal(host.getApplicationContext(),source,sha);
            var result=NexusDocumentComprehension.analyze(host.getApplicationContext(),original,first,last,question,prior,detail,stop);
            if(!original.registeredSelectionKey().equals(NexusReaderActivity.registeredOriginal(host.getApplicationContext(),source,sha).registeredSelectionKey()))throw new IOException("Selected spreadsheet changed");
            return result;
        },pageCitation,direct,cellCitation);
    }
    private static void open(Activity host,String title,int page,int count,boolean ask,Analyzer analyzer,
            IntConsumer citation,NexusDocumentComprehension.SectionProvider direct,Consumer<NexusDocumentComprehension.Citation> fullGridCitation){
        if(host.isFinishing()||host.isDestroyed()||count<1)return;
        final int current=Math.max(0,Math.min(count-1,page));
        final ExecutorService executor=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"nexus-document-understanding");t.setDaemon(true);return t;});
        int pad=(int)(16*host.getResources().getDisplayMetrics().density+.5f);
        ScrollView scroll=new ScrollView(host); LinearLayout panel=new LinearLayout(host);
        panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(pad,pad,pad,pad);scroll.addView(panel);
        TextView header=new TextView(host);header.setText(title==null?"Opened document":title);header.setTextColor(NexusViewRoles.TEXT);header.setTextSize(15);panel.addView(header);
        Spinner scope=new Spinner(host);String[] scopes=direct==null?new String[]{"Entire document","Current section","Section range"}:new String[]{"Entire document","Current section","Section range","Selected passage"};
        scope.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,scopes));panel.addView(scope);
        LinearLayout range=new LinearLayout(host);range.setOrientation(LinearLayout.HORIZONTAL);
        EditText first=new EditText(host),last=new EditText(host);for(EditText field:new EditText[]{first,last}){field.setSingleLine(true);field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);range.addView(field,new LinearLayout.LayoutParams(0,-2,1));}
        first.setHint("First section");last.setHint("Last section");first.setText(Integer.toString(current+1));last.setText(Integer.toString(current+1));panel.addView(range);range.setVisibility(View.GONE);
        EditText passage=new EditText(host);passage.setHint("Exact passage from current section");passage.setMinLines(2);passage.setVisibility(View.GONE);panel.addView(passage);
        TextView passageNote=new TextView(host);passageNote.setText("Select or paste exact source text. It is checked against the current section before analysis.");passageNote.setTextColor(NexusViewRoles.MUTED);passageNote.setVisibility(View.GONE);panel.addView(passageNote);
        TextView choose=new TextView(host);choose.setText("Select from this source section");choose.setTextColor(NexusViewRoles.ACCENT);NexusViewRoles.action(choose);choose.setVisibility(View.GONE);panel.addView(choose);
        NexusDocumentPassageSelector.Selection[] selectedPassage={null};
        if(direct!=null)choose.setOnClickListener(v->NexusDocumentPassageSelector.open(host,direct,current,selection->{selectedPassage[0]=selection;passage.setText(selection.text());}));
        scope.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> v,View item,int option,long id){range.setVisibility(option==2?View.VISIBLE:View.GONE);passage.setVisibility(option==3?View.VISIBLE:View.GONE);passageNote.setVisibility(option==3?View.VISIBLE:View.GONE);choose.setVisibility(option==3?View.VISIBLE:View.GONE);}
            public void onNothingSelected(AdapterView<?> v){}
        });
        Spinner detail=new Spinner(host);detail.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,new String[]{"Brief","Detailed","Comprehensive"}));detail.setSelection(1);panel.addView(detail);
        EditText question=new EditText(host);question.setHint("Ask about this document");question.setMinLines(2);question.setVisibility(ask?View.VISIBLE:View.GONE);panel.addView(question);
        TextView status=new TextView(host);status.setTextColor(NexusViewRoles.MUTED);panel.addView(status);
        TextView answer=new TextView(host);answer.setTextColor(NexusViewRoles.TEXT);answer.setTextIsSelectable(true);answer.setTextSize(15);panel.addView(answer);
        LinearLayout references=new LinearLayout(host);references.setOrientation(LinearLayout.VERTICAL);panel.addView(references);
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle(ask?"Ask":"Summarise").setView(scroll)
            .setNegativeButton("Close",null).setPositiveButton(ask?"Ask":"Summarise",null).create();
        CancellationSignal[] active={null};String[] previous={""}; boolean[] closed={false};
        dialog.setOnDismissListener(d->{closed[0]=true;if(active[0]!=null)active[0].cancel();executor.shutdownNow();});
        dialog.setOnShowListener(v->{Button submit=dialog.getButton(AlertDialog.BUTTON_POSITIVE);submit.setOnClickListener(button->{
            if(closed[0]||active[0]!=null)return;
            int start=-1,end=-1,selected=scope.getSelectedItemPosition();
            if(selected==1||selected==3){start=current;end=current;}
            if(selected==2){try{start=Integer.parseInt(first.getText().toString())-1;end=Integer.parseInt(last.getText().toString())-1;if(start<0||end<start||end>=count)throw new NumberFormatException();}
                catch(NumberFormatException bad){first.setError("Enter an ordered range from 1 to "+count);return;}}
            String prompt=ask?question.getText().toString().trim():"";
            if(ask&&prompt.isBlank()){question.setError("Enter a question");return;}
            String excerpt=selected==3?passage.getText().toString():null;
            if(excerpt!=null&&excerpt.isBlank()){passage.setError("Enter the exact selected passage");return;}
            Long selectedOffset=excerpt!=null&&selectedPassage[0]!=null&&excerpt.equals(selectedPassage[0].text())?selectedPassage[0].utf16Offset():null;
            String depth=new String[]{"brief","detailed","comprehensive"}[detail.getSelectedItemPosition()];
            int from=start,to=end;String prior=previous[0];CancellationSignal stop=new CancellationSignal();active[0]=stop;
            references.removeAllViews();answer.setText("");status.setText("Reading and analysing the selected source…");submit.setEnabled(false);
            executor.submit(()->{
                try{
                    NexusDocumentComprehension.Result result;
                    if(excerpt==null)result=analyzer.analyze(from,to,prompt,prior,depth,stop);
                    else{
                        // Exact matching may span streamed chunks. Never invent
                        // a selected passage or identify an approximate match.
                        direct.verify();
                        var locator=new NexusDocumentPassageLocation(excerpt,selectedOffset);
                        direct.read(current,chunk->{stop.throwIfCanceled();locator.accept(chunk);});
                        var located=locator.result();
                        if(located==null)throw new IOException(locator.ambiguous()?"This passage occurs more than once. Select the intended occurrence from the source section.":"Selected passage was not found at its exact source location.");
                        direct.verify();String sectionTitle=direct.title(current);String sourceCoverage=direct.coverage(current);
                        var selectedProvider=new NexusDocumentComprehension.SectionProvider(){
                            public int count(){return 1;} public String title(int ignored){return sectionTitle;} public String text(int ignored){return excerpt;}
                            public String coverage(int ignored){return sourceCoverage;}
                            public void verify()throws Exception{direct.verify();}
                        };
                        var local=NexusDocumentComprehension.analyze(host.getApplicationContext(),selectedProvider,0,0,prompt,prior,depth,stop);
                        var citations=local.citations().stream().map(c->new NexusDocumentComprehension.Citation(current,c.title(),c.source(),
                            located.codePointOffset()+c.startCodePoint(),located.codePointOffset()+c.endCodePoint(),c.coverage())).toList();
                        result=new NexusDocumentComprehension.Result(local.text(),citations,local.coverage(),local.method());
                    }
                    stop.throwIfCanceled();
                    host.runOnUiThread(()->{
                        if(closed[0]||host.isDestroyed()||active[0]!=stop)return;active[0]=null;submit.setEnabled(true);
                        answer.setText(result.text());status.setText(result.coverage()+"\nMethod: "+result.method().replace('_',' '));
                        if(ask){previous[0]=prompt;question.setText("");question.setHint("Ask a follow-up question");}
                        for(var ref:result.citations()){
                            int location=excerpt==null?ref.section():current;
                            TextView line=new TextView(host);line.setTextColor(NexusViewRoles.ACCENT);line.setText("\n"+ref.title()+(ref.endCodePoint()>ref.startCodePoint()?" · characters "+(ref.startCodePoint()+1)+"–"+ref.endCodePoint():" · empty source value")+"\n"+ref.source()+"\n");line.setTextIsSelectable(true);references.addView(line);
                            boolean cell=from==-1&&fullGridCitation!=null;
                            boolean destinationAvailable=cell||citation!=null;
                            if(!cell&&direct!=null&&(excerpt!=null||direct.passageAddresses())&&location>=0&&location<count&&!ref.source().isBlank()){
                                TextView inspect=new TextView(host);inspect.setText("Inspect exact cited passage");inspect.setTextColor(NexusViewRoles.ACCENT);inspect.setPadding(0,pad/2,0,pad/2);
                                inspect.setOnClickListener(x->NexusDocumentPassageSelector.inspect(host,direct,ref));references.addView(inspect);
                            }
                            if(destinationAvailable&&location>=0&&(cell||location<count)){TextView go=new TextView(host);go.setText(cell?"Open source cell":"Open source section "+(location+1));go.setTextColor(NexusViewRoles.ACCENT);go.setPadding(0,pad/2,0,pad/2);go.setOnClickListener(x->{dialog.dismiss();if(cell)fullGridCitation.accept(ref);else citation.accept(location);});references.addView(go);}
                        }
                    });
                }catch(Exception failure){host.runOnUiThread(()->{if(closed[0]||host.isDestroyed()||active[0]!=stop)return;active[0]=null;submit.setEnabled(true);status.setText(stop.isCanceled()?"Analysis cancelled.":failure.getMessage()==null?"Unable to analyse the selected source. Retry.":failure.getMessage());});}
            });
        });});dialog.show();
    }
    static boolean contains(NexusDocumentComprehension.SectionProvider provider,int index,String exact,CancellationSignal stop)throws Exception{
        final String[] carry={""};final boolean[] found={false};
        provider.read(index,chunk->{stop.throwIfCanceled();if(found[0])return;String text=carry[0]+chunk;found[0]=text.contains(exact);carry[0]=found[0]||exact.length()==1?"":text.substring(Math.max(0,text.length()-exact.length()+1));});
        return found[0];
    }
}
