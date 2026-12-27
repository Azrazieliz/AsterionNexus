"""Optional, version-local authored physical reference, never a scene guessed from prose."""
from copy import deepcopy
from math import isfinite
from .knowledge_providers import fail, pointer_segment

SCHEMA = 'asterion.theme-radiometric-scene/1'
POLICY = 'authored-physical-reference/1'


def physical_controls(version, identity, authority):
    """Enroll only present native values. Physical geometry and calibrated
    sensor inputs remain source data; no generated defaults or invented IOR.
    Scene and camera units remain immutable. The attached scene is a reference,
    not a substitute for the Theme's independent constraint solve.
    """
    physical = version.get('physicalScene')
    if physical is None:
        return {}
    def need(ok, what):
        if not ok:
            fail('invalid_authored_physical_reference', what, version=identity)
    need(isinstance(physical, dict) and physical.get('schema') == SCHEMA, 'Actual authored spectral scene schema')
    scene, camera, transport, display = (physical.get(k) for k in ('scene', 'camera', 'transport', 'display'))
    need(all(isinstance(x, dict) for x in (scene, camera, transport, display)), 'Complete authored physical source records')
    need(scene.get('lengthUnit') == 'm' and scene.get('spectralUnit') == 'per-nm' and camera.get('lengthUnit') == 'm' and camera.get('projection') == 'thin-lens', 'Calibrated scene and camera units')
    need(transport.get('schema') == 'asterion.transport/1' and transport.get('numericPolicy') == 'strict-reference-v1', 'Actual spectral transport law')
    need(display.get('encoding') == 'sRGB' and display.get('toneMapping') in ('linear','reinhard'), 'Explicit display law')
    for key in ('triangles','materials','media','pointLights','environmentRadiance'):
        need(isinstance(scene.get(key), list), 'Actual authored ' + key)
    need(all(isinstance(transport.get(k), list) and transport[k] for k in ('wavelengthsNm','quadratureWeightsNm','sensorResponse')), 'Actual authored spectral quadrature and sensor')
    wavelengths = transport['wavelengthsNm']
    need(len(wavelengths) == len(transport['quadratureWeightsNm']) == len(transport['sensorResponse']), 'Matching spectral coordinates and sensor')
    controls = {}
    root = '/versions/' + pointer_segment(identity) + '/physicalScene'
    title = version.get('identity', {}).get('title', identity)
    def numeric(v): return type(v) in (float,int) and isfinite(v)
    def scalar(minimum=None, maximum=None, positive=False):
        out = {'type':'number'}
        if minimum is not None: out['minimum'] = minimum
        if maximum is not None: out['maximum'] = maximum
        if positive: out['exclusiveMinimum'] = 0
        return out
    def field(path, label, value, schema, unit=None):
        # Do not expose missing or inferred values as controls.
        if value is None: return
        controls['physical/' + pointer_segment(identity) + path] = {'pointer':root + path,
            'label':title + ' · ' + label, 'authority':authority, 'schema':schema,
            'effects':['candidate.write'], 'projectionOnly':True, **({'unit':unit} if unit else {})}
    def vector(path,label,value,count,unit=None,minimum=None,maximum=None):
        need(isinstance(value,list) and len(value)==count and all(numeric(v) and (minimum is None or v>=minimum) and (maximum is None or v<=maximum) for v in value), 'Actual authored ' + label)
        field(path,label,value,{'type':'array','minItems':count,'maxItems':count,'items':scalar(minimum,maximum)},unit)
    for key,label in (('position','Camera position'),('target','Camera target'),('up','Camera up direction')):
        vector('/camera/'+key,label,camera.get(key),3,'m' if key!='up' else None)
    for key,label in (('focalLength','Focal length'),('sensorWidth','Sensor width'),('sensorHeight','Sensor height'),('focusDistance','Focus distance'),('apertureRadius','Aperture radius')):
        val=camera.get(key)
        need(numeric(val) and (val>=0 if key=='apertureRadius' else val>0), 'Actual authored '+label)
        field('/camera/'+key,label,val,scalar(0) if key=='apertureRadius' else scalar(positive=True),'m')
    need(numeric(display.get('exposure')) and display['exposure']>0, 'Actual display exposure')
    field('/display/exposure','Display exposure',display['exposure'],scalar(positive=True))
    field('/display/toneMapping','Tone mapping',display['toneMapping'],{'enum':['linear','reinhard']})
    vector('/scene/environmentRadiance','Environment spectral radiance',scene['environmentRadiance'],len(wavelengths),'per-nm',0)
    for index,row in enumerate(scene['pointLights']):
        need(isinstance(row,dict),'Actual point light record')
        vector(f'/scene/pointLights/{index}/position',f'Light {index+1} position',row.get('position'),3,'m')
        vector(f'/scene/pointLights/{index}/spectralIntensity',f'Light {index+1} spectral intensity',row.get('spectralIntensity'),len(wavelengths),'per-nm',0)
    for index,row in enumerate(scene['materials']):
        need(isinstance(row,dict) and row.get('kind') in ('diffuse','conductor','dielectric'),'Actual scattering material')
        roughness=row.get('roughness')
        need(numeric(roughness) and 0<=roughness<=1,'Actual surface roughness')
        field(f'/scene/materials/{index}/roughness',f'Material {index+1} roughness',roughness,scalar(0,1))
        directional=row.get('anisotropicSurface')
        if 'anisotropicSurface' in row:
            need(row['kind'] in ('conductor','dielectric') and isinstance(directional,dict) and set(directional)=={'roughnessAxes','uvSet','rotationRadians'},'Actual directional microfacet law')
            axes=directional['roughnessAxes']
            need(isinstance(axes,list) and len(axes)==2 and all(numeric(v) and 0<v<=1 for v in axes),'Actual positive directional roughness axes')
            need(type(directional['uvSet']) is int and directional['uvSet']>=0 and numeric(directional['rotationRadians']),'Actual UV-frame identity and orientation')
            field(f'/scene/materials/{index}/anisotropicSurface/roughnessAxes',f'Material {index+1} directional roughness U/V',axes,
                {'type':'array','minItems':2,'maxItems':2,'items':scalar(maximum=1,positive=True)})
            field(f'/scene/materials/{index}/anisotropicSurface/rotationRadians',f'Material {index+1} directional highlight orientation',directional['rotationRadians'],scalar(),'rad')

        if 'thinFilm' in row:
            film=row['thinFilm']
            need(row['kind'] in ('conductor','dielectric') and isinstance(film,dict) and set(film)=={'thicknessNm','refractiveIndex'},'Actual transparent dielectric thin film')
            thickness=film['thicknessNm']
            need(numeric(thickness) and thickness>=0,'Actual authored thin film thickness')
            indices=film['refractiveIndex']
            need(isinstance(indices,list) and len(indices)==len(wavelengths) and all(numeric(v) and v>0 for v in indices),'Actual positive film dispersion at source wavelengths')
            field(f'/scene/materials/{index}/thinFilm/thicknessNm',f'Material {index+1} transparent film thickness',thickness,scalar(0),'nm')
            field(f'/scene/materials/{index}/thinFilm/refractiveIndex',f'Material {index+1} transparent film spectral index',indices,
                {'type':'array','minItems':len(wavelengths),'maxItems':len(wavelengths),'items':scalar(positive=True)})
        vector(f'/scene/materials/{index}/albedo',f'Material {index+1} spectral reflectance',row.get('albedo'),len(wavelengths),None,0,1)
        vector(f'/scene/materials/{index}/emissionRadiance',f'Material {index+1} spectral emission',row.get('emissionRadiance'),len(wavelengths),'per-nm',0)
        # Coupled surface/medium optical index is not exposed as an independent
        # scalar. It remains exactly as the authored optical source specifies.
    # Optional task-state Character placements own a complete explicit
    # camera-scene relationship. They reference actual selected K01 geometry,
    # never materialize guessed anatomy during Theme publication.
    instances = physical.get('characterInstances', [])
    need(isinstance(instances, list), 'Actual authored Character instance roster')
    object_ids = {row.get('object') for row in scene['triangles'] if isinstance(row, dict) and type(row.get('object')) is int}
    instance_ids = set()
    for index, row in enumerate(instances):
        need(isinstance(row, dict), 'Actual Character placement record')
        identity_key, character, obj = (row.get(k) for k in ('id','characterIdentity','object'))
        need(isinstance(identity_key,str) and identity_key and identity_key not in instance_ids and isinstance(character,str) and character, 'Distinct authored Character placement identity')
        need(type(obj) is int and obj>=0 and obj not in object_ids, 'Distinct physical Character object identity')
        instance_ids.add(identity_key); object_ids.add(obj)
        need(all(isinstance(row.get(k),str) and row[k] for k in ('sourceFrame','sourceUnits')), 'Actual K01 coordinate frame and units')
        rotation=row.get('rotation')
        need(isinstance(rotation,list) and len(rotation)==9 and all(numeric(v) for v in rotation),'Explicit Character placement rotation')
        for i in range(3):
            for j in range(3):
                value=sum(rotation[3*i+k]*rotation[3*j+k] for k in range(3))
                need(isfinite(value) and abs(value-(1 if i==j else 0))<=1e-9,'Rigid Character placement rotation')
        a,b,c,d,e,f,g,h,i=rotation
        determinant=a*(e*i-f*h)-b*(d*i-f*g)+c*(d*h-e*g)
        need(abs(determinant-1)<=1e-9,'Nonreflecting Character placement rotation')
        scale=row.get('scaleMetersPerUnit')
        need(numeric(scale) and scale>0,'Positive actual Character placement scale')
        vector(f'/characterInstances/{index}/translationMeters',f'{character} world placement',row.get('translationMeters'),3,'m')
        field(f'/characterInstances/{index}/scaleMetersPerUnit',f'{character} placement scale',scale,scalar(positive=True),'m/source-unit')
        def material(value):return type(value) is int and 0<=value<len(scene['materials'])
        part_materials=row.get('partMaterials')
        need((part_materials is None and material(row.get('material'))) or
             (isinstance(part_materials, dict) and part_materials and row.get('material') is None and all(isinstance(k,str) and k and material(v) for k,v in part_materials.items())),
             'Explicit authored Character material or complete part-material map')
        need(not ('pose' in row and 'nativeTransforms' in row) and ('pose' not in row or isinstance(row['pose'],dict)) and
             ('nativeTransforms' not in row or isinstance(row['nativeTransforms'],list)),'Exactly one optional owned Character pose representation')
        for key in ('knowledgeNamespace','knowledgeRevision','representation'):
            need(key not in row or isinstance(row[key],str) and row[key], 'Exact optional Character source binding')
    return controls


def enroll(theme, identity, version, authority):
    controls=physical_controls(version,identity,authority)
    if not controls:return False
    existing=theme.setdefault('editableFields',{})
    for key,row in controls.items():
        if key in existing and existing[key]!=row:
            fail('conflicting_physical_edit_authority','Physical control conflicts with an existing owner declaration', field=key)
        existing[key]=deepcopy(row)
    version['physicalSceneEditing']=POLICY
    return True


def solved_reference(solution, live_version):
    """Use current signed authored reference only; never substitute for solve."""
    from .knowledge_providers import G, C, Q, R, Either, Both, Merge, Require
    physical=G(live_version, '/physicalScene')
    native=G(solution, '/native')
    return Require(Both(Q('eq', G(live_version, '/physicalSceneEditing'), C(POLICY)),
        Either(Q('eq', G(native, '/physicalScene', C(None)), C(None)),
               Q('eq', G(native, '/physicalScene', C(None)), physical))),
        Merge(solution, R(native=Merge(native, R(physicalScene=physical)),
            physicalReferenceRole=C('authored-version-reference-not-solved-geometry'))), 'exact-owned-physical-reference-authority')
