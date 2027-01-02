package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** Weak, source-disjoint pixel evidence is usable as a whole-image
 * observation, not a certified regional attribute, canonical tag, identity,
 * content-classification decision, or preference answer. */
internal object CoreE08InferredImageObservations {
    private val sha = Regex("[a-f0-9]{64}")
    // These are actual native ordinary representation families. They are
    // still independently qualified weak PU associations, never canonical
    // semantic labels or whole-subject masks. Keep this explicit roster
    // aligned with native AssociationScope::confidence_kind.
    private val recoveredFamilies=setOf("orthogonal-aperture-interactions/1","leave-one-aperture-out-contrast/1")
    private fun confidenceBound(q:JSONObject,confidence:Double):Boolean{
        val bounds=mutableListOf(q.optDouble("heldAdjustedConservativeLift",Double.NaN),
            q.optJSONObject("study")?.optDouble("conservativeLift90",Double.NaN)?:Double.NaN)
        // Native serving confidence is also bounded by its admitted union,
        // not merely the individually successful component. Legacy modes
        // without these flags retain their exact prior interpretation.
        if(q.opt("jointFixedModeRequalification")==true){
            bounds+=q.optDouble("jointUnionAdjustedConservativeLift",Double.NaN)
            bounds+=q.optJSONObject("jointUnionStudy")?.optDouble("conservativeLift90",Double.NaN)?:Double.NaN
        }else if(q.opt("initialJointBankQualified")==true){
            bounds+=q.optDouble("initialUnionAdjustedConservativeLift",Double.NaN)
            bounds+=q.optJSONObject("initialUnionStudy")?.optDouble("conservativeLift90",Double.NaN)?:Double.NaN
        }
        return bounds.all{it.isFinite()&&it>0.0&&confidence<=it+1e-12}
    }
    data class Observation(val term:String,val name:String,val model:String,val bank:String,val basis:String,
                           val confidence:Double,val margin:Double,val evidence:String,val taxonomy:String,
                           val subjectIndex:Int?=null,val group:String?=null)
    fun parse(body:JSONObject,source:String,subjectReceipt:JSONObject?=null):List<Observation> {
        val scope=if(subjectReceipt==null)"image" else "subject"
        val bank=body.optString("bankScope").takeIf{it.isNotBlank()}?:return emptyList()
        val basis=body.optString("basis").takeIf(sha::matches)?:return emptyList()
        if(body.optString("schema")!="nexus.e08-ordinary-semantic-candidates/1"||body.optString("source")!=source||
            !sha.matches(source)||body.opt("canonicalWrite")!=false||body.opt("semanticLabelEstablished")!=false)return emptyList()
        val hits=body.optJSONArray("observations")?:return emptyList()
        return (0 until hits.length()).mapNotNull{index->
            val row=hits.optJSONObject(index)?:return@mapNotNull null
            val term=row.optString("concept");val family=Regex("^[A-Z]{2}").find(term)?.value?:return@mapNotNull null
            val model=row.optString("id")
            val name=row.optString("name")
            val pin=row.optJSONObject("taxonomyPin")?:return@mapNotNull null
            val q=row.optJSONObject("qualification")?:return@mapNotNull null
            val confidence=row.optDouble("confidence",Double.NaN);val margin=row.optDouble("margin",Double.NaN)
            val bounds=row.optJSONArray("sourceBounds")?:return@mapNotNull null
            val observationScope=row.optString("scope")
            val full=observationScope=="image-candidate"
            if(observationScope!="local-candidate"&&!full)return@mapNotNull null
            val familyKind=row.optString("featureFamily")
            val confidenceKind=when {
                full&&familyKind.isEmpty()->"conservative-recorded-positive-vs-unlabeled-whole-image-association"
                !full&&familyKind.isEmpty()->"conservative-recorded-positive-vs-unlabeled-local-association"
                !full&&familyKind=="adjacent-two-hop-apertures/1"->"conservative-recorded-positive-vs-unlabeled-contextual-local-association"
                !full&&familyKind=="orthogonal-aperture-interactions/1"->"conservative-recorded-positive-vs-unlabeled-interaction-local-association"
                !full&&familyKind=="leave-one-aperture-out-contrast/1"->"conservative-recorded-positive-vs-unlabeled-relative-local-association"
                else->return@mapNotNull null
            }
            // Context support is a different serving representation, not
            // another confidence scale. Require its exact independently
            // admitted family; legacy raw rows retain their prior authority.
            if(familyKind.isNotEmpty()&&q.optString("confidenceKind")!=confidenceKind)return@mapNotNull null
            if(full){
                val extent=body.optJSONArray("sourceExtent")?:return@mapNotNull null
                if(scope!="image"||row.optInt("region",0)!=-1||extent.length()!=2||bounds.length()!=4||
                    bounds.optLong(0,-1)!=0L||bounds.optLong(1,-1)!=0L||bounds.optLong(2,-1)!=extent.optLong(1,-2)||
                    bounds.optLong(3,-1)!=extent.optLong(0,-2))return@mapNotNull null
            }
            if(family in setOf("CH","SE","RT")||name.isBlank()||!sha.matches(model)||row.optString("taxonomyScope")!=scope||
                row.opt("canonicalWrite")!=false||
                row.opt("semanticLabelEstablished")!=false||pin.optString("schema")!="nexus.signed-k07-$scope-term/1"||
                pin.optString("scope")!=scope||pin.optString("term")!=term||pin.optString("family")!=family||pin.optString("name")!=name||
                pin.opt("canonicalWrite")!=false||!sha.matches(pin.optString("sha256"))||!sha.matches(pin.optString("entryDigest"))||
                q.opt("admitted")!=true||q.opt("heldUsedByFit")!=false||q.opt("heldSourceGroupsIndependent")!=true||
                q.opt("semanticAccuracyEstablished")!=false||q.opt("localizedRegionGroundTruth")!=false||q.opt("absenceIsUnknown")!=true||
                q.optJSONArray("studyConfounders")?.length()!=0||q.optJSONArray("heldConfounders")?.length()!=0||
                row.optString("confidenceKind")!=confidenceKind||
                !confidence.isFinite()||confidence<=0.0||confidence>1.0||!margin.isFinite()||margin<=0.0||
                !confidenceBound(q,confidence)||
                bounds.length()!=4||(0..3).any{!bounds.optDouble(it,Double.NaN).isFinite()||bounds.optDouble(it)<0.0}||
                bounds.optDouble(2)<=0.0||bounds.optDouble(3)<=0.0)return@mapNotNull null
            val subject=if(subjectReceipt!=null)subject(row,subjectReceipt,body,source)?:return@mapNotNull null else null
            Observation(term,name,model,bank,basis,confidence,margin,row.toString(),pin.getString("sha256"),subject?.first,subject?.second)
        }.groupBy{Triple(it.term,it.model,it.subjectIndex)}.mapNotNull{(_,rows)->rows.maxWithOrNull(compareBy<Observation>{it.confidence}.thenBy{it.margin})}
    }
    private fun subject(row:JSONObject,receipt:JSONObject,body:JSONObject,source:String):Pair<Int,String>?{
        val a=row.optJSONObject("subjectAssociation")?:return null
        val index=a.optInt("subjectIndex",-1);val group=a.optString("group")
        val slot=receipt.optJSONArray("nativeSubjectSlots")?.optJSONObject(index)?:return null
        val actual=receipt.optJSONArray("subjects")?.optJSONObject(index)?:return null
        val checkpoint=receipt.optJSONObject("checkpoint")?:return null
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(NexusCorpusFusion.canonical(checkpoint).toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(java.util.Locale.ROOT,it.toInt()and 255)}
        val bounds=row.optJSONArray("sourceBounds")?:return null
        val extent=body.optJSONArray("sourceExtent")?:return null
        if(extent.length()!=2||bounds.length()!=4)return null
        val valid=runCatching{bounds.getLong(0)>=0&&bounds.getLong(1)>=0&&bounds.getLong(2)>0&&bounds.getLong(3)>0&&
            Math.addExact(bounds.getLong(0),bounds.getLong(2))<=extent.getLong(1)&&Math.addExact(bounds.getLong(1),bounds.getLong(3))<=extent.getLong(0)}.getOrDefault(false)
        if(!valid)return null
        val area=runCatching{Math.multiplyExact(bounds.getLong(2),bounds.getLong(3))}.getOrNull()?:return null
        val union=a.optString("schema")=="nexus.e08-inferred-subject-aperture/2"
        if(receipt.optString("interpretation")!="grounded-interpretation"||receipt.optJSONObject("original")?.optString("sha256")!=source||
            (!union&&a.optString("schema")!="nexus.e08-inferred-subject-aperture/1")||a.optString("source")!=source||group.isBlank()||
            a.optString("task").isBlank()||a.optString("object").isBlank()||a.optString("task")!=receipt.optString("task")||a.optString("object")!=receipt.optString("object")||a.optString("checkpoint")!=digest||
            slot.optInt("subjectIndex",-1)!=index||slot.optString("group")!=group||actual.optString("subject")!=group||
            body.opt("coordinateFrameVerified")!=true||body.optString("coordinateFrame")!="original-top-left-y-down-unrotated"||
            a.opt("coordinateFrameVerified")!=true||a.opt("allGroundedSubjectsChecked")!=true||
            a.opt("semanticGroundTruth")!=false||a.opt("canonicalIdentity")!=false||a.opt("canonicalWrite")!=false||
            !sha.matches(a.optString("sourceSupportDigest"))||
            a.optJSONArray("sourceExtent")?.toString()!=body.optJSONArray("sourceExtent")?.toString()||
            area<=0||a.optLong("aperturePixels",-1)!=area||a.optLong("otherSubjectSupport",-1)!=0L||
            a.optLong("subjectSupportLowerBound",-1) !in (area/2+1)..area)return null
        if(union){
            if(a.optString("sourceSupportDigestKind")!="sha256-canonical-signed-region-union/2")return null
            val support=a.optJSONArray("supportRegionCustody")?:return null
            val native=slot.optJSONArray("supportRegions")?:return null
            if(support.length()<2||native.length()!=support.length())return null
            val indexes=(0 until support.length()).map{i->
                val member=support.optJSONObject(i)?:return null
                if(member.length()!=2||!sha.matches(member.optString("sourceSupportDigest")))return null
                val region=member.optInt("region",-1)
                if(region<0||native.optInt(i,-1)!=region)return null
                region
            }
            if(indexes!=indexes.distinct().sorted())return null
            val proof=JSONObject().put("schema","nexus.e08-signed-region-union/2").put("source",source)
                .put("sourceExtent",extent).put("group",group).put("sourceBounds",bounds)
                .put("unionPixels",a.getLong("subjectSupportLowerBound")).put("regions",support)
            val actual=java.security.MessageDigest.getInstance("SHA-256")
                .digest(NexusCorpusFusion.canonical(proof).toByteArray(Charsets.UTF_8))
                .joinToString(""){"%02x".format(java.util.Locale.ROOT,it.toInt()and 255)}
            if(actual!=a.optString("sourceSupportDigest"))return null
        }else{
            val region=a.optInt("supportRegion",-1)
            if(a.optString("sourceSupportDigestKind")!="sha256-framed-native-source-runs/1"||region<0)return null
            slot.optJSONArray("supportRegions")?.let{roster->if((0 until roster.length()).none{roster.optInt(it,-1)==region})return null}
        }
        val family=row.optJSONObject("taxonomyPin")?.optString("family")?:return null
        val members=actual.optJSONArray("members")?:return null
        for(i in 0 until members.length()){
            val fields=members.optJSONObject(i)?.optJSONObject("characterization")?.optJSONArray("rows")?:continue
            for(j in 0 until fields.length()){
                val field=fields.optJSONObject(j)?:continue
                if(field.optString("family")!=family)continue
                val observed=field.optJSONObject("observation")?:continue
                if(observed.optString("status") in setOf("accepted","not-visible","inapplicable")||
                    observed.optString("visibility")=="not-visible"||observed.optString("applicability")=="inapplicable")return null
            }
        }
        return index to group
    }
    /** The page cursor is owned by Core's evidence transaction. Querying
     * an original alone cannot advance it. The model generation is distinct
     * from the general Gallery inference epoch. */
    data class RetrievalPage(val image:Int,val generation:Long,val pin:String,val after:String,val through:String,val finished:Boolean)
    fun retrievalPage(body:JSONObject):RetrievalPage?{
        val value=body.optJSONObject("retrievalPage")?:return null
        require(value.optString("schema")=="nexus.e08-inference-page/1")
        require(body.optString("schema")=="nexus.e08-ordinary-semantic-candidates/1"&&body.opt("canonicalWrite")==false&&body.opt("semanticLabelEstablished")==false)
        val image=value.getInt("imageId");val generation=value.getLong("generation")
        val pin=value.getString("queryDigest");val after=value.getString("after");val through=value.getString("through")
        val finished=value.getBoolean("finished")
        require(image>0&&generation>=0&&sha.matches(pin)&&(after.isEmpty()||sha.matches(after))&&
            (through.isEmpty()||sha.matches(through))&&through>=after&&finished==body.getBoolean("retrievalComplete"))
        return RetrievalPage(image,generation,pin,after,through,finished)
    }
    fun hasPendingPage(raw:String?):Boolean=raw?.let{JSONObject(it).optJSONObject("ordinarySemanticCandidates")}
        ?.let{retrievalPage(it)?.finished==false}==true

