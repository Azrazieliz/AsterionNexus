package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/**
 * Files portable.perception: two spatial levels and one learned query for
 * one independently delineated subject. Only the reachable mask path is
 * admitted. No recognition probability, class or depth supervision is
 * implied by a silhouette. This is the mask BCE term, not full perception_loss.
 */
internal object NexusCreatorPerception {
    private const val D = 8
    val imageShape = listOf(1,4,16,16)
    val contextShape = listOf(1,4,D)
    val targetShape = listOf(1,1,8,8)
    fun spec() = JSONObject().put("profile","E08").put("width",D).put("depth",1)
        .put("heads",2).put("latent_channels",32).put("codec_widths",JSONArray(listOf(D,D)))
        .put("context_width",D).put("vocabulary",264).put("window",256).put("memory_slots",32)
        .put("input_channels",4).put("sample_rate",48000).put("region_classes",256)
        .put("instances",1).put("landmarks",64).put("source_audio_channels",2).put("version",1)

    fun graph(declarations: JSONObject, nodes: JSONArray): JSONObject {
        require(declarations.length() == 0 && nodes.length() == 0)
        val params = JSONObject()
        fun tensor(shape: List<Int>) = JSONObject().put("shape",JSONArray(shape)).put("dtype","f32le")
        fun parameter(name: String, shape: List<Int>, init: JSONObject): String {
            val id = "parameter/" + name
            require(!params.has(id))
            params.put(id, tensor(shape))
            declarations.put(id,tensor(shape).put("trainable",true).put("initializer",init))
            return id
        }
        fun uniform(fan: Int): JSONObject {
            val scale = sqrt(6.0 / fan)
            return JSONObject().put("kind","uniform").put("low",-scale).put("high",scale)
        }
        fun constant(value: Int) = JSONObject().put("kind","constant").put("value",value)
        fun node(op: String, args: List<String>, shape: List<Int>, attrs: JSONObject = JSONObject()): String {
            val id = "value/" + nodes.length().toString().padStart(8,'0')
            nodes.put(JSONObject().put("op",op).put("id",id).put("inputs",JSONArray(args))
                .put("shape",JSONArray(shape)).put("attrs",attrs))
            return id
        }
        fun reshape(x: String, shape: List<Int>) =
            node("reshape",listOf(x),shape,JSONObject().put("shape",JSONArray(shape)))
        fun level(x: String, i: Int, side: Int): Pair<String,String> {
            val shape = listOf(1,D,side,side)
            val root = "stages.$i."
            fun conv(input: String, slot: String, channels: Int = D, size: Int = 3, stride: Int = 1): String {
                val weight = parameter("$slot.weight", listOf(D,channels,size,size), uniform((D+channels)*size*size))
                val bias = parameter("$slot.bias",listOf(D),constant(0))
                return node("conv",listOf(input,weight,bias),shape, JSONObject()
                    .put("stride",JSONArray(listOf(stride,stride))).put("padding",JSONArray(listOf(size/2,size/2))))
            }
            fun block(input: String, ordinal: Int, slot: String): String {
                val norm = root + "1.norm$ordinal"
                val args = listOf(input,parameter("$norm.weight",listOf(D),constant(1)),
                    parameter("$norm.bias",listOf(D),constant(0)))
                val hidden = node("group_norm",args,shape,JSONObject().put("epsilon",1e-5).put("groups",D))
                return conv(node("silu",listOf(hidden),shape), root + "1.$slot")
            }
            val down = conv(x, root + "0", if (i == 0) 4 else D, stride=2)
            val state = node("add",listOf(down, block(block(down,1,"first"),2,"second")),shape)
            return state to conv(state,"projections.$i",size=1)
        }
        val (first, high) = level("image",0,8)
        val low = level(first,1,4).second
        val spatial = listOf(1,D,8,8)
        val resized = node("bilinear",listOf(low),spatial,JSONObject().put("height",8).put("width",8))
        val pixels = node("add",listOf(high,resized),spatial)
        val queryShape = listOf(1,1,D)
        val queries = node("expand",listOf(parameter("queries",listOf(1,D),uniform(2*D))),
            queryShape,JSONObject().put("shape",JSONArray(queryShape)))
        fun linear(input: String, slot: String, rows: Int = 1, from: Int = D, to: Int = D,
                   bias: Boolean = false): String {
            val args = mutableListOf(input,parameter("$slot.weight",listOf(to,from),uniform(from+to)))
            if (bias) args.add(parameter("$slot.bias",listOf(to),constant(0)))
            return node("linear",args,listOf(1,rows,to))
        }
        val flat = listOf(1,D,64)
        val features = node("transpose",listOf(reshape(high,flat)),listOf(1,64,D),
            JSONObject().put("permutation",JSONArray(listOf(0,2,1))))
        val regions = linear(features,"region_context",64,bias=true)
        val context = node("concat",listOf("native",regions),listOf(1,68,D),JSONObject().put("axis",1))
        fun norm(input: String, ordinal: Int): String {
            val weight = parameter("blocks.0.norms.$ordinal.weight",listOf(D),constant(1))
            return node("rms_norm",listOf(input,weight),queryShape,JSONObject().put("epsilon",1e-6))
        }
        fun attend(input: String, self: Boolean): String {
            val slot = "blocks.0." + if (self) "self_attention" else "native_attention"
            val state = norm(input,if (self) 0 else 1)
            val memory = if (self) state else context
            val rows = if (self) 1 else 68
            val args = listOf(linear(state,"$slot.q"),linear(memory,"$slot.k",rows),linear(memory,"$slot.v",rows))
            val attended = node("attention",args,queryShape,JSONObject().put("heads",2).put("causal",false))
            return node("add",listOf(input,linear(attended,"$slot.out")),queryShape)
        }
        val attended = attend(attend(queries,true),false)
        val state = norm(attended,2)
        val up = linear(state,"blocks.0.ff.up",to=64)
        val gate = node("silu",listOf(linear(state,"blocks.0.ff.gate",to=64)),listOf(1,1,64))
        val down = linear(node("mul",listOf(up,gate),listOf(1,1,64)),"blocks.0.ff.down",from=64)
        val featuresOut = node("add",listOf(attended,down),queryShape)
        val embeddings = linear(featuresOut,"mask_embedding",bias=true)
        val maps = node("batch_matmul",listOf(embeddings,reshape(pixels,flat)),listOf(1,1,64))
        return JSONObject().put("version",1).put("origin","asterion-developed")
            .put("inputs",JSONObject().put("image",tensor(imageShape)).put("native",tensor(contextShape)))
            .put("parameters",params).put("nodes",nodes)
            .put("outputs",JSONObject().put("mask_logits",reshape(maps,targetShape)))
            .put("numerical_policy","ordered-cpu-f64-accumulation-f32-storage/v1")
            .put("entry","perception").put("owned_architecture",NexusCorpusProtocol.digest(spec()))
    }
}
