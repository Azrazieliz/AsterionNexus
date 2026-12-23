package org.asterion.runtime;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.PopupWindow;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.VideoView;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** Future owner review inside the existing authorized Activity. No host app,
 * candidate-supplied rating, automatic acceptance or default selected answer.
 * Neutral media presentation conceals producer names and paired side labels;
 * native UX review keeps the actual PackageView fully interactive.
 */
public final class OwnerQualityReview implements AutoCloseable {
    private interface Main {void run() throws Exception;}
    private final Activity activity;private final NativePackage authority;
    private final PackageView nativeView;private final AndroidProductProbe observer;
    private final long maximumBytes,maximumPixels,wallMilliseconds;
    private final AtomicBoolean cancelled=new AtomicBoolean();private final Handler main=new Handler(Looper.getMainLooper());
    private final AtomicBoolean running=new AtomicBoolean();private volatile Throwable cleanupFailure;
    private final ArrayList<Bitmap> bitmaps=new ArrayList<>();private final ArrayList<MediaPlayer> players=new ArrayList<>();
    private final ArrayList<VideoView> videos=new ArrayList<>();private Dialog mediaDialog;private AlertDialog answerDialog;private PopupWindow ready;
    private final Map<String,MediaPlayer> audioById=new LinkedHashMap<>();private final Map<String,VideoView> videoById=new LinkedHashMap<>();
    private final Map<String,JSONObject> mediaObserved=new LinkedHashMap<>();
    private long playbackSampleAt;private final java.util.HashSet<String> previouslyPlaying=new java.util.HashSet<>();
    private final Runnable playbackSample=new Runnable(){@Override public void run(){
        if(mediaDialog==null||cancelled.get())return;long now=SystemClock.elapsedRealtime();long elapsed=Math.max(0,now-playbackSampleAt);playbackSampleAt=now;
        for(Map.Entry<String,JSONObject> entry:mediaObserved.entrySet())try{
            MediaPlayer audio=audioById.get(entry.getKey());VideoView video=videoById.get(entry.getKey());
            boolean playing=entry.getValue().optBoolean("decoded")&&((audio!=null&&audio.isPlaying())||(video!=null&&video.isPlaying()));
            if(playing&&previouslyPlaying.contains(entry.getKey()))entry.getValue().put("playedMilliseconds",entry.getValue().optLong("playedMilliseconds")+elapsed);
            if(playing)previouslyPlaying.add(entry.getKey());else previouslyPlaying.remove(entry.getKey());
        }catch(Exception error){previouslyPlaying.remove(entry.getKey());}
        main.postDelayed(this,100);
    }};
    private long observedBytes,decodedPixels;
    public OwnerQualityReview(Activity activity,NativePackage authority,PackageView view,AndroidProductProbe observer,JSONObject grant) throws Exception {
        if(Looper.myLooper()==Looper.getMainLooper())throw new IOException("E_THREAD: owner review requires its bounded worker thread");
        if(!grant.optBoolean("productExecution")||!grant.optBoolean("independentEvaluation")||!grant.optBoolean("ownerReview"))
            throw new IOException("E_PERMISSION: actual owner review requires separate later-phase authorization");
        this.activity=activity;this.authority=authority;this.nativeView=view;this.observer=observer;
        maximumBytes=positive(grant,"maximumBytes");maximumPixels=positive(grant,"maximumPixels");wallMilliseconds=positive(grant,"wallMilliseconds");
        if(maximumBytes>Integer.MAX_VALUE||maximumPixels>Integer.MAX_VALUE/4||wallMilliseconds>86_400_000)
            throw new IOException("E_RESOURCE_EXHAUSTED: bounded owner review allocation");
    }
    private static long positive(JSONObject value,String name) throws Exception {Object number=value.get(name);
        if(!(number instanceof Integer||number instanceof Long)||((Number)number).longValue()<=0)throw new IOException("E_TYPE: positive review bound "+name);return ((Number)number).longValue();}
    private long deadline(){return SystemClock.elapsedRealtime()+wallMilliseconds;}
    private void check(long deadline) throws IOException {if(cancelled.get()||Thread.currentThread().isInterrupted())throw new IOException("E_CANCELLED: owner review remains pending");
        if(SystemClock.elapsedRealtime()>deadline)throw new IOException("E_RESOURCE_EXHAUSTED: owner review wall allowance; no judgment invented");}
    private void ui(Main action,long deadline) throws Exception {check(deadline);CountDownLatch done=new CountDownLatch(1);final Throwable[] error={null};
        main.post(()->{try{check(deadline);action.run();}catch(Throwable failure){error[0]=failure;}finally{done.countDown();}});
        await(done,deadline);if(error[0]!=null)throw new IOException("E_DEVICE: actual owner review surface",error[0]);}
    private void await(CountDownLatch done,long deadline) throws Exception {while(!done.await(100,TimeUnit.MILLISECONDS))check(deadline);check(deadline);}
    private JSONObject call(String plan,String operation,String slot,JSONObject presentation,JSONObject answers) throws Exception {
        JSONObject request=new JSONObject().put("method","nativeReview").put("plan",plan).put("operation",operation);
        if(slot!=null)request.put("slot",slot);if(presentation!=null)request.put("presentation",presentation);if(answers!=null)request.put("answers",answers);
        return new JSONObject(authority.request(request.toString()));
    }
    private static String hex(byte[] bytes){StringBuilder value=new StringBuilder();for(byte b:bytes)value.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return value.toString();}
    private void exact(File file,JSONObject descriptor,long deadline) throws Exception {
        long size=positive(descriptor,"bytes");if(size>maximumBytes-observedBytes||!file.isFile()||file.length()!=size||!file.getAbsoluteFile().equals(file.getCanonicalFile()))
            throw new IOException("E_RESOURCE_EXHAUSTED: exact granted review artifact extent");
        MessageDigest digest=MessageDigest.getInstance("SHA-256");long total=0;
        try(FileInputStream input=new FileInputStream(file)){byte[] block=new byte[65536];int n;while((n=input.read(block))!=-1){check(deadline);
            if(total>size-n)throw new IOException("E_INTEGRITY: actual review artifact grew");digest.update(block,0,n);total+=n;}}
        observedBytes+=total;if(total!=size||!hex(digest.digest()).equals(descriptor.getString("sha256")))throw new IOException("E_INTEGRITY: displayed artifact is not the assigned bytes");
    }
    private LinearLayout column(){LinearLayout content=new LinearLayout(activity);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(24,16,24,16);return content;}
    private TextView text(String value){TextView text=new TextView(activity);text.setText(value);text.setTextColor(android.graphics.Color.WHITE);text.setTextSize(16);return text;}
    private void media(String slot,Map<String,File> files,JSONObject descriptors,long deadline) throws Exception {
        if(files.isEmpty()||files.size()!=descriptors.length())throw new IOException("E_EVIDENCE: complete assigned media selection required");
        // Read/hash before making a display. No metadata with producer names,
        // filenames, namespace or candidate/baseline labels enters the view.
        for(Map.Entry<String,File> item:files.entrySet())exact(item.getValue(),descriptors.getJSONObject(item.getKey()),deadline);
        ui(()->{
            LinearLayout content=column();content.setBackgroundColor(0xff17191d);content.addView(text("Sample "+slot));
            for(Map.Entry<String,File> item:files.entrySet()){
                String identity=item.getKey();JSONObject descriptor=descriptors.getJSONObject(identity);String mime=descriptor.getString("mediaType");File source=item.getValue();
                JSONObject observed=new JSONObject().put("decoded",false).put("playedMilliseconds",0);mediaObserved.put(identity,observed);
                if(mime.equals("image/png")||mime.equals("image/jpeg")||mime.equals("image/webp")){
                    BitmapFactory.Options size=new BitmapFactory.Options();size.inJustDecodeBounds=true;BitmapFactory.decodeFile(source.getPath(),size);
                    long pixels=(long)size.outWidth*size.outHeight;
                    if(size.outWidth<=0||size.outHeight<=0||pixels>maximumPixels-decodedPixels)throw new IOException("E_RESOURCE_EXHAUSTED: actual review image pixels");decodedPixels+=pixels;
                    Bitmap bitmap=BitmapFactory.decodeFile(source.getPath());if(bitmap==null)throw new IOException("E_CODEC: actual review image decoding");
                    bitmaps.add(bitmap);ImageView image=new ImageView(activity);image.setImageBitmap(bitmap);image.setAdjustViewBounds(true);image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    observed.put("decoded",true).put("width",bitmap.getWidth()).put("height",bitmap.getHeight());
                    content.addView(image,new LinearLayout.LayoutParams(-1,-2));
                }else if(mime.startsWith("audio/")){
                    MediaPlayer player=new MediaPlayer();players.add(player);audioById.put(identity,player);try(FileInputStream input=new FileInputStream(source)){player.setDataSource(input.getFD());}
                    Button play=new Button(activity);play.setText("Preparing audio");play.setEnabled(false);content.addView(play);
                    player.setOnPreparedListener(p->{play.setEnabled(true);play.setText("Play / pause");try{observed.put("decoded",true);}catch(Exception error){cancelled.set(true);}});
                    player.setOnErrorListener((p,what,extra)->{play.setText("Audio unavailable");play.setEnabled(false);return true;});
                    play.setOnClickListener(v->{if(player.isPlaying())player.pause();else player.start();});player.prepareAsync();
                }else if(mime.startsWith("video/")){
                    VideoView video=new VideoView(activity);videos.add(video);videoById.put(identity,video);MediaController control=new MediaController(activity);control.setAnchorView(video);
                    video.setMediaController(control);video.setVideoURI(Uri.fromFile(source));content.addView(video,new LinearLayout.LayoutParams(-1,Math.max(240,nativeView.getHeight()/2)));
                    video.setOnPreparedListener(p->{control.show(0);try{observed.put("decoded",true);}catch(Exception error){cancelled.set(true);}});
                }else if(mime.equals("text/plain")||mime.equals("text/markdown")){
                    long bytes=positive(descriptor,"bytes");if(bytes>maximumBytes-observedBytes)throw new IOException("E_RESOURCE_EXHAUSTED: review text decoding");
                    byte[] data=new byte[Math.toIntExact(bytes)];try(FileInputStream input=new FileInputStream(source)){int offset=0,n;
                        while(offset<data.length&&(n=input.read(data,offset,data.length-offset))>0)offset+=n;if(offset!=data.length)throw new IOException("E_INTEGRITY: review text truncated");}
                    observedBytes+=bytes;String value=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
                    TextView text=text(value);text.setTextIsSelectable(true);content.addView(text);observed.put("decoded",true).put("characters",value.length());
                }else throw new IOException("E_UNSUPPORTED: this conventional media type requires its actual native inspection; no substituted preview");
            }
            ScrollView scroll=new ScrollView(activity);scroll.addView(content);mediaDialog=new Dialog(activity);mediaDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            mediaDialog.setContentView(scroll);mediaDialog.setCancelable(false);mediaDialog.show();Window window=mediaDialog.getWindow();
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT);
            playbackSampleAt=SystemClock.elapsedRealtime();main.postDelayed(playbackSample,100);
        },deadline);
    }
    private JSONObject presentation(String slot,String mode,long visible,JSONArray identities,long deadline,boolean physicalD29) throws Exception {
        JSONObject actual=observer.reviewPresentation(slot,mode,visible,identities,physicalD29);
        if("conventional".equals(mode)){JSONObject content=new JSONObject();ui(()->{
            for(Map.Entry<String,JSONObject> entry:mediaObserved.entrySet()){
                content.put(entry.getKey(),new JSONObject(entry.getValue().toString()));
            }
        },deadline);actual.put("mediaObserved",content);}return actual;
    }
    private void inspect(long deadline) throws Exception {
        CountDownLatch done=new CountDownLatch(1);final boolean[] accepted={false};
        ui(()->{LinearLayout bar=new LinearLayout(activity);Button review=new Button(activity);review.setText("Record my review");Button stop=new Button(activity);stop.setText("Leave pending");bar.addView(review);bar.addView(stop);
            ready=new PopupWindow(bar,-2,-2,false);ready.setOutsideTouchable(false);ready.setTouchable(true);
            View anchor=mediaDialog==null?nativeView:mediaDialog.getWindow().getDecorView();ready.showAtLocation(anchor,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL,0,24);
            review.setOnClickListener(v->{accepted[0]=true;ready.dismiss();done.countDown();});stop.setOnClickListener(v->{ready.dismiss();done.countDown();});},deadline);
        await(done,deadline);if(!accepted[0])throw new IOException("E_CANCELLED: owner left review pending");
    }
    private JSONObject answers(JSONArray criteria,long deadline) throws Exception {
        if(criteria.length()==0||criteria.length()>256)throw new IOException("E_RESOURCE_EXHAUSTED: bounded actual review criteria");
        CountDownLatch done=new CountDownLatch(1);final JSONObject[] submitted={null};
        ui(()->{LinearLayout content=column();content.setBackgroundColor(0xff17191d);ArrayList<RadioGroup> states=new ArrayList<>(),approvals=new ArrayList<>();
            ArrayList<EditText> ratings=new ArrayList<>(),comments=new ArrayList<>();
            for(int index=0;index<criteria.length();index++){
                JSONObject criterion=criteria.getJSONObject(index);content.addView(text(criterion.getString("label")));RadioGroup state=new RadioGroup(activity);
                for(String label:new String[]{"Observed","Uncertain","Not observed","Inapplicable"}){RadioButton option=new RadioButton(activity);option.setText(label);option.setTextColor(android.graphics.Color.WHITE);option.setId(View.generateViewId());state.addView(option);}content.addView(state);states.add(state);
                RadioGroup approval=new RadioGroup(activity);EditText rating=new EditText(activity);rating.setTextColor(android.graphics.Color.WHITE);
                if("approval".equals(criterion.getString("kind"))){for(String label:new String[]{"Approve","Reject"}){RadioButton option=new RadioButton(activity);option.setText(label);option.setTextColor(android.graphics.Color.WHITE);option.setId(View.generateViewId());approval.addView(option);}content.addView(approval);}
                else{rating.setHint(criterion.getDouble("minimum")+" to "+criterion.getDouble("maximum"));rating.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL|InputType.TYPE_NUMBER_FLAG_SIGNED);content.addView(rating);}approvals.add(approval);ratings.add(rating);
                EditText comment=new EditText(activity);comment.setHint("Optional observation");comment.setTextColor(android.graphics.Color.WHITE);comment.setMaxLines(5);content.addView(comment);comments.add(comment);
            }
            ScrollView scroll=new ScrollView(activity);scroll.addView(content);answerDialog=new AlertDialog.Builder(activity).setTitle("Your observations").setView(scroll)
                .setPositiveButton("Record",null).setNegativeButton("Leave pending",(dialog,which)->done.countDown()).create();answerDialog.setCancelable(false);answerDialog.show();
            answerDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{try{JSONObject result=new JSONObject();
                for(int index=0;index<criteria.length();index++){
                    JSONObject criterion=criteria.getJSONObject(index);RadioGroup state=states.get(index);int chosen=state.indexOfChild(state.findViewById(state.getCheckedRadioButtonId()));
                    if(chosen<0)throw new IOException("Choose an observation state for every criterion");String status=new String[]{"observed","uncertain","not-observed","inapplicable"}[chosen];
                    JSONObject row=new JSONObject().put("state",status);if(chosen==0){
                        if("approval".equals(criterion.getString("kind"))){RadioGroup group=approvals.get(index);int approved=group.indexOfChild(group.findViewById(group.getCheckedRadioButtonId()));if(approved<0)throw new IOException("Choose approve or reject");row.put("value",approved==0);}
                        else{double rating=Double.parseDouble(ratings.get(index).getText().toString());if(!Double.isFinite(rating)||rating<criterion.getDouble("minimum")||rating>criterion.getDouble("maximum"))throw new IOException("Enter a rating within the displayed scale");row.put("value",rating);}}
                    else row.put("value",JSONObject.NULL);String comment=comments.get(index).getText().toString();if(comment.length()>32768)throw new IOException("Observation exceeds the allocated comment limit");if(!comment.isEmpty())row.put("comment",comment);
                    result.put(criterion.getString("id"),row);
                }submitted[0]=result;answerDialog.dismiss();done.countDown();
            }catch(Exception error){android.widget.Toast.makeText(activity,error.getMessage(),android.widget.Toast.LENGTH_LONG).show();}});
        },deadline);await(done,deadline);if(submitted[0]==null)throw new IOException("E_CANCELLED: no actual owner judgment was recorded");return submitted[0];
    }
    /** Native UX review. The subject PackageView remains the real, editable or
     * inspectable host surface according to its independently granted rights. */
    public JSONObject nativeReview(String plan,String slot) throws Exception {return run(plan,slot,null,null);}
    /** Blinded actual conventional output quality, using host-bound artifact
     * paths and exact descriptors; no candidate or baseline labels are shown. */
    public JSONObject conventionalReview(String plan,String slot,Map<String,File> files,JSONObject descriptors) throws Exception {
        return run(plan,slot,new LinkedHashMap<>(files),new JSONObject(descriptors.toString()));
    }
    private JSONObject run(String plan,String slot,Map<String,File> files,JSONObject descriptors) throws Exception {
        if(!running.compareAndSet(false,true))throw new IOException("E_BUSY: the current owner review is still active or releasing its media");
        long deadline=deadline();
        try{
            check(deadline);if(cleanupFailure!=null)throw new IOException("E_DEVICE: previous review media did not release completely",cleanupFailure);
            JSONObject allocation=call(plan,"start",null,null,null);boolean known=false;JSONArray slots=allocation.getJSONArray("slots");
            boolean physicalD29=allocation.optBoolean("observeD29InstalledBuild",false);
            for(int i=0;i<slots.length();i++)known|=slot.equals(slots.getString(i));if(!known)throw new IOException("E_SCOPE: actual review slot was not allocated");
            String mode=files==null?"native":"conventional";if(allocation.getBoolean("blinded")&&files==null)throw new IOException("E_EVIDENCE: this comparison requires its blinded conventional surface");
            if(files!=null)media(slot,files,descriptors,deadline);ui(()->android.widget.Toast.makeText(activity,allocation.getString("instructions"),android.widget.Toast.LENGTH_LONG).show(),deadline);
            long visible=SystemClock.elapsedRealtimeNanos();JSONArray identities=new JSONArray();if(files!=null)for(String id:files.keySet())identities.put(id);
            // Wait for a real UI draw before observing the displayed sample.
            CountDownLatch drawn=new CountDownLatch(1);ui(()->(mediaDialog==null?nativeView:mediaDialog.getWindow().getDecorView()).postOnAnimation(drawn::countDown),deadline);await(drawn,deadline);
            call(plan,"present",slot,presentation(slot,mode,visible,identities,deadline,physicalD29),null);
            inspect(deadline);JSONObject answers=answers(allocation.getJSONArray("criteria"),deadline);
            if(files!=null)for(Map.Entry<String,File> item:files.entrySet())exact(item.getValue(),descriptors.getJSONObject(item.getKey()),deadline);
            JSONObject last=presentation(slot,mode,visible,identities,deadline,physicalD29);
            check(deadline);return call(plan,"judge",slot,last,answers);
        }finally{
            // A second worker may not overwrite player/bitmap bookkeeping
            // before asynchronous UI cleanup of the previous review finishes.
            main.post(()->{try{dismiss();}finally{running.set(false);}});
        }
    }
    private void release(Runnable action){try{action.run();}catch(RuntimeException error){if(cleanupFailure==null)cleanupFailure=error;}}
    private void dismiss(){main.removeCallbacks(playbackSample);if(ready!=null)release(()->ready.dismiss());if(answerDialog!=null)release(()->answerDialog.dismiss());if(mediaDialog!=null)release(()->mediaDialog.dismiss());
        for(VideoView video:videos)release(video::stopPlayback);videos.clear();for(MediaPlayer player:players)release(player::release);players.clear();
        for(Bitmap bitmap:bitmaps)release(bitmap::recycle);bitmaps.clear();audioById.clear();videoById.clear();mediaObserved.clear();previouslyPlaying.clear();mediaDialog=null;answerDialog=null;ready=null;}
    @Override public void close(){cancelled.set(true);authority.cancel();main.post(this::dismiss);}
}
