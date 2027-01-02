package com.asterion.nexus;

import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.*;
import android.widget.*;
import com.openlocal.office.core.BookArchive;
import com.openlocal.office.core.RichDocxPreview;
import com.openlocal.office.core.WordFlow;
import com.openlocal.office.core.PagedDocxPreview;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.concurrent.*;
import java.security.*;

/** Actual Rounder seekable book/comic reader and native PDF page rendering.
 * Content remains in its source; only chapter/page bytes are requested.
 */
public final class NexusReaderActivity extends androidx.activity.ComponentActivity {
    private static final java.util.concurrent.atomic.AtomicInteger BOOK_READER_ACTIVE=new java.util.concurrent.atomic.AtomicInteger();
    static boolean bookReaderActive(){return BOOK_READER_ACTIVE.get()!=0;}
    private static final int PANEL=NexusViewRoles.PANEL,ACCENT=NexusViewRoles.ACCENT,FG=NexusViewRoles.TEXT;
    private static final String ASSET_HOST="fg-assets.invalid";
    private final ExecutorService work=Executors.newSingleThreadExecutor();
    private final ExecutorService prefetch=Executors.newSingleThreadExecutor();
    private final ExecutorService progressWriter=Executors.newSingleThreadExecutor();
    private final android.os.Handler progressHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable pendingProgress;
    private boolean progressPaused=true;
    private String usageSession=NexusUsageEvidence.session();
    private boolean usageChosen=false;
    // Per-open-original cache: never share page pixels across books, accounts,
    // or reader sessions. The UI may retain a bitmap after LRU eviction.
    private final android.util.LruCache<String,Bitmap> decodedPages=
        new android.util.LruCache<String,Bitmap>(NexusReaderPagePolicy.cacheBytes(Runtime.getRuntime().maxMemory())){
            @Override protected int sizeOf(String key,Bitmap bitmap){return bitmap.getAllocationByteCount();}
        };
    // Keep source dimensions even after pixels are evicted. Recycled
    // continuous pages must not revert to a guessed aspect ratio.
    private final java.util.concurrent.ConcurrentHashMap<Integer,Float> pageAspects=new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<Integer,int[]> rasterBounds=new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.locks.ReentrantLock pageDecode=
        new java.util.concurrent.locks.ReentrantLock(true);
    private Future<?> initializationTask,renderTask,prefetchTask;
    private volatile boolean readerClosed;
    private ReaderWebView web;
    private NexusContinuousReader continuous;
    private NexusReaderImageView image;
    private LinearLayout view,readerChrome,readerPositionOverlay;
    private FrameLayout readerRoot;
    private View metadataPane;
    private boolean metadataCandidate,metadataConsumed,metadataHorizontal;
    private float metadataX,metadataY;
    private int metadataPointer=-1;
    private final androidx.activity.OnBackPressedCallback metadataBack=
        new androidx.activity.OnBackPressedCallback(false){
            @Override public void handleOnBackPressed(){closeReaderMetadata();}
        };
    private PopupMenu activeReaderMenu;
    private int restoredPage=-1,restoredLayout=-1,restoredRasterAnchor=-1,restoredRasterOffset=0,restoredMode=-1;
    private double restoredRasterFraction=-1;
    private boolean restoredSession;
    private double restoredTextFraction=-1;
    private NexusReaderPagePolicy.ChapterBoundaryGesture boundaryGesture;
    private int boundaryGeneration=-1;
    private TextView heading,position,readerMenu,seekPage,detailRetry;
    private LinearLayout readingSeekRow;
    private SeekBar readingSeek;
    private boolean seekDragging,seekCancelled;
    private android.widget.ProgressBar opening;
    private int requestedPage=-1;
    private volatile String expectedHtmlUrl;
    private volatile int htmlIndex=-1,htmlGeneration=-1;
    private volatile boolean ready;
    private boolean initializing=false,renderFailed=false;
    private boolean fixedChapter=false;
    private int textScale=100;
    private volatile BookArchive book;
    private final java.util.concurrent.atomic.AtomicReference<NexusLargeEpubReader> largeEpub=new java.util.concurrent.atomic.AtomicReference<>();
    private void closeLargeEpub(){NexusLargeEpubReader projection=largeEpub.getAndSet(null);if(projection!=null)projection.close();}
    private volatile NexusRarBook rar;
    private final java.util.concurrent.atomic.AtomicReference<NexusPdfSession> pdfSession=
        new java.util.concurrent.atomic.AtomicReference<>();
    private volatile int count=0,current=-1,mode=0;
    private volatile java.util.List<NexusSpreadsheetReading.SheetTab> sheetTabs=java.util.List.of();
    private int sheetStart(int page){
        int result=-1;for(NexusSpreadsheetReading.SheetTab tab:sheetTabs){
            if(tab.firstPage()>page)break;result=tab.firstPage();
        }return result;
    }
    private void saveSheetViewport(){
        if(mode!=7||current<0||current!=requestedPage||htmlGeneration!=renderGeneration||renderFailed||sourceKey==null||web==null||readerRevision()==null)return;
        int start=sheetStart(current);if(start<0)return;
        getPreferences(Context.MODE_PRIVATE).edit().putInt(sourceKey+":sheet-page:"+start,current)
            .putInt(sourceKey+":sheet-x:"+current,web.getScrollX()).putInt(sourceKey+":sheet-y:"+current,web.getScrollY()).apply();
    }
    private String sheetNavigation(String html,int index,int generation){
        StringBuilder tabs=new StringBuilder("<nav aria-label='Worksheets'>");
        int selected=sheetStart(index);
        for(NexusSpreadsheetReading.SheetTab tab:sheetTabs){
            tabs.append("<a href='https://fg-assets.invalid/?sheet_page=").append(tab.firstPage()).append("&amp;sheet_generation=").append(generation)
                .append("' aria-current='").append(tab.firstPage()==selected).append("'>").append(safeHtml(tab.name())).append("</a>");
        }
        int end=html.indexOf("</style>");
        return end<0?html:html.substring(0,end+8)+tabs.append("</nav>")+html.substring(end+8);
    }

    private int originalMode=0;
    private Uri historySource;
    private volatile Uri source;
    private String sourceKey;
    private byte[] document;
    private volatile int wordBlocks,wordFocus=-1;
    private static final int WORD_PAGE=RichDocxPreview.BLOCKS_PER_PAGE;
    private final java.util.concurrent.atomic.AtomicReference<WordFlow> wordFlow=
        new java.util.concurrent.atomic.AtomicReference<>();
    private String plainText;
    private final java.util.concurrent.atomic.AtomicReference<NexusOfficeTextStream> officeTextFlow=new java.util.concurrent.atomic.AtomicReference<>();
    private TextOpening textOpening;
    private boolean indexedPlain,indexedDocument;
    private long indexedPlainLocation;
    private NexusRegistry.RemoteLocation indexedPlainRemote;
    private final java.util.concurrent.atomic.AtomicReference<NexusSpreadsheetReading> spreadsheet=new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicReference<NexusZipBrowser> zipBrowser=new java.util.concurrent.atomic.AtomicReference<>();
    private boolean archiveMemberRequested;
    private String archiveFolder="",archiveAfter="";
    private boolean archiveFlat;
    private volatile java.util.List<com.openlocal.office.core.SeekableZip.DirectoryHit> archiveDirectoryRows=java.util.List.of();
    private final java.util.ArrayDeque<String> archiveHistory=new java.util.ArrayDeque<>();
    private boolean archiveBack(){
        if(mode!=5||archiveFlat||archiveHistory.isEmpty())return false;
        String old=archiveHistory.pop();int split=old.indexOf(0);
        archiveFolder=old.substring(0,split);archiveAfter=old.substring(split+1);display(0);return true;
    }
    private void enterArchive(String folder,String after){
        archiveHistory.push(archiveFolder+"\0"+archiveAfter);
        archiveFolder=folder;archiveAfter=after;archiveFlat=false;display(0);
    }
    private String archiveLink(String key,String value,int generation){
        return safeHtml(Uri.parse("https://fg-assets.invalid/").buildUpon().appendQueryParameter(key,value)
            .appendQueryParameter(ARCHIVE_GENERATION,Integer.toString(generation)).build().toString());
    }

