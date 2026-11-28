package com.asterion.nexus

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.exp

/** Local shot-boundary evidence; never a narrative classifier or permission to cut. */
internal class NexusShotBoundaryModel private constructor(private val session:OrtSession):AutoCloseable {
    data class Boundary(val timeMs:Long,val confidence:Double)
    companion object {
        const val SHA="43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436"
        const val ID="transnetv2-43d4e5c4"
        private const val BYTES=31254511L
        private const val WIDTH=48
        private const val HEIGHT=27
        private const val FRAME=WIDTH*HEIGHT*3
        private const val COUNT=100
        private const val STEP_US=40000L
        private fun digest(file:File):String {
            val md=MessageDigest.getInstance("SHA-256")
            file.inputStream().use{input->val bytes=ByteArray(131072);while(true){val n=input.read(bytes);if(n<0)break;if(n>0)md.update(bytes,0,n)}}
            return md.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
        }
        @Synchronized fun open(context:Context):NexusShotBoundaryModel {
            val base="video-models/transnetv2"
            val descriptor=context.assets.open(base+".json").bufferedReader(Charsets.UTF_8).use{JSONObject(it.readText())}
            require(descriptor.getString("sha256")==SHA&&descriptor.getLong("bytes")==BYTES&&descriptor.getBoolean("reference_smoke_passed"))
            val dir=File(context.noBackupFilesDir,"nexus-video-models")
            check(dir.isDirectory||dir.mkdirs())
            val target=File(dir,ID+".onnx")
            if(!target.isFile||target.length()!=BYTES||digest(target)!=SHA){
                val part=File(dir,ID+".part")
                try{
                    context.assets.open(base+".onnx").use{input->part.outputStream().use{output->input.copyTo(output)}}
                    require(part.length()==BYTES&&digest(part)==SHA){"Shot model checksum mismatch"}
                    if(target.exists())check(target.delete())
                    check(part.renameTo(target))
                }finally{part.delete()}
            }
            val env=OrtEnvironment.getEnvironment()
            val session=OrtSession.SessionOptions().use{options->
                options.setIntraOpNumThreads(2);env.createSession(target.absolutePath,options)
            }
            try{
                require(session.inputNames==setOf("frames")&&session.outputNames==setOf("single_frame_predictions","all_frame_predictions"))
                return NexusShotBoundaryModel(session)
            }catch(e:Exception){session.close();throw e}
        }
        private fun rgb(image:Image,standard:Int,full:Boolean):ByteArray {
            require(image.format==ImageFormat.YUV_420_888&&image.planes.size==3){"Unsupported decoded pixel layout"}
            val rect=image.cropRect
            require(rect.width()>0&&rect.height()>0)
            val planes=image.planes
            val buffers=planes.map{it.buffer}
            fun sample(plane:Int,x:Int,y:Int):Int{
                val p=planes[plane];val b=buffers[plane]
                val index=b.position()+y*p.rowStride+x*p.pixelStride
                require(index in b.position() until b.limit()){"Decoder plane stride mismatch"}
                return b.get(index).toInt() and 255
            }
            val output=ByteArray(FRAME)
            // Center-of-cell sampling, using the source's advertised YUV range.
            var i=0
            for(y in 0 until HEIGHT)for(x in 0 until WIDTH){
                val sx=rect.left+((x+.5)*rect.width()/WIDTH).toInt().coerceIn(0,rect.width()-1)
                val sy=rect.top+((y+.5)*rect.height()/HEIGHT).toInt().coerceIn(0,rect.height()-1)
                val l=sample(0,sx,sy);val u=sample(1,sx/2,sy/2)-128;val v=sample(2,sx/2,sy/2)-128
                val yy=if(full)l.toDouble() else (l-16)*255.0/219
                val uu=if(full)u.toDouble() else u*255.0/224
                val vv=if(full)v.toDouble() else v*255.0/224
                val hd=standard==MediaFormat.COLOR_STANDARD_BT709
                val red=yy+(if(hd)1.5748 else 1.402)*vv
                val green=yy-(if(hd).1873 else .344136)*uu-(if(hd).4681 else .714136)*vv
                val blue=yy+(if(hd)1.8556 else 1.772)*uu
                output[i++]=red.toInt().coerceIn(0,255).toByte()
                output[i++]=green.toInt().coerceIn(0,255).toByte()
                output[i++]=blue.toInt().coerceIn(0,255).toByte()
            }
            return output
        }
        /** One sequential decode of a four-second region, bounded even on corrupt streams. */
        private fun window(source:NexusVideoExport.Source,centerMs:Long):Pair<Long,ByteArray>{
            require(centerMs in 0..source.duration)
            val start=(centerMs*1000-50*STEP_US).coerceIn(0L,(source.duration*1000-COUNT*STEP_US).coerceAtLeast(0))
            val output=ByteArray(COUNT*FRAME)
            val extractor=MediaExtractor()
            var decoder:MediaCodec?=null
            var started=false
            try{
                extractor.setDataSource(source.file.absolutePath)
                require(source.videoTrack in 0 until extractor.trackCount)
                val format=extractor.getTrackFormat(source.videoTrack)
                val mime=format.getString(MediaFormat.KEY_MIME)?:error("Video MIME unavailable")
                val colorStandard=if(format.containsKey(MediaFormat.KEY_COLOR_STANDARD))format.getInteger(MediaFormat.KEY_COLOR_STANDARD) else MediaFormat.COLOR_STANDARD_BT709
                val full=format.containsKey(MediaFormat.KEY_COLOR_RANGE)&&format.getInteger(MediaFormat.KEY_COLOR_RANGE)==MediaFormat.COLOR_RANGE_FULL
                extractor.selectTrack(source.videoTrack)
                extractor.seekTo(start,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                val codec=MediaCodec.createDecoderByType(mime);decoder=codec
                codec.configure(format,null,null,0);codec.start();started=true
                val info=MediaCodec.BufferInfo()
                var inputEnded=false;var outputEnded=false
                var next=0;var lastTime=-1L;var last:ByteArray?=null;var distinct=0
                val limit=SystemClock.elapsedRealtime()+45000
                while(!outputEnded&&next<COUNT){
                    if(Thread.currentThread().isInterrupted)throw InterruptedException("Scene analysis cancelled")
                    check(SystemClock.elapsedRealtime()<limit){"Bounded shot decode timed out"}
                    if(!inputEnded){
                        val index=codec.dequeueInputBuffer(5000)
                        if(index>=0){
                            val buffer=codec.getInputBuffer(index)?:error("Decoder input missing")
                            buffer.clear()
                            val time=extractor.sampleTime
                            val size=if(time<0||time>start+COUNT*STEP_US+1000000)-1 else extractor.readSampleData(buffer,0)
                            if(size<0){codec.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnded=true}
                            else{codec.queueInputBuffer(index,0,size,time,0);extractor.advance()}
                        }
                    }
                    val index=codec.dequeueOutputBuffer(info,5000)
                    if(index>=0){
                        try{
                            val time=info.presentationTimeUs
                            if(info.size>0&&time>=start-250000&&time>lastTime){
                                val image=codec.getOutputImage(index)?:error("Decoded YUV frame unavailable")
                                val frame=image.use{rgb(it,colorStandard,full)}
                                distinct++
                                while(next<COUNT&&start+next*STEP_US<=time){
                                    val wanted=start+next*STEP_US
                                    val chosen=if(last!=null&&abs(wanted-lastTime)<abs(time-wanted))last!! else frame
                                    if(wanted<source.duration*1000)require(minOf(abs(wanted-time),if(last!=null)abs(wanted-lastTime) else Long.MAX_VALUE)<=250000){"Sparse decoded frame evidence"}
                                    chosen.copyInto(output,next*FRAME);next++
                                }
                                last=frame;lastTime=time
                            }
                            if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)outputEnded=true
                        }finally{codec.releaseOutputBuffer(index,false)}
                    }
                }
                check(last!=null&&distinct>=minOf(50,(source.duration/80).toInt().coerceAtLeast(2))){"Too few decoded temporal samples"}
                while(next<COUNT){
                    require(start+next*STEP_US>=source.duration*1000-250000){"Incomplete decoded model window"}
                    last!!.copyInto(output,next*FRAME);next++
                }
                return start to output
            }finally{
                if(started)runCatching{decoder?.stop()}
                decoder?.release();extractor.release()
            }
        }
        internal fun probabilities(logits:FloatArray,startUs:Long):List<Boundary>{
            require(logits.size==COUNT&&logits.all{it.isFinite()})
            return (25..74).mapNotNull{i->
                val score=1.0/(1.0+exp(-logits[i].toDouble().coerceIn(-80.0,80.0)))
                if(score<.8||logits[i]<logits[i-1]||logits[i]<logits[i+1])null
                else Boundary((startUs+(i+1)*STEP_US)/1000,score)
            }
        }
    }
    fun around(source:NexusVideoExport.Source,timeMs:Long):List<Boundary>{
        val (start,bytes)=window(source,timeMs)
        val env=OrtEnvironment.getEnvironment()
        val input=ByteBuffer.allocateDirect(bytes.size).apply{put(bytes);flip()}
        return OnnxTensor.createTensor(env,input,longArrayOf(1,100,27,48,3),OnnxJavaType.UINT8).use{tensor->
            session.run(mapOf("frames" to tensor)).use{result->
                val primary=result.get("single_frame_predictions").orElseThrow{IllegalStateException("Shot logits missing")} as OnnxTensor
                val buf=primary.floatBuffer
                require(buf.remaining()==COUNT)
                val logits=FloatArray(COUNT);buf.get(logits)
                probabilities(logits,start).filter{it.timeMs in 1 until source.duration}
            }
        }
    }
    override fun close(){session.close()}
}
