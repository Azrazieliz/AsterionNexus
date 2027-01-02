package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

import static com.asterion.nexus.NexusStructuredProjection.*;

/** Private structured Gallery viewer. A human presentation is a projection
 * of the selected immutable reading session, not a rewrite or a second
 * Library object. Source text can be revisited from every visible field. */
public final class NexusStructuredFileActivity extends Activity {
    public static boolean supports(String mime,String name){return NexusStructuredProjection.resolve(mime,name)!=null;}
    private final ExecutorService ingest=Executors.newSingleThreadExecutor();
    private final ExecutorService viewing=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private volatile boolean closed,complete,sourceValid;
    private volatile String problem="",identity,coverage="source_structure";
    private volatile NexusStructuredStore store;
    private NexusSpreadsheetStream.Scratch scratch;
    private volatile InputStream activeInput;
    private Uri source,bound;
    private String title,mime,restoredIdentity;
    private Format format;
    private long currentPage,rawOffset,restoredPage,restoredRaw,lastRows=-1,lastChars=-1;
    private boolean original,restoredOriginal,displayPending,restored=false;
    private int renderToken;
    private long rawLimit=-1,restoredRawLimit=-1,visibleRawStart=-1,visibleRawEnd=-1;
    private LinearLayout panel;
    private ScrollView scroll;
    private TextView status,counter,previous,next,toggle;
    private String usageSession=NexusUsageEvidence.session();
    private boolean usageChosen;
    private Runnable pulse=new Runnable(){@Override public void run(){
        if(closed)return;
        NexusStructuredStore s=store;
        if(s!=null){
            long rows=s.factCount(),chars=s.rawCount();
            // Do not jump the visible position merely because background
            // preparation grew. Refresh only the currently open edge page.
            boolean grew=rows!=lastRows||chars!=lastChars;
            boolean edge=original?rawOffset+NexusStructuredStore.RAW>=lastChars:(currentPage+1)*NexusStructuredStore.FACTS>=lastRows;
            lastRows=rows;lastChars=chars;
            if(grew&&edge&&!displayPending)render();
            updateControls();
        }else status.setText(problem.isEmpty()?"Opening selected source…":problem);
        if(!complete)ui.postDelayed(this,500L);
        else if(s!=null&&!displayPending)render();
    }};
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        source=getIntent().getData();title=getIntent().getStringExtra("title");
        if(title==null||title.isBlank())title="Structured file";
        mime=NexusFileOpen.resolveMime(getIntent().getType(),title);
        format=resolve(mime,title);
        if(source==null||format==null){finish();return;}
        if(saved!=null){
            restoredIdentity=saved.getString("source_revision");restoredPage=saved.getLong("page");restoredRaw=saved.getLong("offset");restoredRawLimit=saved.getLong("raw_limit",-1);restoredOriginal=saved.getBoolean("original");
            usageSession=saved.getString("usage_session",usageSession);usageChosen=saved.getBoolean("usage_chosen");
        }
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(NexusViewRoles.CANVAS);
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);top.setPadding(dp(8),0,dp(8),0);
        TextView back=action("‹",()->finish());top.addView(back);
        TextView heading=text(title,18,NexusViewRoles.TEXT);heading.setMaxLines(2);heading.setGravity(Gravity.CENTER_VERTICAL);top.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        TextView menu=action("⋯",()->{});menu.setOnClickListener(v->showMenu(menu));top.addView(menu);root.addView(top);
        status=text("Opening selected source…",12,NexusViewRoles.MUTED);status.setPadding(dp(16),dp(4),dp(16),dp(4));root.addView(status);
        scroll=new ScrollView(this);scroll.setFillViewport(true);
        panel=new LinearLayout(this);panel.setPadding(dp(16),dp(8),dp(16),dp(12));panel.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(panel);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout bottom=new LinearLayout(this);bottom.setGravity(Gravity.CENTER_VERTICAL);
        previous=action("‹",()->advance(-1));bottom.addView(previous);
        counter=action("Page",()->jump());counter.setGravity(Gravity.CENTER);bottom.addView(counter,new LinearLayout.LayoutParams(0,-2,1));
        toggle=action("Original",this::toggleView);bottom.addView(toggle);
        next=action("›",()->advance(1));bottom.addView(next);root.addView(bottom);
        NexusViewRoles.install(this,root);
        updateControls();
        ingest.submit(this::prepare);
        ui.post(pulse);
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(String value,int size,int color){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);return t;
    }
    private TextView action(String label,Runnable operation){
        TextView t=text(label,14,NexusViewRoles.ACCENT);t.setGravity(Gravity.CENTER);t.setPadding(dp(10),dp(8),dp(10),dp(8));
        NexusViewRoles.action(t);t.setOnClickListener(v->operation.run());return t;
    }
    private void toggleView(){
        if(format==Format.SQLITE||original){original=!original;scroll.scrollTo(0,0);render();return;}
        NexusStructuredStore s=store;if(s==null)return;
        long page=currentPage;
        viewing.submit(()->{try{
            List<Fact> rows=s.page(page);
            Fact first=rows.stream().filter(f->f.source().offset()>=0||f.source().line()>0).findFirst().orElse(null);
            long offset=s.rawAnchor(first==null?0:first.source().offset()>=0?first.source().offset():s.lineOffset(first.source().line()));
            ui.post(()->{if(!closed){original=true;rawOffset=offset;rawLimit=-1;scroll.scrollTo(0,0);render();}});
        }catch(Exception e){ui.post(()->{if(!closed)status.setText("Original source location unavailable");});}});
    }
    private void updateControls(){
        NexusStructuredStore s=store;
        long pages=s==null?0:s.pages(),chars=s==null?0:s.rawCount();
        String state=complete?"":" • preparing";
        if(!problem.isEmpty())status.setText(problem);
        else if(!complete)status.setText("Preparing selected source incrementally • "+(s==null?0:s.factCount())+" observations");
        else status.setText((format==Format.SQLITE?"Read-only database projection":"Read-only source projection • original retained")+
            (s!=null&&s.notices()>0?" • source notices present":""));
        boolean raw=original&&format!=Format.SQLITE;
        if(raw){
            long start=!displayPending&&visibleRawStart>=0?visibleRawStart:rawOffset;
            long end=!displayPending&&visibleRawEnd>=0?visibleRawEnd:nominalRawEnd();
            counter.setText("Character "+(chars==0?0:start+1)+" / "+chars+state);
            previous.setEnabled(!displayPending&&rawOffset>0);next.setEnabled(!displayPending&&(end<chars||!complete));toggle.setText("Presentation");
        }
        else{counter.setText("Section "+(currentPage+1)+" / "+Math.max(1,pages)+state);previous.setEnabled(currentPage>0);next.setEnabled(currentPage+1<pages||!complete);toggle.setText(format==Format.SQLITE?(original?"Presentation":"Exact cells"):(original?"Presentation":"Original"));}
        toggle.setEnabled(s!=null);counter.setEnabled(s!=null);
    }
    private void showMenu(View anchor){
        PopupMenu m=new PopupMenu(this,anchor);
        if(complete&&sourceValid&&store!=null&&store.pages()>0){
            m.getMenu().add("Summarise");m.getMenu().add("Ask");
        }
        if(format==Format.CSV&&!NexusArchiveMemberProvider.owns(this,source))m.getMenu().add("Spreadsheet");
        m.getMenu().add("Go to section");
        m.setOnMenuItemClickListener(item->{String chosen=item.getTitle().toString();
            if(chosen.equals("Ask")||chosen.equals("Summarise"))understand(chosen.equals("Ask"));
            else if(chosen.equals("Spreadsheet")){
                Intent intent=new Intent(this,NexusReaderActivity.class).setDataAndType(bound==null?source:bound,"text/csv").putExtra("title",title)
                    .putExtra(NexusFileOpen.REVIEW_INSPECTION,NexusFileOpen.reviewInspection(this))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(intent);
            }else jump();
            return true;
        });m.show();
    }
    private void understand(boolean ask){
        NexusStructuredStore s=store;
        if(!complete||!sourceValid||s==null||s.pages()==0)return;
        if(s.pages()>Integer.MAX_VALUE){status.setText("Select a smaller analysis scope; the range exceeds this reader's section address space.");return;}
        int count=(int)s.pages();
        NexusDocumentReaderActions.showDirect(this,title,(int)Math.min(currentPage,count-1),count,ask,new NexusDocumentComprehension.SectionProvider(){
            public int count(){return count;}
            public String title(int section){return "Structured section "+(section+1);}
            public String coverage(int section){return coverage;}
            public void verify()throws Exception{if(closed||!sourceValid||s!=store)throw new IOException("Selected source session closed");}
            public void read(int section,java.util.function.Consumer<String> target)throws Exception{
                verify();
                for(Fact f:s.page(section)){
                    if(f.kind()==Kind.END||f.kind()==Kind.FIELD)continue;
                    target.accept(f.path()+" — "+f.label()+": "+f.value()+" ("+f.source().display()+", "+f.kind()+").\n");
                }
            }
            public String text(int section)throws Exception{StringBuilder b=new StringBuilder();read(section,b::append);return b.toString();}
            public boolean passageAddresses(){return !coverage.equals("source_structure")||!(format==Format.CSV||format==Format.TSV||format==Format.JSON||format==Format.JSONL||format==Format.XML);}
            public boolean structuredEvidence(int first,int last,java.util.function.Consumer<NexusDocumentComprehensionCore.Evidence> target,android.os.CancellationSignal stop)throws Exception{
                if(!coverage.equals("source_structure"))return false;
                if(format==Format.CSV||format==Format.TSV){
                    NexusStructuredTableEvidence.scan(s::page,first,last,target,stop::throwIfCanceled,Math.max(8192L,Runtime.getRuntime().freeMemory()/32));
                    return true;
                }
                if(format==Format.JSON||format==Format.JSONL||format==Format.XML){
                    NexusStructuredFieldEvidence.scan(s::page,first,last,target,stop::throwIfCanceled);return true;
                }
                return false;
            }
        },section->{original=false;currentPage=section;scroll.scrollTo(0,0);render();});
    }
    private long nominalRawEnd(){return rawLimit>=0?rawLimit:rawOffset>Long.MAX_VALUE-NexusStructuredStore.RAW?Long.MAX_VALUE:rawOffset+NexusStructuredStore.RAW;}
    private void advance(int direction){
        NexusStructuredStore s=store;if(s==null)return;
        if(original&&format!=Format.SQLITE){
            if(displayPending)return; // A tap cannot advance from a stale visible window.
            if(direction>0){
                long requested=nominalRawEnd();
                if(requested>=s.rawCount()||requested==rawOffset)return;
                rawOffset=requested;rawLimit=-1;
            }else{
                long previousEnd=rawOffset;
                rawOffset=Math.max(0,previousEnd-NexusStructuredStore.RAW);
                rawLimit=previousEnd;
            }
        }else{currentPage=Math.max(0,Math.min(Math.max(0,s.pages()-1),currentPage+direction));}
        scroll.scrollTo(0,0);usage();render();
    }
    private void jump(){
        NexusStructuredStore s=store;if(s==null)return;
        boolean raw=original&&format!=Format.SQLITE;
        EditText input=new EditText(this);input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint(raw?"Character number":"Section number");
        new AlertDialog.Builder(this).setTitle(raw?"Go to source character":"Go to section")
            .setView(input).setNegativeButton("Cancel",null).setPositiveButton("Go",(d,w)->{
                try{
                    long n=Long.parseLong(input.getText().toString())-1;
                    if(n<0||n>=(raw?s.rawCount():s.pages()))throw new NumberFormatException();
                    if(raw){viewing.submit(()->{try{
                        long anchor=s.rawAnchor(n);
                        ui.post(()->{if(!closed&&original&&s==store){rawOffset=anchor;rawLimit=-1;scroll.scrollTo(0,0);usage();render();}});
                    }catch(IOException unavailable){ui.post(()->{if(!closed)status.setText("Source location unavailable");});}});return;}
                    currentPage=n;scroll.scrollTo(0,0);usage();render();
                }catch(NumberFormatException e){Toast.makeText(this,"That location isn't prepared",Toast.LENGTH_SHORT).show();}
            }).show();
    }
    private void openSource(Fact fact){
        if(format==Format.SQLITE){original=true;render();return;}
        NexusStructuredStore s=store;if(s==null)return;
        long requested=fact.source().offset(),line=fact.source().line();
        viewing.submit(()->{try{
            long location=s.rawAnchor(requested>=0?requested:line>0?s.lineOffset(line):0);
            ui.post(()->{if(!closed){original=true;rawOffset=location;rawLimit=-1;scroll.scrollTo(0,0);usage();render();}});
        }catch(Exception e){ui.post(()->{if(!closed)status.setText("Source location unavailable");});}});
    }
    private void render(){
        NexusStructuredStore s=store;if(s==null||closed)return;
        final boolean raw=original&&format!=Format.SQLITE,exact=original;
        final long page=currentPage,offset=rawOffset,end=nominalRawEnd();
        final int request=++renderToken;
        displayPending=true;
        viewing.submit(()->{
            try{
                if(raw){
                    NexusStructuredStore.RawWindow value=s.rawWindow(offset,end,complete);
                    ui.post(()->{if(closed||request!=renderToken)return;displayPending=false;
                        visibleRawStart=value.start();visibleRawEnd=value.end();showRaw(value.text());updateControls();});
                }else{
                    List<Fact> rows=s.page(page);
                    Interpretation layout=s.interpretation(format);
                    ui.post(()->{if(closed||request!=renderToken)return;displayPending=false;showFacts(rows,layout,exact);updateControls();});
                }
            }catch(Exception e){ui.post(()->{if(closed||request!=renderToken)return;displayPending=false;status.setText("Could not read the prepared source section");});}
        });
    }
    private void showRaw(String value){
        int y=scroll.getScrollY();panel.removeAllViews();
        TextView description=text("Exact decoded source text • whitespace and line endings retained",12,NexusViewRoles.MUTED);panel.addView(description);
        TextView view=text(value,14,NexusViewRoles.TEXT);view.setTypeface(Typeface.MONOSPACE);view.setTextIsSelectable(true);
        HorizontalScrollView horizontal=new HorizontalScrollView(this);horizontal.addView(view);panel.addView(horizontal);
        scroll.post(()->scroll.scrollTo(0,y));
    }
    private void showFacts(List<Fact> rows,Interpretation interpretation,boolean exact){
        int y=scroll.getScrollY();panel.removeAllViews();
        TextView note=text(exact?"Original logical cells • storage types and source locations": "Presentation · "+interpretation.evidence(),12,NexusViewRoles.MUTED);
        note.setPadding(0,0,0,dp(12));panel.addView(note);
        if(!exact&&interpretation.layout()==Layout.TABLE){showTable(rows);scroll.post(()->scroll.scrollTo(0,y));return;}
        if(!exact&&(interpretation.layout()==Layout.RECORDS||interpretation.layout()==Layout.CHRONOLOGICAL||interpretation.layout()==Layout.NARRATIVE)){
            showRecords(rows,interpretation);scroll.post(()->scroll.scrollTo(0,y));return;
        }
        for(Fact f:rows){
            if(!exact&&(f.kind()==Kind.FIELD||f.kind()==Kind.END))continue;
            int depth=Math.min(8,Math.max(0,f.path().split("/",-1).length-2));
            LinearLayout group=new LinearLayout(this);group.setOrientation(LinearLayout.VERTICAL);
            group.setPadding(dp(depth*6),dp(5),0,dp(5));
            String label=exact?f.label():f.displayLabel();
            TextView key=text(label+(f.part()>1?" · part "+f.part():""),f.structural()?17:14,f.structural()?NexusViewRoles.ACCENT:NexusViewRoles.MUTED);key.setTextIsSelectable(true);group.addView(key);
            if(!f.structural()||!f.value().isEmpty()){
                TextView value=text(displayValue(f),16,NexusViewRoles.TEXT);value.setTextIsSelectable(true);
                if(f.kind()==Kind.BINARY||f.kind()==Kind.SCHEMA||exact)value.setTypeface(Typeface.MONOSPACE);group.addView(value);
            }
            TextView details=sourceLink(f);group.addView(details);
            panel.addView(group);
        }
        scroll.post(()->scroll.scrollTo(0,y));
    }
    /** Group unfamiliar repeated record shapes into readable entries. The
     * heading is suggested from actual values, never a domain-specific schema
     * or invented relationship. Every original field and coordinate remains
     * visible under the entry and source order is not rewritten. */
    private void showRecords(List<Fact> rows,Interpretation interpretation){
        String parent=null;
        List<Fact> fields=new ArrayList<>();
        for(Fact f:rows){
            if(f.kind()==Kind.FIELD)continue;
            if(f.structural()){
                drawRecord(parent,fields,interpretation);fields.clear();parent=null;
                if(f.kind()!=Kind.END){
                    TextView group=text(f.displayLabel()+"  "+f.path(),14,NexusViewRoles.MUTED);panel.addView(group);panel.addView(sourceLink(f));
                }
                continue;
            }
            String p=f.path().contains("/")?f.path().substring(0,f.path().lastIndexOf('/')):"";
            if(!Objects.equals(parent,p)&&!fields.isEmpty()){drawRecord(parent,fields,interpretation);fields.clear();}
            parent=p;fields.add(f);
        }
        drawRecord(parent,fields,interpretation);
    }
    private void drawRecord(String parent,List<Fact> fields,Interpretation interpretation){
        if(fields.isEmpty())return;
        // Deliberately keep insertion order. A chronological suggestion does
        // not reorder unsorted timestamps or assume missing time/subject.
        Fact lead=null;
        if(interpretation.layout()==Layout.CHRONOLOGICAL)lead=fields.stream().filter(f->dateValue(f.value())).findFirst().orElse(null);
        if(interpretation.layout()==Layout.NARRATIVE)lead=fields.stream().filter(f->recordShape(f.path()).equals(interpretation.headingShape())).findFirst().orElse(null);
        if(lead==null)lead=fields.stream().filter(f->f.kind()==Kind.STRING&&f.part()==1&&f.last()&&!f.value().isBlank()&&f.value().length()<=64)
            .min(Comparator.comparingInt(f->f.value().length())).orElse(null);
        TextView heading=text(lead==null?Objects.toString(parent,""):lead.value(),19,NexusViewRoles.ACCENT);
        heading.setPadding(0,dp(9),0,dp(2));heading.setTextIsSelectable(true);panel.addView(heading);
        if(lead!=null)panel.addView(text("Suggested heading from "+lead.label()+" · "+parent,12,NexusViewRoles.MUTED));
        for(Fact f:fields){
            TextView label=text(f.displayLabel()+(f.part()>1?" · part "+f.part():""),13,NexusViewRoles.MUTED);panel.addView(label);
            boolean primary=interpretation.layout()==Layout.NARRATIVE&&recordShape(f.path()).equals(interpretation.proseShape());
            TextView value=text(displayValue(f),primary?18:16,NexusViewRoles.TEXT);value.setTextIsSelectable(true);panel.addView(value);
            panel.addView(sourceLink(f));
        }
    }
    private void showTable(List<Fact> rows){
        HorizontalScrollView horizontal=new HorizontalScrollView(this);
        LinearLayout table=new LinearLayout(this);table.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row=null;
        String parent=null;
        for(Fact f:rows){
            // Preserve row and column order including duplicates/empty cells.
            if(f.kind()==Kind.END||f.kind()==Kind.FIELD)continue;
            if(f.kind()==Kind.ROW){
                TextView heading=text(f.displayLabel()+"  "+f.path(),14,NexusViewRoles.ACCENT);table.addView(heading);row=null;parent=f.path();continue;
            }
            String p=f.path().contains("/")?f.path().substring(0,f.path().lastIndexOf('/')):"";
            if(row==null||!Objects.equals(parent,p)||f.structural()){
                row=new LinearLayout(this);row.setPadding(0,dp(3),0,dp(7));table.addView(row);parent=p;
            }
            LinearLayout cell=new LinearLayout(this);cell.setOrientation(LinearLayout.VERTICAL);cell.setPadding(0,dp(4),dp(16),0);
            TextView key=text(f.displayLabel(),12,NexusViewRoles.MUTED);key.setTextIsSelectable(true);cell.addView(key);
            TextView value=text(displayValue(f),15,NexusViewRoles.TEXT);value.setTextIsSelectable(true);value.setMaxWidth(dp(380));cell.addView(value);
            cell.addView(sourceLink(f));row.addView(cell);
            if(f.structural())row=null;
        }
        horizontal.addView(table);panel.addView(horizontal);
    }
    private String displayValue(Fact f){
        if(f.kind()==Kind.NULL)return f.value().isEmpty()?"null":f.value();
        if(f.value().isEmpty())return f.kind()==Kind.STRING?"(empty string)":f.kind()==Kind.EMPTY?"(empty source value)":f.kind()==Kind.BINARY?"(zero bytes)":"";
        return f.value()+(f.last()?"":"\n[continues in next part]");
    }
    private TextView sourceLink(Fact f){
        String loc=(f.path().isEmpty()?"/":f.path())+" · "+f.source().display()+" · "+f.kind().name().toLowerCase(Locale.ROOT);
        TextView v=text(loc,11,NexusViewRoles.ACCENT);v.setMaxWidth(dp(460));v.setPadding(0,dp(3),0,dp(4));
        v.setOnClickListener(w->openSource(f));v.setOnLongClickListener(w->{
            android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            if(clipboard!=null)clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Source location",loc));return true;
        });
        return v;
    }
    private void usage(){
        if(NexusFileOpen.reviewInspection(this)||!sourceValid)return;
        if(!usageChosen){usageChosen=true;NexusUsageEvidence.observe(getApplicationContext(),source,null,"structured","choose",usageSession,-1L,-1L,false);}
        NexusUsageEvidence.observe(getApplicationContext(),source,null,"structured","view-interaction",usageSession,-1L,-1L,false);
    }
    private String registeredKey(Uri uri)throws IOException{
        NexusRegistry.Item item=NexusLibraryProvider.selectedOriginal(this,uri);
        if(item==null)throw new IOException("Selected original unavailable");
        return item.registeredSelectionKey();
    }
    private void bind()throws Exception{
        bound=source;String selected=getIntent().getStringExtra("reader_selected_identity");
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(source.getAuthority())){
            var item=new NexusFileOpen.PlaybackItem(source,mime,title,selected==null?source.toString():selected);
            var binding=NexusPlaybackHistory.bind(getApplicationContext(),item,restoredIdentity);
            bound=NexusPlaybackHistory.boundCloudUri(source,binding);identity=binding.identity();
        }else if((getPackageName()+".library").equals(source.getAuthority())){
            identity=registeredKey(source);
        }else{
            NexusDeviceRevision revision=NexusDeviceRevision.read(getApplicationContext(),source);
            identity=revision==null?null:revision.identity();
            if("file".equals(source.getScheme())){
                File f=new File(Objects.requireNonNull(source.getPath()));
                identity="selected-file:"+f.length()+":"+f.lastModified()+":"+NexusOriginalStore.sourceKey(source.toString());
            }
        }
        if(restoredIdentity!=null&&!restoredIdentity.equals(identity))throw new IOException("Selected source revision changed. Reopen this file.");
    }
    private void verifyRevision()throws Exception{
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(source.getAuthority())){
            // The complete verification stream has checked content extent/
            // checksum and the current account binding. Never open another file.
            FgTeraboxDocumentsProvider.clientForUri(this,bound);return;
        }
        if(identity==null)return;
        if((getPackageName()+".library").equals(source.getAuthority())){
            if(!identity.equals(registeredKey(source)))throw new IOException("Selected original changed");
        }else if("file".equals(source.getScheme())){
            File f=new File(Objects.requireNonNull(source.getPath()));
            if(!identity.equals("selected-file:"+f.length()+":"+f.lastModified()+":"+NexusOriginalStore.sourceKey(source.toString())))throw new IOException("Selected source changed");
        }else{
            NexusDeviceRevision actual=NexusDeviceRevision.read(getApplicationContext(),source);
            if(actual==null||!identity.equals(actual.identity()))throw new IOException("Selected source changed");
        }
    }
    private InputStream originalStream()throws Exception{
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(bound.getAuthority())){
            var client=FgTeraboxDocumentsProvider.clientForUri(this,bound);
            var revision=FgTeraboxDocumentsProvider.revisionForUri(bound);
            if(revision==null)throw new IOException("Selected TeraBox revision unavailable");
            return client.openCompleteVerificationStream(revision.path,revision);
        }
        InputStream input=getContentResolver().openInputStream(bound);
        if(input==null)throw new FileNotFoundException("Selected source unavailable");return input;
    }
    private Reader decoder(InputStream source)throws IOException{
        BufferedInputStream b=new BufferedInputStream(source,32768);b.mark(512);
        byte[] prefix=b.readNBytes(512);b.reset();Charset charset=StandardCharsets.UTF_8;
        if(prefix.length>=2&&(prefix[0]&255)==0xff&&(prefix[1]&255)==0xfe)charset=StandardCharsets.UTF_16LE;
        else if(prefix.length>=2&&(prefix[0]&255)==0xfe&&(prefix[1]&255)==0xff)charset=StandardCharsets.UTF_16BE;
        else if(format==Format.XML){
            if(prefix.length>=4&&prefix[0]==0&&prefix[1]=='<'&&prefix[2]==0)charset=StandardCharsets.UTF_16BE;
            else if(prefix.length>=4&&prefix[0]=='<'&&prefix[1]==0&&prefix[2]=='?')charset=StandardCharsets.UTF_16LE;
            else{String first=new String(prefix,StandardCharsets.ISO_8859_1);
                Matcher encoding=Pattern.compile("(?is)^\\s*<\\?xml[^?]*\\bencoding\\s*=\\s*(['\"])([^'\"]+)\\1").matcher(first);
                if(encoding.find())try{charset=Charset.forName(encoding.group(2));}catch(RuntimeException invalid){throw new IOException("XML character encoding unsupported");}
            }
        }
        return new InputStreamReader(b,charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
    }
    private void prepare(){
        boolean finishedRead=false;
        try{
            bind();
            scratch=new NexusSpreadsheetStream.Scratch(this,"structured-reader-sessions");
            NexusStructuredStore opened=new NexusStructuredStore(scratch.directory);store=opened;
            if(closed)throw new InterruptedIOException();
            if(restoredIdentity!=null){
                ui.post(()->{if(!closed){restored=true;currentPage=restoredPage;rawOffset=restoredRaw;rawLimit=restoredRawLimit;original=restoredOriginal;}});
            }
            try(InputStream input=originalStream()){
                activeInput=input;
                if(format==Format.SQLITE){
                    coverage="source_database_snapshot";
                    NexusStructuredDatabase.inspect(input,new File(scratch.directory,"selected.sqlite"),opened::append,()->closed);
                    if(opened.notices()>0)coverage="database_snapshot_with_scope_notices";
                }else{
                    Reader captured=opened.capture(decoder(input));
                    Reader nonClosing=new FilterReader(captured){@Override public void close(){}};
                    try{parse(format,nonClosing,opened::append,()->closed);}
                    catch(Exception malformed){
                        if(closed||malformed instanceof InterruptedIOException)throw malformed;
                        // Keep complete raw text when syntax is invalid;
                        // preserve every already-observed fact as partial.
                        problem="Partial presentation: "+(malformed.getMessage()==null?"invalid syntax":malformed.getMessage())+". Original remains available.";
                        coverage="partial_structured_source";
                    }
                    char[] rest=new char[16384];
                    while(captured.read(rest)>=0){if(closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException();}
                    captured.close();
                    if(format==Format.YAML||format==Format.TOML||format==Format.INI)coverage="literal_structure_not_full_grammar";
                    else if(opened.notices()>0)coverage="structured_records_with_source_notices";
                }
                finishedRead=true;
            }finally{activeInput=null;}
            verifyRevision();
            sourceValid=true;
            ui.post(()->{if(!closed){if(!restored)currentPage=rawOffset=0;usage();}});
        }catch(Exception e){
            if(!closed){
                sourceValid=false;
                problem=(finishedRead?"Selected source could not be verified: ":"Unable to completely inspect selected source: ")+(e.getMessage()==null?e.getClass().getSimpleName():e.getMessage());
                // Source changed or decoding/I/O failed; never describe this
                // incomplete snapshot as a verified entire document.
                coverage="incomplete_source";
            }
        }finally{
            complete=true;
            if(closed)dispose();
            else ui.post(()->{if(!closed){updateControls();render();}});
        }
    }
    private synchronized void dispose(){
        NexusStructuredStore s=store;store=null;
        if(s!=null)try{s.close();}catch(IOException ignored){}
        NexusSpreadsheetStream.Scratch lease=scratch;scratch=null;
        if(lease!=null)try{lease.close();}catch(IOException ignored){}
    }
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        if(identity!=null){out.putString("source_revision",identity);out.putLong("page",currentPage);out.putLong("offset",rawOffset);out.putLong("raw_limit",rawLimit);out.putBoolean("original",original);}
        out.putString("usage_session",usageSession);out.putBoolean("usage_chosen",usageChosen);
    }
    @Override protected void onDestroy(){
        closed=true;ui.removeCallbacksAndMessages(null);viewing.shutdownNow();ingest.shutdownNow();
        InputStream input=activeInput;if(input!=null){Thread close=new Thread(()->{try{input.close();}catch(IOException ignored){}},"nexus-structured-close");close.setDaemon(true);close.start();}
        if(complete)dispose();
        if(isFinishing()&&!isChangingConfigurations())NexusArchiveMemberProvider.release(this,source);
        super.onDestroy();
    }
}