    private int archiveOpenTicket;
    private long archiveMemberOrdinal;
    private String archiveMemberWitness,archiveParentWitness,restoredArchiveMemberSha;
    private int archiveMatchPage=-1;
    private String archiveMatchQuery,archiveExpectedSha,archiveMatchWitness;
    private volatile String archiveMemberSha,archiveMemberLabel;
    private static final String ARCHIVE_MEMBER="nexus_archive_member",ARCHIVE_WITNESS="nexus_archive_witness",
        ARCHIVE_PARENT="nexus_archive_parent",ARCHIVE_GENERATION="nexus_archive_generation",
        ARCHIVE_MATCH_PAGE="nexus_archive_match_page",ARCHIVE_MATCH_QUERY="nexus_archive_match_query",
        ARCHIVE_MATCH_SHA="nexus_archive_match_sha",ARCHIVE_MATCH_WITNESS="nexus_archive_match_witness";
     private int layoutMode=0;
    private volatile int renderGeneration=0;
    private double restoreFraction=-1;
    private int restoreChapter=-1;
    private int restoreGeneration=-1;
    private String canonicalSha;
    private volatile NexusBookIndex.Anchor indexedMatch;
    private volatile NexusSpreadsheetTextIndex.Match indexedGridMatch;
    private boolean restoredGridMatch;
    private int indexedChapter=-1;
    private boolean matchFocusPending;
    private boolean scopedCloud,scopedGeneratedWriting;
    private volatile NexusGeneratedWritingBinding generatedWriting;
    private volatile NexusDeviceRevision deviceRevision;
    private final NexusReaderRevisionGate revisionGate=new NexusReaderRevisionGate();
    private volatile String cloudRevision;
    private String restoredRevision;
    private volatile String registeredSelection;
    // A password challenge belongs to this selected original revision.
    // Passwords are never saved in a reader field, URI, history or Bundle.
    private volatile String passwordChallengeRevision;
    private android.app.AlertDialog pdfPasswordDialog;
    private static final class ReaderWebView extends WebView{
        ReaderWebView(Context context){super(context);}
        int extent(boolean horizontal){
            return Math.max(1,horizontal?computeHorizontalScrollRange():computeVerticalScrollRange());
        }
        double fraction(boolean horizontal){
            return Math.max(0,Math.min(1,(horizontal?getScrollX():getScrollY())/(double)extent(horizontal)));
        }
        void restore(boolean horizontal,double fraction){
            int maximum=Math.max(0,extent(horizontal)-(horizontal?getWidth():getHeight()));
            int offset=(int)Math.min(maximum,Math.max(0,extent(horizontal)*fraction));
            scrollTo(horizontal?offset:0,horizontal?0:offset);
        }
    }
    private boolean rasterContinuous(){return rasterMode()&&layoutMode!=0;}
    // Both the bounded index and the in-memory fallback produce the same
    // reflowable, escaped text pages. Neither is a raster document.
    private boolean proseMode(){return mode==0||mode==4;}
    private boolean proseContinuous(){return proseMode()&&layoutMode!=0;}
    private boolean proseHorizontal(){return proseContinuous()&&layoutMode==2&&!fixedChapter;}
    private double fraction(){
        if(web==null||web.getVisibility()!=View.VISIBLE||rasterContinuous())return 0;
        if(current<0||current!=requestedPage||htmlGeneration!=renderGeneration)return 0;
        return web.fraction(proseHorizontal());
    }
    private int dp(int size){return (int)(getResources().getDisplayMetrics().density*size+.5f);}
    private static String safeHtml(String s){
        return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");
    }
    private static final String HORIZONTAL_COLUMNS=
        "html{width:100%!important;height:100%!important;overflow-x:auto!important;overflow-y:hidden!important}"+
        "body{width:100vw!important;height:100vh!important;max-width:none!important;"+
        "max-height:100vh!important;padding:1em!important;overflow:visible!important;"+
        "column-count:auto!important;column-width:calc(100vw - 2em)!important;"+
        "column-gap:2em!important;column-fill:auto!important}";
    private static String fictionBookReadingHtml(String body,boolean horizontal){
        return "<!doctype html><html><head><meta name='viewport' content='width=device-width, initial-scale=1'>"+
            "<meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; img-src https://fg-assets.invalid; style-src 'unsafe-inline'\">"+
            "<style>body{box-sizing:border-box;margin:0;padding:1em;background:#0e1013;color:#e5e9ec;"+
            "font:18px/1.65 Georgia,serif;white-space:pre-wrap;overflow-wrap:anywhere}"+
            ".fb2-image{display:block;max-width:100%;height:auto;max-height:75vh;object-fit:contain;margin:0.65em auto;break-inside:avoid}"+
            (horizontal?HORIZONTAL_COLUMNS:"")+"</style></head><body>"+body+"</body></html>";
    }
    static String plainReadingHtml(String page,NexusBookIndex.Anchor anchor,boolean continuation,boolean horizontal)throws IOException{
        // Avoid a DOM round trip that can drop leading whitespace or fold
        // blank lines. Only Nexus may insert a cross-section highlight.
        String text;
        if(anchor==null||!anchor.crossesSection())text=safeHtml(page);
        else{
            int[] part=NexusPlainBoundary.sectionRange(anchor,page,continuation);
            if(part==null)throw new IOException("The indexed boundary no longer matches the displayed text");
            text=safeHtml(page.substring(0,part[0]))+"<mark style='background:#fde178;color:#191722'>"+
                safeHtml(page.substring(part[0],part[1]))+"</mark>"+safeHtml(page.substring(part[1]));
        }
        return "<!doctype html><html><head><meta name='viewport' content='width=device-width, initial-scale=1'>"+
            "<meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; style-src 'unsafe-inline'\">"+
            "<style>body{box-sizing:border-box;margin:0;padding:1em;background:#0e1013;color:#e5e9ec;"+
            "font:18px/1.65 Georgia,serif;white-space:pre-wrap;overflow-wrap:anywhere}"+
            (horizontal?HORIZONTAL_COLUMNS:"")+"</style></head><body>"+text+"</body></html>";
    }
    private TextView text(String value,int sp){
        TextView t=new TextView(this);t.setText(value);t.setTextColor(FG);t.setTextSize(Math.max(12,sp));
        return t;
    }
    private GradientDrawable buttonBg(){
        GradientDrawable d=new GradientDrawable();d.setColor(Color.TRANSPARENT);return d;
    }
    private TextView button(String title,Runnable run){
        TextView t=text(title,15);t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(52));t.setPadding(dp(13),dp(10),dp(13),dp(10));
        t.setBackground(buttonBg());t.setOnClickListener(v->run.run());t.setFocusable(true);
        return t;
    }
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        if(saved!=null){usageSession=saved.getString("nexus-owner-usage-session",usageSession);usageChosen=saved.getBoolean("nexus-owner-usage-chosen",false);}
        BOOK_READER_ACTIVE.incrementAndGet();
        NexusPhoneUploadActions.attach(this,false);
        restoredSession=saved!=null;
        if(saved!=null){
            archiveFolder=saved.getString("archive-folder","");
            archiveAfter=saved.getString("archive-after","");
            archiveFlat=saved.getBoolean("archive-flat",false);
            java.util.ArrayList<String> history=saved.getStringArrayList("archive-history");
            if(history!=null)for(String old:history)if(old.indexOf(0)>=0)archiveHistory.addLast(old);
            restoredPage=saved.getInt("displayed-page",-1);
            restoredLayout=saved.getInt("reader-layout",-1);
            restoredTextFraction=saved.getDouble("text-fraction",-1);
            restoredRasterAnchor=saved.getInt("raster-anchor",-1);
            restoredRasterOffset=saved.getInt("raster-offset",0);
            restoredRasterFraction=saved.getDouble("raster-fraction",-1);
            restoredMode=saved.getInt("reader-mode",-1);
            restoredGridMatch=saved.getBoolean("grid-selected-match",false);
            restoredRevision=saved.getString("reader-revision");
            restoredArchiveMemberSha=saved.getString("archive-member-sha");
            registeredSelection=saved.getString("reader-selection");
        }
        source=getIntent().getData();
        if(source==null){finish();return;}
        historySource=source;
        sourceKey=NexusOriginalStore.sourceKey(source.toString());
        if(NexusArchiveOperation.available(this,source))canonicalSha=source.getLastPathSegment();
        scopedCloud=com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY.equals(source.getAuthority());
        String type=getIntent().getType();
        scopedGeneratedWriting="text/plain".equals(type)&&
            (getPackageName()+".generated-content").equals(source.getAuthority())&&
            source.getPathSegments().size()==3&&"E07".equals(source.getPathSegments().get(0));
        String path=source.toString().toLowerCase(java.util.Locale.ROOT);
        String title=getIntent().getStringExtra("title");
        // An indexed selected document keeps its original MIME as authority,
        // but the same native router still determines its effective layout.
        type=NexusFileOpen.resolveMime(type,title);
        archiveMemberRequested=getIntent().hasExtra(ARCHIVE_MEMBER);
        if(archiveMemberRequested){
            archiveMemberOrdinal=getIntent().getLongExtra(ARCHIVE_MEMBER,-1L);
            archiveMemberWitness=getIntent().getStringExtra(ARCHIVE_WITNESS);
            archiveParentWitness=getIntent().getStringExtra(ARCHIVE_PARENT);
            if(!(NexusFileOpen.zipReader(type)||path.endsWith(".zip")||path.endsWith(".cbz"))||
                archiveMemberOrdinal<1L||!NexusArchiveMemberText.witness(archiveMemberWitness)||
                !NexusArchiveMemberText.witness(archiveParentWitness)||getIntent().hasExtra("nexus_private_text_query")){
                finish();return;
            }
            if(getIntent().hasExtra(ARCHIVE_MATCH_PAGE)||getIntent().hasExtra(ARCHIVE_MATCH_QUERY)||
                getIntent().hasExtra(ARCHIVE_MATCH_SHA)||getIntent().hasExtra(ARCHIVE_MATCH_WITNESS)){
                archiveMatchPage=getIntent().getIntExtra(ARCHIVE_MATCH_PAGE,-1);
                archiveMatchQuery=getIntent().getStringExtra(ARCHIVE_MATCH_QUERY);
                archiveExpectedSha=getIntent().getStringExtra(ARCHIVE_MATCH_SHA);
                archiveMatchWitness=getIntent().getStringExtra(ARCHIVE_MATCH_WITNESS);
                if(archiveMatchPage<0||!NexusArchiveMemberText.canFind(archiveMatchQuery)||
                    !NexusArchiveMemberText.witness(archiveExpectedSha)||!NexusArchiveMemberText.witness(archiveMatchWitness)){
                    finish();return;
                }
            }
            mode=4;
        }else if("application/pdf".equals(type)||path.endsWith(".pdf"))mode=1;
        else if("application/vnd.openxmlformats-officedocument.wordprocessingml.document".equals(type)
                ||path.endsWith(".docx"))mode=3;
        else if("application/epub+zip".equals(type))mode=0;
        // Old exact ODS FTS hits address the existing native text
        // projection rather than grid page ordinals. Keep that contract
        // while ordinary ODS opening now uses the actual worksheet cells.
        else if(NexusSpreadsheet.ods(type,title)&&getIntent().hasExtra("nexus_private_text_query"))mode=4;
        else if(NexusSpreadsheet.supported(type,title))mode=7;
        else if(NexusFileOpen.zipReader(type))mode=2;
        else if("text/plain".equals(type)||NexusOfficeDocuments.readable(type,title))mode=4;
        else if(path.endsWith(".cbz")||path.endsWith(".zip"))mode=2;
        else if(NexusRarBook.supported(type)||path.endsWith(".cbr"))mode=6;
        else mode=0;
        originalMode=mode;
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        androidx.core.view.WindowInsetsControllerCompat barsController=new androidx.core.view.WindowInsetsControllerCompat(getWindow(),getWindow().getDecorView());
        barsController.setSystemBarsBehavior(androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        barsController.setAppearanceLightStatusBars(false);barsController.setAppearanceLightNavigationBars(false);
        barsController.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars());
        view=new LinearLayout(this);view.setOrientation(LinearLayout.VERTICAL);
        view.setBackgroundColor(NexusViewRoles.CANVAS);
        FrameLayout root=new FrameLayout(this);
        readerRoot=root;
        getOnBackPressedDispatcher().addCallback(this,new androidx.activity.OnBackPressedCallback(true){
            @Override public void handleOnBackPressed(){if(metadataPane!=null)closeReaderMetadata();else if(readerChrome!=null&&readerChrome.getVisibility()==View.VISIBLE&&!renderFailed)setReaderChrome(false);else if(!archiveBack())finish();}
        });
        getOnBackPressedDispatcher().addCallback(this,metadataBack);
        root.setBackgroundColor(NexusViewRoles.CANVAS);
        root.addView(view,new FrameLayout.LayoutParams(-1,-1));
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root,(target,insets)->{
            androidx.core.graphics.Insets bars=insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars()|
                androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            // Controls avoid live insets without reserving any reading area.
            if(readerChrome!=null)readerChrome.setPadding(bars.left+dp(12),bars.top+dp(2),bars.right+dp(12),dp(10));
            if(readerPositionOverlay!=null)readerPositionOverlay.setPadding(bars.left+dp(16),dp(18),bars.right+dp(16),bars.bottom+dp(12));
            return insets;
        });
        setContentView(root);
        androidx.core.view.ViewCompat.requestApplyInsets(root);
        heading=text(getIntent().getStringExtra("title")==null?
            "Reader":getIntent().getStringExtra("title"),16);
        heading.setSingleLine(true);heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout metadataHeading=new LinearLayout(this);
        metadataHeading.setGravity(Gravity.CENTER_VERTICAL);
        TextView back=button("‹",()->{if(!archiveBack())finish();});back.setContentDescription("Back");back.setTextSize(25);
        metadataHeading.addView(back,new LinearLayout.LayoutParams(dp(48),dp(48)));
        LinearLayout labels=new LinearLayout(this);labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(2),dp(3),dp(6),dp(3));
        labels.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        position=text("Opening",12);position.setTextColor(ACCENT);
        position.setMaxLines(2);position.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labels.setContentDescription("Current document");
        metadataHeading.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        readerMenu=button("···",()->showReaderMenu());readerMenu.setContentDescription("Reading controls");
        readerMenu.setMinHeight(dp(48));readerMenu.setPadding(dp(12),dp(5),dp(12),dp(5));
        metadataHeading.addView(readerMenu,new LinearLayout.LayoutParams(-2,-2));
        readerChrome=new LinearLayout(this);
        readerChrome.setOrientation(LinearLayout.VERTICAL);
        readerChrome.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xd9000000,0x990e1013,0x000e1013}));
        readerChrome.setPadding(dp(10),dp(4),dp(8),dp(4));
        readerChrome.addView(metadataHeading,new LinearLayout.LayoutParams(-1,-2));
        // A direct seek is part of temporary reader chrome, never permanent
        // reading space. Scrubbing changes only the proposed target; release
        // requests exactly one page through the existing checked reader path.
        readingSeekRow=new LinearLayout(this);
        readingSeekRow.setGravity(Gravity.CENTER_VERTICAL);
        readingSeekRow.setVisibility(View.GONE);
        readingSeek=new SeekBar(this);
        readingSeek.setMinHeight(dp(48));
        readingSeek.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        readingSeek.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        readingSeek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(NexusViewRoles.BORDER));
        readingSeek.setContentDescription("Reading progression");
        readingSeekRow.addView(readingSeek,new LinearLayout.LayoutParams(0,dp(48),1));
        seekPage=button("Go to",this::showJump);
        seekPage.setTextSize(12);seekPage.setMinHeight(dp(48));
        seekPage.setPadding(dp(9),dp(4),dp(9),dp(4));
        readingSeekRow.addView(seekPage,new LinearLayout.LayoutParams(-2,-2));
        readingSeek.setOnTouchListener((v,event)->{
            if(event.getActionMasked()==android.view.MotionEvent.ACTION_CANCEL)seekCancelled=true;
            return false;
        });
        readingSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onStartTrackingTouch(SeekBar bar){seekDragging=true;seekCancelled=false;}
            @Override public void onProgressChanged(SeekBar bar,int value,boolean fromUser){
                if(!fromUser)return;
                bar.setContentDescription("Go to "+(mode==0?"position ":"page ")+(value+1)+" of "+count);
                if(seekDragging)seekPage.setText((value+1)+" / "+count);
                else seekTo(value);
            }
            @Override public void onStopTrackingTouch(SeekBar bar){
                int target=bar.getProgress();seekDragging=false;
                if(!seekCancelled)seekTo(target);else syncReadingSeek();
            }
        });
        root.addView(readerChrome,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
        readerPositionOverlay=new LinearLayout(this);readerPositionOverlay.setOrientation(LinearLayout.VERTICAL);
        readerPositionOverlay.setGravity(Gravity.CENTER_HORIZONTAL);readerPositionOverlay.setPadding(dp(16),dp(18),dp(16),dp(12));
        readerPositionOverlay.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,new int[]{0xd9000000,0x990e1013,0x000e1013}));
        position.setGravity(Gravity.CENTER);readerPositionOverlay.addView(position,new LinearLayout.LayoutParams(-1,-2));
        readerPositionOverlay.addView(readingSeekRow,new LinearLayout.LayoutParams(-1,-2));
        root.addView(readerPositionOverlay,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        androidx.core.view.ViewCompat.requestApplyInsets(root);
        opening=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        opening.setIndeterminate(true);
        root.addView(opening,new FrameLayout.LayoutParams(-1,dp(2),Gravity.BOTTOM));
        textScale=getPreferences(Context.MODE_PRIVATE).getInt(sourceKey+":text-scale",NexusGalleryPreferences.readerTextScale(this));
        textScale=Math.max(80,Math.min(180,textScale));
        web=new ReaderWebView(this);
        web.setBackgroundColor(0xff0e1013);
        web.getSettings().setJavaScriptEnabled(false);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.getSettings().setDomStorageEnabled(false);
        web.getSettings().setUseWideViewPort(true);
        web.getSettings().setLoadWithOverviewMode(false);
        web.getSettings().setTextZoom(textScale);
        web.getSettings().setSupportZoom(true);
        web.getSettings().setBuiltInZoomControls(true);
        web.getSettings().setDisplayZoomControls(false);
        web.setOnScrollChangeListener((v,x,y,oldX,oldY)->{
            if(current==requestedPage&&htmlGeneration==renderGeneration&&!renderFailed&&restoreGeneration<0)
                scheduleReadingPosition();
        });
        web.setWebViewClient(new WebViewClient(){
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
                Uri uri=request.getUrl();
                if(readerClosed||!"https".equals(uri.getScheme())||!ASSET_HOST.equals(uri.getHost()))
                    return denied();
                try{
                    WordFlow opened=wordFlow.get();
                    if(opened!=null&&mode==3){
                        verifyOriginalRevision();verifyPageScope();
                        if(request.isForMainFrame()&&opened instanceof PagedDocxPreview paged&&
                            htmlGeneration==renderGeneration&&htmlIndex==requestedPage&&uri.toString().equals(expectedHtmlUrl)){
                            final int generation=htmlGeneration,index=htmlIndex,focus=wordFocus;
                            final String url=uri.toString();
                            java.util.function.BooleanSupplier current=()->!readerClosed&&wordFlow.get()==opened&&
                                generation==renderGeneration&&index==requestedPage&&url.equals(expectedHtmlUrl);
                            WebResourceResponse page=paged.pageResponse(uri.getEncodedPath(),index*WORD_PAGE,WORD_PAGE,focus,generation,current);
                            return checkedAsset(page,current);
                        }
                        WebResourceResponse image=opened.response(uri.getEncodedPath());
                        return checkedAsset(image,()->wordFlow.get()==opened);
                    }
                    NexusOfficeTextStream illustrated=officeTextFlow.get();
                    if(mode==4&&illustrated!=null&&illustrated.illustratedFictionBook()&&!request.isForMainFrame()){
                        String path=uri.getEncodedPath();String[] parts=path==null?new String[0]:path.split("/",-1);
                        if(parts.length!=4||!"fb2".equals(parts[1])||!parts[2].matches("[0-9]+")||!parts[3].matches("[0-9]+"))return denied();
                        int generation=Integer.parseInt(parts[2]),index=requestedPage;
                        if(generation!=renderGeneration||htmlGeneration!=generation||htmlIndex!=index)return denied();
                        java.util.function.BooleanSupplier current=()->!readerClosed&&officeTextFlow.get()==illustrated&&
                            generation==renderGeneration&&index==requestedPage&&htmlGeneration==generation&&htmlIndex==index;
                        verifyOriginalRevision();verifyPageScope();
                        return checkedAsset(illustrated.fictionBookImage(index,Long.parseLong(parts[3])),current);
                    }
                    BookArchive currentBook=book;
                    if(currentBook==null)return denied();
                    verifyOriginalRevision();verifyPageScope();
                    NexusLargeEpubReader projection=largeEpub.get();
                    if(request.isForMainFrame()&&projection!=null&&projection.generation==renderGeneration&&projection.url.equals(uri.toString()))
                        return checkedAsset(projection.response(),()->book==currentBook&&largeEpub.get()==projection);
                    WebResourceResponse asset=currentBook.response(uri.getEncodedPath());
                    return checkedAsset(asset,()->book==currentBook);
                }catch(Exception e){return denied();}
            }
            private WebResourceResponse checkedAsset(WebResourceResponse asset,
                    java.util.function.BooleanSupplier current)throws IOException{
                if(asset==null)return denied();
                boolean delivered=false;
                try{
                    verifyOriginalRevision();verifyPageScope();
                    if(!current.getAsBoolean())return denied();
                    delivered=true;
                    return asset;
                }finally{
                    if(!delivered&&asset.getData()!=null)try{asset.getData().close();}catch(IOException ignored){}
                }
            }
            @Override public void onPageFinished(WebView w,String url){
                final int generation=htmlGeneration,index=htmlIndex;
                if(readerClosed||rasterContinuous()||generation!=renderGeneration||
                    index!=requestedPage||expectedHtmlUrl==null||!expectedHtmlUrl.equals(url))return;
                w.postVisualStateCallback(generation,new WebView.VisualStateCallback(){
                    @Override public void onComplete(long id){
                        if(readerClosed||isDestroyed()||renderFailed||generation!=renderGeneration||
                            requestedPage!=index||rasterContinuous())return;
                        try{verifyPageScope();}catch(IOException unavailable){
                            renderError(index,generation,"Source disconnected");return;
                        }
                        if(mode==7){
                            var saved=getPreferences(Context.MODE_PRIVATE);
                            w.scrollTo(saved.getInt(sourceKey+":sheet-x:"+index,0),saved.getInt(sourceKey+":sheet-y:"+index,0));
                            restoreFraction=-1;restoreChapter=-1;restoreGeneration=-1;
                        }else if(restoreChapter==index&&restoreGeneration==generation&&restoreFraction>=0){
                            web.restore(proseHorizontal(),restoreFraction);
                            restoreFraction=-1;restoreChapter=-1;restoreGeneration=-1;
                        }else w.scrollTo(0,0);
                        markDisplayed(index);
                        if(matchFocusPending&&indexedChapter==index){
                            matchFocusPending=false;
                            focusIndexedText();
                        }
                    }
                });
            }
            @Override public void onReceivedError(WebView w,WebResourceRequest request,WebResourceError error){
                if(request.isForMainFrame()&&expectedHtmlUrl!=null&&
                    expectedHtmlUrl.equals(request.getUrl().toString()))
                    renderError(htmlIndex,htmlGeneration,"Reading position could not be displayed");
            }
            @Override public boolean onRenderProcessGone(WebView stopped,RenderProcessGoneDetail detail){
                previewRendererStopped(stopped);
                // Returning false would let Android terminate the application.
                return true;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest request){
                if(readerClosed||w!=web)return true;
                Uri uri=request.getUrl();
                if(!request.isForMainFrame()||!"https".equals(uri.getScheme())||!ASSET_HOST.equals(uri.getHost()))return true;
                if(mode==7&&uri.getQueryParameter("sheet_page")!=null){
                    try{
                        int first=Integer.parseInt(uri.getQueryParameter("sheet_page"));
                        int generation=Integer.parseInt(uri.getQueryParameter("sheet_generation"));
                        if(ready&&current==requestedPage&&htmlGeneration==generation&&renderGeneration==generation&&
                            sheetTabs.stream().anyMatch(tab->tab.firstPage()==first)){
                            saveSheetViewport();
                            int target=getPreferences(Context.MODE_PRIVATE).getInt(sourceKey+":sheet-page:"+first,first);
                            if(target<0||target>=count||sheetStart(target)!=first)target=first;
                            display(target);
                        }
                    }catch(IllegalArgumentException malformed){/* Invalid page link. */}
                    return true;
                }
                if(mode==5&&(uri.getQueryParameter("archive_folder")!=null||uri.getQueryParameter("archive_after")!=null||uri.getQueryParameter("archive_back")!=null)){
                    try{
                        int generation=Integer.parseInt(uri.getQueryParameter(ARCHIVE_GENERATION));
                        if(ready&&current==requestedPage&&htmlGeneration==generation&&renderGeneration==generation&&!archiveFlat){
                            String folder=uri.getQueryParameter("archive_folder");
                            String after=uri.getQueryParameter("archive_after");
                            if(uri.getQueryParameter("archive_back")!=null)archiveBack();
                            else if(folder!=null&&archiveDirectoryRows.stream().anyMatch(row->row.folder()&&row.name().equals(folder)))
                                enterArchive(archiveFolder+folder,"");
                            else if(after!=null&&!archiveDirectoryRows.isEmpty()&&archiveDirectoryRows.get(archiveDirectoryRows.size()-1).name().equals(after))
                                enterArchive(archiveFolder,after);
                        }
                    }catch(IllegalArgumentException malformed){/* Invalid folder link */}
                    return true;
                }
                if(mode==5&&uri.getQueryParameter(ARCHIVE_MEMBER)!=null){
                    try{
                        long ordinal=Long.parseLong(uri.getQueryParameter(ARCHIVE_MEMBER));
                        int generation=Integer.parseInt(uri.getQueryParameter(ARCHIVE_GENERATION));
                        String witness=uri.getQueryParameter(ARCHIVE_WITNESS);
                        NexusZipBrowser archive=zipBrowser.get();
                        if(archive!=null&&ready&&current==requestedPage&&htmlGeneration==renderGeneration&&generation==renderGeneration&&
                            ordinal>0&&(archiveFlat?(ordinal-1L)/100L==current:archiveDirectoryRows.stream().anyMatch(row->!row.folder()&&row.ordinal()==ordinal))&&NexusArchiveMemberText.witness(witness))
                            openArchiveSelected(archive,ordinal,witness,null,generation);
                    }catch(IllegalArgumentException malformed){/* A source link cannot select a member. */}
                    return true;
                }
                if(mode==3&&wordFlow.get() instanceof PagedDocxPreview&&htmlGeneration==renderGeneration&&
                    htmlIndex==requestedPage&&uri.toString().equals(expectedHtmlUrl))return false;
                if(mode==3&&wordFocus>=0&&wordFocus/WORD_PAGE==current&&current==requestedPage&&
                    "word-review".equals(uri.getFragment())&&uri.buildUpon().fragment(null).build().toString().equals(expectedHtmlUrl))
                    return false;
                BookArchive opened=book;
                if(mode!=0||opened==null||uri.getEncodedPath()==null)return true;
                int index=opened.chapterIndexForAsset(uri.getEncodedPath());
                if(index<0)return true;
                // Same-document anchors are handled by WebView. Links to
                // other spine entries use the native, checked chapter loader.
                if(index==current&&requestedPage==current&&uri.getFragment()!=null)return false;
                display(index);
                return true;
            }
            private WebResourceResponse denied(){
                return new WebResourceResponse("text/plain","utf-8",
                    new ByteArrayInputStream(new byte[0]));
            }
        });
        // A text link remains a native WebView action. Tap empty page zones
        // to move between actual chapters; scroll hides the contextual controls.
        android.view.GestureDetector webGestures=new android.view.GestureDetector(this,
            new android.view.GestureDetector.SimpleOnGestureListener(){
                @Override public boolean onDown(android.view.MotionEvent e){return true;}
                @Override public boolean onScroll(android.view.MotionEvent a,android.view.MotionEvent b,float dx,float dy){
                    if(!renderFailed){setReaderChrome(false);observeReading("view-interaction");}return false;
                }
                @Override public boolean onSingleTapConfirmed(android.view.MotionEvent event){
                    if(readerClosed||web==null)return false;
                    WebView.HitTestResult hit=web.getHitTestResult();
                    if(hit!=null&&hit.getType()!=WebView.HitTestResult.UNKNOWN_TYPE)return false;
                    int delta=NexusReaderPagePolicy.tapDelta(event.getX(),web.getWidth());
                    if(delta==0||proseContinuous()||mode==7||mode==5&&!archiveFlat)toggleReaderChrome();else pageBy(delta);
                    return true;
                }
            });
        web.setOnTouchListener((v,event)->{
            if(readerClosed||v!=web)return false;
            int action=event.getActionMasked();
            boolean eligible=proseContinuous()&&ready&&!renderFailed&&current>=0&&current==requestedPage&&
                htmlGeneration==renderGeneration&&restoreGeneration<0&&event.getPointerCount()==1;
            if(action==android.view.MotionEvent.ACTION_DOWN){
                boundaryGesture=eligible?new NexusReaderPagePolicy.ChapterBoundaryGesture(
                    proseHorizontal(),event.getX(),event.getY()):null;
                boundaryGeneration=renderGeneration;
            }
            if(!eligible||boundaryGeneration!=renderGeneration||
                action==android.view.MotionEvent.ACTION_POINTER_DOWN||action==android.view.MotionEvent.ACTION_CANCEL){
                boundaryGesture=null;
            }else if(boundaryGesture!=null&&(action==android.view.MotionEvent.ACTION_DOWN||
                action==android.view.MotionEvent.ACTION_MOVE||action==android.view.MotionEvent.ACTION_UP)){
                var gesture=boundaryGesture;
                if(gesture.horizontal!=proseHorizontal())boundaryGesture=null;
                else{
                    // Sample the real chapter edge before WebView handles
                    // this event. Motion used to reach it stays in the chapter.
                    boolean atStart=gesture.horizontal?!web.canScrollHorizontally(-1):!web.canScrollVertically(-1);
                    boolean atEnd=gesture.horizontal?!web.canScrollHorizontally(1):!web.canScrollVertically(1);
                    gesture.observe(event.getX(),event.getY(),atStart,atEnd);
                    if(action==android.view.MotionEvent.ACTION_UP){
                        boundaryGesture=null;
                        int delta=gesture.release(event.getX(),event.getY(),dp(64));
                        int target=current+delta;
                        if(delta!=0&&target>=0&&target<count){
                            android.view.MotionEvent cancel=android.view.MotionEvent.obtain(event);
                            cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                            try{webGestures.onTouchEvent(cancel);web.onTouchEvent(cancel);}
                            finally{cancel.recycle();}
                            restoreChapter=target;restoreFraction=delta<0?1:0;
                            setReaderChrome(false);display(target);
                            return true;
                        }
                    }
                }
            }
            webGestures.onTouchEvent(event);return false;
        });
        image=new NexusReaderImageView(this,delta->{pageBy(delta);return kotlin.Unit.INSTANCE;});
        image.setBackgroundColor(0xff0e1013);
        image.setOnClickListener(v->toggleReaderChrome());
        detailRetry=button("Sharper detail unavailable · Retry",image::retryPageDetail);
        detailRetry.setVisibility(View.GONE);
        root.addView(detailRetry,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL));
        view.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        view.addView(image,new LinearLayout.LayoutParams(-1,0,1));
        image.setVisibility(View.GONE);
        startInitialization();
    }

    private static void disposePreview(WebView preview){
        if(preview.getParent() instanceof ViewGroup parent)parent.removeView(preview);
        try{preview.destroy();}
        catch(java.util.concurrent.CancellationException cancelled){throw cancelled;}
        catch(RuntimeException stopped){
            android.util.Log.w("NexusReader","Preview disposal unavailable: "+stopped.getClass().getSimpleName());
        }
    }

    /** A dead document renderer is not permission to advance reading progress
     * or choose a different file. Retry reopens through the original revision
     * checks, and only after the owner chooses it. */
    private void previewRendererStopped(WebView stopped){
        if(stopped!=web)return;
        readerClosed=true;ready=false;renderFailed=true;renderGeneration++;web=null;
        if(image!=null)image.clearPageDetail();
        if(contentsDialog!=null){contentsDialog.dismiss();contentsDialog=null;}
        if(findDialog!=null){findDialog.dismiss();findDialog=null;}
        if(initializationTask!=null)initializationTask.cancel(true);
        if(renderTask!=null)renderTask.cancel(true);
        if(prefetchTask!=null)prefetchTask.cancel(true);
        if(pendingProgress!=null){progressHandler.removeCallbacks(pendingProgress);pendingProgress=null;}
        disposePreview(stopped);
        closeWord();
        if(isFinishing()||isDestroyed())return;
        if(textOpening!=null){textOpening.close();textOpening=null;}
        if(pdfPasswordDialog!=null)pdfPasswordDialog.dismiss();
        closeReaderMetadata();
        setReaderChrome(false);
        ScrollView recovery=new ScrollView(this);
        recovery.setFillViewport(true);
        recovery.setBackgroundColor(NexusViewRoles.CANVAS);
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);content.setGravity(Gravity.CENTER_VERTICAL);
        content.setPadding(dp(24),dp(24),dp(24),dp(24));
        content.addView(text("Document preview stopped",22));
        TextView guidance=text("You can reopen this original or return to your files.",15);
        guidance.setTextColor(NexusViewRoles.MUTED);guidance.setPadding(0,dp(10),0,dp(20));
        content.addView(guidance);
        TextView retry=button("Reopen this original",this::recreate);
        TextView close=button("Back to files",this::finish);
        NexusViewRoles.action(retry);NexusViewRoles.action(close);
        content.addView(retry,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout.LayoutParams below=new LinearLayout.LayoutParams(-1,-2);below.topMargin=dp(8);
        content.addView(close,below);
        recovery.addView(content,new ScrollView.LayoutParams(-1,-2));
        NexusViewRoles.install(this,recovery);
    }

    /** Single-page taps follow the horizontal paging axis. Continuous
     * readers follow their actual layout. Prose with natural scrolling or
     * a zoomed image keeps its own gestures, not a metadata interception. */
    private boolean metadataHorizontalBrowsing(){
        if(rasterContinuous())return layoutMode==2;
        if(proseContinuous())return proseHorizontal();
        return true;
    }
    private boolean inside(View target,float x,float y,int edge){
        if(target==null||target.getVisibility()!=View.VISIBLE||!target.isShown())return false;
        int[] location=new int[2];target.getLocationOnScreen(location);
        return x>=location[0]+edge&&x<location[0]+target.getWidth()-edge&&
            y>=location[1]+edge&&y<location[1]+target.getHeight()-edge;
    }
    private boolean metadataMayIntercept(boolean horizontal){
        if(!ready||renderFailed||readerClosed||metadataPane!=null||mode==7||mode==5)return false;
        if(image!=null&&image.isShown()&&image.isZoomed())return false;
        if(web!=null&&web.isShown()){
            // A cross-axis scroll that has actual native content to reveal
            // belongs to the WebView, including zoomed and fixed chapters.
            if(horizontal&&(web.canScrollVertically(-1)||web.canScrollVertically(1)))return false;
            if(!horizontal&&(web.canScrollHorizontally(-1)||web.canScrollHorizontally(1)))return false;
        }
        return true;
    }
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event){
        int action=event.getActionMasked();
        if(metadataConsumed){
            if(action==android.view.MotionEvent.ACTION_UP||action==android.view.MotionEvent.ACTION_CANCEL)
                metadataConsumed=false;
            return true;
        }
        if(action==android.view.MotionEvent.ACTION_DOWN){
            metadataHorizontal=metadataHorizontalBrowsing();
            metadataX=event.getRawX();metadataY=event.getRawY();
            metadataPointer=event.getPointerId(0);
            metadataCandidate=metadataMayIntercept(metadataHorizontal)&&inside(view,metadataX,metadataY,dp(24))&&
                !inside(readerChrome,metadataX,metadataY,0);
        }else if(action==android.view.MotionEvent.ACTION_POINTER_DOWN||action==android.view.MotionEvent.ACTION_CANCEL){
            metadataCandidate=false;
        }else if(action==android.view.MotionEvent.ACTION_MOVE&&metadataCandidate){
            if(event.getPointerCount()!=1||event.getPointerId(0)!=metadataPointer||
                !metadataMayIntercept(metadataHorizontal))metadataCandidate=false;
            else{
                int decision=NexusReaderPagePolicy.metadataGesture(metadataHorizontal,
                    event.getRawX()-metadataX,event.getRawY()-metadataY,dp(24),dp(64));
                if(decision<0)metadataCandidate=false;
                else if(decision>0){
                    android.view.MotionEvent cancel=android.view.MotionEvent.obtain(event);
                    cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                    try{super.dispatchTouchEvent(cancel);}finally{cancel.recycle();}
                    metadataCandidate=false;metadataConsumed=true;
                    showReaderMetadata();return true;
                }
            }
        }else if(action==android.view.MotionEvent.ACTION_UP){
            metadataCandidate=false;
            if(ready&&!renderFailed&&metadataPane==null&&inside(view,event.getRawX(),event.getRawY(),0)&&
                !inside(readerChrome,event.getRawX(),event.getRawY(),0)&&
                (Math.abs(event.getRawX()-metadataX)>dp(16)||Math.abs(event.getRawY()-metadataY)>dp(16)))
                observeReading("view-interaction");
        }
        return super.dispatchTouchEvent(event);
    }
    /** The reader's original selection, not a new snapshot when Rate is tapped.
     * Invoked only by the off-main rating worker. A separately opened output
     * is not the book held by this reader. */
    NexusDeviceRevision openedRatingRevision(Uri selected)throws IOException{
        if(!selected.equals(source))return null;
        if(!ready||readerClosed)throw new IOException("Open the current document before rating.");
        return deviceRevision;
    }
    private void showReaderMetadata(){
        if(readerClosed||metadataPane!=null||readerRoot==null||source==null||NexusArchiveMemberProvider.owns(this,source)||archiveMemberRequested)return;
        setReaderChrome(false);
        boolean horizontal=metadataHorizontalBrowsing();
        String mime=getIntent().getType();
        if(mime==null)mime="application/octet-stream";
        View pane=NexusReaderMetadata.create(this,source,mime,heading.getText().toString(),
            horizontal,this::closeReaderMetadata);
        // Keep the actual reading viewport and its page/zoom unchanged.
        // This temporary panel is inside the existing safe-inset root.
        int width=horizontal?-1:Math.max(dp(120),Math.min(dp(360),view.getWidth()/2));
        int height=horizontal?Math.max(dp(112),Math.min(dp(420),view.getHeight()/2)):-1;
        FrameLayout.LayoutParams placement=new FrameLayout.LayoutParams(width,height,
            horizontal?Gravity.BOTTOM:Gravity.END);
        metadataPane=pane;readerRoot.addView(pane,placement);metadataBack.setEnabled(true);
    }
    private void closeReaderMetadata(){
        if(metadataPane!=null&&readerRoot!=null)readerRoot.removeView(metadataPane);
        metadataPane=null;metadataBack.setEnabled(false);
    }

    private boolean rasterMode(){return mode==1||mode==2||mode==6;}
    private boolean supportsContinuous(){return rasterMode()||proseMode();}
    private boolean landscape(){return getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;}
    private void setReaderChrome(boolean visible){
        if(readerChrome==null)return;
        if(!visible&&activeReaderMenu!=null){activeReaderMenu.dismiss();activeReaderMenu=null;}
        readerChrome.setVisibility(visible?View.VISIBLE:View.GONE);
        if(readerPositionOverlay!=null)readerPositionOverlay.setVisibility(visible?View.VISIBLE:View.GONE);
    }
    private void toggleReaderChrome(){
        setReaderChrome(readerChrome.getVisibility()!=View.VISIBLE);
    }
    private void observeReading(String action){
        // A search result, correction/research view and ordinary restoration
        // are never treated as voluntary reading appreciation.
        if(NexusFileOpen.reviewInspection(this)||!ready||readerClosed||progressPaused||metadataPane!=null||source==null||archiveMemberRequested||NexusArchiveMemberProvider.owns(this,source)||
            getIntent().hasExtra("nexus_private_text_query")||getIntent().hasExtra("review_text_start")||
            getIntent().hasExtra("review_word_block"))return;
        String mime=NexusFileOpen.resolveMime(getIntent().getType(),getIntent().getStringExtra("title"));
        String surface=NexusFileOpen.gamePackage(mime,getIntent().getStringExtra("title"))?"game-package":
            mode==5?"archive":mode==0||mode==2||mode==6?"book":"document";
        // A genuine page/scroll gesture establishes this reader encounter;
        // restoring a saved offset or simply opening it never does.
        if(!usageChosen){usageChosen=true;NexusUsageEvidence.observe(getApplicationContext(),source,readerBookmarkSha(),surface,"choose",usageSession,-1L,-1L,false);}
        NexusUsageEvidence.observe(getApplicationContext(),source,readerBookmarkSha(),surface,action,usageSession,
            Math.max(0,current),Math.max(0,count),false);
    }
    private void pageBy(int delta){
        if(!ready||current<0||layoutMode!=0||mode==5&&!archiveFlat)return;
        int target=(requestedPage>=0?requestedPage:current)+delta;
        if(target>=0&&target<count){observeReading("advance");setReaderChrome(false);display(target);}
    }
    @Override public void onSaveInstanceState(Bundle state){
        saveSheetViewport();
        super.onSaveInstanceState(state);
        state.putString("archive-folder",archiveFolder);state.putString("archive-after",archiveAfter);
        state.putBoolean("archive-flat",archiveFlat);state.putStringArrayList("archive-history",new java.util.ArrayList<>(archiveHistory));
        state.putString("nexus-owner-usage-session",usageSession);
        state.putBoolean("nexus-owner-usage-chosen",usageChosen);
        state.putInt("displayed-page",current);
        state.putInt("reader-layout",layoutMode);
        state.putInt("reader-mode",mode);
        if(indexedGridMatch!=null&&current==indexedChapter&&getIntent().hasExtra("nexus_private_text_query"))
            state.putBoolean("grid-selected-match",true);
        if(archiveMemberRequested&&archiveMemberSha!=null)state.putString("archive-member-sha",archiveMemberSha);
        String revision=readerRevision();
        if(revision!=null){
            state.putString("reader-revision",revision);
            if(registeredSelection!=null)state.putString("reader-selection",registeredSelection);
            if(continuous!=null){
                NexusContinuousReader.Anchor anchor=continuous.readingAnchor();
                if(anchor!=null){
                    state.putInt("raster-anchor",anchor.getIndex());
                    state.putInt("raster-offset",anchor.getOffset());
                    state.putDouble("raster-fraction",anchor.getFraction());
                }
            }else if(web!=null&&web.getVisibility()==View.VISIBLE&&current==requestedPage&&
                htmlGeneration==renderGeneration&&!renderFailed&&restoreGeneration<0)
                state.putDouble("text-fraction",fraction());
        }
    }
    private void startInitialization(){startInitialization(null);}
    private void startInitialization(String password){
        if(initializing||ready||readerClosed)return;
        if(textOpening!=null){textOpening.close();textOpening=null;}
        initializing=true;renderFailed=false;mode=originalMode;
        position.setText("Opening original");opening.setVisibility(View.VISIBLE);setReaderChrome(true);
        initializationTask=work.submit(()->initialize(password));
    }
    private void requestPdfPassword(boolean retry){
        if(readerClosed||isDestroyed()||isFinishing()||initializing||ready)return;
        if(pdfPasswordDialog!=null&&pdfPasswordDialog.isShowing())return;
        EditText input=new EditText(this);
        input.setSingleLine(true);input.setHint("PDF password");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this)
            .setTitle("Open protected PDF")
            .setMessage(retry?"Password not accepted, or this security handler is unsupported.":"Enter the password for this selected document.")
            .setView(input).setNegativeButton("Cancel",null)
            .setPositiveButton("Open",(d,which)->{
                String password=input.getText().toString();
                input.getText().clear();
                startInitialization(password);
            }).create();
        pdfPasswordDialog=dialog;
        dialog.setOnDismissListener(d->{
            input.getText().clear();
            if(pdfPasswordDialog==dialog)pdfPasswordDialog=null;
        });
        if(dialog.getWindow()!=null)dialog.getWindow().setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE,
            android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private android.app.AlertDialog contentsDialog;
    private android.app.AlertDialog findDialog;
    private void findArchiveMember(){
        final NexusOfficeTextStream projection=officeTextFlow.get();
        if(!ready||readerClosed||!archiveMemberRequested||projection==null||findDialog!=null&&findDialog.isShowing())return;
        if(prefetchTask!=null)prefetchTask.cancel(true);
        findDialog=NexusArchiveMemberFind.show(this,projection,prefetch,
            ()->ready&&!readerClosed&&officeTextFlow.get()==projection&&!revisionGate.replaced(),
            ()->{verifyOriginalRevision();verifyPageScope();if(officeTextFlow.get()!=projection)throw new IOException("Member changed");},
            hit->{
                if(readerClosed||!ready||isDestroyed()||officeTextFlow.get()!=projection)return;
                indexedGridMatch=null;indexedChapter=hit.page();indexedMatch=hit.anchor();
                restoreChapter=-1;restoreFraction=-1;wordFocus=-1;matchFocusPending=!hit.anchor().matched().isBlank();
                display(hit.page());
            });
    }
    /** The renderer links only the exact exposed archive roster row. A
     * fresh checked parent/member identity is passed to another native
     * Reader instance; no temporary member is registered or exported. */
    private String archiveParentIdentity()throws IOException{
        String revision=readerRevision();
        if(revision==null||source==null)throw new IOException("An exact archive revision is required");
        String uri=source.toString(),location=registeredSelection==null?"":registeredSelection;
        return NexusOriginalStore.sourceKey("nexus-archive-parent/1:"+uri.length()+":"+uri+":"+revision.length()+":"+revision+
            ":"+location.length()+":"+location);
    }
    /** A directory or filename-search hit opens only the exact selected member. */
    private void openArchiveSelected(NexusZipBrowser archive,long ordinal,String expected,
            com.openlocal.office.core.SeekableZip.PathHit hit,int generation){
        if(readerClosed||!ready||mode!=5||zipBrowser.get()!=archive)return;
        final int ticket=++archiveOpenTicket;final Uri parent=source;
        prefetch.submit(()->{
            Uri staged=null;
            try{
                verifyOriginalRevision();verifyPageScope();
                java.util.zip.ZipEntry entry=archive.entry(ordinal);
                if(hit!=null&&(!hit.path().equals(entry.getName())||hit.bytes()!=entry.getSize()||hit.ordinal()!=ordinal))
                    throw new IOException("Selected archive member changed");
                var textMember=NexusArchiveMemberText.selection(ordinal,entry);
                String memberName=entry.getName().substring(entry.getName().lastIndexOf('/')+1);
                String memberMime=NexusFileOpen.resolveMime(null,memberName);
                if(NexusOfflineHtmlActivity.supports(memberMime,memberName)){
                    String witness=NexusArchiveMemberProvider.witness(ordinal,entry);
                    if(witness==null||expected!=null&&!expected.equals(witness)&&
                        (textMember==null||!expected.equals(textMember.witness())))throw new IOException("Selected HTML member changed");
                    verifyOriginalRevision();verifyPageScope();
                    Intent target=NexusOfflineHtmlActivity.archiveIntent(this,parent,getIntent().getType(),
                        getIntent().getStringExtra("title"),ordinal,entry.getName(),witness);
                    target.putExtra(NexusFileOpen.REVIEW_INSPECTION,NexusFileOpen.reviewInspection(this))
                        .putExtra("reader_selected_identity",readerRevision());
                    runOnUiThread(()->{if(!readerClosed&&!isDestroyed()&&ready&&ticket==archiveOpenTicket&&generation==renderGeneration&&zipBrowser.get()==archive&&parent.equals(source))startActivity(target);});
                    return;
                }
                if(NexusStructuredFileActivity.supports(memberMime,memberName)){
                    String witness=NexusArchiveMemberProvider.witness(ordinal,entry);
                    if(witness==null||expected!=null&&!expected.equals(witness)&&
                        (textMember==null||!expected.equals(textMember.witness())))throw new IOException("Selected structured member changed");
                    staged=NexusArchiveMemberProvider.stage(this,archive,ordinal,entry,memberMime);
                    verifyOriginalRevision();verifyPageScope();final Uri opened=staged;
                    runOnUiThread(()->{boolean transferred=false;try{
                        if(!readerClosed&&!isDestroyed()&&ready&&ticket==archiveOpenTicket&&generation==renderGeneration&&zipBrowser.get()==archive&&parent.equals(source))
                            transferred=NexusFileOpen.openArchiveMember(this,opened,memberMime,memberName);
                    }finally{if(!transferred)NexusArchiveMemberProvider.release(this,opened);}});
                    staged=null;return;
                }
                if(textMember!=null&&(expected==null||expected.equals(textMember.witness()))){
                    runOnUiThread(()->{
                        if(!readerClosed&&!isDestroyed()&&ticket==archiveOpenTicket&&generation==renderGeneration)
                            openArchiveText(archive,ordinal,expected,hit,generation);
                    });
                    return;
                }
                if(expected!=null&&!expected.equals(NexusArchiveMemberProvider.witness(ordinal,entry)))
                    throw new IOException("Selected archive member changed");
                String name=entry.getName().substring(entry.getName().lastIndexOf('/')+1);
                String mime=NexusFileOpen.resolveMime(null,name);
                if(NexusFileOpen.archiveMemberHandler(mime,name)==null){
                    runOnUiThread(()->{
                        if(!readerClosed&&ticket==archiveOpenTicket&&generation==renderGeneration)
                            Toast.makeText(this,"No native read-only viewer for this member ("+mime+"). Extract selected member to TeraBox if needed.",Toast.LENGTH_LONG).show();
                    });return;
                }
                staged=NexusArchiveMemberProvider.stage(this,archive,ordinal,entry,mime);
                verifyOriginalRevision();verifyPageScope();final Uri opened=staged;
                runOnUiThread(()->{
                    boolean transferred=false;
                    try{
                        if(!readerClosed&&!isDestroyed()&&ready&&mode==5&&renderGeneration==generation&&archiveOpenTicket==ticket&&
                            zipBrowser.get()==archive&&parent.equals(source))
                            transferred=NexusFileOpen.openArchiveMember(this,opened,mime,name);
                    }finally{if(!transferred)NexusArchiveMemberProvider.release(this,opened);}
                });
                staged=null;
            }catch(Exception unavailable){
                if(staged!=null)NexusArchiveMemberProvider.release(this,staged);
                final String message=unavailable.getMessage()!=null&&unavailable.getMessage().contains("temporary phone space")?
                    "Not enough private temporary space. Close other work and retry.":"Unable to verify or open the selected archive member. Reopen the original and retry.";
                runOnUiThread(()->{if(!readerClosed&&!isDestroyed()&&generation==renderGeneration&&ticket==archiveOpenTicket)
                    Toast.makeText(this,message,Toast.LENGTH_LONG).show();});
            }
        });
    }
    private void openArchiveText(NexusZipBrowser archive,long ordinal,String expected,
            com.openlocal.office.core.SeekableZip.PathHit pathHit,int generation){
        openArchiveText(archive,ordinal,expected,pathHit,null,null,generation);
    }
    private void openArchiveText(NexusZipBrowser archive,long ordinal,String expected,
            com.openlocal.office.core.SeekableZip.PathHit pathHit,NexusZipTextCatalogue.Hit contentHit,String query,int generation){
        if(readerClosed||!ready||mode!=5||zipBrowser.get()!=archive)return;
        final Uri parent=source;final int ticket=++archiveOpenTicket;
        final String mime=getIntent().getType(),title=getIntent().getStringExtra("title"),revision=readerRevision();
        if(revision==null){
            Toast.makeText(this,"Reopen the exact archive from Library or its retained document permission.",Toast.LENGTH_LONG).show();return;
        }
        prefetch.submit(()->{
            try{
                verifyOriginalRevision();verifyPageScope();
                String authority=archiveParentIdentity();
                NexusArchiveMemberText.Selection selected=archive.textMember(ordinal);
                if(selected==null||expected!=null&&!expected.equals(selected.witness())||pathHit!=null&&
                    (!pathHit.path().equals(selected.path())||pathHit.bytes()!=selected.bytes()||pathHit.ordinal()!=selected.ordinal()))
                    throw new IOException("Selected archive member changed");
                if(contentHit!=null&&(!NexusArchiveMemberText.canFind(query)||!NexusArchiveMemberText.witness(contentHit.memberSha())||
                    !selected.witness().equals(contentHit.memberWitness())||!selected.path().equals(contentHit.path())||
                    selected.bytes()!=contentHit.bytes()||selected.ordinal()!=contentHit.position().ordinal()||
                    contentHit.position().page()!=contentHit.match().page()))
                    throw new IOException("Indexed archive member selection changed");
                verifyOriginalRevision();verifyPageScope();
                runOnUiThread(()->{
                    if(readerClosed||isDestroyed()||!ready||mode!=5||renderGeneration!=generation||archiveOpenTicket!=ticket||
                        zipBrowser.get()!=archive||!parent.equals(source))return;
                    Intent reader=new Intent(this,NexusReaderActivity.class).setDataAndType(parent,mime)
                        .putExtra("title",title).putExtra("reader_selected_identity",revision)
                        .putExtra(ARCHIVE_MEMBER,selected.ordinal()).putExtra(ARCHIVE_WITNESS,selected.witness())
                        .putExtra(ARCHIVE_PARENT,authority).putExtra(NexusFileOpen.REVIEW_INSPECTION,NexusFileOpen.reviewInspection(this)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    if(contentHit!=null)reader.putExtra(ARCHIVE_MATCH_PAGE,contentHit.position().page())
                        .putExtra(ARCHIVE_MATCH_QUERY,query).putExtra(ARCHIVE_MATCH_SHA,contentHit.memberSha())
                        .putExtra(ARCHIVE_MATCH_WITNESS,NexusArchiveMemberText.hitWitness(contentHit.match()));
                    startActivity(reader);
                });
            }catch(Exception unavailable){runOnUiThread(()->{
                if(!readerClosed&&!isDestroyed()&&renderGeneration==generation&&archiveOpenTicket==ticket)
                    Toast.makeText(this,"The selected archive member is unavailable. Reopen the original and retry.",Toast.LENGTH_LONG).show();
            });}
        });
    }
    private void findInBook(){
        if(!ready||readerClosed||canonicalSha==null||count<1||findDialog!=null&&findDialog.isShowing())return;
        final Uri opened=source;
        final int total=count;
        final String profile=NexusDocumentTextIndex.profile(getIntent().getType(),getIntent().getStringExtra("title"));
        final boolean grid=mode==7&&NexusSpreadsheetTextIndex.grid(profile);
        final boolean odsGrid=mode==7&&NexusSpreadsheet.ods(getIntent().getType(),getIntent().getStringExtra("title"));
        if(prefetchTask!=null)prefetchTask.cancel(true);
        findDialog=new NexusReaderFind(this,opened,canonicalSha,registeredSelection,total,grid||odsGrid,prefetch,(item,hit,anchor,query)->{
            if(readerClosed||!ready||isDestroyed()||!opened.equals(source)||total!=count||hit.chapter<0)return;
            if(odsGrid){
                // Existing ODS text offsets address its established native
                // text projection, not its dynamic grid. Open that exact
                // indexed result rather than jumping to an unrelated cell.
                NexusFileOpen.openIndexedMatch(this,item,hit,query);return;
            }
            if(grid){
                final NexusSpreadsheetReading active=spreadsheet.get();
                final int generation=renderGeneration;
                if(!(active instanceof NexusSpreadsheetStream exact))return;
                prefetch.submit(()->{
                    try{
                        verifyOriginalRevision();verifyPageScope();
                        NexusRegistry.Item selected=registeredOriginal(this,source,canonicalSha);
                        if(!item.registeredSelectionKey().equals(selected.registeredSelectionKey()))throw new IOException("Spreadsheet selection changed");
                        NexusSpreadsheetTextIndex.Match coordinate=new NexusBookIndex(this).gridMatch(selected,hit.chapter,anchor.crossesSection());
                        int page=exact.pageFor(coordinate);
                        verifyOriginalRevision();verifyPageScope();
                        runOnUiThread(()->{
                            if(readerClosed||isDestroyed()||!ready||renderGeneration!=generation||spreadsheet.get()!=active||
                                !opened.equals(source)||mode!=7)return;
                            indexedGridMatch=coordinate;indexedChapter=page;indexedMatch=anchor;
                            restoreChapter=-1;restoreFraction=-1;wordFocus=-1;matchFocusPending=false;
                            display(page);
                        });
                    }catch(Exception failure){runOnUiThread(()->{
                        if(!readerClosed&&!isDestroyed()&&renderGeneration==generation)
                            Toast.makeText(this,"The indexed spreadsheet cell no longer matches this original. Search again.",Toast.LENGTH_LONG).show();
                    });}
                });
                return;
            }
            int chapter=hit.chapter;
            if(chapter>=count||anchor.crossesSection()&&(mode!=4||chapter+1>=count))return;
            indexedGridMatch=null;indexedChapter=chapter;indexedMatch=anchor;
            restoreChapter=-1;restoreFraction=-1;wordFocus=-1;
            matchFocusPending=!rasterMode()&&!anchor.matched().isBlank();
            display(chapter);
            if(rasterMode()||!matchFocusPending)showIndexedMatch();
        }).show();
    }
    private void showContents(){
        if(!ready||count<=0){showReaderMenu();return;}
        if(mode!=0||book==null){showJump();return;}
        if(contentsDialog!=null&&contentsDialog.isShowing())return;
        BookArchive opened=book;
        contentsDialog=NexusReaderContents.show(this,opened,current,prefetch,target->{
            if(!readerClosed&&book==opened)seekTo(target);
        });
    }
    private void syncReadingSeek(){
        if(readingSeekRow==null)return;
        readingSeekRow.setVisibility(ready&&current>=0&&count>1&&mode!=0&&mode!=2&&mode!=6&&(mode!=5||archiveFlat)?View.VISIBLE:View.GONE);
        if(seekDragging||current<0||count<=0)return;
        readingSeek.setMax(count-1);
        readingSeek.setProgress(current);
        readingSeek.setContentDescription((mode==0?"Position ":"Page ")+(current+1)+" of "+count);
        seekPage.setText("Go to");
        seekPage.setContentDescription(mode==0?"Enter position":"Enter page number");
    }
    private void seekTo(int index){
        if(!ready||readerClosed||index<0||index>=count)return;
        syncReadingSeek();
        if(index!=requestedPage||renderFailed||rasterContinuous()){observeReading("seek");display(index);}
    }
    private void showJump(){
        if(!ready||count<=0)return;
        EditText field=new EditText(this);field.setSingleLine(true);
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        field.setText(Integer.toString(Math.max(0,current)+1));
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this)
            .setTitle((mode==0?"Position":"Page")+" 1 – "+count).setView(field)
            .setNegativeButton("Close",null).setPositiveButton("Go",null).create();
        dialog.setOnShowListener(v->dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(button->{
            try{
                int page=NexusReaderPagePolicy.pageIndex(Integer.parseInt(field.getText().toString().trim()),count);
                if(page<0){field.setError("Enter a number from 1 to "+count);return;}
                dialog.dismiss();seekTo(page);
            }catch(NumberFormatException e){field.setError("Enter a valid number");}
        }));
        dialog.show();
    }
    private boolean documentUnderstandingAvailable(){
        return ready&&!readerClosed&&count>0&&readerRevision()!=null&&mode!=5;
    }
    private void understandDocument(boolean ask){
        if(!documentUnderstandingAvailable())return;
        final int openedMode=mode,total=count;final Uri openedSource=source;
        final String revision=readerRevision();final String label=heading.getText().toString();
        NexusDocumentComprehension.SectionProvider provider=new NexusDocumentComprehension.SectionProvider(){
            private int rasterSection=-1;private NexusPdfSession.TextEvidence rasterEvidence;
            private void ensure()throws IOException{
                if(readerClosed||!ready||openedMode!=mode||total!=count||!openedSource.equals(source)||!revision.equals(readerRevision()))
                    throw new IOException("Opened document changed; reopen and retry.");
                verifyOriginalRevision();verifyPageScope();
            }
            public void verify()throws Exception{ensure();}
            public int count()throws Exception{ensure();return total;}
            public String title(int section)throws Exception{
                ensure();BookArchive epub=book;
                if(openedMode==0&&epub!=null)return epub.chapterDisplayTitle(section);
                if(openedMode==7){int start=sheetStart(section);for(var tab:sheetTabs)if(tab.firstPage()==start)return tab.name()+" · section "+(section+1);}
                return (openedMode==4?"Section ":"Page ")+(section+1);
            }
            private NexusPdfSession.TextEvidence raster(int section)throws Exception{
                ensure();if(section==rasterSection&&rasterEvidence!=null)return rasterEvidence;
                NexusPdfSession.TextEvidence evidence;
                if(openedMode==1){NexusPdfSession pdf=pdfSession.get();if(pdf==null)throw new IOException("PDF original unavailable");evidence=pdf.readText(NexusReaderActivity.this,section);}
                else{
                    NexusRarBook rare=rar;if(openedMode==6&&rare==null)throw new IOException("RAR original unavailable");
                    byte[] rareBytes=openedMode==6?rare.page(section):null;
                    try(InputStream input=openRasterMember(section,rareBytes)){
                        String language=null;if(canonicalSha!=null)language=new NexusTranslationQueue(NexusReaderActivity.this).ownerOcrLanguage(canonicalSha);
                        var actual=NexusBookOcr.recognize(NexusReaderActivity.this,input,language);
                        evidence=new NexusPdfSession.TextEvidence(actual.getText(),actual.getText().isBlank()?"ocr_no_text":actual.getLinesRecognized()<actual.getBoxesDetected()?"ocr_partial_regions":"ocr_unvalidated");
                    }
                }
                ensure();rasterSection=section;rasterEvidence=evidence;return evidence;
            }
            public String coverage(int section)throws Exception{return openedMode==1||openedMode==2||openedMode==6?raster(section).coverage():"native_text";}
            public void read(int section,java.util.function.Consumer<String> sink)throws Exception{
                ensure();if(section<0||section>=total)throw new IOException("Document section outside the opened source");
                if(openedMode==0){
                    BookArchive epub=book;if(epub==null)throw new IOException("EPUB original unavailable");
                    try(InputStream input=epub.chapterStream(section);Reader text=NexusHtmlTextStream.reader(input)){
                        NexusHtmlTextStream.project(text,sink::accept);
                    }
                }else if(openedMode==3){
                    WordFlow flow=wordFlow.get();JSONArray chunks=new JSONArray(flow==null?
                        RichDocxPreview.window(document,section*WORD_PAGE,WORD_PAGE):flow.window(section*WORD_PAGE,WORD_PAGE));
                    if(chunks.length()!=Math.min(WORD_PAGE,wordBlocks-section*WORD_PAGE))throw new IOException("Word page is incomplete");
                    for(int i=0;i<chunks.length();i++){
                        JSONArray block=chunks.getJSONArray(i);
                        if(block.getInt(0)!=section*WORD_PAGE+i)throw new IOException("Word block order changed");
                        NexusHtmlTextStream.project(new StringReader(block.getString(1)),sink::accept);sink.accept("\n");
                    }
                }else if(openedMode==7){
                    NexusSpreadsheetReading grid=spreadsheet.get();if(grid==null)throw new IOException("Spreadsheet is closed");
                    NexusHtmlTextStream.project(new StringReader(grid.html(section)),sink::accept);
                }else if(openedMode==1||openedMode==2||openedMode==6){
                    sink.accept(raster(section).text());
                }else if(openedMode==4){
                    NexusOfficeTextStream office=officeTextFlow.get();String page;
                    if(office!=null)page=office.page(section);
                    else if(indexedDocument){var original=registeredOriginal(NexusReaderActivity.this,openedSource,canonicalSha);page=new NexusBookIndex(NexusReaderActivity.this).completedDocumentPage(original,total,section);}
                    else if(indexedPlain){page=new NexusBookIndex(NexusReaderActivity.this).completedPlainPage(canonicalSha,indexedPlainLocation,total,section);}
                    else{if(plainText==null)throw new IOException("Opened text unavailable");int start=Math.multiplyExact(section,NexusBookIndex.PLAIN_PAGE);int end=Math.min(plainText.length(),Math.addExact(start,NexusBookIndex.PLAIN_PAGE));
                        page=plainText.substring(NexusBookIndex.safePlainBoundary(plainText,start),NexusBookIndex.safePlainBoundary(plainText,end));}
                    sink.accept(page);
                }else throw new IOException("This viewer has no complete text projection");
                ensure();
            }
            public String text(int section)throws Exception{StringBuilder out=new StringBuilder();read(section,out::append);return out.toString();}
            public boolean passageAddresses(){return openedMode!=7;}
            public boolean structuredEvidence(int first,int last,java.util.function.Consumer<NexusDocumentComprehensionCore.Evidence> target,
                                               android.os.CancellationSignal stop)throws Exception{
                if(openedMode!=7||!(spreadsheet.get() instanceof NexusSpreadsheetStream exact))return false;
                ensure();
                for(int section=first;section<=last;section++){
                    stop.throwIfCanceled();ensure();if(spreadsheet.get()!=exact)throw new IOException("Opened spreadsheet changed");
                    exact.documentEvidence(section,target,stop);
                }
                ensure();return true;
            }
        };
        // Citation indices come from the real viewer section provider, not
        // a differently paginated search index (especially spreadsheets).
        java.util.function.IntConsumer pageCitation=target->{
            if(!readerClosed&&ready&&mode==openedMode&&openedSource.equals(source)&&revision.equals(readerRevision())&&target>=0&&target<count)seekTo(target);
        };
        if(openedMode==7&&spreadsheet.get() instanceof NexusSpreadsheetStream exact&&canonicalSha!=null&&
            source.getQueryParameter("location")!=null&&NexusSpreadsheetTextIndex.grid(NexusDocumentTextIndex.profile(getIntent().getType(),getIntent().getStringExtra("title")))){
            final String sha=canonicalSha;
            NexusDocumentReaderActions.showGrid(this,openedSource,label,sha,Math.max(0,current),total,ask,provider,pageCitation,cell->prefetch.submit(()->{
                try{
                    verifyOriginalRevision();verifyPageScope();NexusRegistry.Item original=registeredOriginal(this,openedSource,sha);
                    NexusSpreadsheetTextIndex.Match coordinate=new NexusBookIndex(this).gridMatch(original,cell.section(),false);
                    int page=exact.pageForCitation(coordinate,cell);
                    verifyOriginalRevision();verifyPageScope();runOnUiThread(()->{
                        if(readerClosed||!ready||mode!=openedMode||spreadsheet.get()!=exact||!openedSource.equals(source)||!revision.equals(readerRevision()))return;
                        indexedGridMatch=coordinate;indexedChapter=page;indexedMatch=null;display(page);
                    });
                }catch(Exception unavailable){runOnUiThread(()->{if(!readerClosed)Toast.makeText(this,"Source cell changed or is unavailable. Reopen the original.",Toast.LENGTH_LONG).show();});}
            }));
        }else NexusDocumentReaderActions.showDirect(this,label,Math.max(0,current),total,ask,provider,pageCitation);
    }
    private void showReaderMenu(){
        PopupMenu menu=new PopupMenu(this,readerMenu);
        activeReaderMenu=menu;
        menu.setOnDismissListener(dismissed->{if(activeReaderMenu==dismissed)activeReaderMenu=null;});
        if(renderFailed)menu.getMenu().add(ready?"Retry selected page":"Retry original")
            .setOnMenuItemClickListener(item->{if(ready)display(Math.max(0,requestedPage));else startInitialization();return true;});
        if(ready){
            if(documentUnderstandingAvailable()){
                menu.getMenu().add("Summarise").setOnMenuItemClickListener(item->{understandDocument(false);return true;});
                menu.getMenu().add("Ask").setOnMenuItemClickListener(item->{understandDocument(true);return true;});
            }
            if(mode!=0&&mode!=2&&mode!=6&&(mode!=5||archiveFlat))menu.getMenu().add("Go to page").setOnMenuItemClickListener(item->{showJump();return true;});
            if(archiveMemberRequested)menu.getMenu().add("Find in this document").setOnMenuItemClickListener(item->{findArchiveMember();return true;});
            else if(canonicalSha!=null&&source.getQueryParameter("location")!=null&&
                NexusBookIndex.privateTextSupported(getIntent().getType(),getIntent().getStringExtra("title")))
                menu.getMenu().add(NexusDocumentTextIndex.profile(getIntent().getType(),getIntent().getStringExtra("title"))!=null?
                    "Find in this document":"Find in this book").setOnMenuItemClickListener(item->{findInBook();return true;});
            if(mode==5&&!archiveMemberRequested&&zipBrowser.get()!=null)
                menu.getMenu().add("Extract selected files").setOnMenuItemClickListener(item->{
                    NexusArchiveOperation.selectCloudMember(this,source,heading.getText().toString(),getIntent().getType());return true;
                });
            if(mode==5&&zipBrowser.get()!=null)menu.getMenu().add("Find in archive").setOnMenuItemClickListener(item->{
                NexusZipBrowser selected=zipBrowser.get();
                String parent=null;try{parent=archiveParentIdentity();}catch(IOException unbound){/* Path-only browsing remains available. */}
                if(selected!=null&&(findDialog==null||!findDialog.isShowing()))
                    findDialog=NexusZipPathSearch.show(this,selected,prefetch,
                        ()->!readerClosed&&ready&&mode==5&&zipBrowser.get()==selected&&!revisionGate.replaced(),
                        ()->{verifyOriginalRevision();verifyPageScope();if(zipBrowser.get()!=selected)throw new IOException("Archive changed");},
                        page->{if(page>=0&&page<count&&!readerClosed&&zipBrowser.get()==selected){archiveFlat=true;display(page);}},
                        hit->openArchiveSelected(selected,hit.ordinal(),null,hit,renderGeneration),parent,
                        (hit,query)->openArchiveText(selected,hit.position().ordinal(),hit.memberWitness(),null,hit,query,renderGeneration));
                return true;
            });
            if(supportsContinuous()){
                final int continuousLayout=NexusReaderPagePolicy.restoreLayout(1,landscape());
                menu.getMenu().add("Pages"+(layoutMode==0?" (current)":""))
                    .setOnMenuItemClickListener(item->{switchLayout(0);return true;});
                menu.getMenu().add("Continuous"+(layoutMode!=0?" (current)":""))
                    .setOnMenuItemClickListener(item->{switchLayout(continuousLayout);return true;});
            }
            if(proseMode()&&!fixedChapter){
                boolean loaded=current>=0&&current==requestedPage&&!renderFailed&&htmlGeneration==renderGeneration;
                menu.getMenu().add("Text size −").setEnabled(loaded&&textScale>80)
                    .setOnMenuItemClickListener(item->{changeTextScale(-10);return true;});
                menu.getMenu().add("Text size +").setEnabled(loaded&&textScale<180)
                    .setOnMenuItemClickListener(item->{changeTextScale(10);return true;});
            }
            // Ordinary Gallery archive access is read-only. Extraction and
            // registration remain available in their specialist workflows.
            if(indexedMatch!=null){
                menu.getMenu().add("Indexed text match").setOnMenuItemClickListener(item->{showIndexedMatch();return true;});
                if(indexedGridMatch==null&&current==indexedChapter&&!rasterMode()&&!indexedMatch.matched().isBlank())
                    menu.getMenu().add("Find matching text").setOnMenuItemClickListener(item->{focusIndexedText();return true;});
            }
            if(bookmarkSource())
                menu.getMenu().add("Bookmark").setOnMenuItemClickListener(item->{bookmarkDialog();return true;});
        }
        if(!archiveMemberRequested&&!NexusArchiveMemberProvider.owns(this,source)){
            menu.getMenu().add("File metadata").setOnMenuItemClickListener(item->{showReaderMetadata();return true;});
            menu.getMenu().add("File actions").setOnMenuItemClickListener(item->{
                NexusFileDetails.show(this,source,getIntent().getType(),heading.getText().toString());return true;});
        }
        // Original viewers are read-only; the existing PDF/Office edit
        // engines remain separate authorized processing capabilities.
        menu.getMenu().add("Close reader").setOnMenuItemClickListener(item->{finish();return true;});
        menu.show();
    }
    private void showIndexedMatch(){
        NexusBookIndex.Anchor anchor=indexedMatch;
        if(anchor==null)return;
        NexusSpreadsheetTextIndex.Match grid=indexedGridMatch;
        String description=(grid==null?"":"Exact worksheet cell: "+grid.first().label()+"\n")+(anchor.byteOffset()==-1?"Indexed title match":
            anchor.matched().isBlank()?"Indexed section match":"Indexed match: "+anchor.matched())+
            (anchor.byteOffset()>=0?"\nIndexed text · UTF-8 byte "+anchor.byteOffset()+" · "+anchor.byteLength()+" bytes":"")+
            (anchor.crossesSection()?(grid==null?"\nStarts here and continues at the beginning of section "+(indexedChapter+2)+".":"\nContinues within the same stored cell field."):"")+
            "\n\n"+anchor.excerpt()+"\n\nEvidence: "+anchor.method().replace('_',' ')+" · "+anchor.coverage().replace('_',' ')+
            (grid!=null?"\nThe verified cell is marked in its current native grid page.":
                rasterMode()?"\nThe indexed page is exact; a pixel region has not been verified.":"\nThe private text index records the section and matched text, not a rendered layout coordinate.");
        android.app.AlertDialog.Builder finding=new android.app.AlertDialog.Builder(this).setTitle(grid==null?"Indexed section "+(indexedChapter+1):"Indexed spreadsheet cell")
            .setMessage(description).setNegativeButton("Close",null).setPositiveButton("Go to match",(d,w)->{
                if(readerClosed||web==null)return;
                if(rasterContinuous()){layoutMode=0;closeContinuous();}
                if(current==indexedChapter&&!rasterMode()&&web.getVisibility()==View.VISIBLE)focusIndexedText();
                else{matchFocusPending=grid==null&&!rasterMode()&&!anchor.matched().isBlank();display(indexedChapter);}
            });
        if(grid==null&&anchor.crossesSection() && indexedChapter+1<count)finding.setNeutralButton("Continuation",(d,w)->{
            if(readerClosed||web==null)return;
            if(rasterContinuous()){layoutMode=0;closeContinuous();}
            if(current==indexedChapter+1&&web.getVisibility()==View.VISIBLE)web.restore(proseHorizontal(),0);
            else{restoreChapter=-1;display(indexedChapter+1);}
        });
        finding.show();
    }
    private void focusIndexedText(){
        if(readerClosed||web==null)return;
        NexusBookIndex.Anchor anchor=indexedMatch;
        if(anchor==null||indexedGridMatch!=null||anchor.matched().isBlank()||rasterMode()||current!=indexedChapter)return;
        if(anchor.crossesSection()){
            // Mark only the exact suffix and prefix, not every shorter
            // same-named word elsewhere on either reading page.
            web.restore(proseHorizontal(),1);
            return;
        }
        int generation=renderGeneration;
        web.setFindListener((activeMatchOrdinal,numberOfMatches,isDoneCounting)->{
            if(readerClosed||generation!=renderGeneration||current!=indexedChapter||!isDoneCounting)return;
            if(numberOfMatches==0)Toast.makeText(this,"Indexed text is not directly findable in the rendered section; use Indexed text match",Toast.LENGTH_LONG).show();
        });
        web.findAllAsync(anchor.matched());
    }
    private void changeTextScale(int delta){
        if(current<0||current!=requestedPage||htmlGeneration!=renderGeneration||renderFailed||fixedChapter||!proseMode())return;
        double previous=fraction();
        textScale=Math.max(80,Math.min(180,textScale+delta));
        getPreferences(Context.MODE_PRIVATE).edit().putInt(sourceKey+":text-scale",textScale).apply();
        web.getSettings().setTextZoom(textScale);
        restoreChapter=current;restoreFraction=previous;
        display(current);
    }

    /** Resolve a linked prose address against the *opened* original.
     * A repeated spine entry is ambiguous; do not choose one at random. */
    private int reviewTarget()throws IOException{
        if(mode==3){
            int block=getIntent().getIntExtra("review_word_block",-1);
            int extent=getIntent().getIntExtra("review_word_extent",-1);
            if(extent!=wordBlocks||block<0||block>=extent)return -1;
            wordFocus=block;
            return block/WORD_PAGE;
        }
        if(mode==1){
            int page=getIntent().getIntExtra("review_pdf_page",-1);
            return page>=0&&page<count?page:-1;
        }
        if(mode==0&&book!=null){
            String member=getIntent().getStringExtra("review_member");
            if(member==null||member.isBlank())return -1;
            int found=-1;
            for(int i=0;i<count;i++){
                String exact=book.chapterMember(i);
                if(exact!=null&&member.equals(java.text.Normalizer.normalize(exact,java.text.Normalizer.Form.NFC))){
                    if(found>=0)return -1;
                    found=i;
                }
            }
            return found;
        }
        if(mode==4&&plainTextReview()){
            long offset=getIntent().getLongExtra("review_text_start",-1L);
            if(offset<0||offset/NexusBookIndex.PLAIN_PAGE>=count)return -1;
            int estimated=(int)(offset/NexusBookIndex.PLAIN_PAGE);
            // A pair split at the nominal page break is carried to the
            // next page. Confirm actual bounds; never clamp to a nearby page.
            for(int i=estimated;i<count&&i<=estimated+1;i++){
                long[] range=indexedPlain?new NexusBookIndex(this).completedPlainBounds(canonicalSha,indexedPlainLocation,count,i):
                    directPlainBounds(i);
                if(offset>=range[0]&&offset<range[1])return i;
            }
        }
        return -1;
    }

    private void initialize(String password){
        try{
            String selected=getIntent().getStringExtra("reader_selected_identity");
            if(scopedCloud){
                String mime=getIntent().getType()==null?"application/octet-stream":getIntent().getType();
                var item=new NexusFileOpen.PlaybackItem(historySource,mime,heading.getText().toString(),
                    selected==null?historySource.toString():selected);
                var binding=NexusPlaybackHistory.bind(getApplicationContext(),item,
                    cloudRevision!=null?cloudRevision:restoredRevision);
                // Every later range (EPUB, CBZ, RAR, PDF) and bounded Office
                // read must have the same object, path, size and timestamp.
                source=NexusPlaybackHistory.boundCloudUri(historySource,binding);
                cloudRevision=binding.identity();
            }else if(scopedGeneratedWriting){
                var observed=observeGeneratedWriting();
                revisionGate.admit(observed==null?null:observed.identity(),selected,restoredRevision);
                if(observed==null)throw new IOException("Retained Writing output unavailable");
                generatedWriting=observed;
            }else if(canonicalSha==null){
                NexusDeviceRevision observed=NexusDeviceRevision.read(getApplicationContext(),source);
                revisionGate.admit(observed==null?null:observed.identity(),
                    selected!=null&&selected.startsWith("device-revision:")?selected:null,restoredRevision);
                deviceRevision=observed;
            }else if((restoredRevision!=null&&!canonicalSha.equals(restoredRevision))||
                (selected!=null&&!canonicalSha.equals(selected)&&!source.toString().equals(selected)))
                throw new IOException("Selected original changed");
            if(canonicalSha!=null&&source.getQueryParameter("location")!=null){
                String key=registeredOriginal(this,source,canonicalSha).registeredSelectionKey();
                revisionGate.admit(key,null,registeredSelection);
                registeredSelection=key;
            }else if(registeredSelection!=null)throw new IOException("Selected Library location changed");
            String privateQuery=getIntent().getStringExtra("nexus_private_text_query");
            indexedGridMatch=null;
            if(privateQuery!=null){
                if(canonicalSha==null||privateQuery.isBlank()||privateQuery.length()>180)
                    throw new IOException("Indexed selection has no verified source");
                NexusRegistry.Item exact=NexusLibraryProvider.selectedOriginal(this,source);
                if(exact==null || !canonicalSha.equals(exact.sha256) ||
                        (getIntent().hasExtra("nexus_private_boundary") &&
                         (!exact.displayName.equals(getIntent().getStringExtra("title")) || !exact.mime.equals(getIntent().getType()))))
                    throw new IOException("Selected Library location changed. Refresh the search.");
                indexedChapter=getIntent().getIntExtra("chapter",-1);
                NexusBookIndex index=new NexusBookIndex(this);
                if(!index.canOpenPrivateMatch(exact))throw new IOException("Private text index belongs to a different selected original");
                indexedMatch=index.resolveHit(canonicalSha,indexedChapter,privateQuery);
                if(indexedMatch==null || getIntent().hasExtra("nexus_private_boundary") &&
                        indexedMatch.crossesSection()!=getIntent().getBooleanExtra("nexus_private_boundary",false))
                    throw new IOException("Indexed match changed; search the private Library again");
                if(NexusSpreadsheetTextIndex.grid(NexusDocumentTextIndex.profile(exact.mime,exact.displayName)))
                    indexedGridMatch=index.gridMatch(exact,indexedChapter,indexedMatch.crossesSection());
            }
            String revision=readerRevision();
            // URI-only legacy positions are retained for recovery, not
            // applied to a different revision of a mutable provider path.
            if(revision!=null)sourceKey=NexusOriginalStore.sourceKey("reader-revision:"+(registeredSelection==null?revision:registeredSelection));
            if(archiveMemberRequested){
                if(!archiveParentWitness.equals(archiveParentIdentity()))throw new IOException("Selected archive revision changed");
                NexusOfficeTextStream opened=null;
                try{
                    try(NexusZipBrowser archive=NexusZipBrowser.open(this,selectedDocumentDescriptor(),selectedDocumentLength(),this::selectedDocumentStream)){
                        NexusArchiveMemberText.Selection member=archive.textMember(archiveMemberOrdinal);
                        if(member==null||!archiveMemberWitness.equals(member.witness()))throw new IOException("Selected archive member changed");
                        opened=NexusArchiveMemberText.open(this,archive,member);
                        archiveMemberSha=opened.rawSourceSha();archiveMemberLabel=member.label();
                        if(restoredArchiveMemberSha!=null&&!restoredArchiveMemberSha.equals(archiveMemberSha)||
                            archiveExpectedSha!=null&&!archiveExpectedSha.equals(archiveMemberSha))
                            throw new IOException("Selected archive member text changed");
                        if(archiveMatchPage>=0){
                            NexusArchiveMemberText.Hit actual=NexusArchiveMemberText.findPage(opened,archiveMatchPage,archiveMatchQuery,
                                new android.os.CancellationSignal());
                            if(actual==null||!archiveMatchWitness.equals(NexusArchiveMemberText.hitWitness(actual)))
                                throw new IOException("Indexed archive member match changed");
                            indexedChapter=actual.page();indexedMatch=actual.anchor();
                        }
                        verifyOriginalRevision();verifyPageScope();
                        if(!archiveParentWitness.equals(archiveParentIdentity()))throw new IOException("Selected archive revision changed");
                        sourceKey=NexusOriginalStore.sourceKey("nexus-archive-member-reader/1:"+archiveParentWitness+":"+archiveMemberWitness+":"+archiveMemberSha);
                    }
                    if(readerClosed||Thread.currentThread().isInterrupted()){opened.close();return;}
                    NexusOfficeTextStream prior=officeTextFlow.getAndSet(opened);if(prior!=null)prior.close();
                    count=opened.count();opened=null;
                    if(readerClosed||Thread.currentThread().isInterrupted()){closeOfficeText();return;}
                }finally{if(opened!=null)opened.close();}
            }else if(mode==1){
                if(passwordChallengeRevision!=null&&!passwordChallengeRevision.equals(revision))
                    throw new IOException("Selected PDF revision changed during password entry");
                NexusPdfSession opened;
                try{opened=NexusPdfSession.open(this,source,password);}
                catch(NexusPdfSession.PasswordRequired challenge){
                    passwordChallengeRevision=revision;
                    throw challenge;
                }
                passwordChallengeRevision=null;
                if(readerClosed||Thread.currentThread().isInterrupted()){opened.close();return;}
                NexusPdfSession old=pdfSession.getAndSet(opened);
                if(old!=null)old.close();
                if(readerClosed||Thread.currentThread().isInterrupted()){
                    if(pdfSession.compareAndSet(opened,null))opened.close();
                    return;
                }
                count=opened.count;
            } else if(mode==6){
                NexusRarBook opened;
                if(com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY.equals(source.getAuthority())){
                    opened=NexusRarBook.scopedCloud(this,source);
                }else if(NexusLibraryProvider.localOnly(this,source)){
                    opened=NexusRarBook.scopedDocument(this,source);
                }else if(NexusArchiveOperation.available(this,source)){
                    NexusRegistry.Item original=NexusLibraryProvider.selectedOriginal(this,source);
                    opened=NexusCloudRetention.openRar(this,original);
                }else opened=NexusRarBook.scopedDocument(this,source);
                if(readerClosed||Thread.currentThread().isInterrupted()){opened.close();return;}
                rar=opened;count=opened.count();
            } else if(mode==7){
                String title=getIntent().getStringExtra("title");
                boolean csv="text/csv".equals(getIntent().getType())||(title!=null&&title.toLowerCase(java.util.Locale.ROOT).endsWith(".csv"));
                boolean ods=NexusSpreadsheet.ods(NexusFileOpen.resolveMime(getIntent().getType(),title),title);
                boolean xls=NexusSpreadsheet.xls(NexusFileOpen.resolveMime(getIntent().getType(),title),title);
                var xlsCloud=xls&&scopedCloud?com.openlocal.office.core.FgTeraboxDocumentsProvider.revisionForUri(source):null;
                long expected=selectedDocumentLength();
                NexusSpreadsheetReading opened=null;
                try{
                    opened=ods?NexusOdsGrid.open(this,selectedDocumentDescriptor(),expected,this::selectedDocumentStream):
                        csv?NexusSpreadsheetStream.csv(this,selectedDocumentStream(),expected):
                        xls?NexusSpreadsheetStream.xls(this,this::selectedDocumentStream,expected,canonicalSha,xlsCloud==null?null:xlsCloud.md5):
                        NexusSpreadsheetStream.workbook(this,selectedDocumentDescriptor(),expected,this::selectedDocumentStream);
                }catch(NexusOdsGrid.UnsupportedLayout unsupported){
                    // A specialized ODF layout not represented by the
                    // coordinate reader retains its previous passive text
                    // route. Integrity or resource failures do not fallback.
                    NexusOfficeTextStream passive=NexusOfficeTextStream.open(this,selectedDocumentDescriptor(),expected,this::selectedDocumentStream,"ods");
                    if(readerClosed||Thread.currentThread().isInterrupted()){passive.close();return;}
                    NexusOfficeTextStream prior=officeTextFlow.getAndSet(passive);if(prior!=null)prior.close();
                    if(readerClosed||Thread.currentThread().isInterrupted()){closeOfficeText();return;}
                    mode=4;indexedPlain=false;indexedDocument=false;indexedPlainLocation=0;indexedPlainRemote=null;
                    plainText=null;count=passive.count();
                }
                if(opened!=null){
                    if(readerClosed||Thread.currentThread().isInterrupted()){opened.close();return;}
                    NexusSpreadsheetReading old=spreadsheet.getAndSet(opened);if(old!=null)old.close();
                    if(readerClosed||Thread.currentThread().isInterrupted()){closeSpreadsheet();return;}
                    // Do not reapply old ODS text offsets to unrelated grid
                    // page coordinates or overwrite the existing text position.
                    if(ods)sourceKey=NexusOriginalStore.sourceKey("ods-grid/1:"+sourceKey);
                    if(xls)sourceKey=NexusOriginalStore.sourceKey("xls-grid/1:"+sourceKey);
                    count=opened.count();
                    if(indexedGridMatch!=null){
                        if(!(opened instanceof NexusSpreadsheetStream exact))throw new IOException("Indexed spreadsheet grid unavailable");
                        indexedChapter=exact.pageFor(indexedGridMatch);
                    }
                }
                verifyOriginalRevision();verifyPageScope();
            } else if(mode==4){
                indexedPlain=false;indexedDocument=false;indexedPlainLocation=0;indexedPlainRemote=null;
                final int memoryLimit=24*1024*1024;
                String officeKind=NexusOfficeDocuments.INSTANCE.kind(getIntent().getType(),getIntent().getStringExtra("title"));
                boolean rawKind=java.util.Set.of("txt","md","markdown").contains(officeKind);
                boolean fictionBook="fb2".equals(officeKind);
                boolean mobi="mobi".equals(officeKind);
                boolean richText=java.util.Set.of("rtf","html","htm","xhtml").contains(officeKind);
                boolean legacy=java.util.Set.of("doc","xls").contains(officeKind);
                boolean plain="text/plain".equalsIgnoreCase(getIntent().getType())&&
                    (rawKind||!NexusOfficeDocuments.readable(getIntent().getType(),getIntent().getStringExtra("title")));
                if(!fictionBook&&canonicalSha!=null&&source.getQueryParameter("location")!=null&&!NexusLibraryProvider.retainedPin(this,source)){
                    NexusRegistry.Item item=NexusLibraryProvider.selectedOriginal(this,source);
                    if(item==null||!canonicalSha.equals(item.sha256))throw new IOException("Selected original unavailable");
                    int available=new NexusBookIndex(this).completedDocumentPages(item);
                    if(available>0){
                        NexusCloudRetention.requireProcessingSource(this,item);
                        verifyOriginalRevision();verifyPageScope();
                        indexedDocument=true;count=available;plainText=null;
                    }
                }
                if(indexedDocument){/* Exact existing private pages, no re-opening of the original body. */}
                else if(NexusOfficeTextStream.supported(officeKind)){
                    long expected=selectedDocumentLength();
                    NexusOfficeTextStream opened=NexusOfficeTextStream.open(this,selectedDocumentDescriptor(),expected,this::selectedDocumentStream,officeKind);
                    if(readerClosed||Thread.currentThread().isInterrupted()){opened.close();return;}
                    NexusOfficeTextStream previous=officeTextFlow.getAndSet(opened);if(previous!=null)previous.close();
                    if(readerClosed||Thread.currentThread().isInterrupted()){closeOfficeText();return;}
                    verifyOriginalRevision();verifyPageScope();count=opened.count();plainText=null;
                }else if(canonicalSha!=null&&plain){
                    var registry=new NexusRegistry(this);
                    var item=NexusLibraryProvider.selectedOriginal(this,source);
                    boolean local=registry.localPresent(item)&&(!"cloud-verified".equals(item.sourceKind)||
                        NexusLibraryProvider.localOnly(this,source));
                    var cloud=!local&&!NexusLibraryProvider.localOnly(this,source)?
                        NexusCloudRetention.plainReaderCloudSource(this,item):null;
                    if(local||cloud!=null){
                        long location=local?0:item.locationId;
                        int available=new NexusBookIndex(this).completedPlainPages(canonicalSha,location);
                        if(available>0){
                            count=available;indexedPlain=true;plainText=null;
                            indexedPlainLocation=location;indexedPlainRemote=cloud;
                        }
                    }
                }
                if(!indexedPlain&&!indexedDocument&&officeTextFlow.get()==null&&(plain||rawKind||richText||legacy||fictionBook||mobi)){
                    // Open the actual selected original directly. A private
                    // text index is reusable but not required; ordinary read
                    // must not force a Library import, translation or pin.
                    long expected=selectedDocumentLength();
                    String sha=canonicalSha;
                    if(scopedGeneratedWriting){
                        NexusGeneratedWritingBinding selectedOutput=generatedWriting;
                        if(selectedOutput==null)throw new IOException("Retained Writing output unavailable");
                        expected=selectedOutput.bytes();sha=selectedOutput.sha();
                    }
                    String bookMd5=null;
                    if((fictionBook||mobi)&&scopedCloud){
                        var cloudSelection=com.openlocal.office.core.FgTeraboxDocumentsProvider.revisionForUri(source);
                        if(cloudSelection==null||cloudSelection.md5==null)throw new IOException("Book cloud source checksum unavailable");
                        bookMd5=cloudSelection.md5;
                    }
                    NexusOfficeTextStream opened=null;
                    try{opened=fictionBook?NexusOfficeTextStream.fictionBookReader(this,this::selectedDocumentStream,expected,sha,bookMd5):
                        mobi?NexusOfficeTextStream.mobiReader(this,this::selectedDocumentStream,expected,sha,bookMd5):
                        legacy?NexusOfficeTextStream.legacy(this,this::selectedDocumentStream,expected,sha,officeKind):
                        NexusOfficeTextStream.raw(this,this::selectedDocumentStream,expected,sha,officeKind);}
                    catch(IOException unavailable){
                        String reason=unavailable.getMessage()==null?"":unavailable.getMessage();
                        boolean resource=reason.contains("temporary phone space")||reason.contains("private reader workspace")||reason.contains("reader lease");
                        // Existing in-memory path remains available only for
                        // a genuinely small original when scratch is unavailable.
                        if(!resource||fictionBook||mobi||Thread.currentThread().isInterrupted())throw unavailable;
                        if(expected<0||expected>memoryLimit){
                            if(plain&&!scopedGeneratedWriting){
                                if(canonicalSha!=null){
                                    var selectedItem=NexusLibraryProvider.selectedOriginal(this,source);
                                    var registry=new NexusRegistry(this);
                                    boolean local=registry.localPresent(selectedItem)&&(!"cloud-verified".equals(selectedItem.sourceKind)||
                                        NexusLibraryProvider.localOnly(this,source));
                                    var remote=!local&&!NexusLibraryProvider.localOnly(this,source)?
                                        NexusCloudRetention.plainReaderCloudSource(this,selectedItem):null;
                                    throw new PrepareText(expected,selectedItem,local,remote);
                                }else if(cloudRevision!=null||deviceRevision!=null)throw new PrepareText(expected,null,false,null);
                            }
                            throw unavailable;
                        }
                    }
                    if(opened!=null){
                        if(readerClosed||Thread.currentThread().isInterrupted()){opened.close();return;}
                        NexusOfficeTextStream previous=officeTextFlow.getAndSet(opened);if(previous!=null)previous.close();
                        if(readerClosed||Thread.currentThread().isInterrupted()){closeOfficeText();return;}
                        verifyOriginalRevision();verifyPageScope();count=opened.count();plainText=null;
                    }
                }
                if(!indexedPlain&&!indexedDocument&&officeTextFlow.get()==null){
                    byte[] raw=readBounded(source,memoryLimit);
                    if((plain||rawKind||richText||legacy)&&canonicalSha!=null){
                        long expected=selectedDocumentLength();
                        if(raw.length!=expected||!canonicalSha.equalsIgnoreCase(
                            digestHex(MessageDigest.getInstance("SHA-256").digest(raw))))
                            throw new IOException("Selected original digest or extent changed");
                    }
                    plainText=NexusOfficeDocuments.text(raw,getIntent().getType(),getIntent().getStringExtra("title"));
                    count=(plainText.length()+NexusBookIndex.PLAIN_PAGE-1)/NexusBookIndex.PLAIN_PAGE;
                }
            } else if(mode==3){
                if(!openWord())return;
            } else if(mode==2){
                NexusZipBrowser opened=NexusZipBrowser.open(this,selectedDocumentDescriptor(),selectedDocumentLength(),this::selectedDocumentStream);
                if(readerClosed||Thread.currentThread().isInterrupted()){opened.close();return;}
                NexusZipBrowser previous=zipBrowser.getAndSet(opened);if(previous!=null)previous.close();
                if(readerClosed||Thread.currentThread().isInterrupted()){closeZip();return;}
                verifyOriginalRevision();verifyPageScope();
                String mime=NexusFileOpen.resolveMime(getIntent().getType(),getIntent().getStringExtra("title"));
                boolean comic="application/vnd.comicbook+zip".equals(mime)||"application/x-cbz".equals(mime);
                if(canonicalSha!=null&&!comic)comic=NexusCloudRetention.registeredBookArchive(this,NexusLibraryProvider.selectedOriginal(this,source));
                boolean game=NexusFileOpen.gamePackage(mime,getIntent().getStringExtra("title"));
                if(opened.images()>0&&!game&&(comic||opened.comicLike())){
                    count=Math.toIntExact(opened.images());
                }else{
                    mode=5;count=Math.toIntExact(Math.max(1L,(opened.files()==0?0:(opened.files()-1)/100L+1)));
                }
            } else {
                BookArchive opened=new BookArchive(this,source,true);
                if(readerClosed||Thread.currentThread().isInterrupted()){opened.close();return;}
                book=opened;count=book.chapterCount();
            }
            if(count<=0)throw new IOException("No readable pages in this source");
            if(indexedMatch!=null && (indexedChapter<0||indexedChapter>=count || indexedMatch.crossesSection() &&
                (indexedGridMatch==null&&(mode!=4 || indexedChapter+1>=count))))throw new IOException("Indexed section no longer exists");
            int saved=revision==null?-1:getPreferences(Context.MODE_PRIVATE).getInt(sourceKey,-1);
            if(!archiveMemberRequested&&cloudRevision!=null&&mode!=5&&mode!=7){
                long retained=new NexusRegistry(this).cloudPosition(historySource,cloudRevision,false);
                if(retained>=0&&retained<Integer.MAX_VALUE)saved=(int)retained;
            }
            if(!archiveMemberRequested&&deviceRevision!=null&&mode!=5&&mode!=7){
                long retained=new NexusRegistry(this).devicePosition(source,deviceRevision.identity(),false);
                if(retained>=0&&retained<Integer.MAX_VALUE)saved=(int)retained;
            }
            NexusRegistry.Bookmark bookmark=null;
            int canonical=-1;
            if(!archiveMemberRequested&&canonicalSha!=null&&mode!=5&&mode!=7){
                NexusRegistry registry=new NexusRegistry(this);
                if(registeredSelection==null){
                    canonical=registry.readingPosition(canonicalSha);
                    if(canonical>=0)saved=canonical;
                }else if(saved<0){
                    // Legacy summary may restore only its recorded Library location.
                    saved=registry.readingPositionForSelection(canonicalSha,
                        NexusRegistry.Item.selectionLocation(registeredSelection));
                }
                if(registeredSelection==null?canonical<0:saved<0)bookmark=readerBookmark(registry);
            }else if(archiveMemberRequested&&saved<0)bookmark=readerBookmark(new NexusRegistry(this));
            int requested=restoredSession?(restoredGridMatch&&indexedGridMatch!=null?indexedChapter:
                restoredRevision!=null&&(restoredMode<0||restoredMode==mode)?restoredPage:-1):
                (indexedGridMatch!=null||archiveMemberRequested&&archiveMatchPage>=0)?indexedChapter:getIntent().getIntExtra("chapter",-1);
            boolean reviewed=!archiveMemberRequested&&!restoredSession&&canonicalSha!=null&&canonicalSha.equals(selected)&&
                getIntent().hasExtra("review_text_start");
            if(mode==3&&restoredSession&&canonicalSha!=null&&canonicalSha.equals(selected)&&
                    canonicalSha.equals(restoredRevision)&&getIntent().hasExtra("review_word_block"))
                reviewTarget(); // Retain the marker; never replace the restored page.
            if(reviewed)requested=reviewTarget();
            final boolean unavailableReview=reviewed&&requested<0;
            if(revision==null)requested=-1;
            if(cloudRevision!=null){
                var currentBinding=NexusPlaybackHistory.bind(getApplicationContext(),
                    new NexusFileOpen.PlaybackItem(source,getIntent().getType()==null?"application/octet-stream":getIntent().getType(),
                        "Reader",cloudRevision),cloudRevision);
                if(currentBinding==null)throw new IOException("Cloud original changed during opening");
            }
            // The archive or PDF may have changed while its index opened.
            verifyOriginalRevision();
            final NexusRegistry.Bookmark initialBookmark=bookmark;
            final boolean useBookmark=requested<0&&initialBookmark!=null&&initialBookmark.available(mode,count);
            final int initial=Math.max(0,Math.min(count-1,requested>=0?requested:useBookmark?initialBookmark.chapter:saved));
            runOnUiThread(()->{
                if(readerClosed||isDestroyed())return;
                initializing=false;ready=true;
                if(archiveMemberRequested&&archiveMemberLabel!=null)heading.setText(archiveMemberLabel);
                if(unavailableReview)android.widget.Toast.makeText(this,
                    "No unique reading page for this entry. Opened the book normally.",android.widget.Toast.LENGTH_LONG).show();
                textScale=Math.max(80,Math.min(180,getPreferences(Context.MODE_PRIVATE).getInt(sourceKey+":text-scale",NexusGalleryPreferences.readerTextScale(this))));
                web.getSettings().setTextZoom(textScale);
                boolean bound=revision!=null;
                boolean restoredBound=bound&&restoredRevision!=null&&(restoredMode<0||restoredMode==mode);
                if(mode==5&&!restoredBound){archiveFolder="";archiveAfter="";archiveHistory.clear();archiveFlat=false;}
                int savedLayout=!supportsContinuous()?0:restoredBound&&restoredLayout>=0?restoredLayout:
                    useBookmark&&initialBookmark.layout>=0?initialBookmark.layout:
                    getPreferences(Context.MODE_PRIVATE).getInt(sourceKey+":layout",NexusGalleryPreferences.readerLayout(this));
                boolean selectedMatch=indexedMatch!=null&&!restoredSession&&initial==indexedChapter;
                layoutMode=selectedMatch&&rasterMode()?0:NexusReaderPagePolicy.restoreLayout(savedLayout,landscape());
                matchFocusPending=selectedMatch&&indexedGridMatch==null&&!rasterMode()&&!indexedMatch.matched().isBlank();
                var preferences=getPreferences(Context.MODE_PRIVATE);
                int savedScrollLayout=preferences.getInt(sourceKey+":scroll-layout",-1);
                double savedRasterFraction=preferences.getFloat(sourceKey+":raster-fraction",-1f);
                boolean samePosition=bound&&initial==preferences.getInt(sourceKey+":scroll-page",-1)&&
                    preferences.getInt(sourceKey+":scroll-mode",mode)==mode&&
                    (proseMode()||layoutMode==savedScrollLayout||
                        (rasterContinuous()&&NexusReaderPagePolicy.canRestoreContinuousAnchor(savedScrollLayout,layoutMode,savedRasterFraction)));
                if(restoredSession&&restoredBound&&restoredPage==initial&&restoredTextFraction>=0&&!rasterMode()){
                    restoreChapter=initial;restoreFraction=restoredTextFraction;
                }else if(useBookmark&&!rasterMode()){restoreChapter=initial;restoreFraction=initialBookmark.fraction;}
                else if(!selectedMatch&&(!reviewed||unavailableReview)&&!rasterContinuous()&&samePosition){
                    restoreChapter=initial;restoreFraction=preferences.getFloat(sourceKey+":scroll-fraction",0f);
                }
                // A search result or a specific saved bookmark may choose a
                // temporary axis. Only an explicit layout choice changes it.
                if(rasterContinuous()){
                    requestedPage=initial;position.setText("Opening page "+(initial+1)+" / "+count);
                    boolean exactInstance=restoredBound&&restoredPage==initial&&restoredRasterAnchor>=0&&
                        NexusReaderPagePolicy.canRestoreContinuousAnchor(restoredLayout,layoutMode,restoredRasterFraction);
                    int anchor=exactInstance?restoredRasterAnchor:samePosition?preferences.getInt(sourceKey+":scroll-anchor",initial):initial;
                    int offset=exactInstance?(restoredLayout==layoutMode?restoredRasterOffset:0):
                        samePosition&&savedScrollLayout==layoutMode?preferences.getInt(sourceKey+":scroll-offset",0):0;
                    double relative=exactInstance?restoredRasterFraction:samePosition?savedRasterFraction:-1;
                    if(useBookmark&&!exactInstance){
                        anchor=initialBookmark.anchor;offset=0;
                        relative=initialBookmark.layout>0?initialBookmark.fraction:-1;
                    }
                    if(!NexusReaderPagePolicy.normalizedAnchor(relative))relative=-1;
                    if(anchor<0||anchor>=count){anchor=initial;offset=0;relative=-1;}
                    openContinuous(offset,anchor,relative);
                }
                else display(initial);
                if(mode==0&&canonicalSha!=null&&book!=null){
                    BookArchive opened=book;
                    String edition=canonicalSha;
                    prefetch.execute(()->{
                        if(readerClosed||book!=opened)return;
                        try{
                            NexusRegistry.Item exact=NexusLibraryProvider.selectedOriginal(this,source);
                            if(exact!=null&&edition.equals(exact.sha256))
                                new NexusBookIndex(this).restoreDeclaredTitles(edition,opened,new java.util.concurrent.atomic.AtomicBoolean());
                        }catch(Exception ignored){ /* Keep legacy ambiguous labels out of search until a verified reopen. */ }
                    });
                }
            });
        }catch(Exception|OutOfMemoryError e){
            closeWord();closeSpreadsheet();closeOfficeText();closeZip();
            NexusPdfSession failedPdf=pdfSession.getAndSet(null);
            if(failedPdf!=null)try{failedPdf.close();}catch(Exception ignored){}
            BookArchive failedBook=book;book=null;
            if(failedBook!=null)try{failedBook.close();}catch(Exception ignored){}
            NexusRarBook failedRar=rar;rar=null;
            if(failedRar!=null)try{failedRar.close();}catch(Exception ignored){}
            runOnUiThread(()->{
                if(!readerClosed&&!isDestroyed()){
                    initializing=false;renderFailed=true;opening.setVisibility(View.INVISIBLE);
                    if(e instanceof PrepareText request&&!revisionGate.replaced()){
                        position.setText("Preparing a large text");setReaderChrome(true);
                        textOpening=new TextOpening(request);textOpening.show();
                        return;
                    }
                    boolean passwordRequired=e instanceof NexusPdfSession.PasswordRequired;
                    position.setText(revisionGate.replaced()?"Original changed · Reopen the document":
                        passwordRequired?"Protected PDF · Reader menu to retry":
                        e instanceof NexusMobiText.Unsupported?e.getMessage():
                        scopedCloud&&cloudRevision==null?"Can’t verify this TeraBox copy. Refresh its folder or retry.":
                        (mode==7||mode==4||mode==3)&&e.getMessage()!=null&&e.getMessage().contains("temporary phone space")?"Not enough temporary space · Close other work and retry":
                        mode==4&&(e instanceof OutOfMemoryError||e.getMessage()!=null&&e.getMessage().contains("working memory"))?"Not enough working memory · Close other work and retry":
                        "Original unavailable · Reader menu to retry");
                    setReaderChrome(true);
                    if(passwordRequired)requestPdfPassword(password!=null);
                }
            });
        }
    }
    private static final class PrepareText extends IOException {
        final long bytes;
        final NexusRegistry.Item item;
        final boolean local;
        final NexusRegistry.RemoteLocation cloud;
        boolean canPrepare(){return local||cloud!=null;}
        PrepareText(long bytes,NexusRegistry.Item item,boolean local,NexusRegistry.RemoteLocation cloud){
            this.bytes=bytes;this.item=item;this.local=local;this.cloud=cloud;
        }
    }

    /** Stay on the selected title. Poll only its local cursor while
     * visible. No read, import, provider connection or index retry is
     * authorized by a status refresh. */
    private final class TextOpening {
        private final PrepareText request;
        private final ScrollView panel=new ScrollView(NexusReaderActivity.this);
        private final LinearLayout body=new LinearLayout(NexusReaderActivity.this);
        private final TextView message=text("",16),meter=text("",14);
        private final Runnable tick=()->refresh(false);
        private final TextView action=button("",this::act);
        private boolean checking,retry;
        private TextOpening(PrepareText request){this.request=request;}
        private boolean active(){return textOpening==this&&!readerClosed&&!isFinishing()&&!isDestroyed();}
        private void show(){
            web.setVisibility(View.GONE);
            panel.setFillViewport(true);
            body.setOrientation(LinearLayout.VERTICAL);body.setGravity(Gravity.CENTER_VERTICAL);
            body.setPadding(dp(24),dp(92),dp(24),dp(32));
            body.addView(text("Read in sections",23));
            meter.setTextColor(ACCENT);
            meter.setPadding(0,dp(8),0,dp(14));
            meter.setText(size(request.bytes));
            body.addView(meter);
            message.setPadding(0,0,0,dp(18));
            body.addView(message);
            body.addView(action,new LinearLayout.LayoutParams(-1,-2));
            panel.addView(body);view.addView(panel,new LinearLayout.LayoutParams(-1,0,1));
            if(request.canPrepare()){
                message.setText("Checking saved pages…");action.setVisibility(View.GONE);
                refresh(false);
            }else if(request.item!=null){
                message.setText("This exact original is unavailable. Reconnect TeraBox or restore the original in Library.");
                action.setText("File information");
                var again=button("Retry original",NexusReaderActivity.this::startInitialization);
                var params=new LinearLayout.LayoutParams(-1,-2);params.topMargin=dp(12);body.addView(again,params);
            }else{
                boolean cloud=cloudRevision!=null;
                message.setText(cloud?
                    "Prepare pages from this exact TeraBox file without pinning a full copy. Japanese or Korean text can produce an English draft on this phone.":
                    "Add a verified copy of this document to Library. Nexus can prepare reading pages without changing the original.");
                action.setText(cloud?"Prepare pages":"Add and prepare text");
            }
        }
        private String size(long bytes){return android.text.format.Formatter.formatFileSize(NexusReaderActivity.this,bytes);}
        private void pause(){progressHandler.removeCallbacks(tick);}
        private void close(){pause();view.removeView(panel);}
        private void act(){
            if(!active()||checking)return;
            if(request.item==null){
                NexusReaderBooks.prepareText(NexusReaderActivity.this,source,heading.getText().toString(),
                    deviceRevision,cloudRevision,revisionGate,work);
            }else if(!request.canPrepare()||!retry){
                NexusFileDetails.show(NexusReaderActivity.this,source,request.item.mime,request.item.displayName);
            }else if(NexusLibraryProvider.retainedPin(NexusReaderActivity.this,source)){
                // This is a separate, owner-chosen opening. Never send
                // an offline pin into a network-capable processing job.
                new android.app.AlertDialog.Builder(NexusReaderActivity.this).setTitle("Use the registered original?")
                    .setMessage("Preparing new pages uses the registered original.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Open original",(d,w)->{
                        if(!active())return;
                        if(NexusFileOpen.openNative(NexusReaderActivity.this,
                            NexusLibraryProvider.uriForItem(NexusReaderActivity.this,request.item),
                            request.item.mime,request.item.displayName,-1L))finish();
                    }).show();
            }else{
                new android.app.AlertDialog.Builder(NexusReaderActivity.this).setTitle("Prepare reading pages?")
                    .setMessage("Nexus indexes the registered original privately and can use its verified TeraBox copy. "+
                        "Japanese and Korean text can produce an English draft on this phone.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Prepare pages",(d,w)->refresh(true)).show();
            }
        }
        private void refresh(boolean start){
            if(!active()||progressPaused||checking||!request.canPrepare())return;
            pause();checking=true;action.setEnabled(false);
            work.execute(()->{
                try{
                    var exact=NexusLibraryProvider.selectedOriginal(NexusReaderActivity.this,source);
                    if(exact.locationId!=request.item.locationId||!exact.sha256.equals(request.item.sha256)||
                        (request.cloud==null?!new NexusRegistry(NexusReaderActivity.this).localPresent(exact):
                            !samePlainCloud(request.cloud,NexusCloudRetention.plainReaderCloudSource(NexusReaderActivity.this,exact))))
                        throw new IOException();
                    var index=new NexusBookIndex(NexusReaderActivity.this);
                    if(start){
                        if(NexusLibraryProvider.retainedPin(NexusReaderActivity.this,source))throw new IOException();
                        index.retry(exact.sha256,exact.locationId);
                    }
                    var state=index.plainOpening(exact,request.cloud!=null);
                    runOnUiThread(()->{
                        checking=false;
                        if(!active()||progressPaused)return;
                        if(state.ready()){startInitialization();return;}
                        retry=state.retry();
                        message.setText(state.note());
                        long bytes=state.bytes();
                        meter.setText(state.pending()&&bytes>0&&bytes<=request.bytes?
                            size(bytes)+" / "+size(request.bytes):size(request.bytes));
                        action.setVisibility(state.pending()?View.GONE:View.VISIBLE);
                        action.setText(!retry?"File information":NexusLibraryProvider.retainedPin(NexusReaderActivity.this,source)?
                            "Use registered original":"Prepare pages");
                        action.setEnabled(true);
                        if(state.pending())progressHandler.postDelayed(tick,2500L);
                    });
                }catch(Exception unavailable){
                    runOnUiThread(()->{
                        checking=false;
                        if(!active())return;
                        retry=false;
                        message.setText("The selected copy or its index is unavailable. Check this original in Library.");
                        action.setText("File information");action.setVisibility(View.VISIBLE);action.setEnabled(true);
                    });
                }
            });
        }
    }
    private boolean plainTextReview(){
        if(archiveMemberRequested||indexedDocument||!"text/plain".equals(getIntent().getType()))return false;
        String kind=NexusOfficeDocuments.INSTANCE.kind(getIntent().getType(),getIntent().getStringExtra("title"));
        return java.util.Set.of("txt","md","markdown").contains(kind)||
            !NexusOfficeDocuments.readable(getIntent().getType(),getIntent().getStringExtra("title"));
    }
    private static String digestHex(byte[] bytes){
        StringBuilder text=new StringBuilder(bytes.length*2);
        for(byte b:bytes){int n=b&255;text.append(Character.forDigit(n>>>4,16)).append(Character.forDigit(n&15,16));}
        return text.toString();
    }
    private long[] directPlainBounds(int page)throws IOException{
        NexusOfficeTextStream projection=officeTextFlow.get();
        return projection==null?NexusBookIndex.plainBounds(plainText,page):projection.bounds(page);
    }
    private static boolean samePlainCloud(NexusRegistry.RemoteLocation expected,NexusRegistry.RemoteLocation actual){
        return actual!=null&&actual.fsId==expected.fsId&&actual.length==expected.length&&
            expected.account.equals(actual.account)&&expected.path.equals(actual.path)&&
            expected.sha256.equals(actual.sha256)&&expected.md5.equals(actual.md5);
    }
    private long selectedDocumentLength()throws IOException{
        if(canonicalSha!=null){
            NexusRegistry.Item original=NexusLibraryProvider.selectedOriginal(this,source);
            if(original==null||!canonicalSha.equals(original.sha256))throw new IOException("Selected document unavailable");return original.length;
        }
        if(deviceRevision!=null)return deviceRevision.size();
        if(cloudRevision!=null)return com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(source).size;
        return -1L;
    }
    private InputStream selectedDocumentStream()throws IOException{
        return com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY.equals(source.getAuthority())?openCloudDocument(source):getContentResolver().openInputStream(source);
    }
    private android.os.ParcelFileDescriptor selectedDocumentDescriptor()throws IOException{
        try{return getContentResolver().openFileDescriptor(source,"r");}
        catch(java.io.FileNotFoundException streamingOnly){return null;}
    }
    private void closeZip(){NexusZipBrowser opened=zipBrowser.getAndSet(null);if(opened!=null)try{opened.close();}catch(IOException ignored){}}
    private void closeOfficeText(){NexusOfficeTextStream opened=officeTextFlow.getAndSet(null);if(opened!=null)try{opened.close();}catch(IOException ignored){}}
    private String spreadsheetLabel(int index){NexusSpreadsheetReading opened=spreadsheet.get();return opened==null?"":opened.label(index);}
    private void closeSpreadsheet(){
        NexusSpreadsheetReading opened=spreadsheet.getAndSet(null);if(opened!=null)try{opened.close();}catch(IOException ignored){}
    }
    private void closeWord(){
        WordFlow opened=wordFlow.getAndSet(null);
        if(opened!=null)try{opened.close();}catch(IOException ignored){}
    }
    /** Keep the complete, independently rechecked package for the existing
     * editor. A Word flow is display only, never an editable substitute. */
    private boolean openWord()throws Exception{
        document=null;wordBlocks=0;wordFocus=-1;
        long length=selectedDocumentLength();
        NexusRegistry.Item selected=canonicalSha==null?null:NexusLibraryProvider.selectedOriginal(this,source);
        WordFlow opened;
        try{
            NexusSpreadsheetStream.Scratch scratch=new NexusSpreadsheetStream.Scratch(this,"word-reader-sessions");boolean handed=false;
            try{
                NexusSpreadsheetStream.SelectedArchive original=NexusSpreadsheetStream.seekableArchive(scratch,selectedDocumentDescriptor(),length,this::selectedDocumentStream);
                handed=true;opened=PagedDocxPreview.open(original.descriptor(),original.expected(),scratch.directory,scratch,new java.util.concurrent.atomic.AtomicBoolean());
            }finally{if(!handed)scratch.close();}
        }catch(IOException unavailable){
            // Preserve the established complete-package reader when a
            // *small* document can genuinely be opened with no temporary
            // scratch space. This is a fallback, never a ceiling on the
            // ordinary paged Word path or permission to ignore corruption.
            String reason=unavailable.getMessage()==null?"":unavailable.getMessage();
            if(Thread.currentThread().isInterrupted()||length<0||length>24L*1024*1024||
                !(reason.contains("temporary phone space")||reason.contains("private reader workspace")||reason.contains("reader lease")))throw unavailable;
            byte[] original=readBounded(source,24*1024*1024);
            if(original.length!=length)throw new IOException("Word document length changed");
            verifyOriginalRevision();verifyPageScope();wordBlocks=RichDocxPreview.blockCount(original);
            count=(wordBlocks+WORD_PAGE-1)/WORD_PAGE;document=original;return true;
        }
        if(readerClosed||Thread.currentThread().isInterrupted()){opened.close();return false;}
        WordFlow previous=wordFlow.getAndSet(opened);if(previous!=null)previous.close();
        if(readerClosed||Thread.currentThread().isInterrupted()){closeWord();return false;}
        verifyOriginalRevision();verifyPageScope();
        if(selected!=null){
            var current=NexusLibraryProvider.selectedOriginal(this,source);
            if(current==null||current.locationId!=selected.locationId||current.length!=selected.length||
                    !current.sha256.equals(selected.sha256)||!current.accountKey.equals(selected.accountKey))
                throw new IOException("Selected Word edition changed");
        }
        wordBlocks=opened.blockCount();count=Math.toIntExact(((long)wordBlocks+WORD_PAGE-1)/WORD_PAGE);return true;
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
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Reader cancelled");
                if(n==0)throw new IOException("Incomplete document read");
                if(n>limit-out.size())throw new IOException("Document exceeds 24 MiB safety limit");
                out.write(buf,0,n);
            }
        }
        if(expected>=0&&out.size()!=expected)throw new IOException("Incomplete cloud document");
        byte[] raw=out.toByteArray();
        // The provider validates its current receipt. Reading or opening a
        // copy also requires the bytes admitted by this Reader's selection.
        if(scopedGeneratedWriting){
            var selected=generatedWriting;
            if(selected==null)throw new IOException("Retained Writing output unavailable");
            selected.verifyBody(raw);
        }
        return raw;
    }

    private InputStream openCloudDocument(Uri uri)throws IOException{
        try{
            com.openlocal.office.core.FgTeraboxClient client=
                com.openlocal.office.core.FgTeraboxDocumentsProvider.clientForUri(this,uri);
            var revision=com.openlocal.office.core.FgTeraboxDocumentsProvider.revisionForUri(uri);
            if(revision==null)throw new IOException("Missing selected document revision.");
            return client.openCompleteVerificationStream(revision.path,revision);
        }catch(Exception failure){throw new IOException("Could not open the cloud original",failure);}
    }
    private boolean bookmarkSource(){
        return !NexusArchiveMemberProvider.owns(this,source)&&!archiveMemberRequested&&ready&&!readerClosed&&current>=0&&count>0&&mode!=5&&mode!=7&&
            (canonicalSha!=null||cloudRevision!=null||deviceRevision!=null);
    }
    private NexusRegistry.Bookmark visibleBookmark(){
        if(!bookmarkSource()||renderFailed||current!=requestedPage)return null;
        if(rasterContinuous()){
            var anchor=continuous==null?null:continuous.bookmarkAnchor(current);
            return anchor==null?null:new NexusRegistry.Bookmark(current,anchor.getFraction(),mode,layoutMode,anchor.getIndex());
        }
        if(rasterMode()){
            if(image.getVisibility()!=View.VISIBLE||image.getDrawable()==null)return null;
        }else if(web.getVisibility()!=View.VISIBLE||htmlGeneration!=renderGeneration||restoreGeneration>=0||
            web.getWidth()<=0||web.getHeight()<=0)return null;
        return new NexusRegistry.Bookmark(current,fraction(),mode,layoutMode,current);
    }
    private String readerBookmarkSha(){return !archiveMemberRequested&&registeredSelection==null?canonicalSha:null;}
    private NexusRegistry.Bookmark readerBookmark(NexusRegistry registry){
        NexusRegistry.Bookmark mark=registry.bookmark(readerBookmarkSha(),sourceKey);
        return mark!=null||registeredSelection==null||archiveMemberRequested?mark:
            registry.boundRounderBookmark(canonicalSha,registeredSelection);
    }
    private void saveVisibleBookmark(){
        NexusRegistry.Bookmark mark=visibleBookmark();
        if(mark==null){
            Toast.makeText(this,"Wait for the page to finish opening before saving.",Toast.LENGTH_SHORT).show();
            return;
        }
        work.execute(()->{
            try{
                verifyOriginalRevision();verifyPageScope();
                new NexusRegistry(this).saveBookmark(readerBookmarkSha(),sourceKey,mark);
                runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,"Bookmark saved",Toast.LENGTH_SHORT).show();});
            }catch(Exception failure){
                runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,"Bookmark not saved. Check the original and retry.",Toast.LENGTH_SHORT).show();});
            }
        });
    }
    private void goToBookmark(NexusRegistry.Bookmark mark){
        if(!bookmarkSource()||!mark.available(mode,count))return;
        int chosen=mark.layout<0?layoutMode:NexusReaderPagePolicy.restoreLayout(mark.layout,landscape());
        if(chosen!=layoutMode){
            renderGeneration++;
            if(renderTask!=null)renderTask.cancel(true);
            if(prefetchTask!=null)prefetchTask.cancel(true);
            closeContinuous();layoutMode=chosen;
        }
        if(rasterContinuous()){
            requestedPage=mark.chapter;renderFailed=false;
            opening.setVisibility(View.VISIBLE);
            position.setText("Opening page "+(mark.chapter+1)+" / "+count);
            double relative=mark.layout>0?mark.fraction:-1;
            if(continuous==null)openContinuous(0,mark.anchor,relative);
            else continuous.jump(mark.chapter,mark.anchor,relative);
        }else{
            if(!rasterMode()){restoreChapter=mark.chapter;restoreFraction=mark.fraction;}
            display(mark.chapter);
        }
    }
    private void bookmarkDialog(){
        if(!bookmarkSource())return;
        work.execute(()->{
            try{
                verifyOriginalRevision();verifyPageScope();
                NexusRegistry registry=new NexusRegistry(this);
                NexusRegistry.Bookmark saved=readerBookmark(registry);
                NexusRegistry.Bookmark old=!archiveMemberRequested&&saved==null&&registeredSelection!=null?registry.bookmark(canonicalSha):null;
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing()||!bookmarkSource())return;
                    boolean available=saved!=null&&saved.available(mode,count);
                    boolean historical=old!=null&&old.available(mode,count);
                    android.app.AlertDialog.Builder d=new android.app.AlertDialog.Builder(this).setTitle("Reading bookmark")
                        .setMessage(saved==null?(historical?"An older edition bookmark is available. It isn’t saved for this copy.":"No saved bookmark for this copy."):!available?
                            "The saved bookmark does not match these pages.":
                            (mode==0?"Saved reading position ":"Saved page ")+(saved.chapter+1)+(saved.layout>0?" · Continuous":""))
                        .setPositiveButton("Save bookmark",(dialog,which)->saveVisibleBookmark())
                        .setNegativeButton("Close",null);
                    if(available)d.setNeutralButton("Go to bookmark",(dialog,which)->goToBookmark(saved));
                    else if(historical)d.setNeutralButton("View older position",(dialog,which)->goToBookmark(old));
                    d.show();
                });
            }catch(Exception failure){runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,"Bookmark unavailable",Toast.LENGTH_SHORT).show();});}
        });
    }
    private void markDisplayed(int index){
        if(readerClosed||index<0||index>=count)return;
        boolean first=current<0;
        current=index;requestedPage=index;renderFailed=false;
        opening.setVisibility(View.INVISIBLE);
        if(first)setReaderChrome(false);
        String label=mode==7?spreadsheetLabel(index):"";
        position.setText(mode==5&&!archiveFlat?(archiveFolder.isEmpty()?"/":archiveFolder):mode==0?"Last position · "+Math.min(100,Math.round((index+1)*100.0/count))+"%":
            (index+1)+" / "+count+(label.isBlank()?"":" · "+label));
        syncReadingSeek();
        if(readerRevision()!=null)
            getPreferences(Context.MODE_PRIVATE).edit().putInt(sourceKey,current).apply();
        scheduleReadingPosition();
    }
    private void scheduleReadingPosition(){
        if(progressPaused||readerClosed||current<0||current!=requestedPage||mode==5)return;
        if(pendingProgress!=null)progressHandler.removeCallbacks(pendingProgress);
        pendingProgress=()->{
            pendingProgress=null;
            if(!progressPaused&&!readerClosed&&current==requestedPage&&!renderFailed){
                captureReadingViewport();
                persistReadingPosition();
            }
        };
        progressHandler.postDelayed(pendingProgress,700L);
    }
    private boolean remainingScroll(){
        if(current!=count-1)return false;
        // A pending seek, a failed display or an unmeasured view is not
        // affirmative evidence that the final page was read to its edge.
        if(current!=requestedPage||renderFailed)return true;
        if(rasterContinuous())return continuous==null||!continuous.finalEdgeVisible();
        if(rasterMode())return false;
        if(htmlGeneration!=renderGeneration||restoreGeneration>=0||web.getVisibility()!=View.VISIBLE||
            web.getWidth()<=0||web.getHeight()<=0)return true;
        return web.canScrollVertically(1)||web.canScrollHorizontally(1);
    }
    private void persistReadingPosition(){
        if(NexusFileOpen.reviewInspection(this)||archiveMemberRequested||NexusArchiveMemberProvider.owns(this,source)||mode==5||mode==7||current<0||count<=0||(canonicalSha==null&&cloudRevision==null&&deviceRevision==null)||progressWriter.isShutdown())return;
        final int p=current,n=count;
        final boolean more=remainingScroll();
        final String mime=getIntent().getType(),title=heading.getText().toString();
        final String cloud=cloudRevision;final NexusDeviceRevision device=deviceRevision;final Uri admittedCloud=source;
        progressWriter.execute(()->{
            try{
                NexusRegistry registry=new NexusRegistry(getApplicationContext());
                if(canonicalSha!=null)registry.noteReadingProgress(canonicalSha,p,n,source,more);
                else if(cloud!=null)registry.noteCloudProgress(admittedCloud,mime,title,cloud,false,p,n,more);
                else if(device!=null)registry.noteDeviceProgress(source,mime,title,device.identity(),false,p,n,more);
            }catch(RuntimeException ignored){}
        });
    }
    private void updateLayoutControls(){
        getPreferences(Context.MODE_PRIVATE).edit().putInt(sourceKey+":layout",layoutMode).apply();
    }
    private void renderError(int index,int generation,String message){
        if(readerClosed||isDestroyed()||requestedPage!=index||renderGeneration!=generation)return;
        renderFailed=true;opening.setVisibility(View.INVISIBLE);setReaderChrome(true);
        position.setText(revisionGate.replaced()?"Original changed · Reopen the document":
            message+" · "+(index+1)+" / "+count+" · Reader menu to retry");
        syncReadingSeek();
    }
    private static String pageKey(int index,int viewportPixels,boolean horizontal){
        return index+":"+NexusReaderPagePolicy.viewportBucket(viewportPixels)+":"+horizontal;
    }

    /** Worker-only. A local receipt or pin has to remain locally available;
     * an explicit remote row must still belong to the authorized account.
     * Neither a second location of the same bytes nor a new name can
     * silently replace what was opened. This is not a network operation. */
    static NexusRegistry.Item registeredOriginal(Context context,Uri original,String sha)throws IOException{
        NexusRegistry.Item item=NexusLibraryProvider.selectedOriginal(context,original);
        if(!sha.equals(item.sha256)||item.locationId<=0||
            !Long.toString(item.locationId).equals(original.getQueryParameter("location")))
            throw new IOException("Selected original unavailable");
        if("cloud-verified".equals(item.sourceKind)&&!NexusLibraryProvider.retainedPin(context,original)){
            var location=new NexusRegistry(context).exactVerifiedCloudLocation(item);
            if(location==null||!com.openlocal.office.core.FgTeraboxClient.scopeActive(context,location.account))
                throw new IOException("Selected cloud original unavailable");
        }
        return item;
    }

    /** Already admitted identity; safe on the UI thread. A generated
     * output has private Reader state only, not a Library history entry. */
    private String readerRevision(){
        if(scopedCloud)return cloudRevision;
        if(canonicalSha!=null)return canonicalSha;
        NexusDeviceRevision device=deviceRevision;
        if(device!=null)return device.identity();
        NexusGeneratedWritingBinding writing=generatedWriting;
        return writing==null?null:writing.identity();
    }

    /** Worker-only; exact generated receipt and custody facts, no original read. */
    private NexusGeneratedWritingBinding observeGeneratedWriting(){
        try{
            return NexusGeneratedCloudResult.metadata(getApplicationContext(),source).writingReaderBinding();
        }catch(Exception unavailable){return null;}
    }

    /** Worker-only: never query a document provider from a frame or Compose cache lookup. */
    private void verifyOriginalRevision()throws IOException{
        revisionGate.verify(()->{
            if(scopedGeneratedWriting){
                var observed=observeGeneratedWriting();
                return observed==null?null:observed.identity();
            }
            if(canonicalSha!=null){
                try{return registeredOriginal(getApplicationContext(),source,canonicalSha).registeredSelectionKey();}
                catch(IOException|RuntimeException unavailable){return null;}
            }
            NexusDeviceRevision actual=NexusDeviceRevision.read(getApplicationContext(),source);
            return actual==null?null:actual.identity();
        });
    }

    private void verifyPageScope()throws IOException{
        if(readerClosed)throw new IOException("Reader closed");
        revisionGate.requireUnchanged();
        if(scopedCloud){
            com.openlocal.office.core.FgTeraboxDocumentsProvider.clientForUri(this,source);
        }
    }

    private Bitmap peekPage(int index,int viewportPixels,boolean horizontal){
        Bitmap bitmap=decodedPages.get(pageKey(index,viewportPixels,horizontal));
        return bitmap!=null&&!bitmap.isRecycled()?bitmap:null;
    }

    private Bitmap cachedPage(int index,int viewportPixels,boolean horizontal){
        // Reuse retained SAF and registered pages only on the decoder
        // worker after the grant, location and revision are rechecked.
        if(!revisionGate.allowsImmediateCache())return null;
        try{
            verifyPageScope();
            return peekPage(index,viewportPixels,horizontal);
        }catch(IOException unavailable){return null;}
    }

    private Bitmap decodePage(int index,int viewportPixels,boolean horizontal){
        boolean acquired=false;
        try{
            verifyPageScope();
            Bitmap ready=peekPage(index,viewportPixels,horizontal);
            if(ready!=null){verifyOriginalRevision();return ready;}
            pageDecode.lockInterruptibly();acquired=true;
            verifyPageScope();
            verifyOriginalRevision();
            ready=peekPage(index,viewportPixels,horizontal);
            if(ready!=null)return ready;
            Bitmap bitmap=decodeOriginalPage(index,NexusReaderPagePolicy.viewportBucket(viewportPixels),horizontal);
            boolean retained=false;
            try{
                verifyPageScope();
                verifyOriginalRevision();
                if(Thread.currentThread().isInterrupted())throw new InterruptedException("Page cancelled");
                pageAspects.putIfAbsent(index,bitmap.getWidth()/(float)Math.max(1,bitmap.getHeight()));
                decodedPages.put(pageKey(index,viewportPixels,horizontal),bitmap);
                retained=true;
                return bitmap;
            }finally{if(!retained)bitmap.recycle();}
        }catch(InterruptedException cancelled){
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("Page cancelled");
        }catch(IOException unavailable){throw new IllegalStateException("Page unavailable",unavailable);}
        finally{if(acquired)pageDecode.unlock();}
    }

    private Bitmap decodeOriginalPage(int index,int viewportPixels,boolean horizontal){
        try{
            if(mode==1){
                NexusPdfSession pdf=pdfSession.get();
                if(pdf==null)throw new IOException("PDF original session unavailable");
                NexusPdfSession.Rendered page=pdf.render(index,viewportPixels,horizontal);
                pageAspects.put(index,page.sourceWidth/(float)page.sourceHeight);
                return page.bitmap;
            }
            // ZIP member streams are not guaranteed mark/reset capable
            // beyond a small prefix (large EXIF/ICC metadata can exceed it).
            // Reopen the exact member for the second pass. RAR extraction
            // returns bounded bytes; reuse them rather than extracting twice.
            byte[] rarBytes=null;
            if(mode==6){
                NexusRarBook archive=rar;
                if(archive==null)throw new IOException("Archive unavailable");
                rarBytes=archive.page(index);
            }
            int[] dimensions=rasterBounds.get(index);
            if(dimensions==null){
                BitmapFactory.Options bounds=new BitmapFactory.Options();
                bounds.inJustDecodeBounds=true;
                try(InputStream input=openRasterMember(index,rarBytes)){
                    BitmapFactory.decodeStream(input,null,bounds);
                }
                if(bounds.outWidth<=0||bounds.outHeight<=0)throw new IOException("Invalid image page");
                dimensions=new int[]{bounds.outWidth,bounds.outHeight};
                rasterBounds.put(index,dimensions);
                pageAspects.put(index,dimensions[0]/(float)dimensions[1]);
            }
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Page cancelled");
            BitmapFactory.Options options=new BitmapFactory.Options();
            options.inScaled=false;
            options.inSampleSize=NexusReaderPagePolicy.sample(dimensions[0],dimensions[1],viewportPixels,horizontal);
            try(InputStream input=openRasterMember(index,rarBytes)){
                Bitmap bitmap=BitmapFactory.decodeStream(input,null,options);
                if(bitmap==null)throw new IOException("Page decode failed");
                try{
                    if(!NexusReaderPagePolicy.overviewFits(bitmap.getWidth(),bitmap.getHeight()))
                        throw new IOException("Image codec exceeded the reader’s page budget");
                    if(mode==2){
                        // BitmapFactory may stop before ZIP EOF; verify the
                        // actual complete selected image member before its
                        // decoded pixels are admitted to the display cache.
                        byte[] tail=new byte[65536];while(input.read(tail)!=-1){
                            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Page cancelled");
                        }
                    }
                    return bitmap;
                }catch(Exception failure){bitmap.recycle();throw failure;}
            }
        }catch(Exception|OutOfMemoryError failure){
            throw new IllegalStateException("Page unavailable",failure);
        }
    }

    private InputStream openRasterMember(int index,byte[] rarBytes)throws Exception{
        if(rarBytes!=null)return new ByteArrayInputStream(rarBytes);
        NexusZipBrowser archive=zipBrowser.get();
        if(archive==null)throw new IOException("Archive unavailable");
        return archive.imageStream(index);
    }

    /** Only when the sampled comic strip cannot fill the visible screen in
     * detail. Reopen the exact held member, never a thumbnail or another URI. */
    private NexusComicPageDetail openComicDetail(int index,int overviewCross,boolean horizontal)throws Exception{
        int[] bounds=rasterBounds.get(index);
        if(bounds==null||overviewCross>=(horizontal?bounds[1]:bounds[0]))return null;
        verifyPageScope();
        verifyOriginalRevision();
        final int comicMode=mode;
        if(comicMode!=2&&comicMode!=6)throw new IOException("Not an archive image");
        long length;
        InputStream input;
        if(comicMode==6){
            NexusRarBook archive=rar;
            if(archive==null)throw new IOException("Archive unavailable");
            byte[] bytes=archive.page(index);length=bytes.length;
            input=new ByteArrayInputStream(bytes);
        }else{
            NexusZipBrowser archive=zipBrowser.get();
            if(archive==null)throw new IOException("Archive unavailable");
            length=archive.imageLength(index);
            input=archive.imageStream(index);
        }
        return NexusComicPageDetail.open(getApplicationContext(),input,length,
            bounds[0],bounds[1],()->{
                verifyPageScope();
                verifyOriginalRevision();
            });
    }

    private void closeContinuous(){
        NexusContinuousReader old=continuous;
        continuous=null;
        if(old!=null)view.removeView(old.getView());
    }

    private void openContinuous(int offset){openContinuous(offset,Math.max(0,current>=0?current:requestedPage));}
    private void openContinuous(int offset,int anchor){openContinuous(offset,anchor,-1);}
    private void openContinuous(int offset,int anchor,double relative){
        closeContinuous();
        image.clearPageDetail();
        image.setVisibility(View.GONE);
        web.stopLoading();web.setVisibility(View.GONE);
        final boolean horizontal=layoutMode==2;
        final int generation=renderGeneration;
        NexusContinuousReader reader=new NexusContinuousReader(this,count,anchor,requestedPage,Math.max(0,offset),relative,horizontal,
            (index,viewport)->decodePage(index,viewport,horizontal),
            (index,viewport)->cachedPage(index,viewport,horizontal),
            index->pageAspects.getOrDefault(index,0f),
            mode==2||mode==6?this::openComicDetail:null,
            index->{
                if(!readerClosed&&!isDestroyed()&&layoutMode!=0&&renderGeneration==generation&&index>=0&&index<count&&
                    (index!=current||requestedPage!=index||opening.getVisibility()==View.VISIBLE))markDisplayed(index);
            },this::toggleReaderChrome,()->{if(!renderFailed)setReaderChrome(false);},
            ()->{if(!renderFailed&&layoutMode!=0&&generation==renderGeneration)scheduleReadingPosition();});
        continuous=reader;
        reader.setReadingActive(!progressPaused);
        view.addView(reader.getView(),view.indexOfChild(web),new LinearLayout.LayoutParams(-1,0,1));
    }

    private void switchLayout(int chosen){
        if(!ready||count<=0||!supportsContinuous()||chosen<0||chosen>2)return;
        if(chosen==layoutMode){updateLayoutControls();return;}
        int target=Math.max(0,current>=0?current:requestedPage);
        double textOffset=proseMode()?fraction():0;
        layoutMode=chosen;renderGeneration++;
        if(renderTask!=null)renderTask.cancel(true);
        if(prefetchTask!=null)prefetchTask.cancel(true);
        updateLayoutControls();
        if(proseMode()){
            closeContinuous();restoreChapter=target;restoreFraction=textOffset;display(target);return;
        }
        if(layoutMode==0){closeContinuous();display(target);return;}
        requestedPage=target;
        openContinuous(0,target);
    }
    private void display(int requested){
        if(!ready||count==0||requested<0||requested>=count||readerClosed||isDestroyed())return;
        if(!rasterContinuous()&&current>=0&&requestedPage==current&&!renderFailed&&htmlGeneration==renderGeneration&&web.getVisibility()==View.VISIBLE){
            // Preserve the last genuinely read offset if the next chapter
            // fails or the activity closes while its content is still pending.
            getPreferences(Context.MODE_PRIVATE).edit().putInt(sourceKey+":scroll-page",current)
                .putInt(sourceKey+":scroll-layout",layoutMode).putInt(sourceKey+":scroll-mode",mode)
                .putFloat(sourceKey+":scroll-fraction",(float)fraction()).remove(sourceKey+":raster-fraction").apply();
        }
        if(requested!=indexedChapter)matchFocusPending=false;
        web.setFindListener(null);web.clearMatches();
        requestedPage=requested;renderFailed=false;
        opening.setVisibility(View.VISIBLE);
        position.setText((mode==0?"Opening reading position":"Opening page "+(requested+1)+" / "+count)+
            (current>=0&&current!=requested?" · showing "+(current+1):""));
        if(rasterContinuous()){
            if(continuous!=null)continuous.jump(requested);
            return;
        }
        final int generation=++renderGeneration;
        // Keep the overview visible, but do not finish an old page's
        // high-resolution request while the next selection is opening.
        image.clearPageDetail();
        if(restoreChapter==requested&&restoreFraction>=0)restoreGeneration=generation;
        else{restoreChapter=-1;restoreFraction=-1;restoreGeneration=-1;}
        final int index=requested;
        final boolean horizontalProse=proseMode()&&layoutMode==2;
        if(renderTask!=null)renderTask.cancel(true);
        if(prefetchTask!=null)prefetchTask.cancel(true);
        final int viewport=Math.max(1,view.getWidth()>0?view.getWidth()-view.getPaddingLeft()-view.getPaddingRight():
            getResources().getDisplayMetrics().widthPixels);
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
                    return;
                }
                verifyOriginalRevision();
                if(mode==5){
                    StringBuilder listing=new StringBuilder("<html><meta name='viewport' content='width=device-width, initial-scale=1'><body style='padding:14px;font:16px sans-serif;overflow-wrap:anywhere;background:#0e1013;color:#f3f5f6'><style>a{color:#c2dfef}small{color:#bdc8d0}p{padding:10px 0;margin:0}</style>");
                    NexusZipBrowser archive=zipBrowser.get();
                    if(archive==null)throw new IOException("Archive directory unavailable");
                    if(!archiveFlat){
                        var rows=archive.directory(archiveFolder,archiveAfter,100);
                        archiveDirectoryRows=java.util.List.copyOf(rows);
                        if(!archiveHistory.isEmpty())listing.append("<p><a href='").append(archiveLink("archive_back","1",generation)).append("'>‹ Back</a></p>");
                        listing.append("<small>").append(safeHtml(archiveFolder.isEmpty()?"/":archiveFolder)).append("</small>");
                        if(rows.isEmpty())listing.append("<p>This folder is empty.</p>");
                        for(var row:rows){
                            if(row.folder()){
                                listing.append("<p><a href='").append(archiveLink("archive_folder",row.name(),generation)).append("'>◇ ")
                                    .append(safeHtml(row.name())).append("</a></p>");
                            }else{
                                java.util.zip.ZipEntry entry=archive.entry(row.ordinal());
                                NexusArchiveMemberText.Selection member=NexusArchiveMemberText.selection(row.ordinal(),entry);
                                listing.append("<p>");
                                if(member!=null||NexusArchiveMemberProvider.witness(row.ordinal(),entry)!=null)listing.append("<a href='https://fg-assets.invalid/?").append(ARCHIVE_MEMBER).append("=")
                                    .append(row.ordinal()).append("&amp;").append(ARCHIVE_GENERATION).append("=").append(generation)
                                    .append("&amp;").append(ARCHIVE_WITNESS).append("=").append(member!=null?member.witness():NexusArchiveMemberProvider.witness(row.ordinal(),entry)).append("'>");
                                listing.append(safeHtml(NexusArchiveInspection.literal(row.name())));
                                if(member!=null||NexusArchiveMemberProvider.witness(row.ordinal(),entry)!=null)listing.append("</a>");
                                listing.append("<br><small>").append(android.text.format.Formatter.formatFileSize(this,row.bytes())).append("</small></p>");
                            }
                        }
                        if(rows.size()==100)listing.append("<p><a href='").append(archiveLink("archive_after",rows.get(rows.size()-1).name(),generation)).append("'>Next</a></p>");
                    }else{
                    if(archive.files()==0)listing.append("<p>This archive is empty.</p>");
                    long ordinal=(long)index*100L+1L;
                    for(java.util.zip.ZipEntry entry:archive.files((long)index*100L,100)){
                        NexusArchiveMemberText.Selection member=NexusArchiveMemberText.selection(ordinal,entry);
                        listing.append("<p>");
                        if(member!=null||NexusArchiveMemberProvider.witness(ordinal,entry)!=null)listing.append("<a href='https://fg-assets.invalid/?").append(ARCHIVE_MEMBER).append("=")
                            .append(ordinal).append("&amp;").append(ARCHIVE_GENERATION).append("=").append(generation)
                            .append("&amp;").append(ARCHIVE_WITNESS).append("=").append(member!=null?member.witness():NexusArchiveMemberProvider.witness(ordinal,entry)).append("'>");
                        listing.append(safeHtml(NexusArchiveInspection.literal(entry.getName())));
                        if(member!=null||NexusArchiveMemberProvider.witness(ordinal,entry)!=null)listing.append("</a>");
                        listing.append("<br><small>").append(entry.getSize()).append(" bytes</small></p>");
                        ordinal=Math.addExact(ordinal,1L);
                    }
                    }
                    verifyOriginalRevision();verifyPageScope();
                    listing.append("</body></html>");
                    showHtml(listing.toString(),"https://fg-assets.invalid/",index,generation);
                } else if(mode==7){
                    NexusSpreadsheetReading opened=spreadsheet.get();if(opened==null)throw new IOException("Spreadsheet is closed");
                    NexusSpreadsheetTextIndex.Match focus=index==indexedChapter?indexedGridMatch:null;
                    String html=focus!=null&&opened instanceof NexusSpreadsheetStream exact?exact.html(index,focus.first()):opened.html(index);
                    sheetTabs=opened.sheetTabs();
                    verifyOriginalRevision();verifyPageScope();
                    showHtml(sheetNavigation(html,index,generation),"https://fg-assets.invalid/",index,generation);
                } else if(mode==4){
                    String page;NexusOfficeTextStream office=officeTextFlow.get();
                    if(office!=null){page=office.page(index);verifyOriginalRevision();verifyPageScope();}
                    else if(indexedDocument){
                        verifyOriginalRevision();verifyPageScope();
                        NexusRegistry.Item selected=NexusLibraryProvider.selectedOriginal(this,source);
                        if(selected==null||!canonicalSha.equals(selected.sha256))throw new IOException("Selected original changed");
                        page=new NexusBookIndex(this).completedDocumentPage(selected,count,index);
                    }
                    else if(indexedPlain){
                        var selected=NexusLibraryProvider.selectedOriginal(this,source);
                        var remote=indexedPlainRemote;
                        if(!canonicalSha.equals(selected.sha256)||(remote==null?
                            !new NexusRegistry(this).localPresent(selected):
                            selected.locationId!=indexedPlainLocation||
                                !samePlainCloud(remote,NexusCloudRetention.plainReaderCloudSource(this,selected))))
                            throw new IOException("The selected original is no longer available");
                        page=new NexusBookIndex(this).completedPlainPage(canonicalSha,indexedPlainLocation,count,index);
                    }else{
                        int start=index*NexusBookIndex.PLAIN_PAGE;
                        int end=Math.min(plainText.length(),start+NexusBookIndex.PLAIN_PAGE);
                        page=plainText.substring(NexusBookIndex.safePlainBoundary(plainText,start),
                            NexusBookIndex.safePlainBoundary(plainText,end));
                    }
                    boolean continuation=index==indexedChapter+1;
                    NexusBookIndex.Anchor boundary=index==indexedChapter||continuation?indexedMatch:null;
                    if(office!=null&&office.illustratedFictionBook()){
                        int[] mark=boundary!=null&&boundary.crossesSection()?NexusPlainBoundary.sectionRange(boundary,page,continuation):null;
                        if(boundary!=null&&boundary.crossesSection()&&mark==null)throw new IOException("Indexed FictionBook text changed");
                        String body=office.fictionBookMarkup(index,generation,mark);
                        verifyOriginalRevision();verifyPageScope();
                        showHtml(fictionBookReadingHtml(body,horizontalProse),"https://fg-assets.invalid/",index,generation);
                    }else showHtml(plainReadingHtml(page,boundary,continuation,horizontalProse),
                        "https://fg-assets.invalid/",index,generation);
                } else if(mode==3){
                    WordFlow opened=wordFlow.get();
                    if(opened instanceof PagedDocxPreview paged){
                        verifyOriginalRevision();verifyPageScope();
                        showStreamedWord(paged,index,generation,wordFocus);return;
                    }
                    JSONArray chunks=new JSONArray(opened==null?
                        RichDocxPreview.window(document,index*WORD_PAGE,WORD_PAGE):opened.window(index*WORD_PAGE,WORD_PAGE));
                    if(opened!=null){verifyOriginalRevision();verifyPageScope();}
                    if(chunks.length()!=Math.min(WORD_PAGE,wordBlocks-index*WORD_PAGE))
                        throw new IOException("Incomplete Word reading page");
                    StringBuilder html=new StringBuilder("<html><meta name='viewport' content='width=device-width, initial-scale=1'><style>body{background:#0e1013;color:#e5e9ec;font:17px/1.6 sans-serif;padding:18px}img{max-width:100%}table{max-width:100%;overflow:auto}</style>");
                    int focus=wordFocus;
                    if(focus>=0&&focus/WORD_PAGE==index)
                        html.append("<a href='#word-review'>Go to review block ").append(focus+1).append("</a>");
                    for(int i=0;i<chunks.length();i++){
                        JSONArray block=chunks.getJSONArray(i);
                        int ordinal=block.getInt(0);
                        if(ordinal!=index*WORD_PAGE+i)throw new IOException("Word block order changed");
                        if(ordinal==focus)html.append("<section id='word-review' style='background:#f6e7bd;border-left:4px solid #85520f;padding:0.2em 0.65em'>");
                        html.append(block.getString(1));
                        if(ordinal==focus)html.append("</section>");
                    }
                    html.append("</html>");
                    showHtml(html.toString(),"https://fg-assets.invalid/",index,generation);
                } else {
                    BookArchive opened=book;
                    if(opened==null)throw new IOException("EPUB unavailable");
                    if(opened.chapterBytes(index)>2L*1024*1024){
                        String base=opened.assetUrl(opened.chapterMember(index));
                        boolean fixed=opened.chapterFixedLayout(index);
                        String url=Uri.parse(base).buildUpon().appendQueryParameter("nexus_read",Integer.toString(generation)).build().toString();
                        NexusLargeEpubReader projection=NexusLargeEpubReader.prepare(this,opened,index,url,generation,
                            epubFlowStyle(fixed,horizontalProse),fixed,horizontalProse,()->readerClosed||renderGeneration!=generation);
                        showLargeEpub(projection,index,generation,fixed);
                    }else{
                        JSONObject chapter=opened.chapter(index);
                        String base=chapter.optString("base","https://fg-assets.invalid/");
                        boolean fixed=chapter.optBoolean("fixed_layout",false);
                        showHtml(epubReadingHtml(chapter.optString("html",""),base,fixed,horizontalProse),base,index,generation,fixed);
                    }
                }
            }catch(Exception|OutOfMemoryError e){
                if(Thread.currentThread().isInterrupted()||readerClosed)return;
                runOnUiThread(()->renderError(index,generation,"Page unavailable"));
            }
        });
    }

    private void showDecodedPage(Bitmap bitmap,int index,int generation,int viewport){
        if(readerClosed||isDestroyed()||requestedPage!=index||renderGeneration!=generation||layoutMode!=0)return;
        try{verifyPageScope();}catch(IOException unavailable){
            renderError(index,generation,"Source disconnected");return;
        }
        web.setVisibility(View.GONE);image.setVisibility(View.VISIBLE);
        image.showPage(bitmap,index,mode==2||mode==6?this::openComicDetail:null,detailRetry);
        markDisplayed(index);
        // Preload the immediate next and previous pages only after the
        // selected one is visible. Backward navigation reuses real pixels.
        // Foreground page changes cancel this low-priority worker.
        if(!prefetch.isShutdown()){
            prefetchTask=prefetch.submit(()->{
                for(int neighbor:new int[]{index+1,index-1}){
                    if(readerClosed||renderGeneration!=generation||Thread.currentThread().isInterrupted())return;
                    if(neighbor<0||neighbor>=count||cachedPage(neighbor,viewport,false)!=null)continue;
                    try{decodePage(neighbor,viewport,false);}
                    catch(Exception|OutOfMemoryError unavailable){if(Thread.currentThread().isInterrupted())return;}
                }
            });
        }
    }
    static String epubReadingHtml(String raw,String base,boolean fixed,boolean horizontal){
        org.jsoup.nodes.Document html=org.jsoup.Jsoup.parse(raw,base);
        html.select("script,iframe,frame,frameset,object,embed,base,meta[http-equiv=refresh]").remove();
        // Keep the publication's markup and package styles, but prevent
        // arbitrary network navigation, active resources and document scripts.
        html.head().prependElement("meta").attr("http-equiv","Content-Security-Policy")
            .attr("content","default-src 'none'; img-src https://fg-assets.invalid data:; "+
                "style-src 'unsafe-inline' https://fg-assets.invalid; font-src https://fg-assets.invalid; "+
                "script-src 'none'; frame-src 'none'; object-src 'none'; form-action 'none'");
        if(!fixed){
            html.select("meta[name=viewport]").remove();
            html.head().appendElement("meta").attr("name","viewport").attr("content","width=device-width, initial-scale=1");
            if(!horizontal){
                // Use the reader viewport for vertical reflow. Some EPUBs
                // suppress root scrolling with inline or package CSS.
                org.jsoup.nodes.Element root=html.selectFirst("html"),body=html.body();
                root.attr("style",root.attr("style")+";overflow-x:hidden!important;overflow-y:auto!important;");
                body.attr("style",body.attr("style")+";overflow:visible!important;");
            }
            html.head().appendElement("style").append(
                "html{width:100%!important;max-width:100%!important;overflow-x:hidden;background:#0e1013!important;color:#e5e9ec!important}"+
                "body p,body li,body blockquote,body h1,body h2,body h3{color:inherit!important}"+
                "body{box-sizing:border-box!important;width:auto!important;max-width:100%!important;"+
                "min-width:0!important;height:auto!important;min-height:0!important;margin:0!important;"+
                "background:#0e1013!important;color:#e5e9ec!important;font-family:Georgia,serif!important;"+
                "padding:1em!important;overflow-wrap:break-word;column-count:auto!important;"+
                "column-width:auto!important;line-height:1.55}"+
                "img,svg,video{max-width:100%!important;height:auto!important;object-fit:contain}"+
                "pre,table{max-width:100%;overflow:auto}"+
                "p,li,blockquote{max-width:100%;overflow-wrap:break-word}");
            if(horizontal)html.head().appendElement("style").append(HORIZONTAL_COLUMNS+
                "img,svg,video{max-width:100%!important;max-height:calc(100vh - 2em)!important;"+
                "height:auto!important;object-fit:contain;break-inside:avoid}"+
                "h1,h2,h3{break-after:avoid-column}");
        }
        return html.outerHtml();
    }
    private static String epubFlowStyle(boolean fixed,boolean horizontal){
        if(fixed)return "";
        String css="html{width:100%!important;max-width:100%!important;overflow-x:hidden;background:#0e1013!important;color:#e5e9ec!important}"+
                "body p,body li,body blockquote,body h1,body h2,body h3{color:inherit!important}"+
            "body{box-sizing:border-box!important;width:auto!important;max-width:100%!important;"+
            "min-width:0!important;height:auto!important;min-height:0!important;margin:0!important;"+
            "background:#0e1013!important;color:#e5e9ec!important;font-family:Georgia,serif!important;"+
                "padding:1em!important;overflow-wrap:break-word;column-count:auto!important;"+
            "column-width:auto!important;line-height:1.55}"+
            "img,svg,video{max-width:100%!important;height:auto!important;object-fit:contain}"+
            "pre,table{max-width:100%;overflow:auto}p,li,blockquote{max-width:100%;overflow-wrap:break-word}";
        return horizontal?css+HORIZONTAL_COLUMNS+"img,svg,video{max-width:100%!important;max-height:calc(100vh - 2em)!important;"+
            "height:auto!important;object-fit:contain;break-inside:avoid}h1,h2,h3{break-after:avoid-column}":css;
    }
    /** The ordinary Word visual page remains unchanged. A private streamed
     * HTML main frame removes the intermediate giant table JSON/string. */
    private void showStreamedWord(PagedDocxPreview projection,int index,int generation,int focus)throws IOException{
        verifyOriginalRevision();
        final String url="https://"+ASSET_HOST+projection.pagePath(index*WORD_PAGE,WORD_PAGE,focus,generation);
        runOnUiThread(()->{
            if(readerClosed||isDestroyed()||requestedPage!=index||renderGeneration!=generation||
                wordFlow.get()!=projection||focus!=wordFocus||rasterContinuous())return;
            closeLargeEpub();
            image.setVisibility(View.GONE);web.setVisibility(View.VISIBLE);fixedChapter=false;
            web.getSettings().setSupportZoom(!proseContinuous());
            web.getSettings().setBuiltInZoomControls(!proseContinuous());
            web.getSettings().setLoadWithOverviewMode(false);web.getSettings().setTextZoom(textScale);
            htmlIndex=index;htmlGeneration=generation;expectedHtmlUrl=url;
            web.loadUrl(url);
        });
    }
    private void showLargeEpub(NexusLargeEpubReader projection,int index,int generation,boolean fixed)throws IOException{
        try{verifyOriginalRevision();}catch(IOException issue){projection.close();throw issue;}
        runOnUiThread(()->{
            if(readerClosed||isDestroyed()||requestedPage!=index||renderGeneration!=generation||rasterContinuous()){
                projection.close();return;
            }
            closeLargeEpub();largeEpub.set(projection);
            image.setVisibility(View.GONE);web.setVisibility(View.VISIBLE);
            fixedChapter=fixed;
            web.getSettings().setSupportZoom(fixed||!proseContinuous());
            web.getSettings().setBuiltInZoomControls(fixed||!proseContinuous());
            web.getSettings().setLoadWithOverviewMode(fixed);web.getSettings().setTextZoom(fixed?100:textScale);
            htmlIndex=index;htmlGeneration=generation;expectedHtmlUrl=projection.url;
            web.loadUrl(expectedHtmlUrl);
        });
    }
    private void showHtml(String html,String base,int index,int generation)throws IOException{
        showHtml(html,base,index,generation,false);
    }
    private void showHtml(String html,String base,int index,int generation,boolean fixed)throws IOException{
        verifyOriginalRevision();
        runOnUiThread(()->{
            if(readerClosed||isDestroyed()||requestedPage!=index||renderGeneration!=generation||rasterContinuous())return;
            image.setVisibility(View.GONE);web.setVisibility(View.VISIBLE);
            fixedChapter=fixed;
            web.getSettings().setSupportZoom(fixed||!proseContinuous());
            web.getSettings().setBuiltInZoomControls(fixed||!proseContinuous());
            web.getSettings().setLoadWithOverviewMode(fixed);
            web.getSettings().setTextZoom(fixed?100:textScale);
            htmlIndex=index;htmlGeneration=generation;
            expectedHtmlUrl=Uri.parse(base).buildUpon().appendQueryParameter("nexus_read",Integer.toString(generation)).build().toString();
            closeLargeEpub();
            web.loadDataWithBaseURL(expectedHtmlUrl,html,"text/html","UTF-8",expectedHtmlUrl);
        });
    }
    private void captureReadingViewport(){
        saveSheetViewport();
        if(count>0&&current>=0&&sourceKey!=null&&readerRevision()!=null){
            if(continuous!=null){
                NexusContinuousReader.Anchor anchor=continuous.readingAnchor();
                if(anchor!=null)getPreferences(Context.MODE_PRIVATE).edit().putInt(sourceKey+":scroll-page",current)
                    .putInt(sourceKey+":scroll-layout",layoutMode).putInt(sourceKey+":scroll-mode",mode)
                    .putInt(sourceKey+":scroll-offset",anchor.getOffset()).putInt(sourceKey+":scroll-anchor",anchor.getIndex())
                    .putFloat(sourceKey+":raster-fraction",(float)anchor.getFraction()).apply();
            }else if(requestedPage==current&&!renderFailed&&restoreGeneration<0&&
                web.getVisibility()==View.VISIBLE&&htmlGeneration==renderGeneration){
                getPreferences(Context.MODE_PRIVATE).edit().putInt(sourceKey+":scroll-page",current)
                    .putInt(sourceKey+":scroll-layout",layoutMode).putInt(sourceKey+":scroll-mode",mode)
                    .putFloat(sourceKey+":scroll-fraction",(float)fraction()).remove(sourceKey+":raster-fraction").apply();
            }
        }
    }
    @Override protected void onResume(){
        super.onResume();
        if(readerClosed)return;
        progressPaused=false;
        if(image!=null)image.setReadingActive(true);
        if(continuous!=null)continuous.setReadingActive(true);
        if(textOpening!=null)textOpening.refresh(false);
        scheduleReadingPosition();
    }
    @Override protected void onPause(){
        progressPaused=true;
        if(image!=null)image.setReadingActive(false);
        if(continuous!=null)continuous.setReadingActive(false);
        if(findDialog!=null){findDialog.dismiss();findDialog=null;}
        if(textOpening!=null)textOpening.pause();
        if(pendingProgress!=null){progressHandler.removeCallbacks(pendingProgress);pendingProgress=null;}
        if(!readerClosed){
            captureReadingViewport();
            persistReadingPosition();
        }
        super.onPause();
    }
    @Override protected void onDestroy(){
        readerClosed=true;
        if(image!=null)image.clearPageDetail();
        if(contentsDialog!=null){contentsDialog.dismiss();contentsDialog=null;}
        if(findDialog!=null){findDialog.dismiss();findDialog=null;}
        if(textOpening!=null){textOpening.close();textOpening=null;}
        if(pdfPasswordDialog!=null)pdfPasswordDialog.dismiss();
        renderGeneration++;
        if(initializationTask!=null)initializationTask.cancel(true);
        if(renderTask!=null)renderTask.cancel(true);
        if(prefetchTask!=null)prefetchTask.cancel(true);
        if(pendingProgress!=null){progressHandler.removeCallbacks(pendingProgress);pendingProgress=null;}
        work.shutdownNow();prefetch.shutdownNow();progressWriter.shutdown();
        closeContinuous();
        decodedPages.evictAll();
        pageAspects.clear();rasterBounds.clear();
        if(web!=null){ReaderWebView previous=web;web=null;disposePreview(previous);}
        NexusPdfSession pdf=pdfSession.getAndSet(null);
        if(pdf!=null)try{pdf.close();}catch(Exception ignored){}
        closeWord();closeSpreadsheet();closeOfficeText();closeZip();closeLargeEpub();
        if(book!=null)try{book.close();}catch(Exception ignored){}
        if(rar!=null)try{rar.close();}catch(Exception ignored){}
        if(isFinishing()&&!isChangingConfigurations())NexusArchiveMemberProvider.release(this,source);
        super.onDestroy();
        // Outstanding progress writes must settle before automatic append
        // retirement is allowed to migrate this reader's state.
        new Thread(()->{try{while(!progressWriter.awaitTermination(1,TimeUnit.SECONDS)){} }
            catch(InterruptedException ignored){Thread.currentThread().interrupt();return;}
            BOOK_READER_ACTIVE.decrementAndGet();},"nexus-reader-state-release").start();
    }
}
