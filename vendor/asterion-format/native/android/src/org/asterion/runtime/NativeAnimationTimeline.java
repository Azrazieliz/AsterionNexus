package org.asterion.runtime;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.widget.*;
import java.io.IOException;
import java.math.BigInteger;
import java.util.concurrent.ExecutorService;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Read-only E04 frame review. Keep conventional player state and native
 * sample selection separate. A displayed pair always belongs to a single
 * common cut; neither side is allowed to jump, stretch or wrap on its own.
 */
final class NativeAnimationTimeline {
    private static final int EDGE=192;

    static final class Source {
        final String namespace,revision,object,title,construction,resource;
        final boolean spatial;
        final int count,width,height;
        Source(JSONObject presentation)throws Exception{
            JSONObject nativeState=presentation.getJSONObject("retainedAnimation");
            namespace=presentation.getString("namespace");
            revision=presentation.getString("revision");
            object=presentation.getString("object");
            title=presentation.optString("title",object);
            construction=nativeState.getString("construction");
            resource=nativeState.getString("resource");
            spatial=nativeState.getBoolean("spatial");
            count=integer(nativeState.get("frameCount"));
            width=integer(nativeState.get("width"));
            height=integer(nativeState.get("height"));
            if(construction.isEmpty()||resource.isEmpty()||namespace.isEmpty()||revision.isEmpty()||object.isEmpty()||count==0||width==0||height==0)
                throw new IOException("Missing native sequence identity or extent.");
        }
        JSONObject request(int frame)throws Exception{
            return new JSONObject().put("namespace",namespace).put("revision",revision).put("expected",revision)
                .put("object",object).put("method",spatial?"nativeRetainedSpatialAnimationCorrection":"nativeRetainedAnimationCorrection")
                .put("operation","inspect-frame").put("frame",frame).put("maxEdge",EDGE);
        }
    }

    private static int integer(Object value)throws IOException{
        if(value instanceof Integer||value instanceof Long){
            long n=((Number)value).longValue();
            if(n>=0&&n<=Integer.MAX_VALUE)return (int)n;
        }
        throw new IOException("Invalid retained sequence index.");
    }

    // There are at most two positive signed-int sample counts. Their product
    // fits in a long. Store only one current cut, never a joint frame table.
    static final class Cut {
        final long total,previous,next,position;
        final int[] indices;
        Cut(int[] counts,long at){
            if(counts.length<1||counts.length>2)throw new IllegalArgumentException("Expected one or two sources.");
            long ticks=1;
            for(int count:counts){
                if(count<1)throw new IllegalArgumentException("Empty sequence.");
                ticks*=count;
            }
            if(at<0||at>=ticks)throw new IllegalArgumentException("The terminal cut is not a frame.");
            total=ticks;
            position=at;
            long left=0,right=total;
            indices=new int[counts.length];
            for(int i=0;i<counts.length;i++){
                long step=total/counts[i];
                indices[i]=(int)(at/step);
                if(at>0)left=Math.max(left,(at-1)/step*step);
                right=Math.min(right,(at/step+1)*step);
            }
            previous=left;
            next=right;
        }
    }

    static final class Time implements Comparable<Time> {
        final BigInteger n,d;
        private static BigInteger component(Object value)throws IOException{
            if(!(value instanceof String)||!((String)value).matches("0|[1-9][0-9]{0,19}"))
                throw new IOException("Invalid exact source time.");
            return new BigInteger((String)value);
        }
        Time(JSONArray parts)throws Exception{
            if(parts.length()!=2)throw new IOException("Missing source clock.");
            n=component(parts.get(0));d=component(parts.get(1));
            if(d.signum()==0)throw new IOException("Invalid source clock denominator.");
        }
        public int compareTo(Time other){return n.multiply(other.d).compareTo(other.n.multiply(d));}
        boolean at(Time duration,int index,int count){
            return n.multiply(duration.d).multiply(BigInteger.valueOf(count))
                .equals(d.multiply(duration.n).multiply(BigInteger.valueOf(index)));
        }
        public String toString(){return n+(d.equals(BigInteger.ONE)?"":"/"+d)+" s";}
        long delay(Cut cut){
            BigInteger elapsed=n.multiply(BigInteger.valueOf(cut.next-cut.position)).multiply(BigInteger.valueOf(1000));
            BigInteger unit=d.multiply(BigInteger.valueOf(cut.total));
            BigInteger millis=elapsed.add(unit).subtract(BigInteger.ONE).divide(unit);
            return millis.bitLength()>31?-1:millis.longValue();
        }
    }

