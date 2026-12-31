package com.asterion.nexus;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import com.openlocal.office.core.FgActiveOriginalUse;
import com.openlocal.office.core.FgApplicationAudio;
import com.openlocal.office.core.FgMediaPlayer;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.ThreadLocalRandom;

/** Owns audio transport independently of Activity lifetime. Only verified queue
 * metadata and the revision-bound progress record persist, never originals. */
public final class NexusAudioPlaybackService extends Service {
    private static final String CHANNEL="nexus-audio", OPEN="audio.open", STOP="audio.stop";
    private static final int NOTICE=3817;
    private static volatile NexusAudioPlaybackService live;
    static NexusAudioPlaybackService live(){return live!=null&&live.selected!=null?live:null;}
    static record Live(String identity,String title,String artist,long position,long duration,Bitmap artwork,boolean playing){}
    static Live snapshot(){
        var service=live();
        return service==null?null:new Live(service.audioKey(),service.title,service.music()?service.artist:"",
            service.position(),service.duration(),service.artwork,service.playing());
    }
    private String audioKey(){
        if(selected==null)return "";
        String key=com.openlocal.office.core.FgVideoTiming.cloudKey(selected.uri());
        if(key!=null)return "track:"+key;
        if(binding!=null&&"local".equals(binding.kind())){
            String location=selected.uri().getQueryParameter("location");
            if(location!=null)return "track:"+location+":"+binding.identity();
        }
        return selected.identity();
    }
    static void activeToggle(){var s=live();if(s!=null){if(s.playing())s.pause();else s.play();}}
    static void activeNext(){var s=live();if(s!=null)s.next();}
    static void activeSeek(long millis){var s=live();if(s!=null)s.seek(millis);}
    private static final String PREF="nexus-audio-current";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final IBinder binder=new LocalBinder();
    private MediaSession session;
    private ExoPlayer player;
    private FgActiveOriginalUse.Lease lease;
    private NexusPlaybackHistory.Binding binding;
    private NexusPlaybackHistory.Info openedInfo;
    private AutoCloseable audioPolicy;
    private boolean appMuted=true;
    private NexusFileOpen.PlaybackItem selected;
    private List<NexusFileOpen.PlaybackItem> queue=List.of();
    private NexusCloudPlaybackCursor cursor;
    private String token, title="Audio", artist="", error="";
    private Bitmap artwork;
    private int index=-1, generation;
    private long savedPosition=-1,savedDuration=-1;
    private boolean repeat,shuffle,busy,foreground,requested;
    private boolean usageDeliberate;
    private String usageSession=NexusUsageEvidence.session();
    private final Runnable checkpoint=new Runnable(){public void run(){save(false);main.postDelayed(this,15000L);}};
    public final class LocalBinder extends Binder { NexusAudioPlaybackService service(){return NexusAudioPlaybackService.this;} }

