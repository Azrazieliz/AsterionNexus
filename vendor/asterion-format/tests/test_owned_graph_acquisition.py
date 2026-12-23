"""Future numerical/acquisition checks; no test in this file has been run."""
from copy import deepcopy
import math

import pytest
import torch

from asterion.knowledge_providers import ordinary_contract
from asterion.owned.contracts import OwnedFault
from asterion.owned.graph_contract import GraphArchitecture, infer_node, validate_graph
from asterion.owned.graph_training import GraphModel, _primitive, validate_acquisition_plan


@pytest.mark.parametrize("profile", ["E01", "E02"])
def test_visual_locality_supervises_learned_edit_flow_not_an_identity_codec(profile):
    from types import SimpleNamespace
    from asterion.owned.training import TrainingPlan, loss_for

    class IdentityCodec:
        def encode(self, media):
            return media

        def decode(self, latent, extent):
            assert list(latent.shape[2:]) == list(extent)
            return latent

    class ControlledFlow(torch.nn.Module):
        def __init__(self):
            super().__init__()
            self.spec = SimpleNamespace(profile=profile)
            self.dimensions = 2
            self.codec = IdentityCodec()
            self.velocity = torch.nn.Parameter(torch.tensor(10.0))

        def forward(self, state, time, native, *, source, native_mask):
            assert source is not None and source.shape == state.shape
            return source + self.velocity

    model = ControlledFlow()
    plan = TrainingPlan("flow", steps=1, seed=7, learning_rate=0.01, codec_weight=0.0, locality_weight=2.0)
    original = torch.zeros(1, 3, 2, 2)
    target = original.clone()
    target[:, :, 1, 1] = 0.4
    protected = torch.tensor([[[[1.0, 0.0], [0.0, 0.0]]]])
    sample = {"media": target, "source": original, "native": torch.zeros(1, 1, 1)}

    def compute(extra):
        return loss_for(model, {**sample, **extra}, plan, torch.Generator().manual_seed(7))

    locality = compute({"protected": protected}) - compute({})
    assert locality.item() > 0
    (gradient,) = torch.autograd.grad(locality, model.velocity)
    assert torch.isfinite(gradient) and gradient.item() > 0
    torch.testing.assert_close(compute({"protected": protected}), compute({"protected": protected.expand_as(target)}))
    conflicting = target.clone()
    conflicting[:, :, 0, 0] = 0.1
    with pytest.raises(OwnedFault, match="changes protected original"):
        compute({"protected": protected, "media": conflicting})


LIMITS = {"maximum_nodes": 128, "maximum_parameters": 32, "maximum_tensor_elements": 4096, "maximum_total_elements": 16384}


def graph():
    return {"version":1,"origin":"asterion-developed","inputs":{"source":{"shape":[1,2],"dtype":"f32le"}},
        "parameters":{"owned.weight":{"shape":[2,2]},"owned.bias":{"shape":[2]}},
        "nodes":[{"id":"affine","op":"linear","inputs":["source","owned.weight","owned.bias"],"shape":[1,2],"attrs":{}},
                 {"id":"output","op":"tanh","inputs":["affine"],"shape":[1,2],"attrs":{}}],
        "outputs":{"native":"output"}}


def architecture():
    program=graph()
    return GraphArchitecture("K04",{"deform":program},
        {name:{"shape":row["shape"],"dtype":"f32le","trainable":True,"initializer":{"kind":"normal","mean":0.0,"standard_deviation":0.2}}
            for name,row in program["parameters"].items()},
        {"deform":ordinary_contract("style","deform",["source"],["native"])},
        {"namespace":"1780be6b-ecc4-40df-a5dd-647495b2fd2b","revision":"actual-test-source","operation":"propose"},LIMITS)


def test_native_shape_typing_rejects_claimed_shape_forward_edges_and_dead_parameters():
    original=graph()
    assert validate_graph(original,**LIMITS)["output_dependencies"]=={"native":["owned.bias","owned.weight"]}
    for mutation in ("shape","forward","unused"):
        candidate=deepcopy(original)
        if mutation=="shape":candidate["nodes"][0]["shape"]=[2,1]
        elif mutation=="forward":candidate["nodes"][0]["inputs"][0]="output"
        else:candidate["parameters"]["untrained"]={"shape":[1]}
        with pytest.raises(OwnedFault):validate_graph(candidate,**LIMITS)


