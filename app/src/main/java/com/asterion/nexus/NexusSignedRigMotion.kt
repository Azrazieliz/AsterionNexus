package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import kotlin.math.*

/** Play the signed finite local orientation law on an actual named receiver
 * joint. Source programs own every sample and exact clock; the host never
 * synthesizes missing samples, extrapolates, or claims independent quality. */
internal object NexusSignedRigMotion {
    const val SCHEMA="asterion.e04-signed-k06-local-motion/1"
    private const val OP="motion.sample-observed-interval"
    private val p=NexusCorpusProtocol
    fun accepts(row:JSONObject)=row.optString("profile")=="K06"&&NexusMotionAvailability.current(row)&&row.optBoolean("signedRigMotion")
    private fun array(a:JSONArray,n:Int)=DoubleArray(n){i->a.getDouble(i).also{require(it.isFinite())}}.also{require(a.length()==n)}
    private fun unit(a:JSONArray)=array(a,4).also{require(abs(it.sumOf{v->v*v}-1.0)<1e-5)}
    private fun equivalent(a:DoubleArray,b:DoubleArray)=abs(a.indices.sumOf{i->a[i]*b[i]})>=1.0-1e-10
    internal fun supported(law:JSONObject):Boolean{
        val domain=law.optJSONObject("domain")?:return false
        return law.optString("schema")=="asterion.fitted-native-finite-motion/1"&&
            law.optString("frame")=="body"&&law.optString("units")=="unit-quaternion-xyzw"&&
            domain.optString("quantity")=="joint-local-quaternion"&&domain.optString("joint").isNotBlank()&&domain.has("parent")&&
            runCatching{unit(domain.getJSONArray("restQuaternion"));true}.getOrDefault(false)&&
            (law.optJSONArray("segments")?.length()?:0)>0
    }

    internal fun authored(driver:JSONObject):Boolean{
        val binding=driver.optJSONObject("receiverBinding")?:return false
        return driver.optString("receiverBindingState")=="exact-authored-bind-description"&&driver.optBoolean("receiverBindingRequired")&&
            driver.optString("basis") in setOf("finite-linear","finite-hermite","periodic-cubic","harmonic")&&
            driver.optString("effect")=="translation-displacement"&&driver.optString("frame")=="parent-local-xyz"&&driver.optString("units")=="m"&&
            binding.optString("joint").isNotBlank()&&driver.optString("target")=="joint/"+binding.optString("joint")&&binding.has("parent")&&
            runCatching{array(binding.getJSONArray("restTranslation"),3);unit(binding.getJSONArray("restRotation"));true}.getOrDefault(false)
    }
    internal fun hasAuthored(drivers:JSONObject)=drivers.length()>0&&drivers.keys().asSequence().all{authored(drivers.getJSONObject(it))}

    /** Source roster lives in the exact mechanism's signed native program.
     * Resolve its object pointer, not a local guessed list of system names. */
    internal fun laws(native:NativePackage,namespace:String,revision:String,exports:JSONObject):JSONObject?{
        val exported=exports.optJSONObject(OP)?:return null
        fun get(kind:String,id:String,pointer:String):Any{
            val q=JSONObject().put("method","nativeQuery").put("operation","get").put("namespace",namespace)
                .put("revision",revision).put("kind",kind).put("id",id).put("pointer",pointer).put("limit",1)
            val response=JSONObject(native.request(q.toString()));val rows=response.getJSONArray("records")
            require(response.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==id)
            return if(rows.getJSONObject(0).getBoolean("present"))rows.getJSONObject(0).get("value")else JSONObject.NULL
        }
        val mechanism=exported.getString("object")
        val program=get("mechanisms",mechanism,"/payload/program") as? String?:return null
        // Exact finite sampler declaration; a differently authored sampler
        // is not silently interpreted as the native finite roster.
        val header=get("objects",program,"/payload/body/bindings/0/name")
        val op=get("objects",program,"/payload/body/bindings/0/value/op")
        if(header!="laws"||op!="const")return null
        val roster=get("objects",program,"/payload/body/bindings/0/value/value") as? JSONObject?:return null
        return roster.takeIf{it.length()>0&&it.keys().asSequence().all{key->supported(it.getJSONObject(key))}}
    }

