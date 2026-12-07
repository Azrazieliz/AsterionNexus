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
import androidx.core.content.IntentCompat;
import com.openlocal.office.core.FgMediaPlayer;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.HashSet;

public final class NexusRounderPlaybackActivity extends Activity {
    private FgMediaPlayer player;
    private List<NexusFileOpen.PlaybackItem> queue = List.of();
    private int index;
    private int anchorIndex;
    private String queueToken;
    private NexusCloudPlaybackCursor continuation;
    private final ExecutorService queueIO=Executors.newSingleThreadExecutor();
    private final ExecutorService progressIO=Executors.newSingleThreadExecutor();
    private static final class OpenedRevision { volatile NexusDeviceRevision value; }
    private OpenedRevision openedRevision;
    private Future<?> pageWork;
    private AlertDialog pageDialog;
    private int pageGeneration;
    private boolean resumed;
    private boolean resumeAfterPause;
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
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        Intent intent = getIntent();
        Uri uri = intent.getData();
        if (uri == null) {
            finish();
            return;
        }
        String label = intent.getStringExtra("title");
        String type = intent.getType();
        String selectedIdentity=intent.getStringExtra("playback_selected_identity");
        NexusFileOpen.PlaybackItem single = new NexusFileOpen.PlaybackItem(
            uri, type == null ? "video/*" : type, label == null ? "Media" : label,
            selectedIdentity==null||selectedIdentity.isBlank()?uri.toString():selectedIdentity);
        queueToken=state!=null?state.getString("queue_token",intent.getStringExtra("playback_queue_token")):
            intent.getStringExtra("playback_queue_token");
        NexusPlaybackQueueStore.Snapshot snapshot=NexusPlaybackQueueStore.read(this,queueToken,single);
        queue=snapshot!=null?snapshot.items():readQueue(intent,single);
        continuation=snapshot!=null?snapshot.continuation():null;
        if(snapshot==null)queueToken=null;
        int first=snapshot!=null?snapshot.index():intent.getIntExtra("playback_queue_index",0);
        anchorIndex=Math.max(0,Math.min(first,queue.size()-1));
        index=anchorIndex;
        boolean restored=false;
        if(state!=null){
            String identity=state.getString("queue_identity");
            if(identity!=null){
                for(int i=0;i<queue.size();i++)if(identity.equals(queue.get(i).identity())){
                    index=i;restored=true;break;
                }
                // Cache pressure may evict an extended queue between process
                // death and recreation. Never apply its offset to another file.
                if(!restored){
                    String savedUri=state.getString("queue_uri");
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
            }else{
                int saved=state.getInt("queue_position",first);
                if(saved>=0&&saved<queue.size()){index=saved;restored=true;}
            }
        }
        long position=restored?state.getLong("playback_position",-1L):intent.getLongExtra("nexus_position_ms",-1L);
        open(position, !restored || state.getBoolean("playback_requested",true));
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

    private void open(long start) { open(start,true); }
    private void open(long start,boolean initiallyPlaying) {
        NexusFileOpen.PlaybackItem item = queue.get(index);
        lastSavedOffset = -1L;
        lastSavedDuration = -1L;
        OpenedRevision revision=new OpenedRevision();
        openedRevision=revision;
        if(retainedSha(item.uri())==null&&!FgTeraboxDocumentsProvider.AUTHORITY.equals(item.uri().getAuthority())){
            progressIO.execute(()->revision.value=NexusDeviceRevision.read(getApplicationContext(),item.uri()));
        }
        long offset = start >= 0 ? start : resumePosition(item);
        player = new FgMediaPlayer(this, item.uri(), item.name(), !item.mime().startsWith("audio/"),
            this::finish, hasQueueNavigation() ? this::navigate : null,
            () -> NexusFileDetails.show(this, item.uri(), item.mime(), item.name()),Math.max(0L,offset),
            hasQueueNavigation()?this::continueAfterEnd:null,initiallyPlaying);
        setContentView(player.getView());
    }

    private void continueAfterEnd(int direction,boolean shuffle){
        saveProgress();
        if(resumed)navigate(direction,shuffle,true);
    }
    private void navigate(int direction, boolean shuffle) {navigate(direction,shuffle,false);}
    private boolean hasQueueNavigation(){return queue.size()>1||continuation!=null;}
    private void navigate(int direction, boolean shuffle,boolean completed) {
        if (isFinishing() || isDestroyed() || pageWork!=null) return;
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
            Toast.makeText(this,"End of this queue",Toast.LENGTH_SHORT).show();
            return;
        }
        if(destination==index)return;
        saveProgress();
        player.close();
        index = destination;
        // Automatic continuation starts the next original at its beginning;
        // manual navigation retains the previously confirmed resume position.
        open(completed?0L:-1L);
    }

