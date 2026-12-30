package com.asterion.nexus;

import android.app.Activity;
import android.content.*;
import android.graphics.Color;
import android.os.*;
import android.view.Gravity;
import android.widget.*;

/** A surface for an independent service. Leaving this surface never pauses
 * music, and the notification returns to the same live transport. */
public final class NexusAudioPlaybackActivity extends Activity {
    private NexusAudioPlaybackService audio;
    private boolean bound,dragging;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private TextView title,artist,status,timing;
    private ImageView cover;
    private Button play,repeat,shuffle,mute;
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
        getWindow().setStatusBarColor(NexusViewRoles.CANVAS);getWindow().setNavigationBarColor(NexusViewRoles.CANVAS);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(NexusViewRoles.CANVAS);int pad=NexusViewRoles.dp(root,16);root.setPadding(pad,pad,pad,pad);
        title=text(22);title.setGravity(Gravity.CENTER);root.addView(title);
        artist=text(16);artist.setGravity(Gravity.CENTER);root.addView(artist);
        cover=new ImageView(this);cover.setScaleType(ImageView.ScaleType.FIT_CENTER);cover.setContentDescription("Cover artwork");
        root.addView(cover,new LinearLayout.LayoutParams(-1,0,1f));
        status=text(14);status.setGravity(Gravity.CENTER);root.addView(status);
        timing=text(14);timing.setGravity(Gravity.CENTER);root.addView(timing);
        seek=new SeekBar(this);seek.setMax(10000);root.addView(seek,new LinearLayout.LayoutParams(-1,-2));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int progress,boolean user){if(user&&audio!=null)timing.setText(clock(audio.duration()*progress/10000L)+" / "+clock(audio.duration()));}
            public void onStartTrackingTouch(SeekBar s){dragging=true;}
            public void onStopTrackingTouch(SeekBar s){if(audio!=null)audio.seek(audio.duration()*s.getProgress()/10000L);dragging=false;}
        });
        LinearLayout actions=row(); button(actions,"Previous",()->{if(audio!=null)audio.previous();});
        play=button(actions,"Play",()->{if(audio!=null){if(audio.playing())audio.pause();else audio.play();}});
        button(actions,"Next",()->{if(audio!=null)audio.next();});root.addView(actions);
        LinearLayout extras=row(); shuffle=button(extras,"Shuffle",()->{if(audio!=null)audio.toggleShuffle();});
        repeat=button(extras,"Repeat",()->{if(audio!=null)audio.toggleRepeat();});
        button(extras,"Info",()->{
            if(audio==null)return;var info=audio.info();
            if(info!=null)NexusFileDetails.show(this,info.uri(),info.mime(),info.title());
        });root.addView(extras);
        LinearLayout bottom=row();mute=button(bottom,"Mute",()->{if(audio!=null)audio.toggleMuted();});button(bottom,"Back",this::finish);root.addView(bottom);
        NexusViewRoles.install(this,root);
    }
    private TextView text(int size){TextView v=new TextView(this);v.setTextColor(NexusViewRoles.TEXT);v.setTextSize(size);return v;}
    private LinearLayout row(){LinearLayout r=new LinearLayout(this);r.setGravity(Gravity.CENTER);return r;}
    private Button button(LinearLayout row,String label,Runnable command){
        Button b=new Button(this);b.setText(label);b.setTextColor(NexusViewRoles.TEXT);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(NexusViewRoles.RAISED));
        b.setOnClickListener(v->{command.run();refresh();});row.addView(b,new LinearLayout.LayoutParams(0,-2,1));return b;
    }
    @Override public void onStart(){super.onStart();bound=bindService(new Intent(this,NexusAudioPlaybackService.class),connection,Context.BIND_AUTO_CREATE);handler.post(tick);}
    @Override public void onStop(){handler.removeCallbacks(tick);if(bound){unbindService(connection);bound=false;}audio=null;super.onStop();}
    private static String clock(long millis){long s=Math.max(0,millis/1000);return String.format(java.util.Locale.ROOT,"%d:%02d",s/60,s%60);}
    private void refresh(){
        if(audio==null){title.setText("Opening audio…");return;}
        title.setText(audio.title());artist.setText(audio.artist());status.setText(audio.error());
        if(shownArtwork!=audio.artwork()){shownArtwork=audio.artwork();cover.setImageBitmap(shownArtwork);}
        play.setText(audio.playing()?"Pause":"Play");
        repeat.setText(audio.repeating()?"Repeat · On":"Repeat");
        shuffle.setText(audio.shuffling()?"Shuffle · On":"Shuffle");
        mute.setText(audio.muted()?"Unmute":"Mute");
        if(!dragging){
            long d=audio.duration(),p=audio.position();
            seek.setProgress(d>0?(int)Math.min(10000,10000.0*p/d):0);
            timing.setText(clock(p)+" / "+clock(d));
        }
    }
}