    // Verify the exact response independently of the conventional encoder's
    // frame count, rounded millisecond clock or any correction authorization.
    static final class Overlay {
        static final int[] COLORS={0xff45f6f1,0xffffae54,0xffbba4ff,0xffffffff};
        final int count;
        final float[][] strokes;
        final String note;
        Overlay(JSONObject data,int frame,int track)throws Exception{
            if(!"asterion.native-motion-overlay/1".equals(data.opt("schema"))||
                    integer(data.get("frame"))!=frame||integer(data.get("track"))!=track)
                throw new IOException("The overlay is from a different frame or track.");
            count=integer(data.get("trackCount"));
            JSONArray lines=data.getJSONArray("strokes"),labels=data.getJSONArray("notes");
            if(lines.length()>80||labels.length()>4||(track>=count&&(lines.length()>0||labels.length()>0)))
                throw new IOException("Invalid retained track extent.");
            StringBuilder description=new StringBuilder(track>=count?"No retained track here.":
                    "Track "+(track+1L)+" / "+count);
            for(int i=0;i<labels.length();i++){
                if(!(labels.get(i) instanceof String)||labels.getString(i).length()>400)
                    throw new IOException("Invalid retained track label.");
                description.append("\n").append(labels.getString(i));
            }
            if(data.has("dependencies")){
                if(!(data.get("dependencies") instanceof JSONArray))
                    throw new IOException("Invalid retained source links.");
                JSONArray links=data.getJSONArray("dependencies");
                if(links.length()>6||track>=count)throw new IOException("Invalid retained source extent.");
                for(int i=0;i<links.length();i++){
                    if(!(links.get(i) instanceof String)||links.getString(i).length()>400)
                        throw new IOException("Invalid retained source label.");
                    description.append("\n").append(links.getString(i));
                }
            }
            note=description.toString();
            strokes=new float[lines.length()][5];
            for(int i=0;i<lines.length();i++){
                JSONArray line=lines.getJSONArray(i);
                if(line.length()!=5||integer(line.get(0))>=COLORS.length)
                    throw new IOException("Invalid retained track stroke.");
                strokes[i][0]=integer(line.get(0));
                for(int j=1;j<=4;j++){
                    Object v=line.get(j);
                    if(!(v instanceof Number))throw new IOException("Invalid overlay point.");
                    double p=((Number)v).doubleValue();
                    if(!(p>=0&&p<=1))throw new IOException("Out-of-range overlay point.");
                    strokes[i][j]=(float)p;
                }
            }
        }
        void draw(Canvas target,int width,int height){
            Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStrokeCap(Paint.Cap.ROUND);
            for(float[] row:strokes){
                float x=row[1]*width,y=row[2]*height,u=row[3]*width,v=row[4]*height;
                for(int pass=0;pass<2;pass++){
                    p.setColor(pass==0?0xff172333:COLORS[(int)row[0]]);
                    p.setStrokeWidth(pass==0?2.75f:1.35f);
                    if(x==u&&y==v)target.drawCircle(x,y,pass==0?3.2f:2.4f,p);
                    else target.drawLine(x,y,u,v,p);
                }
            }
        }
    }

