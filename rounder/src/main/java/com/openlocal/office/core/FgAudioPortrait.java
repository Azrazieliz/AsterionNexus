package com.openlocal.office.core;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.media3.common.Format;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import java.util.function.Consumer;

/** Native music workspace. It renders only artwork already embedded in the
 * current stream. No website lookups, guessed credits or second file read. */
@androidx.media3.common.util.UnstableApi
final class FgAudioPortrait implements Player.Listener,AutoCloseable {
    private final Activity activity;
    private final FrameLayout root;
    private final PlayerView display;
    private final ExoPlayer player;
    private final String original;
    private final ImageView image;
    private final TextView title,artist,album,name,facts,status;
    private final ArrayList<Button> actions=new ArrayList<>();
    private final ExecutorService art=Executors.newSingleThreadExecutor();
    private Future<?> pending;
    private byte[] current;
    private Bitmap cover;
    private int generation;
    private boolean closed;
    private Consumer<FgMediaPlayer.AudioObservation> observe;

    FgAudioPortrait(Activity owner,FrameLayout root,ExoPlayer player,PlayerView display,
            String original,TextView status,Button mute,FgMediaPlayer.MediaNavigator navigator,
            Supplier<String> mode,Runnable change,Runnable trackPicker,Runnable details,Runnable close){
        this.activity=owner;this.root=root;this.player=player;this.display=display;
        this.original=original;this.status=status;
        ScrollView page=new ScrollView(owner);
        page.setFillViewport(true);
        LinearLayout stack=new LinearLayout(owner);
        stack.setOrientation(LinearLayout.VERTICAL);
        stack.setGravity(Gravity.CENTER_HORIZONTAL);
        stack.setPadding(dp(14),dp(6),dp(14),dp(16));
        page.addView(stack,new FrameLayout.LayoutParams(-1,-2));
        root.addView(page,new FrameLayout.LayoutParams(-1,-1));
        root.setOnApplyWindowInsetsListener((view,insets)->{
            android.graphics.Insets safe=android.os.Build.VERSION.SDK_INT>=30?
                insets.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout()):
                insets.getSystemWindowInsets();
            view.setPadding(safe.left,safe.top,safe.right,safe.bottom);
            return insets;
        });
        LinearLayout header=new LinearLayout(owner);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(action("Back",close));
        header.addView(new View(owner),new LinearLayout.LayoutParams(0,1,1f));
        style(mute);header.addView(mute);
        stack.addView(header,new LinearLayout.LayoutParams(-1,-2));

        image=new ImageView(owner);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription("Embedded cover artwork");
        image.setVisibility(View.GONE);
        stack.addView(image,new LinearLayout.LayoutParams(-1,dp(240)));
        root.addOnLayoutChangeListener((view,l,t,r,b,oldL,oldT,oldR,oldB)->{
            int usable=r-l-view.getPaddingLeft()-view.getPaddingRight()-dp(28);
            int h=b-t-view.getPaddingTop()-view.getPaddingBottom();
            int edge=Math.min(usable,Math.min(dp(440),Math.max(dp(112),h-dp(396))));
            if(edge>0&&image.getLayoutParams().height!=edge)
                image.setLayoutParams(new LinearLayout.LayoutParams(-1,edge));
        });
        title=text(stack,22,3);title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        title.setPadding(dp(8),dp(16),dp(8),dp(4));
        artist=text(stack,17,2);
        album=text(stack,14,2);
        name=text(stack,13,2);name.setPadding(dp(8),dp(10),dp(8),dp(2));
        facts=text(stack,12,2);
        if(details!=null){
            title.setMinHeight(dp(48));title.setFocusable(true);title.setOnClickListener(v->details.run());
            title.setContentDescription("File details: "+original);
        }
        status.setGravity(Gravity.CENTER);status.setMinHeight(dp(48));status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stack.addView(status,new LinearLayout.LayoutParams(-1,-2));