    private void extendQueue(int direction,boolean shuffle,boolean completed){
        final NexusCloudPlaybackCursor cursor=continuation;
        if(cursor==null)return;
        final List<NexusFileOpen.PlaybackItem> original=queue;
        final int anchor=anchorIndex,request=++pageGeneration;
        final android.content.Context app=getApplicationContext();
        pageDialog=new AlertDialog.Builder(this).setTitle(shuffle?"Finding media in this folder":"Loading next media")
            .setMessage("Reading folder metadata only. Originals are not downloaded.")
            .setNegativeButton("Stop",(dialog,which)->cancelPages()).create();
        pageDialog.setOnCancelListener(dialog->cancelPages());
        pageDialog.show();
        pageWork=queueIO.submit(()->{
            try{
                ArrayList<NexusFileOpen.PlaybackItem> extended=new ArrayList<>(original);
                HashSet<String> seen=new HashSet<>();
                for(NexusFileOpen.PlaybackItem entry:original)seen.add(NexusCloudPlaybackCursor.pathKey(entry.uri()));
                NexusCloudPlaybackCursor next=cursor;
                int pages=0;
                while(next!=null&&(shuffle||extended.size()==original.size())){
                    if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
                    NexusCloudPlaybackCursor.Page loaded=next.read(app);
                    for(NexusFileOpen.PlaybackItem entry:loaded.getItems()){
                        if(!seen.add(NexusCloudPlaybackCursor.pathKey(entry.uri())))
                            throw new java.io.IOException("Folder listing changed; reopen the folder to preserve playback order");
                        extended.add(entry);
                    }
                    next=loaded.getNext();
                    final int count=++pages,media=extended.size();
                    if(count==1||count%4==0)handler.post(()->{
                        if(request==pageGeneration&&pageDialog!=null)
                            pageDialog.setMessage(count+" additional metadata pages · "+media+" media files");
                    });
                    // A finite cancellable chunk keeps a pathological catalogue
                    // from monopolizing a worker. Persist the exact next cursor.
                    if(pages>=128)break;
                }
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
                final List<NexusFileOpen.PlaybackItem> saved=List.copyOf(extended);
                final NexusCloudPlaybackCursor tail=next;
                final String token=NexusPlaybackQueueStore.writeSnapshot(app,saved,anchor,tail);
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
                        .setMessage(failure.getMessage()==null?"Could not read the next page":failure.getMessage())
                        .setNegativeButton("Close",null).setPositiveButton("Retry",(dialog,which)->
                            navigate(direction,shuffle,completed)).show();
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

    private String retainedSha(Uri uri) {
        if (!(getPackageName() + ".library").equals(uri.getAuthority()) || uri.getPathSegments().size() != 2 ||
            !"original".equals(uri.getPathSegments().get(0))) return null;
        String key = uri.getLastPathSegment();
        return key != null && key.matches("[0-9a-f]{64}") ? key : null;
    }

    private long resumePosition(NexusFileOpen.PlaybackItem item) {
        String sha = retainedSha(item.uri());
        try {
            NexusRegistry registry = new NexusRegistry(this);
            if (sha != null) return Math.max(0L, registry.playbackPosition(sha));
            if (FgTeraboxDocumentsProvider.AUTHORITY.equals(item.uri().getAuthority())) {
                long position = registry.cloudPlaybackPosition(item.uri(), item.identity());
                if (position >= 0L) return position;
            }
        } catch (RuntimeException unavailable) {
            // Legacy URI progress remains available during database recovery.
        }
        return getSharedPreferences("nexus_reader_playback", MODE_PRIVATE)
            .getLong(NexusOriginalStore.sourceKey(item.identity()), 0L);
    }

    private void saveProgress() {
        if (player == null || queue.isEmpty()) return;
        long duration = player.durationMs(), position = player.checkpointPositionMs();
        if (duration <= 0 || position < 0 || position > duration) return;
        long offset = player.completedPlayback() ? 0L : position;
        if (offset == lastSavedOffset && duration == lastSavedDuration) return;
        NexusFileOpen.PlaybackItem item = queue.get(index);
        String sha = retainedSha(item.uri());
        try {
            NexusRegistry registry = new NexusRegistry(this);
            if (sha != null) {
                registry.notePlaybackProgress(sha, offset, duration);
                lastSavedOffset=offset;lastSavedDuration=duration;
                return;
            }
            if (FgTeraboxDocumentsProvider.AUTHORITY.equals(item.uri().getAuthority()))
                registry.noteCloudProgress(item.uri(), item.mime(), item.name(), item.identity(), true, offset, duration);
        } catch (RuntimeException unavailable) {
            // Keep playback usable during database recovery.
        }
        if(sha==null&&!FgTeraboxDocumentsProvider.AUTHORITY.equals(item.uri().getAuthority())){
            final OpenedRevision revision=openedRevision;
            final android.content.Context app=getApplicationContext();
            // The serial writer follows the opening revision lookup and
            // cannot accidentally attribute this checkpoint to another file.
            if(revision!=null&&offset<duration&&!progressIO.isShutdown())progressIO.execute(()->{
                NexusDeviceRevision value=revision.value;
                if(value!=null)try{
                    new NexusRegistry(app).noteDeviceProgress(item.uri(),item.mime(),item.name(),value.identity(),true,offset,duration);
                }catch(RuntimeException ignored){}
            });
        }
        getSharedPreferences("nexus_reader_playback", MODE_PRIVATE).edit()
            .putLong(NexusOriginalStore.sourceKey(item.identity()), offset).apply();
        lastSavedOffset=offset;lastSavedDuration=duration;
    }

    @Override public void onResume() {
        super.onResume();
        resumed=true;
        if(resumeAfterPause&&player!=null)player.resumePlayback();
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
        state.putInt("queue_position", index);
        if(queueToken!=null)state.putString("queue_token",queueToken);
        if(!queue.isEmpty()){
            NexusFileOpen.PlaybackItem current=queue.get(index);
            state.putString("queue_identity",current.identity());
            state.putString("queue_uri",current.uri().toString());
            state.putString("queue_mime",current.mime());
            state.putString("queue_name",current.name());
        }
        // Rotation may preserve the in-flight request as transient session
        // intent; the durable resume record above remains confirmed only.
        if(player!=null){
            state.putLong("playback_position",player.completedPlayback()?0L:player.requestedPositionMs());
            state.putBoolean("playback_requested",resumed?player.playbackRequested():resumeAfterPause);
        }
    }

    @Override public void onDestroy() {
        cancelPages();queueIO.shutdownNow();progressIO.shutdown();
        handler.removeCallbacks(checkpoint);
        if (player != null) player.close();
        super.onDestroy();
    }
}