    const val PERIODIC_OP="motion.sample-rig-cycle"
    const val FINITE_OP="motion.sample-rig-finite"
    private const val PERIODIC_SCHEMA="asterion.measured-local-rig-cycle/1"
    private const val FINITE_SCHEMA="asterion.measured-local-rig-finite/1"
    /** The signed profile owns both measured law and its native operation.
     * Metadata alone, a loop label or an observation receipt is insufficient. */
    internal fun periodicLaw(native:NativePackage,namespace:String,revision:String,exports:JSONObject):JSONObject?=
        measuredLaw(native,namespace,revision,exports,false)
    internal fun finiteLaw(native:NativePackage,namespace:String,revision:String,exports:JSONObject):JSONObject?=
        measuredLaw(native,namespace,revision,exports,true)
    private fun measuredLaw(native:NativePackage,namespace:String,revision:String,exports:JSONObject,finite:Boolean):JSONObject?{
        val operation=if(finite)FINITE_OP else PERIODIC_OP
        val schema=if(finite)FINITE_SCHEMA else PERIODIC_SCHEMA
        val clock=if(finite)"sourceFrames" else "periodFrames"
        val field=if(finite)"observedRigFinite" else "observedRigCycle"
        if(!exports.has(operation))return null
        val root=exports.getJSONObject("asterion.profile").getString("object")
        val response=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","get")
            .put("namespace",namespace).put("revision",revision).put("kind","objects").put("id",root)
            .put("pointer","/payload/data/motion/$field").put("limit",1).toString()))
        val rows=response.getJSONArray("records");require(response.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==root)
        val law=rows.getJSONObject(0).takeIf{it.getBoolean("present")}?.optJSONObject("value")?:return null
        require(law.getString("schema")==schema&&p.sha.matches(law.getString("sourceSha256"))&&
            p.sha.matches(law.getString("sourceRigDigest"))&&law.getInt(clock)>=2&&law.getInt("sourceFps")>0&&(!finite||law.get("wrap")==false)&&
            law.get("independentlyAccepted")==false&&law.get("contactEstablished")==false&&law.get("scaleMotionEstablished")==false&&
            law.get("skinDeformationClosureEstablished")==false&&law.get("crossBodyApplicabilityEstablished")==false)
        val tracks=law.getJSONArray("tracks");require(tracks.length()>0)
        val ids=HashSet<String>()
        for(i in 0 until tracks.length()){
            val track=tracks.getJSONObject(i);val domain=track.getJSONObject("domain");val kind=track.getString("kind")
            val proof=track.getJSONObject("sourceLawReadback")
            require(ids.add(track.getString("system"))&&domain.getString("joint").isNotBlank()&&domain.has("parent"))
            if(finite)require(track.getString("interpolation") in setOf("LINEAR","STEP")&&proof.getBoolean("exactPortableKeyBitsRetained")&&
                proof.getLong("checkedSourceSamples")>0&&proof.get("independentCapture")==false)
            else require(proof.getBoolean("exactSeam")&&proof.getLong("heldoutSamples")>0)
            unit(domain.getJSONArray("restQuaternion"))
            if(kind=="translation")require(track.getString("frame")=="parent-local-xyz"&&track.getString("units")=="m"&&
                domain.getString("quantity")=="translation-displacement"&&array(domain.getJSONArray("restTranslation"),3).size==3)
            else require(kind=="rotation"&&track.getString("frame")=="body"&&track.getString("units")=="unit-quaternion-xyzw"&&domain.getString("quantity")=="joint-local-quaternion")
        }
        return law
    }
    private fun sampleMeasured(native:NativePackage,law:JSONObject,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal,finite:Boolean):Map<String,JSONArray>{
        val clock=if(finite)"sourceFrames" else "periodFrames";val count=law.getInt(clock)
        val sourceFps=law.getInt("sourceFps")
        val operation=if(finite)FINITE_OP else PERIODIC_OP
        val schema=if(finite)FINITE_SCHEMA else PERIODIC_SCHEMA
        if(finite)require(!loop&&Math.multiplyExact((frames-1).toLong(),sourceFps.toLong())<=Math.multiplyExact((count-1).toLong(),fps.toLong())){
            "The selected finite Motion cannot wrap or extend beyond the retained original action"
        }else if(loop)require(Math.multiplyExact((frames-1).toLong(),sourceFps.toLong())%Math.multiplyExact(count.toLong(),fps.toLong())==0L){
            "The requested repeating playback clock does not finish at a measured source phase boundary"
        }
        val tracks=law.getJSONArray("tracks");val expected=(0 until tracks.length()).map(tracks::getJSONObject).associateBy{it.getString("system")}
        val out=expected.keys.associateWith{JSONArray()}
        var offset=0;var tile=128
        while(offset<frames){
            signal.throwIfCanceled()
            val n=minOf(tile,frames-offset)
            val times=JSONArray((0 until n).map{JSONObject().put("numerator",offset+it).put("denominator",fps)})
            val result=try{JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",operation)
                .put("inputs",JSONObject().put("times",times)).toString())).getJSONObject("result")}
                catch(e:Exception){signal.throwIfCanceled();if(n>1&&listOf("E_RESOURCE","E_LIMIT","E_BUDGET").any{e.message.orEmpty().contains(it)}){tile=maxOf(1,n/2);continue};throw e}
            require(result.getString("schema")==schema&&result.getString("state")== (if(finite)"measured-local-finite-sample" else "measured-local-periodic-sample"))
            require(result.getInt(clock)==count&&result.getInt("sourceFps")==sourceFps&&result.getString("sourceSha256")==law.getString("sourceSha256")&&
                result.get("receiverModified")==false&&result.get("independentlyAccepted")==false&&(!finite||result.get("wrap")==false))
            val rows=result.getJSONArray("tracks");require(rows.length()==expected.size);val seen=HashSet<String>()
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val id=row.getString("system");require(seen.add(id));val track=expected.getValue(id)
                require(row.getString("kind")==track.getString("kind")&&row.getString("frame")==track.getString("frame")&&row.getString("units")==track.getString("units")&&
                    p.same(row.getJSONObject("domain"),track.getJSONObject("domain"))&&(!finite||row.getString("interpolation")==track.getString("interpolation")))
                val samples=row.getJSONArray("samples");require(samples.length()==n)
                for(j in 0 until n){
                    val sample=samples.getJSONObject(j);require(p.same(sample.getJSONObject("time"),times.getJSONObject(j)))
                    val value=sample.getJSONArray("value");if(track.getString("kind")=="rotation")unit(value)else array(value,3)
                    out.getValue(id).put(value)
                }
            }
            offset+=n
        }
        return out
    }

    /** Reopen and observe the actual signed periodic sampler before the
     * new working Knowledge is retained. The source law was separately
     * measured across the repeated original, not qualified by this check. */
    internal fun checkPeriodic(native:NativePackage,namespace:String,revision:String,exports:JSONObject){
        val law=checkNotNull(periodicLaw(native,namespace,revision,exports))
        val period=law.getInt("periodFrames");val fps=law.getInt("sourceFps")
        val times=JSONArray(listOf(0,period,Math.multiplyExact(period,2)).map{JSONObject().put("numerator",it).put("denominator",fps)})
        val result=JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",PERIODIC_OP)
            .put("inputs",JSONObject().put("times",times)).toString())).getJSONObject("result")
        require(result.getString("schema")==PERIODIC_SCHEMA&&result.getString("sourceSha256")==law.getString("sourceSha256")&&
            result.get("receiverModified")==false&&result.get("independentlyAccepted")==false)
        val tracks=law.getJSONArray("tracks");val expected=(0 until tracks.length()).map(tracks::getJSONObject).associateBy{it.getString("system")}
        val rows=result.getJSONArray("tracks");require(rows.length()==expected.size);val seen=HashSet<String>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val id=row.getString("system");require(seen.add(id));val track=expected.getValue(id)
            val samples=row.getJSONArray("samples");require(samples.length()==3)
            val width=if(track.getString("kind")=="rotation")4 else 3
            val a=array(track.getJSONArray("keys").getJSONObject(0).getJSONArray("value"),width)
            for(j in 0 until 3){
                val sample=samples.getJSONObject(j);require(p.same(sample.getJSONObject("time"),times.getJSONObject(j)))
                val z=array(sample.getJSONArray("value"),width)
                require(if(width==4)equivalent(a,z)else a.indices.all{a[it]==z[it]})
            }
        }
    }

    internal fun checkFinite(native:NativePackage,namespace:String,revision:String,exports:JSONObject){
        val law=checkNotNull(finiteLaw(native,namespace,revision,exports))
        val frames=law.getInt("sourceFrames");val fps=law.getInt("sourceFps")
        val times=JSONArray(listOf(0,frames-1).map{JSONObject().put("numerator",it).put("denominator",fps)})
        val result=JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",FINITE_OP)
            .put("inputs",JSONObject().put("times",times)).toString())).getJSONObject("result")
        require(result.getString("schema")==FINITE_SCHEMA&&result.getString("state")=="measured-local-finite-sample"&&
            result.getInt("sourceFrames")==frames&&result.getInt("sourceFps")==fps&&result.getString("sourceSha256")==law.getString("sourceSha256")&&
            result.get("wrap")==false&&result.get("receiverModified")==false&&result.get("independentlyAccepted")==false)
        val tracks=law.getJSONArray("tracks");val expected=(0 until tracks.length()).map(tracks::getJSONObject).associateBy{it.getString("system")}
        val rows=result.getJSONArray("tracks");require(rows.length()==expected.size);val seen=HashSet<String>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val id=row.getString("system");require(seen.add(id));val track=expected.getValue(id)
            val rotation=track.getString("kind")=="rotation";val width=if(rotation)4 else 3
            require(row.getString("interpolation")==track.getString("interpolation")&&p.same(row.getJSONObject("domain"),track.getJSONObject("domain")))
            val keys=track.getJSONArray("keys");val samples=row.getJSONArray("samples");require(samples.length()==2)
            for(j in 0 until 2){
                val frame=if(j==0)0 else frames-1
                val key=(0 until keys.length()).map(keys::getJSONObject).first{it.getInt("frame")==frame}
                val bits=key.getJSONArray("valueBits");require(bits.length()==width)
                val original=DoubleArray(width){k->val raw=bits.getLong(k);require(raw in 0L..0xffffffffL);Float.fromBits(raw.toInt()).toDouble()}
                if(!rotation){val rest=array(track.getJSONObject("domain").getJSONArray("restTranslation"),3)
                    for(k in 0 until 3)original[k]-=rest[k]}
                val sample=samples.getJSONObject(j);require(p.same(sample.getJSONObject("time"),times.getJSONObject(j)))
                val actual=if(rotation)unit(sample.getJSONArray("value"))else array(sample.getJSONArray("value"),width)
                if(rotation){
                    val length=sqrt(original.sumOf{it*it});require(length.isFinite()&&length>0.0)
                    require(equivalent(DoubleArray(4){k->original[k]/length},actual))
                }else require(original.indices.all{abs(original[it]-actual[it])<=1e-10*maxOf(1.0,abs(original[it]))})
            }
        }
    }

    private data class Clock(val n:BigInteger,val d:BigInteger):Comparable<Clock>{
        init{require(d.signum()>0)}
        override fun compareTo(other:Clock)=n.multiply(other.d).compareTo(other.n.multiply(d))
        fun plus(i:Int,fps:Int):Clock{
            val f=BigInteger.valueOf(fps.toLong());val next=n*f+d*BigInteger.valueOf(i.toLong());val den=d*f;val g=next.gcd(den)
            return Clock(next/g,den/g)
        }
        fun json()=JSONObject().put("numerator",n.longValueExact()).put("denominator",d.longValueExact())
    }
    private fun clock(value:JSONObject)=Clock(BigInteger.valueOf(value.getLong("numerator")),BigInteger.valueOf(value.getLong("denominator")))

    internal fun bind(domain:JSONObject,contexts:JSONArray):JSONObject{
        val found=(0 until contexts.length()).map{contexts.getJSONObject(it)}.singleOrNull{
            it.getJSONObject("joint").getString("joint")==domain.getString("joint")
        }?:error("The selected model has no unique named joint for this signed Motion")
        val joint=found.getJSONObject("joint")
        require(joint.has("parent")&&joint.get("parent")==domain.get("parent")){
            "The selected model has different parent topology for this Motion"
        }
        unit(joint.getJSONArray("restRotation"));unit(domain.getJSONArray("restQuaternion"))
        return found
    }

    private fun sample(native:NativePackage,system:String,law:JSONObject,start:Clock,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal):JSONArray{
        val segments=law.getJSONArray("segments")
        val end=start.plus(frames-1,fps)
        var covered=start
        for(i in 0 until segments.length()){
            val segment=segments.getJSONObject(i);val a=clock(segment.getJSONObject("startClock"));val z=clock(segment.getJSONObject("endClock"))
            if(z<=covered)continue
            require(a<=covered&&z>a){"The signed Motion has a gap on the requested playback clock"}
            covered=z
            if(covered>=end)break
        }
        require(covered>=end){"The requested duration exceeds the observed Motion interval"}
        val result=JSONArray();var offset=0;var tile=128
        while(offset<frames){
            signal.throwIfCanceled()
            val n=minOf(tile,frames-offset)
            val times=JSONArray((0 until n).map{start.plus(offset+it,fps).json()})
            val reply=try{JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",OP)
                .put("inputs",JSONObject().put("system",system).put("times",times)).toString())).getJSONObject("result")}
            catch(e:Exception){signal.throwIfCanceled();if(n>1&&listOf("E_RESOURCE","E_LIMIT","E_BUDGET").any{e.message.orEmpty().contains(it)}){tile=maxOf(1,n/2);continue};throw e}
            require(reply.getString("state")=="native-finite-observation"&&reply.getString("system")==system&&
                reply.getString("clockUnits")=="s"&&!reply.getBoolean("wrap")&&!reply.getBoolean("receiverModified")&&
                reply.getString("units")==law.getString("units")&&reply.getString("frame")==law.getString("frame")&&p.same(reply.getJSONObject("domain"),law.getJSONObject("domain")))
            val rows=reply.getJSONArray("samples");require(rows.length()==n)
            for(j in 0 until n){
                val row=rows.getJSONObject(j);require(row.getString("state")=="supported-finite-observation"&&
                    clock(row.getJSONObject("time")).compareTo(start.plus(offset+j,fps))==0)
                val value=row.getJSONArray("value");unit(value);result.put(value)
            }
            offset+=n
        }
        if(loop)require(equivalent(unit(result.getJSONArray(0)),unit(result.getJSONArray(frames-1)))){"The observed Motion does not close on this playback clock"}
        return result
    }

    /** Reopen exact authored driver rosters from the same signed file.
     * Source-owned translation values are in metres, relative to rest in
     * the named parent-local chart. */
    private fun authoredRosters(native:NativePackage,pin:NexusPrivateReviewSource.Binding,exports:JSONObject):List<Pair<String,JSONObject>>{
        val id=exports.getJSONObject("asterion.profile").getString("object")
        fun member(path:String):JSONObject?{
            val q=JSONObject().put("method","nativeQuery").put("operation","get").put("namespace",pin.namespace).put("revision",pin.revision)
                .put("kind","objects").put("id",id).put("pointer",path).put("limit",1)
            val response=JSONObject(native.request(q.toString()));val rows=response.getJSONArray("records")
            require(response.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==id)
            return rows.getJSONObject(0).takeIf{it.getBoolean("present")}?.optJSONObject("value")
        }
        val out=ArrayList<Pair<String,JSONObject>>()
        for((operation,path) in listOf("motion.sample-timeline" to "/payload/data/motion/drivers",
            "motion.sample-authored-timeline" to "/payload/data/motion/authoredFiniteConstruction/drivers")){
            if(!exports.has(operation))continue
            val roster=member(path)?:continue
            if(hasAuthored(roster))out.add(operation to roster)
        }
        return out
    }

    private fun sampleAuthored(native:NativePackage,operation:String,drivers:JSONObject,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal):Map<String,JSONArray>{
        val output=drivers.keys().asSequence().associateWith{JSONArray()}
        // An interval can have exact samples at the video clock yet pass
        // through a factual hole between them. Require observed/authored
        // finite segment support for the entire requested extent.
        val end=(frames-1).toDouble()/fps
        for(id in drivers.keys()){
            val driver=drivers.getJSONObject(id)
            if(driver.optString("basis") in setOf("finite-linear","finite-hermite")){
                val segments=driver.getJSONArray("segments");var covered=0.0
                for(i in 0 until segments.length()){
                    val segment=segments.getJSONObject(i);val a=segment.getDouble("start");val z=segment.getDouble("end")
                    require(a.isFinite()&&z.isFinite()&&z>a)
                    if(z<=covered)continue
                    require(a<=covered){"The authored trajectory has an unsupported interval"}
                    covered=z
                    if(covered>=end)break
                }
                require(covered>=end){"The authored trajectory does not cover the requested duration"}
            }
        }
        var offset=0;var tile=128
        while(offset<frames){
            signal.throwIfCanceled()
            val n=minOf(tile,frames-offset);val times=List(n){(offset+it).toDouble()/fps}
            val reply=try{JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",operation)
                .put("inputs",JSONObject().put("times",JSONArray(times))).toString())).getJSONObject("result")}
            catch(e:Exception){signal.throwIfCanceled();if(n>1&&listOf("E_RESOURCE","E_LIMIT","E_BUDGET").any{e.message.orEmpty().contains(it)}){tile=maxOf(1,n/2);continue};throw e}
            require(reply.getString("scope")=="task-state"&&!reply.getBoolean("receiverModified"))
            val rows=reply.getJSONArray("drivers");require(rows.length()==output.size)
            val seen=HashSet<String>()
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val id=row.getString("id");require(seen.add(id)&&output.containsKey(id))
                val driver=drivers.getJSONObject(id)
                require(row.getString("target")==driver.getString("target")&&row.getString("frame")=="parent-local-xyz"&&row.getString("units")=="m"&&
                    row.getString("receiverBindingState")=="exact-authored-bind-description"&&p.same(row.getJSONObject("receiverBinding"),driver.getJSONObject("receiverBinding")))
                val samples=row.getJSONArray("samples");require(samples.length()==n)
                for(j in 0 until n){
                    val sample=samples.getJSONObject(j);require(abs(sample.getDouble("time")-times[j])<=1e-8*max(1.0,abs(times[j]))&&
                        sample.getString("state") in setOf("supported-finite-motion","cyclic-motion")){"The authored trajectory has no sample on the requested playback clock"}
                    val value=sample.getJSONArray("value");array(value,3);output.getValue(id).put(value)
                }
            }
            offset+=n
        }
        if(loop)for(samples in output.values){
            val a=array(samples.getJSONArray(0),3);val z=array(samples.getJSONArray(frames-1),3)
            require(a.indices.all{abs(a[it]-z[it])<=1e-8*max(1.0,max(abs(a[it]),abs(z[it])))}){"Signed authored local translation does not close on this playback clock"}
        }
        return output
    }

    fun prepare(c:Context,knowledge:List<JSONObject>,rig:JSONObject,sourceSha:String,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal):JSONObject{
        require(knowledge.isNotEmpty()&&knowledge.all(::accepts)&&frames>=2&&fps>0)
        val rows=JSONArray();val pins=JSONArray();val joints=HashSet<Pair<Int,String>>()
        var optionalSourceWire=0L
        for(row in knowledge){
            val pin=NexusKnowledgeFiles.requireStudySelection(c,row);val source=NexusResponsiveMotion.pin(row);pins.put(source)
            NexusVisualKnowledge.read(c,pin,signal){native->
                val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
                val report=closure.getJSONObject("report")
                require(closure.getBoolean("complete")&&report.getString("signedManifestChunk")==row.getString("manifestChunk")&&
                    report.getString("namespace")==pin.namespace&&report.getString("revision")==pin.revision&&report.getString("profile")=="K06"&&
                    report.getLong("committedBytes")==pin.bytes&&report.getLong("physicalBytes")==pin.bytes&&report.getLong("ignoredTailBytes")==0L)
                val metadata=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                    .put("namespace",pin.namespace).put("revision",pin.revision).put("manifestChunk",row.getString("manifestChunk")).toString()))
                require(metadata.getBoolean("complete")&&metadata.getString("namespace")==pin.namespace&&metadata.getString("revision")==pin.revision&&
                    metadata.getString("profile")=="K06"&&metadata.getString("manifestChunk")==row.getString("manifestChunk"))
                val exports=metadata.getJSONObject("exports")
                val roster=laws(native,pin.namespace,pin.revision,exports)?:JSONObject()
                val authored=authoredRosters(native,pin,exports)
                val periodic=periodicLaw(native,pin.namespace,pin.revision,exports)
                val finite=finiteLaw(native,pin.namespace,pin.revision,exports)
                require(periodic==null||finite==null)
                require(roster.length()>0||authored.isNotEmpty()||periodic!=null||finite!=null)
                val measured=periodic?:finite
                if(measured!=null){
                    require(roster.length()==0&&authored.isEmpty()){"Measured retained rig law is a distinct source authority"}
                    val samples=sampleMeasured(native,measured,frames,fps,loop,signal,finite!=null)
                    val tracks=measured.getJSONArray("tracks")
                    for(i in 0 until tracks.length()){
                        val track=tracks.getJSONObject(i);val id=track.getString("system");val kind=track.getString("kind");val domain=track.getJSONObject("domain")
                        val receiver=bind(domain,rig.getJSONArray("directJointContexts"));val node=receiver.getInt("node")
                        require(joints.add(node to kind)){"Selected Motion files provide conflicting authority for a single joint"}
                        val selected=JSONObject().put("kind",kind).put("node",node).put("joint",receiver.getJSONObject("joint")).put("domain",domain)
                            .put("source",source).put("system",id).put("operation",if(finite!=null)FINITE_OP else PERIODIC_OP).put("frame",track.getString("frame")).put("units",track.getString("units"))
                            .put("samples",samples.getValue(id))
                        // The finite signed sampler owns the actual source
                        // accessor clock and binary32 keys. Preserve them
                        // only when this receiver can test original LINEAR
                        // intervals on the same presentation clock. STEP
                        // remains the existing exact sampled representation.
                        if(finite!=null&&track.getString("interpolation")=="LINEAR"&&fps==measured.getInt("sourceFps")){
                            val extra=NexusJournalWire.utf8Extent(track.toString(),signal::throwIfCanceled)
                            val requested=Math.addExact(optionalSourceWire,extra)
                            // Optional whole-source curve proof may not
                            // crowd the already admitted mandatory samples.
                            // If live heap is unavailable retain sampled STEP.
                            if(NexusJournalWire.admitLocal(requested,12)){
                                optionalSourceWire=requested
                                selected.put("finiteSourceTrack",p.copy(track)).put("finiteSourceFrames",measured.getInt("sourceFrames"))
                                    .put("finiteSourceFps",measured.getInt("sourceFps"))
                            }
                        }
                        // Native evaluates the optional measured rest-link
                        // declaration against the actual receiver. No
                        // inferred dimensions are substituted in Android.
                        track.optJSONObject("relativeRestTravel")?.let {
                            selected.put("relativeRestTravel",p.copy(it))
                        }
                        rows.put(selected)
                    }
                }
                val origin=roster.keys().asSequence().map{system->
                    clock(roster.getJSONObject(system).getJSONArray("segments").getJSONObject(0).getJSONObject("startClock"))
                }.minOrNull()
                for(system in roster.keys().asSequence().sorted()){
                    val law=roster.getJSONObject(system);val domain=law.getJSONObject("domain")
                    val receiver=bind(domain,rig.getJSONArray("directJointContexts"))
                    val node=receiver.getInt("node");require(joints.add(node to "rotation")){"Selected Motion files provide conflicting authority for a single joint"}
                    rows.put(JSONObject().put("kind","rotation").put("node",node).put("joint",receiver.getJSONObject("joint")).put("domain",domain)
                        .put("source",source).put("system",system).put("frame",law.getString("frame")).put("units",law.getString("units"))
                        .put("samples",sample(native,system,law,checkNotNull(origin),frames,fps,loop,signal)))
                }
                for((operation,drivers) in authored){
                    val values=sampleAuthored(native,operation,drivers,frames,fps,loop,signal)
                    for(system in drivers.keys().asSequence().sorted()){
                        val driver=drivers.getJSONObject(system);val binding=driver.getJSONObject("receiverBinding")
                        val domain=p.copy(binding).put("restQuaternion",binding.getJSONArray("restRotation")).put("quantity","translation-displacement")
                        val receiver=bind(domain,rig.getJSONArray("directJointContexts"));val node=receiver.getInt("node")
                        require(joints.add(node to "translation")){"Selected Motion files provide conflicting translation authority for a joint"}
                        rows.put(JSONObject().put("kind","translation").put("node",node).put("joint",receiver.getJSONObject("joint")).put("domain",domain)
                            .put("source",source).put("system",system).put("operation",operation).put("frame","parent-local-xyz").put("units","m")
                            .put("samples",values.getValue(system)))
                    }
                }
            }
        }
        require(rows.length()>0)
        return JSONObject().put("schema",SCHEMA).put("sourceSha256",sourceSha).put("rigDigest",rig.getString("directRigDigest"))
            .put("frames",frames).put("fps",fps).put("loop",loop).put("pins",pins).put("tracks",rows)
    }
}