    static final class Sample {
        final Time duration;
        final String label;
        final int width,height;
        final int[] pixels;
        final Overlay overlay;
        Sample(Source source,int frame,JSONObject response)throws Exception{this(source,frame,response,-1);}
        Sample(Source source,int frame,JSONObject response,int track)throws Exception{
            if(Boolean.FALSE.equals(response.opt("available")))
                throw new IOException("No retained source samples for this result. The conventional movie is still available.");
            if(!source.namespace.equals(response.opt("namespace"))||!source.revision.equals(response.opt("revision"))||
               !source.object.equals(response.opt("object"))||frame<0||frame>=source.count||
               integer(response.get("frameCount"))!=source.count||integer(response.get("frame"))!=frame||
               !Boolean.FALSE.equals(response.opt("conventionalExport")))
                throw new IOException("The native sequence or sample identity changed.");
            JSONObject data=source.spatial?response.getJSONObject("sample"):response;
            JSONObject clock=source.spatial?response:response.getJSONObject("clock");
            duration=new Time(clock.getJSONArray(source.spatial?"sourceDuration":"duration"));
            Time start=new Time(clock.getJSONArray(source.spatial?"sourceTime":"start"));
            if(duration.n.signum()==0||!start.at(duration,frame,source.count))
                throw new IOException("The sample is off its exact source clock.");
            String caption=source.title+" · "+(frame+1)+" / "+source.count+"\n";
            if(source.spatial){
                Time a=new Time(clock.getJSONArray("mechanicalStart")),b=new Time(clock.getJSONArray("mechanicalEnd"));
                int interval=integer(clock.get("mechanicalInterval"));
                String hash=response.getString("sha256");
                if(a.compareTo(start)>0||start.compareTo(b)>=0||b.compareTo(duration)>0||
                   integer(response.get("width"))!=source.width||integer(response.get("height"))!=source.height||
                   !"image/png".equals(response.opt("mime"))||response.optString("resource","").isEmpty()||
                   !hash.matches("[a-f0-9]{64}")||!hash.equals(data.opt("frameSha256"))||
                   !"actual-retained-window-png".equals(data.opt("projection")))
                    throw new IOException("The journal image or its solved mechanical interval changed.");
                caption+=start+" · interval "+(interval+1L)+" ["+a+", "+b+")";
            }else{
                Time end=new Time(clock.getJSONArray("end"));
                if(!end.at(duration,frame+1,source.count))throw new IOException("Invalid source frame end.");
                caption+="["+start+", "+end+")";
            }
            overlay=track>=0&&response.has("overlay")?new Overlay(response.getJSONObject("overlay"),frame,track):null;
            label=caption+(track<0?"":"\n"+(overlay==null?"No retained track here.":overlay.note));
            JSONArray extent=data.getJSONArray("sourceExtent"),argb=data.getJSONArray("argb");
            width=integer(data.get("width"));height=integer(data.get("height"));
            if(extent.length()!=2||integer(extent.get(0))!=source.width||integer(extent.get(1))!=source.height||
               integer(data.get("frame"))!=frame||!Boolean.FALSE.equals(data.opt("conventionalExport"))||
               width<1||height<1||width>EDGE||height>EDGE||argb.length()!=width*height)
                throw new IOException("Invalid retained source pixel extent.");
            pixels=new int[argb.length()];
            for(int i=0;i<pixels.length;i++){
                Object value=argb.get(i);
                if(!(value instanceof Integer||value instanceof Long))throw new IOException("Missing retained sample pixel.");
                long pixel=((Number)value).longValue();
                if(pixel<0||pixel>0xffffffffL)throw new IOException("Invalid retained sample pixel.");
                pixels[i]=(int)pixel;
            }
        }
    }

    private final NativePackage file;
    private final ExecutorService worker;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Source[] sources;
    private final int[] counts;
    private final int base;
    private final TextView message;
    private final ImageView[] views;
    private final TextView[] captions;
    private final SeekBar seek;
    private final Button play,back,forward,previousTrack,nextTrack;
    private final CheckBox study;
    private int track,trackCount;
    private final AlertDialog dialog;
    private final Runnable advance=this::advance;
    private Bitmap[] displayed;
    private Cut current;
    private Time duration;
    private boolean playing,reading,dragging;
    private volatile boolean closed;

