package com.asterion.nexus

import java.io.File
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ln1p
import org.json.JSONObject

/**
 * Explicit host-only numerical regression with a real, separate native
 * predecessor and child. No prompt, user directory, imported plan or key
 * can be supplied. Only Java/JNI + the exact native storage API will do.
 */
object NexusCreatorOperatorReplay {
    private val p = NexusCorpusProtocol
    private fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private data class Study(val root: File, val request: ByteArray, val final: ByteArray,
                             val verify: () -> Unit, val priorSha: String, val continueFrom: (String) -> ByteArray)

    @JvmStatic fun main(args: Array<String>) {
        require(args.contentEquals(arrayOf("--synthetic-jni")))
        val bridge = Class.forName("org.asterion.runtime.InitialAcquisition")
        fun method(name: String) = bridge.getMethod(name, ByteArray::class.java, ByteArray::class.java,
            ByteArray::class.java, ByteArray::class.java, PublicKey::class.java, File::class.java, java.lang.Long.TYPE)
        val advance = method("advanceStored")
        val verify = method("verifyStored")
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        fun sign(raw: ByteArray) = Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(raw); sign() }
        val temp = Files.createTempDirectory("creator-operator-replay").toFile().canonicalFile
        fun fit(source: JSONObject): Study {
            val root = File(temp,"nexus-creator-components/" + source.getString("job") + "/spans")
            require(root.mkdirs())
            val pages = NexusCreatorSpans(root)
            val request = pages.stage(source) {}
            val wire = p.utf8(p.canonical(request))
            val proof = sign(wire)
            var previous: ByteArray? = null
            var previousSignature: ByteArray? = null
            var priorSha = ""
            for (step in 4..16 step 4) {
                pages.recheck(request)
                val progress = advance.invoke(null, wire, proof, previous, previousSignature,
                    key.public, root, NexusCreatorSpans.MAX_BYTES) as ByteArray
                val receipt = JSONObject(progress.toString(Charsets.UTF_8))
                val summary = NexusCreatorTraining.checkProgress(request, receipt, hash(wire), hash(key.public.encoded),
                    previous?.let { hash(it) }, step)
                require(summary.getJSONObject("lastObservation").getBoolean("reportedOrdinalMatches") &&
                    receipt.getJSONObject("last").getInt("sample") == step - 1)
                val signature = sign(progress)
                verify.invoke(null, wire, proof, progress, signature, key.public, root, NexusCreatorSpans.MAX_BYTES)
                if (step == 16) priorSha = hash(checkNotNull(previous))
                previous = progress
                previousSignature = signature
            }
            return Study(root,wire,checkNotNull(previous),{
                verify.invoke(null, wire, proof, previous, previousSignature, key.public, root, NexusCreatorSpans.MAX_BYTES)
            },priorSha) { prompt ->
                NexusCreatorSequence.invoke(wire,proof,checkNotNull(previous),checkNotNull(previousSignature),key.public,root,prompt)
            }
        }
        try {
            for (profile in listOf("E07","E08","E01")) {
                val id = UUID.randomUUID().toString()
                val binding = p.digest("synthetic replay " + profile)
                val author = NexusCreatorCurriculum(id,profile,binding,1)
                if (profile == "E07") {
                    val text = "Morning light passed through the leaves above a quiet street. ".repeat(3)
                    author.add(p.digest(text)) { n, emit -> NexusCreatorExamples.text(p.utf8(text),false,n,emit) }
                } else {
                    val pixels = IntArray(64) { (0xff000000L or (it * 0x034157L)).toInt() }
                    val sha = p.digest(pixels.joinToString())
                    val image = NexusCreatorExamples.Pixels(8,8,pixels)
                    author.add(sha) { n, emit -> NexusCreatorExamples.image(image,profile,sha,n,emit) }
                }
                val previous = fit(author.request())
                val parent = NexusCreatorOperator.Source(id,profile,binding,hash(previous.final),hash(previous.request))
                fun derive(src: NexusCreatorOperator.Source = parent) =
                    NexusCreatorOperator.author(src,previous.request,previous.final,previous.root) {}
                val proposal = derive()
                require(p.same(proposal,derive()))
                require(runCatching { derive(parent.copy(digest = p.digest("changed"))) }.isFailure)
                require(runCatching { derive(parent.copy(binding = p.digest("changed"))) }.isFailure)
                require(runCatching { NexusCreatorOperator.author(parent,previous.request,previous.final,previous.root) {
                    throw InterruptedException()
                } }.exceptionOrNull() is InterruptedException)
                val arch = proposal.getJSONObject("proposal").getJSONObject("architecture")
                val graph = arch.getJSONObject("programs").getJSONObject(NexusCreatorOperator.TASK)
                require(graph.getString("entry") == "creator" && graph.getJSONObject("outputs").length() == 5 &&
                    graph.getJSONArray("nodes").length() == 31 && graph.getJSONObject("parameters").length() == 25)
                require(p.same(parent.identity(),arch.getJSONObject("source").getJSONObject("traceSource")))
                val samples = proposal.getJSONArray("samples")
                require(samples.length() == 16)
                for (i in 0..15) {
                    val row = samples.getJSONObject(i)
                    require(row.getJSONArray("evidence").getString(0) == parent.digest)
                    fun values(name: String) = row.getJSONObject("fields").getJSONObject(name).getJSONArray("values")
                    require((0..22).all { values("targets").getInt(it) == values("terms").getInt(it+1) })
                    if (i == 0) require((0..31).all { values("native").getDouble(it) == 0.0 })
                    if (i == 15) require((0..31).any { values("native").getDouble(it) != 0.0 })
                    if (i == 0 && profile == "E07") {
                        require(values("family").getInt(0) == 1 && values("terms").getInt(0) == 'e'.code + 8)
                        val bytes = listOf(24*4,24*12*4,264*12*20)
                        for (j in bytes.indices)
                            require(abs(values("resource_prediction").getDouble(j) - ln1p(bytes[j].toDouble())) < 1e-8)
                        require(abs(values("parameters").getDouble(7) - ln1p(16.0)) < 1e-8)
                    }
                }
                val child = fit(proposal)
                val result = JSONObject(child.final.toString(Charsets.UTF_8))
                require(result.getString("profile") == "E09" && result.getString("job") == parent.child &&
                    !result.getBoolean("accepted") && !result.getBoolean("qualityVerified") &&
                    !result.getBoolean("packageCreated") && !result.getBoolean("canonicalWrite") &&
                    result.getInt("parameterElements") == 10199 && result.getJSONArray("movedParameters").length() == 25)
                val enrolled = JSONObject(child.request.toString(Charsets.UTF_8))
                require(!NexusCreatorOperator.eligible(enrolled) && !NexusCreatorSequence.eligible(enrolled,"E09"))
                require(NexusCreatorOperator.matches(parent,enrolled))
                enrolled.getJSONArray("samples").getJSONObject(7).getJSONArray("evidence").put(0,p.digest("other"))
                require(!NexusCreatorOperator.matches(parent,enrolled))
                previous.verify()
                val link = NexusCreatorConstruction.Source(parent,hash(child.request),hash(child.final))
                fun corpus() = NexusCreatorConstruction.derive(link,child.request,child.final,child.root,
                    hash(key.public.encoded),child.priorSha) {}
                val input = corpus()
                val construction = fit(input.request)
                val approved = JSONObject(construction.request.toString(Charsets.UTF_8))
                require(NexusCreatorConstruction.matches(corpus(),approved))
                require(NexusCreatorSequence.eligible(approved,"E09"))
                val answer = construction.continueFrom(input.prefix)
                val response = NexusCreatorSequence.check(answer,link.job,"E09",link.approval,hash(construction.final),
                    hash(construction.request),input.prefix)
                val replay = NexusCreatorConstruction.compare(input,response.getString("generated"))
                require(replay.prefix in 0..64 && construction.continueFrom(input.prefix).contentEquals(answer))
                val acquired = JSONObject(construction.final.toString(Charsets.UTF_8))
                require(acquired.getInt("parameterElements") == 9744 && acquired.getJSONArray("movedParameters").length() == 17)
                approved.getJSONArray("samples").getJSONObject(7).put("sampleSha256",p.digest("other"))
                require(!NexusCreatorConstruction.matches(input,approved))
                val operatorRows = result.getJSONObject("checkpoint").getJSONObject("parameters")
                val slot = operatorRows.getJSONObject("parameter/program.logits.weight")
                val page0 = slot.getJSONObject("tensor").getJSONArray("nativeSpans").getJSONObject(0)
                val sourceFile = File(child.root,"acquisition-span-" + page0.getString("sha256"))
                val pristine = sourceFile.readBytes()
                sourceFile.writeBytes(pristine.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() })
                require(runCatching { corpus() }.isFailure && runCatching { child.verify() }.isFailure)
                sourceFile.writeBytes(pristine)
                child.verify()
                construction.verify()
                println(profile + " -> E09 private native-construction: 17/17 moved, 64-byte replay stable; first mismatch " +
                    replay.prefix + " (not an independent quality test), altered source span rejected")
                val params = JSONObject(previous.final.toString(Charsets.UTF_8)).getJSONObject("checkpoint").getJSONObject("parameters")
                val page = params.getJSONObject(params.keys().next()).getJSONObject("first")
                    .getJSONArray("nativeSpans").getJSONObject(0)
                val file = File(previous.root,"acquisition-span-" + page.getString("sha256"))
                val bytes = file.readBytes()
                bytes[0] = (bytes[0].toInt() xor 1).toByte()
                file.writeBytes(bytes)
                require(runCatching { derive() }.isFailure && runCatching { previous.verify() }.isFailure)
                child.verify() // own independent bytes; parent still required by the app before any access
                println(profile + " -> E09 " + p.digest(graph) +
                    ": 4+4 signed native slices, 25/25 moved, altered parent rejected by both readers")
            }
        } finally { temp.deleteRecursively() }
    }
}
