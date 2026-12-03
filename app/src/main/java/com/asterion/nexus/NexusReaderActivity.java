package com.asterion.nexus;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.*;
import android.widget.*;
import com.openlocal.office.core.BookArchive;
import com.openlocal.office.core.UniversalReader;
import com.openlocal.office.core.RichDocxPreview;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.concurrent.*;
import java.security.*;

/** Actual Rounder seekable book/comic reader and native PDF page rendering.
 * Content remains in its source; only chapter/page bytes are requested.
 */
public final class NexusReaderActivity extends androidx.activity.ComponentActivity {
    private static final int PANEL=0xff1b1e23,ACCENT=0xffd4d9e1,FG=0xfff4f5f7;
    private static final String ASSET_HOST="fg-assets.invalid";
    private final ExecutorService work=Executors.newSingleThreadExecutor();
    // Per-open-original cache: never share page pixels across books, accounts,
    // or reader sessions. The UI may retain a bitmap after LRU eviction.
    private final android.util.LruCache<String,Bitmap> decodedPages=
        new android.util.LruCache<String,Bitmap>(48*1024*1024){
            @Override protected int sizeOf(String key,Bitmap bitmap){return bitmap.getAllocationByteCount();}
        };
    private final java.util.concurrent.locks.ReentrantLock pageDecode=
        new java.util.concurrent.locks.ReentrantLock(true);
    private Future<?> renderTask,prefetchTask;
    private volatile boolean readerClosed;
    private WebView web;
    private NexusContinuousReader continuous;
    private NexusReaderImageView image;
    private LinearLayout view;
    private TextView heading,position,prev,next;
    private volatile BookArchive book;
    private volatile NexusRarBook rar;
    private volatile int count=0,current=0,mode=0;
    private Uri source;
    private String sourceKey;
    private byte[] document;
    private String plainText;
    private NexusSpreadsheet spreadsheet;
    private JSONArray archiveEntries;
    private TextView layoutButton;
    private LinearLayout pageButtons;
    private int layoutMode=0;
    private volatile int renderGeneration=0;
    private double restoreFraction=-1;
    private int restoreChapter=-1;
    private int restoreGeneration=-1;
    private String canonicalSha;
    private boolean scopedCloud;
    private double fraction(){
        if(web==null||web.getVisibility()!=View.VISIBLE||layoutMode!=0)return 0;
        double height=web.getContentHeight()*(double)web.getScale();
        return height<=0?0:Math.max(0,Math.min(1,web.getScrollY()/height));
    }
    private int dp(int size){return (int)(getResources().getDisplayMetrics().density*size+.5f);}
    private static String safeHtml(String s){
        return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");
    }
    private TextView text(String value,int sp){
        TextView t=new TextView(this);t.setText(value);t.setTextColor(FG);t.setTextSize(sp);
        return t;
    }
    private GradientDrawable buttonBg(){
        GradientDrawable d=new GradientDrawable();d.setColor(PANEL);d.setCornerRadius(dp(12));
        d.setStroke(dp(1),0xff414550);return d;
    }
    private TextView button(String title,Runnable run){
        TextView t=text(title,15);t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(52));t.setPadding(dp(13),dp(10),dp(13),dp(10));
        t.setBackground(buttonBg());t.setOnClickListener(v->run.run());t.setFocusable(true);
        return t;
    }
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        source=getIntent().getData();
        if(source==null){finish();return;}
        sourceKey=NexusOriginalStore.sourceKey(source.toString());
        if(NexusArchiveOperation.available(this,source))canonicalSha=source.getLastPathSegment();
        scopedCloud=com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY.equals(source.getAuthority());
        String type=getIntent().getType();
        String path=source.toString().toLowerCase(java.util.Locale.ROOT);
        if("application/pdf".equals(type)||path.endsWith(".pdf"))mode=1;
        else if("application/vnd.openxmlformats-officedocument.wordprocessingml.document".equals(type)
                ||path.endsWith(".docx"))mode=3;
        else if(path.endsWith(".cbz")||path.endsWith(".zip")||
            "application/zip".equals(type)||"application/vnd.comicbook+zip".equals(type))mode=2;
        else if(NexusRarBook.supported(type)||path.endsWith(".cbr"))mode=6;
        else if(NexusSpreadsheet.supported(type,getIntent().getStringExtra("title")))mode=7;
        else if("text/plain".equals(type)||NexusOfficeDocuments.readable(type,getIntent().getStringExtra("title")))mode=4;
        else mode=0;
        getWindow().setStatusBarColor(0xff0e1013);
        getWindow().setNavigationBarColor(0xff0e1013);
        view=new LinearLayout(this);view.setOrientation(LinearLayout.VERTICAL);
        view.setBackgroundColor(0xff0e1013);
        view.setPadding(dp(12),dp(8),dp(12),dp(8));
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(view,(target,insets)->{
            androidx.core.graphics.Insets bars=insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars()|
                androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            target.setPadding(dp(12)+bars.left,dp(8)+bars.top,dp(12)+bars.right,dp(8)+bars.bottom);
            return insets;
        });
        setContentView(view);
        androidx.core.view.ViewCompat.requestApplyInsets(view);
        heading=text(getIntent().getStringExtra("title")==null?
            "Reader":getIntent().getStringExtra("title"),16);
        heading.setSingleLine(true);heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout metadataHeading=new LinearLayout(this);
        metadataHeading.setGravity(Gravity.CENTER_VERTICAL);
        metadataHeading.addView(heading,new LinearLayout.LayoutParams(0,dp(45),1));
        if(mode==1||mode==2||mode==6){
            layoutButton=button("Pages",()->switchLayout());
            metadataHeading.addView(layoutButton,new LinearLayout.LayoutParams(-2,-2));
        }
        if(mode==2&&NexusArchiveOperation.extractable(this,source)){
            metadataHeading.addView(button("Extract",()->NexusArchiveOperation.show(this,source,
                heading.getText().toString(),type==null?"application/zip":type)),new LinearLayout.LayoutParams(-2,-2));
        }
        if(canonicalSha!=null&&mode!=7)metadataHeading.addView(button("Bookmark",()->bookmarkDialog()),new LinearLayout.LayoutParams(-2,-2));
        TextView details=button(NexusOfficeDocuments.editable(type,heading.getText().toString())?"Actions":"Details",()->{});
        details.setOnClickListener(anchor->{
            String name=heading.getText().toString();
            if(!NexusOfficeDocuments.editable(type,name)){
                NexusFileDetails.show(this,source,type,name);
                return;
            }
            PopupMenu actions=new PopupMenu(this,anchor);
            actions.getMenu().add("File details").setOnMenuItemClickListener(item->{
                NexusFileDetails.show(this,source,type,name);
                return true;
            });
            actions.getMenu().add("Edit a copy").setOnMenuItemClickListener(item->{
                NexusOfficeEditor.show(this,source,type,name,work,
                    ()->document!=null?document:readBounded(source,24*1024*1024));
                return true;
            });
            actions.show();
        });
        metadataHeading.addView(details,new LinearLayout.LayoutParams(-2,-2));
        view.addView(metadataHeading,new LinearLayout.LayoutParams(-1,-2));
        position=text("Opening",12);position.setTextColor(ACCENT);
        view.addView(position,new LinearLayout.LayoutParams(-1,dp(28)));
        web=new WebView(this);
        web.setBackgroundColor(Color.rgb(244,242,237));
        web.getSettings().setJavaScriptEnabled(false);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.getSettings().setDomStorageEnabled(false);
        web.getSettings().setSupportZoom(true);
        web.getSettings().setBuiltInZoomControls(true);
        web.getSettings().setDisplayZoomControls(false);
        web.setWebViewClient(new WebViewClient(){
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
                Uri uri=request.getUrl();
                if(!"https".equals(uri.getScheme())||!ASSET_HOST.equals(uri.getHost()))
                    return denied();
                try{
                    BookArchive currentBook=book;
                    if(currentBook==null)return denied();
                    WebResourceResponse asset=currentBook.response(uri.getEncodedPath());
                    return asset==null?denied():asset;
                }catch(Exception e){return denied();}
            }
            @Override public void onPageFinished(WebView w,String url){
                if(layoutMode==0&&restoreChapter==current&&restoreGeneration==renderGeneration&&restoreFraction>=0){
                    final int generation=restoreGeneration;final double fraction=restoreFraction;
                    w.postVisualStateCallback(generation,new WebView.VisualStateCallback(){
                        @Override public void onComplete(long id){
                            if(isDestroyed()||generation!=renderGeneration||restoreChapter!=current||layoutMode!=0)return;
                            double height=w.getContentHeight()*(double)w.getScale();
                            int range=(int)Math.max(0,Math.min(Integer.MAX_VALUE,height-w.getHeight()));
                            w.scrollTo(0,(int)Math.min(range,Math.max(0,height*fraction)));
                            restoreFraction=-1;restoreChapter=-1;restoreGeneration=-1;
                        }
                    });
                }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest request){
                return true; // Internal page links never navigate to the public network.
            }
            private WebResourceResponse denied(){
                return new WebResourceResponse("text/plain","utf-8",
                    new ByteArrayInputStream(new byte[0]));
            }
        });
        image=new NexusReaderImageView(this,delta->{display(current+delta);return kotlin.Unit.INSTANCE;});
        image.setBackgroundColor(0xff15181d);
        view.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        view.addView(image,new LinearLayout.LayoutParams(-1,0,1));
        image.setVisibility(View.GONE);
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        pageButtons=row;
        prev=button("Previous",()->display(current-1));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.rightMargin=dp(8);
        row.addView(prev,lp);
        next=button("Next",()->display(current+1));
        row.addView(next,new LinearLayout.LayoutParams(0,-2,1));
        view.addView(row,new LinearLayout.LayoutParams(-1,-2));
        work.submit(()->initialize());
    }
    private void initialize(){
        try{
            if(mode==1){
                count=UniversalReader.pdfPages(this,source);
            } else if(mode==6){
                NexusRarBook opened;
                if(com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY.equals(source.getAuthority())){
                    opened=NexusRarBook.scopedCloud(this,source);
                }else{
                    if(!NexusArchiveOperation.available(this,source))
                        throw new IOException("Open a verified CBR original");
                    NexusRegistry registry=new NexusRegistry(this);
                    NexusRegistry.Item original=registry.find(source.getLastPathSegment());
                    if(original==null)throw new IOException("CBR source verification failed");
                    opened=NexusCloudRetention.openRar(this,original);
                }
                if(isDestroyed()){opened.close();return;}
                rar=opened;count=opened.count();
            } else if(mode==7){
                String title=getIntent().getStringExtra("title");
                boolean csv="text/csv".equals(getIntent().getType())||(title!=null&&title.toLowerCase(java.util.Locale.ROOT).endsWith(".csv"));
                spreadsheet=NexusSpreadsheet.open(readBounded(source,24*1024*1024),csv);
                count=spreadsheet.count();
            } else if(mode==4){
                byte[] raw=readBounded(source,24*1024*1024);
                plainText=NexusOfficeDocuments.text(raw,getIntent().getType(),getIntent().getStringExtra("title"));
                count=(plainText.length()+32767)/32768;
            } else if(mode==3){
                document=readBounded(source,24*1024*1024);
                count=(RichDocxPreview.blockCount(document)+35)/36;
            } else {
                book=new BookArchive(this,source,mode==0);
                if(mode==2){
                    count=book.imageCount();
                    if(count==0){archiveEntries=book.fileList();mode=5;count=(archiveEntries.length()+99)/100;}
                }
                else count=book.chapterCount();
            }
            if(count<=0)throw new IOException("No readable pages in this source");
            int saved=getPreferences(Context.MODE_PRIVATE).getInt(sourceKey,0);
            NexusRegistry.Bookmark bookmark=null;
            int canonical=-1;
            if(canonicalSha!=null){
                NexusRegistry registry=new NexusRegistry(this);
                canonical=registry.readingPosition(canonicalSha);
                if(canonical>=0)saved=canonical;
                else bookmark=registry.bookmark(canonicalSha);
            }
            int requested=getIntent().getIntExtra("chapter",-1);
            final NexusRegistry.Bookmark initialBookmark=bookmark;
            final boolean useBookmark=requested<0&&canonical<0&&initialBookmark!=null&&initialBookmark.chapter<count;
            final int initial=Math.max(0,Math.min(count-1,requested>=0?requested:useBookmark?initialBookmark.chapter:saved));
            runOnUiThread(()->{
                if(isDestroyed())return;
                int savedLayout=layoutButton==null||mode==5?0:
                    getPreferences(Context.MODE_PRIVATE).getInt(sourceKey+":layout",0);
                layoutMode=savedLayout>=0&&savedLayout<=2?savedLayout:0;
                var preferences=getPreferences(Context.MODE_PRIVATE);
                boolean samePosition=initial==preferences.getInt(sourceKey+":scroll-page",-1)&&
                    layoutMode==preferences.getInt(sourceKey+":scroll-layout",-1);
                if(useBookmark){restoreChapter=initial;restoreFraction=initialBookmark.fraction;}
                else if(layoutMode==0&&samePosition){
                    restoreChapter=initial;restoreFraction=preferences.getFloat(sourceKey+":scroll-fraction",0f);
                }
                updateLayoutControls();
                if(layoutMode!=0){
                    current=initial;updatePosition();
                    int anchor=samePosition?preferences.getInt(sourceKey+":scroll-anchor",initial):initial;
                    openContinuous(samePosition?preferences.getInt(sourceKey+":scroll-offset",0):0,
                        Math.max(0,Math.min(count-1,anchor)));
                }
                else display(initial);
            });
        }catch(Exception e){
            runOnUiThread(()->{
                if(!isDestroyed())position.setText("Reader failed: "+e.getClass().getSimpleName()+
                    (e.getMessage()==null?"":": "+e.getMessage()));
            });
        }
    }
    private byte[] readBounded(Uri uri,int limit)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        boolean cloud=com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority());
        long expected=cloud?com.openlocal.office.core.FgTeraboxDocumentsProvider.sizeHint(uri):-1L;
        if(expected>limit)throw new IOException("Document exceeds the editor's size limit");
        try(InputStream input=cloud?openCloudDocument(uri):getContentResolver().openInputStream(uri)){
            if(input==null)throw new IOException("Cannot open source");
            byte[] buf=new byte[32768];int n;
            while((n=input.read(buf))!=-1){
                if(n>limit-out.size())throw new IOException("Document exceeds 24 MiB safety limit");
                out.write(buf,0,n);
            }
        }
        if(expected>=0&&out.size()!=expected)throw new IOException("Incomplete cloud document");
        return out.toByteArray();
    }

    private InputStream openCloudDocument(Uri uri)throws IOException{
        try{
            com.openlocal.office.core.FgTeraboxClient client=
                com.openlocal.office.core.FgTeraboxDocumentsProvider.clientForUri(this,uri);
            return client.open(com.openlocal.office.core.FgTeraboxDocumentsProvider.cloudPath(uri));
        }catch(Exception failure){throw new IOException("Could not open the cloud original",failure);}
    }
    private void bookmarkDialog(){
        if(canonicalSha==null||count<=0||mode==5||mode==7)return;
        final int chapter=current;
        final double offset=fraction();
        work.execute(()->{
            try{
                NexusRegistry.Bookmark saved=new NexusRegistry(this).bookmark(canonicalSha);
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    android.app.AlertDialog.Builder d=new android.app.AlertDialog.Builder(this).setTitle("Reading bookmark")
                        .setMessage(saved==null?"No saved bookmark":"Saved chapter / page "+(saved.chapter+1))
                        .setPositiveButton("Save current position",(dialog,which)->work.execute(()->{
                            try{new NexusRegistry(this).saveBookmark(canonicalSha,chapter,offset);
                                runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,"Bookmark saved",Toast.LENGTH_SHORT).show();});}
                            catch(Exception failure){runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,"Bookmark not saved",Toast.LENGTH_SHORT).show();});}
                        })).setNegativeButton("Close",null);
                    if(saved!=null&&saved.chapter<count)d.setNeutralButton("Go to bookmark",(dialog,which)->{
                        if(layoutMode!=0){layoutMode=0;closeContinuous();updateLayoutControls();}
                        restoreChapter=saved.chapter;restoreFraction=saved.fraction;
                        display(saved.chapter);
                    });
                    d.show();
                });
            }catch(Exception failure){runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,"Bookmark unavailable",Toast.LENGTH_SHORT).show();});}
        });
    }
    private void updatePosition(){
        position.setText((current+1)+" / "+count+(mode==7&&spreadsheet!=null?" · "+spreadsheet.label(current):""));
        prev.setEnabled(current>0);next.setEnabled(current+1<count);
        prev.setAlpha(current>0?1f:.3f);next.setAlpha(current+1<count?1f:.3f);
        getPreferences(Context.MODE_PRIVATE).edit().putInt(sourceKey,current).apply();
        if(mode!=5&&mode!=7&&count>0&&(canonicalSha!=null||scopedCloud)){
            final int p=current,n=count;
            final String mime=getIntent().getType(),title=heading.getText().toString();
            if(!work.isShutdown())work.execute(()->{
                try{
                    NexusRegistry registry=new NexusRegistry(getApplicationContext());
                    if(canonicalSha!=null)registry.noteReadingProgress(canonicalSha,p,n);
                    else registry.noteCloudProgress(source,mime,title,source.toString(),false,p,n);
                }
                catch(RuntimeException ignored){}
            });
        }
    }
    private void updateLayoutControls(){
        if(layoutButton!=null)layoutButton.setText(layoutMode==0?"Pages":layoutMode==1?"Vertical":"Horizontal");
        if(pageButtons!=null)pageButtons.setVisibility(layoutMode==0?View.VISIBLE:View.GONE);
        getPreferences(Context.MODE_PRIVATE).edit().putInt(sourceKey+":layout",layoutMode).apply();
    }
    private static String pageKey(int index,int viewportPixels,boolean horizontal){
        return index+":"+Math.max(1,viewportPixels)+":"+horizontal;
    }

    private void verifyPageScope()throws IOException{
        if(readerClosed)throw new IOException("Reader closed");
        if(scopedCloud){
            com.openlocal.office.core.FgTeraboxDocumentsProvider.clientForUri(this,source);
        }
    }

    private Bitmap cachedPage(int index,int viewportPixels,boolean horizontal){
        try{
            verifyPageScope();
            Bitmap bitmap=decodedPages.get(pageKey(index,viewportPixels,horizontal));
            return bitmap!=null&&!bitmap.isRecycled()?bitmap:null;
        }catch(IOException unavailable){return null;}
    }

    private Bitmap decodePage(int index,int viewportPixels,boolean horizontal){
        boolean acquired=false;
        try{
            verifyPageScope();
            Bitmap ready=cachedPage(index,viewportPixels,horizontal);
            if(ready!=null)return ready;
            pageDecode.lockInterruptibly();acquired=true;
            ready=cachedPage(index,viewportPixels,horizontal);
            if(ready!=null)return ready;
            Bitmap bitmap=decodeOriginalPage(index,viewportPixels,horizontal);
            verifyPageScope();
            if(Thread.currentThread().isInterrupted())throw new InterruptedException("Page cancelled");
            decodedPages.put(pageKey(index,viewportPixels,horizontal),bitmap);
            return bitmap;
        }catch(InterruptedException cancelled){
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("Page cancelled");
        }catch(IOException unavailable){throw new IllegalStateException("Page unavailable",unavailable);}
        finally{if(acquired)pageDecode.unlock();}
    }

    private Bitmap decodeOriginalPage(int index,int viewportPixels,boolean horizontal){
        try{
            if(mode==1){
                int width=Math.max(360,Math.min(1900,horizontal?viewportPixels/2:viewportPixels));
                byte[] data=Base64.decode(UniversalReader.pdfPage(this,source,index,width),Base64.DEFAULT);
                Bitmap bitmap=BitmapFactory.decodeByteArray(data,0,data.length);
                if(bitmap==null)throw new IOException("PDF page decode failed");
                return bitmap;
            }
            InputStream raw;
            if(mode==6){
                NexusRarBook archive=rar;
                if(archive==null)throw new IOException("Archive unavailable");
                raw=new ByteArrayInputStream(archive.page(index));
            }else{
                BookArchive archive=book;
                if(archive==null)throw new IOException("Archive unavailable");
                WebResourceResponse response=archive.response(Uri.parse(archive.archiveEntry(index)).getEncodedPath());
                if(response==null||response.getData()==null)throw new IOException("Page unavailable");
                raw=response.getData();
            }
            try(BufferedInputStream input=new BufferedInputStream(raw)){
                input.mark(2*1024*1024);
                BitmapFactory.Options options=new BitmapFactory.Options();
                options.inJustDecodeBounds=true;
                BitmapFactory.decodeStream(input,null,options);
                input.reset();
                if(options.outWidth<=0||options.outHeight<=0)throw new IOException("Invalid image page");
                int fit=horizontal?options.outHeight:options.outWidth;
                int edge=Math.max(options.outWidth,options.outHeight);
                int target=Math.max(720,viewportPixels);
                options.inSampleSize=1;
                while((fit/(options.inSampleSize*2)>=target||edge/options.inSampleSize>4096||
                    (long)(options.outWidth/options.inSampleSize)*(options.outHeight/options.inSampleSize)>6_000_000L)
                    && options.inSampleSize<128)options.inSampleSize*=2;
                options.inJustDecodeBounds=false;
                Bitmap bitmap=BitmapFactory.decodeStream(input,null,options);
                if(bitmap==null)throw new IOException("Page decode failed");
                return bitmap;
            }
        }catch(Exception failure){
            throw new IllegalStateException("Page unavailable",failure);
        }
    }

    private void closeContinuous(){
        NexusContinuousReader old=continuous;
        continuous=null;
        if(old!=null)view.removeView(old.getView());
    }

    private void openContinuous(int offset){openContinuous(offset,current);}
    private void openContinuous(int offset,int anchor){
        closeContinuous();
        image.setVisibility(View.GONE);
        web.stopLoading();web.setVisibility(View.GONE);
        final boolean horizontal=layoutMode==2;
        NexusContinuousReader reader=new NexusContinuousReader(this,count,anchor,Math.max(0,offset),horizontal,
            (index,viewport)->decodePage(index,viewport,horizontal),
            (index,viewport)->cachedPage(index,viewport,horizontal),
            index->{
                if(!isDestroyed()&&layoutMode!=0&&index>=0&&index<count&&index!=current){
                    current=index;updatePosition();
                }
            });
        continuous=reader;
        view.addView(reader.getView(),view.indexOfChild(web),new LinearLayout.LayoutParams(-1,0,1));
    }

    private void switchLayout(){
        if(count<=0||mode==5)return;
        layoutMode=(layoutMode+1)%3;
        renderGeneration++;
        if(renderTask!=null)renderTask.cancel(false);
        if(prefetchTask!=null)prefetchTask.cancel(false);
        updateLayoutControls();
        if(layoutMode==0){closeContinuous();display(current);return;}
        openContinuous(0);
    }
    private void display(int requested){
        if(count==0||requested<0||requested>=count||isDestroyed())return;
        current=requested;updatePosition();
        if(layoutMode!=0){
            if(continuous!=null)continuous.jump(requested);
            return;
        }
        final int generation=++renderGeneration;
        if(restoreChapter==requested&&restoreFraction>=0)restoreGeneration=generation;
        else{restoreChapter=-1;restoreFraction=-1;restoreGeneration=-1;}
        final int index=requested;
        if(renderTask!=null)renderTask.cancel(false);
        if(prefetchTask!=null)prefetchTask.cancel(false);
        final int viewport=getResources().getDisplayMetrics().widthPixels;
        if(mode==1||mode==2||mode==6){
            Bitmap warm=cachedPage(index,viewport,false);
            if(warm!=null){
                showDecodedPage(warm,index,generation,viewport);
                return;
            }
        }
        renderTask=work.submit(()->{
            // Rapid page requests must not decode superseded queued pages.
            if(readerClosed||renderGeneration!=generation)return;
            try{
                if(mode==1||mode==2||mode==6){
                    Bitmap bmp=decodePage(index,viewport,false);
                    runOnUiThread(()->showDecodedPage(bmp,index,generation,viewport));
                } else if(mode==5){
                    StringBuilder listing=new StringBuilder("<html><meta name='viewport' content='width=device-width, initial-scale=1'><body style='padding:14px;font:16px sans-serif;overflow-wrap:anywhere'><h2>Archive contents</h2>");
                    int end=Math.min(archiveEntries.length(),(index+1)*100);
                    for(int i=index*100;i<end;i++){
                        JSONObject entry=archiveEntries.getJSONObject(i);
                        listing.append("<p>").append(safeHtml(entry.optString("name"))).append("<br><small>")
                            .append(entry.optLong("size",-1)).append(" bytes</small></p>");
                    }
                    listing.append("</body></html>");
                    showHtml(listing.toString(),"https://fg-assets.invalid/",index,generation);
                } else if(mode==7){
                    showHtml(spreadsheet.html(index),"https://fg-assets.invalid/",index,generation);
                } else if(mode==4){
                    int start=index*32768,end=Math.min(plainText.length(),start+32768);
                    showHtml("<html><meta name='viewport' content='width=device-width, initial-scale=1'><body style='white-space:pre-wrap;overflow-wrap:anywhere;padding:16px;font:18px/1.6 sans-serif'>"+safeHtml(plainText.substring(start,end))+"</body></html>","https://fg-assets.invalid/",index,generation);
                } else if(mode==3){
                    JSONArray chunks=new JSONArray(RichDocxPreview.window(document,index*36,36));
                    StringBuilder html=new StringBuilder("<html><meta name='viewport' content='width=device-width, initial-scale=1'><style>body{background:#f4f2ed;color:#151721;font:17px/1.6 sans-serif;padding:18px}img{max-width:100%}table{max-width:100%;overflow:auto}</style>");
                    for(int i=0;i<chunks.length();i++){
                        JSONArray block=chunks.optJSONArray(i);
                        if(block!=null)html.append(block.optString(1));
                    }
                    html.append("</html>");
                    showHtml(html.toString(),"https://fg-assets.invalid/",index,generation);
                } else {
                    JSONObject chapter=book.chapter(index);
                    String html=chapter.optString("html","");
                    String base=chapter.optString("base","https://fg-assets.invalid/");
                    showHtml(html,base,index,generation);
                }
            }catch(Exception|OutOfMemoryError e){
                runOnUiThread(()->{
                    if(!isDestroyed()&&current==index&&renderGeneration==generation)
                        position.setText("Page unavailable: "+e.getClass().getSimpleName());
                });
            }
        });
    }

    private void showDecodedPage(Bitmap bitmap,int index,int generation,int viewport){
        if(readerClosed||isDestroyed()||current!=index||renderGeneration!=generation||layoutMode!=0)return;
        try{verifyPageScope();}catch(IOException unavailable){
            position.setText("Page unavailable: source disconnected");return;
        }
        web.setVisibility(View.GONE);image.setVisibility(View.VISIBLE);
        image.showPage(bitmap,index);
        // Decode at most one neighbour, after the selected page is visible.
        // Superseded queued prefetches are cancelled by display/switchLayout.
        if(index+1<count&&!work.isShutdown()&&cachedPage(index+1,viewport,false)==null){
            prefetchTask=work.submit(()->{
                if(readerClosed||renderGeneration!=generation)return;
                try{decodePage(index+1,viewport,false);}
                catch(Exception|OutOfMemoryError unavailable){/* Next explicit open can retry. */}
            });
        }
    }
    private void showHtml(String html,String base,int index,int generation){
        runOnUiThread(()->{
            if(isDestroyed()||current!=index||renderGeneration!=generation||layoutMode!=0)return;
            image.setVisibility(View.GONE);web.setVisibility(View.VISIBLE);
            web.loadDataWithBaseURL(base,html,"text/html","UTF-8",null);
        });
    }
    @Override protected void onPause(){
        if(count>0&&sourceKey!=null){
            var editor=getPreferences(Context.MODE_PRIVATE).edit().putInt(sourceKey+":scroll-page",current)
                .putInt(sourceKey+":scroll-layout",layoutMode);
            if(continuous!=null)editor.putInt(sourceKey+":scroll-offset",continuous.scrollOffset())
                .putInt(sourceKey+":scroll-anchor",continuous.scrollAnchor());
            else if(restoreGeneration<0)editor.putFloat(sourceKey+":scroll-fraction",(float)fraction());
            editor.apply();
        }
        super.onPause();
    }
    @Override protected void onDestroy(){
        readerClosed=true;
        renderGeneration++;
        if(renderTask!=null)renderTask.cancel(true);
        if(prefetchTask!=null)prefetchTask.cancel(true);
        work.shutdownNow();
        closeContinuous();
        decodedPages.evictAll();
        if(web!=null){web.loadUrl("about:blank");web.destroy();}
        if(book!=null)try{book.close();}catch(Exception ignored){}
        if(rar!=null)try{rar.close();}catch(Exception ignored){}
        super.onDestroy();
    }
}