    static void open(Context c,String token,int index,NexusFileOpen.PlaybackItem item,long position,boolean play,String revision,boolean deliberate){
        Intent i=new Intent(c,NexusAudioPlaybackService.class).setAction(OPEN)
            .putExtra("token",token).putExtra("index",index).putExtra("witness",NexusQueueParcel.witness(item))
            .putExtra("position",position).putExtra("play",play).putExtra("revision",revision).putExtra("usage_deliberate",deliberate);
        androidx.core.content.ContextCompat.startForegroundService(c,i);
    }
    void restore(){
        if(selected!=null||busy)return;
        var p=getSharedPreferences(PREF,MODE_PRIVATE);
        String t=p.getString("token",null),w=p.getString("witness",null);
        if(t!=null&&w!=null)androidx.core.content.ContextCompat.startForegroundService(this,
            new Intent(this,getClass()).setAction(OPEN).putExtra("token",t).putExtra("witness",w)
            .putExtra("index",p.getInt("index",-1)).putExtra("position",-1L).putExtra("play",false));
    }
    @Override public IBinder onBind(Intent intent){return binder;}
    @Override public void onCreate(){
        super.onCreate();live=this;
        int savedMode=getSharedPreferences("nexus_playback_mode",MODE_PRIVATE).getInt("mode",0);
        repeat=savedMode==1;shuffle=savedMode==2;
        var nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"Audio playback",NotificationManager.IMPORTANCE_LOW));
        session=new MediaSession(this,"NexusAudio");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS|MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback(){
            @Override public void onPlay(){play();}
            @Override public void onPause(){pause();}
            @Override public void onSkipToNext(){navigate(1,false);}
            @Override public void onSkipToPrevious(){navigate(-1,false);}
            @Override public void onSeekTo(long ms){seek(ms);}
            @Override public void onStop(){stopPlayback();}
        },main);
        session.setSessionActivity(PendingIntent.getActivity(this,0,new Intent(this,NexusAudioPlaybackActivity.class),
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));
        session.setActive(true);
        main.postDelayed(checkpoint,15000L);
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent==null)return START_NOT_STICKY;
        String action=intent.getAction();
        if(OPEN.equals(action)){
            foreground=true;session.setActive(true);
            startForeground(NOTICE,notice());
            if(!busy&&selected!=null&&java.util.Objects.equals(token,intent.getStringExtra("token"))&&
                index==intent.getIntExtra("index",-1)&&NexusQueueParcel.witness(selected).equals(intent.getStringExtra("witness"))){
                if(intent.getBooleanExtra("play",true)){
                    if(intent.getBooleanExtra("usage_deliberate",false))play();
                    else {requested=true;if(player!=null)player.play();publish();}
                }
                return START_NOT_STICKY;
            }
            save(false);disposePlayer();releaseArchiveSelection();
            usageDeliberate=intent.getBooleanExtra("usage_deliberate",false);usageSession=NexusUsageEvidence.session();
            selected=null;queue=List.of();cursor=null;index=-1;token=null;title="Opening audio";artist="";artwork=null;error="";busy=true;
            int request=++generation;
            String incoming=intent.getStringExtra("token"),w=intent.getStringExtra("witness");
            int at=intent.getIntExtra("index",-1);
            long start=intent.getLongExtra("position",-1L);
            boolean play=intent.getBooleanExtra("play",true);requested=play;
            String revision=intent.getStringExtra("revision");
            publish();
            io.execute(()->{
                try{
                    var snapshot=NexusPlaybackQueueStore.readByWitness(getApplicationContext(),incoming,w,at);
                    if(snapshot==null||at<0||at>=snapshot.items().size()||!snapshot.items().get(at).mime().startsWith("audio/"))
                        throw new IllegalStateException();
                    main.post(()->{if(request==generation){
                        queue=snapshot.items();cursor=snapshot.continuation();token=incoming;
                        load(at,start,requested,revision);
                    }});
                }catch(Exception failure){main.post(()->{if(request==generation)fail("Audio queue unavailable. Reopen from Gallery.");});}
            });
        }else if(STOP.equals(action))stopPlayback();
        else if("audio.play".equals(action))play();
        else if("audio.pause".equals(action))pause();
        else if("audio.next".equals(action))navigate(1,false);
        else if("audio.previous".equals(action))navigate(-1,false);
        return START_NOT_STICKY;
    }
    private void load(int at,long start,boolean auto,String revision){load(at,start,auto,revision,usageDeliberate,false);}
    private void load(int at,long start,boolean auto,String revision,boolean deliberate,boolean newSession){
        save(false);disposePlayer();
        usageDeliberate=deliberate;if(newSession)usageSession=NexusUsageEvidence.session();
        index=at;selected=queue.get(at);title=selected.name();artist="";artwork=null;error="";busy=true;requested=auto;
        savedPosition=-1;savedDuration=-1;
        final NexusFileOpen.PlaybackItem item=selected;
        final int request=++generation;
        publish();
        io.execute(()->{
            FgActiveOriginalUse.Lease active=null;
            try{
                var opened=NexusPlaybackHistory.resolve(getApplicationContext(),item,revision);
                Uri source=opened.playbackUri();
                boolean cloud=FgTeraboxDocumentsProvider.AUTHORITY.equals(source.getAuthority());
                if(cloud){
                    Uri current=FgTeraboxDocumentsProvider.currentExactReadUri(this,source);
                    var file=FgTeraboxDocumentsProvider.scopedFile(current);
                    var exact=FgTeraboxDocumentsProvider.revisionForUri(current);
                    active=FgActiveOriginalUse.read(this,file.scope,file.path,exact==null?0L:exact.objectId);
                }
                final FgActiveOriginalUse.Lease admitted=active;
                main.post(()->{
                    if(request!=generation){if(admitted!=null)admitted.close();return;}
                    lease=admitted;binding=opened.binding();openedInfo=opened.info(item);
                    if(usageDeliberate)observeAudio("choose",-1L,-1L,false);
                    try{
                        player=new ExoPlayer.Builder(this).build();
                        // Retain the existing application-wide audio policy,
                        // including changes made on another Nexus screen.
                        player.setVolume(0f);
                        try{
                            audioPolicy=FgApplicationAudio.observe(this,muted->{
                                appMuted=muted;
                                if(player!=null&&request==generation)player.setVolume(FgApplicationAudio.volume(muted,false));
                                publish();
                            });
                        }catch(RuntimeException unavailable){appMuted=true;}
                        player.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),true);
                        player.setHandleAudioBecomingNoisy(true);
                        player.setWakeMode(C.WAKE_MODE_NETWORK);
                        player.addListener(new Player.Listener(){
                            @Override public void onEvents(Player p,Player.Events events){if(request==generation)publish();}
                            @Override public void onMediaMetadataChanged(androidx.media3.common.MediaMetadata metadata){
                                if(request!=generation)return;
                                if(metadata.title!=null)title=metadata.title.toString();
                                if(metadata.artist!=null)artist=metadata.artist.toString();
                                if(metadata.artworkData!=null){
                                    var opts=new android.graphics.BitmapFactory.Options();opts.inJustDecodeBounds=true;
                                    android.graphics.BitmapFactory.decodeByteArray(metadata.artworkData,0,metadata.artworkData.length,opts);
                                    opts.inJustDecodeBounds=false;opts.inSampleSize=Math.max(1,Math.max(opts.outWidth,opts.outHeight)/512);
                                    artwork=android.graphics.BitmapFactory.decodeByteArray(metadata.artworkData,0,metadata.artworkData.length,opts);
                                }
                                if(opened.binding()!=null&&!archiveMember())NexusObservedAudio.observe(source,opened.binding().kind(),opened.binding().identity(),
                                    new FgMediaPlayer.AudioObservation(title,artist,
                                        metadata.albumTitle==null?"":metadata.albumTitle.toString(),duration(),artwork));
                                publish();
                            }
                            @Override public void onPlaybackStateChanged(int state){
                                if(request!=generation)return;
                                if(state==Player.STATE_ENDED){save(true);if(repeat){player.seekTo(0);player.play();}else navigate(1,true);}
                            }
                            @Override public void onPlayerError(PlaybackException ex){main.post(()->{if(request==generation)fail("Audio unavailable. Check connection and retry.");});}
                        });
                        long offset=start>=0?start:opened.position();
                        if(cloud)player.setMediaSource(FgMediaPlayer.cloudMediaSource(this,source),Math.max(0,offset));
                        else player.setMediaItem(MediaItem.fromUri(source),Math.max(0,offset));
                        busy=false;player.prepare();player.setPlayWhenReady(requested);
                        getSharedPreferences(PREF,MODE_PRIVATE).edit().putString("token",token).putInt("index",index)
                            .putString("witness",NexusQueueParcel.witness(item)).apply();
                        publish();
                    }catch(RuntimeException unavailable){fail("Could not prepare audio. Retry from Gallery.");}
                });
            }catch(Exception ex){if(active!=null)active.close();main.post(()->{if(request==generation)fail("Original unavailable. Check connection and retry.");});}
        });
    }
    private void navigate(int direction,boolean complete){
        if(busy||selected==null)return;
        if(!shuffle&&direction<0&&position()>3000){usageDeliberate=true;observeAudio("replay",position(),duration(),false);seek(0);return;}
        int request=generation;busy=true;requested=true;save(complete);publish();
        final String t=token;final int oldIndex=index;final boolean random=shuffle;
        final List<NexusFileOpen.PlaybackItem> initial=queue;
        final NexusCloudPlaybackCursor tail=cursor;
        io.execute(()->{
            try{
                List<NexusFileOpen.PlaybackItem> all=initial;
                NexusCloudPlaybackCursor remaining=tail;
                if(tail!=null&&(random||nextIndex(initial,oldIndex,direction,false)<0&&direction>0)){
                    var state=NexusPlaybackQueueStore.current(this,t);
                    while(state.continuation()!=null&&(random||nextIndex(state.items(),oldIndex,direction,false)<0)){
                        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                        var before=state.continuation();
                        state=NexusPlaybackQueueStore.extend(this,t,state.items().size(),before,before.read(this));
                    }
                    all=state.items();remaining=state.continuation();
                }
                final List<NexusFileOpen.PlaybackItem> items=all;
                final NexusCloudPlaybackCursor after=remaining;
                int at=nextIndex(items,oldIndex,direction,random);
                main.post(()->{if(request==generation){
                    busy=false;queue=items;cursor=after;
                    if(at>=0){
                        // Save the previous explicitly selected source before
                        // changing its purpose; automatic/shuffled next is not
                        // a deliberate selection of the resulting recording.
                        load(at,complete?0L:-1L,requested,null,!complete&&!random,true);
                    }
                    else {if(complete){stopPlayback();return;}publish();}
                }});
            }catch(Exception failure){main.post(()->{if(request==generation){busy=false;error="Queue continuation unavailable. Tap Next to retry.";publish();}});}
        });
    }
    /** Reservoir sample over the full disk-backed metadata list, no queue cap. */
    private static int nextIndex(List<NexusFileOpen.PlaybackItem> all,int from,int direction,boolean random){
        if(random){
            int result=-1,count=0;
            for(int i=0;i<all.size();i++)if(i!=from&&all.get(i).mime().startsWith("audio/"))
                if(ThreadLocalRandom.current().nextInt(++count)==0)result=i;
            return result;
        }
        for(int i=from+direction;i>=0&&i<all.size();i+=direction)if(all.get(i).mime().startsWith("audio/"))return i;
        return -1;
    }
    void play(){usageDeliberate=true;observeAudio("play",position(),duration(),false);requested=true;if(player!=null){if(!error.isEmpty()){load(index,-1,true,null);return;}player.play();publish();}
        else if(selected!=null&&!busy)load(index,-1,true,null);else if(!busy)restore();publish();}
    void pause(){requested=false;if(player!=null){player.pause();save(false);}publish();}
    void next(){navigate(1,false);} void previous(){navigate(-1,false);}
    void seek(long ms){if(player!=null){usageDeliberate=true;observeAudio("seek",position(),duration(),false);player.seekTo(Math.max(0,ms));publish();}}
    private void saveMode(){getSharedPreferences("nexus_playback_mode",MODE_PRIVATE).edit().putInt("mode",mode()).apply();publish();}
    int mode(){return repeat?1:shuffle?2:0;}
    void cycleMode(){int next=mode()==0?2:mode()==2?1:0;repeat=next==1;shuffle=next==2;saveMode();}
    void toggleRepeat(){repeat=!repeat;if(repeat)shuffle=false;saveMode();}
    void toggleShuffle(){shuffle=!shuffle;if(shuffle)repeat=false;saveMode();}
    boolean music(){
        if(selected==null)return false;
        String path="";
        try{path=FgTeraboxDocumentsProvider.scopedFile(selected.uri()).path;}
        catch(Exception unavailable){path=selected.uri().getPath();}
        if(path!=null){
            for(String part:path.split("/")){
                if(part.equalsIgnoreCase("Music"))return true;
                if(part.equalsIgnoreCase("Sound")||part.equalsIgnoreCase("Voice")||part.equalsIgnoreCase("Recordings"))return false;
            }
        }
        // Metadata may be present for ordinary local tracks with no meaningful folder path.
        return artwork!=null&&!artist.isBlank();
    }
    boolean repeating(){return repeat;} boolean shuffling(){return shuffle;}
    boolean playing(){return player!=null?player.getPlayWhenReady():busy&&requested;}
    String title(){return title;} String artist(){return artist;} String error(){return error;} Bitmap artwork(){return artwork;}
    long position(){return player==null?0:Math.max(0,player.getCurrentPosition());}
    long duration(){return player==null?0:Math.max(0,player.getDuration());}
    NexusPlaybackHistory.Info info(){return openedInfo;}
    String filename(){return selected==null?title:selected.name();}
    boolean archiveMember(){return selected!=null&&NexusPlaybackHistory.archiveMember(this,selected.uri());}
    boolean muted(){return appMuted;}
    void toggleMuted(){FgApplicationAudio.requestMuted(this,!appMuted,ok->{
        if(!ok){error="Could not save audio setting.";publish();}
    });}
    private void observeAudio(String action,long position,long duration,boolean playing){
        if(!usageDeliberate||binding==null||binding.sessionOnly()||selected==null)return;
        Uri uri=binding.resolvedCloudUri()!=null?binding.resolvedCloudUri():selected.uri();
        NexusUsageEvidence.observe(getApplicationContext(),uri,null,"audio",action,usageSession,position,duration,playing);
    }
    private void save(boolean ended){
        if(player==null||binding==null||selected==null||binding.sessionOnly()||io.isShutdown())return;
        final long d=duration(),p=ended?0:position();
        if(d>0&&usageDeliberate){
            if(ended)observeAudio("finish",d,d,false);
            else observeAudio("progress",p,d,player.isPlaying());
        }
        if(d<=0||p>=d||(!ended&&player.getPlaybackState()!=Player.STATE_READY)||
            (p==savedPosition&&d==savedDuration))return;
        savedPosition=p;savedDuration=d;
        final var b=binding;final var item=selected;final String t=token;final int at=index;
        io.execute(()->{try{NexusPlaybackHistory.save(this,item,b,p,d);NexusPlaybackQueueStore.rememberHistory(this,t,at,item,b);}catch(RuntimeException ignored){main.post(()->{if(selected==item){savedPosition=-1;savedDuration=-1;}});}});
    }
    private void fail(String message){save(false);disposePlayer();busy=false;error=message;publish();}
    private void disposePlayer(){
        if(audioPolicy!=null){try{audioPolicy.close();}catch(Exception ignored){}audioPolicy=null;}
        if(player!=null){player.release();player=null;}
        if(lease!=null){lease.close();lease=null;}
        binding=null;openedInfo=null;
    }
    private void releaseArchiveSelection(){if(archiveMember())NexusArchiveMemberProvider.release(this,selected.uri());}
    private void stopPlayback(){save(false);generation++;disposePlayer();releaseArchiveSelection();selected=null;busy=false;foreground=false;session.setActive(false);
        getSharedPreferences(PREF,MODE_PRIVATE).edit().remove("token").remove("index").remove("witness").apply();
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
    private PendingIntent command(String name){return PendingIntent.getService(this,name.hashCode(),new Intent(this,getClass()).setAction(name),
        PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    private Notification notice(){
        var n=new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(music()?title:filename()).setContentText(error.isEmpty()?(music()?artist:""):error).setContentIntent(session.getController().getSessionActivity())
            .setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(playing()||busy)
            .setDeleteIntent(command(STOP)).setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0,1,2))
            .addAction(android.R.drawable.ic_media_previous,"Previous",command("audio.previous"))
            .addAction(playing()?android.R.drawable.ic_media_pause:android.R.drawable.ic_media_play,playing()?"Pause":"Play",command(playing()?"audio.pause":"audio.play"))
            .addAction(android.R.drawable.ic_media_next,"Next",command("audio.next"));
        if(artwork!=null)n.setLargeIcon(artwork);
        return n.build();
    }
    private void publish(){
        if(session==null)return;
        int state=busy?PlaybackState.STATE_BUFFERING:!error.isEmpty()?PlaybackState.STATE_ERROR:
            player==null?PlaybackState.STATE_NONE:player.isPlaying()?PlaybackState.STATE_PLAYING:
                player.getPlaybackState()==Player.STATE_BUFFERING?PlaybackState.STATE_BUFFERING:PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|
            PlaybackState.ACTION_PLAY_PAUSE|PlaybackState.ACTION_SKIP_TO_NEXT|PlaybackState.ACTION_SKIP_TO_PREVIOUS|
            PlaybackState.ACTION_SEEK_TO|PlaybackState.ACTION_STOP).setState(state,position(),player!=null&&player.isPlaying()?1f:0f).build());
        var md=new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,music()?title:filename())
            .putString(MediaMetadata.METADATA_KEY_ARTIST,music()?artist:"").putLong(MediaMetadata.METADATA_KEY_DURATION,duration());
        if(artwork!=null)md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,artwork);
        session.setMetadata(md.build());
        if(foreground)getSystemService(NotificationManager.class).notify(NOTICE,notice());
    }
    @Override public void onDestroy(){if(live==this)live=null;save(false);generation++;main.removeCallbacksAndMessages(null);disposePlayer();releaseArchiveSelection();session.release();io.shutdown();super.onDestroy();}
}
