#!/data/data/com.termux/files/usr/bin/bash
# Standalone local diagnostic. No Asterion code, models, corpus, or network.
set -euo pipefail
export JAVA_HOME="$PREFIX/lib/jvm/java-25-openjdk"
export PATH="$JAVA_HOME/bin:$PATH"
unset JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS
SDK_ZIP=${1:-/sdcard/Download/v2.50.40.260831.zip}
ANDROID_JAR="$HOME/asterion-probe-sdk/android.jar"
OUT=/sdcard/Download/asterion_npu_sustained_probe.apk
RESOURCE_JAR="$HOME/asterion-probe-sdk/android34.jar"
[ -r "$RESOURCE_JAR" ] || { echo "Missing previously prepared API 34 resource JAR"; exit 1; }
R=qairt/2.50.40.260831
for tool in clang++ javac jar d8 aapt2 apksigner keytool zip unzip readelf sha256sum; do
  command -v "$tool" >/dev/null || { echo "Missing tool: $tool"; exit 1; }
done
[ -r "$SDK_ZIP" ] && [ -r "$ANDROID_JAR" ] || { echo 'SDK archive or android.jar missing'; exit 1; }
[ -r "$HOME/asterion-probe-sdk/platform35.zip" ] || { echo 'Verified Android platform archive missing'; exit 1; }
# Match the owner's recorded archive bytes, not a publisher signature.
echo "e821833cff67b0c55a413c920658cf9132a92e06309b6c26900149fd1a8809da  $SDK_ZIP" | sha256sum -c -
echo "0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0  $HOME/asterion-probe-sdk/platform35.zip" | sha256sum -c -
d=$(mktemp -d "$HOME/ast-htp-build.XXXXXX")
trap 'rm -rf "$d"' EXIT
mkdir -p "$d/pkg/lib/arm64-v8a" "$d/pkg/assets/dsp" "$d/classes" "$d/dex"
# Compile against the user's SDK's real C headers, not copied ABI definitions.
echo '=== SDK extraction ==='
unzip -q "$SDK_ZIP" "$R/include/QNN/*" \
  "$R/lib/aarch64-android/libQnnHtp.so" \
  "$R/lib/aarch64-android/libQnnHtpPrepare.so" \
  "$R/lib/aarch64-android/libQnnSystem.so" \
  "$R/lib/aarch64-android/libQnnHtpV81Stub.so" \
  "$R/lib/aarch64-android/libQnnHtpV81CalculatorStub.so" \
  "$R/lib/hexagon-v81/unsigned/libQnnHtpV81Skel.so" \
  "$R/lib/hexagon-v81/unsigned/libQnnHtpV81.so" \
  "$R/lib/hexagon-v81/unsigned/libQnnSystem.so" -d "$d"
sdk="$d/$R"
lib="$d/pkg/lib/arm64-v8a"
cp "$sdk/lib/aarch64-android/"*.so "$lib/"
cp "$sdk/lib/hexagon-v81/unsigned/"*.so "$d/pkg/assets/dsp/"
# If the SDK ships a matching C++ runtime, use it only if required.
readelf -d "$lib/"*.so > "$d/elf-deps.txt"
if grep -q 'Shared library: \[libc++_shared.so\]' "$d/elf-deps.txt"; then
  unzip -Z1 "$SDK_ZIP" > "$d/archive-list.txt"
  if grep -Fxq "$R/lib/aarch64-android/libc++_shared.so" "$d/archive-list.txt"; then
    unzip -p "$SDK_ZIP" "$R/lib/aarch64-android/libc++_shared.so" > "$lib/libc++_shared.so"
  else
    echo 'QAIRT requires libc++_shared.so but no matching SDK copy was located. Stop.'
    exit 1
  fi
fi
cat > "$d/AndroidManifest.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="org.asterion.diagnostics.htpv81" android:versionCode="2" android:versionName="2.0">
    <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="35"/>
    <application android:label="Asterion NPU Probe" android:allowBackup="false"
        android:extractNativeLibs="true" android:theme="@android:style/Theme.Material.NoActionBar">
        <uses-native-library android:name="libcdsprpc.so" android:required="false"/>
        <uses-native-library android:name="libadsprpc.so" android:required="false"/>
        <activity android:name=".MainActivity" android:exported="true" android:configChanges="orientation|screenSize">
            <intent-filter><action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/></intent-filter>
        </activity>
    </application>
