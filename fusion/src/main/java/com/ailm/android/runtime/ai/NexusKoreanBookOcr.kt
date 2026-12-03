package com.ailm.android.runtime.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Separate Nexus book-only Korean specialist. Does not register or replace Core models. */
object NexusKoreanBookOcr {
    const val ID = "asterion-ppocrv5-korean"
    const val VERSION = "5.0.1"
    private const val ASSET = "bundled_ppocrv5_korean.zip"
    private const val REVISION = "3b76726c3606c4af92f5133b359ed14e0d30a455"
    private val files = listOf("det.onnx","rec.onnx","dict.txt")
    data class Line(val text:String,val confidence:Double,val x:Int,val y:Int,val w:Int,val h:Int)
    data class Result(val lines:List<Line>,val boxes:Int,val width:Int,val height:Int)
    private data class Installed(val directory:File,val height:Int,val classes:Int,val labels:List<String>)
    private var installed:Installed?=null
    private fun sha(file:File):String {
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val bytes=ByteArray(131072);while(true){val n=input.read(bytes);if(n<0)break;if(n>0)md.update(bytes,0,n)}}
        return md.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    @Synchronized private fun install(context:Context):Installed? {
        val dir=File(context.noBackupFilesDir,"nexus-korean-ocr-"+REVISION)
        installed?.let{if(it.directory==dir&&files.all{n->File(dir,n).isFile})return it}
        if(context.assets.list("")?.contains(ASSET)!=true)return null
        check(dir.isDirectory||dir.mkdirs())
        val zip=File.createTempFile("nexus-korean-ocr-",".zip",context.cacheDir)
        try{
            context.assets.open(ASSET).use{input->zip.outputStream().use{output->
                val b=ByteArray(131072);var total=0L
                while(true){val n=input.read(b);if(n<0)break;total+=n;require(total<=64L*1024*1024);output.write(b,0,n)}
            }}
            ZipFile(zip).use{archive->
                val descriptor=archive.getEntry("metadata.json")?:error("Missing Korean OCR manifest")
                require(descriptor.size in 1..100000)
                val meta=archive.getInputStream(descriptor).bufferedReader(Charsets.UTF_8).use{JSONObject(it.readText())}
                require(meta.getString("model_id")==ID&&meta.getString("source_revision")==REVISION)
                require(meta.getJSONArray("reference_smoke").length()>=2)
                val hashes=meta.getJSONObject("artifact_sha256")
                for(name in files){
                    val entry=archive.getEntry(name)?:error("Missing Korean OCR artifact")
                    require(entry.size in 1..64000000)
                    val target=File(dir,name)
                    val expected=hashes.getString(name)
                    require(expected.matches(Regex("[a-f0-9]{64}")))
                    if(!target.isFile||target.length()!=entry.size||sha(target)!=expected){
                        val part=File(dir,name+".part")
                        try{
                            archive.getInputStream(entry).use{input->part.outputStream().use{output->input.copyTo(output)}}
                            require(part.length()==entry.size&&sha(part)==expected){"Korean OCR asset checksum mismatch"}
                            if(target.exists())check(target.delete())
                            check(part.renameTo(target))
                        }finally{part.delete()}
                    }
                }
                val dictionary=File(dir,"dict.txt").readLines(Charsets.UTF_8).mapIndexed{i,s->if(i==0)s.removePrefix("\uFEFF")else s}
                val height=meta.getInt("height");val classes=meta.getInt("class_count")
                require(height in setOf(32,48,64)&&dictionary.size+2==classes&&classes in 1000..20000)
                return Installed(dir,height,classes,listOf("")+dictionary+listOf(" ")).also{installed=it}
            }
        }finally{zip.delete()}
    }
    private fun normalized(bitmap:Bitmap,width:Int,height:Int,paddedWidth:Int,mean:FloatArray,std:FloatArray):FloatArray{
        val resized=Bitmap.createScaledBitmap(bitmap,width,height,true)
        try{
            val pixels=IntArray(width*height);resized.getPixels(pixels,0,width,0,0,width,height)
            val plane=paddedWidth*height;val result=FloatArray(plane*3)
            for(i in pixels.indices){
                val p=pixels[i];val dst=(i/width)*paddedWidth+i%width
                result[dst]=((p and 255)/255f-mean[0])/std[0]
                result[plane+dst]=((p ushr 8 and 255)/255f-mean[1])/std[1]
                result[2*plane+dst]=((p ushr 16 and 255)/255f-mean[2])/std[2]
            }
            return result
        }finally{if(resized!==bitmap)resized.recycle()}
    }
    private fun source(file:File):Bitmap {
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.path,bounds)
        require(bounds.outWidth>0&&bounds.outHeight>0){"Unreadable OCR page"}
        var sample=1
        while(max(bounds.outWidth/sample,bounds.outHeight/sample)>2048)sample*=2
        return BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888})
            ?:error("Unreadable OCR page")
    }
    @JvmStatic fun recognize(context:Context,file:File):Result? {
        val requestId=UUID.randomUUID().toString()
        val request=AiExecutionRequest(
            sessionId=requestId,taskId=requestId,taskType="ocr",modelId=ID,version=VERSION,
            runtimeHint="onnx",attempt=1,deadlineAtMs=System.currentTimeMillis()+180_000L,
            payload=mapOf("independent_request" to true),
        )
        // A book page owns one deadline across detection and every text crop.
        // Automation Pause/Stop must not cancel an independent reader request.
        return runBlocking(Dispatchers.IO){
            NativeInferenceCancellation.withRequest(request){recognizePage(context,file)}
        }
    }
    private fun recognizePage(context:Context,file:File):Result? {
        val model=install(context.applicationContext)?:return null
        val image=source(file)
        try{
            val scale=min(1f,960f/max(image.width,image.height))
            val w=((image.width*scale/32).roundToInt()*32).coerceIn(32,960)
            val h=((image.height*scale/32).roundToInt()*32).coerceIn(32,960)
            val env=OrtEnvironment.getEnvironment()
            val boxes=OrtSession.SessionOptions().use{options->
                options.setIntraOpNumThreads(2)
                env.createSession(File(model.directory,"det.onnx").path,options).use{det->
                    val input=normalized(image,w,h,w,floatArrayOf(.485f,.456f,.406f),floatArrayOf(.229f,.224f,.225f))
                    OnnxTensor.createTensor(env,FloatBuffer.wrap(input),longArrayOf(1,3,h.toLong(),w.toLong())).use{tensor->
                        NativeInferenceCancellation.run(det,mapOf("x" to tensor)).use{result->
                            val out=result[0] as OnnxTensor;val shape=(out.info as TensorInfo).shape
                            require(shape.size==4&&shape[0]==1L&&shape[1]==1L)
                            val ow=shape[3].toInt();val oh=shape[2].toInt()
                            require(ow in 1..960&&oh in 1..960)
                            val buf=out.floatBuffer
                            require(buf.remaining()==ow*oh)
                            val values=FloatArray(buf.remaining());buf.get(values)
                            require(values.all{it.isFinite()})
                            PaddleOcrDbPostProcessor.boxes(values.asList(),ow,oh,image.width,image.height)
                        }
                    }
                }
            }
            val lines=mutableListOf<Line>()
            if(boxes.isNotEmpty())OrtSession.SessionOptions().use{options->
                options.setIntraOpNumThreads(2)
                env.createSession(File(model.directory,"rec.onnx").path,options).use{rec->
                    for(box in boxes){
                        if(Thread.currentThread().isInterrupted)throw InterruptedException("OCR cancelled")
                        val crop=Bitmap.createBitmap(image,box.left,box.top,box.right-box.left,box.bottom-box.top)
                        try{
                            val width=ceil(model.height*crop.width.toDouble()/crop.height).toInt().coerceIn(1,320)
                            val input=normalized(crop,width,model.height,320,floatArrayOf(.5f,.5f,.5f),floatArrayOf(.5f,.5f,.5f))
                            OnnxTensor.createTensor(env,FloatBuffer.wrap(input),longArrayOf(1,3,model.height.toLong(),320)).use{tensor->
                                NativeInferenceCancellation.run(rec,mapOf("x" to tensor)).use{result->
                                    val out=result[0] as OnnxTensor;val shape=(out.info as TensorInfo).shape
                                    require(shape.size==3&&shape[0]==1L&&shape[2]==model.classes.toLong()&&shape[1] in 1L..1024L)
                                    val scores=out.floatBuffer;require(scores.remaining().toLong()==shape[1]*shape[2])
                                    val text=StringBuilder();var previous=0;var confidence=0.0;var emitted=0
                                    repeat(shape[1].toInt()){
                                        var index=0;var best=Float.NEGATIVE_INFINITY
                                        repeat(model.classes){i->val value=scores.get();if(value>best){best=value;index=i}}
                                        require(best.isFinite()&&best in 0f..1.00001f)
                                        if(index!=0&&index!=previous){text.append(model.labels[index]);confidence+=best.coerceAtMost(1f);emitted++}
                                        previous=index
                                    }
                                    if(emitted>0&&confidence/emitted>=0.5&&text.isNotBlank())
                                        lines.add(Line(text.toString(),confidence/emitted,box.left,box.top,box.right-box.left,box.bottom-box.top))
                                }
                            }
                        }finally{if(crop!==image)crop.recycle()}
                    }
                }
            }
            return Result(lines,boxes.size,image.width,image.height)
        }finally{image.recycle()}
    }
}