def test_graph_model_owns_real_parameters_and_differentiable_actual_operations():
    model=GraphModel(architecture(),seed=729)
    with torch.no_grad():
        model.native_state()["owned.weight"].copy_(torch.tensor([[2.0,-1.0],[0.5,3.0]]))
        model.native_state()["owned.bias"].copy_(torch.tensor([0.25,-0.5]))
    source=torch.tensor([[0.5,-0.25]],requires_grad=True)
    result=model("deform",{"source":source})["native"]
    expected=torch.tensor([[math.tanh(1.5),math.tanh(-1.0)]])
    torch.testing.assert_close(result,expected,rtol=0,atol=2e-7)
    result.sum().backward()
    assert all(value.grad is not None and torch.isfinite(value.grad).all() for value in model.parameters())
    assert set(model.state_dict())=={"owned.weight","owned.bias"}
    assert source.grad is not None and source.grad.abs().sum()>0


def test_attention_all_masked_queries_are_actual_zero_without_nonfinite_gradients():
    q=torch.tensor([[[1.,2.],[3.,-1.]]],requires_grad=True)
    k=torch.tensor([[[2.,0.],[-1.,4.]]],requires_grad=True)
    v=torch.tensor([[[1.,-2.],[2.,5.]]],requires_grad=True)
    mask=torch.tensor([[[[0.,0.],[1.,0.]]]])
    result=_primitive("attention",[q,k,v,mask],{"heads":1,"causal":False},device="cpu")
    torch.testing.assert_close(result,torch.tensor([[[0.,0.],[1.,-2.]]]),rtol=0,atol=0)
    result.sum().backward()
    assert all(torch.isfinite(value.grad).all() for value in (q,k,v))


def test_padding_and_threshold_retain_actual_native_edge_semantics():
    source=torch.tensor([[1.,2.,3.]],requires_grad=True)
    result=_primitive("pad",[source],{"shape":[2,3],"start":[1,1]},device="cpu")
    torch.testing.assert_close(result,torch.tensor([[0.,0.,0.],[0.,1.,2.]]),rtol=0,atol=0)
    result.sum().backward()
    torch.testing.assert_close(source.grad,torch.tensor([[1.,1.,0.]]),rtol=0,atol=0)
    mask=_primitive("threshold_mask",[torch.tensor([[[[-2.,-1.]],[[0.,-1.]]]])],{"prefix":1},device="cpu")
    torch.testing.assert_close(mask,torch.tensor([[[[1.,1.,1.],[1.,1.,0.]]]]),rtol=0,atol=0)


def test_native_convolution_type_algebra_uses_actual_padding_and_transpose_extent():
    assert infer_node("conv",[(1,3,7,9),(5,3,3,3),(5,)],{"stride":[2,2],"padding":[1,1]})==(1,5,4,5)
    assert infer_node("conv_transpose",[(1,3,4),(3,2,5)],{"stride":[2],"padding":[1]})==(1,2,9)
    with pytest.raises(OwnedFault):infer_node("conv",[(1,3,7),(2,4,3)],{"stride":[1],"padding":[0]})


def test_new_acquisition_requires_every_trainable_path_and_actual_native_contracts():
    current=architecture()
    plan={"seed":0,"steps":20,"learning_rate":0.01,"weight_decay":0.,"gradient_clip":1.,"checkpoint_every":10,
        "device":"cpu","maximum_sample_bytes":4096,"stages":[{"entry":"deform","inputs":{"source":"observed"},
        "objectives":[{"kind":"mse","output":"native","target":"expected","weight":1.}],"corpus":"frozen-evidence-corpus","weight":1}]}
    assert len(validate_acquisition_plan(current,plan))==64
    changed=current.record();changed["boundaries"]["deform"]["effects"]=["ungranted-canonical-edit"]
    with pytest.raises(OwnedFault):GraphArchitecture.from_record(changed)
    changed=deepcopy(plan);changed["stages"][0]["objectives"][0]["output"]="imaginary"
    with pytest.raises(OwnedFault):validate_acquisition_plan(current,changed)


def test_random_or_constant_unacquired_parameters_cannot_be_frozen_as_intelligence():
    value=architecture().record()
    value["parameters"]["owned.weight"]["trainable"]=False
    with pytest.raises(OwnedFault):GraphArchitecture.from_record(value)
