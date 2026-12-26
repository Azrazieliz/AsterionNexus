from copy import deepcopy
from asterion.knowledge_theme_physical import enroll, POLICY, solved_reference
from asterion.knowledge_providers import C, I, R, Program


def physical():
    return {'schema':'asterion.theme-radiometric-scene/1',
        'scene':{'lengthUnit':'m','spectralUnit':'per-nm','triangles':[],
            'materials':[{'kind':'diffuse','roughness':.25,'albedo':[.4,.5],'emissionRadiance':[0.,0.]}],
            'media':[],'pointLights':[{'position':[1.,2.,3.],'spectralIntensity':[1.,2.]}],'environmentRadiance':[.3,.5]},
        'camera':{'lengthUnit':'m','projection':'thin-lens','position':[0,0,0],'target':[0,0,-1],'up':[0,1,0],
            'focalLength':.05,'sensorWidth':.036,'sensorHeight':.024,'focusDistance':2.,'apertureRadius':0.},
        'transport':{'schema':'asterion.transport/1','numericPolicy':'strict-reference-v1','wavelengthsNm':[450,550],
            'quadratureWeightsNm':[1.,1.],'sensorResponse':[[1.,0.,0.],[0.,1.,0.]]},
        'display':{'encoding':'sRGB','exposure':1.,'toneMapping':'linear'}}


def test_exact_authored_version_controls_only():
    old={'identity':{'title':'Unmodified existing Theme'},'construction':{'already':'owned'}}
    t={'versions':{'old':old}}
    retained=deepcopy(t)
    assert not enroll(t,'old',old,'owner') and t==retained
    v={'identity':{'title':'Study'},'construction':{'already':'owned'},'physicalScene':physical()}
    t['versions']['new']=v
    authored=deepcopy(v['physicalScene']);construction=deepcopy(v['construction'])
    assert enroll(t,'new',v,'owner') and v['physicalSceneEditing']==POLICY
    assert v['physicalScene']==authored and v['construction']==construction and old==retained['versions']['old']
    edits=t['editableFields'];assert len(edits)==16
    assert edits['physical/new/scene/pointLights/0/position']['schema']['maxItems']==3
    assert edits['physical/new/scene/materials/0/albedo']['schema']['maxItems']==2
    assert edits['physical/new/camera/focalLength']['schema']['exclusiveMinimum']==0
    assert all(r['authority']=='owner' and r['pointer'].startswith('/versions/new/physicalScene/') and r['projectionOnly'] for r in edits.values())
    assert not any('transport' in r['pointer'] or 'triangles' in r['pointer'] for r in edits.values())


def test_source_expression_reads_live_reference_without_embedded_copy():
    # Native program retained in the actual K03 construction source uses a
    # version lookup, never a compiled static duplicate of editable optics.
    term=solved_reference(I('/solution'),I('/version'))
    assert '/physicalScene' in repr(term) and 'authored-version-reference-not-solved-geometry' in repr(term)
    assert 'wavelengthsNm' not in repr(term)


# Actual native VM regression when an independently built library is supplied.
def native_probe():
    from test_theme_native_inputs import NativeThemeInputTests
    fixture=NativeThemeInputTests(); fixture.setUp()
    try:
        version={'physicalSceneEditing':POLICY,'physicalScene':physical()}
        solution={'native':{'ownedGeometry':{'point':[1,2,3]}},'state':'native-hard-obligations-satisfied'}
        edited=deepcopy(version);edited['physicalScene']['camera']['focalLength']=.12
        conflict=deepcopy(solution);conflict['native']['physicalScene']=version['physicalScene']
        result=fixture.invoke(Program(R(result=R(original=solved_reference(I('/solution'),I('/version')),
            revised=solved_reference(I('/solution'),I('/edited')),
            conflict={'op':'attempt','value':solved_reference(I('/conflict'),I('/edited'))}))),
            inputs={'solution':solution,'version':version,'edited':edited,'conflict':conflict})
        first=result['original'];second=result['revised']
        assert first['native']['physicalScene']==version['physicalScene'] and first['native']['ownedGeometry']==solution['native']['ownedGeometry']
        assert second['native']['physicalScene']==edited['physicalScene'] and second['native']['ownedGeometry']==solution['native']['ownedGeometry']
        assert first['physicalReferenceRole']=='authored-version-reference-not-solved-geometry'
        assert result['conflict']['accepted'] is False
    finally: fixture.doCleanups()
