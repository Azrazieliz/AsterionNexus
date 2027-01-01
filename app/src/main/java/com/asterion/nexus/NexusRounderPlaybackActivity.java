package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.content.IntentCompat;
import com.openlocal.office.core.FgMediaPlayer;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class NexusRounderPlaybackActivity extends Activity {
    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE_EDITION_PLAYERS=new java.util.concurrent.atomic.AtomicInteger();
    static boolean editionPlayerActive(){return ACTIVE_EDITION_PLAYERS.get()!=0;}
    private FgMediaPlayer player;
    private List<NexusFileOpen.PlaybackItem> queue = List.of();
    private int index;
    private int anchorIndex;
    private String queueToken;
    private NexusCloudPlaybackCursor continuation;
    private final ExecutorService queueIO=Executors.newSingleThreadExecutor();
    private final ExecutorService progressIO=Executors.newSingleThreadExecutor();
    private NexusPlaybackHistory.Binding openedBinding;
    private int openingGeneration;
    // A missing grant/changed document can fail before the player and its
    // transport exist. Only this failed request may offer manual queue steps.
    private int unavailableGeneration=-1;
    private String openingRevision;
    private long openingPosition;
    private boolean openingRequested;
    private Future<?> pageWork;
    private Future<?> initialQueueWork;
    private Bundle initialQueueState;
    private AlertDialog pageDialog;
    private int pageGeneration;
    private boolean resumed;
    private String usageSession=NexusUsageEvidence.session();
    private boolean usageDeliberate;
    private boolean resumeAfterPause;
    private boolean pendingAdvance;
    private int pendingDirection;
    private boolean pendingShuffle;
    private long lastSavedOffset = -1L;
    private long lastSavedDuration = -1L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable checkpoint = new Runnable() {
        @Override public void run() {
            saveProgress();
            handler.postDelayed(this, 15000L);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if(state!=null){usageSession=state.getString("nexus-owner-usage-session",usageSession);
            usageDeliberate=state.getBoolean("nexus-owner-usage-deliberate",false);}
        else usageDeliberate=true;
        ACTIVE_EDITION_PLAYERS.incrementAndGet();
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        Intent intent = getIntent();
        Uri uri = intent.getData();
        String witness=intent.getStringExtra("queue_anchor_witness");
        if (uri == null && witness==null) {
            finish();
            return;
        }
        String label = intent.getStringExtra("title");
        String type = intent.getType();
        String selectedIdentity=intent.getStringExtra("playback_selected_identity");
        NexusFileOpen.PlaybackItem single = uri==null?null:new NexusFileOpen.PlaybackItem(
            uri, type == null ? "video/*" : type, label == null ? "Media" : label,
            selectedIdentity==null||selectedIdentity.isBlank()?uri.toString():selectedIdentity);
        String recordedToken=state!=null?state.getString("queue_token",intent.getStringExtra("playback_queue_token")):
            intent.getStringExtra("playback_queue_token");
        initialQueueState=state==null?null:new Bundle(state);
        android.widget.TextView preparing=new android.widget.TextView(this);
        preparing.setText("Reopening playback…");
        preparing.setTextColor(Color.WHITE);preparing.setBackgroundColor(Color.BLACK);
        preparing.setGravity(android.view.Gravity.CENTER);
        setContentView(preparing);
        android.content.Context app=getApplicationContext();
        initialQueueWork=queueIO.submit(()->{
            NexusPlaybackQueueStore.Snapshot loaded;
            try{
                loaded=single==null?
                    NexusPlaybackQueueStore.readByWitness(app,recordedToken,witness,intent.getIntExtra("playback_queue_anchor_index",-1)):
                    NexusPlaybackQueueStore.read(app,recordedToken,single);
            }catch(RuntimeException unavailable){
                // Even a failure resolving the private snapshot directory
                // must end the loading state. Witness-only intents fail closed.
                loaded=null;
            }
            final NexusPlaybackQueueStore.Snapshot snapshot=loaded;
            if(Thread.currentThread().isInterrupted())return;
            handler.post(()->{
                if(isDestroyed()||isFinishing())return;
                initialQueueWork=null;
                Bundle pending=initialQueueState;
                initialQueueState=null;
                if(single==null&&snapshot==null){
                    Toast.makeText(this,"Could not reopen the selected media. Return to its folder and retry.",Toast.LENGTH_LONG).show();
                    finish();return;
                }
                if(recordedToken!=null&&snapshot==null&&single!=null)
                    Toast.makeText(this,"The full folder queue is unavailable. Only nearby items can be reopened.",Toast.LENGTH_LONG).show();
                try{
                    NexusFileOpen.PlaybackItem expected=single!=null?single:snapshot.items().get(snapshot.index());
                    restoreQueue(intent,expected,pending,recordedToken,snapshot);
                }
                catch(RuntimeException unavailable){
                    Toast.makeText(this,"Playback metadata is unavailable. Return to its folder and retry.",Toast.LENGTH_LONG).show();finish();
                }
            });
        });
    }

    private void restoreQueue(Intent intent,NexusFileOpen.PlaybackItem single,Bundle state,String recordedToken,
                              NexusPlaybackQueueStore.Snapshot snapshot){
        queueToken=recordedToken;
        queue=snapshot!=null?snapshot.items():readQueue(intent,single);
        continuation=snapshot!=null?snapshot.continuation():null;
        if(snapshot==null)queueToken=null;
        int first=snapshot!=null?snapshot.index():intent.getIntExtra("playback_queue_index",0);
        anchorIndex=Math.max(0,Math.min(first,queue.size()-1));
        index=anchorIndex;
        boolean restored=false;
        if(state!=null){
            String currentWitness=state.getString("queue_witness");
            if(currentWitness!=null){
                int at=state.getInt("queue_position",-1);
                if(at<0||at>=queue.size()||!currentWitness.equals(NexusQueueParcel.witness(queue.get(at)))){
                    Toast.makeText(this,"This playback queue changed. Select the original again.",Toast.LENGTH_LONG).show();
                    finish();return;
                }
                index=at;restored=true;
            }
            String identity=state.getString("queue_identity");
            String savedUri=state.getString("queue_uri");
            if(currentWitness==null&&identity!=null&&savedUri!=null){
                int retained=NexusPlaybackQueueLedger.find(queue,savedUri,identity);
                if(retained>=0){index=retained;restored=true;}
                // Cache pressure may evict an extended queue between process
                // death and recreation. Never apply its offset to another file.
                if(!restored){
                    String savedMime=state.getString("queue_mime");
                    String savedName=state.getString("queue_name");
                    if(savedUri!=null&&savedMime!=null&&savedName!=null&&
                       (savedMime.startsWith("video/")||savedMime.startsWith("audio/"))){
                        Uri current=Uri.parse(savedUri);
                        if("content".equals(current.getScheme())){
                            queue=List.of(new NexusFileOpen.PlaybackItem(current,savedMime,savedName,identity));
                            index=anchorIndex=0;continuation=null;queueToken=null;restored=true;
                        }
                    }
                }
            }
            // Position alone cannot identify an item in a regenerated queue.
            // Legacy state without a source binding opens the original anchor
            // using its independently validated durable progress instead.
        }
        long position=restored?state.getLong("playback_position",-1L):intent.getLongExtra("nexus_position_ms",-1L);
        String savedRevision=restored?state.getString("playback_revision"):null;
        // An older bundle has no qualified revision. Use the validated
        // durable source record instead of replaying its unbound offset.
        if(restored&&savedRevision==null)position=-1L;
        if(restored&&savedRevision!=null&&state.getBoolean("pending_advance",false)){
            pendingAdvance=true;
            pendingDirection=state.getInt("pending_direction",1);
            pendingShuffle=state.getBoolean("pending_shuffle");
        }
        open(position,!pendingAdvance&&(!restored||state.getBoolean("playback_requested",true)),savedRevision);
    }

    private static List<NexusFileOpen.PlaybackItem> readQueue(Intent intent, NexusFileOpen.PlaybackItem single) {
        ArrayList<Uri> uris = IntentCompat.getParcelableArrayListExtra(intent, "playback_uris", Uri.class);
        ArrayList<String> types = intent.getStringArrayListExtra("playback_mimes");
        ArrayList<String> titles = intent.getStringArrayListExtra("playback_names");
        ArrayList<String> ids = intent.getStringArrayListExtra("playback_ids");
        if (uris == null || uris.isEmpty() || uris.size() > 49 || types == null || titles == null || ids == null ||
            types.size() != uris.size() || titles.size() != uris.size() || ids.size() != uris.size())
            return List.of(single);
        int chosen = intent.getIntExtra("playback_queue_index", -1);
        if (chosen < 0 || chosen >= uris.size() || !single.uri().equals(uris.get(chosen))) return List.of(single);
        if(intent.hasExtra("playback_selected_identity")&&!single.identity().equals(ids.get(chosen)))return List.of(single);
        ArrayList<NexusFileOpen.PlaybackItem> entries = new ArrayList<>(uris.size());
        for (int i = 0; i < uris.size(); i++) {
            Uri original = uris.get(i);
            String type = types.get(i);
            if (original == null || type == null || titles.get(i) == null || ids.get(i) == null ||
                (!type.startsWith("video/") && !type.startsWith("audio/"))) return List.of(single);
            entries.add(new NexusFileOpen.PlaybackItem(original, type, titles.get(i), ids.get(i)));
        }
        return entries;
    }

    private void open(long start) { open(start,true,null); }
    private void open(long start,boolean initiallyPlaying,String restoredRevision) {
        final NexusFileOpen.PlaybackItem item;
        try{item=queue.get(index);}
        catch(RuntimeException unavailable){
            Toast.makeText(this,"Playback queue metadata is unavailable. Return to its folder and retry.",Toast.LENGTH_LONG).show();
            finish();return;
        }
        if(item.mime().startsWith("audio/")&&!NexusFileOpen.reviewInspection(this)){
            final int request=++openingGeneration;
            final String prior=queueToken;
            final int selected=index;
            final List<NexusFileOpen.PlaybackItem> items=queue;
            final NexusCloudPlaybackCursor tail=continuation;
            queueIO.submit(()->{
                try{
                    String token=prior!=null?prior:NexusPlaybackQueueStore.writeSnapshot(getApplicationContext(),items,selected,tail);
                    handler.post(()->{
                        if(request!=openingGeneration||isFinishing()||isDestroyed())return;
                        try{
                            NexusAudioPlaybackService.open(this,token,selected,item,start,initiallyPlaying,restoredRevision,usageDeliberate);
                            startActivity(new Intent(this,NexusAudioPlaybackActivity.class));
                            finish();
                        }catch(RuntimeException failure){
                            Toast.makeText(this,"Could not start background audio. Reopen this file to retry.",Toast.LENGTH_LONG).show();
                            finish();
                        }
                    });
                }catch(Exception failure){
                    handler.post(()->{if(!isFinishing()&&!isDestroyed()){
                        Toast.makeText(this,"Could not retain the audio queue. Reopen the file to retry.",Toast.LENGTH_LONG).show();
                        finish();
                    }});
                }
            });
            return;
        }
        final int request=++openingGeneration;
        unavailableGeneration=-1;
        final long startedAt=android.os.SystemClock.elapsedRealtime();
        openingRevision=restoredRevision;openingPosition=start;openingRequested=initiallyPlaying;
        final android.content.Context app=getApplicationContext();
        lastSavedOffset=-1L;lastSavedDuration=-1L;openedBinding=null;player=null;
        android.widget.TextView loading=new android.widget.TextView(this);
        loading.setText("Opening original…");loading.setTextColor(Color.WHITE);
        loading.setBackgroundColor(Color.BLACK);loading.setGravity(android.view.Gravity.CENTER);
        setContentView(loading);
        // Serial ordering: the previous video's final checkpoint is saved
        // before any resume lookup for this exact source.
        progressIO.execute(()->{
            try{
                NexusPlaybackHistory.Opened opened=NexusPlaybackHistory.resolve(app,item,restoredRevision);
                var subtitles=com.openlocal.office.core.FgVideoSubtitles.discover(app,opened.playbackUri());
                handler.post(()->{
                    if(request!=openingGeneration||isFinishing()||isDestroyed())return;
                    openedBinding=opened.binding();
                    long offset=start>=0?start:opened.position();
                    resumeAfterPause=!resumed&&initiallyPlaying;
                    try{
                    player=new FgMediaPlayer(this,opened.playbackUri(),item.name(),!item.mime().startsWith("audio/"),
                        this::finish,hasQueueNavigation()?this::navigate:null,
                        NexusPlaybackHistory.archiveMember(this,opened.playbackUri())?null:()->{
                            if(request!=openingGeneration||player==null||!resumed||isFinishing()||isDestroyed())return;
                            var file=opened.info(item);
                            if(file==null){
                                Toast.makeText(this,"File actions need a verified original. Reopen this file from its folder.",
                                    Toast.LENGTH_LONG).show();
                                return;
                            }
                            NexusFileDetails.show(this,file.uri(),file.mime(),file.title());
                        },Math.max(0L,offset),
                        hasQueueNavigation()?this::continueAfterEnd:null,resumed&&initiallyPlaying,opened.deviceTracks(),subtitles);
                    player.includeSourceLookup(startedAt);
                    if(usageDeliberate)observeVideo("choose",opened.playbackUri(),-1L,-1L,false);
                    player.ownerPlaybackInteraction(action->{
                        if(request!=openingGeneration||player==null||!resumed)return;
                        usageDeliberate=true;
                        observeVideo(action,opened.playbackUri(),player.positionMs(),player.durationMs(),false);
                    });
                    if(item.mime().startsWith("audio/")){
                        final var binding=opened.binding();
                        player.audioAppearance(NexusViewRoles.CANVAS,NexusViewRoles.PANEL,NexusViewRoles.TEXT,
                            NexusViewRoles.MUTED,NexusViewRoles.ACCENT,metadata->{
                                if(request==openingGeneration&&binding!=null&&!isDestroyed()&&!isFinishing())
                                    NexusObservedAudio.observe(opened.playbackUri(),binding.kind(),binding.identity(),metadata);
                            });
                    }
                    setContentView(player.getView());
                    }catch(RuntimeException unavailable){
                        if(player!=null){player.close();player=null;}
                        showUnavailable(request,item,"Could not prepare playback",
                            "The player could not start. The original is unchanged.");
                        return;
                    }
                    if(resumed&&pendingAdvance)navigate(pendingDirection,pendingShuffle,true);
                });
            }catch(Exception failure){
                handler.post(()->{
                    if(request!=openingGeneration||isFinishing()||isDestroyed())return;
                    showUnavailable(request,item,"Could not open original",sourceAdvice(item,failure));
                });
            }
        });
    }

    private static String sourceAdvice(NexusFileOpen.PlaybackItem item,Exception failure){
        // Never put raw provider/permission exceptions (paths, account
        // details, document IDs) into the playback surface.
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(item.uri().getAuthority()))
            return "Check your TeraBox connection. If the file changed, reopen it from its folder.";
        if(failure instanceof SecurityException||item.identity().startsWith("device-revision:"))
            return "Check folder access. If the document changed, reopen it from its folder.";
        return "Check that the original is still available in Library, then retry.";
    }

    private void showUnavailable(int request,NexusFileOpen.PlaybackItem item,String heading,String reason){
        unavailableGeneration=request;
        if(openedBinding!=null)openingRevision=openedBinding.identity();
        openedBinding=null;
        ScrollView root=new ScrollView(this);
        root.setFillViewport(true);
        root.setBackgroundColor(NexusViewRoles.CANVAS);
        LinearLayout body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int edge=NexusViewRoles.dp(body,24);
        body.setPadding(edge,edge,edge,edge);
        root.addView(body,new ScrollView.LayoutParams(-1,-2));
        if(hasQueueNavigation())playbackLabel(body,"Item "+(index+1)+" of "+queue.size()+
            (continuation==null?"":" loaded"),13,NexusViewRoles.ACCENT);
        playbackLabel(body,heading,22,NexusViewRoles.TEXT);
        playbackLabel(body,item.name(),17,NexusViewRoles.TEXT);
        playbackLabel(body,reason,15,NexusViewRoles.MUTED);
        playbackAction(body,request,"Retry this item",this::retryCurrentItem);
        if(index+1<queue.size()||continuation!=null)
            playbackAction(body,request,"Next item",()->navigate(1,false));
        if(index>0)playbackAction(body,request,"Previous item",()->navigate(-1,false));
        playbackAction(body,request,"Close player",this::finish);
        NexusViewRoles.install(this,root);
    }

    record CurrentRetry(long position,boolean play,String revision){}
    static CurrentRetry currentRetry(long position,String revision,boolean play,boolean deferredAdvance){
        // A deferred automatic Next is a playback request, but "Retry this
        // item" chooses the current original rather than that navigation.
        return new CurrentRetry(position,play||deferredAdvance,revision);
    }

    private void retryCurrentItem(){
        CurrentRetry retry=currentRetry(openingPosition,openingRevision,openingRequested,pendingAdvance);
        pendingAdvance=false;
        pendingDirection=0;
        pendingShuffle=false;
        open(retry.position(),retry.play(),retry.revision());
    }

    private void playbackLabel(LinearLayout body,String text,float size,int ink){
        TextView label=new TextView(this);
        label.setText(text);label.setTextSize(size);label.setTextColor(ink);
        label.setPadding(0,0,0,NexusViewRoles.dp(body,10));
        label.setMaxLines(5);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body.addView(label,new LinearLayout.LayoutParams(-1,-2));
    }

    private void playbackAction(LinearLayout body,int request,String label,Runnable action){
        Button button=new Button(this);
        NexusViewRoles.action(button);
        button.setAllCaps(false);button.setText(label);
        button.setTextColor(NexusViewRoles.TEXT);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(NexusViewRoles.RAISED));
        button.setOnClickListener(v->{
            if(resumed&&!isFinishing()&&!isDestroyed()&&pageWork==null&&
                request==openingGeneration&&request==unavailableGeneration)action.run();
        });
        body.addView(button,new LinearLayout.LayoutParams(-1,-2));
    }

    private void continueAfterEnd(int direction,boolean shuffle){
        saveProgress();
        pendingAdvance=true;pendingDirection=direction;pendingShuffle=shuffle;
        if(resumed)navigate(direction,shuffle,true);
    }
    private void navigate(int direction, boolean shuffle) {
        pendingAdvance=false;
        navigate(direction,shuffle,false);
    }
    private boolean hasQueueNavigation(){return queue.size()>1||continuation!=null;}
    private void navigate(int direction, boolean shuffle,boolean completed) {
        if (isFinishing() || isDestroyed() || pageWork!=null) return;
        // Never skip an unavailable revision automatically. An explicit
        // neighbouring step reuses the same cursor and independent bind().
        if(player==null&&(unavailableGeneration!=openingGeneration||!resumed||
            completed||shuffle||(direction!=1&&direction!=-1)))return;
        if(completed&&!resumed)return;
        if(continuation!=null&&(shuffle||index+direction>=queue.size())){
            extendQueue(direction,shuffle,completed);
            return;
        }
        int destination=index+direction;
        if(shuffle&&queue.size()>1){
            destination=ThreadLocalRandom.current().nextInt(queue.size()-1);
            if(destination>=index)destination++;
        }else if(shuffle)destination=-1;
        if(destination<0||destination>=queue.size()){
            pendingAdvance=false;
            Toast.makeText(this,"End of this queue",Toast.LENGTH_SHORT).show();
            return;
        }
        if(destination==index){pendingAdvance=false;return;}
        pendingAdvance=false;
        saveProgress();
        if(player!=null)player.close();
        index = destination;
        usageDeliberate=!completed&&!shuffle;
        if(usageDeliberate)usageSession=NexusUsageEvidence.session();
        // Automatic continuation starts the next original at its beginning;
        // manual navigation retains the previously confirmed resume position.
        open(completed?0L:-1L);
    }

    private void extendQueue(int direction,boolean shuffle,boolean completed){
        final NexusCloudPlaybackCursor cursor=continuation;
        if(cursor==null)return;
        final List<NexusFileOpen.PlaybackItem> original=queue;
        final int anchor=anchorIndex,request=++pageGeneration;
        final String priorToken=queueToken;
        final android.content.Context app=getApplicationContext();
        pageDialog=new AlertDialog.Builder(this).setTitle(shuffle?"Finding media in this folder":"Loading next media")
            .setMessage("Reading folder metadata only. Originals are not downloaded.")
            .setNegativeButton("Stop",(dialog,which)->{pendingAdvance=false;cancelPages();}).create();
        pageDialog.setOnCancelListener(dialog->{pendingAdvance=false;cancelPages();});
        pageDialog.show();
        pageWork=queueIO.submit(()->{
            try{
                // New metadata is committed page-by-page to the same
                // immutable prefix. A process interruption never requires
                // rewriting or re-enumerating all listed originals.
                String workToken=priorToken;
                if(workToken==null||!NexusPlaybackQueueLedger.isPaged(original))
                    workToken=NexusPlaybackQueueStore.writeSnapshot(app,original,anchor,cursor);
                NexusPlaybackQueueStore.Snapshot state=NexusPlaybackQueueStore.current(app,workToken);
                int pages=0;
                while(state.continuation()!=null&&(shuffle||state.items().size()==original.size())){
                    if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
                    NexusCloudPlaybackCursor before=state.continuation();
                    NexusCloudPlaybackCursor.Page loaded=before.read(app);
                    state=NexusPlaybackQueueStore.extend(app,workToken,state.items().size(),before,loaded);
                    final int count=++pages,media=state.items().size();
                    if(count==1||count%4==0)handler.post(()->{
                        if(request==pageGeneration&&pageDialog!=null)
                            pageDialog.setMessage(count+" additional metadata pages · "+media+" media files");
                    });
                    // This is a cancellable work chunk, not a roster limit.
                    // Every page already has an independently durable tail.
                    if(pages>=128)break;
                }
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
                final List<NexusFileOpen.PlaybackItem> saved=state.items();
                final NexusCloudPlaybackCursor tail=state.continuation();
                final String token=workToken;
                handler.post(()->{
                    if(request!=pageGeneration||isDestroyed()||isFinishing())return;
                    finishPages();
                    queue=saved;continuation=tail;queueToken=token;
                    getIntent().putExtra("playback_queue_token",token);
                    if(!resumed)return;
                    // Continue automatically after each persisted chunk. The
                    // next dialog remains cancellable and the cursor is durable.
                    navigate(direction,shuffle,completed);
                });
            }catch(Exception failure){
                handler.post(()->{
                    if(request!=pageGeneration||isDestroyed()||isFinishing())return;
                    finishPages();
                    new AlertDialog.Builder(this).setTitle("Folder continuation unavailable")
                        .setMessage("Check the connection and available space. If this folder changed, reopen it to use the new order.")
                        .setNegativeButton("Close",(dialog,which)->pendingAdvance=false)
                        .setPositiveButton("Retry",(dialog,which)->navigate(direction,shuffle,completed))
                        .setOnCancelListener(dialog->pendingAdvance=false).show();
                });
            }
        });
    }
    private void finishPages(){
        pageWork=null;
        if(pageDialog!=null){pageDialog.dismiss();pageDialog=null;}
    }
    private void cancelPages(){
        pageGeneration++;
        if(pageWork!=null)pageWork.cancel(true);
        finishPages();
    }

    private void observeVideo(String action,Uri uri,long position,long duration,boolean playing){
        if(NexusFileOpen.reviewInspection(this)||!usageDeliberate||openedBinding==null||openedBinding.sessionOnly()||uri==null)return;
        NexusUsageEvidence.observe(getApplicationContext(),uri,null,"video",action,usageSession,position,duration,playing);
    }
    private void saveProgress() {
        if(NexusFileOpen.reviewInspection(this)||player==null||queue.isEmpty()||openedBinding==null||openedBinding.sessionOnly()||progressIO.isShutdown())return;
        long duration=player.durationMs(),position=player.checkpointPositionMs();
        if(duration<=0||position<0||position>duration)return;
        if(resumed&&usageDeliberate){
            Uri exact=openedBinding.resolvedCloudUri()!=null?openedBinding.resolvedCloudUri():queue.get(index).uri();
            if(player.completedPlayback())observeVideo("finish",exact,position,duration,false);
            else observeVideo("progress",exact,position,duration,player.actuallyPlaying());
        }
        long offset=player.completedPlayback()?0L:position;
        if(offset>=duration||(offset==lastSavedOffset&&duration==lastSavedDuration))return;
        final NexusFileOpen.PlaybackItem item=queue.get(index);
        final NexusPlaybackHistory.Binding binding=openedBinding;
        final String checkpointQueue=hasQueueNavigation()?queueToken:null;
        final int checkpointIndex=index;
        final int request=openingGeneration;
        final android.content.Context app=getApplicationContext();
        lastSavedOffset=offset;lastSavedDuration=duration;
        progressIO.execute(()->{
            try{
                NexusPlaybackHistory.save(app,item,binding,offset,duration);
                NexusPlaybackQueueStore.rememberHistory(app,checkpointQueue,checkpointIndex,item,binding);
            }
            catch(RuntimeException failure){
                handler.post(()->{
                    if(request==openingGeneration&&lastSavedOffset==offset&&lastSavedDuration==duration){
                        lastSavedOffset=-1L;lastSavedDuration=-1L;
                    }
                });
            }
        });
    }

    @Override public void onResume() {
        super.onResume();
        resumed=true;
        if(player!=null){
            player.resumeForeground(resumeAfterPause&&!pendingAdvance);
            if(pendingAdvance)navigate(pendingDirection,pendingShuffle,true);
        }
        resumeAfterPause=false;
        handler.removeCallbacks(checkpoint);
        handler.postDelayed(checkpoint, 15000L);
    }

    @Override public void onPause() {
        resumed=false;
        cancelPages();
        resumeAfterPause=player!=null&&player.playbackRequested();
        handler.removeCallbacks(checkpoint);
        saveProgress();
        if (player != null) player.pausePlayback();
        super.onPause();
    }

    @Override public void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("nexus-owner-usage-session",usageSession);
        state.putBoolean("nexus-owner-usage-deliberate",usageDeliberate);
        if(initialQueueWork!=null){
            if(initialQueueState!=null){
                Bundle preserved=new Bundle(initialQueueState);
                for(String key:new java.util.HashSet<>(preserved.keySet()))
                    if(!key.startsWith("queue_")&&!key.startsWith("pending_")&&!key.startsWith("playback_"))
                        preserved.remove(key);
                state.putAll(preserved);
            }
            // A new Activity without an earlier anchor will reopen its
            // original Intent; it must not save default offset or identity.
            return;
        }
        state.putInt("queue_position", index);
        int pendingMode=player==null?-1:player.pendingCompletionMode();
        boolean savedAdvance=pendingAdvance||(hasQueueNavigation()&&(pendingMode==0||pendingMode==2));
        state.putBoolean("pending_advance",savedAdvance);
        state.putInt("pending_direction",pendingAdvance?pendingDirection:pendingMode==2?0:1);
        state.putBoolean("pending_shuffle",pendingAdvance?pendingShuffle:pendingMode==2);
        if(queueToken!=null)state.putString("queue_token",queueToken);
        if(!queue.isEmpty()){
            NexusFileOpen.PlaybackItem current=queue.get(index);
            if(NexusQueueParcel.inline(current)){
                state.putString("queue_identity",current.identity());
                state.putString("queue_uri",current.uri().toString());
                state.putString("queue_mime",current.mime());
                state.putString("queue_name",current.name());
            }else state.putString("queue_witness",NexusQueueParcel.witness(current));
        }
        // Rotation may preserve the in-flight request as transient session
        // intent; the durable resume record above remains confirmed only.
        if(player!=null&&openedBinding!=null){
            state.putString("playback_revision",openedBinding.identity());
            state.putLong("playback_position",player.completedPlayback()?0L:player.requestedPositionMs());
            state.putBoolean("playback_requested",resumed?player.playbackRequested():resumeAfterPause);
        }else if(player==null){
            // Another rotation can interrupt source resolution itself. Preserve
            // the original validated request, never an unbound provisional offset.
            state.putBoolean("playback_requested",openingRequested);
            if(openingRevision!=null){
                state.putString("playback_revision",openingRevision);
                state.putLong("playback_position",openingPosition);
            }
        }
    }

    @Override public void onDestroy() {
        openingGeneration++;
        if(initialQueueWork!=null)initialQueueWork.cancel(true);
        initialQueueWork=null;initialQueueState=null;
        cancelPages();queueIO.shutdownNow();progressIO.shutdown();
        handler.removeCallbacks(checkpoint);
        if (player != null) player.close();
        if(isFinishing()&&!queue.isEmpty()){
            var item=queue.get(index);
            if(!item.mime().startsWith("audio/")&&NexusPlaybackHistory.archiveMember(this,item.uri()))
                NexusArchiveMemberProvider.release(this,item.uri());
        }
        super.onDestroy();
        new Thread(()->{try{while(!progressIO.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)){} }
            catch(InterruptedException ignored){Thread.currentThread().interrupt();return;}
            ACTIVE_EDITION_PLAYERS.decrementAndGet();},"nexus-playback-state-release").start();
    }
}
