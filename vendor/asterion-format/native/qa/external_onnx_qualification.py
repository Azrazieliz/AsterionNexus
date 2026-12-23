"""Exercise native model storage + optional ONNX CPU execution and hostile contracts.

This small graph is an interoperability fixture, not evidence of a pretrained
vision model. The real model qualification has its own separately pinned receipt.
"""
import hashlib
import json
import re
import subprocess
import sys
import tempfile
from pathlib import Path
import numpy as np
import onnx
from onnx import helper, TensorProto
from asterion.native_model import NativeModel
from asterion.external_onnx import ExternalONNX, _no_external_data

runtime=Path(sys.argv[1]).resolve()

def packaged(directory, identity, model, inputs, outputs):
    binary=directory/f'{identity}.onnx'
    onnx.save(model,binary)
    raw=binary.read_bytes()
    package=directory/f'{identity}.astmodel'
    subprocess.check_output([runtime,'new',package,identity,'model'])
    with NativeModel(runtime,package,edit=True) as rpc:
        state=rpc.ask('author',expected=rpc.initial['revision'],resources=[{'name':'model','path':str(binary)}],objects=[
            {'id':'Weights','type':'core:binary','refs':[],'authority':'fixed','value':{
                'version':1,'resource':'model','byteLength':len(raw),'sha256':hashlib.sha256(raw).hexdigest(),
                'interface':'onnx/model-v1','contract':{'schema':'onnx/1'}}},
            {'id':'Model','type':'model:external','refs':[],'authority':'fixed','value':{
                'version':1,'backend':'onnxruntime/onnx-v1','model':f'{identity}/Weights',
                'inputs':inputs,'outputs':outputs}}])
    return package,state,raw