</manifest>
XML
cat > "$d/MainActivity.java" <<'JAVA'
package org.asterion.diagnostics.htpv81;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.PowerManager;
import android.view.WindowManager;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.*;

public final class MainActivity extends Activity {
    private TextView output;
    private Button run;
    private volatile boolean running;
    private static native String probe(String nativeDir, String dspDir, PowerManager pm);
    private static native void requestStop();
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(20,20,20,20);
        l.setOnApplyWindowInsetsListener((view,insets) -> {
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars());
            view.setPadding(20+bars.left,20+bars.top,20+bars.right,20+bars.bottom);
            return insets;
        });
        run = new Button(this); run.setText("Run 90-second HTP qualification"); l.addView(run);
        Button stop = new Button(this); stop.setText("Stop test"); l.addView(stop);
        stop.setOnClickListener(v -> { if(running) { try { requestStop(); } catch (UnsatisfiedLinkError ignored) {} } });
        Button copy = new Button(this); copy.setText("Copy report"); l.addView(copy);
        ScrollView scroll = new ScrollView(this);
        output = new TextView(this); output.setTextIsSelectable(true);
        output.setText("Synthetic FP16 matrix graphs only. No corpus, product training or network access.\nTap Run to begin.");
        output.setTextSize(13); scroll.addView(output);
        l.addView(scroll,new LinearLayout.LayoutParams(-1,0,1)); setContentView(l);
        copy.setOnClickListener(v -> ((ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE))
            .setPrimaryClip(ClipData.newPlainText("HTP report",output.getText())));
        run.setOnClickListener(v -> start());
    }
    private void start() {
        if (running) return;
        PowerManager pm = (PowerManager)getSystemService(Context.POWER_SERVICE);
        if (pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) {
            output.setText("Device thermal status severe or higher. Let the device cool before running."); return;
        }
        running = true; run.setEnabled(false); output.setText("Preparing QAIRT libraries and synthetic graph. Please keep this app open.");
        new Thread(() -> {
            String result;
            try {
                File dsp = new File(getFilesDir(),"qairt-v81");
                if (!dsp.isDirectory() && !dsp.mkdirs()) throw new IOException("Cannot create DSP asset folder");
                for (String name : getAssets().list("dsp")) {
                    File dest = new File(dsp,name);
                    try (InputStream in = getAssets().open("dsp/"+name); OutputStream out = new FileOutputStream(dest)) {
                        byte[] buf = new byte[65536]; int n; while ((n=in.read(buf))!=-1) out.write(buf,0,n);
                    }
                }
                System.loadLibrary("htpprobe");
                result = "Android thermal before="+pm.getCurrentThermalStatus()+"\n"+
                    probe(getApplicationInfo().nativeLibraryDir,dsp.getAbsolutePath(),pm)+
                    "\nAndroid thermal after="+pm.getCurrentThermalStatus();
            } catch (Throwable ex) { result = "PROBE ERROR: "+ex.toString(); }
            final String report=result;
            runOnUiThread(() -> { output.setText(report); run.setEnabled(true); running=false; });
        },"HTP-qualification").start();
    }
}
JAVA
cat > "$d/probe.cpp" <<'CPP'
#include <jni.h>
#include <android/log.h>
#include <QnnInterface.h>
#include <QnnOpDef.h>
#include <HTP/QnnHtpCommon.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdint.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <time.h>
#include <atomic>
static std::atomic<bool> stop_requested{false};
static double epoch(){struct timespec t;clock_gettime(CLOCK_REALTIME,&t);return t.tv_sec+t.tv_nsec/1e9;}

