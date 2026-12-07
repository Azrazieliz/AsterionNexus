package com.asterion.nexus;

import android.app.Activity;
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

public final class NexusRounderPlaybackActivity extends Activity {
    private FgMediaPlayer player;
    private List<NexusFileOpen.PlaybackItem> queue = List.of();
    private int index;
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
        NexusPlaybackQueueStore.Snapshot snapshot=NexusPlaybackQueueStore.read(this,
            intent.getStringExtra("playback_queue_token"),single);
        queue=snapshot!=null?snapshot.items():readQueue(intent,single);
        int first=snapshot!=null?snapshot.index():intent.getIntExtra("playback_queue_index",0);
        index=Math.max(0,Math.min(first,queue.size()-1));
        boolean restored=false;
        if(state!=null){
            String identity=state.getString("queue_identity");
            if(identity!=null){
                for(int i=0;i<queue.size();i++)if(identity.equals(queue.get(i).identity())){
                    index=i;restored=true;break;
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
        long offset = start >= 0 ? start : resumePosition(item);
        player = new FgMediaPlayer(this, item.uri(), item.name(), !item.mime().startsWith("audio/"),
            this::finish, queue.size() > 1 ? this::navigate : null,
            () -> NexusFileDetails.show(this, item.uri(), item.mime(), item.name()),Math.max(0L,offset),
            queue.size()>1?this::continueAfterEnd:null,initiallyPlaying);
        setContentView(player.getView());
    }

    private void continueAfterEnd(int direction,boolean shuffle){
        saveProgress();
        if(resumed)navigate(direction,shuffle,true);
    }
    private void navigate(int direction, boolean shuffle) {navigate(direction,shuffle,false);}
    private void navigate(int direction, boolean shuffle,boolean completed) {
        if (queue.size() <= 1 || isFinishing() || isDestroyed()) return;
        int destination = index + direction;
        if (shuffle) {
            destination = ThreadLocalRandom.current().nextInt(queue.size() - 1);
            if (destination >= index) destination++;
        }
        if (destination < 0 || destination >= queue.size()) {
            Toast.makeText(this, "End of this queue", Toast.LENGTH_SHORT).show();
            return;
        }
        saveProgress();
        player.close();
        index = destination;
        // Automatic continuation starts the next original at its beginning;
        // manual navigation retains the previously confirmed resume position.
        open(completed?0L:-1L);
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
        resumeAfterPause=player!=null&&player.playbackRequested();
        handler.removeCallbacks(checkpoint);
        saveProgress();
        if (player != null) player.pausePlayback();
        super.onPause();
    }

    @Override public void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("queue_position", index);
        if(!queue.isEmpty())state.putString("queue_identity",queue.get(index).identity());
        // Rotation may preserve the in-flight request as transient session
        // intent; the durable resume record above remains confirmed only.
        if(player!=null){
            state.putLong("playback_position",player.completedPlayback()?0L:player.requestedPositionMs());
            state.putBoolean("playback_requested",resumed?player.playbackRequested():resumeAfterPause);
        }
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(checkpoint);
        if (player != null) player.close();
        super.onDestroy();
    }
}