    NativeAnimationTimeline(Context context,NativePackage file,ExecutorService worker,Source[] sources)throws IOException{
        this.file=file;this.worker=worker;this.sources=sources;
        boolean pair=sources.length==2;
        if(pair&&(!sources[0].namespace.equals(sources[1].namespace)||!sources[0].revision.equals(sources[1].revision)||
                sources[0].object.equals(sources[1].object)))
            throw new IOException("Choose two distinct results of this exact revision.");
        counts=pair?new int[]{sources[0].count,sources[1].count}:new int[]{sources[0].count};
        base=pair&&counts[1]>counts[0]?1:0;
        current=new Cut(counts,0);
        LinearLayout form=new LinearLayout(context),stage=new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);form.addView(stage);
        views=new ImageView[sources.length];captions=new TextView[sources.length];
        int height=Math.round(200*context.getResources().getDisplayMetrics().density);
        for(int i=0;i<sources.length;i++){
            LinearLayout panel=new LinearLayout(context);panel.setOrientation(LinearLayout.VERTICAL);
            stage.addView(panel,new LinearLayout.LayoutParams(0,-2,1));
            ImageView image=views[i]=new ImageView(context);
            image.setContentDescription((i==0?"A: ":"B: ")+sources[i].title);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            panel.addView(image,new LinearLayout.LayoutParams(-1,height));
            captions[i]=new TextView(context);panel.addView(captions[i]);
        }
        message=new TextView(context);form.addView(message);
        seek=new SeekBar(context);seek.setMax(counts[base]-1);
        seek.setContentDescription(pair?"Seek both native sequences":"Seek native sequence");
        form.addView(seek);
        play=new Button(context);form.addView(play);
        LinearLayout steps=new LinearLayout(context);form.addView(steps);
        back=new Button(context);back.setText(pair?"Previous cut":"Previous frame");
        forward=new Button(context);forward.setText(pair?"Next cut":"Next frame");
        steps.addView(back,new LinearLayout.LayoutParams(0,-2,1));
        steps.addView(forward,new LinearLayout.LayoutParams(0,-2,1));
        study=new CheckBox(context);study.setText("Inspect motion overlays and sources");form.addView(study);
        LinearLayout tracks=new LinearLayout(context);form.addView(tracks);
        previousTrack=new Button(context);previousTrack.setText("Previous track");
        nextTrack=new Button(context);nextTrack.setText("Next track");
        tracks.addView(previousTrack,new LinearLayout.LayoutParams(0,-2,1));
        tracks.addView(nextTrack,new LinearLayout.LayoutParams(0,-2,1));
        TextView legend=new TextView(context);form.addView(legend);
        legend.setText("Cyan: solved point trail or observed surface only. Amber: contact or interval impact. "+
                "Violet: phase or mechanical coordinate history. The track number selects each list independently, not a correspondence.");
        tracks.setVisibility(android.view.View.GONE);legend.setVisibility(android.view.View.GONE);
        study.setOnCheckedChangeListener((button,checked)->{
            int visibility=checked?android.view.View.VISIBLE:android.view.View.GONE;
            tracks.setVisibility(visibility);legend.setVisibility(visibility);track=0;manual(current.position);
        });
        previousTrack.setOnClickListener(v->{if(track>0){track--;manual(current.position);}});
        nextTrack.setOnClickListener(v->{if(track+1<trackCount){track++;manual(current.position);}});
        TextView note=new TextView(context);
        note.setText("Native source samples, not exported frames. "+(pair?"Equal duration only. Each step follows either sequence’s next boundary. ":"")+
            "Review waits for decoding and can run slower than real time.");form.addView(note);
        play.setOnClickListener(v->{
            if(playing){pause();return;}
            playing=true;
            read(current.next==current.total?0:current.position);
        });
        back.setOnClickListener(v->manual(current.previous));
        forward.setOnClickListener(v->manual(current.next));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar bar){dragging=true;pause();}
            public void onProgressChanged(SeekBar bar,int progress,boolean user){
                if(user&&!dragging)manual(progress*(current.total/counts[base]));
            }
            public void onStopTrackingTouch(SeekBar bar){dragging=false;manual(bar.getProgress()*(current.total/counts[base]));}
        });
        ScrollView scroll=new ScrollView(context);scroll.addView(form);
        dialog=new AlertDialog.Builder(context).setTitle(pair?"Synchronized native frames":"Native frames")
            .setView(scroll).setNegativeButton("Close",null).create();
        dialog.setOnDismissListener(d->{closed=true;ui.removeCallbacks(advance);clear();});
    }

    void open(){dialog.show();read(0);}
    void close(){closed=true;ui.removeCallbacks(advance);dialog.dismiss();}

    private void controls(){
        play.setText(playing?"Pause":sources.length==2?"Play together":"Play");
        play.setEnabled(playing||!reading);
        seek.setEnabled(!reading&&counts[base]>1);
        back.setEnabled(!reading&&current.position>0);
        forward.setEnabled(!reading&&current.next<current.total);
        study.setEnabled(!reading);
        previousTrack.setEnabled(!reading&&track>0);
        nextTrack.setEnabled(!reading&&track+1<trackCount);
    }
    private void pause(){playing=false;ui.removeCallbacks(advance);controls();}
    private void manual(long position){pause();read(position);}
    private void advance(){if(playing&&!closed&&current.next<current.total)read(current.next);}
    private void clear(){
        for(int i=0;i<sources.length;i++){
            views[i].setImageDrawable(null);captions[i].setText("");
            if(displayed!=null)displayed[i].recycle();
        }
        displayed=null;
    }
    private void read(long position){
        if(closed||reading)return;
        Cut cut=new Cut(counts,position);
        reading=true;controls();message.setText("Opening native frames…");
        Time expected=duration;
        int selectedTrack=study.isChecked()?track:-1;
        worker.execute(()->{
            try{
                Sample[] samples=new Sample[sources.length];
                for(int i=0;i<samples.length;i++){
                    if(closed)return;
                    JSONObject request=sources[i].request(cut.indices[i]);
                    if(selectedTrack>=0)request.put("studyTrack",selectedTrack);
                    String reply=file.request(request.toString());
                    samples[i]=new Sample(sources[i],cut.indices[i],new JSONObject(reply),selectedTrack);
                    if(samples[i].duration.compareTo(expected==null?samples[0].duration:expected)!=0)
                        throw new IOException("Native durations differ. No retiming has been applied.");
                }
                ui.post(()->{if(!closed)present(cut,samples);});
            }catch(Exception e){
                ui.post(()->{
                    if(closed)return;
                    reading=false;pause();clear();
                    message.setText(e.getMessage());
                });
            }
        });
    }
    private void present(Cut cut,Sample[] samples){
        // No UI update between the two acquisitions. A failed arm cannot
        // advance its peer or leave a stale comparison on screen.
        Bitmap[] next=new Bitmap[samples.length];trackCount=0;
        for(int i=0;i<samples.length;i++){
            Sample sample=samples[i];
            // Only this disposable viewport is marked, never the source pixels.
            next[i]=Bitmap.createBitmap(sample.width,sample.height,Bitmap.Config.ARGB_8888);
            next[i].setPixels(sample.pixels,0,sample.width,0,0,sample.width,sample.height);
            if(sample.overlay!=null){
                sample.overlay.draw(new Canvas(next[i]),sample.width,sample.height);
                trackCount=Math.max(trackCount,sample.overlay.count);
            }
        }
        clear();displayed=next;
        for(int i=0;i<samples.length;i++){
            views[i].setImageBitmap(displayed[i]);captions[i].setText(samples[i].label);
        }
        current=cut;duration=samples[0].duration;reading=false;
        message.setText("Duration: "+duration);seek.setProgress(current.indices[base]);
        if(playing&&cut.next==cut.total)playing=false;
        controls();
        if(playing){
            long delay=duration.delay(cut);
            if(delay<0){pause();message.setText("Interval exceeds the playback timer. Step to the next cut.");}
            else ui.postDelayed(advance,delay);
        }
    }
}
