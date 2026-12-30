package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Builds the evaluator's inputs, never the learner's intake. Raw originals
 * are only opened in this flow. The ledger reuses immutable, hashed projections
 * so replay does not rely on the document provider continuing to serve a URI. */
internal object NexusSealedCases {
    private const val MIB = 1048576L
    private const val MAX_MEDIA = 2L * MIB
    private val p = NexusCorpusProtocol
    private val withMedia = setOf("E01", "E02", "E05", "E06", "E08")

    fun guide(profile: String): String = when (profile) {
        "E01", "E02" -> "Family ⇥ instruction ⇥ opaque image filename"
        "E03" -> "Family ⇥ instruction ⇥ construction request ⇥ width height depth"
        "E04" -> "Family ⇥ instruction ⇥ frames per second ⇥ x y or path x y / x y / …"
        "E05" -> "Family ⇥ instruction ⇥ score ⇥ reference WAV filename (stereo PCM16, 16 kHz)"
        "E06" -> "Family ⇥ instruction ⇥ phone IDs ⇥ notes as Hz/samples (empty for speech) ⇥ reference WAV filename (stereo PCM16, 8 kHz)"
        "E08" -> "Family ⇥ item to locate ⇥ box (left top right bottom), mask or absent ⇥ opaque image filename"
        "E09" -> "Family ⇥ instruction ⇥ Knowledge kind (K01–K07) ⇥ path=value; use additional tabs for additional assertions"
        else -> error("No sealed input adapter for $profile")
    }

    private fun normalized(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFC)
    private fun identity(s: String) = normalized(s).lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    private fun words(s: String) = if (s.isBlank()) emptyList() else s.trim().split(Regex("\\s+"))
    private fun requiredText(s: String, bytes: Int): String = s.also {
        require(it.isNotBlank() && p.utf8(it).size <= bytes) { "A required field is empty or exceeds $bytes UTF-8 bytes" }
    }
    private fun numbers(s: String, count: Int): List<Double> = words(s).map(String::toDouble).also {
        require(it.size == count && it.all { x -> x.isFinite() && kotlin.math.abs(x) <= 1000000.0 }) {
            "Expected $count finite coordinates"
        }
    }