with tempfile.TemporaryDirectory() as d:
    directory=Path(d)
    binary=directory/'graph.onnx'
    model=helper.make_model(helper.make_graph([
        helper.make_node('Softmax',['pixels'],['features'],axis=-1)],'Interop',
        [helper.make_tensor_value_info('pixels',TensorProto.FLOAT,['batch',4])],
        [helper.make_tensor_value_info('features',TensorProto.FLOAT,['batch',4])]),
        opset_imports=[helper.make_opsetid('',17)],ir_version=8)
    onnx.save(model,binary)
    raw=binary.read_bytes()
    package=directory/'Interop.astmodel'
    subprocess.check_output([runtime,'new',package,'Interop','model'])
    with NativeModel(runtime,package,edit=True) as rpc:
        state=rpc.ask('author',expected=rpc.initial['revision'],resources=[{'name':'model','path':str(binary)}],objects=[
            {'id':'Weights','type':'core:binary','refs':[],'authority':'fixed','value':{
                'version':1,'resource':'model','byteLength':len(raw),'sha256':hashlib.sha256(raw).hexdigest(),
                'interface':'onnx/model-v1','contract':{'schema':'onnx/1'}}},
            {'id':'Model','type':'model:external','refs':[],'authority':'fixed','value':{
                'version':1,'backend':'onnxruntime/onnx-v1','model':'Interop/Weights',
                'inputs':{'pixels':{'interface':'interop/pixels-v1','dtype':'f32le','shape':['batch',4]}},
                'outputs':{'features':{'interface':'interop/features-v1','dtype':'f32le','shape':['batch',4]}}}}])
    backend=ExternalONNX(runtime,package,'Interop/Model')
    values=np.asarray([[1,2,3,4],[-3,0,1,1]],dtype=np.float32)
    inputs={'pixels':{'interface':'interop/pixels-v1','dtype':'f32le','shape':[2,4],'values':values}}
    out,receipt=backend.run(inputs)
    expected=np.exp(values-values.max(axis=-1,keepdims=True));expected/=expected.sum(axis=-1,keepdims=True)
    assert np.max(np.abs(out['features']-expected))<1e-6
    again,repeat=backend.run(inputs)
    assert receipt['outputs']==repeat['outputs']
    assert np.array_equal(out['features'],again['features'])
    for bad in [dict(inputs['pixels'],interface='wrong'),dict(inputs['pixels'],values=values.astype(np.float64)),
                dict(inputs['pixels'],shape=[1,4])]:
        try:backend.run({'pixels':bad})
        except ValueError:pass
        else:raise AssertionError('invalid conditioning accepted')
    tensor=helper.make_tensor('hidden',TensorProto.FLOAT,[1],[0.])
    tensor.data_location=TensorProto.EXTERNAL
    item=tensor.external_data.add();item.key='location';item.value='../ungranted-secret.bin'
    model.graph.initializer.append(tensor)
    try:_no_external_data(model)
    except ValueError:pass
    else:raise AssertionError('external file reference accepted')

    # A true data-dependent operator can violate symbolic metadata. The old
    # session.run path allocated 400,000 output bytes before rejecting shape,
    # despite a 16-byte host I/O grant (8 input bytes + 4 declared output bytes).
    dynamic=helper.make_model(helper.make_graph([
        helper.make_node('ConstantOfShape',['shape'],['result'])],'DynamicExtent',
        [helper.make_tensor_value_info('shape',TensorProto.INT64,['n'])],
        [helper.make_tensor_value_info('result',TensorProto.FLOAT,['n'])]),
        opset_imports=[helper.make_opsetid('',17)],ir_version=8)
    dynamic_path,_,_=packaged(directory,'Dynamic',dynamic,
        {'shape':{'interface':'interop/extent-v1','dtype':'i64le','shape':['n']}},
        {'result':{'interface':'interop/values-v1','dtype':'f32le','shape':['n']}})
    bounded=ExternalONNX(runtime,dynamic_path,'Dynamic/Model',max_io_bytes=16)
    raw_output=bounded.session.run(['result'],{'shape':np.array([100000],dtype=np.int64)})[0]
    assert raw_output.shape==(100000,) and raw_output.nbytes==400000
    del raw_output
    try:
        bounded.run({'shape':{'interface':'interop/extent-v1','dtype':'i64le','shape':[1],
                              'values':np.array([100000],dtype=np.int64)}})
    except RuntimeError as error:
        message=str(error)
        # ORT 1.32 describes the same concrete-buffer rejection differently
        # from 1.23. Require the exact hostile extents and failing operator;
        # an unrelated execution failure must not satisfy this regression.
        assert 'ConstantOfShape' in message and 'OrtValue' in message,message
        old_diagnostic=r'shape verification failed\.\s*Current shape:\s*\{1\}\s*Requested shape:\s*\{100000\}'
        current_diagnostic=r"output OrtValue provided for output 'result'.*?has shape \{1\} but the computed output shape for this run is \{100000\}"
        assert re.search(old_diagnostic,message) or re.search(current_diagnostic,message),message
    else:raise AssertionError('data-dependent output escaped its concrete host buffer')
    good,bounded_receipt=bounded.run({'shape':{'interface':'interop/extent-v1','dtype':'i64le','shape':[1],
                                             'values':np.array([1],dtype=np.int64)}})
    assert good['result'].shape==(1,) and good['result'].nbytes==4
    assert bounded_receipt['inputOutputBytes']==12
    assert bounded_receipt['executionBudget']['inputOutputBytes']==16

    # Rank-zero arrays must not be silently promoted by ascontiguousarray.
    # Reversed graph/contract output order also exercises binding identity.
    scalar=helper.make_model(helper.make_graph([
        helper.make_node('Identity',['x'],['z']),helper.make_node('Neg',['x'],['a'])],
        'Scalars',[helper.make_tensor_value_info('x',TensorProto.FLOAT,[])],
        [helper.make_tensor_value_info('z',TensorProto.FLOAT,[]),
         helper.make_tensor_value_info('a',TensorProto.FLOAT,[])]),
        opset_imports=[helper.make_opsetid('',17)],ir_version=8)
    scalar_path,_,_=packaged(directory,'Scalars',scalar,
        {'x':{'interface':'interop/scalar-v1','dtype':'f32le','shape':[]}},
        {name:{'interface':'interop/scalar-v1','dtype':'f32le','shape':[]} for name in ['a','z']})
    scalar_backend=ExternalONNX(runtime,scalar_path,'Scalars/Model',max_io_bytes=12)
    scalar_out,scalar_receipt=scalar_backend.run({'x':{'interface':'interop/scalar-v1','dtype':'f32le',
        'shape':[],'values':np.array(1.25,dtype=np.float32)}})
    assert scalar_out['a'].shape==() and scalar_out['z'].shape==()
    assert scalar_out['a'].item()==-1.25 and scalar_out['z'].item()==1.25
    assert scalar_receipt['outputs']['a']['shape']==[] and scalar_receipt['inputOutputBytes']==12
    print(json.dumps({'nativeRevision':state['revision'],'modelSha256':hashlib.sha256(raw).hexdigest(),
        'provider':receipt['provider'],'backendVersion':receipt['backendVersion'],'repeatOutputHashes':receipt['outputs'],
        'invalidConditioningRejected':3,'externalTensorPathRejected':True,
        'dynamicOutputBoundBeforeAllocation':{'hostIOBytes':16,'unboundOutputBytes':400000,
            'boundExtentMismatchRejected':True,'subsequentValidIOBytes':bounded_receipt['inputOutputBytes']},
        'rankZeroAndMultipleOutputIdentityPreserved':True,'fixtureOnly':True},indent=2))