        // Keep Media3's speed, seek and transport controls. Its previous/next
        // refer to ExoPlayer's single source, not the selected Library queue.
        display.setShowNextButton(false);display.setShowPreviousButton(false);
        display.setControllerHideOnTouch(false);display.setControllerShowTimeoutMs(0);
        display.showController();
        stack.addView(display,new LinearLayout.LayoutParams(-1,dp(164)));
        HorizontalScrollView strip=new HorizontalScrollView(owner);
        strip.setFillViewport(true);
        LinearLayout tools=new LinearLayout(owner);tools.setGravity(Gravity.CENTER);
        if(navigator!=null){
            tools.addView(action("Previous",()->navigator.navigate(-1,false)));
            tools.addView(action("Next",()->navigator.navigate(1,false)));
        }
        Button changeMode=action("End: "+mode.get(),change);
        changeMode.setOnClickListener(v->{change.run();changeMode.setText("End: "+mode.get());});
        tools.addView(changeMode);
        tools.addView(action("Tracks",trackPicker));
        if(details!=null)tools.addView(action("Details",details));
        strip.addView(tools,new FrameLayout.LayoutParams(-2,-2));
        stack.addView(strip,new LinearLayout.LayoutParams(-1,-2));
        // Default for standalone Rounder; Nexus supplies its active shared roles.
        palette(0xff0d0e13,0xff161820,0xfff1eef5,0xffa9a7b7,0xffc3b0f6,null);
        player.addListener(this);
        refresh();
    }
    private int dp(int amount){return Math.round(activity.getResources().getDisplayMetrics().density*amount);}
    private TextView text(LinearLayout parent,float size,int lines){
        TextView view=new TextView(activity);
        view.setTextSize(size);view.setMaxLines(lines);view.setGravity(Gravity.CENTER);
        view.setEllipsize(TextUtils.TruncateAt.END);
        parent.addView(view,new LinearLayout.LayoutParams(-1,-2));
        return view;
    }
    private void style(Button button){
        button.setAllCaps(false);button.setTextSize(14);button.setBackgroundColor(0);
        button.setMinWidth(dp(48));button.setMinHeight(dp(48));button.setPadding(dp(12),0,dp(12),0);
        actions.add(button);
    }
    private Button action(String label,Runnable command){
        Button button=new Button(activity);style(button);
        button.setText(label);button.setOnClickListener(v->{if(!closed)command.run();});
        return button;
    }
    void palette(int canvas,int panel,int text,int muted,int accent,Consumer<FgMediaPlayer.AudioObservation> listener){
        root.setBackgroundColor(canvas);display.setShutterBackgroundColor(canvas);
        display.setBackgroundColor(canvas);status.setBackgroundColor(panel);status.setTextColor(text);
        title.setTextColor(text);artist.setTextColor(accent);name.setTextColor(muted);
        album.setTextColor(text);facts.setTextColor(muted);
        for(Button b:actions)b.setTextColor(accent);
        observe=listener;
        if(listener!=null)refresh();
    }
    private static void label(TextView view,String value){
        view.setText(value);
        view.setVisibility(value.isBlank()?View.GONE:View.VISIBLE);
    }
    static String clean(CharSequence raw){
        if(raw==null)return "";
        int end=Math.min(raw.length(),512);
        if(end>0&&Character.isHighSurrogate(raw.charAt(end-1)))end--;
        return raw.subSequence(0,end).toString().replaceAll("[\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069]+"," ").trim();
    }
    @Override public void onMediaMetadataChanged(MediaMetadata metadata){refresh();}
    @Override public void onTracksChanged(Tracks tracks){refresh();}
    @Override public void onPlaybackStateChanged(int state){refresh();}
    private void refresh(){
        if(closed)return;
        MediaMetadata metadata=player.getMediaMetadata();
        String heading=clean(metadata.title);
        String by=clean(metadata.artist);
        String record=clean(metadata.albumTitle);
        label(title,heading.isEmpty()?original:heading);
        label(artist,by);
        label(album,record);
        label(name,heading.isEmpty()||heading.equals(original)?"":original);
        Format format=player.getAudioFormat();
        ArrayList<String> info=new ArrayList<>();
        if(format!=null){
            if(format.sampleMimeType!=null)info.add(format.sampleMimeType);
            if(format.sampleRate>0)info.add(format.sampleRate+" Hz");
            if(format.channelCount>0)info.add(format.channelCount+" ch");
            if(format.averageBitrate>0)info.add(Math.round(format.averageBitrate/1000f)+" kb/s");
        }
        label(facts,String.join(" · ",info));
        if(current!=metadata.artworkData)load(metadata.artworkData);
        notifyMetadata();
    }
    private void notifyMetadata(){
        if(observe==null||player.getPlaybackState()!=Player.STATE_READY||player.isCurrentMediaItemLive())return;
        MediaMetadata value=player.getMediaMetadata();
        observe.accept(new FgMediaPlayer.AudioObservation(clean(value.title),clean(value.artist),
            clean(value.albumTitle),player.getDuration(),cover));
    }
    private void load(byte[] data){
        current=data;cover=null;
        image.setImageDrawable(null);image.setVisibility(View.GONE);
        int request=++generation;
        if(pending!=null)pending.cancel(true);
        if(data==null||data.length==0)return;
        pending=art.submit(()->{
            Bitmap bitmap=sample(data);
            if(bitmap==null)return;
            activity.runOnUiThread(()->{
                if(closed||request!=generation){bitmap.recycle();return;}
                cover=bitmap;
                image.setImageBitmap(bitmap);image.setVisibility(View.VISIBLE);
                notifyMetadata();
            });
        });
    }
    /** Never decode original dimensions just to draw a cover. Missing or
     * invalid artwork is a metadata-only presentation, not failed audio. */
    static Bitmap sample(byte[] data){
        try{
            if(Thread.currentThread().isInterrupted())return null;
            Runtime rt=Runtime.getRuntime();
            long free=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory());
            long pixels=Math.min(1_048_576L,free/64);
            if(pixels<4096L||data.length>free/3)return null;
            BitmapFactory.Options options=new BitmapFactory.Options();
            options.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(data,0,data.length,options);
            int w=options.outWidth,h=options.outHeight;
            if(w<=0||h<=0||Thread.currentThread().isInterrupted())return null;
            int scale=1;
            while((long)Math.max(1,w/scale)*Math.max(1,h/scale)>pixels||Math.max(w,h)/scale>1024)
                scale*=2;
            options.inJustDecodeBounds=false;options.inSampleSize=scale;
            options.inPreferredConfig=Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(data,0,data.length,options);
        }catch(RuntimeException|OutOfMemoryError unavailable){return null;}
    }
    @Override public void close(){
        closed=true;generation++;
        player.removeListener(this);
        if(pending!=null)pending.cancel(true);
        art.shutdownNow();observe=null;current=null;cover=null;image.setImageDrawable(null);
    }
}
