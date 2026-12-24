package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapFactory
import android.os.CancellationSignal
import android.os.SystemClock
import org.asterion.runtime.NexusAcquisition
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NexusCorpusStore
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/** Cold-start personal preference acquisition from the owner's actual rated
 * Library images. This reads only the verified construction partition, under
 * its explicit existing source learning/retention rights. No held-out truth,
 * guessed rating, external model, image duplication or content classification. */
internal object NexusArtworkLibraryPreferenceCollector {
    private val p=NexusCorpusProtocol
    private fun construction(c:Context,account:String):JSONObject?{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val scope=NexusLibraryNativeTraining.exactSource(account,NexusCorpusConsent.scopes(c,owner))?:return null
        val current=NexusLibraryInventory.preparedObservation(c,scope.id)?:return null
        return NexusNativePreparation.records(c).firstOrNull{row->
            row.optString("artworkPartitionRole")=="construction"&&row.optString("state")=="prepared"&&
                row.optString("collection")==scope.id&&row.optString("inventoryKey")==current.key&&
                row.optString("reviewedInventoryId")==current.id
        }?.also{NexusNativePreparation.requireLiveConnection(c,it,true,current.id,current.capture)}
    }
    fun advance(c:Context,account:String,signal:CancellationSignal){
        if(!NexusArtworkLearning.enabled(c))return
        val prepared=construction(c,account)?:return
        val pin=try{NexusOrdinaryVisualEdition.open(c,"E01",signal)}
        catch(e:NexusOrdinaryVisualEdition.Unavailable){return}
        val grid=NexusCanvasCapacity.inspect(c,pin,signal,artwork=true,artworkTarget=1536 to 2048)
        val head=checkNotNull(grid.artworkHead)
        val frontier=prepared.getJSONObject("frontier")
        val inventory=frontier.getJSONObject("inventory").getString("inventoryId")
        val snapshot=frontier.getString("snapshotId")
        val prefs=c.getSharedPreferences("e01-library-preference-collection",Context.MODE_PRIVATE)
        val binding=p.digest(JSONObject().put("revision",pin.revision).put("head",head).put("snapshot",snapshot)
            .put("selection",frontier.getJSONObject("admission").getString("digest")))
        var cursor=if(prefs.getString("binding",null)==binding)prefs.getLong("ordinal",0)else 0L
        val deadline=SystemClock.elapsedRealtime()+90_000L
        var processed=0;var changed=false;var scanCompleted=false
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->
            NexusCorpusStore(c,File(c.filesDir,"asterion-native-acquisition.sqlite"),2L*1024*1024*1024).use{store->
                val admission=store.requireObservedAdmission(client,inventory,snapshot)
                require(admission.getString("digest")==frontier.getJSONObject("admission").getString("digest")&&
                    admission.getJSONObject("artworkPartition").getString("role")=="construction")
                val count=admission.getLong("count")
                if(cursor !in 0 until count)cursor=0
                while(cursor<count&&processed<2&&SystemClock.elapsedRealtime()<deadline){
                    signal.throwIfCanceled()
                    if(!NexusArtworkLearning.enabled(c))break
                    val rows=store.selectedAssets(inventory,snapshot,cursor,minOf(64L,count-cursor).toInt())
                    require(rows.length()>0)
                    for(i in 0 until rows.length()){
                        signal.throwIfCanceled()
                        if(!NexusArtworkLearning.enabled(c)||processed>=2||SystemClock.elapsedRealtime()>=deadline)break
                        val asset=rows.getJSONObject(i)
                        val ordinal=cursor
                        val mime=asset.getString("mime")
                        if(mime in setOf("image/png","image/jpeg","image/webp")&&NexusArtworkPreference.libraryRating(c,asset)>=0&&
                            !NexusArtworkPreference.libraryObserved(c,asset,pin.revision,head)){
                            // Reopen the current owner assertion before accessing
                            // the original. The provider also binds its exact
                            // verified revision, metadata and source bytes.
                            NexusNativePreparation.requireLiveConnection(c,prepared,true)
                            NexusCorpusEvidence.checkPinned(c,asset)
                            val result=observe(c,client,store,inventory,snapshot,ordinal,asset,pin,grid,signal)
                            if(result!=null){
                                NexusCorpusEvidence.checkPinned(c,asset);NexusNativePreparation.requireLiveConnection(c,prepared,true)
                                if(!NexusArtworkLearning.enabled(c))return
                                NexusArtworkPreference.retainLibraryObservation(c,asset,result)
                                changed=true;processed++
                            }
                        }
                        cursor++;prefs.edit().putString("binding",binding).putLong("ordinal",cursor).apply()
                    }
                }
                if(cursor>=count){scanCompleted=true;prefs.edit().putString("binding",binding).putLong("ordinal",0).commit()}
            }
        }
        // A completed scan also observes changed/removed existing owner
        // ratings. No source pixels are needed for re-fitting retained vectors.
        if(changed||scanCompleted)NexusArtworkPreference.rebuildLibraryPreferences(c)
        NexusArtworkPreference.collectionStatus(c,when{
            scanCompleted->"Checked current rated Library construction originals"
            processed>0->"Learned $processed actual rated Library artwork representations"
            else->"Reviewing rated Library originals · $cursor checked"
        })
    }
    private fun observe(c:Context,client:NexusCorpusClient,store:NexusCorpusStore,inventory:String,snapshot:String,ordinal:Long,
                        asset:JSONObject,pin:NexusPrivateReviewSource.Binding,grid:NexusCanvasCapacity.Grid,signal:CancellationSignal):JSONObject?{
        val encodedBytes=asset.getLong("originalBytes")
        if(encodedBytes<=0||encodedBytes>NexusPhoneBudget.spendable(c.cacheDir)/2)return null
        val directory=kotlin.io.path.createTempDirectory(c.cacheDir.toPath(),"e01-rated-original-").toFile()
        val file=File(directory,"source.image");val raw=File(directory,"source.rgba")
        try{
            val digest=MessageDigest.getInstance("SHA-256")
            NexusAcquisition.openArtworkPreferenceOriginal(client,store,inventory,snapshot,ordinal,signal).use{original->
                original.checkLive()
                require(original.receipt.getString("originalSha256")==asset.getString("originalSha256")&&original.receipt.getLong("originalBytes")==encodedBytes)
                FileInputStream("/proc/self/fd/"+original.descriptor()).use{input->
                    file.outputStream().use{output->
                        val buffer=ByteArray(65536);var count=0L
                        while(true){
                            signal.throwIfCanceled();if(!NexusArtworkLearning.enabled(c))throw android.os.OperationCanceledException()
                            val n=input.read(buffer);if(n<0)break;if(n==0)continue
                            count=Math.addExact(count,n.toLong());require(count<=encodedBytes)
                            digest.update(buffer,0,n);output.write(buffer,0,n)
                            if(count%(1 shl 20)<n)original.checkLive()
                        }
                        require(count==encodedBytes);output.fd.sync()
                    }
                }
                original.checkLive()
            }
            require(file.length()==encodedBytes&&p.hex(digest.digest())==asset.getString("originalSha256"))
            val dimensions=BitmapFactory.Options().apply{inJustDecodeBounds=true;inScaled=false}
            BitmapFactory.decodeFile(file.path,dimensions)
            val (w,h)=(dimensions.outWidth to dimensions.outHeight)
            if(w<16||h<16||w.toLong()*h>Int.MAX_VALUE/4)return null
            val bytes=NexusCanvasCapacity.pixels(w,h)*4
            if(bytes>NexusPhoneBudget.spendable(directory))return null
            try{NexusProgressiveCanvas.decodeArtworkOriginal(file,raw,w,h,signal)}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(e:OutOfMemoryError){return null}
            catch(e:Exception){signal.throwIfCanceled();return null}
            val hash=MessageDigest.getInstance("SHA-256")
            raw.inputStream().buffered().use{input->val block=ByteArray(65536);while(true){
                signal.throwIfCanceled();val n=input.read(block);if(n<0)break;hash.update(block,0,n)
            }}
            val rawSha=p.hex(hash.digest())
            val projection=NexusArtworkFeatureProjection.project(raw,w,h,grid.w,grid.h,signal)
            val query=JSONObject().put("method","nativeCanvas").put("mode","artworkPreferenceObservation").put("expected",pin.revision)
                .put("artworkStudio",true).put("artworkHead",grid.artworkHead).put("maximumWireBytes",4L*1024*1024)
                .put("width",grid.w).put("height",grid.h).put("rgba",NexusArtworkFeatureProjection.wire(projection))
            val wire=query.toString();if(wire.toByteArray(Charsets.UTF_8).size>4*1024*1024)return null
            val result=NexusVisualKnowledge.read(c,pin,signal){native->JSONObject(native.request(wire))}
            return NexusArtworkFeatureProjection.verify(result,projection,pin.revision,checkNotNull(grid.artworkHead),grid.w,grid.h,rawSha)
                .put("sourceOriginalSha256",asset.getString("originalSha256")).put("sourceOriginalResolution",org.json.JSONArray(listOf(w,h)))
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(e:Exception){
            signal.throwIfCanceled()
            val message=e.message.orEmpty()
            if(message.contains("E_RESOURCE")||message.contains("E_BUDGET")||message.contains("E_UNAVAILABLE")||message.contains("E_PENDING"))return null
            throw e
        }finally{
            raw.delete();file.delete();directory.delete()
        }
    }
}