// Diagnostic only. No runtime fallback; the only QNN provider loaded is HTP.
static char report[96000];
static size_t used;
static pthread_mutex_t lock=PTHREAD_MUTEX_INITIALIZER;
static void record(const char* fmt,...) {
    char line[2048]; va_list ap; va_start(ap,fmt); vsnprintf(line,sizeof line,fmt,ap); va_end(ap);
    for(char* p=line;*p;++p)if((unsigned char)*p>=128)*p='?';
    __android_log_print(ANDROID_LOG_INFO,"AsterionHTPProbe","%s",line);
    pthread_mutex_lock(&lock);
    size_t n=strlen(line); if(used+n+2<sizeof report){memcpy(report+used,line,n); used+=n;report[used++]='\n';report[used]=0;}
    pthread_mutex_unlock(&lock);
}
static void qlog(const char* fmt,QnnLog_Level_t level,uint64_t,va_list args){
    char buf[1024]; vsnprintf(buf,sizeof buf,fmt,args);
    record("QNN log level=%d: %s",int(level),buf);
}
static bool check(const char* stage,Qnn_ErrorHandle_t code){
    record("%s status=%llu",stage,(unsigned long long)code);return code==QNN_SUCCESS;
}
static double seconds(){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return t.tv_sec+t.tv_nsec/1e9;}
struct Runtime {
    void* htp=nullptr; void* rpc=nullptr;
    QNN_INTERFACE_VER_TYPE api=QNN_INTERFACE_VER_TYPE_INIT;
    Qnn_LogHandle_t log=nullptr; Qnn_BackendHandle_t backend=nullptr; Qnn_DeviceHandle_t device=nullptr;
    ~Runtime(){
        if(device&&api.deviceFree)api.deviceFree(device);
        if(backend&&api.backendFree)api.backendFree(backend);
        if(log&&api.logFree)api.logFree(log);
        if(htp)dlclose(htp); if(rpc)dlclose(rpc);
    }
    bool init(const char* dir,const char* dsp){
        if(setenv("ADSP_LIBRARY_PATH",dsp,1)!=0){record("setenv ADSP_LIBRARY_PATH failed");return false;}
        record("ADSP_LIBRARY_PATH=%s",dsp);
        rpc=dlopen("libcdsprpc.so",RTLD_NOW|RTLD_LOCAL);
        if(!rpc){record("FastRPC dlopen FAILED: %s",dlerror());return false;}
        record("FastRPC dlopen PASS");
        char p[4096];snprintf(p,sizeof p,"%s/libQnnHtp.so",dir);
        htp=dlopen(p,RTLD_NOW|RTLD_LOCAL);
        if(!htp){record("HTP dlopen FAILED: %s",dlerror());return false;}
        using Get=Qnn_ErrorHandle_t(*)(const QnnInterface_t***,uint32_t*);
        auto get=reinterpret_cast<Get>(dlsym(htp,"QnnInterface_getProviders"));
        if(!get){record("QNN provider entrypoint missing");return false;}
        const QnnInterface_t** providers=nullptr;uint32_t count=0;
        if(!check("QnnInterface_getProviders",get(&providers,&count)))return false;
        bool selected=false;
        for(uint32_t i=0;i<count;++i){const auto* p=providers[i];if(!p)continue;
            record("provider backendId=%u coreApi=%u.%u.%u",p->backendId,p->apiVersion.coreApiVersion.major,p->apiVersion.coreApiVersion.minor,p->apiVersion.coreApiVersion.patch);
            if((p->backendId==QNN_BACKEND_ID_HTP||p->backendId==QNN_BACKEND_ID_NULL)&&p->apiVersion.coreApiVersion.major==QNN_API_VERSION_MAJOR&&p->apiVersion.coreApiVersion.minor>=QNN_API_VERSION_MINOR){api=p->QNN_INTERFACE_VER_NAME;selected=true;break;}}
        if(!selected){record("No ABI-compatible HTP provider");return false;}
        if(!api.logCreate||!api.backendCreate||!api.deviceCreate||!api.contextCreate||!api.graphCreate||!api.tensorCreateGraphTensor||!api.backendValidateOpConfig||!api.graphAddNode||!api.graphFinalize||!api.graphExecute||!api.contextFree||!api.backendFree||!api.deviceFree||!api.logFree){record("Required API entrypoint missing");return false;}
        if(!check("logCreate",api.logCreate(qlog,QNN_LOG_LEVEL_WARN,&log)))return false;
        if(!check("backendCreate",api.backendCreate(log,nullptr,&backend)))return false;
        if(!check("deviceCreate",api.deviceCreate(log,nullptr,&device)))return false;
        const char* build=nullptr;if(api.backendGetBuildId&&api.backendGetBuildId(&build)==QNN_SUCCESS&&build)record("backend build=%s",build);
        return true;
    }
};
struct Trial {
    Runtime& r; Qnn_ContextHandle_t context=nullptr; Qnn_GraphHandle_t graph=nullptr;
    Qnn_Tensor_t t[3]; uint32_t dims[3][2]; _Float16* data[3]{}; uint32_t n;
    Trial(Runtime& runtime,uint32_t width):r(runtime),n(width){}
    ~Trial(){if(context)r.api.contextFree(context,nullptr);for(int i=0;i<3;i++)free(data[i]);}
    bool prepare(const char* name,bool ta,bool tb){
        double start=seconds();
        if(!check("contextCreate",r.api.contextCreate(r.backend,r.device,nullptr,&context)))return false;
        if(!check("graphCreate",r.api.graphCreate(context,name,nullptr,&graph)))return false;
        const char* names[]={"matrix_a","matrix_b","matrix_result"};
        for(uint32_t i=0;i<3;i++){
            t[i]=QNN_TENSOR_INIT;dims[i][0]=dims[i][1]=n;
            auto& v=t[i].v1;v.id=i+1;v.name=names[i];v.type=i==2?QNN_TENSOR_TYPE_APP_READ:QNN_TENSOR_TYPE_APP_WRITE;
            v.dataFormat=QNN_TENSOR_DATA_FORMAT_FLAT_BUFFER;v.dataType=QNN_DATATYPE_FLOAT_16;v.rank=2;v.dimensions=dims[i];v.memType=QNN_TENSORMEMTYPE_RAW;v.clientBuf={nullptr,0};
            if(!check("tensorCreateGraphTensor",r.api.tensorCreateGraphTensor(graph,&t[i])))return false;
        }
        Qnn_Param_t params[2]={QNN_PARAM_INIT,QNN_PARAM_INIT};
        for(int i=0;i<2;i++){params[i].paramType=QNN_PARAMTYPE_SCALAR;params[i].name=i==0?QNN_OP_MAT_MUL_PARAM_TRANSPOSE_IN0:QNN_OP_MAT_MUL_PARAM_TRANSPOSE_IN1;
            params[i].scalarParam.dataType=QNN_DATATYPE_BOOL_8;params[i].scalarParam.bool8Value=i==0?ta:tb;}
        Qnn_OpConfig_t op=QNN_OPCONFIG_INIT;op.v1.name="matmul";op.v1.packageName=QNN_OP_PACKAGE_NAME_QTI_AISW;op.v1.typeName=QNN_OP_MAT_MUL;op.v1.numOfInputs=2;op.v1.inputTensors=t;op.v1.numOfOutputs=1;op.v1.outputTensors=t+2;op.v1.numOfParams=2;op.v1.params=params;
        if(!check("backendValidateOpConfig",r.api.backendValidateOpConfig(r.backend,op)))return false;
        if(!check("graphAddNode",r.api.graphAddNode(graph,op)))return false;
        if(!check("graphFinalize",r.api.graphFinalize(graph,nullptr,nullptr)))return false;
        for(int i=0;i<3;i++){data[i]=static_cast<_Float16*>(malloc(size_t(n)*n*2));if(!data[i]){record("Allocation failed");return false;}t[i].v1.clientBuf={data[i],n*n*2};}
        record("graph_prepare_ms=%.3f raw_client_bytes=%u",(seconds()-start)*1000,n*n*6);
        return true;
    }
    void inputs(uint32_t seed){uint32_t s=seed;for(int a=0;a<2;a++)for(uint32_t i=0;i<n*n;i++){s=s*1664525u+1013904223u;data[a][i]=(_Float16)(float(int((s>>24)&63)-32)/128.f);}memset(data[2],0x7e,n*n*2);}
    bool execute(){auto code=r.api.graphExecute(graph,t,2,t+2,1,nullptr,nullptr);if(code!=QNN_SUCCESS)return check("graphExecute",code);return true;}
    bool verify(bool ta,bool tb){
        uint32_t state=1234567;int failed=0;double maxabs=0,maxrel=0;
        for(int p=0;p<128;p++){state=state*1664525u+1013904223u;uint32_t y=(state>>8)%n;state=state*1664525u+1013904223u;uint32_t x=(state>>8)%n;
            double sum=0;for(uint32_t k=0;k<n;k++){sum+=double(float(data[0][ta?k*n+y:y*n+k]))*double(float(data[1][tb?x*n+k:k*n+x]));}
            double got=float(data[2][y*n+x]);double delta=fabs(got-sum);
            if(!isfinite(got)||delta>0.003+0.005*fabs(sum))failed++;
            if(isfinite(delta)&&delta>maxabs)maxabs=delta;
            double rel=delta/(fabs(sum)+1e-6);if(isfinite(rel)&&rel>maxrel)maxrel=rel;
        }
        record("verification failed=%d/128 max_abs=%.8g max_relative=%.8g tolerance=0.003+0.005*abs(reference)",failed,maxabs,maxrel);
        return failed==0;
    }
    bool run(const char* name,bool ta,bool tb){
        record("=== %s N=%u FP16 RAW ===",name,n);
        if(!prepare(name,ta,tb))return false;
        inputs(7631);if(!execute()||!verify(ta,tb))return false;
        inputs(92817);if(!execute()||!verify(ta,tb))return false;
        for(int i=0;i<3;i++)if(!execute())return false;
        double start=seconds();uint32_t repeats=0;
        do { if(!execute())return false;repeats++; } while(repeats<256&&seconds()-start<1.5);
        double elapsed=seconds()-start;
        record("iterations=%u wall_seconds=%.6f mean_ms=%.4f equivalent_GFLOP/s=%.2f",repeats,elapsed,elapsed*1000/repeats,2.0*n*n*n*repeats/elapsed/1e9);
        return verify(ta,tb);
    }
};
// Keep independent, prepared HTP graph contexts alive; no graph construction
// inside the timed interval. These are synthetic matrix operations, not a
// connected training graph. The three graphs use independent inputs.
static bool sustained(Runtime& r, JNIEnv* env, jobject pm) {
    Trial f(r,1024), dx(r,1024), dw(r,1024);
    Trial* graphs[]={&f,&dx,&dw};
    const char* names[]={"forward_XW","gradient_dX","gradient_dW"};
    jclass pc=env->GetObjectClass(pm);
    jmethodID thermal=env->GetMethodID(pc,"getCurrentThermalStatus","()I");
    env->DeleteLocalRef(pc);
    if(!thermal || env->ExceptionCheck()){if(env->ExceptionCheck())env->ExceptionClear();record("Thermal API missing; stopping");return false;}
    for(int i=0;i<3;i++) {
        if(!graphs[i]->prepare(names[i],i==2,i==1))return false;
        graphs[i]->inputs(7631+i);
        if(!graphs[i]->execute()||!graphs[i]->verify(i==2,i==1))return false;
    }
    const double begin=seconds(); const double begin_epoch=epoch();
    uint64_t cycles=0; double totals[3]{}; int max_thermal=0;
    bool ok=true, stopped=false; double last=begin;
    record("HTP_SUSTAINED_BEGIN epoch=%.3f target_seconds=90 independent_FP16_graphs=3 matrix_N=1024",begin_epoch);
    while(seconds()-begin<90) {
        double wbegin=seconds(), wepoch=epoch(), durations[3]{}; uint64_t wc=0;
        // Refresh each graph's inputs outside the timed dispatch accounting.
        for(int i=0;i<3;i++)graphs[i]->inputs(uint32_t(92817+cycles*13+i));
        while(seconds()-wbegin<10 && seconds()-begin<90) {
            if(stop_requested.load()){stopped=true;break;}
            if(seconds()-last>=0.5 || wc==0) {
                int heat=env->CallIntMethod(pm,thermal); last=seconds();
                if(env->ExceptionCheck()){env->ExceptionClear();record("Thermal API failed");ok=false;break;}
                if(heat>max_thermal)max_thermal=heat;
                if(heat>=3){record("Thermal stop status=%d (severe or higher)",heat);stopped=true;break;}
            }
            for(int i=0;i<3;i++){
                double t=seconds(); if(!graphs[i]->execute()){ok=false;break;}
                durations[i]+=seconds()-t;
            }
            if(!ok)break;
            ++wc;++cycles;
        }
        double elapsed=seconds()-wbegin;
        for(int i=0;i<3;i++)totals[i]+=durations[i];
        record("HTP_WINDOW begin_epoch=%.3f end_epoch=%.3f wall_s=%.3f cycles=%llu cycles_s=%.2f forward_ms=%.4f dx_ms=%.4f dw_ms=%.4f thermal_max=%d",wepoch,epoch(),elapsed,(unsigned long long)wc,elapsed>0?wc/elapsed:0,wc?1000*durations[0]/wc:0,wc?1000*durations[1]/wc:0,wc?1000*durations[2]/wc:0,max_thermal);
        if(wc>0 && ok) for(int i=0;i<3;i++)if(!graphs[i]->verify(i==2,i==1))ok=false;
        if(!ok||stopped)break;
    }
    double elapsed=seconds()-begin;
    record("HTP_SUSTAINED_END begin_epoch=%.3f end_epoch=%.3f wall_s=%.3f cycles=%llu cycles_s=%.2f equiv_GFLOP_s=%.2f mean_forward_ms=%.4f mean_dx_ms=%.4f mean_dw_ms=%.4f thermal_max=%d result=%s",begin_epoch,epoch(),elapsed,(unsigned long long)cycles,elapsed>0?cycles/elapsed:0,elapsed>0?6.0*1024*1024*1024*cycles/elapsed/1e9:0,cycles?totals[0]*1000/cycles:0,cycles?totals[1]*1000/cycles:0,cycles?totals[2]*1000/cycles:0,max_thermal,!ok?"FAIL":stopped?"STOPPED":"PASS");
    return ok&&!stopped&&cycles>0;
}
extern "C" JNIEXPORT void JNICALL Java_org_asterion_diagnostics_htpv81_MainActivity_requestStop(JNIEnv*,jclass){stop_requested.store(true);}
extern "C" JNIEXPORT jstring JNICALL Java_org_asterion_diagnostics_htpv81_MainActivity_probe(JNIEnv* env,jclass,jstring nd,jstring dd,jobject pm){
    stop_requested.store(false);
    pthread_mutex_lock(&lock);used=0;report[0]=0;pthread_mutex_unlock(&lock);
    const char* native=env->GetStringUTFChars(nd,nullptr);const char* dsp=env->GetStringUTFChars(dd,nullptr);
    record("QAIRT 2.50.40.260831 | HTP-only sustained independent matrix probe | header core API=%u.%u",QNN_API_VERSION_MAJOR,QNN_API_VERSION_MINOR);
    bool all=false;
    if(native&&dsp&&pm){Runtime r;if(r.init(native,dsp))all=sustained(r,env,pm);}
    if(native)env->ReleaseStringUTFChars(nd,native);if(dsp)env->ReleaseStringUTFChars(dd,dsp);
    record("RESULT=%s (standalone sustained FP16 matrix graphs; not full Asterion training)",all?"PASS":"INCOMPLETE_OR_FAIL");
    pthread_mutex_lock(&lock);jstring value=env->NewStringUTF(report);pthread_mutex_unlock(&lock);return value;
}
CPP
# No STL dependency; use platform C ABI and SDK headers.
echo '=== Native compilation ==='
clang++ -std=c++17 -O2 -fPIC -shared -fno-exceptions -fno-rtti \
  -nostdlib++ -Wl,-z,max-page-size=16384 -Wl,--no-undefined \
  -I"$sdk/include/QNN" "$d/probe.cpp" -o "$lib/libhtpprobe.so" -llog -ldl -lm
