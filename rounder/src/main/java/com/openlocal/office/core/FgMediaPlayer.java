package com.openlocal.office.core;

import android.app.Activity;
import android.net.Uri;
import android.content.pm.ActivityInfo;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.widget.LinearLayout;
import android.os.StatFs;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.media3.common.MediaItem;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.ui.PlayerView;
import java.io.*;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Android media playback for SAF content, including provider streams.
 * Never blocks the UI on a cloud download. ExoPlayer streams when possible;
 * if a provider cannot seek, a single cached copy is tried automatically.
 */
@androidx.media3.common.util.UnstableApi
public final class FgMediaPlayer implements AutoCloseable {
    public interface MediaNavigator {
        void navigate(int direction,boolean random);
    }
    private final MediaNavigator mediaNavigator;
    private final MediaNavigator completionNavigator;
    private final Activity activity;
    private final FrameLayout root;
    private final TextView status;
    private final PlayerView display;
    private final android.widget.ImageView frameCurtain;
    private long sourceOpenedAt=android.os.SystemClock.elapsedRealtime();
    private boolean firstFrameReported=false,posterVisible=false;
    private String frameReason="opening";
    private long pendingPosition=-1L,confirmedPosition=-1L;
    private int seekGeneration=0;
    private boolean seekAcknowledged=false,frameArrived=false,completed=false;
    private final android.os.Handler frameHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable frameDeadline;
    private final FgSeekRequests seekRequests=new FgSeekRequests();
    private final Runnable dispatchSeek=this::dispatchLatestSeek;
    private final java.util.concurrent.atomic.AtomicInteger bufferedFrameWitness=new java.util.concurrent.atomic.AtomicInteger();
    private FgMediaByteWindow retainedMedia;
    private Runnable streamRecovery;
    private int recoveryAttempt;
    private boolean recoverOnResume;
    private long cloudRetryAt;
    private final int previousOrientation;
    private final int previousSystemUi;
    private final boolean wasFullscreen;
    private final boolean wasKeepScreenOn;
    private final ExoPlayer player;
    private AutoCloseable audioSubscription;
    private FgPlaybackTracks playbackTracks;
    private FgAudioPortrait audioPage;
    public record AudioObservation(String title,String artist,String album,long durationMs,android.graphics.Bitmap artwork){}
    public void audioAppearance(int canvas,int panel,int text,int muted,int accent,
                                java.util.function.Consumer<AudioObservation> observer){
        if(audioPage!=null&&!closed)audioPage.palette(canvas,panel,text,muted,accent,observer);
    }
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private volatile boolean closed;
    private volatile boolean fallbackStarted;
    private volatile int session=1;
    private volatile FgGrowingMediaDataSource.Progress growing;
    private Uri original;
    private String filename;
    private boolean video;
    private volatile File transientMediaFile;
    private final boolean teraboxDirect;
    private FgActiveOriginalUse.Lease activeCloudUse;
    private java.util.List<MediaItem.SubtitleConfiguration> externalSubtitles=java.util.List.of();
    private boolean sidecarFallback;

    private final boolean nexusOriginal;
    private final Runnable onExit;
    // Persistent player mode survives switching to the next video.
    // 0 = Play Next, 1 = Replay, 2 = Shuffle without immediate repetition.
    private int playbackMode;
    private boolean endHandled=false;
    // Keep an EOF event until it can be delivered in the foreground. An
    // Activity pause is not the owner's decision to discard continuation.
    private boolean lifecyclePaused=false,endDispatchPosted=false,resumeRequestedAtPause=false;
    private int pendingEndMode=-1;