    fun schema(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_inferred_epoch(slot INTEGER PRIMARY KEY,epoch INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO nx_e08_inferred_epoch VALUES(1,0)")
        // Repair the prior downstream omission from exact retained receipts,
        // in bounded background pages. Never trigger original retrieval for
        // a projection-only migration or mark missing historical pages as
        // reconstructed.
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_inferred_family_recovery(slot INTEGER PRIMARY KEY CHECK(slot=1),
            after_image INTEGER NOT NULL,complete INTEGER NOT NULL)""")
        db.execSQL("INSERT OR IGNORE INTO nx_e08_inferred_family_recovery VALUES(1,0,0)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_inference_generation(scope TEXT NOT NULL,basis TEXT NOT NULL,
            generation INTEGER NOT NULL,PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_inference_cursor(
            image_id INTEGER PRIMARY KEY REFERENCES images(image_id) ON DELETE CASCADE,scope TEXT NOT NULL,basis TEXT NOT NULL,
            source TEXT NOT NULL,query_digest TEXT NOT NULL,generation INTEGER NOT NULL,after_model TEXT NOT NULL,
            finished INTEGER NOT NULL,last_after TEXT NOT NULL,proof TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_e08_inferred_image_observation(
            image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,source_sha TEXT NOT NULL,proof TEXT NOT NULL,
            term TEXT NOT NULL,name TEXT NOT NULL,model TEXT NOT NULL,bank TEXT NOT NULL,basis TEXT NOT NULL,
            confidence REAL NOT NULL,margin REAL NOT NULL,evidence TEXT NOT NULL,taxonomy TEXT NOT NULL,PRIMARY KEY(image_id,term,model))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_inferred_model ON nexus_e08_inferred_image_observation(bank,basis,model)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_e08_inferred_subject_observation(
            image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,source_sha TEXT NOT NULL,proof TEXT NOT NULL,
            subject_index INTEGER NOT NULL,group_id TEXT NOT NULL,term TEXT NOT NULL,name TEXT NOT NULL,model TEXT NOT NULL,
            bank TEXT NOT NULL,basis TEXT NOT NULL,confidence REAL NOT NULL,margin REAL NOT NULL,evidence TEXT NOT NULL,taxonomy TEXT NOT NULL,
            PRIMARY KEY(image_id,subject_index,term,model))""")
        // A bounded semantic window may contain subject-scoped observations
        // that are not publishable until the exact signed interpretation is
        // saved. Keep them separately from currently visible subject rows.
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_inferred_subject_stage_head(image_id INTEGER PRIMARY KEY REFERENCES images(image_id) ON DELETE CASCADE,
            source TEXT NOT NULL,bank TEXT NOT NULL,basis TEXT NOT NULL,generation INTEGER NOT NULL,query_digest TEXT NOT NULL,binding TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_inferred_subject_stage(image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
            subject_index INTEGER NOT NULL,term TEXT NOT NULL,model TEXT NOT NULL,evidence TEXT NOT NULL,
            PRIMARY KEY(image_id,subject_index,term,model)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_inferred_subject_model ON nexus_e08_inferred_subject_observation(bank,basis,model)")
        for(event in listOf("INSERT","UPDATE","DELETE"))db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_e08_inferred_subject_change_$event AFTER $event ON nexus_e08_inferred_subject_observation
            BEGIN UPDATE nx_e08_inferred_epoch SET epoch=epoch+1 WHERE slot=1; END""")
        for(event in listOf("INSERT","UPDATE","DELETE"))db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_e08_inferred_change_$event AFTER $event ON nexus_e08_inferred_image_observation
            BEGIN UPDATE nx_e08_inferred_epoch SET epoch=epoch+1 WHERE slot=1; END""")
    }
    fun replace(db:SQLiteDatabase,image:Int,source:String,proof:String,body:JSONObject?){
        // A new exact analysis replaces the old positive inferences. Partial
        // retrieval must not erase unrelated still-valid previous results.
        if(body==null){
            if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_semantic_model'",null).use{it.moveToFirst()})
                db.execSQL("""DELETE FROM nx_e08_semantic_inference_cursor WHERE image_id=? AND
                    (source<>? OR NOT EXISTS(SELECT 1 FROM nx_e08_semantic_model m WHERE m.scope=nx_e08_semantic_inference_cursor.scope
                        AND m.basis=nx_e08_semantic_inference_cursor.basis))""",arrayOf(image,source))
            return
        }
        val page=retrievalPage(body)
        val parsed=parse(body,source)
        if(page!=null){
            check(db.inTransaction())
            require(page.image==image&&body.getString("source")==source&&sha.matches(source))
            val scope=body.getString("bankScope");val basis=body.getString("basis")
            require(scope.isNotBlank()&&sha.matches(basis))
            if((body.optJSONArray("observations")?.length()?:0)>0)
                require(body.opt("taxonomyNameResolutionComplete")==true&&sha.matches(body.optString("taxonomyNameHead"))){
                    "Current signed taxonomy names are not yet available"}
            val active=db.rawQuery("SELECT generation FROM nx_e08_semantic_inference_generation WHERE scope=? AND basis=?",
                arrayOf(scope,basis)).use{r->r.moveToFirst()&&r.getLong(0)==page.generation}
            require(active){"The semantic model bank changed before page acknowledgement"}
            val prior=db.rawQuery("""SELECT after_model,finished,last_after,proof FROM nx_e08_semantic_inference_cursor WHERE image_id=? AND scope=? AND basis=?
                AND source=? AND query_digest=? AND generation=?""",arrayOf(image.toString(),scope,basis,source,page.pin,page.generation.toString()))
                .use{r->if(r.moveToFirst())listOf(r.getString(0),r.getString(1),r.getString(2),r.getString(3))else null}
            // A signed filing result is deliberately retained before its
            // verified move and saved again afterwards. The final page is
            // therefore acknowledged idempotently against that exact proof.
            if(page.finished&&prior!=null&&prior[1]=="1"&&prior[0]==page.through&&prior[2]==page.after&&prior[3]==proof)return
            val expected=prior?.takeIf{it[1]=="0"}?.get(0).orEmpty()
            require(expected==page.after){"The semantic observation page was superseded before commit"}
            require(parsed.all{it.model>page.after&&it.model<=page.through})
            db.delete("nexus_e08_inferred_image_observation","image_id=? AND source_sha<>?",arrayOf(image.toString(),source))
            // The interval is exact, with no gaps, including models that
            // positively returned no observation. Preserve every unread
            // interval until actually visited in a committed page.
            if(page.after!=page.through)db.delete("nexus_e08_inferred_image_observation",
                "image_id=? AND source_sha=? AND bank=? AND basis=? AND model>? AND model<=?",
                arrayOf(image.toString(),source,scope,basis,page.after,page.through))
            if(page.finished&&page.after.isEmpty())db.delete("nx_e08_semantic_inference_cursor","image_id=?",arrayOf(image.toString()))
            else db.execSQL("INSERT OR REPLACE INTO nx_e08_semantic_inference_cursor VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf(image,scope,basis,source,page.pin,page.generation,page.through,if(page.finished)1 else 0,page.after,proof))
        }else if(body.optBoolean("retrievalComplete")){
            db.delete("nexus_e08_inferred_image_observation","image_id=?",arrayOf(image.toString()))
            // A geometry-only bank supersedes a revoked model cursor.
            if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_semantic_model'",null).use{it.moveToFirst()})
                db.execSQL("""DELETE FROM nx_e08_semantic_inference_cursor WHERE image_id=? AND
                    (source<>? OR NOT EXISTS(SELECT 1 FROM nx_e08_semantic_model m WHERE m.scope=nx_e08_semantic_inference_cursor.scope
                        AND m.basis=nx_e08_semantic_inference_cursor.basis))""",arrayOf(image,source))
        }
        else db.delete("nexus_e08_inferred_image_observation","image_id=? AND source_sha<>?",arrayOf(image.toString(),source))
        for(row in parsed){
            db.execSQL("""INSERT OR REPLACE INTO nexus_e08_inferred_image_observation VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                arrayOf(image,source,proof,row.term,row.name,row.model,row.bank,row.basis,row.confidence,row.margin,row.evidence,row.taxonomy))
        }
    }
    /** Restore only the previously dropped producer families, and only
     * with their exact retained native receipt, current model digest and
     * current signed K07 head. INSERT OR IGNORE cannot rewrite a newer
     * accepted observation or a semantic cursor. Owner corrections remain
     * authoritative at the existing retained reads. A retained final page
     * cannot invent observations from earlier unavailable partial pages.
     */
    fun recoverFamilies(db:SQLiteDatabase,image:Int,source:String,proof:String,receipt:JSONObject,subjectProof:String?){
        check(db.inTransaction())
        if(!sha.matches(source)||!sha.matches(proof)||receipt.optString("schema")!="nexus.core-native-recognition/1"||
            receipt.optJSONObject("original")?.optString("sha256")!=source||
            !db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_semantic_model'",null).use{it.moveToFirst()})return
        val body=receipt.optJSONObject("ordinarySemanticCandidates")?:return
        fun active(row:Observation):Boolean{
            if(JSONObject(row.evidence).optString("featureFamily") !in recoveredFamilies)return false
            return db.rawQuery("""SELECT 1 FROM nx_e08_semantic_model m JOIN nx_e08_semantic_taxonomy t
                ON t.scope=m.scope AND t.basis=m.basis AND t.head=?
                WHERE m.scope=? AND m.basis=? AND m.concept=? AND m.id=?""",arrayOf(row.taxonomy,row.bank,row.basis,row.term,row.model)).use{it.moveToFirst()}
        }
        for(row in parse(body,source).filter(::active)){
            db.execSQL("""INSERT OR IGNORE INTO nexus_e08_inferred_image_observation VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                arrayOf(image,source,proof,row.term,row.name,row.model,row.bank,row.basis,row.confidence,row.margin,row.evidence,row.taxonomy))
        }
        if(subjectProof!=proof||receipt.optBoolean("ordinaryWeakSemanticOnly"))return
        for(row in parse(body,source,receipt).filter(::active)){
            db.execSQL("""INSERT OR IGNORE INTO nexus_e08_inferred_subject_observation VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                arrayOf(image,source,proof,row.subjectIndex,row.group,row.term,row.name,row.model,row.bank,row.basis,row.confidence,row.margin,row.evidence,row.taxonomy))
        }
    }
    /** The native submission is durable for the exact original/roster. A
     * later semantic page must retain its very same signed subject result;
     * neither source equality nor a reused subject index is enough. */
    internal fun subjectBinding(receipt:JSONObject,source:String):String?{
        if(receipt.optBoolean("ordinaryWeakSemanticOnly")||receipt.optString("interpretation")!="grounded-interpretation"||
            receipt.optJSONObject("original")?.optString("sha256")!=source||receipt.optString("task").isBlank()||receipt.optString("object").isBlank())return null
        val checkpoint=receipt.optJSONObject("checkpoint")?:return null
        val subjects=receipt.optJSONArray("subjects")?:return null
        val slots=receipt.optJSONArray("nativeSubjectSlots")?:return null
        if(subjects.length()!=slots.length())return null
        val pin=JSONObject().put("source",source).put("task",receipt.getString("task")).put("object",receipt.getString("object"))
            .put("checkpoint",checkpoint).put("subjects",subjects).put("slots",slots)
            .put("taxonomy",receipt.opt("taxonomy")?:JSONObject.NULL).put("recognitionRosterDigest",receipt.optString("recognitionRosterDigest"))
            .put("recognitionReviewDigest",receipt.optString("recognitionReviewDigest"))
        return java.security.MessageDigest.getInstance("SHA-256").digest(NexusCorpusFusion.canonical(pin).toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(java.util.Locale.ROOT,it.toInt()and 255)}
    }
    private fun stageMatches(db:SQLiteDatabase,image:Int,source:String,body:JSONObject,page:RetrievalPage,binding:String):Boolean=
        db.rawQuery("""SELECT 1 FROM nx_e08_inferred_subject_stage_head WHERE image_id=? AND source=? AND bank=? AND basis=? AND generation=? AND query_digest=? AND binding=?""",
            arrayOf(image.toString(),source,body.getString("bankScope"),body.getString("basis"),page.generation.toString(),page.pin,binding)).use{it.moveToFirst()}
    private fun clearSubjectStage(db:SQLiteDatabase,image:Int){
        db.delete("nx_e08_inferred_subject_stage","image_id=?",arrayOf(image.toString()))
        db.delete("nx_e08_inferred_subject_stage_head","image_id=?",arrayOf(image.toString()))
    }
    /** A pre-upgrade or changed signed result cannot inherit another
     * subject's staged attributes. Restart the exact semantic cursor; do
     * not erase already visible signed or image observations. */
    fun requiresSubjectRestart(db:SQLiteDatabase,image:Int,source:String,proof:String,receipt:JSONObject):Boolean{
        val body=receipt.optJSONObject("ordinarySemanticCandidates")?:return false
        val page=retrievalPage(body)?:return false
        if(page.after.isEmpty())return false
        val binding=subjectBinding(receipt,source)?:return false
        // The same exact final receipt may be saved again after a verified
        // move. Its completed cursor is not an interrupted subject window.
        if(page.finished&&db.rawQuery("""SELECT 1 FROM nx_e08_semantic_inference_cursor WHERE image_id=? AND scope=? AND basis=? AND source=?
            AND query_digest=? AND generation=? AND after_model=? AND finished=1 AND last_after=? AND proof=?""",arrayOf(image.toString(),body.getString("bankScope"),body.getString("basis"),source,
                page.pin,page.generation.toString(),page.through,page.after,proof)).use{it.moveToFirst()})return false
        return !stageMatches(db,image,source,body,page,binding)
    }
    fun restartSubjectWindow(db:SQLiteDatabase,image:Int){
        check(db.inTransaction());clearSubjectStage(db,image)
        db.delete("nx_e08_semantic_inference_cursor","image_id=?",arrayOf(image.toString()))
    }
    fun stageSubjects(db:SQLiteDatabase,image:Int,source:String,receipt:JSONObject){
        check(db.inTransaction())
        val body=receipt.optJSONObject("ordinarySemanticCandidates")?:return
        val page=retrievalPage(body)?:return
        require(!page.finished&&page.image==image)
        val binding=subjectBinding(receipt,source)
        if(page.after.isEmpty()||binding==null){clearSubjectStage(db,image)}
        if(binding==null)return
        if(page.after.isEmpty())db.execSQL("INSERT OR REPLACE INTO nx_e08_inferred_subject_stage_head VALUES(?,?,?,?,?,?,?)",
            arrayOf(image,source,body.getString("bankScope"),body.getString("basis"),page.generation,page.pin,binding))
        else require(stageMatches(db,image,source,body,page,binding)){"The signed subject result changed before partial acknowledgement"}
        for(row in parse(body,source,receipt)){
            require(row.model>page.after&&row.model<=page.through)
            db.execSQL("INSERT OR REPLACE INTO nx_e08_inferred_subject_stage VALUES(?,?,?,?,?)",
                arrayOf(image,row.subjectIndex,row.term,row.model,row.evidence))
        }
    }
    /** Subject inference is bound to the exact accepted signed aperture
     * receipt. Revalidate each durable earlier page against that same
     * signed receipt before assigning the final projection proof. */
    fun replaceSubjects(db:SQLiteDatabase,image:Int,source:String,proof:String,receipt:JSONObject){
        if(receipt.optBoolean("ordinaryWeakSemanticOnly")){clearSubjectStage(db,image);return}
        val body=receipt.optJSONObject("ordinarySemanticCandidates")
        if(body==null){db.delete("nexus_e08_inferred_subject_observation","image_id=?",arrayOf(image.toString()));clearSubjectStage(db,image);return}
        val page=retrievalPage(body)
        val binding=subjectBinding(receipt,source)
        val staged=page!=null&&binding!=null&&stageMatches(db,image,source,body,page,binding)
        if(page?.finished==true&&page.after.isNotEmpty()&&!staged&&db.rawQuery("SELECT 1 FROM nexus_e08_inferred_subject_observation WHERE image_id=? AND source_sha=? AND proof=? LIMIT 1",
                arrayOf(image.toString(),source,proof)).use{it.moveToFirst()})return
        db.delete("nexus_e08_inferred_subject_observation","image_id=?",arrayOf(image.toString()))
        fun insert(row:Observation){
            db.execSQL("""INSERT OR REPLACE INTO nexus_e08_inferred_subject_observation VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                arrayOf(image,source,proof,row.subjectIndex,row.group,row.term,row.name,row.model,row.bank,row.basis,row.confidence,row.margin,row.evidence,row.taxonomy))
        }
        if(page!=null&&page.finished&&page.after.isNotEmpty()&&staged){
            // Retain a single small envelope, not every prior page's pixels
            // or JSON. All old subject evidence is parsed afresh.
            val one=JSONObject().put("schema",body.getString("schema")).put("source",source).put("bankScope",body.getString("bankScope"))
                .put("basis",body.getString("basis")).put("sourceExtent",body.getJSONArray("sourceExtent"))
                .put("canonicalWrite",false).put("semanticLabelEstablished",false).put("coordinateFrame",body.optString("coordinateFrame"))
                .put("coordinateFrameVerified",body.opt("coordinateFrameVerified"))
            db.rawQuery("SELECT evidence FROM nx_e08_inferred_subject_stage WHERE image_id=? AND model<=? ORDER BY model,subject_index,term",
                arrayOf(image.toString(),page.after)).use{r->while(r.moveToNext()){
                one.put("observations",JSONArray().put(JSONObject(r.getString(0))))
                parse(one,source,receipt).forEach(::insert)
            }}
        }
        parse(body,source,receipt).forEach(::insert)
        clearSubjectStage(db,image)
    }
    fun retainedSubjects(db:SQLiteDatabase,image:Int,source:String,projection:CoreOwnerArtworkEvidence.GalleryProjection?):List<Observation>{
        if(projection==null||projection.sha!=source||!sha.matches(source)||!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_semantic_model'",null).use{it.moveToFirst()})return emptyList()
        return db.rawQuery("""SELECT a.term,a.name,a.model,a.bank,a.basis,a.confidence,a.margin,a.evidence,a.taxonomy,a.subject_index,a.group_id
            FROM nexus_e08_inferred_subject_observation a
            JOIN nx_e08_semantic_model m ON m.scope=a.bank AND m.basis=a.basis AND m.concept=a.term AND m.id=a.model
            JOIN nx_e08_semantic_taxonomy t_head ON t_head.scope=a.bank AND t_head.basis=a.basis AND t_head.head=a.taxonomy
            WHERE a.image_id=? AND a.source_sha=? AND a.proof=?
            AND NOT EXISTS(SELECT 1 FROM nexus_e08_owner_field_decisions d WHERE d.image_id=a.image_id
                AND d.source_sha=a.source_sha AND d.term=a.term AND d.scope='character_observed' AND d.group_id=a.group_id)
            ORDER BY a.subject_index,a.term,a.confidence DESC,a.margin DESC""",arrayOf(image.toString(),source,projection.proof)).use{r->buildList{
            val seen=hashSetOf<Pair<Int,String>>()
            while(r.moveToNext()){
                val index=r.getInt(9);val term=r.getString(0);val accepted=projection.subjects[index]?:continue
                if(term in accepted||!seen.add(index to term))continue
                add(Observation(term,r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getDouble(5),r.getDouble(6),r.getString(7),r.getString(8),index,r.getString(10)))
            }
        }}
    }
    /** Current model row + original fingerprint, owner rejection and signed
     * tag authority are checked in the same indexed read. Unqualified,
     * superseded and corrected observations cannot affect browsing. */
    fun retained(db:SQLiteDatabase,image:Int,source:String):List<Observation>{
        if(!sha.matches(source)||!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_semantic_model'",null).use{it.moveToFirst()})return emptyList()
        return db.rawQuery("""SELECT a.term,a.name,a.model,a.bank,a.basis,a.confidence,a.margin,a.evidence,a.taxonomy
            FROM nexus_e08_inferred_image_observation a
            JOIN nx_e08_semantic_model m ON m.scope=a.bank AND m.basis=a.basis AND m.concept=a.term AND m.id=a.model
            JOIN nx_e08_semantic_taxonomy t_head ON t_head.scope=a.bank AND t_head.basis=a.basis AND t_head.head=a.taxonomy
            WHERE a.image_id=? AND a.source_sha=?
            AND NOT EXISTS(SELECT 1 FROM nexus_e08_owner_field_decisions d WHERE d.image_id=a.image_id
                AND d.source_sha=a.source_sha AND d.term=a.term AND d.scope='illustration' AND d.group_id='')
            AND NOT EXISTS(SELECT 1 FROM fusion_image_canonical_tags t WHERE t.image_id=a.image_id AND t.tag_id=a.term
                AND t.tag_scope='illustration' AND t.source IN ('manual','e08-native'))
            ORDER BY a.term,a.confidence DESC,a.margin DESC""",arrayOf(image.toString(),source)).use{r->buildList{
            val seen=hashSetOf<String>()
            while(r.moveToNext())if(seen.add(r.getString(0)))add(Observation(r.getString(0),r.getString(1),r.getString(2),
                r.getString(3),r.getString(4),r.getDouble(5),r.getDouble(6),r.getString(7),r.getString(8)))
        }}
    }
}
