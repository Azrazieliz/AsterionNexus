"""Focused numerical fixtures for the actual E01/E02 packed detail topology.

The small numpy interpreter checks the exact emitted tensor permutation and
neutral/learnable residual path. It is not a production image-quality test.
"""
import numpy as np
from asterion.owned import artwork_detail_packing as detail, portable
from asterion.owned.synthesis_native import artwork_corpus_template
from asterion.owned.tokenization import ByteTokenizer

LIMITS={"maximum_nodes":15000,"maximum_parameters":12000,"maximum_tensor_elements":64<<20,"maximum_total_elements":512<<20}


def run(graph,media,parameters=None):
    values={"media":media,**(parameters or {})}
    for node in graph["nodes"]:
        args=[values[k] for k in node["inputs"]];operation=node["op"];attrs=node["attrs"]
        x=args[0]
        if operation=="reshape": result=x.reshape(attrs["shape"])
        elif operation=="transpose":result=x.transpose(attrs["permutation"])
        elif operation=="pad":
            result=np.zeros(attrs["shape"],dtype=np.float32)
            result[tuple(slice(start,start+size) for start,size in zip(attrs["start"],x.shape))]=x
        elif operation=="slice":result=x[tuple(slice(start,start+size) for start,size in zip(attrs["start"],attrs["shape"]))]
        elif operation=="add":result=x.astype(np.float64)+args[1].astype(np.float64)
        elif operation=="mul":result=x.astype(np.float64)*(args[1].astype(np.float64) if len(args)==2 else attrs["scalar"])
        elif operation=="concat":result=np.concatenate(args,axis=attrs["axis"])
        elif operation=="sub":result=x.astype(np.float64)-args[1].astype(np.float64)
        elif operation=="silu":result=x.astype(np.float64)/(1+np.exp(-x.astype(np.float64)))
        elif operation=="conv":
            assert attrs["stride"]==[1,1]
            weight,bias=args[1:];pad=attrs["padding"]
            padded=np.pad(x,((0,0),(0,0),(pad[0],pad[0]),(pad[1],pad[1])))
            window=np.lib.stride_tricks.sliding_window_view(padded,weight.shape[2:],axis=(2,3))
            result=np.einsum('bihwkl,oikl->bohw',window.astype(np.float64),weight.astype(np.float64))+bias.astype(np.float64)[None,:,None,None]
        else:raise AssertionError(operation)
        values[node["id"]]=result.astype(np.float32)
        assert list(result.shape)==node["shape"]
    return {key:values[node] for key,node in graph["outputs"].items()}


