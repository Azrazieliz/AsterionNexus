package org.asterion.runtime;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.*;
import java.io.*;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.asterion.runtime.NativePackage;
import org.asterion.runtime.DocumentPackage;
import org.asterion.runtime.DocumentEditorView;
import org.asterion.runtime.PackageView;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shared native host workspace. Embed by subclassing in the authorized host application. */
public class DocumentWorkspaceActivity extends Activity {
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final List<String> path=new ArrayList<>(); // accessed on the file worker
    private LinearLayout panel;
    private ScrollView scroll;
    private PackageView view;
    private DocumentEditorView editor;
    private java.util.concurrent.CompletableFuture<Void> viewsDrained=java.util.concurrent.CompletableFuture.completedFuture(null);
    private DocumentPackage document;
    private NativePackage file;
    private File workingFile;
    private Uri sourceUri;
    private static final int OPEN=1, EXPORT=2, PRODUCTION_INPUT=3, PRODUCTION_OUTPUT=4;
    private PackageView.InputSelection productionSelection;
    private PackageView.OutputSelection productionOutput;

    /** Embedding hosts can return their existing, same-APK Library client.
     * The Activity never derives access from an incoming Intent or URI and
     * never owns/closes the shared client returned by the host. */
    protected NexusCorpusClient embeddedWorkspaceLibrary() throws IOException {return null;}

    /** Called per actual open/reopen on the file worker, not copied from the
     * previous package. A host may supply independent owner grants such as
     * native compute for this exact open; Library read alone grants none. */
    protected JSONObject embeddedWorkspaceOwnerOptions(File localFile,Uri selectedUri,boolean componentAllowed) throws Exception {
        return new JSONObject().put("edit",localFile!=null).put("wasm",componentAllowed);
    }

    /** Only the embedding owner may supply the exact local file, provider,
     * trust and separately granted research/canonical capabilities. */
    protected NexusResearch.WorkspaceGrant externalResearchWorkspace(File localFile)throws Exception{return null;}
    /** Independent reviewer is a distinct local package and separately granted signer. */
    protected PortraitReferenceWorkspace.WorkspaceGrant independentPortraitReferenceWorkspace(File localFile)throws Exception{return null;}

    protected long embeddedWorkspaceStagingBytes(){return 64L*1024*1024;}

    static JSONObject checkedWorkspaceOpening(JSONObject options,boolean local,boolean componentAllowed)throws Exception{
        if(options==null)throw new IOException("E_SCHEMA: explicit workspace owner options");
        JSONObject admitted=NexusCorpusClient.copy(options);
        if(admitted.has("create")||(!local&&(admitted.optBoolean("edit")||admitted.has("signingKeyFile"))))
            throw new IOException("E_PERMISSION: unexpected package creation or URI mutation grant");
        if(!componentAllowed)admitted.remove("wasm");
        return admitted;
    }

    private NativePackage openWorkspaceLocal(File local,boolean componentAllowed,JSONObject create)throws Exception{
        // Select an exact, separately supplied external research or blind-review
        // opening first. A shared embedded Library on this host must not make
        // these otherwise authorized workspaces unreachable, and is never
        // implicitly injected into either specialized session.
        NexusResearch.WorkspaceGrant research=create==null&&local.isFile()?externalResearchWorkspace(local):null;
        PortraitReferenceWorkspace.WorkspaceGrant reference=create==null&&local.isFile()?independentPortraitReferenceWorkspace(local):null;
        if(reference!=null){
            if(research!=null)throw new IOException("E_PERMISSION: reviewer must have a distinct score-free opening grant");
            return reference.open(local,componentAllowed);
        }
        if(research!=null)return research.open(local,componentAllowed);
        NexusCorpusClient library=embeddedWorkspaceLibrary();
        if(library==null){
            if(create!=null)return NativePackage.create(local,create.getString("id"),create.getString("profile"));
            return new NativePackage(local,new JSONObject().put("edit",true).put("wasm",componentAllowed).toString());
        }
        JSONObject options=checkedWorkspaceOpening(embeddedWorkspaceOwnerOptions(local,null,componentAllowed),true,componentAllowed);
        if(create!=null){
            NexusCorpusClient.require(!local.exists()&&options.optBoolean("edit"),"E_PERMISSION: authorized new local workspace file required");
            options.put("create",create);
        }
        return NativePackage.openEmbedded(local,options.toString(),library);
    }