    public FgMediaPlayer(Activity activity,Uri original,String filename,
                         boolean video,Runnable onExit,MediaNavigator mediaNavigator){
        this(activity,original,filename,video,onExit,mediaNavigator,null);
    }
    public FgMediaPlayer(Activity activity,Uri original,String filename,
                         boolean video,Runnable onExit,MediaNavigator mediaNavigator,Runnable onDetails){
        this(activity,original,filename,video,onExit,mediaNavigator,onDetails,0L);
    }
    public FgMediaPlayer(Activity activity,Uri original,String filename,
                         boolean video,Runnable onExit,MediaNavigator mediaNavigator,Runnable onDetails,long initialPosition){
        this(activity,original,filename,video,onExit,mediaNavigator,onDetails,initialPosition,mediaNavigator);
    }
    public FgMediaPlayer(Activity activity,Uri original,String filename,
                         boolean video,Runnable onExit,MediaNavigator mediaNavigator,Runnable onDetails,long initialPosition,
                         MediaNavigator completionNavigator){
        this(activity,original,filename,video,onExit,mediaNavigator,onDetails,initialPosition,completionNavigator,true);
    }
    public FgMediaPlayer(Activity activity,Uri original,String filename,
                         boolean video,Runnable onExit,MediaNavigator mediaNavigator,Runnable onDetails,long initialPosition,
                         MediaNavigator completionNavigator,boolean initiallyPlaying){
        this(activity,original,filename,video,onExit,mediaNavigator,onDetails,initialPosition,
            completionNavigator,initiallyPlaying,null);
    }
    public FgMediaPlayer(Activity activity,Uri original,String filename,
                         boolean video,Runnable onExit,MediaNavigator mediaNavigator,Runnable onDetails,long initialPosition,
                         MediaNavigator completionNavigator,boolean initiallyPlaying,String deviceTracks){
        this(activity,original,filename,video,onExit,mediaNavigator,onDetails,initialPosition,
            completionNavigator,initiallyPlaying,deviceTracks,java.util.List.of());
    }
    public FgMediaPlayer(Activity activity,Uri original,String filename,
                         boolean video,Runnable onExit,MediaNavigator mediaNavigator,Runnable onDetails,long initialPosition,
                         MediaNavigator completionNavigator,boolean initiallyPlaying,String deviceTracks,
                         java.util.List<MediaItem.SubtitleConfiguration> subtitles){
        externalSubtitles=video?java.util.List.copyOf(subtitles):java.util.List.of();
        this.activity=activity;this.original=original;this.filename=filename;
        this.completionNavigator=completionNavigator;
        playbackMode=Math.max(0,Math.min(2,activity.getSharedPreferences("nexus_playback_mode",Activity.MODE_PRIVATE).getInt("mode",0)));
        this.video=video;this.onExit=onExit;
        this.mediaNavigator=mediaNavigator;
        teraboxDirect=FgTeraboxDocumentsProvider.AUTHORITY.equals(original.getAuthority());
        nexusOriginal=FgMediaOriginalPolicy.keepsOriginal(activity.getPackageName(),original.getScheme(),original.getAuthority());
        previousOrientation=activity.getRequestedOrientation();
        previousSystemUi=activity.getWindow().getDecorView().getSystemUiVisibility();
        int flags=activity.getWindow().getAttributes().flags;
        wasFullscreen=(flags&android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)!=0;
        wasKeepScreenOn=(flags&android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)!=0;
        root=new FrameLayout(activity);
        root.setBackgroundColor(0xff000000);
        display=new PlayerView(activity);
        display.setUseController(true);
        if(video){
            display.setUseController(false);
            display.setResizeMode(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT);
            display.setControllerShowTimeoutMs(2600);
            // Media3's built-in skip/seek neighbours collide visually with
            // Rounder's own previous/next-folder-video controls.
            // Keep exactly one queue pair, plus Media3's central play/pause.
            display.setShowPreviousButton(false);
            display.setShowNextButton(false);
            display.setShowRewindButton(false);
            display.setShowFastForwardButton(false);
        }
        FrameLayout.LayoutParams videoLayout=new FrameLayout.LayoutParams(-1,-1);
        videoLayout.gravity=Gravity.CENTER;
        if(video)root.addView(display,videoLayout);
        else display.setArtworkDisplayMode(PlayerView.ARTWORK_DISPLAY_MODE_OFF);
        frameCurtain=new android.widget.ImageView(activity);
        frameCurtain.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        frameCurtain.setBackgroundColor(android.graphics.Color.BLACK);
        frameCurtain.setVisibility(video?View.VISIBLE:View.GONE);
        frameCurtain.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(frameCurtain,new FrameLayout.LayoutParams(-1,-1));
        player=new ExoPlayer.Builder(activity).setLoadControl(
            new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000,50_000,1_000,1_000)
                .setBackBuffer(20_000,true).build()).build();
        try {
        player.setSeekParameters(SeekParameters.EXACT);
        player.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA).setContentType(video?C.AUDIO_CONTENT_TYPE_MOVIE:C.AUDIO_CONTENT_TYPE_MUSIC).build(),true);
        player.setHandleAudioBecomingNoisy(true);
        // Retain the last real decoded frame while a discontinuity is
        // being resolved. Do not mask an otherwise playable buffered seek
        // with an opaque opening curtain.
        display.setKeepContentOnPlayerReset(true);
        display.setPlayer(player);
        final Button audioToggle=new Button(activity);
        audioToggle.setAllCaps(false);audioToggle.setTextColor(-1);
        audioToggle.setTextSize(12);audioToggle.setPadding(0,0,0,0);
        audioToggle.setBackgroundColor(0x00000000);
        audioToggle.setContentDescription("Toggle Nexus application audio");
        player.setVolume(0f); // Fail quiet if the preference service is unavailable.
        final boolean[] displayedMute={true};
        final Runnable connectAudio=()->{
            if(closed||audioSubscription!=null)return;
            try{
                audioSubscription=FgApplicationAudio.observe(activity,muted->{
                    if(closed)return;
                    displayedMute[0]=muted;
                    player.setVolume(FgApplicationAudio.volume(muted,false));
                    audioToggle.setText(muted?"Unmute":"Mute");
                    audioToggle.setContentDescription(muted?"Unmute Nexus application audio":"Mute Nexus application audio");
                });
            }catch(RuntimeException unavailable){
                audioToggle.setText("Retry");
                audioToggle.setContentDescription("Retry loading Nexus audio settings");
            }
        };
        audioToggle.setOnClickListener(v->{
            if(closed)return;
            if(audioSubscription==null){connectAudio.run();return;}
            audioToggle.setEnabled(false);
            FgApplicationAudio.requestMuted(activity,!displayedMute[0],saved->{
                if(closed)return;
                audioToggle.setEnabled(true);
                if(!saved)android.widget.Toast.makeText(activity,"Audio preference could not be saved",android.widget.Toast.LENGTH_SHORT).show();
            });
        });
        connectAudio.run();

        if(video){
            // Some Media3 Controller layouts retain the legacy seek buttons
            // even when PlayerView flags are false. Hide only the competing
            // symbols, not the seek bar or playback/pause control.
            for(int id:new int[]{
                androidx.media3.ui.R.id.exo_prev,
                androidx.media3.ui.R.id.exo_next,
                androidx.media3.ui.R.id.exo_rew,
                androidx.media3.ui.R.id.exo_ffwd
            }){
                View duplicate=display.findViewById(id);
                if(duplicate!=null)duplicate.setVisibility(View.GONE);
            }
        }
        if(video){
            // Aloha-style fullscreen video chrome: one narrow title/action row,
            // central transport, native seek timeline and compact mode bar.
            // No duplicate Media3 transport or oversized PREV/NEXT panels.
            final float dp=activity.getResources().getDisplayMetrics().density;
            final android.graphics.drawable.GradientDrawable pill=
                new android.graphics.drawable.GradientDrawable();
            pill.setColor(0xc51b1e26);pill.setCornerRadius(999*dp);
            final int[] selectedRotation={0}; // 0: video aspect auto, 1: portrait, 2: landscape
            final boolean[] rotationLocked={false},verticalSource={false};
            final Runnable applyRotation=()->{
                int requested=rotationLocked[0]?
                    ActivityInfo.SCREEN_ORIENTATION_LOCKED:
                    selectedRotation[0]==1?ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT:
                    selectedRotation[0]==2?ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE:
                    verticalSource[0]?ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT:
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
                if(activity.getRequestedOrientation()!=requested)
                    activity.setRequestedOrientation(requested);
                activity.getWindow().getDecorView().postDelayed(()->{
                    if(!closed)forceImmersiveBars();
                },220);
            };
            final LinearLayout heading=new LinearLayout(activity);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.setPadding((int)(7*dp),0,(int)(8*dp),0);
            heading.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xb5000000,0x42000000,0x00000000}));
            final Button close=new Button(activity);
            close.setText("×");close.setTextColor(-1);close.setTextSize(22);
            close.setAllCaps(false);close.setBackgroundColor(0x00000000);
            close.setContentDescription("Close video and return to library");
            close.setOnClickListener(v->onExit.run());
            heading.addView(close,new LinearLayout.LayoutParams((int)(52*dp),(int)(52*dp)));
            final TextView videoTitle=new TextView(activity);
            videoTitle.setText(filename);videoTitle.setTextSize(15);
            videoTitle.setTextColor(-1);videoTitle.setSingleLine(true);
            videoTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            heading.addView(videoTitle,new LinearLayout.LayoutParams(0,-2,1f));
            heading.addView(audioToggle,new LinearLayout.LayoutParams((int)(68*dp),(int)(48*dp)));
            if(onDetails!=null){
                Button details=new Button(activity);details.setText("Details");details.setTextColor(-1);
                details.setAllCaps(false);details.setBackgroundColor(0x00000000);
                details.setOnClickListener(v->onDetails.run());
                heading.addView(details,new LinearLayout.LayoutParams((int)(76*dp),(int)(48*dp)));
            }
            // Native vector phone / padlock icons, never diamond or share.
            final View orientation=new View(activity){
                final android.graphics.Paint p=new android.graphics.Paint(3);
                @Override protected void onDraw(android.graphics.Canvas c){
                    super.onDraw(c);
                    float u=activity.getResources().getDisplayMetrics().density;
                    float cx=getWidth()/2f,cy=getHeight()/2f;
                    boolean horizontal=(selectedRotation[0]==2||
                        (selectedRotation[0]==0&&!verticalSource[0]));
                    c.save();
                    if(horizontal)c.rotate(90,cx,cy);
                    p.setColor(0xfff0f4ff);p.setStrokeWidth(1.9f*u);
                    p.setStyle(android.graphics.Paint.Style.STROKE);
                    c.drawRoundRect(cx-8*u,cy-12*u,cx+8*u,cy+12*u,3*u,3*u,p);
                    c.drawLine(cx-4*u,cy-8.5f*u,cx+4*u,cy-8.5f*u,p);
                    p.setStyle(android.graphics.Paint.Style.FILL);
                    c.drawCircle(cx,cy+9*u,1.2f*u,p);
                    c.restore();
                }
            };
            orientation.setClickable(true);orientation.setFocusable(true);
            orientation.setContentDescription("Phone orientation. Tap for portrait or landscape.");
            final View lock=new View(activity){
                final android.graphics.Paint p=new android.graphics.Paint(3);
                @Override protected void onDraw(android.graphics.Canvas c){
                    super.onDraw(c);
                    float u=activity.getResources().getDisplayMetrics().density;
                    float cx=getWidth()/2f,cy=getHeight()/2f;
                    p.setColor(0xffeff5ff);p.setStrokeWidth(2*u);
                    p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                    p.setStyle(android.graphics.Paint.Style.STROKE);
                    c.drawArc(cx-6*u,cy-10*u,cx+6*u,cy+4*u,185,170,false,p);
                    p.setStyle(android.graphics.Paint.Style.FILL);
                    c.drawRoundRect(cx-10*u,cy-2*u,cx+10*u,cy+12*u,2.5f*u,2.5f*u,p);
                    p.setColor(0xff101924);
                    c.drawCircle(cx,cy+3*u,1.9f*u,p);
                    c.drawRect(cx-.8f*u,cy+4*u,cx+.8f*u,cy+8*u,p);
                    if(rotationLocked[0]){
                        p.setColor(0xff87c6d1);
                        p.setStyle(android.graphics.Paint.Style.STROKE);
                        p.setStrokeWidth(1.6f*u);
                        c.drawCircle(cx,cy+4*u,14*u,p);
                    }
                }
            };
            lock.setClickable(true);lock.setFocusable(true);
            lock.setContentDescription("Lock video orientation");
            orientation.setOnClickListener(v->{
                selectedRotation[0]= selectedRotation[0]==2?1:2;
                rotationLocked[0]=false;
                applyRotation.run();
                orientation.invalidate();lock.invalidate();
                orientation.setContentDescription(selectedRotation[0]==1?
                    "Phone portrait orientation":"Phone landscape orientation");
            });
            lock.setOnClickListener(v->{
                rotationLocked[0]=!rotationLocked[0];
                applyRotation.run();
                lock.invalidate();
                lock.setContentDescription(rotationLocked[0]?
                    "Unlock orientation":"Lock orientation");
            });
            heading.addView(orientation,new LinearLayout.LayoutParams((int)(44*dp),(int)(48*dp)));
            heading.addView(lock,new LinearLayout.LayoutParams((int)(44*dp),(int)(48*dp)));
            FrameLayout.LayoutParams headPosition=new FrameLayout.LayoutParams(-1,(int)(58*dp),Gravity.TOP);
            headPosition.rightMargin=(int)(12*dp);
            root.addView(heading,headPosition);
            final long[] lastChromeInteraction={android.os.SystemClock.uptimeMillis()};
            final LinearLayout transport=new LinearLayout(activity);
            transport.setGravity(Gravity.CENTER);
            transport.setOrientation(LinearLayout.HORIZONTAL);
            final VideoTransport previous=new VideoTransport(activity,0,dp);
            final VideoTransport toggle=new VideoTransport(activity,1,dp);
            final VideoTransport next=new VideoTransport(activity,2,dp);
            for(VideoTransport button:new VideoTransport[]{previous,toggle,next}){
                button.setContentDescription(button==previous?"Previous video":
                    button==next?"Next video":"Play or pause");
                int size=button==toggle?60:48;
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(
                    (int)(size*dp),(int)(size*dp));
                lp.setMargins((int)(5*dp),0,(int)(5*dp),0);
                transport.addView(button,lp);
            }
            previous.setOnClickListener(v->{
                lastChromeInteraction[0]=android.os.SystemClock.uptimeMillis();
                if(mediaNavigator!=null)mediaNavigator.navigate(-1,false);
            });
            next.setOnClickListener(v->{
                lastChromeInteraction[0]=android.os.SystemClock.uptimeMillis();
                if(mediaNavigator!=null)mediaNavigator.navigate(1,false);
            });
            if(mediaNavigator==null){
                previous.setVisibility(View.GONE);
                next.setVisibility(View.GONE);
            }
            toggle.setOnClickListener(v->{
                lastChromeInteraction[0]=android.os.SystemClock.uptimeMillis();
                if(completed&&player.getPlaybackState()==Player.STATE_ENDED){
                    pendingEndMode=-1;
                    ownerGesture("replay");replayFromStart();
                }else if(player.getPlayWhenReady()){
                    pendingEndMode=-1;player.pause();
                }else {ownerGesture("play");player.play();}
                toggle.invalidate();
            });
            root.addView(transport,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
            // Seek is separate from queue navigation and never occluded.
            final LinearLayout footer=new LinearLayout(activity);
            footer.setOrientation(LinearLayout.VERTICAL);
            footer.setPadding((int)(8*dp),0,(int)(8*dp),(int)(5*dp));
            footer.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xb8000000,0x00000000}));
            final LinearLayout timeline=new LinearLayout(activity);
            timeline.setGravity(Gravity.CENTER_VERTICAL);
            final TextView elapsed=new TextView(activity),duration=new TextView(activity);
            for(TextView time:new TextView[]{elapsed,duration}){
                time.setText("00:00");time.setTextColor(-1);time.setTextSize(13);
                time.setGravity(Gravity.CENTER);
            }
            final android.widget.SeekBar scrub=new android.widget.SeekBar(activity);
            scrub.setMax(1000);
            scrub.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff7ec2cc));
            scrub.setThumbTintList(android.content.res.ColorStateList.valueOf(0xff7ec2cc));
            timeline.addView(elapsed,new LinearLayout.LayoutParams((int)(54*dp),-2));
            timeline.addView(scrub,new LinearLayout.LayoutParams(0,-2,1f));
            playbackTracks=new FgPlaybackTracks(activity,player,original,deviceTracks);
            timeline.addView(duration,new LinearLayout.LayoutParams((int)(54*dp),-2));
            footer.addView(timeline,new LinearLayout.LayoutParams(-1,(int)(48*dp)));
            // One 42dp playback-type symbol at the far right of the timeline.
            // Tap cycles Play Next -> Replay -> Shuffle; no oversized options row.
            final View modeSymbol=new View(activity){
                final android.graphics.Paint paint=new android.graphics.Paint(3);
                @Override protected void onDraw(android.graphics.Canvas canvas){
                    super.onDraw(canvas);
                    float scale= getResources().getDisplayMetrics().density;
                    float cx=getWidth()/2f,cy=getHeight()/2f;
                    paint.setColor(0xfff1f5ff);paint.setStrokeWidth(2.3f*scale);
                    paint.setStyle(android.graphics.Paint.Style.STROKE);
                    paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                    paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
                    float r=10*scale;
                    if(playbackMode==0){
                        paint.setStyle(android.graphics.Paint.Style.FILL);
                        android.graphics.Path arrow=new android.graphics.Path();
                        arrow.moveTo(cx-r*.65f,cy-r*.9f);
                        arrow.lineTo(cx+r*.45f,cy);
                        arrow.lineTo(cx-r*.65f,cy+r*.9f);arrow.close();
                        canvas.drawPath(arrow,paint);
                        paint.setStyle(android.graphics.Paint.Style.STROKE);
                        canvas.drawLine(cx+r*.8f,cy-r,cx+r*.8f,cy+r,paint);
                    }else if(playbackMode==1){
                        canvas.drawArc(cx-r,cy-r,cx+r,cy+r,38,300,false,paint);
                        paint.setStyle(android.graphics.Paint.Style.FILL);
                        android.graphics.Path arrow=new android.graphics.Path();
                        arrow.moveTo(cx+r*.95f,cy-r*.9f);
                        arrow.lineTo(cx+r*.95f,cy-r*.05f);
                        arrow.lineTo(cx+r*.05f,cy-r*.5f);arrow.close();
                        canvas.drawPath(arrow,paint);
                        paint.setStyle(android.graphics.Paint.Style.STROKE);
                        canvas.drawText("1",cx-r*.22f,cy+r*.33f,paint);
                    }else{
                        canvas.drawLine(cx-r,cy-r*.75f,cx+r,cy+r*.75f,paint);
                        canvas.drawLine(cx-r,cy+r*.75f,cx+r,cy-r*.75f,paint);
                        paint.setStyle(android.graphics.Paint.Style.FILL);
                        android.graphics.Path a=new android.graphics.Path();
                        a.moveTo(cx+r*.95f,cy+r*.75f);
                        a.lineTo(cx+r*.30f,cy+r*.75f);
                        a.lineTo(cx+r*.85f,cy+r*.15f);a.close();canvas.drawPath(a,paint);
                        android.graphics.Path b=new android.graphics.Path();
                        b.moveTo(cx+r*.95f,cy-r*.75f);
                        b.lineTo(cx+r*.30f,cy-r*.75f);
                        b.lineTo(cx+r*.85f,cy-r*.15f);b.close();canvas.drawPath(b,paint);
                    }
                }
            };
            modeSymbol.setClickable(true);
            modeSymbol.setFocusable(true);
            modeSymbol.setContentDescription("Playback mode: "+playbackModeName()+". Tap to change.");
            timeline.addView(modeSymbol,new LinearLayout.LayoutParams((int)(46*dp),(int)(43*dp)));
            modeSymbol.setOnClickListener(v->{
                lastChromeInteraction[0]=android.os.SystemClock.uptimeMillis();
                playbackMode=(playbackMode+1)%3;
                activity.getSharedPreferences("nexus_playback_mode",Activity.MODE_PRIVATE).edit().putInt("mode",playbackMode).apply();
                modeSymbol.invalidate();
                modeSymbol.setContentDescription("Playback mode: "+playbackModeName()+". Tap to change.");
                android.widget.Toast.makeText(activity,playbackModeName(),
                    android.widget.Toast.LENGTH_SHORT).show();
            });
            FrameLayout.LayoutParams footerPosition=
                new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
            // In landscape the right-edge system gesture/navigation area
            // remains reserved even when Android temporarily shows its taskbar.
            footerPosition.rightMargin=(int)(20*dp);
            footerPosition.leftMargin=(int)(8*dp);
            footerPosition.bottomMargin=(int)(12*dp);
            root.addView(footer,footerPosition);
            final boolean[] dragging={false};
            scrub.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
                @Override public void onStartTrackingTouch(android.widget.SeekBar b){
                    dragging[0]=true;
                    lastChromeInteraction[0]=android.os.SystemClock.uptimeMillis();
                }
                @Override public void onProgressChanged(android.widget.SeekBar b,int value,boolean fromUser){
                    if(!fromUser)return;
                    long end=player.getDuration();
                    if(end<=0)return;
                    long target=end*value/1000L;
                    elapsed.setText("→ "+clockText(target));
                    b.setContentDescription("Seek to "+clockText(target));
                    if(!dragging[0]){ownerGesture("seek");requestSeek(target);}
                }
                @Override public void onStopTrackingTouch(android.widget.SeekBar b){
                    dragging[0]=false;
                    long end=player.getDuration();
                    if(end>0){ownerGesture("seek");requestSeek(end*b.getProgress()/1000L);}
                    lastChromeInteraction[0]=android.os.SystemClock.uptimeMillis();
                }
            });
            final android.os.Handler handler=new android.os.Handler(android.os.Looper.getMainLooper());
            final Runnable[] clock={null};
            clock[0]=()->{
                if(closed)return;
                long end=player.getDuration(),ms=checkpointPositionMs();
                if(!dragging[0]){
                    long wanted=seekRequests.targetOr(pendingPosition);
                    elapsed.setText(wanted>=0?"→ "+clockText(wanted):ms>=0?clockText(ms):"–:–");
                    scrub.setContentDescription(wanted>=0?"Waiting for "+clockText(wanted):"Playback position");
                    if(end>0){
                        long shown=wanted>=0?wanted:Math.max(0,ms);
                        scrub.setProgress((int)Math.min(1000,shown*1000L/end));
                    }
                }
                scrub.setEnabled(end>0&&player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM));
                duration.setText(end>0?clockText(end):"–:–");
                toggle.setPlaying(player.getPlayWhenReady());
                if(!dragging[0]&&pendingPosition<0&&player.isPlaying() && transport.getVisibility()==View.VISIBLE &&
                   android.os.SystemClock.uptimeMillis()-lastChromeInteraction[0]>3400){
                    transport.setVisibility(View.GONE);
                    heading.setVisibility(View.GONE);
                    footer.setVisibility(View.GONE);
                }
                handler.postDelayed(clock[0],350);
            };
            handler.post(clock[0]);
            // 1x means edge-to-edge cropped video, not fitted pillarboxes.
            // Pinch up to 4x and pan when magnified; double tap center resets.
            final float[] videoScale={1f},videoX={0f},videoY={0f};
            final Runnable applyZoom=()->{
                float scale=videoScale[0];
                float maxX=Math.max(0,(root.getWidth()*(scale-1))/2f);
                float maxY=Math.max(0,(root.getHeight()*(scale-1))/2f);
                videoX[0]=Math.max(-maxX,Math.min(maxX,videoX[0]));
                videoY[0]=Math.max(-maxY,Math.min(maxY,videoY[0]));
                display.setPivotX(display.getWidth()/2f);
                display.setPivotY(display.getHeight()/2f);
                display.setScaleX(scale);display.setScaleY(scale);
                display.setTranslationX(videoX[0]);display.setTranslationY(videoY[0]);
            };
            final android.view.ScaleGestureDetector scaler=
                new android.view.ScaleGestureDetector(activity,
                    new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener(){
                        @Override public boolean onScale(android.view.ScaleGestureDetector detector){
                            videoScale[0]=Math.max(1f,Math.min(4f,
                                videoScale[0]*detector.getScaleFactor()));
                            if(videoScale[0]<1.02f){
                                videoScale[0]=1f;videoX[0]=0;videoY[0]=0;
                            }
                            applyZoom.run();return true;
                        }
                    });
            final float[] lastPan={0f,0f};
            final View tapLayer=new View(activity);
            final GestureDetector detector=new GestureDetector(activity,
                new GestureDetector.SimpleOnGestureListener(){
                    @Override public boolean onDown(MotionEvent e){return true;}
                    @Override public boolean onSingleTapConfirmed(MotionEvent e){
                        lastChromeInteraction[0]=android.os.SystemClock.uptimeMillis();
                        int newVisibility=transport.getVisibility()==View.VISIBLE?
                            View.GONE:View.VISIBLE;
                        transport.setVisibility(newVisibility);
                        heading.setVisibility(newVisibility);
                        footer.setVisibility(newVisibility);
                        return true;
                    }
                    @Override public boolean onDoubleTap(MotionEvent e){
                        lastChromeInteraction[0]=android.os.SystemClock.uptimeMillis();
                        if(videoScale[0]>1.02f ||
                           (e.getX()>=root.getWidth()*.33f&&
                            e.getX()<=root.getWidth()*.67f)){
                            videoScale[0]=1f;videoX[0]=0f;videoY[0]=0f;
                            applyZoom.run();
                            return true;
                        }
                        if(!player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))return true;
                        long amount=e.getX()<root.getWidth()/2?-10000:10000;
                        long position=Math.max(0,requestedPositionMs()+amount);
                        if(player.getDuration()>0)position=Math.min(position,player.getDuration());
                        ownerGesture("seek");requestSeek(position);return true;
                    }
                });
            tapLayer.setOnTouchListener((v,e)->{
                scaler.onTouchEvent(e);
                int action=e.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN){
                    lastPan[0]=e.getX();lastPan[1]=e.getY();
                }else if(action==MotionEvent.ACTION_MOVE&&e.getPointerCount()==1&&
                         !scaler.isInProgress()&&videoScale[0]>1.02f){
                    videoX[0]+=e.getX()-lastPan[0];
                    videoY[0]+=e.getY()-lastPan[1];
                    applyZoom.run();
                }
                if(e.getPointerCount()==1){
                    lastPan[0]=e.getX();lastPan[1]=e.getY();
                }
                return scaler.isInProgress() || detector.onTouchEvent(e) ||
                       videoScale[0]>1.02f;
            });
            // Gesture layer is behind all buttons, so playback actions stay clickable.
            root.addView(tapLayer,2,new FrameLayout.LayoutParams(-1,-1));
            player.addListener(new Player.Listener(){
                @Override public void onVideoSizeChanged(androidx.media3.common.VideoSize size){
                    if(size.width>0&&size.height>0){
                        verticalSource[0]=size.height>size.width;
                        if(selectedRotation[0]==0&&!rotationLocked[0])applyRotation.run();
                    }
                }
            });
            enterVideoFullscreen();
        }
        status=new TextView(activity);
        status.setTextColor(0xffcbd9ed);
        status.setTextSize(13);
        status.setBackgroundColor(0xbb101827);
        status.setPadding(14,12,14,12);
        if(video){
            root.addView(status,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.CENTER_HORIZONTAL));
            FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)status.getLayoutParams();
            lp.topMargin=(int)(65*activity.getResources().getDisplayMetrics().density);
            status.setLayoutParams(lp);
        }else{
            playbackTracks=new FgPlaybackTracks(activity,player,original,deviceTracks);
            audioPage=new FgAudioPortrait(activity,root,player,display,filename,status,audioToggle,
                mediaNavigator,()->playbackMode==1?"Repeat":completionNavigator==null?"Stop":playbackModeName(),()->{
                    playbackMode=completionNavigator==null?(playbackMode==1?0:1):(playbackMode+1)%3;
                    activity.getSharedPreferences("nexus_playback_mode",Activity.MODE_PRIVATE).edit()
                            .putInt("mode",playbackMode).apply();
                },null,onDetails,onExit);
        }
        final int[] bufferingSequence={0};
        status.setOnClickListener(v->{
            if(closed)return;
            status.setClickable(false);
            frameReason="retry";
            showMessage("Retrying media stream…");
            try{
                long position=requestedPositionMs();
                boolean shouldPlay=player.getPlayWhenReady();
                if(teraboxDirect)retryExistingCloudSource(position,shouldPlay,true);
                else if(growing!=null&&transientMediaFile!=null&&!growing.cancelled){
                    beginFrameWait(position,true);
                    player.seekTo(position);player.prepare();player.setPlayWhenReady(shouldPlay);
                }else play(original,position,shouldPlay);
            }catch(Exception retryError){
                showMessage("Media stream retry failed. Reopen the file.");
            }
        });
        status.setClickable(false);
        player.addListener(new Player.Listener(){
            @Override public void onPlaybackStateChanged(int state){
                if(closed)return;
                bufferingSequence[0]++;
                if(state==Player.STATE_READY){
                    recoveryAttempt=0;recoverOnResume=false;cloudRetryAt=0L;
                    if(streamRecovery!=null){frameHandler.removeCallbacks(streamRecovery);streamRecovery=null;}
                    endHandled=false;
                    if(pendingPosition>=0){
                        if(!video||!player.getCurrentTracks().isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO))
                            finishFrameWait();
                        else if(frameArrived&&seekAcknowledged)finishFrameWait();
                        else showMessage("Waiting for video frame at "+clockText(pendingPosition));
                    }else{status.setClickable(false);showMessage("");}
                    Log.i("FG_MEDIA","MEDIA_READY "+filename+
                        " duration_ms="+player.getDuration());
                }else if(state==Player.STATE_BUFFERING){
                    if(pendingPosition>=0)showMessage("Seeking to "+clockText(pendingPosition)+" · waiting for media");
                    else showMessage("Buffering at "+clockText(Math.max(0,confirmedPosition)));
                    final int sequence=bufferingSequence[0];
                    root.postDelayed(()->{
                        if(closed||bufferingSequence[0]!=sequence||
                           player.getPlaybackState()!=Player.STATE_BUFFERING)return;
                        showMessage((pendingPosition>=0?"Seek to "+clockText(pendingPosition)+" stalled. ":
                            "Media data has stalled. ")+(teraboxDirect?"Tap to retry TeraBox streaming.":"Tap to retry."));
                        status.setClickable(true);
                    },14000L);
                }
                else if(state==Player.STATE_ENDED){
                    if(endHandled||seekRequests.pending())return;
                    endHandled=true;
                    if(pendingPosition>=0){
                        showMessage("Reached end before the requested position was ready. Tap to retry.");
                        status.setClickable(true);return;
                    }
                    completed=true;
                    confirmedPosition=Math.max(0L,player.getDuration());
                    if(player.getPlayWhenReady()||(lifecyclePaused&&resumeRequestedAtPause)){
                        pendingEndMode=playbackMode;
                        dispatchEnd();
                    }else showMessage("Playback finished");
                }
            }
            @Override public void onPositionDiscontinuity(Player.PositionInfo oldPosition,
                    Player.PositionInfo newPosition,int reason){
                if(closed)return;
                if(reason==Player.DISCONTINUITY_REASON_SEEK){
                    if(pendingPosition<0){
                        if(Math.abs(oldPosition.positionMs-newPosition.positionMs)<120L)return;
                        if(confirmedPosition>=0)confirmedPosition=Math.max(0L,oldPosition.positionMs);
                        frameReason="seek";
                        beginFrameWait(Math.max(0,newPosition.positionMs),true);
                    }else seekAcknowledged=true;
                    if(firstFrameReported&&pendingPosition>=0&&!seekRequests.pending())
                        bufferedFrameWitness.set(seekGeneration);
                }
            }
            @Override public void onRenderedFirstFrame(){
                if(closed)return;
                if(pendingPosition>=0&&seekAcknowledged&&!seekRequests.pending()){
                    bufferedFrameWitness.set(0);
                    frameArrived=true;
                    if(player.getPlaybackState()==Player.STATE_READY)finishFrameWait();
                }else if(pendingPosition<0){
                    confirmedPosition=Math.max(0,player.getCurrentPosition());
                    frameCurtain.setVisibility(View.GONE);
                }
                if(!firstFrameReported){
                    firstFrameReported=true;
                    Log.i("FG_MEDIA","VIDEO_FIRST_FRAME elapsed_ms="+
                        Math.max(0L,android.os.SystemClock.elapsedRealtime()-sourceOpenedAt)+
                        " route="+(teraboxDirect?"cloud-range":growing!=null?"progressive":"document")+
                        " reason="+frameReason);
                }
            }
            @Override public void onPlayerError(PlaybackException error){
                bufferingSequence[0]++;
                status.setClickable(false);
                if(frameDeadline!=null)frameHandler.removeCallbacks(frameDeadline);
                Log.e("FG_MEDIA","PLAYBACK_ERROR code="+error.getErrorCodeName(),error);
                if(teraboxDirect&&transientCloudFailure(error)){
                    retainCloudRecovery(error);return;
                }
                if(teraboxDirect&&!externalSubtitles.isEmpty()&&!sidecarFallback&&definiteSidecarFailure(error)){
                    // Only a positively identified optional source may be
                    // dropped. Main-video failures keep all known subtitles.
                    sidecarFallback=true;long position=requestedPositionMs();
                    boolean playing=player.getPlayWhenReady();
                    frameHandler.post(()->{if(!closed)playTeraboxRanges(position,playing);});
                    return;
                }
                if(teraboxDirect){
                    clearOpeningPoster();
                    showMessage("TeraBox playback unavailable. Tap to retry.");
                    status.setClickable(true);
                }else if(nexusOriginal){
                    showMessage("Original playback unavailable. Tap to retry.");
                    status.setClickable(true);
                }else if(!fallbackStarted){
                    fallbackStarted=true;copyThenPlay();
                }else showMessage("Unable to decode or play this file: "+error.getMessage());
            }
        });
        // A seek within already queued video samples may not reinitialize
        // the decoder and consequently may not issue onRenderedFirstFrame.
        // Observe an actual renderer frame after that seek's discontinuity,
        // never merely the optimistic value returned by getCurrentPosition.
        if(video)player.setVideoFrameMetadataListener((presentationTimeUs,releaseTimeNs,format,mediaFormat)->{
            int witness=bufferedFrameWitness.getAndSet(0);
            if(witness==0)return;
            frameHandler.post(()->{
                if(closed||witness!=seekGeneration||pendingPosition<0||!seekAcknowledged||seekRequests.pending())return;
                frameArrived=true;
                if(player.getPlaybackState()==Player.STATE_READY)finishFrameWait();
            });
        });
        // TeraBox uses native ranges. Nexus's private results and Library
        // originals stay with their provider. Other granted Android files
        // may use progressive fallback if the decoder reports a failure.
        if(initialPosition>0)frameReason="resume";
        if(teraboxDirect){
            playTeraboxRanges(Math.max(0L,initialPosition),initiallyPlaying);
            if(video)loadOpeningPoster();
        }else play(original,Math.max(0L,initialPosition),initiallyPlaying);
        }catch(RuntimeException|Error setup){
            // The owner cannot close an instance whose constructor threw.
            try{close();}catch(RuntimeException release){setup.addSuppressed(release);}
            throw setup;
        }
    }

    /** Include the activity's asynchronous source/history lookup in startup latency. */
    public void includeSourceLookup(long startedAt){
        if(startedAt>=0&&startedAt<=sourceOpenedAt)sourceOpenedAt=startedAt;
    }

    /** Only the exact selected account + object + revision may supply
     * opening pixels. No generator, provider request or second video read. */
    private void loadOpeningPoster(){
        final int generation=seekGeneration;
        final android.content.Context app=activity.getApplicationContext();
        io.execute(()->{
            try{
                var file=FgTeraboxDocumentsProvider.scopedFile(original);
                var revision=FgTeraboxDocumentsProvider.revisionForUri(original);
                if(closed||revision==null||!FgRounderVideoPreviews.isVideo(file.path))return;
                var cloud=FgTeraboxClient.forScope(app,file.scope);
                cloud.requireScope(file.scope);
                String checksum=revision.md5;
                if(checksum==null){
                    var indexed=FgTeraboxSearchIndex.cachedPreviewMetadata(app,file.scope,file.path,revision.size);
                    if(indexed!=null&&indexed.modified==revision.modified&&indexed.objectId.equals(Long.toString(revision.objectId)))
                        checksum=indexed.checksum;
                }
                for(String quality:checksum==null?new String[]{"visible","server-only"}:new String[]{"visible"}){
                    String key=FgDerivedPreviewCache.cloudPreparedIdentity(file.scope,file.path,
                        Long.toString(revision.objectId),file.size,revision.modified,quality,checksum);
                    android.graphics.Bitmap image=FgDerivedPreviewCache.loadValidated(app,key,null,
                        "server-only".equals(quality),FgRounderVideoPreviews::usableFrame);
                    cloud.requireScope(file.scope);
                    if(image==null)continue;
                    frameHandler.post(()->{
                        if(closed||generation!=seekGeneration||pendingPosition<0||firstFrameReported||
                           status.isClickable()||image.isRecycled())return;
                        frameCurtain.setImageBitmap(image);posterVisible=true;
                        showMessage("Opening original at "+clockText(pendingPosition));
                    });
                    return;
                }
            }catch(Exception|OutOfMemoryError ignored){
                // An absent poster cannot block or replace original playback.
            }
        });
    }

    private void clearOpeningPoster(){
        if(posterVisible){frameCurtain.setImageDrawable(null);posterVisible=false;}
    }

    private void replayFromStart(){
        if(closed)return;
        // Restart the actual admitted media source. Seeking at EOF without a
        // new prepare is not supported by all stream timelines.
        if(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)){
            requestSeek(0);player.play();
        }else if(teraboxDirect)playTeraboxRanges(0,true);
        else if(growing!=null&&transientMediaFile!=null&&!growing.cancelled){
            beginFrameWait(0,true);player.seekTo(0);player.prepare();player.play();
        }else play(original,0,true);
    }
    private void dispatchEnd(){
        if(closed||lifecyclePaused||pendingEndMode<0||endDispatchPosted)return;
        endDispatchPosted=true;
        final int generation=seekGeneration;
        // Never dispose/recreate ExoPlayer inside its state listener.
        root.post(()->{
            endDispatchPosted=false;
            if(closed||lifecyclePaused||pendingEndMode<0)return;
            if(generation!=seekGeneration){dispatchEnd();return;}
            if(!completed||!endHandled||player.getPlaybackState()!=Player.STATE_ENDED)return;
            int mode=pendingEndMode;pendingEndMode=-1;
            if(mode==1)replayFromStart();
            else if(completionNavigator!=null)
                completionNavigator.navigate(mode==2?0:1,mode==2);
            else{player.pause();showMessage("Playback finished");}
        });
    }

    public static ProgressiveMediaSource cloudMediaSource(android.content.Context context, Uri uri) {
        return cloudMediaSource(context,uri,FgMediaByteWindow.session());
    }
    private static ProgressiveMediaSource cloudMediaSource(android.content.Context context,Uri uri,FgMediaByteWindow window){
        return new ProgressiveMediaSource.Factory(() -> new FgTeraboxMediaDataSource(context,uri,uri,window))
            .createMediaSource(MediaItem.fromUri(uri));
    }

    private void playTeraboxRanges(long position,boolean shouldPlay){
        try{
            if(activeCloudUse==null){
                Uri current=FgTeraboxDocumentsProvider.currentExactReadUri(activity,original);
                var file=FgTeraboxDocumentsProvider.scopedFile(current);
                var revision=FgTeraboxDocumentsProvider.revisionForUri(current);
                activeCloudUse=FgActiveOriginalUse.read(activity,file.scope,file.path,revision==null?0L:revision.objectId);
            }
            if(retainedMedia==null)retainedMedia=FgMediaByteWindow.session();
            beginFrameWait(position,true);
            Log.i("FG_MEDIA","TERABOX_DIRECT_RANGE_PLAY");
            if(!externalSubtitles.isEmpty()&&!sidecarFallback){
                var item=new MediaItem.Builder().setUri(original).setSubtitleConfigurations(externalSubtitles).build();
                var factory=new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                    (androidx.media3.datasource.DataSource.Factory)()->new FgTeraboxMediaDataSource(activity,null,original,retainedMedia));
                player.setMediaSource(factory.createMediaSource(item),position);
            }else player.setMediaSource(cloudMediaSource(activity,original,retainedMedia),position);
            player.prepare();player.setPlayWhenReady(shouldPlay);
        }catch(Exception error){
            Log.e("FG_MEDIA","TERABOX_RANGE_PREPARE_FAILED",error);
            showMessage("Unable to start cloud playback. Tap to retry.");
            status.setClickable(true);
        }
    }
    private static long providerRetryAt(Throwable failure){
        for(int i=0;i<12&&failure!=null;i++,failure=failure.getCause())
            if(failure instanceof FgProviderRateGate.RateLimitedException rate)return rate.retryAtMs;
        return 0L;
    }
    private static boolean transientCloudFailure(PlaybackException failure){
        return providerRetryAt(failure)>0L||FgCloudTransportFault.interrupted(failure)||
            failure.errorCode==PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED||
            failure.errorCode==PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT;
    }
    private static boolean definiteSidecarFailure(Throwable failure){
        for(int i=0;i<12&&failure!=null;i++,failure=failure.getCause())
            if(failure instanceof FgTeraboxMediaDataSource.SourceFailure source)return source.sidecar;
        return false;
    }
    private void retainCloudRecovery(Throwable failure){
        if(closed)return;
        long backoff=Math.min(30_000L,750L<<Math.min(5,recoveryAttempt++));
        cloudRetryAt=Math.max(System.currentTimeMillis()+backoff,providerRetryAt(failure));
        showMessage("Waiting for TeraBox connection · retrying automatically");
        status.setClickable(true);
        if(lifecyclePaused){recoverOnResume=true;return;}
        scheduleCloudRecovery();
    }
    private void scheduleCloudRecovery(){
        if(closed)return;
        if(streamRecovery!=null)frameHandler.removeCallbacks(streamRecovery);
        final Runnable next=()->{
            streamRecovery=null;
            if(closed)return;
            if(lifecyclePaused){recoverOnResume=true;return;}
            retryExistingCloudSource(requestedPositionMs(),player.getPlayWhenReady(),false);
        };
        streamRecovery=next;
        frameHandler.postDelayed(next,Math.max(0L,cloudRetryAt-System.currentTimeMillis()));
    }
    /** Re-prepare the same admitted MediaSource, preserving its byte
     * session, selected audio/subtitles and previous play/pause intent.
     * Only an explicit retry of a stuck live loader stops that loader. */
    private void retryExistingCloudSource(long position,boolean shouldPlay,boolean manual){
        if(closed)return;
        frameHandler.removeCallbacks(dispatchSeek);seekRequests.clear();
        if(streamRecovery!=null){frameHandler.removeCallbacks(streamRecovery);streamRecovery=null;}
        recoverOnResume=false;cloudRetryAt=0L;
        frameReason="retry";
        if(activeCloudUse==null||player.getMediaItemCount()==0){
            playTeraboxRanges(position,shouldPlay&&!lifecyclePaused);return;
        }
        beginFrameWait(position,true);
        if(manual&&player.getPlaybackState()!=Player.STATE_IDLE)player.stop();
        player.seekTo(position);
        player.prepare();
        player.setPlayWhenReady(shouldPlay&&!lifecyclePaused);
    }

    private static String clockText(long ms){
        long seconds=Math.max(0,ms/1000L);
        return String.format(java.util.Locale.ROOT,"%02d:%02d",
            seconds/60L,seconds%60L);
    }
    private String playbackModeName(){
        return playbackMode==0?"Next":playbackMode==1?"Cycle":"Random";
    }
    private String playbackSymbol(){
        // Drawable Unicode monochrome glyphs, not a word-sized button row.
        return playbackMode==0?"⇥":playbackMode==1?"↻":"⤨";
    }
    private void refreshPlaybackMode(Button[] buttons){
        for(int i=0;i<buttons.length;i++){
            boolean selected=i==playbackMode;
            buttons[i].setTextColor(android.graphics.Color.WHITE);
            buttons[i].setBackgroundTintList(
                android.content.res.ColorStateList.valueOf(
                    selected?0xff456ae8:0xff273449));
            buttons[i].setAlpha(selected?1f:0.78f);
            buttons[i].setSelected(selected);
        }
    }
    public View getView(){return root;}
    private void beginFrameWait(long position,boolean acknowledged){
        if(closed)return;
        // Callers capture the previous cursor BEFORE issuing a seek.
        // A discontinuity callback already sees the optimistic new position.
        pendingPosition=Math.max(0L,position);
        pendingEndMode=-1;endHandled=false;
        completed=false;frameArrived=false;seekAcknowledged=acknowledged;
        final int generation=++seekGeneration;
        bufferedFrameWitness.set(0);
        clearOpeningPoster();
        if(video)frameCurtain.setVisibility(firstFrameReported?View.GONE:View.VISIBLE);
        status.setClickable(false);
        showMessage("Opening "+clockText(pendingPosition)+" · waiting for "+(video?"video frame":"audio"));
        if(frameDeadline!=null)frameHandler.removeCallbacks(frameDeadline);
        frameDeadline=()->{
            if(closed||generation!=seekGeneration||pendingPosition<0)return;
            if(video&&!firstFrameReported)Log.i("FG_MEDIA","VIDEO_FRAME_WAIT elapsed_ms="+
                Math.max(0L,android.os.SystemClock.elapsedRealtime()-sourceOpenedAt)+
                " reason="+(player.getPlaybackState()==Player.STATE_BUFFERING?"buffering":"frame-pending"));
            showMessage("Still waiting for "+clockText(pendingPosition)+". Tap to retry.");
            status.setClickable(true);
        };
        frameHandler.postDelayed(frameDeadline,16000L);
    }
    private void finishFrameWait(){
        if(closed||pendingPosition<0)return;
        if(frameDeadline!=null)frameHandler.removeCallbacks(frameDeadline);
        confirmedPosition=Math.max(0L,player.getCurrentPosition());
        pendingPosition=-1L;frameArrived=false;seekAcknowledged=false;bufferedFrameWitness.set(0);
        clearOpeningPoster();
        frameCurtain.setVisibility(View.GONE);
        status.setClickable(false);showMessage("");
    }
    private void requestSeek(long requested){
        if(closed)return;
        long duration=player.getDuration();
        long target=FgSeekRequests.clamp(requested,duration);
        if(duration>0&&!player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))return;
        if(!seekRequests.pending()&&pendingPosition<0&&player.getPlaybackState()==Player.STATE_READY&&
            Math.abs(player.getCurrentPosition()-target)<120L)return;
        checkpointPositionMs();
        seekRequests.offer(target,duration);
        pendingEndMode=-1;endHandled=false;completed=false;
        bufferedFrameWitness.set(0);
        // Accumulate +/- gestures against the latest requested destination.
        // A rapid burst cancels its earlier dispatch rather than reopening
        // byte ranges for positions that will never be watched.
        frameHandler.removeCallbacks(dispatchSeek);
        frameHandler.postDelayed(dispatchSeek,pendingPosition>=0||player.getPlaybackState()==Player.STATE_BUFFERING?260L:140L);
    }
    private void dispatchLatestSeek(){
        if(closed)return;
        long target=seekRequests.consume();
        if(target<0)return;
        if(streamRecovery!=null||recoverOnResume){
            // Preserve a provider cooldown while still accepting the latest
            // seek intent. Recovery's one pending retry reads this target.
            pendingPosition=target;frameReason="seek";
            return;
        }
        if(teraboxDirect&&player.getPlayerError()!=null){
            retryExistingCloudSource(target,player.getPlayWhenReady(),false);return;
        }
        frameReason="seek";
        beginFrameWait(target,player.getCurrentTimeline().isEmpty());
        player.seekTo(target);
    }

    /** Restore the selected Nexus preview position in the existing player. */
    public void seekToPosition(long positionMs){
        if(!closed&&positionMs>=0)requestSeek(positionMs);
    }
    public long requestedPositionMs(){
        if(closed)return 0L;
        return seekRequests.targetOr(pendingPosition>=0?pendingPosition:Math.max(0L,player.getCurrentPosition()));
    }
    public long checkpointPositionMs(){
        if(closed)return -1L;
        if(!seekRequests.pending()&&pendingPosition<0&&confirmedPosition>=0&&player.getPlaybackState()==Player.STATE_READY)
            confirmedPosition=Math.max(0L,player.getCurrentPosition());
        return confirmedPosition;
    }
    public long positionMs(){return Math.max(0L,checkpointPositionMs());}
    public boolean completedPlayback(){return !closed&&completed;}
    public long durationMs(){return closed?0L:Math.max(0L,player.getDuration());}
    private java.util.function.Consumer<String> ownerPlaybackInteraction;
    public void ownerPlaybackInteraction(java.util.function.Consumer<String> callback){ownerPlaybackInteraction=callback;}
    private void ownerGesture(String action){if(ownerPlaybackInteraction!=null)ownerPlaybackInteraction.accept(action);}
    public boolean actuallyPlaying(){return !closed&&player!=null&&player.isPlaying();}
    public boolean playbackRequested(){return !closed&&(pendingEndMode>=0||(!completed&&player.getPlayWhenReady()));}
    public int pendingCompletionMode(){return closed?-1:pendingEndMode;}
    public void pausePlayback(){
        if(!closed){
            resumeRequestedAtPause=playbackRequested();lifecyclePaused=true;player.pause();
            if(streamRecovery!=null){
                frameHandler.removeCallbacks(streamRecovery);streamRecovery=null;recoverOnResume=true;
            }
        }
    }
    public void resumeForeground(boolean requested){
        if(closed)return;
        lifecyclePaused=false;resumeRequestedAtPause=false;
        if(recoverOnResume&&teraboxDirect){
            recoverOnResume=false;
            player.setPlayWhenReady(requested&&!completed);
            scheduleCloudRecovery();
        }else if(pendingEndMode>=0)dispatchEnd();
        else if(requested&&!completed)player.play();
    }
    public void resumePlayback(){resumeForeground(true);}
    private static final class VideoTransport extends View{
        private final int role;
        private final float dp;
        private boolean playing;
        private final android.graphics.Paint paint=new android.graphics.Paint(3);
        VideoTransport(Activity context,int role,float dp){
            super(context);this.role=role;this.dp=dp;
            setClickable(true);setFocusable(true);
        }
        void setPlaying(boolean value){if(playing!=value){playing=value;invalidate();}}
        @Override protected void onDraw(android.graphics.Canvas c){
            super.onDraw(c);
            float cx=getWidth()/2f,cy=getHeight()/2f;
            float radius=Math.min(getWidth(),getHeight())*.48f;
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(role==1?0xe01d2d43:0xd21b2a3f);
            c.drawCircle(cx,cy,radius,paint);
            paint.setColor(0xfff0d3aa);
            paint.setStrokeWidth(2.25f*dp);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            if(role==1){
                paint.setStyle(android.graphics.Paint.Style.FILL);
                if(playing){
                    c.drawRoundRect(cx-6*dp,cy-9*dp,cx-2*dp,cy+9*dp,1.3f*dp,1.3f*dp,paint);
                    c.drawRoundRect(cx+2*dp,cy-9*dp,cx+6*dp,cy+9*dp,1.3f*dp,1.3f*dp,paint);
                }else{
                    android.graphics.Path play=new android.graphics.Path();
                    play.moveTo(cx-5*dp,cy-9*dp);
                    play.lineTo(cx+9*dp,cy);
                    play.lineTo(cx-5*dp,cy+9*dp);
                    play.close();c.drawPath(play,paint);
                }
            }else{
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                final float direction=role==0?-1f:1f;
                android.graphics.Path skip=new android.graphics.Path();
                skip.moveTo(cx-4*direction*dp,cy-8*dp);
                skip.lineTo(cx+4*direction*dp,cy);
                skip.lineTo(cx-4*direction*dp,cy+8*dp);
                c.drawPath(skip,paint);
                c.drawLine(cx+9*direction*dp,cy-9*dp,
                    cx+9*direction*dp,cy+9*dp,paint);
            }
        }
    }
    private TextView smallChromeIcon(String glyph,String description,float density){
        TextView view=new TextView(activity);
        view.setText(glyph);
        view.setTextColor(0xffffffff);
        view.setTextSize(23);
        view.setGravity(Gravity.CENTER);
        view.setContentDescription(description);
        view.setBackgroundColor(0x00000000);
        view.setClickable(true);
        view.setFocusable(true);
        return view;
    }
    private void forceImmersiveBars(){
        activity.getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_FULLSCREEN|
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE|
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        if(android.os.Build.VERSION.SDK_INT>=30){
            android.view.WindowInsetsController controller=
                activity.getWindow().getInsetsController();
            if(controller!=null){
                controller.hide(android.view.WindowInsets.Type.statusBars()|
                    android.view.WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }
    private void enterVideoFullscreen(){
        activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        activity.getWindow().addFlags(
            android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN |
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        forceImmersiveBars();
    }
    private void leaveVideoFullscreen(){
        activity.getWindow().getDecorView().setSystemUiVisibility(previousSystemUi);
        if(!wasFullscreen)activity.getWindow().clearFlags(
            android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if(!wasKeepScreenOn)activity.getWindow().clearFlags(
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        activity.setRequestedOrientation(previousOrientation);
    }
    private void showMessage(String message){
        activity.runOnUiThread(()->{
            if(closed)return;
            if(pendingPosition>=0&&message.startsWith("Streaming "))return;
            // Download progress must not cover the video seek bar or remain
            // visible throughout normal progressive playback.
            String shown=player.getPlaybackState()==Player.STATE_READY &&
                message.startsWith("Streaming ")?"":message;
            status.setText(posterVisible&&!shown.isEmpty()?"Preview · "+shown:shown);
            status.setVisibility(shown.isEmpty()?View.GONE:View.VISIBLE);
        });
    }
    private void play(Uri uri,long position,boolean shouldPlay){
        if(closed)return;
        try{
            beginFrameWait(position,true);
            Log.i("FG_MEDIA","PLAY_START "+uri.getScheme()+" "+uri.getAuthority());
            player.setMediaItem(MediaItem.fromUri(uri),position);
            player.prepare();
            player.setPlayWhenReady(shouldPlay);
        }catch(Exception e){
            Log.e("FG_MEDIA","MEDIA_PREPARE_FAILED",e);
            if(nexusOriginal){
                showMessage("Original playback unavailable. Tap to retry.");
                status.setClickable(true);
            }else if(!fallbackStarted){fallbackStarted=true;copyThenPlay();}
            else showMessage("Playback failed: "+e.getMessage());
        }
    }
    private static String digest(Uri uri){
        try{
            byte[] bytes=MessageDigest.getInstance("SHA-256")
                .digest(uri.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder text=new StringBuilder();
            for(int i=0;i<16;i++)text.append(String.format(Locale.ROOT,"%02x",bytes[i]&255));
            return text.toString();
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    /** MP4s with a fast-start index can begin once the first bytes arrive.
     * Do not wait for an entire multi-GB remote movie. An MP4 with its
     * moov index at the end still requires seekable provider or later bytes.
     */
    private void copyThenPlay(){
        if(nexusOriginal)return; // No scratch copy of a private Nexus original.
        final int version=session;
        showMessage("Connecting to media stream…");
        io.execute(()->{
            FgGrowingMediaDataSource.Progress progress=null;
            File scratch=null;
            try{
                if(closed||version!=session)return;
                File cacheDir=new File(activity.getExternalCacheDir()!=null?
                    activity.getExternalCacheDir():activity.getCacheDir(),"fg-media-session-v3");
                if(!cacheDir.exists()&&!cacheDir.mkdirs())
                    throw new IOException("Media cache directory is not available");
                String low=filename.toLowerCase(Locale.ROOT);
                String extension=".mp4";
                for(String suffix:new String[]{".webm",".mkv",".mov",".m4a",
                    ".mp3",".flac",".wav",".ogg",".opus"}){
                    if(low.endsWith(suffix)){extension=suffix;break;}
                }
                // Player scratch is session-only. Never reuse a completed
                // remote movie as a cache in subsequent sessions.
                File ready=new File(cacheDir,"session-"+
                    java.util.UUID.randomUUID()+extension);
                scratch=ready;
                if(!ready.createNewFile())throw new IOException("Cannot create session media stream");
                transientMediaFile=ready;
                if(closed||version!=session)throw new IOException("Playback cancelled");
                progress=new FgGrowingMediaDataSource.Progress(ready);
                growing=progress;
                final FgGrowingMediaDataSource.Progress state=progress;
                // Start ExoPlayer immediately. Its decoder will block only
                // when it asks for bytes not yet received from the provider.
                activity.runOnUiThread(()->{
                    if(closed||version!=session)return;
                    try{
                        androidx.media3.datasource.DataSource.Factory factory=
                            ()->new FgGrowingMediaDataSource(state);
                        long position=requestedPositionMs();
                        boolean shouldPlay=player.getPlayWhenReady();
                        beginFrameWait(position,true);
                        player.setMediaSource(new ProgressiveMediaSource.Factory(factory)
                            .createMediaSource(MediaItem.fromUri(Uri.fromFile(ready))),position);
                        player.prepare();player.setPlayWhenReady(shouldPlay);
                        Log.i("FG_MEDIA","PROGRESSIVE_PLAYBACK_START "+filename);
                    }catch(Exception e){
                        Log.e("FG_MEDIA","PROGRESSIVE_PREPARE_FAILED",e);
                        showMessage("Media cannot start: "+e.getMessage());
                    }
                });
                long written=0,reported=0;
                try(InputStream in=activity.getContentResolver().openInputStream(original);
                    FileOutputStream out=new FileOutputStream(ready)){
                    if(in==null)throw new IOException("Media provider returned no stream");
                    byte[] buffer=new byte[128*1024];
                    int n;
                    while((n=in.read(buffer))!=-1){
                        if(closed||version!=session)
                            throw new IOException("Playback cancelled");
                        out.write(buffer,0,n);
                        // Flush each chunk before publishing its length to
                        // readers that may be waiting at that offset.
                        out.flush();
                        written+=n;
                        state.available=written;
                        state.wake();
                        if(written-reported>=2L*1024*1024){
                            reported=written;
                            final long copied=written;
                            Log.i("FG_MEDIA","STREAM_BYTES_READY "+copied);
                            showMessage("Streaming "+copied/1048576+" MB received…");
                            StatFs stat=new StatFs(cacheDir.getAbsolutePath());
                            if(stat.getAvailableBytes()<64L*1024*1024)
                                throw new IOException("Not enough space to cache video");
                        }
                    }
                }
                if(written==0)throw new IOException("Video file is empty");
                state.finished=true;state.wake();
                Log.i("FG_MEDIA","STREAM_DOWNLOAD_COMPLETE bytes="+written);
            }catch(Exception e){
                Log.e("FG_MEDIA","VIDEO_STREAM_FAILED",e);
                if(progress!=null){
                    progress.failure=e instanceof IOException?(IOException)e:new IOException(e);
                    progress.finished=true;progress.wake();
                }
                if(!closed&&version==session)
                    showMessage("Media stream failed: "+e.getMessage());
            }finally{
                // Closing during scratch creation must not leave a full or
                // partial original in the temporary session directory.
                if((closed||version!=session)&&scratch!=null)scratch.delete();
            }
        });
    }
    @Override public void close(){
        if(closed)return;
        closed=true;session++;
        if(audioSubscription!=null){try{audioSubscription.close();}catch(Exception ignored){}audioSubscription=null;}
        clearOpeningPoster();
        if(frameDeadline!=null)frameHandler.removeCallbacks(frameDeadline);
        frameHandler.removeCallbacks(dispatchSeek);seekRequests.clear();bufferedFrameWitness.set(0);
        if(streamRecovery!=null){frameHandler.removeCallbacks(streamRecovery);streamRecovery=null;}
        if(growing!=null){growing.cancelled=true;growing.wake();}
        if(audioPage!=null)audioPage.close();
        if(playbackTracks!=null)playbackTracks.close();
        try{player.stop();}catch(RuntimeException ignored){}
        try{player.release();}catch(RuntimeException ignored){}
        if(retainedMedia!=null){retainedMedia.close();retainedMedia=null;}
        if(activeCloudUse!=null){activeCloudUse.close();activeCloudUse=null;}
        io.shutdownNow();
        File scratch=transientMediaFile;
        transientMediaFile=null;
        if(scratch!=null && scratch.exists())scratch.delete();
        if(video)leaveVideoFullscreen();
    }
}
