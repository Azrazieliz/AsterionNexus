package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.*;
import android.widget.*;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Actual offline webpage surface. Author styling, local script and media
 * run in a WebView with a new non-routable origin, no native interface,
 * no unrestricted resource scheme, no unapproved outgoing connection.
 * The ordinary HTML text projector remains a separate passive reading path. */
public final class NexusOfflineHtmlActivity extends ComponentActivity {
    private static final String MEMBER="offline_html_member", PATH="offline_html_path", WITNESS="offline_html_witness";
    private static final int CHOOSE_TREE=7641;
    private static final ExecutorService cleanup=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"offline-html-cleanup");t.setDaemon(true);return t;});
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"offline-html-mount");t.setDaemon(true);return t;});
    private final Handler ui=new Handler(Looper.getMainLooper());
    private volatile NexusOfflineHtmlSession session;
    private volatile boolean closed;
    private WebView web;
    private FrameLayout root;
    private TextView status,menu;
    private ProgressBar opening;
    private Future<?> mounting;
    private boolean scripts,displayed,initialScrollApplied;
    private String currentUrl,restoreLocation,restoreIdentity,errorMessage,expectedRestoreUrl;
    private int mountGeneration;
    private int restoreX,restoreY;
    private String title;
    private long ordinal;
    private String usageSession=NexusUsageEvidence.session();
    private boolean usageChosen,deliberateScroll;
    public static boolean supports(String mime,String name){return NexusOfflineHtmlPolicy.supports(mime,name);}
    static Intent archiveIntent(Activity host,Uri parent,String archiveMime,String title,long ordinal,String memberPath,String memberWitness){
        return new Intent(host,NexusOfflineHtmlActivity.class).setDataAndType(parent,archiveMime)
            .putExtra("title",title).putExtra(MEMBER,ordinal).putExtra(PATH,memberPath).putExtra(WITNESS,memberWitness)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }
    private int dp(int px){return NexusViewRoles.dp(root,px);}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        if(getIntent().getData()==null){finish();return;}
        ordinal=getIntent().getLongExtra(MEMBER,0L);
        title=ordinal>0?getIntent().getStringExtra(PATH):getIntent().getStringExtra("title");
        if(title==null||title.isBlank())title="Saved webpage";
        if(state!=null){
            restoreIdentity=state.getString("html-identity");restoreLocation=state.getString("html-location");
            restoreX=state.getInt("html-x");restoreY=state.getInt("html-y");
            String prior=state.getString("html-usage-session");if(prior!=null)usageSession=prior;
            usageChosen=state.getBoolean("html-usage-chosen");
        }
        root=new FrameLayout(this);root.setBackgroundColor(NexusViewRoles.CANVAS);
        NexusViewRoles.install(this,root);
        WindowInsetsControllerCompat bars=new WindowInsetsControllerCompat(getWindow(),getWindow().getDecorView());
        bars.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        bars.hide(WindowInsetsCompat.Type.systemBars());
        menu=new TextView(this);menu.setText("⋮");menu.setTextSize(25);menu.setTextColor(NexusViewRoles.TEXT);
        menu.setGravity(Gravity.CENTER);menu.setBackgroundColor(0xB00E1013);
        menu.setContentDescription("Saved webpage actions");NexusViewRoles.action(menu);
        FrameLayout.LayoutParams menuParams=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP|Gravity.END);
        root.addView(menu,menuParams);menu.setOnClickListener(v->actions());
        opening=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);opening.setIndeterminate(true);
        FrameLayout.LayoutParams meter=new FrameLayout.LayoutParams(-1,dp(2),Gravity.TOP);root.addView(opening,meter);
        status=new TextView(this);status.setPadding(dp(14),dp(10),dp(14),dp(10));
        status.setTextColor(NexusViewRoles.TEXT);status.setTextSize(13);status.setTextIsSelectable(false);
        status.setBackgroundColor(0xD90E1013);status.setGravity(Gravity.CENTER);
        root.addView(status,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));status.setVisibility(View.GONE);
        status.setOnClickListener(v->actions());
        getOnBackPressedDispatcher().addCallback(this,new OnBackPressedCallback(true){
            @Override public void handleOnBackPressed(){if(web!=null&&web.canGoBack()){savePosition();web.goBack();}else finish();}
        });
        mount();
    }
    private void label(String message){
        if(closed)return;
        status.setText(message==null?"":message);
        status.setVisibility(message==null||message.isBlank()?View.GONE:View.VISIBLE);
    }
    private void mount(){
        if(closed)return;
        final int generation=++mountGeneration;
        opening.setVisibility(View.VISIBLE);displayed=false;errorMessage=null;label("Opening saved webpage…");
        if(mounting!=null)mounting.cancel(true);
        NexusOfflineHtmlSession old=session;session=null;if(old!=null)cleanup.execute(()->closeSession(old));
        Uri selected=getIntent().getData();String mime=getIntent().getType();
        String selectedTitle=getIntent().getStringExtra("title"),member=getIntent().getStringExtra(PATH),witness=getIntent().getStringExtra(WITNESS);
        String expectedIdentity=getIntent().getStringExtra("reader_selected_identity");
        mounting=worker.submit(()->{
            NexusOfflineHtmlSession mounted=null;
            try{
                mounted=NexusOfflineHtmlSession.open(this,selected,mime,selectedTitle,ordinal,member,witness,expectedIdentity);
                // Remember an explicitly admitted project scope only for
                // this exact source revision; never carry it to another file.
                String choice=getPreferences(MODE_PRIVATE).getString(mounted.key()+":project",null);
                if(choice!=null)try{
                    if(choice.startsWith("cloud:"))mounted.selectCloudRoot(choice.substring(6));
                    else if(choice.startsWith("file:"))mounted.selectFileRoot(choice.substring(5));
                    else if(choice.startsWith("tree:"))mounted.selectTree(Uri.parse(choice.substring(5)));
                }catch(IOException unavailable){/* Reopen the already-admitted original without widening. */}
                final NexusOfflineHtmlSession ready=mounted;mounted=null;
                runOnUiThread(()->{
                    if(closed||generation!=mountGeneration){cleanup.execute(()->closeSession(ready));return;}
                    session=ready;show(ready,true);
                });
            }catch(Exception unavailable){
                if(mounted!=null)closeSession(mounted);
                String reason=unavailable.getMessage();
                final String message=reason!=null&&reason.contains("temporary phone space")?
                    "Not enough private temporary space for this webpage. Close other readers and retry.":
                    reason!=null&&reason.startsWith("Nested MHTML multipart")?
                    "This saved webpage contains an unsupported nested MIME package.":
                    "Saved webpage unavailable or incomplete. Retry the original.";
                runOnUiThread(()->{if(!closed&&generation==mountGeneration){opening.setVisibility(View.GONE);errorMessage=message;label(message);}});
            }
        });
    }
    private static void closeSession(NexusOfflineHtmlSession value){try{value.close();}catch(IOException ignored){}}
    private void show(NexusOfflineHtmlSession opened,boolean restore){
        if(closed||session!=opened)return;
        if(web!=null){root.removeView(web);web.stopLoading();web.destroy();}
        web=new WebView(this);web.setBackgroundColor(Color.TRANSPARENT);root.addView(web,0,new FrameLayout.LayoutParams(-1,-1));
        displayed=false;initialScrollApplied=false;errorMessage=null;expectedRestoreUrl=null;
        WebSettings settings=web.getSettings();
        settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setBlockNetworkLoads(true);settings.setBlockNetworkImage(false);
        // The only mixed-scheme exception is an exact HTTP part already
        // inside this saved MIME archive. Network blocking and the exact
        // native resource interceptor remain mandatory for every request.
        settings.setMixedContentMode(opened.savedMimeArchive()&&opened.origins().stream().anyMatch(x->x.startsWith("http://"))?
            WebSettings.MIXED_CONTENT_ALWAYS_ALLOW:WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);settings.setSupportMultipleWindows(false);
        settings.setDomStorageEnabled(false);settings.setDatabaseEnabled(false);
        settings.setGeolocationEnabled(false);settings.setSaveFormData(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setUseWideViewPort(true);settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(true);settings.setBuiltInZoomControls(true);settings.setDisplayZoomControls(false);
        // No camera/microphone/permissions/popups, app/native interfaces,
        // saved browser credentials, or downloads.
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setDownloadListener((url,agent,disposition,mime,length)->label("A saved webpage cannot initiate downloads."));
        scripts=WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
        if(scripts){
            try{
                // Every new document world must be fenced before author code,
                // including a child document created by JavaScript.
                WebViewCompat.addDocumentStartJavaScript(web,NexusOfflineHtmlPolicy.DOCUMENT_START_LOCKDOWN,Set.of("*"));
            }catch(RuntimeException unavailable){scripts=false;}
        }
        if(scripts){
            // Optional compatibility for dynamic references to exactly
            // saved file/cid parts. A failed batched setup is removed before
            // any author page loads; static rebasing and lockdown remain.
            ArrayList<androidx.webkit.ScriptHandler> aliasHandlers=new ArrayList<>();
            try{for(String script:opened.dynamicAliasScripts())aliasHandlers.add(WebViewCompat.addDocumentStartJavaScript(web,script,Set.of("*")));}
            catch(RuntimeException unavailable){for(var handler:aliasHandlers)try{handler.remove();}catch(RuntimeException ignored){}}
        }
        settings.setJavaScriptEnabled(scripts);
        web.setWebChromeClient(new WebChromeClient(){
            @Override public boolean onCreateWindow(WebView view,boolean dialog,boolean gesture,android.os.Message message){return false;}
            @Override public void onPermissionRequest(PermissionRequest request){request.deny();}
            @Override public void onGeolocationPermissionsShowPrompt(String origin,GeolocationPermissions.Callback callback){callback.invoke(origin,false,false);}
            @Override public boolean onShowFileChooser(WebView view,ValueCallback<Uri[]> callback,FileChooserParams params){callback.onReceiveValue(null);return true;}
        });
        web.setWebViewClient(new WebViewClient(){
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
                if(closed||session!=opened)return denied(403,"Webpage closed");
                URI url;
                try{url=NexusOfflineHtmlPolicy.uri(request.getUrl().toString());}
                catch(IOException invalid){return denied(403,"Invalid resource address");}
                // Never let an authored navigation create a live browser
                // origin: saved absolute MHTML resources are subresources only.
                if(request.isForMainFrame()&&!opened.owns(url))return denied(403,"Outside saved webpage");
                if(!"GET".equals(request.getMethod())&&!"HEAD".equals(request.getMethod()))return denied(405,"Read-only saved webpage");
                try{
                    String requestedRange=null,requestOrigin=null;for(var header:request.getRequestHeaders().entrySet()){
                        if("Range".equalsIgnoreCase(header.getKey()))requestedRange=header.getValue();
                        else if("Origin".equalsIgnoreCase(header.getKey()))requestOrigin=header.getValue();
                    }
                    Map<String,String> headers=responseHeaders(opened,requestOrigin);
                    headers.put("Accept-Ranges","bytes");
                    boolean head="HEAD".equals(request.getMethod());long bytes;String mime,charset;InputStream data;NexusOfflineHtmlPolicy.Range range;
                    try{
                        var media=request.isForMainFrame()?null:opened.cloudMedia(url,requestedRange,head);
                        if(media!=null){bytes=media.total();mime=media.mime();charset=null;range=media.range();data=media.data();}
                        else{
                            var asset=opened.asset(url);
                            if(request.isForMainFrame()&&!NexusOfflineHtmlPolicy.html(asset.mime()))return denied(403,"Not a webpage");
                            bytes=asset.file().length();mime=asset.mime();charset=asset.charset();
                            try{range=NexusOfflineHtmlPolicy.range(requestedRange,bytes);}
                            catch(IOException invalid){throw new NexusOfflineHtmlSession.RangeFailure(bytes,invalid);}
                            data=head?new ByteArrayInputStream(new byte[0]):opened.assetStream(asset,range);
                        }
                    }catch(NexusOfflineHtmlSession.RangeFailure invalid){headers.put("Content-Range","bytes */"+invalid.total);headers.put("Content-Length","0");
                        return new WebResourceResponse("text/plain","UTF-8",416,"Range Not Satisfiable",headers,new ByteArrayInputStream(new byte[0]));}
                    int code=range==null?200:206;
                    headers.put("Content-Length",Long.toString(range==null?bytes:range.length()));
                    if(range!=null)headers.put("Content-Range","bytes "+range.start()+"-"+range.end()+"/"+bytes);
                    return new WebResourceResponse(mime,charset,code,range==null?"OK":"Partial Content",headers,data);
                }catch(Exception denied){
                    opened.unresolved(url);runOnUiThread(()->{if(!closed&&session==opened&&displayed)updateStatus(opened);});
                    return denied(404,"Saved resource unavailable");
                }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                if(closed||session!=opened||view!=web||!request.isForMainFrame())return true;
                try{
                    URI url=NexusOfflineHtmlPolicy.uri(request.getUrl().toString());
                    String admitted=opened.navigation(url);
                    if(admitted==null){label("This link is not available in the saved webpage.");return true;}
                    savePosition();
                    if(admitted.equals(url.toASCIIString())&&opened.owns(url))return false;
                    view.loadUrl(admitted);return true;
                }catch(Exception blocked){label("Outside the saved webpage. No network request was made.");return true;}
            }
            @Override public void onPageStarted(WebView view,String url,android.graphics.Bitmap icon){
                if(closed||session!=opened||view!=web)return;
                opening.setVisibility(View.VISIBLE);displayed=false;currentUrl=url;
            }
            @Override public void onPageFinished(WebView view,String url){
                if(closed||session!=opened||view!=web||errorMessage!=null)return;
                try{if(!opened.owns(NexusOfflineHtmlPolicy.uri(url)))return;}catch(IOException invalid){return;}
                currentUrl=url;
                view.postVisualStateCallback(System.nanoTime(),new WebView.VisualStateCallback(){
                    @Override public void onComplete(long id){
                        if(closed||session!=opened||view!=web||!Objects.equals(url,currentUrl))return;
                        displayed=true;opening.setVisibility(View.GONE);
                        if(restore&&!initialScrollApplied){if(Objects.equals(expectedRestoreUrl,url))view.scrollTo(restoreX,restoreY);initialScrollApplied=true;}
                        updateStatus(opened);
                    }
                });
            }
            @Override public void onReceivedError(WebView view,WebResourceRequest request,WebResourceError error){
                if(request.isForMainFrame())mainError("Unable to display this saved webpage. Retry.");
            }
            @Override public void onReceivedHttpError(WebView view,WebResourceRequest request,WebResourceResponse error){
                if(request.isForMainFrame())mainError("This webpage or its selected local page is unavailable.");
            }
            private void mainError(String message){
                if(!closed&&session==opened){displayed=false;opening.setVisibility(View.GONE);errorMessage=message;label(message);}
            }
            @Override public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){
                if(view==web){
                    root.removeView(view);view.destroy();web=null;displayed=false;opening.setVisibility(View.GONE);
                    errorMessage="Web renderer interrupted. Retry without reopening the original.";label(errorMessage);
                }
                return true;
            }
            @Override public void onReceivedSslError(WebView view,SslErrorHandler handler,android.net.http.SslError error){handler.cancel();}
        });
        web.setOnTouchListener((view,event)->{
            if(displayed&&event.getActionMasked()==android.view.MotionEvent.ACTION_MOVE)deliberateScroll=true;
            return false;
        });
        web.setOnScrollChangeListener((view,x,y,oldX,oldY)->{
            if(displayed){ui.removeCallbacks(saveLater);ui.postDelayed(saveLater,400L);}
        });
        opening.setVisibility(View.VISIBLE);label("Restoring saved webpage…");
        try{
            String entry=opened.entryUrl();
            if(restore){
                String key=opened.key();
                if(!key.equals(restoreIdentity)){
                    var prefs=getPreferences(MODE_PRIVATE);
                    restoreLocation=prefs.getString(key+":location",null);restoreX=prefs.getInt(key+":x",0);restoreY=prefs.getInt(key+":y",0);
                }
                if(restoreLocation!=null)try{
                    URI target=opened.restoredLocation(restoreLocation);
                    if(opened.navigation(target)!=null)entry=target.toASCIIString();
                    else{restoreX=0;restoreY=0;}
                }catch(IOException invalid){restoreX=0;restoreY=0;}
            }
            expectedRestoreUrl=entry;web.loadUrl(entry);
        }catch(IOException invalid){opening.setVisibility(View.GONE);errorMessage="Saved webpage entry unavailable.";label(errorMessage);}
    }
    private static Map<String,String> responseHeaders(NexusOfflineHtmlSession session,String requestOrigin){
        HashMap<String,String> headers=new HashMap<>();
        headers.put("Content-Security-Policy",NexusOfflineHtmlPolicy.csp(session.origins(),session.virtualBases()));
        headers.put("Cache-Control","no-store");headers.put("Pragma","no-cache");
        headers.put("X-Content-Type-Options","nosniff");headers.put("Referrer-Policy","no-referrer");
        headers.put("X-DNS-Prefetch-Control","off");
        headers.put("Permissions-Policy","camera=(), microphone=(), geolocation=(), usb=(), serial=(), payment=(), display-capture=()");
        String cors=session.permitCorsOrigin(requestOrigin);
        if(cors!=null){headers.put("Access-Control-Allow-Origin",cors);headers.put("Vary","Origin");}
        return headers;
    }
    private static WebResourceResponse denied(int status,String reason){
        byte[] text=reason.getBytes(StandardCharsets.UTF_8);
        return new WebResourceResponse("text/plain","UTF-8",status,reason,Map.of("Cache-Control","no-store","X-Content-Type-Options","nosniff",
            "Content-Security-Policy","default-src 'none'; frame-ancestors 'none'"),new ByteArrayInputStream(text));
    }
    private void updateStatus(NexusOfflineHtmlSession opened){
        if(errorMessage!=null){label(errorMessage);return;}
        int unavailable=opened.missingCount();
        boolean scopeChoice=!opened.cloudRoots().isEmpty()||opened.fileProjectPossible()||opened.treePossible();
        String issue=unavailable==0?"":unavailable+" local resource"+(unavailable==1?"":"s")+" unavailable. "+
            (opened.projectMounted()?"Retry in menu.":scopeChoice?"Choose associated project folder in menu.":
                "No associated project folder is authorized for this source.");
        if(opened.projectionUnavailable())issue=(issue.isEmpty()?"":issue+"\n")+"Some saved link aliases could not be projected; original markup remains available.";
        if(opened.unmatchedAbsolute())issue=(issue.isEmpty()?"":issue+"\n")+"Some saved absolute references have no admitted archive member.";
        if(!scripts)issue=(issue.isEmpty()?"":issue+"\n")+"This WebView cannot safely enable local scripts; passive layout remains available.";
        label(issue);
    }
    private String location(){
        NexusOfflineHtmlSession opened=session;
        if(opened==null||web==null||!displayed)return null;
        try{
            URI url=NexusOfflineHtmlPolicy.uri(web.getUrl());
            return opened.savedLocation(url);
        }catch(Exception unavailable){return null;}
    }
    private final Runnable saveLater=this::savePosition;
    private void savePosition(){
        String path=location();NexusOfflineHtmlSession opened=session;
        if(path==null||opened==null||web==null)return;
        restoreIdentity=opened.key();restoreLocation=path;restoreX=web.getScrollX();restoreY=web.getScrollY();
        // Review inspection may retain its own in-memory viewport across a
        // resource retry, but it never writes ordinary reading progress.
        if(NexusFileOpen.reviewInspection(this))return;
        getPreferences(MODE_PRIVATE).edit().putString(opened.key()+":location",path)
            .putInt(opened.key()+":x",restoreX).putInt(opened.key()+":y",restoreY).apply();
        // Preserve the old passive-reader position until the owner actually
        // interacts with the new rendered document. No page-open/JS event
        // is manufactured into personal appreciation or reading completion.
        if(deliberateScroll&&ordinal==0&&!NexusArchiveMemberProvider.owns(this,getIntent().getData())){
            deliberateScroll=false;String identity=opened.historyIdentity();
            Uri original=opened.historyUri();boolean more=web.canScrollVertically(1)||web.canScrollHorizontally(1);
            if(identity!=null){
                if(!usageChosen){usageChosen=true;NexusUsageEvidence.observe(getApplicationContext(),original,opened.registeredSha,
                    "document","choose",usageSession,-1L,-1L,false);}
                NexusUsageEvidence.observe(getApplicationContext(),original,opened.registeredSha,"document","view-interaction",usageSession,0,1,false);
                worker.execute(()->{
                    try{opened.verifyOpen();NexusRegistry registry=new NexusRegistry(getApplicationContext());
                        if(opened.registeredSha!=null)registry.noteReadingProgress(opened.registeredSha,0,1,original,more);
                        else if(identity.startsWith("device-revision:"))registry.noteDeviceProgress(original,getIntent().getType(),title,identity,false,0,1,more);
                        else registry.noteCloudProgress(original,getIntent().getType(),title,identity,false,0,1,more);
                    }catch(IOException|RuntimeException unavailable){/* The selected source is not an authoritative continuation. */}
                });
            }
        }
    }
    @Override public void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);
        state.putString("html-usage-session",usageSession);state.putBoolean("html-usage-chosen",usageChosen);
        String path=location();
        if(path!=null&&session!=null&&web!=null){
            state.putString("html-identity",session.key());state.putString("html-location",path);
            state.putInt("html-x",web.getScrollX());state.putInt("html-y",web.getScrollY());
        }
    }
    @Override protected void onPause(){savePosition();super.onPause();if(web!=null)web.onPause();}
    @Override protected void onResume(){super.onResume();if(web!=null)web.onResume();}
    private void actions(){
        if(closed)return;
        PopupMenu options=new PopupMenu(this,menu);
        options.getMenu().add("Close").setOnMenuItemClickListener(item->{finish();return true;});
        NexusOfflineHtmlSession opened=session;
        if(opened==null){options.getMenu().add("Retry original").setOnMenuItemClickListener(item->{mount();return true;});options.show();return;}
        options.getMenu().add("Retry saved resources").setOnMenuItemClickListener(item->{
            opened.retryMissing();errorMessage=null;savePosition();show(opened,true);return true;
        });
        if(!opened.cloudRoots().isEmpty()||opened.fileProjectPossible()||opened.treePossible()){
            options.getMenu().add(opened.projectMounted()?"Choose project folder":"Load associated project files")
                .setOnMenuItemClickListener(item->{chooseProject(opened);return true;});
        }
        if(displayed){
            options.getMenu().add("Summarise").setOnMenuItemClickListener(item->{analysis(false);return true;});
            options.getMenu().add("Ask").setOnMenuItemClickListener(item->{analysis(true);return true;});
            options.getMenu().add("Find in page").setOnMenuItemClickListener(item->{
                EditText query=new EditText(this);query.setSingleLine(true);
                new AlertDialog.Builder(this).setTitle("Find in this page").setView(query).setNegativeButton("Cancel",null)
                    .setPositiveButton("Find",(dialog,which)->{if(web!=null)web.findAllAsync(query.getText().toString());}).show();
                return true;
            });
        }
        options.show();
    }
    private void chooseProject(NexusOfflineHtmlSession opened){
        if(opened!=session)return;
        List<String> roots=opened.cloudRoots();
        boolean cloud=!roots.isEmpty();
        if(!cloud&&opened.fileProjectPossible())try{roots=opened.fileRoots();}catch(IOException invalid){roots=List.of();}
        if(!roots.isEmpty()){
            List<String> choices=List.copyOf(roots);
            String[] labels=choices.toArray(new String[0]);int[] current={0};
            new AlertDialog.Builder(this).setTitle("Allow scripts to read assets and binary data in this project folder?")
                .setSingleChoiceItems(labels,0,(dialog,index)->current[0]=index)
                .setNegativeButton("Cancel",null).setPositiveButton("Allow web resources",(dialog,which)->selectScope(opened,()->{
                    if(cloud)opened.selectCloudRoot(choices.get(current[0]));else opened.selectFileRoot(choices.get(current[0]));
                })).show();
        }else if(opened.treePossible()){
            new AlertDialog.Builder(this).setTitle("Choose web project folder")
                .setMessage("Choose only the directory containing this saved webpage and its associated resources. Local scripts may read its admitted web assets and binary project data.")
                .setNegativeButton("Cancel",null).setPositiveButton("Choose",(dialog,which)->{
                    Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    startActivityForResult(picker,CHOOSE_TREE);
                }).show();
        }else label("This selected original has no authorized associated project directory.");
    }
    interface MountChoice{void run()throws IOException;}
    private void selectScope(NexusOfflineHtmlSession opened,MountChoice choice){
        if(closed||session!=opened)return;
        savePosition();boolean onOriginalEntry=false;
        try{if(web!=null){URI shown=NexusOfflineHtmlPolicy.uri(web.getUrl()),entry=NexusOfflineHtmlPolicy.uri(opened.entryUrl());
            onOriginalEntry=opened.owns(shown)&&Objects.equals(shown.getHost(),entry.getHost())&&Objects.equals(shown.getRawPath(),entry.getRawPath());}}
        catch(Exception unavailable){/* never restore an unverified location */}
        final boolean keepEntryScroll=onOriginalEntry;
        if(web!=null)web.stopLoading();
        displayed=false;opening.setVisibility(View.VISIBLE);label("Mounting selected project folder…");
        worker.submit(()->{
            try{choice.run();String selection=opened.projectChoice();
                if(selection!=null&&!NexusFileOpen.reviewInspection(this))getPreferences(MODE_PRIVATE).edit().putString(opened.key()+":project",selection).apply();
                runOnUiThread(()->{if(!closed&&session==opened){restoreLocation=null;restoreIdentity=opened.key();
                    if(!keepEntryScroll){restoreX=0;restoreY=0;}show(opened,true);}});
            }catch(IOException unavailable){runOnUiThread(()->{if(!closed&&session==opened){opening.setVisibility(View.GONE);displayed=true;label("The selected directory could not be verified. No access was granted.");}});}
        });
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode==CHOOSE_TREE&&resultCode==RESULT_OK&&data!=null&&data.getData()!=null&&session!=null){
            final NexusOfflineHtmlSession opened=session;Uri root=data.getData();int grants=data.getFlags();
            selectScope(opened,()->{
                opened.selectTree(root); // exact descendant and live grant checked before retention
                if(!NexusFileOpen.reviewInspection(this)&&(grants&Intent.FLAG_GRANT_READ_URI_PERMISSION)!=0&&(grants&Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)!=0)
                    try{getContentResolver().takePersistableUriPermission(root,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
                    catch(SecurityException unavailable){/* a transient choice remains usable until session closes */}
            });
        }
    }
    private void analysis(boolean ask){
        // Analyze exact passive HTML bytes of the currently displayed page,
        // including archived/mhtml pages with no separate Library identity.
        // Authored script-generated text is not silently treated as source.
        NexusOfflineHtmlSession opened=session;if(opened==null||web==null||!displayed)return;
        String displayedUrl=web.getUrl();String heading=web.getTitle();
        NexusDocumentComprehension.SectionProvider text=new NexusDocumentComprehension.SectionProvider(){
            private NexusOfflineHtmlSession.Asset selected()throws IOException{
                opened.verifyOpen();if(session!=opened)throw new IOException("Selected webpage changed");
                return opened.passiveAsset(NexusOfflineHtmlPolicy.uri(displayedUrl));
            }
            @Override public int count(){return 1;}
            @Override public String title(int section){return heading==null||heading.isBlank()?title:heading;}
            @Override public String coverage(int section){return "passive-html-text; authored image alternatives are descriptions, not visual inference; dynamic script and nontext graphics are not source text";}
            @Override public void verify()throws IOException{selected();}
            @Override public String text(int section)throws Exception{StringBuilder buffer=new StringBuilder();read(section,buffer::append);return buffer.toString();}
            @Override public void read(int section,Consumer<String> target)throws Exception{
                var asset=selected();if(section!=0||!NexusOfflineHtmlPolicy.html(asset.mime()))throw new IOException("Selected HTML page unavailable");
                try(InputStream bytes=opened.assetStream(asset,null);
                    Reader reader=asset.charset()==null?NexusHtmlTextStream.reader(bytes):
                        new InputStreamReader(bytes,java.nio.charset.Charset.forName(asset.charset()))){
                    NexusHtmlTextStream.projectEvidence(reader,target::accept);
                }verify();
            }
        };
        NexusDocumentReaderActions.showDirect(this,heading==null?title:heading,0,1,ask,text,section->{
            if(web!=null&&session==opened&&!Objects.equals(web.getUrl(),displayedUrl))web.loadUrl(displayedUrl);
        });
    }
    @Override public void onDestroy(){
        savePosition();closed=true;ui.removeCallbacksAndMessages(null);if(mounting!=null)mounting.cancel(true);worker.shutdownNow();
        if(web!=null){root.removeView(web);web.stopLoading();web.destroy();web=null;}
        NexusOfflineHtmlSession mounted=session;session=null;if(mounted!=null)cleanup.execute(()->closeSession(mounted));
        if(isFinishing()&&!isChangingConfigurations())NexusArchiveMemberProvider.release(this,getIntent().getData());
        super.onDestroy();
    }
}
