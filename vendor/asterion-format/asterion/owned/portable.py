"""Lower owned topologies into inspectable native generic tensor programs.

Specialization binds actual input extents without changing weights or semantic
contracts. It is an acceleration/shape artifact, not new learned intelligence.
The authoritative closure retains the topology source, configuration, parameters
and this lowering implementation for new compatible input sizes.
"""
from __future__ import annotations

from functools import reduce
from operator import mul
import math
from .contracts import Architecture, OwnedFault, digest


def elements(shape):
    return reduce(mul, shape, 1)


class ProgramBuilder:
    def __init__(self, parameters, inputs):
        self.descriptors = parameters
        self.parameters, self.nodes = {}, []
        self.inputs = {name: {"shape": list(shape), "dtype": "f32le"} for name, shape in inputs.items()}
        self.shapes = {name: tuple(shape) for name, shape in inputs.items()}

    def parameter(self, name):
        if name not in self.descriptors:
            raise OwnedFault("unavailable_dependency", "Portable closure lacks an owned parameter", parameter=name)
        identity = "parameter/" + name
        descriptor = self.descriptors[name]
        self.parameters[identity] = {**descriptor, "owned_name": name}
        self.shapes[identity] = tuple(descriptor["shape"])
        return identity

    def node(self, operation, inputs, output_shape, **attributes):
        if any(name not in self.shapes for name in inputs) or any(type(n) is not int or n <= 0 for n in output_shape):
            raise OwnedFault("invalid_program", "Native tensor graph has an unresolved edge/extent")
        identity = f"value/{len(self.nodes):08d}"
        self.nodes.append({"id": identity, "op": operation, "inputs": list(inputs), "shape": list(output_shape), "attrs": attributes})
        self.shapes[identity] = tuple(output_shape)
        return identity

    def constant(self, shape, values):
        if len(values) != elements(shape):
            raise OwnedFault("invalid_program", "Constant tensor extent")
        return self.node("constant", (), shape, shape=list(shape), values=list(values))

    def unary(self, operation, x, **attrs):
        return self.node(operation, (x,), self.shapes[x], **attrs)

    def binary(self, operation, x, y=None, *, scalar=None):
        shape = self.shapes[x]
        if y is not None:
            other = self.shapes[y]
            rank = max(len(shape), len(other))
            a, b = (1,) * (rank - len(shape)) + shape, (1,) * (rank - len(other)) + other
            if any(u != v and u != 1 and v != 1 for u, v in zip(a, b)):
                raise OwnedFault("invalid_program", "Native tensor broadcast")
            shape = tuple(max(u, v) for u, v in zip(a, b))
        return self.node(operation, (x,) if y is None else (x, y), shape, **({"scalar": scalar} if y is None else {}))

    def reshape(self, x, shape):
        if elements(shape) != elements(self.shapes[x]):
            raise OwnedFault("invalid_program", "Native reshape changes element count")
        return self.node("reshape", (x,), shape, shape=list(shape))

    def transpose(self, x, permutation):
        if sorted(permutation) != list(range(len(self.shapes[x]))):
            raise OwnedFault("invalid_program", "Native transpose axes")
        return self.node("transpose", (x,), tuple(self.shapes[x][i] for i in permutation), permutation=list(permutation))

    def slice(self, x, start, shape):
        return self.node("slice", (x,), shape, shape=list(shape), start=list(start))

    def pad(self, x, shape):
        return self.node("pad", (x,), shape, shape=list(shape), start=[0] * len(shape))

    def concatenate(self, inputs, axis):
        shape = list(self.shapes[inputs[0]])
        shape[axis] = sum(self.shapes[x][axis] for x in inputs)
        return self.node("concat", inputs, tuple(shape), axis=axis)

    def linear(self, x, prefix, bias=True):
        weight = self.parameter(prefix + ".weight")
        shape = (*self.shapes[x][:-1], self.shapes[weight][0])
        args = [x, weight]
        if bias:
            args.append(self.parameter(prefix + ".bias"))
        return self.node("linear", args, shape)

    def rms(self, x, prefix):
        return self.node("rms_norm", (x, self.parameter(prefix + ".weight")), self.shapes[x], epsilon=1e-6)

    def convolution(self, x, prefix, *, stride=1, padding=0, transpose=False):
        weight = self.parameter(prefix + ".weight")
        bias = self.parameter(prefix + ".bias")
        source, kernel = self.shapes[x], self.shapes[weight]
        dims = len(source) - 2
        steps = (stride,) * dims if isinstance(stride, int) else tuple(stride)
        pads = (padding,) * dims if isinstance(padding, int) else tuple(padding)
        if len(steps)!=dims or len(pads)!=dims or any(v<=0 for v in steps) or any(v<0 for v in pads):
            raise OwnedFault("invalid_convolution_shape", "Exact per-axis stride and padding required")
        spatial = tuple((n - 1) * st - 2 * pad + k if transpose else (n + 2 * pad - k) // st + 1 for n,k,st,pad in zip(source[2:],kernel[2:],steps,pads))
        shape = (source[0], kernel[1] if transpose else kernel[0], *spatial)
        return self.node("conv_transpose" if transpose else "conv", (x, weight, bias), shape, stride=list(steps), padding=list(pads))

    def residual(self, x, prefix):
        channels = self.shapes[x][1]
        def normalization(value, name):
            return self.node("group_norm", (value, self.parameter(name + ".weight"), self.parameter(name + ".bias")), self.shapes[value], epsilon=1e-5, groups=math.gcd(channels, 32))
        y = self.convolution(self.unary("silu", normalization(x, prefix + ".norm1")), prefix + ".first", padding=1)
        y = self.convolution(self.unary("silu", normalization(y, prefix + ".norm2")), prefix + ".second", padding=1)
        return self.binary("add", x, y)

    def attention(self, x, context, prefix, heads, *, causal=False, mask=None):
        q = self.linear(x, prefix + ".q", False)
        k = self.linear(context, prefix + ".k", False)
        v = self.linear(context, prefix + ".v", False)
        args = (q, k, v) if mask is None else (q, k, v, mask)
        attended = self.node("attention", args, self.shapes[q], heads=heads, causal=causal)
        return self.linear(attended, prefix + ".out", False)

    def feed_forward(self, x, prefix):
        a = self.linear(x, prefix + ".up", False)
        b = self.unary("silu", self.linear(x, prefix + ".gate", False))
        return self.linear(self.binary("mul", a, b), prefix + ".down", False)

    def position(self, x, spatial):
        shape = (1, elements(spatial), self.shapes[x][-1])
        position = self.node("position_grid", (), shape, shape=list(shape), spatial=list(spatial))
        return self.binary("add", x, position)

    def batch_matmul(self, a, b):
        sa, sb = self.shapes[a], self.shapes[b]
        if len(sa) != 3 or len(sb) != 3 or sa[0] != sb[0] or sa[2] != sb[1]:
            raise OwnedFault("invalid_program", "Batched matrix multiplication shape")
        return self.node("batch_matmul", (a, b), (sa[0], sa[1], sb[2]))

    def finish(self, outputs):
        if any(name not in self.shapes for name in outputs.values()):
            raise OwnedFault("invalid_program", "Native output does not exist")
        return {"version": 1, "origin": "asterion-developed", "inputs": self.inputs,
                "parameters": self.parameters, "nodes": self.nodes, "outputs": outputs,
                "numerical_policy": "ordered-cpu-f64-accumulation-f32-storage/v1"}


def prefix(root, member):
    return root + "." + member if root else member


def sequence_hidden(builder, tokens, native, spec, root="", causal=True, native_mask=None):
    weight = builder.parameter(prefix(root, "tokens.weight"))
    x = builder.node("embedding", (tokens, weight), (*builder.shapes[tokens], spec.width))
    x = builder.position(x, (builder.shapes[tokens][1],))
    for i in range(spec.depth):
        block = prefix(root, f"blocks.{i}")
        normalized = builder.rms(x, block + ".norms.0")
        self_mask = None if causal else builder.reshape(builder.binary("not_equal", tokens, scalar=0), (builder.shapes[tokens][0], 1, 1, builder.shapes[tokens][1]))
        x = builder.binary("add", x, builder.attention(normalized, normalized, block + ".self_attention", spec.heads, causal=causal, mask=self_mask))
        x = builder.binary("add", x, builder.attention(builder.rms(x, block + ".norms.1"), native, block + ".native_attention", spec.heads, mask=native_mask))
        x = builder.binary("add", x, builder.feed_forward(builder.rms(x, block + ".norms.2"), block + ".ff"))
    return builder.rms(x, prefix(root, "norm"))


def intent(builder, tokens, spec):
    weight = builder.parameter("intent.tokens.weight")
    x = builder.node("embedding", (tokens, weight), (*builder.shapes[tokens], spec.context_width))
    x = builder.position(x, (builder.shapes[tokens][1],))
    valid = builder.binary("not_equal", tokens, scalar=0)
    mask = builder.reshape(valid, (builder.shapes[tokens][0], 1, 1, builder.shapes[tokens][1]))
    for i in range(4):
        normalized = builder.rms(x, f"intent.norms.{i}")
        x = builder.binary("add", x, builder.attention(normalized, normalized, f"intent.attention.{i}", math.gcd(spec.context_width, 8), mask=mask))
        x = builder.binary("add", x, builder.feed_forward(builder.rms(x, f"intent.norms.{i}"), f"intent.ff.{i}"))
    return builder.binary("mul", x, builder.reshape(valid, (*builder.shapes[tokens], 1)))


def construction_context(builder, spec):
    batch, nodes, capacity = builder.shapes["labels"]
    if builder.shapes["fields"] != (batch, nodes, 16) or builder.shapes["adjacency"] != (batch, nodes, nodes) or builder.shapes["valid"] != (batch, nodes):
        raise OwnedFault("invalid_program", "Native construction field and edge extents differ")
    tokens = builder.reshape("labels", (batch * nodes, capacity))
    valid = builder.binary("not_equal", tokens, scalar=0)
    lexical_mask = builder.reshape(valid, (batch * nodes, 1, 1, capacity))
    embedding = builder.parameter("construction.tokens.weight")
    lexical = builder.node("embedding", (tokens, embedding), (batch * nodes, capacity, spec.context_width))
    lexical = builder.position(lexical, (capacity,))
    for i in range(2):
        root = f"construction.lexical_norm.{i}"
        normalized = builder.rms(lexical, root)
        lexical = builder.binary("add", lexical, builder.attention(normalized, normalized, f"construction.lexical.{i}",
            math.gcd(spec.context_width, 8), mask=lexical_mask))
        lexical = builder.binary("add", lexical, builder.feed_forward(builder.rms(lexical, root), f"construction.lexical_ff.{i}"))
    pooled_mask = builder.reshape(valid, (batch * nodes, 1, capacity))
    pooled = builder.batch_matmul(pooled_mask, lexical)
    count = builder.batch_matmul(pooled_mask, builder.constant((batch * nodes, capacity, 1), [1] * (batch * nodes * capacity)))
    pooled = builder.binary("div", pooled, builder.unary("clamp", count, min=1, max=capacity))
    pooled = builder.reshape(pooled, (batch, nodes, spec.context_width))
    numeric = builder.linear(builder.unary("silu", builder.linear("fields", "construction.numeric.0")), "construction.numeric.2")
    live = builder.reshape("valid", (batch, nodes, 1))
    mask = builder.reshape("valid", (batch, 1, 1, nodes))
    state = builder.binary("mul", builder.binary("add", pooled, numeric), live)
    for i in range(4):
        normalized = builder.rms(state, f"construction.norm.{i}")
        edges = builder.batch_matmul("adjacency", normalized)
        state = builder.binary("add", state, builder.linear(edges, f"construction.edge.{i}", False))
        normalized = builder.rms(state, f"construction.norm.{i}")
        state = builder.binary("add", state, builder.attention(normalized, normalized, f"construction.graph.{i}",
            math.gcd(spec.context_width, 8), mask=mask))
        state = builder.binary("add", state, builder.feed_forward(builder.rms(state, f"construction.norm.{i}"), f"construction.ff.{i}"))
        state = builder.binary("mul", state, live)
    return {"context": state, "mask": mask}


def codec_encode(builder, media, spec, root="", temporal_levels=None):
    shape = builder.shapes[media]
    factor = 2 ** len(spec.codec_widths)
    factors=(2**temporal_levels,factor,factor) if temporal_levels is not None else (factor,)*(len(shape)-2)
    padded = (*shape[:2], *(math.ceil(n / f) * f for n,f in zip(shape[2:],factors)))
    x = builder.pad(media, padded) if padded != shape else media
    for i in range(len(spec.codec_widths)):
        x = builder.convolution(x, prefix(root, f"codec.encoder.{i*2}"), stride=(2 if i<temporal_levels else 1,2,2) if temporal_levels is not None else 2, padding=1)
        x = builder.residual(x, prefix(root, f"codec.encoder.{i*2+1}"))
    return builder.convolution(x, prefix(root, f"codec.encoder.{len(spec.codec_widths)*2}"))


def codec_decode(builder, latent, spec, root="", extent=None, temporal_levels=None):
    x = builder.convolution(latent, prefix(root, "codec.decoder.0"))
    for i in range(len(spec.codec_widths)):
        x = builder.residual(x, prefix(root, f"codec.decoder.{i*2+1}"))
        x = builder.convolution(x, prefix(root, f"codec.decoder.{i*2+2}"), stride=(2 if len(spec.codec_widths)-1-i<temporal_levels else 1,2,2) if temporal_levels is not None else 2, padding=1, transpose=True)
    if extent:
        shape = (*builder.shapes[x][:2], *extent)
        x = builder.slice(x, [0] * len(shape), shape)
    return x


def media_velocity(builder, state, time, native, spec, root="", source=None, native_mask=None, temporal_attention=False):
    x = builder.convolution(state, prefix(root, "input"), padding=1)
    if source:
        x = builder.binary("add", x, builder.convolution(source, prefix(root, "source")))
    image_shape = builder.shapes[x]
    b, d, n = image_shape[0], image_shape[1], elements(image_shape[2:])
    x = builder.transpose(builder.reshape(x, (b, d, n)), (0, 2, 1))
    x = builder.position(x, image_shape[2:])
    t = builder.node("time_embedding", (time,), (b, d), width=d, scale=1000.0)
    t = builder.linear(builder.unary("silu", builder.linear(t, prefix(root, "time.0"))), prefix(root, "time.2"))
    for i in range(spec.depth):
        block = prefix(root, f"blocks.{i}")
        modulation = builder.linear(builder.unary("silu", t), block + ".modulation")
        parts = [builder.reshape(builder.slice(modulation, (0, k*d), (b, d)), (b, 1, d)) for k in range(4)]
        local = builder.binary("add", builder.binary("mul", builder.rms(x, block + ".norms.0"), builder.binary("add", parts[0], scalar=1)), parts[1])
        padded = math.ceil(n / spec.window) * spec.window
        if padded != n:
            local = builder.pad(local, (b, padded, d))
        windows = b * padded // spec.window
        local = builder.reshape(local, (windows, spec.window, d))
        mask_values = [1 if (window % (padded // spec.window)) * spec.window + j < n else 0 for window in range(windows) for j in range(spec.window)]
        mask = builder.constant((windows, 1, 1, spec.window), mask_values)
        local = builder.attention(local, local, block + ".local", spec.heads, mask=mask)
        local = builder.reshape(local, (b, padded, d))
        if padded != n:
            local = builder.slice(local, (0, 0, 0), (b, n, d))
        x = builder.binary("add", x, local)
        if temporal_attention:
            # Independently learned attention along the actual latent time
            # axis at each spatial address. Spatial attention, global scene
            # memory and source-conditioned fields remain intact.
            frames= image_shape[2];space=elements(image_shape[3:])
            temporal=builder.reshape(builder.transpose(builder.reshape(x,(b,frames,space,d)),(0,2,1,3)),(b*space,frames,d))
            normalized_temporal=builder.rms(temporal,block+".temporal_norm")
            delta=builder.attention(normalized_temporal,normalized_temporal,block+".temporal",spec.heads)
            delta=builder.reshape(builder.transpose(builder.reshape(delta,(b,space,frames,d)),(0,2,1,3)),(b,n,d))
            x=builder.binary("add",x,delta)
        normalized = builder.rms(x, block + ".norms.1")
        summary = builder.node("adaptive_avg_pool", (normalized,), (b, min(n, spec.memory_slots), d), length=min(n, spec.memory_slots))
        x = builder.binary("add", x, builder.attention(normalized, summary, block + ".global_attention", spec.heads))
        x = builder.binary("add", x, builder.attention(builder.rms(x, block + ".norms.2"), native, block + ".native", spec.heads, mask=native_mask))
        normalized = builder.binary("add", builder.binary("mul", builder.rms(x, block + ".norms.3"), builder.binary("add", parts[2], scalar=1)), parts[3])
        x = builder.binary("add", x, builder.feed_forward(normalized, block + ".ff"))
    x = builder.transpose(builder.rms(x, prefix(root, "output_norm")), (0, 2, 1))
    x = builder.reshape(x, image_shape)
    return builder.convolution(x, prefix(root, "output"), padding=1)


def perception(builder, image, native, spec):
    x, levels = image, []
    for i in range(len(spec.codec_widths)):
        x = builder.convolution(x, f"stages.{i}.0", stride=2, padding=1)
        x = builder.residual(x, f"stages.{i}.1")
        levels.append(builder.convolution(x, f"projections.{i}"))
    pixels = levels[0]
    for level in levels[1:]:
        resized = builder.node("bilinear", (level,), builder.shapes[pixels], height=builder.shapes[pixels][2], width=builder.shapes[pixels][3])
        pixels = builder.binary("add", pixels, resized)
    b, d, h, w = builder.shapes[pixels]
    learned = builder.parameter("queries")
    queries = builder.node("expand", (learned,), (b, spec.instances, d), shape=[b, spec.instances, d])
    masks = None
    for i in range(spec.depth):
        level = levels[i % len(levels)]
        level_shape = builder.shapes[level]
        context = builder.transpose(builder.reshape(level, (b, d, elements(level_shape[2:]))), (0, 2, 1))
        context = builder.linear(context, "region_context")
        context = builder.concatenate((native, context), 1)
        mask = None
        if masks:
            resized = builder.node("bilinear", (masks,), (b, spec.instances, *level_shape[2:]), height=level_shape[2], width=level_shape[3])
            mask = builder.node("threshold_mask", (resized,), (b, 1, spec.instances, builder.shapes[context][1]), prefix=builder.shapes[native][1])
        block = f"blocks.{i}"
        normalized = builder.rms(queries, block + ".norms.0")
        queries = builder.binary("add", queries, builder.attention(normalized, normalized, block + ".self_attention", spec.heads))
        queries = builder.binary("add", queries, builder.attention(builder.rms(queries, block + ".norms.1"), context, block + ".native_attention", spec.heads, mask=mask))
        queries = builder.binary("add", queries, builder.feed_forward(builder.rms(queries, block + ".norms.2"), block + ".ff"))
        masks = builder.batch_matmul(builder.linear(queries, "mask_embedding"), builder.reshape(pixels, (b, d, h*w)))
        masks = builder.reshape(masks, (b, spec.instances, h, w))
    landmarks=builder.reshape(builder.linear(queries,"landmarks"),(b,spec.instances,spec.landmarks,3))
    positions_=builder.slice(landmarks,[0,0,0,0],[b,spec.instances,spec.landmarks,2])
    visibility=builder.slice(landmarks,[0,0,0,2],[b,spec.instances,spec.landmarks,1])
    landmarks=builder.concatenate((builder.unary("sigmoid",positions_),visibility),3)
    depth=builder.convolution(pixels,"depth") if "depth.weight" in builder.descriptors else None
    result = {"class_logits": builder.linear(queries, "classification"), "mask_logits": masks,
              "boxes": builder.unary("sigmoid", builder.linear(queries, "box")),
              "landmarks": landmarks}
    # Old full-supervision topologies retain the exact historical order.
    # An observed-only 2D acquisition has neither an unmeasured depth head
    # nor a fabricated box-uncertainty parameter.
    if depth is not None:
        result["relative_inverse_depth"]=builder.unary("softplus",builder.slice(depth,[0,0,0,0],[b,1,h,w]))
        result["depth_variance"]=builder.unary("softplus",builder.slice(depth,[0,1,0,0],[b,1,h,w]))
    result["knownness"]=builder.reshape(builder.linear(queries, "knownness"), (b, spec.instances))
    if "variance.weight" in builder.descriptors:
        result["variance"]=builder.unary("softplus", builder.linear(queries, "variance"))
    result["features"]=queries
    return result


def lower(manifest, entry, input_shapes, *, root="", output_extent=None):
    """Produce a concrete generic CPU program with required parameter chunks.

    Shapes are task-local specialization. No initialized/fabricated weight is
    supplied, and no model/source code is executed while building the graph.
    """
    spec = Architecture.from_record(manifest["architecture"])
    temporal_levels=manifest.get("animationTemporalCodecLevels") if spec.profile=="E04" else None
    builder = ProgramBuilder(manifest["parameters"], input_shapes)
    # Lexical indices are discrete native values. The portable arithmetic
    # engine stores f32, so admit only an exactly representable index copy;
    # an arbitrary native u64 may never be silently rounded into a token.
    for name in ("tokens", "labels", "phones"):
        if name in builder.inputs:
            builder.inputs[name]["conversion"] = {
                "from": ["int8", "uint8", "int16", "uint16", "int32", "uint32", "int64", "uint64",
                         "|i1", "|u1", "<i2", ">i2", "<u2", ">u2", "<i4", ">i4", "<u4", ">u4", "<i8", ">i8", "<u8", ">u8"],
                "to": "f32", "rounding": "exact", "purpose": "lossless-integer-index"}
    # These are explicit derived conditioning copies consumed by f32 learned
    # operators. Original physical waveform values remain independently held
    # by the source file/native construction; this is never an authority cast.
    if entry in ("codec.encode","voice.alignment","voice.transcription.context","creator.source.image","creator.source.audio","creator.source.video") and "media" in builder.inputs:
        builder.inputs["media"]["conversion"]={"from":["float64","<f8",">f8"],"to":"f32","rounding":"nearest-even","purpose":"derived-conditioning"}
    if entry == "intent":
        result = {"context": intent(builder, "tokens", spec)}
    elif entry == "native.construction":
        result = construction_context(builder, spec)
    elif entry in ("creator.source.image", "creator.source.audio", "creator.source.video"):
        if spec.profile != "E09":
            raise OwnedFault("incompatible_profile", "Owned source observation parameters belong to File Creator")
        modality = entry.rsplit(".", 1)[1]
        dimensions = {"image":2,"audio":1,"video":3}[modality]
        channels = spec.source_audio_channels if modality == "audio" else spec.input_channels
        if len(input_shapes["media"]) != dimensions+2 or input_shapes["media"][1] != channels:
            raise OwnedFault("invalid_program", "Actual source media channels/rank differ from the acquired observation topology")
        state = "media"
        for index in range(len(spec.codec_widths)):
            state = builder.convolution(state, f"{modality}_source.stages.{index}.0", stride=2, padding=1)
            state = builder.residual(state, f"{modality}_source.stages.{index}.1")
        state = builder.convolution(state, f"{modality}_source.project")
        batch, width, *extent = builder.shapes[state]
        state = builder.transpose(builder.reshape(state, (batch, width, math.prod(extent))), (0,2,1))
        result = {"context":builder.position(state, extent)}
    elif entry == "visual.edit-localization":
        batch,channels,height,width=input_shapes["image"]
        factor=2**len(spec.codec_widths)
        state=builder.pad("image",(batch,channels,height+(-height)%factor,width+(-width)%factor))
        skips=[]
        for i in range(len(spec.codec_widths)):
            state=builder.convolution(state,f"edit.encoder.{i}.0",stride=2,padding=1)
            state=builder.residual(state,f"edit.encoder.{i}.1");skips.append(state)
        state=builder.convolution(state,"edit.project")
        shape=builder.shapes[state]
        state=builder.transpose(builder.reshape(state,(batch,spec.width,shape[2]*shape[3])),(0,2,1))
        state=builder.position(state,shape[2:])
        for i in range(spec.depth):
            block=f"edit.blocks.{i}"
            normalized=builder.rms(state,block+".norms.0")
            state=builder.binary("add",state,builder.attention(normalized,normalized,block+".self_attention",spec.heads))
            state=builder.binary("add",state,builder.attention(builder.rms(state,block+".norms.1"),"native",block+".native_attention",spec.heads,
                mask="native_mask" if "native_mask" in input_shapes else None))
            state=builder.binary("add",state,builder.feed_forward(builder.rms(state,block+".norms.2"),block+".ff"))
        state=builder.reshape(builder.transpose(builder.rms(state,"edit.norm"),(0,2,1)),shape)
        state=builder.convolution(state,"edit.restore")
        for i in reversed(range(len(skips))):
            state=builder.residual(builder.binary("add",state,skips[i]),f"edit.decode.{i}")
            state=builder.convolution(state,f"edit.up.{i}",stride=2,padding=1,transpose=True)
        logits=builder.slice(state,(0,0,0,0),(batch,1,height,width))
        result={"logits":logits,"probability":builder.unary("sigmoid",logits)}
    elif entry == "codec.encode":
        result = {"latent": codec_encode(builder, "media", spec, root,temporal_levels)}
    elif entry == "codec.decode":
        result = {"media": codec_decode(builder, "latent", spec, root, output_extent,temporal_levels)}
    elif entry == "media.velocity":
        result = {"velocity": media_velocity(builder, "state", "time", "native", spec, root,
            "source" if "source" in input_shapes else None, "native_mask" if "native_mask" in input_shapes else None,temporal_attention=temporal_levels is not None)}
    elif entry == "source.animation":
        batch, channels, height, width = input_shapes["media"]
        frames = output_extent[0]
        expanded = builder.reshape("media", (batch, channels, 1, height, width))
        if 'next' in input_shapes:
            if frames<3 or input_shapes['next']!=input_shapes['media']:
                raise OwnedFault("invalid_animation_prefix", "Two exact known opening frames required")
            following=builder.reshape('next',(batch,channels,1,height,width))
            held=builder.node('expand',(following,),(batch,channels,frames-1,height,width),shape=[batch,channels,frames-1,height,width])
            expanded=builder.concatenate((expanded,held),2)
        else:
            expanded = builder.node("expand", (expanded,), (batch, channels, frames, height, width), shape=[batch, channels, frames, height, width])
        result = {"latent": codec_encode(builder, expanded, spec, root,temporal_levels)}
    elif entry == "realistic.source.context":
        latent = codec_encode(builder, "media", spec)
        batch, channels, *extent = builder.shapes[latent]
        fields = builder.transpose(builder.reshape(latent, (batch, channels, math.prod(extent))), (0,2,1))
        result = {"context": builder.linear(fields, "radiance_source_context")}
    elif entry == "animation.source.context":
        batch, channels, height, width = input_shapes["media"]
        image = builder.reshape("media", (batch, channels, 1, height, width))
        latent = codec_encode(builder, image, spec,temporal_levels=temporal_levels)
        batch, channels, *extent = builder.shapes[latent]
        fields = builder.transpose(builder.reshape(latent, (batch, channels, math.prod(extent))), (0, 2, 1))
        result = {"context": builder.linear(fields, "artwork_source_context")}
    elif entry in ("geometry.reference-context","geometry.depth-context"):
        stem="reference" if entry=="geometry.reference-context" else "depth"
        state="media"
        for i in range(len(spec.codec_widths)):
            state=builder.convolution(state,f"{stem}_stages.{i}.0",stride=2,padding=1)
            state=builder.residual(state,f"{stem}_stages.{i}.1")
        state=builder.convolution(state,stem+"_projection")
        batch,channels,height,width=builder.shapes[state]
        state=builder.transpose(builder.reshape(state,(batch,channels,height*width)),(0,2,1))
        encoded=[]
        for y in range(height):
            for x in range(width):
                for channel in range(channels):
                    scale=math.exp(-math.log(10000.)*(channel//2*2)/channels)
                    trig=math.sin if channel%2==0 else math.cos
                    encoded.append((trig(y*scale)+trig(x*scale))/math.sqrt(2.))
        position=builder.constant((1,height*width,channels),encoded)
        result={"context":builder.binary("add",state,position)}
    elif entry in ("voice.alignment", "voice.transcription.context"):
        state = "media"
        for i in range(len(spec.codec_widths)):
            state = builder.unary("silu", builder.convolution(state, f"alignment_features.{i*2}", stride=4, padding=4))
        state = builder.transpose(state, (0, 2, 1))
        result = {"logits": builder.linear(state, "alignment_logits")} if entry == "voice.alignment" else {
            "context": builder.linear(state, "transcription_context")}
    elif entry in ("sound.context", "sequence.context"):
        member = "structure" if entry == "sound.context" else root
        hidden = sequence_hidden(builder, "tokens", "native", spec, member,
                                 native_mask="native_mask" if "native_mask" in input_shapes else None)
        projected = builder.linear(hidden, "score_context" if entry == "sound.context" else prefix(member, "state_projection"), bias=entry == "sound.context")
        context = builder.concatenate(("native", projected), 1)
        token_valid = builder.binary("not_equal", "tokens", scalar=0)
        token_mask = builder.reshape(token_valid, (input_shapes["tokens"][0], 1, 1, input_shapes["tokens"][1]))
        mask = "native_mask" if "native_mask" in input_shapes else builder.constant((input_shapes["native"][0], 1, 1, input_shapes["native"][1]), [1] * (input_shapes["native"][0] * input_shapes["native"][1]))
        result = {"context": context, "mask": builder.concatenate((mask, token_mask), 3)}
    elif entry == "voice.context":
        batch, length, _ = input_shapes["acoustic"]
        duration = builder.reshape(builder.unary("log", "duration"), (batch, length, 1))
        hz = builder.reshape(builder.unary("log", builder.unary("clamp", "hz", min=1, max=3.402823466e38)), (batch, length, 1))
        voiced = builder.reshape("voiced", (batch, length, 1))
        controls = builder.concatenate((duration, hz, voiced), 2)
        acoustic = builder.binary("add", builder.binary("add", "acoustic", builder.linear("identity", "identity_controls")),
                                  builder.linear(controls, "performance_controls"))
        timeline = builder.concatenate((builder.reshape("start", (batch, length, 1)), builder.reshape("end", (batch, length, 1))), 2)
        acoustic = builder.binary("add", acoustic, builder.linear(timeline, "timeline_controls"))
        registers = builder.node("softmax", ("register_logits",), input_shapes["register_logits"], axis=2)
        expressive = builder.concatenate((builder.reshape("effort", (batch, length, 1)), registers), 2)
        acoustic = builder.binary("add", acoustic, builder.linear(expressive, "expression_controls"))
        context = builder.concatenate(("native", acoustic), 1)
        result = {"context": context, "mask": builder.concatenate(("native_mask", "phone_mask"), 3)}
    elif entry == "perception.context":
        result = {"context": builder.concatenate(("native", builder.linear("features", "evidence_context")), 1)}
    elif entry == "geometry.material-context":
        result = {"context": builder.concatenate(("native", builder.linear("material", "material_context")), 1)}
    elif entry == "writing.entailment":
        state=sequence_hidden(builder,"tokens","native",spec,"entailment",False,"native_mask" if "native_mask" in input_shapes else None)
        batch,capacity=input_shapes["tokens"]
        valid=builder.binary("not_equal","tokens",scalar=0)
        row=builder.reshape(valid,(batch,1,capacity))
        pooled=builder.batch_matmul(row,state)
        count=builder.batch_matmul(row,builder.constant((batch,capacity,1),[1]*(batch*capacity)))
        count=builder.unary("clamp",count,min=1,max=capacity)
        pooled=builder.reshape(builder.binary("div",pooled,count),(batch,spec.width))
        result={"logits":builder.linear(pooled,"statement_truth")}
    elif entry in ("sequence", "geometry", "creator", "voice.performance"):
        default = {"geometry": "program", "creator": "program", "voice.performance": "linguistic"}.get(entry, root)
        state = sequence_hidden(builder, "tokens", "native", spec, default, entry != "voice.performance", "native_mask" if "native_mask" in input_shapes else None)
        if entry == "sequence":
            result = {"logits": builder.linear(state, prefix(default, "logits"), False)}
        elif entry == "geometry":
            result = {"logits": builder.linear(state, "program.logits", False),
                      **{name: builder.linear(state, name) for name in ("coordinates", "normals", "uv", "material", "joint")}}
            result["normals"] = builder.node("unit_norm", (result["normals"],), builder.shapes[result["normals"]], epsilon=1e-12)
            if "vertices" in input_shapes:
                encoded = builder.linear(builder.unary("silu", builder.linear("vertices", "vertex_encoding.0")), "vertex_encoding.2")
                query = builder.linear(state, "pointer_query", False)
                b, length, _ = builder.shapes[query]
                query = builder.reshape(query, (b, length*3, spec.width))
                pointers = builder.batch_matmul(query, builder.transpose(encoded, (0, 2, 1)))
                pointers = builder.binary("div", pointers, scalar=math.sqrt(spec.width))
                result["vertex_pointer"] = builder.reshape(pointers, (b, length, 3, input_shapes["vertices"][1]))
            if "joints" in input_shapes:
                encoded = builder.linear(builder.unary("silu", builder.linear("joints", "vertex_encoding.0")), "vertex_encoding.2")
                weights = builder.batch_matmul(builder.linear(state, "skin_query", False), builder.transpose(encoded, (0, 2, 1)))
                result["skin_weights"] = builder.node("softmax", (weights,), builder.shapes[weights], axis=2)
                parents = builder.batch_matmul(builder.linear(state, "joint_parent", False), builder.transpose(encoded, (0, 2, 1)))
                result["joint_parent_pointer"] = builder.binary("div", parents, scalar=math.sqrt(spec.width))
        elif entry == "creator":
            result = {"logits": builder.linear(state, "program.logits", False), "obligations": builder.linear(state, "obligation"),
                      "family": builder.linear(state, "family"), "resource_prediction": builder.unary("softplus", builder.linear(state, "cost")),
                      "parameters": builder.linear(state, "parameter")}
        else:
            b, length, _ = builder.shapes[state]
            # A bound score owns its exact duration and pitch center.
            # Do not enroll disconnected predictor slots for overridden
            # measurements: graph admission rejects unreachable parameters.
            if "note_frames" in input_shapes:
                duration = builder.reshape("note_frames", (b, length, 1))
            else:
                duration = builder.binary("add", builder.unary("softplus", builder.linear(state, "duration")), scalar=1)
            pitch = builder.linear(state, "pitch")
            if "note_hz" in input_shapes:
                deviation = builder.unary("tanh", builder.linear(state, "note_pitch_delta"))
                deviation = builder.unary("exp", builder.binary("mul", deviation, scalar=math.log(2) / 12))
                hz = builder.binary("mul", builder.reshape("note_hz", (b, length, 1)), deviation)
            else:
                hz = builder.slice(pitch, (0, 0, 0), (b, length, 1))
                hz = builder.unary("exp", builder.unary("clamp", hz, min=math.log(30), max=math.log(4000)))
            voiced = builder.unary("sigmoid", builder.slice(pitch, (0, 0, 1), (b, length, 1)))
            result = {"duration": builder.reshape(duration, (b, length)), "hz": builder.reshape(hz, (b, length)),
                      "voiced": builder.reshape(voiced, (b, length)), "acoustic": builder.linear(state, "acoustic"),
                      "effort": builder.reshape(builder.unary("sigmoid", builder.linear(state, "effort")), (b, length)),
                      "register_logits": builder.linear(state, "register")}
    elif entry == "perception":
        result = perception(builder, "image", "native", spec)
    else:
        raise OwnedFault("unsupported_contract", "Unknown native owned model entry", entry=entry)
    program = builder.finish(result)
    program["owned_architecture"] = digest(manifest["architecture"])
    program["entry"] = entry
    return program


def lower_decoder(manifest, schema, policy, tokenizer, *, token_capacity, context_capacity, sequence_root="", schema_input=None, encode_context=True):
    """Materialized native encoder + constrained language/structure decoder.

    Capacities are explicit admitted resource profiles. The native kernel returns
    incomplete/exhausted if actual context does not fit, never drops bindings.
    """
    spec = Architecture.from_record(manifest["architecture"])
    if token_capacity <= 0 or context_capacity <= 0:
        raise OwnedFault("invalid_program", "Native decode capacities")
    if tokenizer.vocabulary > spec.vocabulary or spec.vocabulary > 16_777_216:
        raise OwnedFault("invalid_program", "Owned tokenizer and exact native token-index range differ")
    encoder = lower(manifest, "intent", {"tokens": [1, context_capacity]})
    forward = lower(manifest, "sequence", {"tokens": [1, token_capacity],
        "native": [1, context_capacity, spec.context_width], "native_mask": [1, 1, 1, context_capacity]}, root=sequence_root)
    result = {"version": 1, "origin": "asterion-developed", "forward": forward, "encoder": encoder,
            "schema": schema, "policy": policy, "token_input": "tokens", "logits_output": "logits",
            "numerical_policy": "strict-reference-v1",
            "context_inputs": {"native": "context_tensor", "native_mask": "context_mask"},
            "context_encode": {"input": "captured_context", "token_input": "tokens", "output": "context",
                               "native_port": "context_tensor", "mask_port": "context_mask"},
            "tokenizer": {"bos": tokenizer.BOS, "eos": tokenizer.EOS, "pad": tokenizer.PAD,
                          "byte_offset": tokenizer.BYTE_OFFSET, "merges": list(tokenizer.merges),
                          "pieces": {str(k): list(v) for k, v in tokenizer.pieces.items()}}}
    if schema_input is not None:
        result["schema_input"] = schema_input
    if not encode_context:
        result.pop("encoder")
        result.pop("context_encode")
    return result


def lower_context(manifest, tokenizer, *, context_capacity, input_name="text", text_only=True):
    spec = Architecture.from_record(manifest["architecture"])
    if tokenizer.vocabulary > spec.vocabulary or context_capacity <= 0:
        raise OwnedFault("invalid_program", "Owned context tokenizer/capacity")
    return {"version": 1, "origin": "asterion-developed", "numerical_policy": "strict-reference-v1",
            "encoder": lower(manifest, "intent", {"tokens": [1, context_capacity]}),
            "context_encode": {"input": input_name, "token_input": "tokens", "output": "context", "textOnly": text_only},
            "tokenizer": {"bos": tokenizer.BOS, "eos": tokenizer.EOS, "pad": tokenizer.PAD,
                          "byte_offset": tokenizer.BYTE_OFFSET, "merges": list(tokenizer.merges),
                          "pieces": {str(k): list(v) for k, v in tokenizer.pieces.items()}}}


def lower_tokenizer(manifest,tokenizer,*,token_capacity,input_name="captured",text_only=False):
    spec=Architecture.from_record(manifest["architecture"])
    if tokenizer.vocabulary>spec.vocabulary or type(token_capacity) is not int or token_capacity<=0:
        raise OwnedFault("invalid_program","Owned native tokenizer extent/vocabulary differs")
    return {"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1","encode_only":True,
        "token_capacity":token_capacity,"context_encode":{"input":input_name,"textOnly":text_only},
        "tokenizer":{"bos":tokenizer.BOS,"eos":tokenizer.EOS,"pad":tokenizer.PAD,"byte_offset":tokenizer.BYTE_OFFSET,
            "merges":list(tokenizer.merges),"pieces":{str(k):list(v) for k,v in tokenizer.pieces.items()}}}


def lower_flow(manifest, input_shapes, *, steps, maximum_steps, root=""):
    """Bind the actual learned field and integration schedule to the owning file."""
    if type(steps) is not int or type(maximum_steps) is not int or not 1 <= steps <= maximum_steps:
        raise OwnedFault("invalid_program", "Owned flow integration schedule")
    field = lower(manifest, "media.velocity", input_shapes, root=root)
    return {"version": 1, "origin": "asterion-developed", "numerical_policy": "strict-reference-v1",
            "owned_architecture": digest(manifest["architecture"]), "field": field,
            "integration": {"state": "state", "time": "time", "timeShape": input_shapes["time"],
                            "velocity": "velocity", "output": "state", "steps": steps,
                            "maximumSteps": maximum_steps, "method": "heun"}}
