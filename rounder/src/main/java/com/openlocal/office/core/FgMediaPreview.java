package com.openlocal.office.core;

import android.content.Context;
import android.net.Uri;
import android.view.TextureView;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** Muted inline playback from the same original source as the full player. */
@UnstableApi
public final class FgMediaPreview implements AutoCloseable {
    private final TextureView view;
    private final ExoPlayer player;
    private AutoCloseable audioSubscription;
    private boolean closed;
    private final android.os.Handler seekHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final FgSeekRequests seeks=new FgSeekRequests();
    private final Runnable commitSeek;

    public FgMediaPreview(Context context, Uri uri, Runnable ready, Runnable failed,
                          Consumer<Float> aspectRatio) {
        this(context,uri,ready,failed,aspectRatio,ignored->{});
    }

    public FgMediaPreview(Context context, Uri uri, Runnable ready, Runnable failed,
                          Consumer<Float> aspectRatio,LongConsumer timing) {
        view = new TextureView(context);
        view.setImportantForAccessibility(TextureView.IMPORTANT_FOR_ACCESSIBILITY_NO);
        player = new ExoPlayer.Builder(context)
            .setLoadControl(new DefaultLoadControl.Builder()
                .setBufferDurationsMs(2000, 6000, 550, 1200)
                .setTargetBufferBytes(FgAndroidPlaybackBudget.targetBytes(context,true))
                .setPrioritizeTimeOverSizeThresholds(false)
                .build())
            .build();
        commitSeek=()->{if(!closed&&seeks.pending())player.seekTo(seeks.consume());};
        try {
            player.setVideoTextureView(view);
            player.setVolume(0f);
            try{audioSubscription=FgApplicationAudio.observe(context,muted->{
                if(!closed)player.setVolume(FgApplicationAudio.volume(muted,true));
            });}catch(RuntimeException ignored){/* Inline playback remains silent. */}
            player.setAudioAttributes(AudioAttributes.DEFAULT, false);
            player.setRepeatMode(Player.REPEAT_MODE_ONE);
            player.addListener(new Player.Listener() {
                private void publishTime(){
                    if(closed||player.getPlaybackState()!=Player.STATE_READY||player.isCurrentMediaItemLive())return;
                    long value=player.getDuration();
                    if(value>0)timing.accept(value);
                }
                @Override public void onPlaybackStateChanged(int state) { if(state==Player.STATE_READY)publishTime(); }
                @Override public void onRenderedFirstFrame() { if(!closed){publishTime();ready.run();} }
                @Override public void onPlayerError(PlaybackException error) { if(!closed)failed.run(); }
                @Override public void onVideoSizeChanged(VideoSize size) {
                    if (!closed && size.width > 0 && size.height > 0)
                        aspectRatio.accept(size.width * size.pixelWidthHeightRatio / size.height);
                }
            });
            if(FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority()))
                player.setMediaSource(FgMediaPlayer.cloudMediaSource(context, uri));
            else
                player.setMediaItem(androidx.media3.common.MediaItem.fromUri(uri));
            player.prepare();
            player.play();
        } catch (RuntimeException | Error failure) {
            // Failed constructors never return a TextureView to Compose, so
            // there will be no onRelease callback for this decoder.
            close();
            throw failure;
        }
    }

    public TextureView getView() { return view; }
    public long positionMs() { return closed?-1L:player.getCurrentPosition(); }
    public void pause() { if(!closed)player.pause(); }
    public boolean playing(){return !closed&&player.getPlayWhenReady();}
    public void toggle(){if(!closed){if(player.getPlayWhenReady())player.pause();else player.play();}}
    public void seekRelative(long delta){
        if(closed)return;
        seekToPosition(seeks.targetOr(player.getCurrentPosition())+delta);
    }
    public void seekToPosition(long target){
        if(closed||!player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))return;
        seeks.offer(target,player.getDuration());
        seekHandler.removeCallbacks(commitSeek);seekHandler.postDelayed(commitSeek,90L);
    }

    @Override public void close() {
        if(closed)return;
        closed=true;seekHandler.removeCallbacks(commitSeek);seeks.clear();
        if(audioSubscription!=null){try{audioSubscription.close();}catch(Exception ignored){}audioSubscription=null;}
        try { player.clearVideoTextureView(view); } catch(RuntimeException ignored) { }
        finally { try { player.release(); } catch(RuntimeException ignored) { } }
    }
}