    private DocumentPackage openWorkspaceUri(Uri selected,boolean componentAllowed)throws Exception{
        NexusCorpusClient library=embeddedWorkspaceLibrary();
        if(library==null)return DocumentPackage.open(this,selected,componentAllowed);
        JSONObject options=checkedWorkspaceOpening(embeddedWorkspaceOwnerOptions(null,selected,componentAllowed),false,componentAllowed);
        return DocumentPackage.openEmbedded(this,selected,options.toString(),library,embeddedWorkspaceStagingBytes(),null);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        scroll=new ScrollView(this);
        panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int p=(int)(20*getResources().getDisplayMetrics().density);
        panel.setPadding(p,p,p,p);
        scroll.addView(panel);showSurface(scroll);home();
        Uri incoming=getIntent()==null?null:getIntent().getData();
        if(incoming!=null&&"content".equals(incoming.getScheme()))openUri(incoming);
    }
    protected final void label(String text) {
        TextView v=new TextView(this);v.setText(text);v.setTextIsSelectable(true);panel.addView(v);
    }
    protected final void action(String text,Runnable run) {
        Button b=new Button(this);b.setAllCaps(false);b.setText(text);b.setOnClickListener(v->run.run());panel.addView(b);
    }
    protected void home() {
        panel.removeAllViews();setTitle("Computational knowledge");
        action("Open Asterion package",()->pickDocument());
        action("New Asterion document",this::newDocument);
        action("Working documents",this::workingDocuments);
    }
    protected final void pickDocument(){
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),OPEN);
    }
    private File workspace() throws IOException{
        File dir=new File(getFilesDir(),"asterion-documents");
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Unable to create local document workspace");
        return dir;
    }
    private String safeName(String name){
        String cleaned=name.replaceAll("[^A-Za-z0-9 ._-]","_").trim();
        if(cleaned.isEmpty()||cleaned.equals(".")||cleaned.equals(".."))cleaned="Untitled";
        return cleaned.length()>70?cleaned.substring(0,70):cleaned;
    }
    private File unusedDocument(String title,String ext) throws IOException{
        File dir=workspace();
        String name=safeName(title);
        if(name.endsWith(ext))name=name.substring(0,name.length()-ext.length());
        if(name.isEmpty())name="Untitled";
        for(int i=1;i<=10000;i++){
            File f=new File(dir,name+(i==1?"":"-"+i)+ext);
            if(!f.exists())return f;
        }
        throw new IOException("No unused document name");
    }
    private static String extensionForProfile(String profile) throws IOException {
        switch(profile){
            case "intelligence":return ".asterion";
            case "knowledge":return ".astk";
            case "asset":return ".asta";
            case "model":return ".astmodel";
            default:throw new IOException("Unsupported document profile");
        }
    }
    protected final void newDocument(){
        EditText name=new EditText(this);name.setSingleLine(true);name.setHint("Untitled");
        name.setContentDescription("Document name");
        LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);
        int p=(int)(16*getResources().getDisplayMetrics().density);form.setPadding(p,0,p,0);
        form.addView(name);
        final String[] profiles={"intelligence","knowledge","asset","model"};
        final Spinner purpose=new Spinner(this);purpose.setContentDescription("Document purpose");
        ArrayAdapter<String> purposes=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,
            new String[]{"Document (.asterion)","Knowledge package (.astk)","Operational asset (.asta)","Model and state (.astmodel)"});
        purposes.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        purpose.setAdapter(purposes);form.addView(purpose);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("New Asterion document").setView(form)
            .setNegativeButton("Cancel",null).setPositiveButton("Create",(d,w)->{
                String title=name.getText().toString();
                String profile=profiles[purpose.getSelectedItemPosition()];
                releaseViews();
                work(()->{
                    closeFile();
                    File destination=unusedDocument(title,extensionForProfile(profile));
                    String id="Document"+java.util.UUID.randomUUID().toString().replace("-","");
                    file=openWorkspaceLocal(destination,false,new JSONObject().put("id",id).put("profile",profile));
                    workingFile=destination;
                    showEditor();
                });
            }).create();
        dialog.setOnShowListener(d->{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setAllCaps(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setAllCaps(false);
        });dialog.show();
    }
    protected final void workingDocuments(){
        work(()->{
            File[] files=workspace().listFiles(f->f.isFile()&&(f.getName().endsWith(".asterion")||
                f.getName().endsWith(".astk")||f.getName().endsWith(".asta")||f.getName().endsWith(".astmodel")));
            render(()->{
                home();setTitle("Working documents");
                if(files==null||files.length==0){label("No local working documents yet.");return;}
                java.util.Arrays.sort(files,java.util.Comparator.comparing(File::getName,String.CASE_INSENSITIVE_ORDER));
                for(File f:files)action(f.getName(),()->{
                    releaseViews();
                    work(()->{closeFile();file=openWorkspaceLocal(f,false,null);workingFile=f;showReader(false);});
                });
            });
        });
    }
    private void editCopy(){
        if(sourceUri==null)return;
        releaseViews();
        work(()->{
            query(method("root"));
            JSONObject original=inspect(),m=original.getJSONObject("manifest");
            String originalRevision=original.getString("revision");
            if(m.getInt("version")!=2)throw new IOException("Migrate this historical package before editing.");
            String ext=extensionForProfile(m.getString("profile"));
            File destination=unusedDocument(m.getString("id")+" copy",ext);
            boolean valid=false;
            try{
                // A denied checked copy is not permission to bypass its
                // budget by reopening the provider as an unlimited stream.
                query(method("saveAs").put("expected",originalRevision).put("path",destination.getCanonicalPath()));
                NativePackage copy=openWorkspaceLocal(destination,false,null);
                try{
                    JSONObject copied=new JSONObject(copy.request("{\"method\":\"inspect\"}"));
                    if(!originalRevision.equals(copied.getString("revision")))
                        throw new IOException("The source document changed. Reopen it before making an editable copy.");
                    closeFile();file=copy;workingFile=destination;valid=true;
                    showEditor();
                }finally{if(!valid)copy.close();}
            }finally{if(!valid)destination.delete();}
        });
    }
    private static void transfer(InputStream in,OutputStream out,long maximum)throws IOException{
        if(maximum<0)throw new IOException("E_LIMIT: invalid transfer extent");
        try(ForeignMemory.Lease workspace=ForeignMemory.reserve(128L<<10)){
            byte[] buffer=new byte[65536];long left=maximum;
            for(;;){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                int count=in.read(buffer,0,(int)(left>=buffer.length?buffer.length:left+1));
                if(count<0)break;if(count==0)throw new IOException("E_UNAVAILABLE: document provider made no progress");
                if(count>left)throw new IOException("E_RESOURCE_EXHAUSTED: document transfer extent");
                out.write(buffer,0,count);left-=count;
            }
            if(left!=0)throw new IOException("E_INTEGRITY: document transfer truncated");
            out.flush();
        }
    }
    /** Verify exact provider bytes without trusting the provider to reach EOF. */
    private static byte[] digest(InputStream in,long extent)throws Exception{
        java.security.MessageDigest hash=java.security.MessageDigest.getInstance("SHA-256");
        try(ForeignMemory.Lease workspace=ForeignMemory.reserve(128L<<10)){
            byte[] buffer=new byte[65536];long left=extent;
            while(left>0){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                int count=in.read(buffer,0,(int)Math.min(buffer.length,left));
                if(count<=0)throw new IOException("E_INTEGRITY: provider verification is truncated");
                hash.update(buffer,0,count);left-=count;
            }
            if(in.read()!=-1)throw new IOException("E_INTEGRITY: provider verification has trailing data");
        }
        return hash.digest();
    }
    private void chooseSaveAs(){
        if(workingFile==null)return;
        new AlertDialog.Builder(this).setTitle("Save As")
            .setItems(new String[]{"Duplicate in working documents","Export to device storage","New document from template"},(d,which)->{
                if(which==0)chooseLocalDuplicate();else if(which==1)chooseExport();else chooseTemplate();
            }).setNegativeButton("Cancel",null).show();
    }
    private void chooseTemplate(){
        EditText name=new EditText(this);name.setSingleLine(true);name.setHint("Untitled");name.setContentDescription("New document name");
        new AlertDialog.Builder(this).setTitle("New document from template").setMessage(
            "Creates an independent document with its own identity and a new revision history. The source remains unchanged.")
            .setView(name).setNegativeButton("Cancel",null).setPositiveButton("Create",(d,w)->{
                String title=name.getText().toString();
                releaseViews();work(()->instantiateTemplate(title));
            }).show();
    }
    private void instantiateTemplate(String title) throws Exception{
        query(method("root"));
        JSONObject state=inspect(),manifest=state.getJSONObject("manifest");
        String expected=state.getString("revision");
        String id="Document"+java.util.UUID.randomUUID().toString().replace("-","");
        File destination=unusedDocument(title,extensionForProfile(manifest.getString("profile")));
        JSONObject result=query(method("instantiateTemplate").put("expected",expected).put("id",id).put("path",destination.getCanonicalPath()));
        NativePackage next=null;boolean adopted=false;
        try{
            next=openWorkspaceLocal(destination,false,null);
            JSONObject reopened=new JSONObject(next.request("{\"method\":\"inspect\"}"));
            if(!result.getString("revision").equals(reopened.getString("revision"))||
                !id.equals(reopened.getJSONObject("manifest").getString("id")))throw new IOException("Template identity mismatch");
            closeFile();file=next;workingFile=destination;adopted=true;showReader(false);
        }finally{if(!adopted){if(next!=null)next.close();destination.delete();}}
    }
    private void chooseLocalDuplicate(){
        final File original=workingFile;
        if(original==null)return;
        String oldName=original.getName();
        int suffix=oldName.lastIndexOf('.');
        EditText name=new EditText(this);name.setSingleLine(true);name.setContentDescription("Copy name");
        name.setText((suffix>0?oldName.substring(0,suffix):oldName)+" copy");
        new AlertDialog.Builder(this).setTitle("Duplicate document").setView(name)
            .setNegativeButton("Cancel",null).setPositiveButton("Duplicate",(d,w)->{
                String title=name.getText().toString();
                releaseViews();
                work(()->duplicateLocal(original,title));
            }).show();
    }
    private void duplicateLocal(File original,String title) throws Exception{
        if(!original.equals(workingFile))throw new IOException("The open document changed");
        query(method("root"));
        JSONObject state=inspect();
        String expected=state.getString("revision");
        File destination=unusedDocument(title,extensionForProfile(state.getJSONObject("manifest").getString("profile")));
        NativePackage copy=null;
        boolean created=false,adopted=false;
        try{
            query(method("saveAs").put("expected",expected).put("path",destination.getCanonicalPath()));
            created=true;
            copy=openWorkspaceLocal(destination,false,null);
            JSONObject reopened=new JSONObject(copy.request("{\"method\":\"inspect\"}"));
            if(!expected.equals(reopened.getString("revision")))throw new IOException("Copy revision does not match the source");
            closeFile();file=copy;workingFile=destination;adopted=true;
            showReader(false);
            render(()->Toast.makeText(this,"Created an independent local copy",Toast.LENGTH_SHORT).show());
        }finally{
            if(!adopted){
                if(copy!=null)copy.close();
                if(created)destination.delete();
            }
        }
    }
    private void chooseExport(){
        if(workingFile==null)return;
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,workingFile.getName()),EXPORT);
    }
    private void export(Uri uri){
        releaseViews();
        work(()->{
            query(method("root"));
            JSONObject state=inspect();
            // The runtime creates a consistent non-overwriting snapshot of the committed package.
            File tmp=File.createTempFile("asterion-export-",".pkg",getCacheDir());
            if(!tmp.delete())throw new IOException("Unable to reserve export path");
            try{
                query(method("saveAs").put("expected",state.getString("revision")).put("path",tmp.getCanonicalPath()));
                if(sourceUri!=null&&sourceUri.equals(uri))throw new IOException("Choose a new document rather than overwrite its source.");
                final long extent=tmp.length();
                try(InputStream in=new FileInputStream(tmp);OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                    if(out==null)throw new IOException("Destination unavailable");
                    transfer(in,out,extent);
                }
                // A provider can truncate or transform a stream despite
                // accepting the write. Reopen, compare the exact bytes and
                // verify the native revision before reporting success.
                try(InputStream expected=new FileInputStream(tmp);InputStream actual=getContentResolver().openInputStream(uri)){
                    if(actual==null||!java.util.Arrays.equals(digest(expected,extent),digest(actual,extent)))
                        throw new IOException("Provider copy verification failed; local document is unchanged.");
                }
                try(DocumentPackage exported=DocumentPackage.open(this,uri)){
                    JSONObject reopened=new JSONObject(exported.runtime().request("{\"method\":\"inspect\"}"));
                    if(!state.getString("revision").equals(reopened.getString("revision")))
                        throw new IOException("Provider revision verification failed; local document is unchanged.");
                }
                showReader(false);render(()->Toast.makeText(this,"Saved a verified portable copy",Toast.LENGTH_SHORT).show());
            }finally{tmp.delete();}
        });
    }
    private interface Operation {void run() throws Exception;}
    private void work(Operation operation) {
        final java.util.concurrent.CompletableFuture<Void> ready=viewsDrained;
        io.execute(()->{try {ready.join();operation.run();}catch(Exception e){runOnUiThread(()->{
            if(!isDestroyed()){releaseViews();showSurface(scroll);home();label(String.valueOf(e.getMessage()));}
        });}});
    }
    private void render(Runnable run){runOnUiThread(()->{if(!isFinishing()&&!isDestroyed())run.run();});}
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==PRODUCTION_OUTPUT){
            PackageView.OutputSelection selection=productionOutput;productionOutput=null;
            if(selection!=null&&result==RESULT_OK&&data!=null&&data.getData()!=null&&"content".equals(data.getData().getScheme())){
                if(sourceUri!=null&&sourceUri.equals(data.getData())){Toast.makeText(this,"Choose a new document rather than overwrite its source.",Toast.LENGTH_LONG).show();return;}
                selection.selected(data.getData());
            }return;
        }
        if(request==PRODUCTION_INPUT){
            PackageView.InputSelection selection=productionSelection;productionSelection=null;
            if(selection==null||result!=RESULT_OK||data==null)return;
            java.util.ArrayList<Uri> originals=new java.util.ArrayList<>();
            if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount();i++){Uri uri=data.getClipData().getItemAt(i).getUri();if(uri!=null&&"content".equals(uri.getScheme()))originals.add(uri);}
            else if(data.getData()!=null&&"content".equals(data.getData().getScheme()))originals.add(data.getData());
            if(!originals.isEmpty())selection.selected(originals);return;
        }
        if(result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();
        if(request==EXPORT){export(uri);return;}
        if(request!=OPEN)return;
        openUri(uri);
    }
    private void openUri(Uri uri){
        if(!"content".equals(uri.getScheme())){
            home();label("Select a document through a granted content URI.");return;
        }
        releaseViews();showSurface(scroll);panel.removeAllViews();label("Opening document…");
        work(()->{
            closeFile();
            document=openWorkspaceUri(uri,false);
            file=document.runtime();sourceUri=uri;
            showReader(false);
        });
    }
    private JSONObject query(JSONObject request) throws Exception {return new JSONObject(file.request(request.toString()));}
    private static JSONObject method(String name) throws Exception{return new JSONObject().put("method",name);}
    private JSONObject inspect() throws Exception{return query(method("inspect"));}
    private void enter(String child) throws Exception {query(method("embedded").put("id",child));path.add(child);showManifest();}
    private void parent() throws Exception{
        if(!path.isEmpty())path.remove(path.size()-1);
        query(method("root"));
        for(String child:path)query(method("embedded").put("id",child));
        showManifest();
    }
    private void showManifest() throws Exception{
        JSONObject state=inspect(),m=state.getJSONObject("manifest");
        String name=m.getString("id"),profile=m.getString("profile"),rev=state.getString("revision");
        JSONObject objects=m.getJSONObject("objects"),embedded=m.getJSONObject("embedded");
        JSONObject metadata=m.optJSONObject("metadata");boolean nested=!path.isEmpty();
        render(()->{
            home();setTitle(name);label(profile+" · "+rev);
            if(metadata!=null&&metadata.length()>0)label(metadata.toString());
            action("Read document",()->work(()->showReader(false)));
            action("Explore representation",()->work(()->showReader(true)));
            for(Iterator<String> it=objects.keys();it.hasNext();){String id=it.next();action(id,()->work(()->showObject(id)));}
            for(Iterator<String> it=embedded.keys();it.hasNext();){String id=it.next();action("Open "+id,()->work(()->enter(id)));}
            if(nested)action("Parent package",()->work(this::parent));
        });
    }
    private void showSurface(android.view.View root){
        // Target-35+ hosts draw edge to edge. Respect the system bars on every
        // shared workspace surface, including technical and authoring views.
        final int left=0,top=0,right=0,bottom=0;
        root.setOnApplyWindowInsetsListener((v,insets)->{
            if(android.os.Build.VERSION.SDK_INT>=30){
                android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout());
                v.setPadding(left+bars.left,top+bars.top,right+bars.right,bottom+bars.bottom);
            }else{
                v.setPadding(left+insets.getSystemWindowInsetLeft(),top+insets.getSystemWindowInsetTop(),
                    right+insets.getSystemWindowInsetRight(),bottom+insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        setContentView(root);root.requestApplyInsets();
    }
    private Button toolbarButton(LinearLayout bar,String text,Runnable run){
        Button b=new Button(this,null,android.R.attr.borderlessButtonStyle);b.setAllCaps(false);b.setContentDescription(text);
        String visible=text;
        switch(text){case "Open document":visible="Open";break;case "Inspect package":visible="Inspect";break;
            case "Package objects":visible="Objects";break;case "Read document":visible="Read";break;
            case "Edit a copy":visible="Edit copy";break;case "Use template":visible="Template";break;}
        b.setText(visible);b.setSingleLine(true);b.setTextSize(13);b.setMinWidth(0);b.setMinimumWidth(0);
        b.setPadding(0,0,0,0);
        b.setOnClickListener(v->run.run());
        bar.addView(b,new LinearLayout.LayoutParams(0,Math.round(48*getResources().getDisplayMetrics().density),1));return b;
    }
    protected final void releaseViews(){
        productionSelection=null;productionOutput=null;
        if(view!=null){
            PackageView previous=view;view=null;
            java.util.concurrent.CompletableFuture<Void> drained=new java.util.concurrent.CompletableFuture<>();
            viewsDrained=java.util.concurrent.CompletableFuture.allOf(viewsDrained,drained);
            previous.closeWithRelease(()->drained.complete(null));
        }
        if(editor!=null){
            DocumentEditorView previous=editor;editor=null;
            java.util.concurrent.CompletableFuture<Void> drained=new java.util.concurrent.CompletableFuture<>();
            viewsDrained=java.util.concurrent.CompletableFuture.allOf(viewsDrained,drained);
            previous.closeWithRelease(()->drained.complete(null));
        }
    }
    private void showReader(boolean technical) throws Exception{
        query(method("presentation").put("mode",technical?"inspect":"read"));
        JSONObject state=query(method("viewState"));
        String title=technical?"Technical workspace":state.optString("presentationTitle","Asterion document");
        boolean wasm=query(method("capabilities")).getJSONObject("grants").optBoolean("compute.wasm");
        render(()->showView(title,technical,wasm));
    }
    private void showView(String title,boolean technical,boolean wasm){
        releaseViews();setTitle(title);
        LinearLayout layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar=new LinearLayout(this);bar.setOrientation(LinearLayout.HORIZONTAL);layout.addView(bar);
        toolbarButton(bar,"Open document",this::pickDocument);
        toolbarButton(bar,technical?"Package objects":"Inspect package",this::leaveView);
        // A separately opened reviewer may expose only the technical view.
        // Its adjudication action must not depend on a public presentation.
        if(technical&&file.hasPortraitReferenceWorkspace())
            toolbarButton(bar,"Independent portrait reference",()->{if(view!=null)view.openPortraitReference();});
        if(!technical){
            if(workingFile!=null){
                toolbarButton(bar,"Edit",()->{releaseViews();work(this::showEditor);});
                toolbarButton(bar,"Save As",this::chooseSaveAs);
            }else if(sourceUri!=null){
                toolbarButton(bar,"Edit a copy",this::editCopy);
                toolbarButton(bar,"Use template",this::chooseTemplate);
            }
        }
        if(!technical){
            Button more=new Button(this,null,android.R.attr.borderlessButtonStyle);
            more.setText("⋮");more.setContentDescription("Document options");more.setMinWidth(0);more.setMinimumWidth(0);
            more.setPadding(0,0,0,0);
            int size=Math.round(48*getResources().getDisplayMetrics().density);
            bar.addView(more,new LinearLayout.LayoutParams(size,size));
            more.setOnClickListener(v->{
                PopupMenu menu=new PopupMenu(this,more);
                menu.getMenu().add(wasm?"Disable component execution":"Component execution…").setOnMenuItemClickListener(item->{componentPermission(!wasm);return true;});
                if(file.hasResearchWorkspace())menu.getMenu().add("Series and Character research").setOnMenuItemClickListener(item->{if(view!=null)view.openResearch();return true;});
                if(file.hasPortraitReferenceWorkspace())menu.getMenu().add("Independent portrait reference").setOnMenuItemClickListener(item->{if(view!=null)view.openPortraitReference();return true;});
                menu.getMenu().add("Working documents").setOnMenuItemClickListener(item->{releaseViews();showSurface(scroll);workingDocuments();return true;});
                menu.show();
            });
        }
        view=new PackageView(this,file);
        view.setInputPicker(this::chooseProductionInput);
        view.setOutputPicker(this::chooseProductionOutput);
        layout.addView(view,new LinearLayout.LayoutParams(-1,0,1));showSurface(layout);
    }
    private void componentPermission(boolean enable){
        if(!enable){reopenWithCompute(false);return;}
        new AlertDialog.Builder(this).setTitle("Allow local component computation?")
            .setMessage("This enables bounded, sandboxed local WebAssembly computation for this document session. Components receive no filesystem, network or device APIs. Reopening or switching documents resets the grant.")
            .setNegativeButton("Cancel",null).setPositiveButton("Allow for this session",(d,w)->reopenWithCompute(true)).show();
    }
    private void chooseProductionInput(String[] types,boolean multiple,PackageView.InputSelection selection){
        productionSelection=selection;
        Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(types.length==1?types[0]:"*/*")
            .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(types.length>1)picker.putExtra(Intent.EXTRA_MIME_TYPES,types);
        picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,multiple);
        startActivityForResult(picker,PRODUCTION_INPUT);
    }
    private void chooseProductionOutput(String mime,String name,PackageView.OutputSelection selection){
        productionOutput=selection;
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime).addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_TITLE,name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION),PRODUCTION_OUTPUT);
    }
    private void reopenWithCompute(boolean enable){
        final File local=workingFile;final Uri uri=sourceUri;
        releaseViews();
        work(()->{
            query(method("root"));
            String expected=inspect().getString("revision");
            DocumentPackage nextDocument=null;NativePackage next=null;
            boolean transferred=false;
            try{
                if(local!=null)next=openWorkspaceLocal(local,enable,null);
                else if(uri!=null){nextDocument=openWorkspaceUri(uri,enable);next=nextDocument.runtime();}
                else throw new IOException("No open document");
                JSONObject opened=new JSONObject(next.request("{\"method\":\"inspect\"}"));
                if(!expected.equals(opened.getString("revision")))throw new IOException("Document changed. Reopen it before granting computation.");
                closeFile();file=next;document=nextDocument;workingFile=local;sourceUri=uri;transferred=true;
                showReader(false);
            }finally{
                if(!transferred){if(nextDocument!=null)nextDocument.close();else if(next!=null)next.close();}
            }
        });
    }
    private void showEditor() throws Exception{
        query(method("root"));query(method("presentation").put("mode","read"));
        render(()->{
            releaseViews();setTitle("Author document");
            LinearLayout layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);
            LinearLayout bar=new LinearLayout(this);bar.setOrientation(LinearLayout.HORIZONTAL);layout.addView(bar);
            toolbarButton(bar,"Read document",()->{releaseViews();work(()->showReader(false));});
            toolbarButton(bar,"Save As",this::chooseSaveAs);
            toolbarButton(bar,"Library",()->{releaseViews();showSurface(scroll);home();});
            editor=new DocumentEditorView(this,file);
            editor.setInputPicker(this::chooseProductionInput);editor.setOutputPicker(this::chooseProductionOutput);
            layout.addView(editor,new LinearLayout.LayoutParams(-1,0,1));showSurface(layout);
        });
    }
    private void leaveView(){releaseViews();showSurface(scroll);work(this::showManifest);}
    private void showObject(String id) throws Exception{
        JSONObject o=query(method("object").put("id",id)),m=inspect().getJSONObject("manifest");
        String address=m.getString("id")+"/"+id,structured=o.toString(2);JSONArray entries=m.getJSONArray("entrypoints");
        JSONObject objectValue=o.optJSONObject("value");String abi=objectValue==null?"":objectValue.optString("abi","");
        boolean entry=false;for(int i=0;i<entries.length();i++)entry|=id.equals(entries.getString(i));
        boolean canRun=entry&&"core:operator".equals(o.getString("type"));JSONObject defaults=new JSONObject();
        if(canRun){JSONObject signature=o.getJSONObject("value").getJSONObject("inputs");for(Iterator<String> keys=signature.keys();keys.hasNext();){
            String key=keys.next(),type=signature.getString(key);Object value=JSONObject.NULL;
            switch(type){case "int":value=0;break;case "bool":value=false;break;case "string":value="";break;
                case "record":value=new JSONObject();break;case "list":value=new JSONArray();break;}
            defaults.put(key,value);}}
        render(()->{
            panel.removeAllViews();setTitle(id);action("Package objects",()->work(this::showManifest));
            if(!abi.isEmpty())label("ABI: "+abi);
            if(canRun){
                EditText params=new EditText(this);params.setContentDescription("Named inputs as JSON");
                params.setText(defaults.toString());panel.addView(params);
                TextView output=new TextView(this);output.setTextIsSelectable(true);
                action("Execute operator",()->{String raw=params.getText().toString();work(()->{
                    try{String receipt=query(method("run").put("entry",address).put("inputs",new JSONObject(raw))).toString(2);
                        render(()->output.setText(receipt));}catch(Exception e){render(()->output.setText(String.valueOf(e.getMessage())));}
                });});panel.addView(output);
            }label(structured);
        });
    }
    @Override public void onBackPressed(){
        if(view!=null||editor!=null){releaseViews();showSurface(scroll);home();}
        else super.onBackPressed();
    }
    private void closeFile(){
        if(document!=null){try{document.close();}catch(IOException ignored){}document=null;}
        else if(file!=null)file.close();
        file=null;workingFile=null;sourceUri=null;path.clear();
    }
    @Override protected void onDestroy(){
        releaseViews();
        final java.util.concurrent.CompletableFuture<Void> ready=viewsDrained;
        io.execute(()->{ready.join();closeFile();});
        io.shutdown();super.onDestroy();
    }
}