readelf -d "$lib/libhtpprobe.so" | grep NEEDED || true
echo '=== Java and dex compilation ==='
javac --release 8 -classpath "$ANDROID_JAR" -d "$d/classes" "$d/MainActivity.java"
jar cf "$d/classes.jar" -C "$d/classes" .
d8 --lib "$ANDROID_JAR" --min-api 30 --output "$d/dex" "$d/classes.jar"
cp "$d/dex/classes.dex" "$d/pkg/"
echo '=== APK packaging ==='
aapt2 link -I "$RESOURCE_JAR" --manifest "$d/AndroidManifest.xml" -o "$d/unsigned.apk"
(cd "$d/pkg"; zip -q -0 -r "$d/unsigned.apk" classes.dex lib assets)
# Dedicated local diagnostic signing identity. Never touches other app keys.
key="$HOME/asterion-probe-sdk/htp-diagnostic-signing.p12"
if [ ! -f "$key" ]; then
  (umask 077; keytool -genkeypair -storetype PKCS12 -keystore "$key" -storepass localdiagnostic -keypass localdiagnostic -alias htpdiagnostic -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=Local HTP Diagnostic')
fi
apksigner sign --ks "$key" --ks-key-alias htpdiagnostic --ks-pass pass:localdiagnostic --key-pass pass:localdiagnostic --out "$d/signed.apk" "$d/unsigned.apk"
apksigner verify --verbose "$d/signed.apk"
cp "$d/signed.apk" "$OUT"
ls -lh "$OUT"
sha256sum "$OUT"
echo 'BUILD COMPLETE. Install the diagnostic update, then open Asterion NPU Probe. Tap Run, then Copy report.'
