package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/** Local independent geometry study population. Ordinary generated GLBs
 * remain user results; laboratory-only analytic examples have their own
 * provenance and are never uploaded. No remote collection is needed. */
internal object NexusGeometryLabDataset {
    private val p=NexusCorpusProtocol
    const val KIND="nexus-geometry-laboratory"
    const val POPULATION_VERSION=4
    internal fun populationVersion(approval:JSONObject)=if(approval.optString(NexusNeutralGeometryDataset.APPROVAL)==NexusNeutralGeometryDataset.SHA)POPULATION_VERSION else 3
    internal fun structurallySound(proof:JSONObject):Boolean=NexusNeutralGeometryDataset.structurallySound(proof)
    private fun observe(c:Context,item:NexusRegistry.Item,s:CancellationSignal):JSONObject{
        val registry=NexusRegistry(c);val file=registry.original(item)
        require(registry.verifyOriginal(item))
        val root=java.io.File(c.noBackupFilesDir.canonicalFile,"nexus-geometry-lab-observations").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
        val address=p.digest("geometry-observation/2/"+item.sha256+"/"+item.length)
        val cache=android.util.AtomicFile(java.io.File(root,address+".signed"))
        NexusPhoneReview.load(cache)?.let{row->
            require(row.getString("sourceSha256")==item.sha256&&row.getLong("sourceBytes")==item.length&&row.getString("observer")=="nexus.geometry-trial-observation/2")
            return row.getJSONObject("observation")
        }
        NexusGeometryRetained.checkGlb(file,item.length,s::throwIfCanceled)
        val observation=RandomAccessFile(file,"r").use{r->NexusGeometryTrialObservation.inspect(r.channel.map(FileChannel.MapMode.READ_ONLY,0,r.length()),
            s::throwIfCanceled,item.length,minOf(item.length,NexusJournalWire.residentLimit(8).toLong()))}
        NexusPhoneReview.save(cache,JSONObject().put("sourceSha256",item.sha256).put("sourceBytes",item.length).put("observer","nexus.geometry-trial-observation/2").put("observation",observation))
        return observation
    }
    /** New public-source lab populations can materialize only their exact
     * selected locations, not the broad personal registry. Historical v3
     * preparation remains bound to its retained old inventory key. */
    internal fun matchesExact(c:Context,population:JSONObject):Boolean{
        if(population.optString("schema")!="nexus.geometry-lab-population/1"||population.optInt("curriculumVersion")!=POPULATION_VERSION||
            !p.sha.matches(population.optString("approval")))return false
        val rows=population.getJSONArray("items");val sources=NexusNeutralGeometryDataset.sources(c).associateBy{it.sha}
        val seen=hashSetOf<String>();val locations=hashSetOf<Long>();val public=hashSetOf<String>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val sha=row.getString("sha256");val location=row.getLong("location")
            if(!p.sha.matches(sha)||!seen.add(sha)||location<=0||!locations.add(location)||row.getLong("bytes")<=0||
                row.getString("mime")!=NexusGeometryRetained.MIME||!p.sha.matches(row.getString("test"))||row.getString("work").isBlank())return false
            when(row.getString("source")){
                "authored-independent-exercise"->if(row.getString("sourceKind")!=KIND)return false
                "verified-own-output"->if(row.getString("sourceKind")!="nexus-geometry")return false
                "independent-public-geometry-original"->{
                    val source=sources[sha]?:return false
                    if(row.getString("sourceKind")!=NexusNeutralGeometryDataset.KIND||row.getLong("bytes")!=source.bytes||
                        row.getString("work")!=source.workGroup()||row.getString("family")!=source.familyGroup()||
                        !p.same(row.getJSONObject("descriptor"),source.wire())||row.optBoolean("personalPreferenceObserved",true)||!public.add(sha))return false
                }
                else->return false
            }
        }
        return public==sources.keys
    }
    fun prepare(c:Context,approval:JSONObject,signal:CancellationSignal):JSONObject{
        require(approval.getString("profile")=="E03"&&approval.getString("source")=="local-self-laboratory")
        val rights=p.digest(approval);val registry=NexusRegistry(c);val items=linkedMapOf<String,JSONObject>()
        fun remember(item:NexusRegistry.Item,work:String,proof:JSONObject,origin:String,preference:Double){
            require(structurallySound(proof));signal.throwIfCanceled()
            val test=p.digest(proof)
            NexusCorpusEvidence.retainLaboratoryGeometry(c,item,work,test,rights,origin,signal)
            items[item.sha256]=JSONObject().put("sha256",item.sha256).put("work",work).put("test",test)
                .put("location",item.locationId).put("source",origin).put("preference",preference)
                .put("bytes",item.length).put("mime",item.mime).put("sourceKind",item.sourceKind)
        }
        // Existing E03 outputs may be useful without treating their own
        // artistic or factual claims as labels. Only independently reopened
        // valid meshes enter a positive structural training population.
        NexusIntegratedResults.visitReceipts(c){dir->
            signal.throwIfCanceled()
            val receiptFile=java.io.File(dir,"receipt.json")
            if(!receiptFile.isFile)return@visitReceipts
            try{
                val raw=receiptFile.readBytes();val receipt=JSONObject(raw.toString(Charsets.UTF_8))
                if(receipt.optString("profile")!="E03")return@visitReceipts
                val checked=NexusIntegratedResults.evolutionReceipt(c,dir.name,p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw)),signal)
                val saved=NexusIntegratedResults.receiptRows(dir).singleOrNull{it.mime==NexusGeometryRetained.MIME}?:return@visitReceipts
                val studio=checked.optJSONObject("nativeResult")?.optJSONObject("geometryStudio")?:return@visitReceipts
                val source=java.io.File(dir,saved.file);NexusIntegratedResults.verify(source,saved,signal)
                val key="geometry/1/"+saved.locator+"/"+saved.sha
                val item=registry.findSourceIdentity("nexus-geometry","device",key)?:return@visitReceipts
                if(item.sha256!=saved.sha||item.length!=saved.bytes)return@visitReceipts
                // Different seeds from the same selected knowledge belong
                // to one work family; never put siblings on both sides.
                val refs=NexusKnowledgeObservationQueue.references(checked).map{it.namespace}.distinct().sorted()
                val work="generated-geometry:"+p.digest(JSONArray(refs).toString()+":"+studio.optString("project"))
                val proof=observe(c,item,signal)
                if(structurallySound(proof))remember(item,work,proof,"verified-own-output",NexusKnowledgeRatings.preference(NexusKnowledgeRatings.feedback(c,checked,saved)))
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled()} // Not a positive teaching example.
        }
        // The cold-start source does not require existing artwork, models,
        // voice packages or E09. These local known-shape exercises remain
        // separate from ordinary user outputs and are not presented as art.
        for(family in NexusGeometryLabModels.families)for(rigged in listOf(true,false)){
            signal.throwIfCanceled()
            val fixtureRoot=java.io.File(c.noBackupFilesDir.canonicalFile,"nexus-geometry-lab-known-exercises").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
            val fixtureAddress=p.digest("geometry-lab-authored-exercise/1/"+family+"/"+rigged)
            val fixtureCache=android.util.AtomicFile(java.io.File(fixtureRoot,fixtureAddress+".signed"))
            val prior=NexusPhoneReview.load(fixtureCache)
            val known=prior?.let{row->
                require(row.getString("family")==family&&row.getBoolean("rigged")==rigged)
                registry.findSourceIdentity(KIND,"device",row.getString("sourceKey"))?.also{
                    require(it.sha256==row.getString("sha256")&&it.length==row.getLong("bytes"))
                }?.let{it to row}
            }
            val (item,expected)=known?:run{
                val authored=if(rigged)NexusGeometryLabModels.build(family,check=signal::throwIfCanceled)
                    else NexusGeometryLabModels.buildStatic(family,check=signal::throwIfCanceled)
                val sha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(authored.bytes))
                val key=(if(rigged)"parametric-geometry/1/" else "parametric-geometry-static/1/")+family+"/"+sha
                val title=if(rigged)"Training geometry · $family.glb" else "Training geometry · $family static.glb"
                val item=registry.findSourceIdentity(KIND,"device",key)?:authored.bytes.inputStream().use{
                    registry.ingest(it,title,NexusGeometryRetained.MIME,KIND,"device",key,authored.bytes.size.toLong(),sha)
                }
                require(item.sha256==sha&&item.length==authored.bytes.size.toLong())
                val row=JSONObject().put("family",family).put("rigged",rigged).put("sourceKey",key).put("sha256",sha).put("bytes",item.length)
                    .put("expectedVertices",authored.expectedVertices).put("expectedTriangles",authored.expectedTriangles)
                NexusPhoneReview.save(fixtureCache,row);item to row
            }
            val proof=observe(c,item,signal)
            require(proof.getLong("vertices")==expected.getLong("expectedVertices")&&proof.getLong("triangles")==expected.getLong("expectedTriangles")&&
                proof.getInt("uvPrimitives")>0&&proof.getInt("riggedPrimitives")== (if(rigged)1 else 0))
            require(proof.getInt("embeddedImages")>0)
            // Paired views of one authored shape stay in the same whole-work
            // partition. They are separate originals, never cross-label a
            // rigged primitive as static or leak siblings into evaluation.
            remember(item,"analytic-geometry-family:"+family,proof,"authored-independent-exercise",50.0)
        }
        // Complete independent multi-part weighted pages, with different
        // actual branch palettes and shared bind chart. Family grouping is
        // identical to the existing static/rigged siblings, preventing leakage.
        for(family in NexusGeometryLabModels.families){
            signal.throwIfCanceled()
            val fixtureRoot=java.io.File(c.noBackupFilesDir.canonicalFile,"nexus-geometry-lab-known-exercises").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
            val address=p.digest("geometry-lab-articulated-exercise/1/"+family)
            val cache=android.util.AtomicFile(java.io.File(fixtureRoot,address+".signed"))
            val known=NexusPhoneReview.load(cache)?.let{row->
                require(row.getString("family")==family&&row.getString("variant")=="shared-bind-articulated/1")
                registry.findSourceIdentity(KIND,"device",row.getString("sourceKey"))?.also{
                    require(it.sha256==row.getString("sha256")&&it.length==row.getLong("bytes"))
                }?.let{it to row}
            }
            val(item,expected)=known?:run{
                val authored=NexusArticulatedLabModels.build(family,signal::throwIfCanceled)
                val sha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(authored.bytes))
                val key="parametric-articulated-geometry/1/"+family+"/"+sha
                val item=registry.findSourceIdentity(KIND,"device",key)?:authored.bytes.inputStream().use{
                    registry.ingest(it,"Training geometry · $family articulated.glb",NexusGeometryRetained.MIME,KIND,"device",key,authored.bytes.size.toLong(),sha)
                }
                require(item.sha256==sha&&item.length==authored.bytes.size.toLong())
                val row=JSONObject().put("family",family).put("variant","shared-bind-articulated/1").put("sourceKey",key).put("sha256",sha).put("bytes",item.length)
                    .put("expectedVertices",authored.expectedVertices).put("expectedTriangles",authored.expectedTriangles)
                NexusPhoneReview.save(cache,row);item to row
            }
            val proof=observe(c,item,signal)
            require(proof.getLong("vertices")==expected.getLong("expectedVertices")&&proof.getLong("triangles")==expected.getLong("expectedTriangles")&&
                proof.getInt("trianglePrimitives")==2&&proof.getInt("riggedPrimitives")==2&&proof.getInt("uvPrimitives")==2&&proof.getInt("materials")==2)
            remember(item,"analytic-geometry-family:"+family,proof,"authored-independent-exercise",50.0)
        }
        // Old signed local courses retain their previous source scope; only
        // an explicitly corpus-bound current course admits public originals.
        if(populationVersion(approval)==POPULATION_VERSION)for(row in NexusNeutralGeometryDataset.prepare(c,approval,signal){item->observe(c,item,signal)}){
            // Exact bytes already retained as a generated result must not
            // create a second teaching count. Keep the public source's
            // independent authorship and leave the other registry intact.
            items[row.getString("sha256")]=row
        }
        return JSONObject().put("schema","nexus.geometry-lab-population/1").put("curriculumVersion",populationVersion(approval)).put("approval",rights)
            .put("items",JSONArray(items.values.sortedWith(compareByDescending<JSONObject>{it.getDouble("preference")}.thenBy{it.getString("sha256")})))
    }
}
