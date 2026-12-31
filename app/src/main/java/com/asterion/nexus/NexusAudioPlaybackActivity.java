package com.asterion.nexus;

import android.app.Activity;
import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

/** Presentation of the independent, real foreground audio session. */
public final class NexusAudioPlaybackActivity extends Activity {
    private NexusAudioPlaybackService audio;
    private boolean bound,dragging;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private TextView title,artist,status,elapsed,total,section,play,mode,details;
    private ImageView cover;
    private SeekBar seek;
    private android.graphics.Bitmap shownArtwork;
    private final Runnable tick=new Runnable(){public void run(){refresh();handler.postDelayed(this,500L);}};
    private final ServiceConnection connection=new ServiceConnection(){
        @Override public void onServiceConnected(ComponentName n,IBinder b){
            audio=((NexusAudioPlaybackService.LocalBinder)b).service();audio.restore();refresh();
        }
        @Override public void onServiceDisconnected(ComponentName n){audio=null;refresh();}
    };
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.TRANSPARENT);getWindow().setNavigationBarColor(NexusViewRoles.CANVAS);
        FrameLayout root=new FrameLayout(this);root.setBackgroundColor(NexusViewRoles.CANVAS);
        LinearLayout stack=new LinearLayout(this);stack.setOrientation(LinearLayout.VERTICAL);
        root.addView(stack,new FrameLayout.LayoutParams(-1,-1));
        FrameLayout art=new FrameLayout(this);
        stack.addView(art,new LinearLayout.LayoutParams(-1,0,1.05f));
        cover=new ImageView(this);cover.setScaleType(ImageView.ScaleType.FIT_CENTER);cover.setContentDescription("Cover artwork");
        art.addView(cover,new FrameLayout.LayoutParams(-1,-1));
        View fade=new View(this);fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.TRANSPARENT,Color.TRANSPARENT,NexusViewRoles.CANVAS}));
        art.addView(fade,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout header=row();header.setPadding(dp(6),0,dp(6),0);
        header.addView(action("←","Back",this::finish),new LinearLayout.LayoutParams(dp(48),dp(48)));
        section=text(16);section.setText("Audio");header.addView(section,new LinearLayout.LayoutParams(0,-2,1));
        details=action("⋯","File actions",()->{if(audio!=null){var info=audio.info();
            if(info!=null)NexusFileDetails.show(this,info.uri(),info.mime(),info.title());}});
        header.addView(details,new LinearLayout.LayoutParams(dp(48),dp(48)));
        art.addView(header,new FrameLayout.LayoutParams(-1,dp(48),Gravity.TOP));
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24),dp(12),dp(24),dp(20));stack.addView(content,new LinearLayout.LayoutParams(-1,0,1f));
        title=text(29);title.setTypeface(android.graphics.Typeface.create("sans-serif-medium",0));title.setMaxLines(2);
        content.addView(title,new LinearLayout.LayoutParams(-1,-2));
        artist=text(16);artist.setTextColor(NexusViewRoles.MUTED);content.addView(artist,new LinearLayout.LayoutParams(-1,-2));
        status=text(13);status.setTextColor(NexusViewRoles.MUTED);content.addView(status);
        content.addView(new View(this),new LinearLayout.LayoutParams(1,0,1f));
        seek=new SeekBar(this);seek.setMax(10000);seek.setSplitTrack(false);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(NexusViewRoles.ACCENT));
        seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x55bdc8d0));
        GradientDrawable thumb=new GradientDrawable();thumb.setShape(GradientDrawable.OVAL);thumb.setSize(dp(8),dp(8));thumb.setColor(NexusViewRoles.TEXT);seek.setThumb(thumb);
        content.addView(seek,new LinearLayout.LayoutParams(-1,dp(40)));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int progress,boolean user){if(user&&audio!=null)elapsed.setText(clock(audio.duration()*progress/10000L));}
            public void onStartTrackingTouch(SeekBar s){dragging=true;}
            public void onStopTrackingTouch(SeekBar s){if(audio!=null)audio.seek(audio.duration()*s.getProgress()/10000L);dragging=false;}
        });
        LinearLayout times=row();elapsed=text(12);total=text(12);total.setTextColor(NexusViewRoles.MUTED);
        times.addView(elapsed);times.addView(new View(this),new LinearLayout.LayoutParams(0,1,1f));times.addView(total);
        content.addView(times);
        content.addView(new View(this),new LinearLayout.LayoutParams(1,0,.4f));
        LinearLayout transport=row();
        transport.addView(action("◀|","Previous",()->{if(audio!=null)audio.previous();}),new LinearLayout.LayoutParams(0,dp(56),1));
        transport.addView(action("↶10","Back ten seconds",()->{if(audio!=null)audio.seek(Math.max(0,audio.position()-10000));}),new LinearLayout.LayoutParams(0,dp(56),1));
        play=action("▶","Play or pause",()->{if(audio!=null){if(audio.playing())audio.pause();else audio.play();}});
        transport.addView(play,new LinearLayout.LayoutParams(0,dp(56),1.25f));
        transport.addView(action("10↷","Forward ten seconds",()->{if(audio!=null)audio.seek(Math.min(audio.duration(),audio.position()+10000));}),new LinearLayout.LayoutParams(0,dp(56),1));
        transport.addView(action("|▶","Next",()->{if(audio!=null)audio.next();}),new LinearLayout.LayoutParams(0,dp(56),1));
        mode=action("→","Playback order",()->{if(audio!=null)audio.cycleMode();});mode.setTextColor(NexusViewRoles.ACCENT);
        transport.addView(mode,new LinearLayout.LayoutParams(0,dp(56),1));
        content.addView(transport);
        content.addView(new View(this),new LinearLayout.LayoutParams(1,0,.5f));
        NexusViewRoles.install(this,root);
    }
    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private TextView text(int size){TextView v=new TextView(this);v.setTextColor(NexusViewRoles.TEXT);v.setTextSize(size);return v;}
    private LinearLayout row(){LinearLayout r=new LinearLayout(this);r.setGravity(Gravity.CENTER_VERTICAL);return r;}
    private TextView action(String glyph,String description,Runnable run){
        TextView v=text(23);v.setText(glyph);v.setGravity(Gravity.CENTER);v.setContentDescription(description);
        NexusViewRoles.action(v);v.setOnClickListener(clicked->{run.run();refresh();});return v;
    }
    @Override public void onStart(){super.onStart();bound=bindService(new Intent(this,NexusAudioPlaybackService.class),connection,Context.BIND_AUTO_CREATE);handler.post(tick);}
    @Override public void onStop(){handler.removeCallbacks(tick);if(bound){unbindService(connection);bound=false;}audio=null;super.onStop();}
    private static String clock(long millis){long s=Math.max(0,millis/1000);return String.format(java.util.Locale.ROOT,"%02d:%02d",s/60,s%60);}
    private void refresh(){
        if(audio==null){title.setText("Opening audio…");return;}
        section.setText(audio.music()?"Music":"Audio");
        var info=audio.info();
        title.setText(audio.music()?audio.title():audio.filename());
        details.setVisibility(audio.archiveMember()?View.INVISIBLE:View.VISIBLE);
        artist.setText(audio.music()?audio.artist():"");artist.setVisibility(artist.length()==0?View.GONE:View.VISIBLE);
        status.setText(audio.error());status.setVisibility(status.length()==0?View.GONE:View.VISIBLE);
        if(shownArtwork!=audio.artwork()){shownArtwork=audio.artwork();cover.setImageBitmap(shownArtwork);}
        play.setText(audio.playing()?"Ⅱ":"▶");play.setContentDescription(audio.playing()?"Pause":"Play");
        mode.setText(audio.mode()==0?"→":audio.mode()==2?"⤨":"↻");
        mode.setContentDescription(audio.mode()==0?"In order":audio.mode()==2?"Random":"Replay");
        if(!dragging){
            long d=audio.duration(),p=audio.position();
            seek.setEnabled(d>0);seek.setProgress(d>0?(int)Math.min(10000,10000.0*p/d):0);
            elapsed.setText(clock(p));total.setText(clock(d));
        }
    }
}