    internal fun documentName(c: Context, uri: Uri): String {
        require(uri.scheme == "content") { "Select references with the Android document picker" }
        return c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null).use { cursor ->
            require(cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) { "Reference has no filename" }
            requiredText(normalized(cursor.getString(0)), 254)
        }
    }

    internal fun mediaDirectory(c: Context): File {
        var dir = c.noBackupFilesDir.canonicalFile
        for (name in listOf("independent-review", "ledger", "media")) {
            dir = File(dir, name)
            require(dir.canonicalFile == dir && (dir.isDirectory || dir.mkdir() || dir.isDirectory))
        }
        return dir
    }

    private fun hash(file: File, cap: Long, signal: CancellationSignal): String {
        require(file.length() in 1..cap && file.canonicalFile == file.absoluteFile)
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val block = ByteArray(65536)
            var remaining = cap
            while (true) {
                signal.throwIfCanceled()
                val count = input.read(block)
                if (count < 0) break
                require(count.toLong() <= remaining)
                remaining -= count
                digest.update(block, 0, count)
            }
        }
        return p.hex(digest.digest())
    }

    private fun persist(dir: File, body: JSONObject, signal: CancellationSignal): String {
        val wire = body.toString()
        val bytes = p.utf8(wire)
        require(bytes.size.toLong() in 1..MAX_MEDIA)
        val digest = p.digest(wire)
        val target = File(dir, "$digest.json")
        signal.throwIfCanceled()
        synchronized(this) {
            if (!target.exists()) {
                require(NexusPhoneBudget.spendable(dir) >= bytes.size) { "Not enough private storage for a sealed reference" }
                val temporary = File.createTempFile("sealed-", ".pending", dir)
                try {
                    FileOutputStream(temporary).use { out -> out.write(bytes); out.fd.sync() }
                    signal.throwIfCanceled()
                    require(temporary.renameTo(target))
                    val fd = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
                    try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
                } finally { temporary.delete() }
            }
        }
        require(hash(target, MAX_MEDIA, signal) == digest) { "A sealed reference changed" }
        return digest
    }

    /** Exact mono-to-dual comparison projection only; it is not an output
     * recording and retains the original mono source digest independently. */
    internal fun monoComparison(block:ByteArray,count:Int):ByteArray{
        require(count in 2..block.size&&count%2==0)
        return ByteArray(count*2).also{comparison->
            for(i in 0 until count step 2){comparison[2*i]=block[i];comparison[2*i+1]=block[i+1];comparison[2*i+2]=block[i];comparison[2*i+3]=block[i+1]}
        }
    }
    // Parse RIFF in a single pass. The immutable data page holds only the
    // comparison samples. Voice mono originals are observed as two equal
    // comparison channels, not a stereo recording. Hash the entire original
    // and derived exact sample stream; container changes cannot create independence.
    private fun wave(c: Context, uri: Uri, rate: Int, signal: CancellationSignal,
                     pause:LongRange?=null,allowMono:Boolean=false): Pair<String, JSONObject> {
        val dir = mediaDirectory(c)
        val tmp = File.createTempFile("sealed-", ".pending", dir)
        val source = MessageDigest.getInstance("SHA-256")
        val pcm = MessageDigest.getInstance("SHA-256")
        var frames = 0L
        var channels=2
        try {
            FileOutputStream(tmp).use { out ->
                val raw = requireNotNull(c.contentResolver.openInputStream(uri))
                java.io.DataInputStream(java.security.DigestInputStream(raw.buffered(), source)).use { input ->
                    fun tag() = String(ByteArray(4).also { input.readFully(it) }, Charsets.US_ASCII)
                    fun u32() = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
                    fun u16() = java.lang.Short.reverseBytes(input.readShort()).toInt() and 65535
                    require(tag() == "RIFF")
                    var left = u32() - 4
                    require(tag() == "WAVE")
                    var format = false
                    val block = ByteArray(65536)
                    while (left > 0) {
                        signal.throwIfCanceled()
                        require(left >= 8)
                        val key = tag()
                        val size = u32()
                        val padded = size + size % 2
                        require(padded <= left - 8)
                        left -= padded + 8
                        var remaining = size
                        if (key == "fmt ") {
                            require(!format && size >= 16 && u16() == 1)
                            channels=u16()
                            require((channels==2||allowMono&&channels==1)&&u32()==rate.toLong()&&
                                u32()==2L*channels*rate&&u16()==2*channels&&u16()==16){"Use PCM16 WAV at the signed $rate Hz clock"}
                            format = true
                            remaining -= 16
                        }
                        if (key == "data") {
                            val stride=2L*channels
                            require(format&&frames==0L&&size>=128*stride&&size%stride==0L)
                            require(NexusPhoneBudget.spendable(dir)>=size*(2/channels)){"Insufficient private space for sealed PCM"}
                            frames=size/stride
                        }
                        while (remaining > 0) {
                            signal.throwIfCanceled()
                            val n = minOf(block.size.toLong(), remaining).toInt()
                            input.readFully(block, 0, n)
                            if (key == "data") {
                                if (remaining % (4*MIB) < block.size) require(NexusPhoneBudget.spendable(dir) >= remaining*(2/channels))
                                val range=if(channels==1)pause?.let{it.first/2..it.last/2}else pause
                                NexusVoiceReview.checkPause(range,size-remaining,block,n)
                                if(channels==2){pcm.update(block,0,n);out.write(block,0,n)}else{
                                    val comparison=monoComparison(block,n)
                                    pcm.update(comparison);out.write(comparison)
                                }
                            }
                            remaining -= n
                        }
                        if (padded != size) input.readUnsignedByte()
                    }
                    require(frames >= 128 && input.read() == -1)
                }
                out.fd.sync()
            }
            val digest = p.hex(pcm.digest())
            val target = File(dir, "$digest.pcm")
            synchronized(this) {
                if (!target.exists()) require(tmp.renameTo(target))
                val fd = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
                try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
            }
            require(hash(target, 4L * frames, signal) == digest)
            return p.hex(source.digest()) to JSONObject().put("shape", JSONArray(listOf(1L, 2L, frames)))
                .put("sampleRate", rate).put("pcm", digest).put("signal","exported-pcm/1")
                .apply{if(channels==1)put("originalChannels",1)}
        } finally { tmp.delete() }
    }

    fun localizationInput(c: Context, uri: Uri, signal: CancellationSignal): JSONObject =
        NexusProductionComparison.localizationTensor(NexusVisualKnowledge.projection(c, uri, signal))

    /** Preserve the independent original verbatim. Its modality-specific
     * decoder and content bindings are checked independently at freeze. */
    private fun originalFile(c:Context,uri:Uri,signal:CancellationSignal,suffix:String):Pair<String,Long>{
        require(suffix=="apng"||suffix=="glb")
        val dir=mediaDirectory(c)
        val tmp=File.createTempFile("sealed-", ".pending",dir)
        val digest=MessageDigest.getInstance("SHA-256")
        var count=0L
        try{
            FileOutputStream(tmp).use{out->
                requireNotNull(c.contentResolver.openInputStream(uri)).use{input->
                    val block=ByteArray(65536)
                    while(true){
                        signal.throwIfCanceled()
                        val n=input.read(block)
                        if(n<0)break
                        require(n>0){"No progress reading the independent original"}
                        if(count%(4*MIB)<block.size)require(NexusPhoneBudget.spendable(dir)>=4*MIB){"Preserve room for evaluator media"}
                        count=Math.addExact(count,n.toLong())
                        digest.update(block,0,n);out.write(block,0,n)
                    }
                }
                out.fd.sync()
            }
            val key=p.hex(digest.digest())
            val file=File(dir,"$key.$suffix")
            signal.throwIfCanceled()
            synchronized(this){
                if(!file.exists())require(tmp.renameTo(file))
                val fd=android.system.Os.open(dir.path,android.system.OsConstants.O_RDONLY,0)
                try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
            }
            require(file.length()==count&&hash(file,count,signal)==key){"A sealed original changed"}
            return key to count
        }finally{tmp.delete()}
    }

    private fun canvasOriginal(c:Context,dir:File,uri:Uri,plan:JSONObject,signal:CancellationSignal):JSONObject{
        val tmp=File.createTempFile("visual-", ".pending", dir)
        try{
            val digest=MessageDigest.getInstance("SHA-256")
            val view=FileOutputStream(tmp).use{file->
                val out=java.security.DigestOutputStream(file,digest).buffered(65536)
                val projected=NexusVisualKnowledge.projection(c,uri,signal,review=true,sealedPlan=plan,raster=out)
                out.flush();file.fd.sync()
                projected
            }
            val key=p.hex(digest.digest())
            val size=NexusCanvasCapacity.pixels(plan.getInt("width"),plan.getInt("height"))*4
            require(tmp.length()==size)
            val target=File(dir,"$key.rgba")
            signal.throwIfCanceled()
            synchronized(this){
                if(!target.exists())require(tmp.renameTo(target))
                val fd=android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
                try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
            }
            require(target.length()==size&&hash(target,size,signal)==key){"Private raster changed"}
            return view.put("raw",key)
        }finally{tmp.delete()}
    }

    private data class Case(val row: JSONObject, val filename: String?, val before:String?=null)

    private data class Sheet(val parsed:List<Case>,val families:Set<String>,val speech:Boolean,val singing:Boolean,val relational:Boolean)

    /** Form feedback uses exactly the same decoder as final intake. This
     * function alone can neither allocate evidence nor waive group checks. */
    internal fun validateEntry(profile:String,whole:Boolean,line:String){
        parse(profile,whole,line,null).parsed.single()
    }

    private fun parse(profile:String,whole:Boolean,text:String,signal:CancellationSignal?):Sheet{
        val canvas=whole&&profile in setOf("E01","E02")
        val needsMedia=profile in withMedia||(whole&&profile in setOf("E03","E04"))
        val families = mutableSetOf<String>()
        val instructions = mutableSetOf<String>()
        var speech = false
        var singing = false
        var relational = false
        val parsed = mutableListOf<Case>()
        for (line in text.lineSequence().filter { it.isNotBlank() }) {
            signal?.throwIfCanceled()
            val columns = line.split('\t').map(::normalized)
            val utterance = if(whole)requiredText(columns.getOrElse(1){""},MIB.toInt())else null
            val f = if(utterance==null)columns else columns.filterIndexed{index,_->index!=1}
            val extent = when (profile) {
                "E01", "E02" -> if (canvas) 4..7 else 3..3
                "E03" -> if(whole)9..9 else 4..4
                "E08" -> if(whole)6..6 else 4..4
                "E04", "E05" -> if (whole) 5..5 else 4..4
                "E06" -> if (whole) 11..12 else 5..5
                "E09" -> 4..Int.MAX_VALUE
                else -> error("No sealed input adapter for $profile")
            }
            require(f.size in extent) { if(canvas)NexusVisualReview.guide else if(whole&&profile=="E03")NexusGeometryReview.guide else if(whole&&profile=="E06")NexusVoiceReview.guide else if(whole&&profile=="E08")NexusIdentificationReview.guide else if(whole&&profile=="E05")NexusSoundReview.guide else if(whole&&profile=="E04")NexusAnimationReview.guide else guide(profile) }
            val family = requiredText(f[0], 254)
            require(p.utf8(identity(family)).size <= 256) { "Family label is too long after normalization" }
            families.add(identity(family))
            val brief = requiredText(f[1], MIB.toInt())
            // E08 item names can recur for genuinely different original images.
            if (profile != "E08") require(instructions.add(identity(brief))) { "Use distinct instructions for the sealed cases" }
            val input = JSONObject().put("brief", brief)
            if(utterance!=null)input.put("utterance",utterance)
            val row = JSONObject().put("family", family).put("case", input)
            when (profile) {
                "E01", "E02" -> if(canvas){
                    val plan=NexusVisualReview.controls(f)
                    row.put("canvas",plan).put("target",NexusVisualReview.condition(plan))
                        .put("canvasEmission",NexusVisualReview.EMISSION)
                }
                "E03" -> {
                    input.put("argument", requiredText(f[2], MIB.toInt()))
                    if(whole)row.put("target",NexusGeometryReview.controls(f)) else{
                        val dimensions=numbers(f[3],3)
                        require(dimensions.all{it>=0.0}&&dimensions.any{it>0.0})
                        row.put("target",JSONArray(dimensions))
                    }
                }
                "E04" -> {
                    val rate = f[2].toInt()
                    require(rate in 1..65535)
                    input.put("argument", rate)
                    if (whole) {
                        val shots=NexusAnimationReview.shots(brief,f[3])
                        val direction=JSONObject().put("shots",JSONArray(shots.map{it.json()}))
                        if(f[3].startsWith(NexusAnimationReview.PAIR_PREFIX))
                            direction.put("boundaryInputs",NexusAnimationReview.DISCLOSE)
                        row.put("direction",direction).put("target",NexusAnimationReview.condition(direction))
                    } else if (f[3].startsWith("path ")) {
                        val samples = JSONArray()
                        f[3].removePrefix("path ").split('/').forEach { samples.put(JSONArray(numbers(it.trim(), 2))) }
                        require(samples.length() >= 2) { "Include one cumulative offset for every frame after the first" }
                        row.put("target", JSONObject().put("path", samples))
                    } else row.put("target", JSONArray(numbers(f[3], 2)))
                }
                "E05" -> {
                    input.put("argument", requiredText(f[2], MIB.toInt()))
                    if (whole) {
                        val plan = NexusSoundReview.plan(f[2], f[3])
                        row.put("schedule", f[3]).put("target", plan.condition)
                    }
                }
                "E06" -> {
                    val phones = words(f[2]).map(String::toInt)
                    require(phones.all { it >= 0 })
                    if (whole) {
                        val transcript = words(f[4]).map(String::toInt)
                        require(transcript.isNotEmpty() && transcript.all { it > 0 } && (phones.isEmpty() || phones == transcript)) {
                            "Supply the independently expected phone IDs before the WAV name"
                        }
                        val other=requiredText(f[5],MIB.toInt())
                        require(instructions.add(identity(other))){"Use a different contrasting word and a fresh recording for each case"}
                        val alternate=words(f[6]).map(String::toInt)
                        NexusVoiceReview.distinct(transcript,alternate)
                        row.put("target", JSONArray(transcript))
                        row.put("contrast",JSONObject().put("text",other).put("phones",JSONArray(alternate))
                            .put("positive",JSONArray(NexusVoiceReview.interval(f[7])))
                            .put("negative",JSONArray(NexusVoiceReview.interval(f[8]))))
                        if(f.size==12)row.getJSONObject("contrast").put("phrasePlan",
                            NexusVoiceReview.plan(f[9],brief,other,transcript,alternate))
                    }
                    val notes = JSONArray()
                    for (token in words(f[3])) {
                        val parts = token.split('/')
                        require(parts.size == 2)
                        val hz = parts[0].toDouble()
                        val samples = parts[1].toInt()
                        require(hz in 1.0..4000.0 && samples > 0)
                        notes.put(JSONObject().put("frequency_hz", hz).put("samples", samples))
                    }
                    val song = notes.length() > 0
                    require(!song || notes.length() == phones.size)
                    singing = singing || song
                    speech = speech || !song
                    input.put("argument", JSONArray(phones)).put("notes", notes)
                }
                "E08" -> if(whole)row.put("target",NexusIdentificationReview.target(f[2],f[3],f[4])) else {
                    when {
                        f[2] == "absent" -> row.put("target", JSONObject().put("absent", true))
                        f[2].startsWith("mask ") -> {
                            val grid = f[2].removePrefix("mask ").split('/').map { it.trim() }
                            require(grid.size >= 2 && grid.first().length >= 2 && grid.all { line ->
                                line.length == grid.first().length && line.all { it in "01?" }
                            }) { "Use equal width mask rows of 0, 1 or ? separated by /" }
                            require(grid.indices.any { y -> grid[y].indices.any { x ->
                                val value = grid[y][x]
                                val other = if (value == '1') '0' else '1'
                                value != '?' && (grid[y].getOrNull(x+1) == other || grid.getOrNull(y+1)?.get(x) == other)
                            } }) { "Include at least one adjacent background and foreground label" }
                            row.put("target", JSONObject().put("mask", JSONArray(grid)))
                        }
                        else -> {
                            val box = numbers(f[2], 4)
                            require(box.all { it in 0.0..1.0 } && box[0] < box[2] && box[1] < box[3])
                            row.put("target", JSONArray(box))
                        }
                    }
                }
                "E09" -> {
                    require(f[2].matches(Regex("K0[1-7]")))
                    val lines = f.drop(3)
                    val facts = NexusProductionComparison.knowledgeAssertions(lines)
                    relational = relational || (0 until facts.length()).any { facts.getJSONObject(it).has("related") }
                    input.put("argument", f[2])
                    row.put("target", facts)
                }
            }
            parsed.add(Case(row, if (needsMedia) requiredText(f.last(), 254) else null,
                if(canvas&&f.size==7)requiredText(f[3],254) else if(profile=="E06"&&whole)requiredText(f[f.lastIndex-1],254) else null))
        }
        return Sheet(parsed,families,speech,singing,relational)
    }

    /** Isolate both the lower-resolution working views and every native
     * source survey. Neither a Library file nor the target raster is ever
     * one of the study examples supplied to File Creator. */
    fun compositions(c:Context,pin:NexusPrivateReviewSource.Binding,text:String,files:List<Uri>,signal:CancellationSignal,
                     chosen:Map<String,String>?):JSONArray{
        require(pin.profile=="E09")
        NexusReviewIntake.admit(text,signal)
        val byName=mutableMapOf<String,Uri>()
        for(uri in files){
            signal.throwIfCanceled()
            require(byName.put(documentName(c,uri),uri)==null){"Choose works with distinct names."}
        }
        val lines=NexusCreatorReview.prepare(text.lineSequence().filter{it.isNotBlank()}.map{line->
            signal.throwIfCanceled()
            val fields=line.split('\t').map(::normalized)
            requiredText(fields.first(),254)
            fields
        }.toList(),signal)
        val counts=lines.groupBy{it.first.getString("condition")}
        require(counts.keys==NexusCreatorReview.conditions&&counts.values.all{rows->
            rows.map{identity(it.first.getString("family"))}.distinct().size>=12
        }){"Include 12 independent families each of retained and unfamiliar compositions."}
        val filenames=lines.flatMap{it.second}
        require(filenames.size==filenames.toSet().size&&filenames.toSet()==byName.keys&&
            (chosen==null||chosen.keys==byName.keys)){"Match each target and study filename to a different selected file."}
        val seen=mutableSetOf<String>()
        fun bind(name:String,sha:String){
            require(p.sha.matches(sha)&&seen.add(sha)){"Composition studies and held targets require distinct originals."}
            require(chosen==null||chosen.getValue(name)==sha){"An original changed after selection. Review the case again."}
        }
        val dir=mediaDirectory(c)
        val rows=JSONArray()
        for((entry,names) in lines){
            NexusPhoneBudget.ready(c,signal)
            val target=canvasOriginal(c,dir,byName.getValue(names.first()),entry.getJSONObject("canvas"),signal)
            val digest=target.getString("sha256")
            bind(names.first(),digest)
            val rgba=target.getString("rgba")
            require(rgba.length==8192&&rgba.chunked(8).all{it.endsWith("ff")}){"Choose an opaque Illustration reference."}
            val projected=JSONObject().put("rgba",rgba).put("detail",target.getJSONObject("detail")).put("raw",target.getString("raw"))
            entry.put("source",digest).put("media",persist(dir,JSONObject().put("target",projected),signal))
            val views=JSONArray();val bank=JSONArray()
            NexusVisualKnowledge.surveyInputs(c,pin,"K03",views,bank,names.drop(1).map{byName.getValue(it)},signal,true){}
            require(bank.length()==names.size-1)
            require(views.length()==bank.length()){"Each independent composition original must supply a distinct whole-view observation."}
            // A page is a bounded custody unit, not the number of admitted
            // composition references. Preserve every original and survey.
            val pages=JSONArray()
            for(group in (0 until views.length()).chunked(8)){
                signal.throwIfCanceled()
                val part=JSONArray()
                for(i in group)part.put(views.getJSONObject(i))
                pages.put(persist(dir,JSONObject().put("originals",part),signal))
            }
            var bytes=0L
            for(group in (0 until bank.length()).chunked(8)){
                val part=JSONArray()
                for(i in group){
                    val survey=bank.getJSONObject(i)
                    val sha=survey.getString("sha256")
                    bind(names[i+1],sha)
                    bytes=Math.addExact(bytes,NexusRasterSurvey.original(c,sha,signal,true).length())
                    part.put(survey)
                }
                pages.put(persist(dir,JSONObject().put("surveys",part),signal))
            }
            rows.put(entry.put("study",JSONObject().put("pages",pages).put("sourceBytes",bytes).put("completeProjectionRoster",true)))
        }
        return rows
    }

    fun originals(c: Context, profile: String, text: String, files: List<Uri>, signal: CancellationSignal, whole: Boolean = false,
                  chosen:Map<String,String>?=null,observationMaximum:Long?=null,vocalRate:Int?=null): JSONArray {
        NexusReviewIntake.admit(text,signal)
        val filesByName = mutableMapOf<String, Uri>()
        val canvas = whole && profile in setOf("E01","E02")
        val needsMedia = profile in withMedia || (whole && profile in setOf("E03","E04"))
        require(needsMedia || files.isEmpty())
        for (uri in files) {
            signal.throwIfCanceled()
            require(filesByName.put(documentName(c, uri), uri) == null) { "Choose references with distinct filenames" }
        }
        val (parsed,families,speech,singing,relational)=parse(profile,whole,text,signal)
        require(families.size >= 12) { "Include at least 12 independent families. This is the intake minimum, not a qualification guarantee." }
        require(profile != "E06" || (speech && singing)) { "Include both speech and singing" }
        require(profile != "E09" || relational) { "Include a relational assertion" }
        val used = parsed.flatMap { listOfNotNull(it.filename,it.before) }
        require(used.size == used.toSet().size && used.toSet() == filesByName.keys) {
            "Select each named file once. Edits require both a BEFORE and an AFTER file."
        }

        if(chosen!=null)require(chosen.keys==used.toSet()&&chosen.values.all{p.sha.matches(it)}){
            "The selected filenames changed. Choose the affected references again."
        }
        fun same(name:String,digest:String){
            require(chosen==null||chosen[name]==digest){"Reference changed since selection: "+name+". Pick it again."}
        }
        val rows = JSONArray()
        val originalHashes = mutableSetOf<String>()
        val projectionHashes = mutableSetOf<String>()
        val dir = if (used.isNotEmpty()) mediaDirectory(c) else null
        for ((row, filename, before) in parsed) {
            signal.throwIfCanceled()
            if (filename != null) {
                val uri = filesByName.getValue(filename)
                if(whole&&profile=="E03"){
                    val (key,size)=originalFile(c,uri,signal,"glb")
                    same(filename,key)
                    require(size>0&&originalHashes.add(key)){"Use a distinct independent rig for each case"}
                    row.getJSONObject("target").put("glb",key).put("bytes",size)
                    rows.put(row.put("source",key))
                    continue
                }
                val (source, projection) = if (profile in setOf("E01", "E02", "E08")) {
                    val view = if(canvas){
                        val plan=row.getJSONObject("canvas")
                        val after=canvasOriginal(c,checkNotNull(dir),uri,plan,signal)
                        if(before!=null){
                            val original=canvasOriginal(c,checkNotNull(dir),filesByName.getValue(before),plan,signal)
                            same(before,original.getString("sha256"))
                            require(originalHashes.add(original.getString("sha256"))&&original.getString("raw")!=after.getString("raw")){
                                "Use distinct original files with a visible correction"
                            }
                            plan.put("before",original.getString("raw")).put("original",original.getString("sha256"))
                        }
                        after
                    }else if(profile=="E08"&&whole){
                        val home=checkNotNull(dir)
                        NexusIdentificationEvidence.capture(c,uri,home,checkNotNull(observationMaximum),signal){file,record->
                            val key=record.getString("sha256")
                            same(filename,key)
                            val stagedView=NexusVisualKnowledge.stagedIdentificationProjection(c,file,record,signal)
                            val stored=File(home,"$key.image")
                            synchronized(this){
                                if(!stored.exists())require(file.renameTo(stored))
                                val fd=android.system.Os.open(home.path,android.system.OsConstants.O_RDONLY,0)
                                try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
                            }
                            require(stored.length()==record.getLong("size")&&hash(stored,stored.length(),signal)==key){"The sealed image changed"}
                            row.put("original",record).put("imageProjection",p.digest(stagedView.getString("rgba")))
                            stagedView
                        }
                    }else NexusVisualKnowledge.projection(c, uri, signal, review = profile != "E08")
                    val projection = if (profile == "E08") {
                        // Prior-review resubmission guard only. The full
                        // producer route receives the original, never this.
                        JSONObject().put("image", NexusProductionComparison.localizationTensor(view))
                    } else {
                        require(view.getInt("width") >= 16 && view.getInt("height") >= 16)
                        val rgba = view.getString("rgba")
                        require(rgba.length == 8192 && rgba.chunked(8).all { it.endsWith("ff") }) {
                            "Choose an opaque image reference"
                        }
                        JSONObject().put("target", JSONObject().put("rgba", rgba).put("detail",view.getJSONObject("detail"))
                            .apply{if(canvas)put("raw",view.getString("raw"))})
                    }
                    view.getString("sha256") to projection
                } else if(profile=="E04"){
                    val (key,size)=originalFile(c,uri,signal,"apng")
                    row.put("apngBytes",size)
                    key to JSONObject().put("target",JSONObject().put("apng",key).put("bytes",size))
                } else {
                    val rate=if(profile=="E05")16000 else if(whole)checkNotNull(vocalRate).also{require(it in 8000..48000)}else 8000
                    val plan=if(profile=="E06"&&whole)row.getJSONObject("contrast").optJSONObject("phrasePlan")else null
                    val (digest, samples) = wave(c,uri,rate,signal,NexusVoiceReview.pauseBytes(plan,"positive",rate),allowMono=profile=="E06"&&whole)
                    if(profile=="E06"&&whole){
                        val pair=row.getJSONObject("contrast")
                        val rival=checkNotNull(before)
                        val (key,other)=wave(c,filesByName.getValue(rival),rate,signal,NexusVoiceReview.pauseBytes(plan,"negative",rate),allowMono=true)
                        same(rival,key)
                        require(originalHashes.add(key)&&other.getString("pcm")!=samples.getString("pcm")){"Use distinct vocal recordings"}
                        NexusVoiceReview.checkSpan(pair,"positive",samples)
                        NexusVoiceReview.checkSpan(pair,"negative",other)
                        NexusVoiceReview.checkBoundary(row,"positive",samples)
                        NexusVoiceReview.checkBoundary(row,"negative",other)
                        pair.put("source",key).put("wave",other).put("pcmBytes",other.getJSONArray("shape").getLong(2)*4L)
                    }
                    row.put("pcmBytes", samples.getJSONArray("shape").getLong(2)*4L)
                    digest to JSONObject().put("target", samples)
                }
                same(filename,source)
                require(originalHashes.add(source)) { "A reference file is duplicated" }
                require(projectionHashes.add(p.digest(projection.toString()))) { "Two references have identical observations" }
                val media = persist(checkNotNull(dir), projection, signal)
                row.put("source", source).put("media", media)
            }
            rows.put(row)
        }
        return rows
    }
}
