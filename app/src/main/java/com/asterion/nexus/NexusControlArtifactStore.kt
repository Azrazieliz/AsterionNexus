package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.StandaloneRuntime
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/** One new, signed Knowledge document. This path cannot edit a session,
 * publish to an account, choose a destination or grant a document read. */
internal object NexusControlArtifactStore {
    private val p = NexusCorpusProtocol
    private const val KIND = "nexus-control-project"
    private const val MIME = NexusAsterionPackage.MIME

    data class Request(val operationId: String, val profile: String, val namespace: String,
                       val revision: String, val bytes: Long, val sha256: String) {
        init {
            if (!p.uuid.matches(operationId) || !p.uuid.matches(namespace) ||
                !profile.matches(Regex("K0[1-7]")) || !p.sha.matches(revision) ||
                !p.sha.matches(sha256) || bytes !in 200..NexusControlGrants.MAX_WRITE_BYTES)
                throw ControlDenied("INVALID_REQUEST")
        }
        /** All fields fixed-width or bounded ASCII except numeric extent.
         * Hash the exact request identity before the owner confirms the grant. */
        fun pin()=p.digest(listOf(operationId,profile,namespace,revision,bytes.toString(),sha256).joinToString("\u0000"))
        companion object {
            fun parse(body: JSONObject): Request {
                if (body.keys().asSequence().toSet() != setOf("operationId", "profile", "namespace", "revision", "bytes", "sha256"))
                    throw ControlDenied("INVALID_REQUEST")
                fun text(name: String) = body.get(name) as? String ?: throw ControlDenied("INVALID_REQUEST")
                val n = when (val size = body.get("bytes")) {
                    is Long -> size
                    is Int -> size.toLong()
                    else -> throw ControlDenied("INVALID_REQUEST")
                }
                return Request(text("operationId"), text("profile"), text("namespace"), text("revision"), n, text("sha256"))
            }
        }
    }

    private class Binding(who: ControlPrincipal, val approval: String, val grant: ControlWrite, val q: Request) {
        val owner = p.digest(who.packageName + ":" + who.signerSha256)
        val project = grant.projectId
        val collection = "nexus-control-v1-" + p.digest(owner + ":" + project)
        val origin = p.digest(collection + ":" + q.operationId)
        val label = q.profile + "-" + q.namespace + ".asterion"
        val options: String
        init {
            if (q.bytes > grant.maxBytes||grant.requestPin?.let{it!=q.pin()||q.bytes!=grant.maxBytes}==true) throw ControlDenied("OUT_OF_SCOPE")
            val trust = NexusNativeDocumentSession.validatedTrust(grant.trustJson)
            if (!trust.getJSONObject("trustedKeys").has(q.namespace)) throw ControlDenied("OUT_OF_SCOPE")
            // No revision selector: authenticate the current physical head,
            // not a retained historical revision from a different document.
            options = trust.put("compute", false).put("edit", false).toString()
        }
    }

    /** Inspect only via the installed native runtime. A valid header, caller
     * digest, signer certificate or structural declaration is not enough. */
    internal fun verifyHead(q: Request, maximum: Long, call: (String) -> String) {
        require(q.bytes <= maximum && maximum <= NexusControlGrants.MAX_WRITE_BYTES)
        fun observe(method: String): JSONObject {
            val request = JSONObject().put("method", method).put("namespace", q.namespace).put("revision", q.revision)
            if (method == "verifyClosure") request.put("semanticTables", true).put("history", false)
                .put("includeOptional", false).put("maximumClosureBytes", maximum)
            return JSONObject(call(request.toString()))
        }
        fun exact(row: JSONObject) = row.get("namespace") == q.namespace && row.get("profile") == q.profile &&
            row.get("revision") == q.revision
        val caps = observe("capabilities")
        require(exact(caps) && caps.get("protocol") == "asterion.native/1" && caps.get("authority") == "Authorized" &&
            caps.get("compute") == false && caps.get("edit") == false && caps.get("tasks") == false)
        val info = observe("inspect")
        require(exact(info) && info.optJSONObject("discovery")?.has("privateClinicalDraft") != true)
        val observation = observe("verifyClosure")
        val report = observation.getJSONObject("report")
        val closure = observation.getJSONObject("closure")
        val tables = observation.getJSONObject("semanticTables")
        require(observation.get("complete") == true && exact(report) && report.get("authority") == "authorized-for-observation" &&
            report.getLong("committedBytes") == q.bytes && report.getLong("physicalBytes") == q.bytes &&
            report.getLong("ignoredTailBytes") == 0L && report.get("retainedLogicalRevision") == false &&
            report.get("mechanismsExecuted") == false && p.sha.matches(report.getString("signedManifestChunk")) &&
            closure.get("complete") == true && p.sha.matches(closure.getString("closureDigest")) &&
            closure.getLong("chunks") > 0 && listOf("objects", "mechanisms").all {
                val table = tables.getJSONObject(it)
                table.get("complete") == true && table.getLong("entries") > 0
            })
        val admission = observe("derivativeValidate")
        require(admission.get("state") == "structurally-admissible" && admission.get("profile") == q.profile &&
            admission.get("revision") == q.revision && admission.getJSONArray("failures").length() == 0)
    }

