package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.security.DigestInputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.sqrt

/** Explicit owner-imported original aligned stems. Every measured quantity
 * is derived by streaming the exact selected authorized original; the owner
 * declaration supplies roles/intention/clock only. Never fetch a remote
 * provider's music or accept generated recommendations as training evidence.
 * Cloud reads use the existing exact connected Library source, with no
 * persistent local copy. */
internal object NexusSoundEnsembleEvidence {
    const val DECLARATION="soundEnsemble"
    const val OBSERVATION="soundEnsembleObservation"
    const val POLICY="asterion.original-aligned-sound-stem-lesson/1"
    private val p=NexusCorpusProtocol
    data class Pin(val id:String,val revision:String,val sha:String){
        init{require(id.isNotBlank()&&p.sha.matches(revision)&&p.sha.matches(sha))}
        fun wire()=JSONObject().put("assetId",id).put("assetRevision",revision).put("originalSha256",sha)
    }
    fun pin(row:JSONObject)=Pin(row.getString("assetId"),row.getString("assetRevision"),row.getString("originalSha256"))
    private fun exact(q:JSONObject,vararg fields:String)=require(q.keys().asSequence().toSet()==fields.toSet())
    private fun literal(s:String)=s.isNotBlank()&&s.none{it.isISOControl()}
    private fun declared(provenance:JSONObject,target:Pin):JSONObject?{
        val d=provenance.optJSONObject(DECLARATION)?:return null
        exact(d,"policy","brief","sampleRate","frames","sections","priorRoles")
        require(d.getString("policy")==POLICY&&literal(d.getString("brief"))&&literal(provenance.getString("stemRole"))&&
            d.getInt("sampleRate")>0&&d.getLong("frames")>0)
        val rows=d.getJSONArray("sections");require(rows.length()>0)
        var at=0L
        for(i in 0 until rows.length()){
            val s=rows.getJSONObject(i);exact(s,"end","sharedIntention","roleIntention")
            val end=s.getLong("end");require(end>at&&end<=d.getLong("frames")&&literal(s.getString("sharedIntention"))&&literal(s.getString("roleIntention")));at=end
        }
        require(at==d.getLong("frames"))
        val seen=hashSetOf(target.sha);val roles=hashSetOf(provenance.getString("stemRole"))
        val peers=d.getJSONArray("priorRoles")
        require(peers.length()>0)
        for(i in 0 until peers.length()){
            val peer=peers.getJSONObject(i);exact(peer,"assetId","assetRevision","originalSha256","role")
            require(seen.add(pin(peer).sha)&&literal(peer.getString("role"))&&roles.add(peer.getString("role")))
        }
        return d
    }
    /** Source group closure includes the exact stem hashes and common source
     * work. It prevents companion evidence or aliases leaking across the
     * construction, development and sealed partitions. */
    fun groups(row:JSONObject,provenance:JSONObject,existing:JSONArray):JSONArray{
        require(!provenance.has(OBSERVATION)){"Measured ensemble observations cannot be submitted as owner metadata"}
        if(!provenance.has("stemRole")){require(!provenance.has(DECLARATION));return existing}
        require(literal(provenance.getString("stemRole")))
        val target=pin(row);val d=declared(provenance,target)
        val names=(0 until existing.length()).map(existing::getString).toMutableSet()
        require(literal(provenance.getString("sourceWork")))
        names+="sound-stem/"+target.sha
        d?.getJSONArray("priorRoles")?.let{a->for(i in 0 until a.length())names+="sound-stem/"+pin(a.getJSONObject(i)).sha}
        return JSONArray(names.toList())
    }
    private fun authority(pin:Pin,value:JSONObject,role:String,work:String):String{
        val prov=value.getJSONObject("provenance");val rights=value.getJSONObject("memoryRights")
        require(prov.getString("sourceWork")==work&&prov.getString("stemRole")==role&&rights.getBoolean("remember")&&rights.getBoolean("learn")&&
            rights.getString("rightsReceipt").isNotBlank()&& (0 until value.getJSONArray("groups").length()).any{value.getJSONArray("groups").getString(it)=="sound-stem/"+pin.sha})
        return p.digest(pin.wire().put("work",work).put("role",role).put("groups",value.getJSONArray("groups")).put("rights",rights))
    }
    private data class Original(val item:NexusRegistry.Item,val open:()->InputStream,val current:()->Unit)
    private fun resolve(c:Context,pin:Pin):Original{
        val registry=NexusRegistry(c)
        if(pin.id.startsWith("registry-location:")){
            val location=pin.id.removePrefix("registry-location:").toLong()
            val item=checkNotNull(registry.findLocation(location,pin.sha))
            require(NexusRegisteredSource.revision(location,pin.sha,item.length)==pin.revision&&item.sourceKind!="cloud-verified")
            fun current(){val exact=checkNotNull(registry.findLocation(location,pin.sha));require(exact.length==item.length&&exact.sourceKind==item.sourceKind)}
            return Original(item,{registry.original(item).inputStream()},::current)
        }
        // The owner selected an actual registered, exact cloud revision;
        // no same-hash location/account substitution or unstaged local copy.
        val remote=registry.verifiedCloudLocations(pin.sha).singleOrNull{
            val id="terabox:"+p.digest(it.account)+":"+it.fsId
            id==pin.id&&p.digest(id+":"+pin.sha+":"+it.length+":"+it.md5)==pin.revision
        }?:error("The exact authorized original stem revision is unavailable")
        val item=checkNotNull(registry.findSourceIdentity("cloud-verified",remote.account,"terabox:"+remote.account+":"+remote.fsId))
        require(item.sha256==pin.sha&&item.length==remote.length)
        fun current(){val exact=checkNotNull(registry.remote(remote.account,remote.fsId))
            require(exact.sha256==pin.sha&&exact.length==remote.length&&exact.md5==remote.md5&&exact.path==remote.path)}
        return Original(item,{ParcelFileDescriptor.AutoCloseInputStream(NexusCloudRetention.openExactRemote(c,item))},::current)
    }
    private fun little(a:ByteArray,off:Int,n:Int):Long{var v=0L;for(i in 0 until n)v=v or ((a[off+i].toLong() and 255L) shl (8*i));return v}
    private fun read(input:DataInputStream,n:Int)=ByteArray(n).also{input.readFully(it)}
    private fun tag(a:ByteArray,at:Int,text:String)=text.indices.all{a[at+it].toInt()==text[it].code}
    private fun sample(a:ByteArray,at:Int,bits:Int):Double{
        val code=little(a,at,bits/8);val signed=if(code and (1L shl(bits-1))!=0L)code-(1L shl bits)else code
        return signed.toDouble()/(1L shl(bits-1)).toDouble()
    }
    /** Native acquisition consumes the same bounded lexical vocabulary for
     * actual target observations. This label is not an instrument classifier,
     * a music score or any form of artistic acceptance. */
    private fun measured(energy:Double,dynamics:Double):String{
        val level=when{energy<0.05->"very quiet";energy<0.2->"quiet";energy<0.5->"moderate level";else->"high level"}
        val motion=when{dynamics>0.15->"rising dynamics";dynamics< -0.15->"falling dynamics";else->"steady dynamics"}
        return "Sound, $level, $motion"
    }
    internal fun observe(c:Context,pin:Pin,rate:Int,ends:LongArray,cancelled:()->Boolean):JSONArray{
        val original=resolve(c,pin);require(original.item.mime.startsWith("audio/"))
        original.current()
        val full=MessageDigest.getInstance("SHA-256");val output=JSONArray()
        fun check(){if(cancelled())throw java.io.InterruptedIOException("Original aligned stem observation cancelled")}
        var total=0L
        DataInputStream(DigestInputStream(original.open().buffered(128*1024),full)).use{input->
            val head=read(input,12);total+=12
            require(tag(head,0,"RIFF")&&tag(head,8,"WAVE")&&Math.addExact(little(head,4,4),8L)==original.item.length)
            var channels=0;var bits=0;var stride=0;var format=false;var data=false
            while(total<original.item.length){
                check();val header=read(input,8);total+=8
                val size=little(header,4,4);require(size<=original.item.length-total)
                if(tag(header,0,"fmt ")){
                    require(!format&&size>=16L)
                    val fmt=read(input,16);require(little(fmt,0,2)==1L)
                    channels=little(fmt,2,2).toInt();bits=little(fmt,14,2).toInt()
                    require(channels in 1..2&&bits in setOf(16,24,32)&&little(fmt,4,4)==rate.toLong())
                    stride=channels*bits/8;require(little(fmt,12,2)==stride.toLong()&&little(fmt,8,4)==Math.multiplyExact(rate.toLong(),stride.toLong()))
                    var remaining=size-16L;while(remaining>0){check();val n=minOf(remaining,65536L).toInt();read(input,n);remaining-=n}
                    format=true
                }else if(tag(header,0,"data")){
                    require(format&&!data&&size==Math.multiplyExact(ends.last(),stride.toLong()))
                    val step=maxOf(1,rate/50);val buf=ByteArray(Math.multiplyExact(step,stride))
                    var start=0L
                    for(end in ends){
                        require(end>start);var at=start;val mid=start+(end-start)/2
                        var energy=0.0;var early=0.0;var late=0.0;var earlyN=0L;var lateN=0L
                        val pcm=MessageDigest.getInstance("SHA-256")
                        // Canonical sample code at common normalized 32-bit
                        // precision separately catches exact duplicate stems
                        // even when different PCM containers/bit depths.
                        val normalized=MessageDigest.getInstance("SHA-256");val downmix=MessageDigest.getInstance("SHA-256")
                        val normal=ByteArray(Math.multiplyExact(step,4*channels));val mono=ByteArray(Math.multiplyExact(step,4))
                        while(at<end){
                            check();val count=minOf(step.toLong(),end-at).toInt();input.readFully(buf,0,count*stride);pcm.update(buf,0,count*stride)
                            for(i in 0 until count){
                                var power=0.0;var mixed=0.0
                                for(ch in 0 until channels){
                                    val x=sample(buf,i*stride+ch*bits/8,bits);power+=x*x;mixed+=x
                                    val v=(x*2147483648.0).toLong().toInt();val pos=4*(i*channels+ch)
                                    for(k in 0 until 4)normal[pos+k]=(v ushr (8*k)).toByte()
                                }
                                val m=(mixed/channels*2147483648.0).toLong().toInt()
                                for(k in 0 until 4)mono[i*4+k]=(m ushr (8*k)).toByte()
                                power/=channels;energy+=power
                                if(at+i<mid){early+=power;earlyN++}else{late+=power;lateN++}
                            }
                            normalized.update(normal,0,count*4*channels);downmix.update(mono,0,count*4);at+=count
                        }
                        val rms=sqrt(energy/(end-start));val a=if(earlyN>0)sqrt(early/earlyN)else 0.0;val z=if(lateN>0)sqrt(late/lateN)else 0.0
                        val relative=if(a+z>1e-10)(z-a)/(z+a)else 0.0
                        output.put(JSONObject().put("start",start).put("end",end).put("rms",rms).put("relativeDynamics",relative)
                            .put("goal",measured(rms,relative)).put("pcm",p.hex(pcm.digest())).put("normalizedPcm",p.hex(normalized.digest()))
                            .put("downmixedPcm",p.hex(downmix.digest())))
                        start=end
                    }
                    data=true
                }else{
                    var remaining=size;while(remaining>0){check();val n=minOf(remaining,65536L).toInt();read(input,n);remaining-=n}
                }
                total+=size
                if(size%2!=0L){input.readByte();total++}
            }
            require(data&&total==original.item.length&&input.read()==-1&&p.hex(full.digest())==pin.sha)
        }
        original.current();return output
    }
    fun acquire(c:Context,target:Pin,value:JSONObject,read:(Pin)->JSONObject?,cancelled:()->Boolean):JSONObject?{
        val provenance=value.optJSONObject("provenance")?:return null
        val d=declared(provenance,target)?:return null
        val role=provenance.getString("stemRole");val work=provenance.getString("sourceWork")
        val targetAuthority=authority(target,value,role,work)
        val rows=d.getJSONArray("sections");val rate=d.getInt("sampleRate");val ends=LongArray(rows.length()){i->rows.getJSONObject(i).getLong("end")}
        val targetObserved=observe(c,target,rate,ends,cancelled)
        val peers=d.getJSONArray("priorRoles")
        val admitted=JSONArray();val companion=ArrayList<JSONArray>()
        for(i in 0 until peers.length()){
            val peer=peers.getJSONObject(i);val pin=pin(peer);val label=peer.getString("role")
            val independent=checkNotNull(read(pin)){"Every aligned stem needs its own current owner learning grant"}
            val proof=authority(pin,independent,label,work)
            val observed=observe(c,pin,rate,ends,cancelled)
            // Reject re-encodings and exact channel-mirror aliases across
            // every pair, not just target-to-companion. Distinct content is
            // necessary but does not independently prove musical role labels.
            for(other in listOf(targetObserved)+companion){
                val differs=(0 until ends.size).any{j->
                    val a=other.getJSONObject(j);val b=observed.getJSONObject(j)
                    a.getString("normalizedPcm")!=b.getString("normalizedPcm")&&
                        a.getString("downmixedPcm")!=b.getString("downmixedPcm")
                }
                require(differs){"Aligned roles cannot reuse another role's exact normalized recording"}
            }
            require((0 until ends.size).any{j->targetObserved.getJSONObject(j).getDouble("rms")>0.0&&observed.getJSONObject(j).getDouble("rms")>0.0}){"Aligned roles must be independently present"}
            admitted.put(pin.wire().put("role",label).put("authority",proof));companion+=observed
        }
        val pin=p.digest(JSONObject().put("declaration",d).put("target",target.wire()).put("authority",targetAuthority).put("priorRoles",admitted))
        val sections=JSONArray();var first=0L
        for(i in ends.indices){
            val row=rows.getJSONObject(i);val peerRows=JSONArray(companion.mapIndexed{j,obs->
                val measured=obs.getJSONObject(i)
                JSONObject().put("role",admitted.getJSONObject(j).getString("role")).put("source",admitted.getJSONObject(j).getString("originalSha256"))
                    .put("goal",measured.getString("goal")).put("rms",measured.getDouble("rms")).put("relativeDynamics",measured.getDouble("relativeDynamics")).put("pcm",measured.getString("pcm"))
            })
            val context=JSONObject().put("policy",NexusOriginalInstrumentalForm.POLICY).put("authoredForm",pin).put("section",i).put("sectionStart",first)
                .put("sectionEnd",ends[i]).put("totalFrames",ends.last()).put("sampleRate",rate).put("role",role)
                .put("sharedIntention",row.getString("sharedIntention")).put("roleIntention",row.getString("roleIntention")).put("priorRoles",peerRows)
            sections.put(JSONObject().put("context",context).put("target",targetObserved.getJSONObject(i)))
            first=ends[i]
        }
        return JSONObject().put("policy",POLICY).put("target",target.wire().put("authority",targetAuthority)).put("sourceWork",work)
            .put("brief",d.getString("brief")).put("priorRoles",admitted).put("sections",sections).put("sameObservedClock",true)
            .put("targetIncludedInContext",false).put("independentQualityAccepted",false)
    }
    /** Revalidate every companion grant whenever the paired target metadata
     * is exposed or reopened. A revoked companion cannot silently continue
     * contributing observations to a later training or sealed trial. */
    fun check(value:JSONObject,read:(Pin)->JSONObject?){
        val obs=value.optJSONObject("provenance")?.optJSONObject(OBSERVATION)?:return
        val work=obs.getString("sourceWork");val role=value.getJSONObject("provenance").getString("stemRole")
        val target=obs.getJSONObject("target")
        require(authority(pin(target),value,role,work)==target.getString("authority"))
        val peers=obs.getJSONArray("priorRoles")
        for(i in 0 until peers.length()){
            val peer=peers.getJSONObject(i);val exact=pin(peer)
            require(authority(exact,checkNotNull(read(exact)),peer.getString("role"),work)==peer.getString("authority")){"Aligned stem source rights changed"}
        }
    }
}
