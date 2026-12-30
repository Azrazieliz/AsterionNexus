package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.opengl.Matrix
import android.os.CancellationSignal
import com.openlocal.office.core.FgDerivedPreviewCache
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgCloudRevision
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.math.*

/** A native geometry view, using the exact parser, normalization, default
 * view and face lighting of the interactive mesh inspector. Source colors
 * requiring external materials are not represented. No texture is used as
 * a model poster and no synthetic geometry is introduced. */
internal object NexusMeshPreview {
    const val KIND="native-mesh-geometry-v1"
    fun supports(name:String)=name.endsWith(".obj",true)||name.endsWith(".stl",true)
    private class NoGeometryPoster:IOException()
    fun extract(c:Context,uri:Uri,name:String,mime:String,expectedSha:String?=null,expectedSize:Long=-1):Bitmap?{
        if(!supports(name))return null
        val loaded=NexusModelInput.openMesh(c,uri,name,mime,CancellationSignal())
        if(expectedSha!=null&&loaded.sha!=expectedSha||expectedSize>=0&&loaded.bytes!=expectedSize)
            throw IOException("Geometry preview original changed")
        if(loaded.model.externalMaterials)return null
        return raster(loaded.model)
    }
    fun prepareCloud(c:Context,client:FgTeraboxClient,path:String,name:String,size:Long,modified:Long,id:String,md5:String?):Bitmap?{
        val scope=client.metadataScope()
        client.requireScope(scope)
        if(md5==null||!md5.matches(Regex("[0-9a-f]{32}")))throw IOException("Checksum-qualified model revision unavailable")
        val key=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,id,size,modified,KIND,md5)
        val selection=FgCloudRevision.Selection(path,id.toLong(),size,modified,md5)
        val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(scope,selection)
        return try{
            FgDerivedPreviewCache.load(c,key){
                // ModelInput hashes all parser-consumed original bytes and
                // checks exact provider metadata before/after source reading.
                val image=extract(c,uri,name,FgTeraboxClient.mime(name),expectedSize=size)
                try{
                    client.requireScope(scope)
                    selection.requireDetails(client.selectedFileMetadata(path))
                    if(image==null)throw NoGeometryPoster()
                    FgDerivedPreviewCache.Produced(image,true)
                }catch(e:Exception){image?.recycle();throw e}
            }
        }catch(_:NoGeometryPoster){null}
    }
    private fun active(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Geometry preview cancelled")
    }
    /** Offscreen bounded depth-buffer renderer. The same perspective,
     * normalized coordinates, default pitch/yaw and two-sided diffuse
     * lighting as NexusMeshActivity are used, without an Activity or shared
     * EGL lifecycle. No triangle sampling or partial rendering. */
    internal fun raster(mesh:NexusMesh):Bitmap{
        // The costly case is a dense overlapping mesh. Adapt the preview
        // resolution to face count, retaining every actual triangle.
        // Ordinary low-poly models keep the full thumbnail resolution.
        val w=(sqrt(400_000_000.0/mesh.triangles.coerceAtLeast(1))).roundToInt().coerceIn(96,512)
        val h=w
        val pixels=IntArray(w*h){NexusViewRoles.CANVAS}
        val depth=FloatArray(w*h){Float.POSITIVE_INFINITY}
        val projection=FloatArray(16);val view=FloatArray(16);val model=FloatArray(16)
        val mv=FloatArray(16);val mvp=FloatArray(16)
        Matrix.perspectiveM(projection,0,48f,1f,.1f,30f)
        Matrix.setLookAtM(view,0,0f,0f,4.7f,0f,0f,0f,0f,1f,0f)
        Matrix.setIdentityM(model,0);Matrix.rotateM(model,0,15f,1f,0f,0f);Matrix.rotateM(model,0,30f,0f,1f,0f)
        Matrix.multiplyMM(mv,0,view,0,model,0);Matrix.multiplyMM(mvp,0,projection,0,mv,0)
        val x=FloatArray(3);val y=FloatArray(3);val z=FloatArray(3)
        val point=FloatArray(4);val projected=FloatArray(4)
        val light=sqrt(.35f*.35f+.65f*.65f+1f)
        var filled=false
        fun edge(ax:Float,ay:Float,bx:Float,by:Float,px:Float,py:Float)=(bx-ax)*(py-ay)-(by-ay)*(px-ax)
        for(i in mesh.positions.indices step 9){
            if(i%9216==0)active()
            for(v in 0..2){
                for(k in 0..2)point[k]=mesh.positions[i+3*v+k]
                point[3]=1f
                Matrix.multiplyMV(projected,0,mvp,0,point,0)
                val d=projected[3]
                if(d<=0f||!d.isFinite())throw IOException("Mesh view outside the valid projection")
                x[v]=(projected[0]/d+1f)*w/2
                y[v]=(1f-projected[1]/d)*h/2
                z[v]=projected[2]/d
            }
            val area=edge(x[0],y[0],x[1],y[1],x[2],y[2])
            if(abs(area)<1e-8f)continue
            val l=floor(x.minOrNull()!!).toInt().coerceIn(0,w-1)
            val r=ceil(x.maxOrNull()!!).toInt().coerceIn(0,w-1)
            val t=floor(y.minOrNull()!!).toInt().coerceIn(0,h-1)
            val b=ceil(y.maxOrNull()!!).toInt().coerceIn(0,h-1)
            point[0]=mesh.normals[i];point[1]=mesh.normals[i+1];point[2]=mesh.normals[i+2];point[3]=0f
            Matrix.multiplyMV(projected,0,mv,0,point,0)
            val diffuse=(abs((projected[0]*.35f+projected[1]*.65f+projected[2])/light)).coerceIn(0f,1f)
            val shade=.25f+.75f*diffuse
            val color=android.graphics.Color.rgb((255f*.80f*shade).toInt(),(255f*.79f*shade).toInt(),(255f*.85f*shade).toInt())
            for(py in t..b){
                if(py%32==0)active()
                val sy=py+.5f
                for(px in l..r){
                    val sx=px+.5f
                    val a0=edge(x[1],y[1],x[2],y[2],sx,sy)/area
                    val a1=edge(x[2],y[2],x[0],y[0],sx,sy)/area
                    val a2=1f-a0-a1
                    if(a0<0f||a1<0f||a2<0f)continue
                    val d=a0*z[0]+a1*z[1]+a2*z[2]
                    val at=py*w+px
                    if(d in -1f..1f&&d<depth[at]){depth[at]=d;pixels[at]=color;filled=true}
                }
            }
        }
        active()
        if(!filled)throw IOException("No model geometry was visible")
        return Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
    }
}
