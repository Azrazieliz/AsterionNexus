package com.asterion.nexus;

import android.app.Activity;
import android.net.Uri;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.nio.*;
import java.util.concurrent.*;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Native interactive, untextured mesh inspection, not a rendered placeholder. */
public final class NexusMeshActivity extends Activity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private GLSurfaceView surface;
    private FrameLayout root;
    private LinearLayout chrome;
    private android.widget.HorizontalScrollView controls;
    private TextView status;
    private boolean chromeVisible=true;
    private float savedYaw=30f,savedPitch=15f,savedZoom=1f,savedPanX,savedPanY;
    private int axis=-1;private boolean axisReverse;
    private MeshRenderer renderer;
    private boolean paused;
    private final android.os.CancellationSignal reading=new android.os.CancellationSignal();
    private String selectedDigest;
    private String usageSession=NexusUsageEvidence.session();
    private boolean usageChosen;
    private void observeModel(){
        if(NexusFileOpen.reviewInspection(this)||renderer==null||selectedDigest==null||paused||isFinishing()||isDestroyed())return;
        Uri uri=getIntent().getData();if(uri==null)return;
        if(!usageChosen){usageChosen=true;NexusUsageEvidence.observe(getApplicationContext(),uri,null,"model","choose",usageSession,-1L,-1L,false);}
        NexusUsageEvidence.observe(getApplicationContext(),uri,null,"model","view-interaction",usageSession,-1L,-1L,false);
    }
    private int displayMode;
    private String detailsText;
    private Button inspect;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        if(state!=null){
            usageSession=state.getString("nexus-owner-usage-session",usageSession);usageChosen=state.getBoolean("nexus-owner-usage-chosen",false);
            savedYaw=state.getFloat("yaw",30f);savedPitch=state.getFloat("pitch",15f);savedZoom=state.getFloat("zoom",1f);
            savedPanX=state.getFloat("panX",0);savedPanY=state.getFloat("panY",0);
            axis=state.getInt("axis",-1);axisReverse=state.getBoolean("axisReverse");
            chromeVisible=state.getBoolean("chrome",true);
            selectedDigest=state.getString("modelDigest");
            displayMode=Math.max(0,Math.min(2,state.getInt("meshMode",0)));
        }
        Uri source=getIntent().getData();
        if(source==null){finish();return;}
        String title=getIntent().getStringExtra("title");
        final String name=title==null?"Model":title,mime=getIntent().getType();
        getWindow().setStatusBarColor(NexusViewRoles.CANVAS);getWindow().setNavigationBarColor(NexusViewRoles.CANVAS);
        root=new FrameLayout(this);root.setBackgroundColor(NexusViewRoles.CANVAS);
        chrome=new LinearLayout(this);chrome.setOrientation(LinearLayout.VERTICAL);chrome.setBackgroundColor(NexusViewRoles.OVERLAY);
        LinearLayout toolbar=new LinearLayout(this);toolbar.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading=new TextView(this);heading.setText(name);heading.setTextColor(NexusViewRoles.TEXT);heading.setEllipsize(android.text.TextUtils.TruncateAt.END);heading.setTextSize(16);heading.setMaxLines(1);
        heading.setPadding(NexusViewRoles.dp(heading,12),0,0,0);
        toolbar.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        inspect=new Button(this);inspect.setText("Inspect");inspect.setVisibility(View.GONE);
        NexusViewRoles.action(inspect);
        inspect.setOnClickListener(v->new android.app.AlertDialog.Builder(this)
            .setTitle("Model geometry").setMessage(detailsText).setPositiveButton("Close",null).show());
        toolbar.addView(inspect);
        Button details=new Button(this);details.setText("Rating");NexusViewRoles.action(details);details.setOnClickListener(v->NexusFileDetails.showRating(this,source,mime,name));toolbar.addView(details);
        chrome.addView(toolbar,new LinearLayout.LayoutParams(-1,-2));
        status=new TextView(this);int gap=NexusViewRoles.dp(status,12);status.setPadding(gap,gap/2,gap,gap/2);status.setTextColor(NexusViewRoles.MUTED);status.setText("Reading model geometry…");chrome.addView(status);
        root.addView(chrome,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root,(view,insets)->{
            androidx.core.graphics.Insets bars=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()|
                androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom);return insets;
        });
        setContentView(root);
        androidx.core.view.ViewCompat.requestApplyInsets(root);
        final String previous=selectedDigest;
        worker.submit(()->{
            try{
                NexusModelInput.Mesh read=NexusModelInput.openMesh(getApplicationContext(),source,name,mime,reading);
                if(previous!=null&&!previous.equals(read.getSha()))throw new java.io.IOException("Source changed");
                NexusMesh mesh=read.getModel();
                final String summary=String.format(java.util.Locale.getDefault(),
                    "%,d triangles · %s",mesh.triangles,mesh.externalMaterials?"Geometry only, linked materials not loaded":"Geometry");
                final String detailsBody=String.format(java.util.Locale.getDefault(),
                    "%,d triangles · %,d nondegenerate faces\n\nBounds in model units\n%.5g × %.5g × %.5g\n\nApproximate triangle area\n%.6g square model units\n\n%s"+
                    "\n\nThe viewer computes flat face normals and centers a display copy. The original stays unchanged.\n\n%,d bytes · SHA-256\n%s",
                    mesh.triangles,mesh.nondegenerateFaces,mesh.width,mesh.height,mesh.depth,mesh.surfaceArea,
                    mesh.externalMaterials?"Material references found. External files are not loaded by this geometry viewer.":"No external materials loaded.",
                    read.getBytes(),read.getSha());
                // Direct GL upload buffers can be tens of MiB. Build them on
                // the decoding worker, never during the UI handoff.
                MeshRenderer prepared=new MeshRenderer(mesh,problem->runOnUiThread(()->{
                    if(!isDestroyed()){status.setText("Rendering unavailable: "+problem);setChrome(true);}
                }));
                String digest=read.getSha();
                runOnUiThread(()->{
                    if(!isFinishing()&&!isDestroyed()&&!reading.isCanceled()){
                        selectedDigest=digest;detailsText=detailsBody;inspect.setVisibility(View.VISIBLE);
                        status.setText(summary);showMesh(prepared);
                    }
                });
            }catch(Exception|OutOfMemoryError e){
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    boolean memory=e instanceof OutOfMemoryError || String.valueOf(e.getMessage()).contains("free memory");
                    status.setText(memory?"Not enough free memory for this geometry. Close other previews and reopen the model.":
                        "Couldn’t confirm this model. Reopen the unchanged original and check its format and access.");
                    setChrome(true);
                });
            }
        });
    }
    private void showMesh(MeshRenderer prepared){
        renderer=prepared;renderer.mode=displayMode;
        renderer.yaw=Float.isFinite(savedYaw)?savedYaw:30f;
        renderer.pitch=Float.isFinite(savedPitch)?Math.max(-90f,Math.min(90f,savedPitch)):15f;
        renderer.zoom=Float.isFinite(savedZoom)?Math.max(.35f,Math.min(3.2f,savedZoom)):1f;
        renderer.panX=Float.isFinite(savedPanX)?savedPanX:0;renderer.panY=Float.isFinite(savedPanY)?savedPanY:0;
        surface=new GLSurfaceView(this);
        surface.setEGLContextClientVersion(2);
        surface.setEGLConfigChooser(8,8,8,8,16,0);
        surface.setPreserveEGLContextOnPause(true);
        surface.setRenderer(renderer);
        surface.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
        surface.setContentDescription("Interactive 3D geometry. Drag to orbit, pinch to zoom, two-finger drag to pan, tap for controls.");
        surface.setClickable(true);surface.setOnClickListener(v->setChrome(!chromeVisible));
        ScaleGestureDetector scale=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){
                float factor=d.getScaleFactor();
                if(Float.isFinite(factor)&&factor>0){observeModel();renderer.zoom=Math.max(.35f,Math.min(3.2f,renderer.zoom*factor));setChrome(false);surface.requestRender();}
                return true;
            }
        });
        surface.setOnTouchListener(new View.OnTouchListener(){
            float x,y,downX,downY,centroidX,centroidY;boolean single,moved,panning;
            @Override public boolean onTouch(View v,android.view.MotionEvent e){
                scale.onTouchEvent(e);
                if(e.getActionMasked()==MotionEvent.ACTION_DOWN){downX=x=e.getX();downY=y=e.getY();single=true;moved=false;panning=false;return true;}
                if(e.getActionMasked()==MotionEvent.ACTION_POINTER_DOWN||e.getActionMasked()==MotionEvent.ACTION_POINTER_UP){single=false;moved=true;panning=false;setChrome(false);return true;}
                if(e.getActionMasked()==MotionEvent.ACTION_MOVE&&e.getPointerCount()==2){
                    float cx=(e.getX(0)+e.getX(1))/2f,cy=(e.getY(0)+e.getY(1))/2f;
                    if(panning&&v.getHeight()>0){
                        float units=4.2f/(Math.max(1,v.getHeight())*renderer.zoom);
                        renderer.panX+=(cx-centroidX)*units;renderer.panY-=(cy-centroidY)*units;
                        observeModel();surface.requestRender();
                    }
                    centroidX=cx;centroidY=cy;panning=true;return true;
                }
                if(e.getActionMasked()==MotionEvent.ACTION_MOVE&&e.getPointerCount()==1&&!scale.isInProgress()){
                    float nx=e.getX(),ny=e.getY();
                    if(Math.hypot(nx-downX,ny-downY)>8*getResources().getDisplayMetrics().density){moved=true;setChrome(false);}
                    if(single&&moved){axis=-1;observeModel();renderer.yaw=(renderer.yaw+(nx-x)*.35f)%360f;renderer.pitch=Math.max(-89f,Math.min(89f,renderer.pitch+(ny-y)*.35f));surface.requestRender();}
                    x=nx;y=ny;single=true;
                }
                if(e.getActionMasked()==MotionEvent.ACTION_UP){if(!moved)v.performClick();single=false;}
                return true;
            }
        });
        root.addView(surface,0,new FrameLayout.LayoutParams(-1,-1));
        controls=new android.widget.HorizontalScrollView(this);
        controls.setFillViewport(true);controls.setBackgroundColor(NexusViewRoles.OVERLAY);
        LinearLayout actions=new LinearLayout(this);actions.setGravity(Gravity.CENTER_HORIZONTAL);controls.addView(actions);
        String[] modes={"Surface","Topology","Face normals"};
        Button mode=new Button(this);mode.setText(modes[displayMode]);NexusViewRoles.action(mode);
        mode.setContentDescription("Display mode: "+modes[displayMode]+". Change mode");
        mode.setOnClickListener(v->{
            displayMode=(displayMode+1)%modes.length;
            renderer.mode=displayMode;
            mode.setText(modes[displayMode]);
            mode.setContentDescription("Display mode: "+modes[displayMode]+". Change mode");
            surface.requestRender();
        });
        actions.addView(mode);
        String[] labels={"X","Y","Z","Reset"};
        for(int i=0;i<labels.length;i++){
            final int action=i;TextView b=new TextView(this);b.setText(labels[i]);b.setTextColor(NexusViewRoles.TEXT);b.setGravity(Gravity.CENTER);b.setTextSize(15);NexusViewRoles.action(b);
            b.setContentDescription(i<3?"Align "+labels[i]+" axis; repeat to reverse":"Restore opening view");
            b.setOnClickListener(v->{
                observeModel();
                if(action==3){
                    renderer.yaw=30;renderer.pitch=15;renderer.zoom=1;renderer.panX=0;renderer.panY=0;axis=-1;axisReverse=false;
                }else{
                    axisReverse=axis==action&&!axisReverse;axis=action;
                    renderer.yaw=action==0?(axisReverse?-90:90):action==2?(axisReverse?180:0):0;
                    renderer.pitch=action==1?(axisReverse?-90:90):0;
                }
                surface.requestRender();
            });
            actions.addView(b,new LinearLayout.LayoutParams(-2,-2));
        }
        root.addView(controls,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        setChrome(chromeVisible);
        if(paused)surface.onPause();
    }
    private void setChrome(boolean visible){
        chromeVisible=visible;
        chrome.setVisibility(visible||renderer==null?View.VISIBLE:View.GONE);
        if(controls!=null)controls.setVisibility(visible?View.VISIBLE:View.GONE);
    }
    @Override public void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);
        state.putString("nexus-owner-usage-session",usageSession);state.putBoolean("nexus-owner-usage-chosen",usageChosen);
        state.putFloat("yaw",renderer==null?savedYaw:renderer.yaw);
        state.putFloat("pitch",renderer==null?savedPitch:renderer.pitch);
        state.putFloat("zoom",renderer==null?savedZoom:renderer.zoom);
        state.putFloat("panX",renderer==null?savedPanX:renderer.panX);state.putFloat("panY",renderer==null?savedPanY:renderer.panY);
        state.putInt("axis",axis);state.putBoolean("axisReverse",axisReverse);
        state.putBoolean("chrome",chromeVisible);
        state.putString("modelDigest",selectedDigest);state.putInt("meshMode",displayMode);
    }
    @Override protected void onResume(){super.onResume();paused=false;if(surface!=null)surface.onResume();}
    @Override protected void onPause(){paused=true;if(surface!=null)surface.onPause();super.onPause();}
    @Override protected void onDestroy(){reading.cancel();worker.shutdownNow();super.onDestroy();}
    private interface Problem{void report(String message);}
    private static final class MeshRenderer implements GLSurfaceView.Renderer{
        private final FloatBuffer positions,normals;private final int vertices;
        private final Problem problem;
        private final ByteBuffer corners;
        volatile int mode;
        volatile float yaw=30,pitch=15,zoom=1,panX,panY;
        private final float[] projection=new float[16],view=new float[16],model=new float[16],mv=new float[16],mvp=new float[16];
        private int program,pos,norm,corner,trans,rotation,display;private boolean valid;
        private float baseX,baseY;
        MeshRenderer(NexusMesh mesh,Problem problem){
            this.problem=problem;vertices=mesh.positions.length/3;
            positions=buffer(mesh.positions);normals=buffer(mesh.normals);
            corners=ByteBuffer.allocateDirect(Math.multiplyExact(vertices,3));
            for(int i=0;i<vertices;i++)corners.put(i*3+i%3,(byte)255);
        }
        private static FloatBuffer buffer(float[] f){FloatBuffer b=ByteBuffer.allocateDirect(f.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer();b.put(f).position(0);return b;}
        private static int shader(int type,String source){
            int id=GLES20.glCreateShader(type);GLES20.glShaderSource(id,source);GLES20.glCompileShader(id);
            int[] ok=new int[1];GLES20.glGetShaderiv(id,GLES20.GL_COMPILE_STATUS,ok,0);
            if(ok[0]!=GLES20.GL_TRUE){GLES20.glDeleteShader(id);throw new IllegalStateException("Shader compilation failed");}return id;
        }
        @Override public void onSurfaceCreated(GL10 unused,EGLConfig config){
            valid=false;
            try{
                int canvas=NexusViewRoles.CANVAS;
                GLES20.glClearColor(android.graphics.Color.red(canvas)/255f,android.graphics.Color.green(canvas)/255f,
                    android.graphics.Color.blue(canvas)/255f,1f);
                GLES20.glEnable(GLES20.GL_DEPTH_TEST);
                // No backface culling: real scanned meshes may contain mixed winding.
                GLES20.glDisable(GLES20.GL_CULL_FACE);
                int v=shader(GLES20.GL_VERTEX_SHADER,
                    "attribute vec3 p,n,b;uniform mat4 mvp,mv;varying mediump vec3 normal,edge;"+
                    "void main(){normal=mat3(mv)*n;edge=b;gl_Position=mvp*vec4(p,1.0);}");
                boolean derivatives=String.valueOf(GLES20.glGetString(GLES20.GL_EXTENSIONS)).contains("GL_OES_standard_derivatives");
                int f=shader(GLES20.GL_FRAGMENT_SHADER,
                    (derivatives?"#extension GL_OES_standard_derivatives : enable\n":"")+
                    "precision mediump float;varying mediump vec3 normal,edge;uniform int display;"+
                    "void main(){vec3 nn=normalize(normal);float l=abs(dot(nn,normalize(vec3(0.35,0.65,1.0))));"+
                    "vec3 c=vec3(0.80,0.79,0.85)*(0.25+0.75*l);"+
                    "if(display==1){float d=min(edge.x,min(edge.y,edge.z));"+
                    (derivatives?"float band=max(0.0001,fwidth(d));":"float band=0.025;")+
                    "c=mix(vec3(0.76,0.69,0.96),c*0.32,smoothstep(0.0,band,d));}"+
                    "if(display==2)c=nn*0.5+0.5;gl_FragColor=vec4(c,1.0);}");
                program=GLES20.glCreateProgram();GLES20.glAttachShader(program,v);GLES20.glAttachShader(program,f);GLES20.glLinkProgram(program);
                int[] ok=new int[1];GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,ok,0);
                GLES20.glDeleteShader(v);GLES20.glDeleteShader(f);
                if(ok[0]!=GLES20.GL_TRUE)throw new IllegalStateException("Shader link failed");
                pos=GLES20.glGetAttribLocation(program,"p");norm=GLES20.glGetAttribLocation(program,"n");
                trans=GLES20.glGetUniformLocation(program,"mvp");rotation=GLES20.glGetUniformLocation(program,"mv");
                corner=GLES20.glGetAttribLocation(program,"b");display=GLES20.glGetUniformLocation(program,"display");
                if(corner<0||display<0||Math.min(Math.min(pos,norm),Math.min(trans,rotation))<0)throw new IllegalStateException("Shader interface unavailable");
                valid=true;
            }catch(RuntimeException e){problem.report(e.getMessage());}
        }
        @Override public void onSurfaceChanged(GL10 unused,int width,int height){
            GLES20.glViewport(0,0,width,height);
            float aspect=Math.max(.01f,width/(float)Math.max(1,height));
            float fov=(float)Math.toDegrees(2*Math.atan(Math.tan(Math.toRadians(24))/Math.min(1f,aspect)));
            Matrix.perspectiveM(projection,0,fov,aspect,.1f,30f);
            baseX=projection[0];baseY=projection[5];
        }
        @Override public void onDrawFrame(GL10 unused){
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT|GLES20.GL_DEPTH_BUFFER_BIT);
            if(!valid)return;
            // Keep the eye outside the model even at maximum magnification.
            float scale=zoom;projection[0]=baseX*scale;projection[5]=baseY*scale;
            Matrix.setLookAtM(view,0,0,0,4.7f,0,0,0,0,1,0);
            Matrix.setIdentityM(model,0);Matrix.translateM(model,0,panX,panY,0);Matrix.rotateM(model,0,pitch,1,0,0);Matrix.rotateM(model,0,yaw,0,1,0);
            Matrix.multiplyMM(mv,0,view,0,model,0);Matrix.multiplyMM(mvp,0,projection,0,mv,0);
            GLES20.glUseProgram(program);GLES20.glUniformMatrix4fv(trans,1,false,mvp,0);GLES20.glUniformMatrix4fv(rotation,1,false,mv,0);
            GLES20.glUniform1i(display,mode);
            positions.position(0);normals.position(0);corners.position(0);
            GLES20.glEnableVertexAttribArray(corner);
            GLES20.glVertexAttribPointer(corner,3,GLES20.GL_UNSIGNED_BYTE,true,0,corners);
            GLES20.glEnableVertexAttribArray(pos);GLES20.glVertexAttribPointer(pos,3,GLES20.GL_FLOAT,false,0,positions);
            GLES20.glEnableVertexAttribArray(norm);GLES20.glVertexAttribPointer(norm,3,GLES20.GL_FLOAT,false,0,normals);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,vertices);
            GLES20.glDisableVertexAttribArray(corner);
            GLES20.glDisableVertexAttribArray(pos);GLES20.glDisableVertexAttribArray(norm);
            int error=GLES20.glGetError();if(error!=GLES20.GL_NO_ERROR){valid=false;problem.report("OpenGL error "+error);}
        }
    }
}