    private fun inspect(context: Context, file: File, binding: Binding, active: () -> Unit) {
        val q = binding.q
        active()
        check(file.canonicalFile == file && NexusOriginalStore.matches(file, q.bytes, q.sha256) { active() })
        file.inputStream().buffered(128).use { require(NexusAsterionPackage.wire(it) == NexusAsterionPackage.Wire.NEUTRAL) }
        NexusNativeHost.initialize(context)
        // No embedded corpus or package-provided host permissions.
        active()
        val options = JSONObject(binding.options)
        NexusControlSources.inspectionBudget(q.bytes, binding.grant.maxBytes)?.let { options.put("budget", it) }
        NativePackage(file, options.toString()).use { runtime ->
            verifyHead(q, binding.grant.maxBytes) { json -> active(); runtime.request(json) }
        }
        active()
    }

    /** CREATE_LINK is atomic NOREPLACE on the same private volume. Neither
     * a race, a symlink, nor a same-digest file can fall through to overwrite. */
    internal fun publishNew(stage: File, directory: File, q: Request) {
        require(stage.canonicalFile == stage && Files.isRegularFile(stage.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            stage.length() == q.bytes && directory.canonicalFile == directory)
        check(directory.isDirectory || directory.mkdir() || directory.isDirectory)
        Files.createLink(File(directory, q.sha256).toPath(), stage.toPath())
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    /** Only the provider's durable ready hardlink may reconcile a target
     * linked before an interrupted registry commit. Identical bytes at an
     * unrelated inode or a symlink can never be adopted as that write. */
    internal fun publishRecoverable(stage:File,directory:File,q:Request){
        val dest=File(directory,q.sha256)
        if(Files.notExists(dest.toPath(),LinkOption.NOFOLLOW_LINKS)){publishNew(stage,directory,q);return}
        require(stage.canonicalFile==stage&&directory.canonicalFile==directory&&Files.isRegularFile(stage.toPath(),LinkOption.NOFOLLOW_LINKS)&&
            Files.isRegularFile(dest.toPath(),LinkOption.NOFOLLOW_LINKS)&&Files.isSameFile(stage.toPath(),dest.toPath())&&
            NexusOriginalStore.matches(stage,q.bytes,q.sha256)){"Existing target does not belong to this exact verified ready write"}
        FileChannel.open(directory.toPath(),StandardOpenOption.READ).use{it.force(true)}
    }
    private fun ready(root:File,b:Binding)=File(File(root,"staging"),"control-"+b.approval+"-"+b.q.pin()+".ready").also{
        require(it.canonicalFile==it)
    }
    private fun admitReady(stage:File,ready:File){
        require(stage.canonicalFile==stage&&ready.canonicalFile==ready&&Files.isRegularFile(stage.toPath(),LinkOption.NOFOLLOW_LINKS))
        // NOREPLACE and sync the directory before consuming the grant. A
        // pending file cannot masquerade as an independently verified ready file.
        Files.createLink(ready.toPath(),stage.toPath())
        FileChannel.open(ready.parentFile!!.toPath(),StandardOpenOption.READ).use{it.force(true)}
    }

    private const val SCHEMA = """CREATE TABLE IF NOT EXISTS control_artifact_receipts(
        approval TEXT PRIMARY KEY NOT NULL, owner TEXT NOT NULL, operation_id TEXT NOT NULL,
        collection_id TEXT NOT NULL, profile TEXT NOT NULL, namespace TEXT NOT NULL UNIQUE,
        revision TEXT NOT NULL, sha256 TEXT NOT NULL UNIQUE, location_id INTEGER NOT NULL UNIQUE,
        UNIQUE(owner,operation_id))"""
    private const val LOOKUP = """SELECT l.id FROM control_artifact_receipts r
        JOIN locations l ON l.id=r.location_id AND l.sha256=r.sha256
        JOIN originals o ON o.sha256=l.sha256
        JOIN collection_members m ON m.sha256=l.sha256 AND m.collection_id=r.collection_id
        WHERE r.approval=? AND r.owner=? AND r.operation_id=? AND r.collection_id=?
        AND r.profile=? AND r.namespace=? AND r.revision=? AND r.sha256=?
        AND l.source_kind=? AND l.account_key=? AND l.origin_key=? AND l.display_name=?
        AND o.byte_length=? AND o.mime=? AND NOT EXISTS(SELECT 1 FROM publication_staging p WHERE p.sha256=l.sha256)"""

    private const val LOCATION_GUARD = " AND (m.selected_location IS NULL OR m.selected_location=l.id)"

    private fun commit(context: Context, stage: File, directory: File, b: Binding, active: () -> Unit, recovering:Boolean=false) {
        val q = b.q
        val now = System.currentTimeMillis()
        NexusRegistry(context).controlArtifactWriter().use { helper ->
            val db = helper.writableDatabase
            db.beginTransactionNonExclusive()
            try {
                db.execSQL(SCHEMA)
                db.execSQL("INSERT INTO originals(sha256,byte_length,mime,verified_at) VALUES(?,?,?,?)",
                    arrayOf(q.sha256, q.bytes, MIME, now))
                db.execSQL("INSERT INTO locations(sha256,source_kind,account_key,origin_key,display_name,created_at) VALUES(?,?,?,?,?,?)",
                    arrayOf(q.sha256, KIND, b.owner, b.origin, b.label, now))
                db.execSQL("INSERT INTO control_artifact_receipts(approval,owner,operation_id,collection_id,profile,namespace,revision,sha256,location_id) VALUES(?,?,?,?,?,?,?,?,last_insert_rowid())",
                    arrayOf(b.approval, b.owner, q.operationId, b.collection, q.profile, q.namespace, q.revision, q.sha256))
                db.execSQL("INSERT INTO collection_members(collection_id,sha256,added_at) VALUES(?,?,?)",
                    arrayOf(b.collection, q.sha256, now))
                active()
                // Link only after all uniqueness checks. In an ambiguous
                // crash never delete/adopt an existing content-addressed file.
                if(recovering)publishRecoverable(stage,directory,q)else publishNew(stage, directory, q)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    fun create(context: Context, who: ControlPrincipal, token: String, request: Request,
               input: InputStream, active: () -> Unit): JSONObject {
        val grants = NexusControlGrants(context.noBackupFilesDir)
        active()
        val grant = grants.requireWrite(who, token)
        val b = Binding(who, grants.approvalId(token), grant, request)
        val files = context.filesDir.canonicalFile
        val root = File(files, "nexus-library")
        val staging = File(root, "staging")
        val usable=files.usableSpace;val reserve=maxOf(64L*1024*1024,usable/20)
        require(staging.canonicalFile == staging && request.bytes <= (usable-reserve).coerceAtLeast(0L))
        check(staging.isDirectory || staging.mkdirs() || staging.isDirectory)
        val stage = File.createTempFile("control-", ".part", staging)
        try {
            // No caller-controlled reads or native work under Library locks.
            FileOutputStream(stage).use { output ->
                NexusVerifiedNativeExport.transfer(input, output, request.bytes, request.sha256, active)
                output.fd.sync()
            }
            if (grants.requireWrite(who, token) != grant) throw ControlDenied("OUT_OF_SCOPE")
            inspect(context, stage, b) {
                active()
                if (grants.requireWrite(who, token) != grant) throw ControlDenied("REVOKED")
            }
            NexusPublicationLock.withLock(files) {
                active()
                if(grant.requestPin!=null){
                    // The durable ready alias binds already checked bytes to
                    // this one approval and complete exact request. Keep it
                    // until a post-commit readback succeeds.
                    val prepared=ready(root,b);admitReady(stage,prepared)
                    grants.finishExactWrite(who,token,grant,request.pin()){
                        StandaloneRuntime.nexusSmartCollections(context).controlProject(b.collection,b.project,true){
                            commit(context,prepared,File(root,"originals"),b,active)
                        }
                    }
                }else grants.consumeWrite(who, token, grant) {
                    StandaloneRuntime.nexusSmartCollections(context).controlProject(b.collection, b.project, true) {
                        commit(context, stage, File(root, "originals"), b, active)
                    }
                }
            }
        } finally { Files.deleteIfExists(stage.toPath()) }
        return receipt(context, who, token, request, active)
    }

    /** Recover an ambiguous response without replaying the write or returning
     * a source locator. Reopen using a fresh registry connection and handle. */
    fun receipt(context: Context, who: ControlPrincipal, token: String, request: Request, active: () -> Unit): JSONObject {
        active()
        val grants = NexusControlGrants(context.noBackupFilesDir)
        val grant=try{grants.requireReceipt(who,token)}catch(e:ControlDenied){
            if(e.code!="NOT_COMMITTED")throw e
            grants.exactRecoveryGrant(who,token,request.pin())
        }
        val b = Binding(who, grants.approvalId(token), grant, request)
        val registry = NexusRegistry(context)
        val files=context.filesDir.canonicalFile;val root=File(files,"nexus-library")
        fun find(): NexusRegistry.Item {
            val id = registry.corpusReadDatabase().use { db ->
                if (!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='control_artifact_receipts'", null)
                        .use { it.moveToFirst() }) throw ControlDenied("NOT_COMMITTED")
                val lookup=if(NexusCollectionRevision.hasSelectedLocation(db))LOOKUP+LOCATION_GUARD else LOOKUP
                db.rawQuery(lookup, arrayOf(b.approval, b.owner, request.operationId, b.collection, request.profile,
                    request.namespace, request.revision, request.sha256, KIND, b.owner, b.origin, b.label,
                    request.bytes.toString(), MIME)).use { rows ->
                    if (!rows.moveToFirst()) throw ControlDenied("NOT_COMMITTED")
                    rows.getLong(0)
                }
            }
            return registry.corpusFindLocation(id, request.sha256) ?: throw ControlDenied("STALE")
        }
        val original = try{find()}catch(e:ControlDenied){
            if(e.code!="NOT_COMMITTED"||grant.requestPin!=request.pin())throw e
            val prepared=ready(root,b)
            if(!Files.isRegularFile(prepared.toPath(),LinkOption.NOFOLLOW_LINKS))throw e
            // Status may finish the one durable, previously validated
            // operation. A missing ready file or unrelated target cannot
            // create anything; no caller media is accepted by RECEIPT.
            inspect(context,prepared,b){
                active();if(grants.exactRecoveryGrant(who,token,request.pin())!=grant)throw ControlDenied("REVOKED")
            }
            NexusPublicationLock.withLock(files){
                try{find()}catch(missing:ControlDenied){
                    if(missing.code!="NOT_COMMITTED")throw missing
                    active();grants.finishExactWrite(who,token,grant,request.pin()){
                        StandaloneRuntime.nexusSmartCollections(context).controlProject(b.collection,b.project,true){
                            commit(context,prepared,File(root,"originals"),b,active,recovering=true)
                        }
                    }
                    find()
                }
            }
        }
        inspect(context, registry.original(original), b) {
            active()
            if (grants.requireReceipt(who, token) != b.grant) throw ControlDenied("REVOKED")
        }
        StandaloneRuntime.nexusSmartCollections(context).controlProject(b.collection, b.project, false) {
            if (find().locationId != original.locationId) throw ControlDenied("STALE")
        }
        active()
        if (grants.requireReceipt(who, token) != b.grant) throw ControlDenied("REVOKED")
        // Retire only the provider-owned pending hardlink after successful
        // readback. The registered original remains independently linked.
        if(grant.requestPin!=null)Files.deleteIfExists(ready(root,b).toPath())
        return JSONObject().put("contract", "asterion.control.library/1").put("state", "committed")
            .put("operationId", request.operationId).put("projectId", b.project).put("collectionId", b.collection)
            .put("itemId", b.origin).put("profile", request.profile).put("namespace", request.namespace)
            .put("revision", request.revision).put("sha256", request.sha256).put("bytes", request.bytes)
    }
}