def test_exact_multiscale_pack_preserves_every_original_code_and_odd_edges():
    for factor in (2,4,8):
        for c,h,w in ((3,17,19),(4,16,24),(4,21,23)):
            builder=portable.ProgramBuilder({}, {"media":[1,c,h,w]})
            packed=detail.space_to_depth(builder,"media",factor)
            restored=detail.depth_to_space(builder,packed,factor,[h,w])
            graph=builder.finish({"packed":packed,"media":restored})
            original=np.arange(c*h*w,dtype=np.float32).reshape(1,c,h,w)/255
            original.flat[0]=np.float32(-0.0)
            outputs=run(graph,original)
            assert outputs["packed"].shape==(1,c*factor*factor,(h+factor-1)//factor,(w+factor-1)//factor)
            np.testing.assert_array_equal(outputs["media"].view(np.uint32),original.view(np.uint32))


def test_neutral_residual_specialist_has_actual_same_original_numeric_learning_signal():
    selected={"schema":detail.SCHEMA,"levels":[{"factor":4,"width":8,"depth":1},{"factor":2,"width":4,"depth":1}],
              "reconstructionWeight":1.0,"residualWeight":.5}
    slots=detail.slots_for(selected,4);graph=detail.build(selected,slots,[1,4,9,13],LIMITS)
    random=np.random.default_rng(42)
    variables={"parameter/"+key:random.normal(0,.1,slot["shape"]).astype(np.float32) for key,slot in slots.items()}
    table={"parameter/"+key:{"shape":slot["shape"],"initializer":{"kind":"normal"}} for key,slot in slots.items()}
    detail.neutralize(table,selected)
    for key,descriptor in table.items():
        if descriptor["initializer"]["kind"]=="constant":variables[key].fill(0)
    # Actual degraded input and an original-observation residual, not caller
    # latent coordinates. The finer packed phase (channel 0, offset 0,0)
    # corresponds exactly to the supervised even-even source samples.
    degraded=np.full((1,4,9,13),.125,dtype=np.float32)
    target=degraded.copy();target[:,0,::2,::2]+=.08;residual=target-degraded
    valid=np.ones_like(target);valid[:,:,8,12]=0
    before=run(graph,degraded,variables)
    np.testing.assert_array_equal(before["media"],degraded)
    np.testing.assert_array_equal(before["residual"],np.zeros_like(degraded))
    def loss(out):
        return ((np.abs(out["media"]-target)+.5*np.abs(out["residual"]-residual))*valid).sum()/valid.sum()
    initial=loss(before)
    variables["parameter/codec.texture_detail.2.out.bias"][0]=.02
    assert loss(run(graph,degraded,variables))<initial
    variables["parameter/codec.texture_detail.2.out.bias"][0]=-.02
    assert loss(run(graph,degraded,variables))>initial


def test_new_seed_specialist_preserves_base_native_programs_and_signed_objectives():
    tokenizer=ByteTokenizer([])
    for derivative in ("E01","E02"):
        expanded=artwork_corpus_template({"architecture_limits":LIMITS},tokenizer,derivative)
        arch=expanded["architecture"]
        profile=dict(arch["source"]["imageProfile"]);packed=profile.pop("artworkDetailPacking")
        key="artwork_corpus_topology" if derivative=="E01" else "realistic_corpus_topology"
        prior=artwork_corpus_template({"architecture_limits":LIMITS,key:{"architecture":arch["source"]["ownedArchitecture"],"imageProfile":profile}},tokenizer,derivative)
        assert prior is not None
        original=prior["architecture"]
        assert all(arch["parameters"][k]==v for k,v in original["parameters"].items())
        for name,graph in original["programs"].items():
            if name!="codec":assert arch["programs"][name]==graph
        expected={"parameter/"+k for k in detail.slots_for(packed,4)}
        assert set(arch["parameters"])-set(original["parameters"])==expected
        assert all(arch["parameters"][k]["initializer"]=={"kind":"constant","value":0} for k in expected if ".out." in k)
        codec=arch["programs"]["codec"];legacy=original["programs"]["codec"]
        assert codec["nodes"][:len(legacy["nodes"])]==legacy["nodes"]
        assert codec["inputs"]==legacy["inputs"]
        objectives={o["output"]:o for o in expanded["stages"][0]["objectives"]}
        assert objectives["packed_texture_reconstruction"]["target"]=="media"
        assert objectives["packed_texture_residual"]["target"]=="texture_residual"
        assert objectives["packed_texture_residual"]["validity"]==objectives["packed_texture_reconstruction"]["validity"]=="texture_valid"
        assert set(codec["outputs"])-set(legacy["outputs"])=={"packed_texture_reconstruction","packed_texture_residual",*("packed_texture_structure_"+str(l["factor"]) for l in packed["levels"])}
        for level in packed["levels"]:
            port="packed_texture_structure_"+str(level["factor"])
            assert objectives[port]==dict(kind="l1",output=port,target=port,validity=port+"_valid",weight=packed["structureWeight"])


def test_local_structure_teacher_has_signed_orientation_and_actual_learned_signal():
    from asterion.owned import artwork_detail_structure as structure
    shape=[1,3,7,9]
    selected={"schema":detail.SCHEMA,"levels":[{"factor":2,"width":4,"depth":1}],
              "reconstructionWeight":1.0,"residualWeight":.5,"structureWeight":.125}
    slots=detail.slots_for(selected,3);source=detail.build(selected,slots,shape,LIMITS)
    from asterion.owned.bootstrap_media import Join
    b=Join(slots,{"media":shape});outputs=b.apply(source,media="media")
    outputs["structure"]=structure.append(b,outputs["media"],2);graph=b.finish(outputs)
    random=np.random.default_rng(42)
    params={"parameter/"+name:random.normal(0,.1,slot["shape"]).astype(np.float32) for name,slot in slots.items()}
    for k in params:
        if ".out." in k:params[k].fill(0)
    # Opposite diagonal orientations have identical marginal dx²/dy², but
    # differ in signed cross covariance; actual texture structure loss detects it.
    yy,xx=np.indices(shape[2:]);base=(.125*(xx-yy)).astype(np.float32)
    image=np.broadcast_to(base,shape).copy()
    reference=np.broadcast_to((.125*(xx+yy)).astype(np.float32),shape).copy()
    builder=portable.ProgramBuilder({},{"media":shape})
    teacher=builder.finish({"structure":structure.append(builder,"media",2)})
    source_features=run(teacher,image)["structure"];target=run(teacher,reference)["structure"]
    np.testing.assert_array_equal(source_features[:,:6],target[:,:6])
    assert np.all(source_features[:,6:9]<0) and np.all(target[:,6:9]>0)
    # A finite difference on a real packed learned output bias changes the
    # source-derived structure loss, even without the ordinary pixel loss.
    target_image=image.copy();target_image[:,0,::2,::2]+=.08
    desired=run(teacher,target_image)["structure"]
    def loss():return np.abs(run(graph,image,params)["structure"]-desired).mean()
    before=loss();params["parameter/codec.texture_detail.2.out.bias"][0]=.02
    assert loss()<before
    params["parameter/codec.texture_detail.2.out.bias"][0]=-.02
    assert loss()>before
