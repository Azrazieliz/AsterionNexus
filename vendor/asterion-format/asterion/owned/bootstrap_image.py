"""Profile-separated E01 and E02 native first-acquisition visual selectors.

The text-to-image field is independent of any source raster. The editable
field uses those same learned slots plus the encoded reference and the
typed construction. The protected loss is on its *predicted endpoint*,
not the autoencoder. The drawing operator decoder is separately supervised.
E02 instead supervises scene and inverse hypotheses, with a shared owned
photometric feature path. Only fit observations may reach its inverse model.
This selects programs, not evidence, authorization or finished parameters.
"""
from __future__ import annotations

from copy import deepcopy
import math
import re

from . import portable, artwork_detail_packing
from .bootstrap_media import Join, boundary, media_shapes, parameters
from .contracts import Architecture, OwnedFault, canonical, digest
from .graph_contract import GraphArchitecture, validate_graph
from .tokenization import ByteTokenizer

_LIMITS = dict(maximum_nodes=4096, maximum_parameters=4096,
               maximum_tensor_elements=1 << 20, maximum_total_elements=4 << 20)
_DIFFERENCES = ((2, 'row_delta'), (3, 'column_delta'))
_TYPED = ('labels', 'fields', 'adjacency', 'valid')


def _require(ok, message):
    if not ok:
        raise OwnedFault('invalid_image_bootstrap', message)


def _limits(profile, expected):
    # The historical initial fixture keeps its exact reproducible envelope.
    # A production E01 proposal can instead carry the owner's independently
    # admitted native graph budget; the native constructor checks it against
    # both the actual E09 enrollment and the acquisition grant. This is not
    # permission to exceed memory or claim unacquired weights.
    if expected not in ('E01','E02') or 'architectureLimits' not in profile:
        return deepcopy(_LIMITS)
    limits = profile['architectureLimits']
    _require(type(limits) is dict and set(limits)==set(_LIMITS) and
             all(type(n) is int and 0<n<2**63 for n in limits.values()),
             'E01 needs an actual independently granted architecture extent')
    return deepcopy(limits)


def _spatial_objectives(profile, expected):
    if expected not in ('E01','E02') or 'artworkGradientCurriculum' not in profile:
        return []
    values=profile['artworkGradientCurriculum']
    _require(type(values) is list and values, 'Select actual Artwork gradient distances and numerical weights')
    prior=0; result=[]
    for row in values:
        _require(type(row) is dict and set(row)=={'distance','weight'} and type(row['distance']) is int and
                 prior<row['distance']<max(profile['extent']) and type(row['weight']) in (int,float) and
                 math.isfinite(row['weight']) and row['weight']>0,
                 'Artwork gradient distances must be distinct, ordered and defined by the actual raster')
        prior=row['distance']
        result.append(dict(kind='spatial_gradient', output='reconstruction', target='media',
                           distance=prior, weight=row['weight']))
    return result


def _texture_curriculum(profile, expected):
    value=profile.get('artworkTextureCurriculum')
    if value is None:
        return None
    _require(expected in ('E01','E02') and type(value) is dict and set(value)=={'scale','reconstructionWeight','residualWeight','gradients'}
             and type(value['scale']) is int and 2<=value['scale']<=min(profile['extent'])
             and all(type(value[k]) in (int,float) and math.isfinite(value[k]) and value[k]>0 for k in ('reconstructionWeight','residualWeight'))
             and type(value['gradients']) is list,
             'Artwork texture curriculum requires actual same-original scale and positive objective weights')
    prior=0
    for row in value['gradients']:
        _require(type(row) is dict and set(row)=={'distance','weight'} and type(row['distance']) is int
                 and prior<row['distance']<max(profile['extent']) and type(row['weight']) in (int,float)
                 and math.isfinite(row['weight']) and row['weight']>0,
                 'Texture gradient distances must be ordered inside the actual raster')
        prior=row['distance']
    return deepcopy(value)


def _corpus_curriculum(profile, expected):
    value=profile.get('corpusFlowProjection')
    if value is None:
        return None
    roles={'codec','image-flow','analytic-drawing','native-conditioning','edit-localization'} if expected=='E01' else {'codec','realistic-image-flow','native-conditioning','edit-localization'}
    _require(expected in ('E01','E02') and type(value) is dict and {'schema','allowUnlabeled','corpora'} <= set(value) <= {'schema','allowUnlabeled','corpora','stageWeights','selfSupervision'} and
             value['schema']==f'asterion.{expected.lower()}-native-corpus-codec-flow/1' and type(value['allowUnlabeled']) is bool and
             type(value['corpora']) is dict and set(value['corpora'])==roles and
             all(isinstance(v,str) and v.strip() for v in value['corpora'].values()) and
             ('stageWeights' not in value or type(value['stageWeights']) is dict and set(value['stageWeights'])==roles and
              all(type(w) is int and w>0 for w in value['stageWeights'].values())),
             'The full Artwork corpus must select its actual five independently admitted evidence banks')
    intervention=value.get('selfSupervision')
    if intervention is not None:
        _require(type(intervention) is dict and {'schema','regions','contours'} <= set(intervention) <= {'schema','regions','contours','localDetail','reviewedRegions','orientedDetail'} and
                 ('localDetail' not in intervention or intervention['localDetail']=='observed-texture-residual-priority/1' and 'artworkTextureCurriculum' in profile) and
                 ('reviewedRegions' not in intervention or intervention['reviewedRegions']=='exact-owner-reviewed-region-priority/1' and intervention.get('localDetail')=='observed-texture-residual-priority/1') and
                 ('orientedDetail' not in intervention or intervention['orientedDetail']=='exact-observed-grid-dihedral/1' and intervention.get('localDetail')=='observed-texture-residual-priority/1') and
                 intervention['schema']==f'asterion.{expected.lower()}-same-original-interventions/1' and
                 type(intervention['regions']) is bool and type(intervention['contours']) is bool and
                 not (intervention['contours'] and (expected=='E02' or 'drawingFrame' in profile or 'drawing' in profile)),
                 'Same-original regions and planar observations are explicit; they cannot teach a full drawing document')
    return deepcopy(value)


def _inputs(spec, profile, expected):
    _require(type(spec) is Architecture and spec.profile == expected and not spec.context_width % 2,
             f'Expected the {expected} owned architecture with paired positional channels')
    limits = _limits(profile, expected)
    cap = limits['maximum_tensor_elements']
    depth_bound = limits['maximum_nodes'] if expected in ('E01','E02') and 'architectureLimits' in profile else 100
    _require(spec.depth <= depth_bound and len(spec.codec_widths) <= 16 and
             all(n <= cap for n in (spec.memory_slots, spec.window, spec.sample_rate, spec.region_classes,
                                     spec.landmarks, spec.instances, spec.source_audio_channels)) and
             spec.vocabulary * max(spec.width, spec.context_width) <= cap and
             spec.width ** 2 * 4 <= cap and all(n ** 2 * 16 <= cap for n in spec.codec_widths),
             'The selected visual topology exceeds the native V2 resource envelope')
    _require(type(profile) is dict and type(profile.get('construction')) is dict and
             isinstance(profile.get('id'), str) and re.fullmatch(r'[A-Za-z0-9._-]{1,128}', profile['id']) and
             isinstance(profile.get('extent'), (list, tuple)) and len(profile['extent']) == 2,
             'Select a bounded image grid with a native construction context')
    height, width = profile['extent']
    nodes, labels = (profile['construction'].get(k) for k in ('nodes', 'label_tokens'))
    context, tokens, steps, maximum = (profile.get(k) for k in
                                       ('context_capacity', 'token_capacity', 'steps', 'maximum_steps'))
    _require(all(type(n) is int and 0 < n <= cap for n in
                 (nodes, labels, height, width, context, tokens, steps, maximum))
             and min(height, width) > 1 and spec.input_channels in (3, 4) and steps <= maximum and spec.vocabulary >= 264,
             'Image requires an RGB or RGBA grid, and positive profile bounds')
    count, channels = context + nodes, spec.input_channels
    factor = 2 ** len(spec.codec_widths)
    latent = [(n + factor - 1) // factor for n in (height, width)]
    shapes = dict(brief_tokens=[1, context], tokens=[1, tokens], media=[1, channels, height, width],
                  image=[1, channels, height, width], source=[1, channels, height, width],
                  state=[1, spec.latent_channels, *latent], time=[1],
                  labels=[1, nodes, labels], fields=[1, nodes, 16], adjacency=[1, nodes, nodes], valid=[1, nodes],
                  native=[1, count, spec.context_width], native_mask=[1, 1, 1, count])
    if _texture_curriculum(profile,expected) is not None:
        shapes['texture_source']=shapes['media'].copy()
    _require(all(math.prod(s) <= cap for s in shapes.values()) and tokens * spec.vocabulary <= cap
             and channels * math.prod(latent) * factor**2 <= cap and nodes * labels * spec.context_width <= cap
             and (count + math.prod(latent)) * spec.context_width <= cap
             and math.ceil(math.prod(latent) / spec.window) * spec.window * spec.width <= cap,
             'A padded image tensor cannot fit the selected native topology')
    if expected == 'E02' and profile.get('corpusFlowProjection') is None:
        # Production profiles contain the complete physical policy; a
        # retained topology only needs the selected inverse tensor bounds.
        physical = profile.get('physical', profile)
        _require(type(physical) is dict and ('physical' not in profile or 'inverse' not in profile),
                 'Select one unambiguous E02 physical profile')
        inverse = physical.get('inverse')
        _require(type(inverse) is dict, 'Select the actual inverse camera and token bounds')
        views, capacity = (inverse.get(k) for k in ('maximumViews', 'tokenCapacity'))
        _require(type(views) is int and 2 <= views and type(capacity) is int and 1 <= capacity
                 and capacity * spec.vocabulary <= cap
                 and views * channels * math.prod(latent) * factor**2 <= cap
                 and (count + views * math.prod(latent)) * spec.context_width <= cap,
                 'The actual E02 source bank, inverse context or token logits exceed the native grant')
        shapes.update(reference_images=[1, views, channels, height, width], reference_valid=[1, views],
                      inverse_tokens=[1, capacity])
    return shapes


def _product(spec, profile, expected):
    """Lower the weighted interiors of ExecutableNativeConstructor entries."""
    s = _inputs(spec, profile, expected)
    roots = ['analytic_drawing'] if expected == 'E01' else ([] if profile.get('corpusFlowProjection') is not None else ['radiance_scene', 'radiance_inverse'])
    slots = media_shapes(spec, roots=roots, stem='', dimensions=2, edit=True)
    if expected == 'E02' and profile.get('corpusFlowProjection') is None:
        slots['radiance_source_context.weight'] = dict(shape=[spec.context_width, spec.latent_channels], dtype='f32le')
        slots['radiance_source_context.bias'] = dict(shape=[spec.context_width], dtype='f32le')
    packed_detail=artwork_detail_packing.policy(profile,spec.input_channels,_limits(profile,expected))
    if packed_detail is not None:slots.update(artwork_detail_packing.slots_for(packed_detail,spec.input_channels))
    source = dict(architecture=spec.record(), parameters=slots)
    native = {k: s[k] for k in ('native', 'native_mask')}
    flow = dict(state=s['state'], time=s['time'], **native)
    heads = {
        'context': portable.lower(source, 'intent', {'tokens': s['brief_tokens']}),
        'native-construction': portable.lower(source, 'native.construction', {k: s[k] for k in _TYPED}),
        'decode': portable.lower(source, 'codec.decode', {'latent': s['state']}, output_extent=profile['extent']),
        'flow': portable.lower(source, 'media.velocity', flow),
        'flow-source': portable.lower(source, 'media.velocity', {**flow, 'source': s['state']}),
        'source-encode': portable.lower(source, 'codec.encode', {'media': s['image']},
                                        output_extent=profile['extent']),
        'edit-localization': portable.lower(source, 'visual.edit-localization', {**native, 'image': s['image']}),
    }
    if packed_detail is not None:
        heads['texture-detail']=artwork_detail_packing.build(packed_detail,slots,s['image'],_limits(profile,expected))
        # Join must not weaken or remove the exact earlier codec input
        # conversion contract when adding the independent packed branch.
        heads['texture-detail']['inputs']['media']=deepcopy(heads['source-encode']['inputs']['media'])
    if expected == 'E01':
        heads['analytic-drawing'] = portable.lower(source, 'sequence', dict(tokens=s['tokens'], **native),
                                                    root='analytic_drawing')
    elif profile.get('corpusFlowProjection') is None:
        heads['physical-source'] = portable.lower(source, 'realistic.source.context', {'media': s['media']})
        cells = math.prod(s['state'][2:])
        for name, root, tokens, views in (
            ('physical-scene', 'radiance_scene', 'tokens', 1),
            ('inverse-hypotheses', 'radiance_inverse', 'inverse_tokens', s['reference_valid'][1]),
        ):
            count = s['native'][1] + views * cells
            inputs = dict(tokens=s[tokens], native=[1, count, spec.context_width], native_mask=[1, 1, 1, count])
            heads[name] = portable.lower(source, 'sequence', inputs, root=root)
    for graph in heads.values():
        validate_graph(graph, **_limits(profile, expected))
    _require({d['owned_name'] for g in heads.values() for d in g['parameters'].values()} == set(slots),
             'The selected image slots and the ordinary production graphs disagree')
    return source, heads, s


def _template(spec, resource_profile, expected, *, maximum_template_bytes=1<<20):
    """Pure reusable topology; no learned parameters, sample bytes or permissions."""
    source, heads, shapes = _product(spec, resource_profile, expected)
    components, stages, graphs = [], [], {}

    def begin(*names):
        return Join(source['parameters'], {name: shapes[name] for name in names})

    def finish(name, b, objective, outputs, losses, *, root='', typed=False):
        graph = b.finish(outputs)
        graph.update(entry={'flow': 'media.velocity', 'edit-localization': 'visual.edit-localization'}
                     .get(objective, objective), owned_architecture=digest(source['architecture']))
        graphs[name] = graph
        stages.append(dict(entry=name, corpus=name, inputs={k: k for k in graph['inputs']},
                           weight=1, objectives=losses))
        components.append(dict(component=name, objective=objective, sequence_root=root, media_root='',
                               **({'requires_native_construction': True} if typed else {})))

    def direction(b, typed=False):
        context = b.apply(heads['context'], tokens='brief_tokens')['context']
        mask = b.reshape(b.binary('not_equal', 'brief_tokens', scalar=0), [1, 1, 1, shapes['brief_tokens'][1]])
        if typed:
            fields = b.apply(heads['native-construction'], **{name: name for name in _TYPED})
            return b.concatenate([context, fields['context']], 1), b.concatenate([mask, fields['mask']], 3)
        return b.pad(context, shapes['native']), b.pad(mask, shapes['native_mask'])

    texture=_texture_curriculum(resource_profile,expected)
    b = begin('media',*(('texture_source',) if texture is not None else ()))
    encoded = b.apply(heads['source-encode'], media='media')
    raster = b.apply(heads['decode'], latent=encoded['latent'])['media']
    outputs = {'reconstruction': raster}
    losses = [dict(kind='l1', output='reconstruction', target='media', weight=1)]
    # Compare horizontal and vertical increments of the decoded grid at
    # their actual boundaries, as in training.reconstruction_loss.
    for axis, key in _DIFFERENCES:
        shape = shapes['media'].copy()
        shape[axis] -= 1
        start = [0] * 4
        start[axis] = 1
        outputs[key] = b.binary('sub', b.slice(raster, start, shape), b.slice(raster, [0] * 4, shape))
        losses.append(dict(kind='l1', output=key, target=key, weight=1))
    losses.extend(_spatial_objectives(resource_profile, expected))
    if texture is not None:
        # Same actual acquired encoder AND decoder weights, supervised both
        # on original identity reconstruction and on explicitly degraded
        # aligned source texture. No untrained post-processing head.
        degraded=b.apply(heads['source-encode'],media='texture_source')['latent']
        detail=b.apply(heads['decode'],latent=degraded)['media']
        outputs['texture_reconstruction']=detail
        outputs['texture_residual']=b.binary('sub',detail,'texture_source')
        losses.extend([dict(kind='l1',output='texture_reconstruction',target='media',validity='texture_valid',weight=texture['reconstructionWeight']),
                       dict(kind='l1',output='texture_residual',target='texture_residual',validity='texture_valid',weight=texture['residualWeight'])])
        for row in texture['gradients']:
            losses.append(dict(kind='spatial_gradient',output='texture_reconstruction',target='media',validity='texture_valid',
                               distance=row['distance'],weight=row['weight']))
    packed_detail=artwork_detail_packing.policy(resource_profile,spec.input_channels,_limits(resource_profile,expected))
    if packed_detail is not None:
        detail=b.apply(heads['texture-detail'],media='texture_source')
        outputs['packed_texture_reconstruction']=detail['media']
        outputs['packed_texture_residual']=detail['residual']
        losses.extend([dict(kind='l1',output='packed_texture_reconstruction',target='media',validity='texture_valid',weight=packed_detail['reconstructionWeight']),
                       dict(kind='l1',output='packed_texture_residual',target='texture_residual',validity='texture_valid',weight=packed_detail['residualWeight'])])
        if "structureWeight" in packed_detail:
            from . import artwork_detail_structure as structure
            for level in packed_detail["levels"]:
                f=level["factor"];port=structure.name(f)
                outputs[port]=structure.append(b,detail["media"],f)
                losses.append(dict(kind="l1",output=port,target=port,validity=port+"_valid",weight=packed_detail["structureWeight"]))
    finish('codec', b, 'codec', outputs, losses)

    def field(name, typed=False):
        b = begin('brief_tokens', 'state', 'time', *(('source', *_TYPED) if typed else ()))
        context, mask = direction(b, typed)
        args = dict(state='state', time='time', native=context, native_mask=mask)
        if typed:
            args['source'] = b.apply(heads['source-encode'], media='source')['latent']
        outputs = b.apply(heads['flow-source' if typed else 'flow'], **args)
        losses = [dict(kind='mse', output='velocity', target='target_velocity', weight=1)]
        if typed:
            # At every protected code the paired target must equal the
            # original. Decode x_t + (1-t) v_theta, never the source latent.
            remaining = b.binary('sub', b.constant([1], [1]), 'time')
            advance = b.binary('mul', b.reshape(remaining, [1, 1, 1, 1]), outputs['velocity'])
            endpoint = b.binary('add', 'state', advance)
            outputs['protected_endpoint'] = b.apply(heads['decode'], latent=endpoint)['media']
            losses.append(dict(kind='l1', output='protected_endpoint', target='media',
                               validity='protected', weight=1))
        finish(name, b, 'flow', outputs, losses, typed=typed)

    def sequence(name, root, head, b, context, mask):
        logits = b.apply(heads[head], tokens='tokens', native=context, native_mask=mask)
        finish(name, b, 'sequence', logits, [dict(kind='cross_entropy', output='logits',
               target='targets', class_axis=2, ignore_index=-100, weight=1)], root=root)

    if expected == 'E01':
        field('image-flow')
        b = begin('brief_tokens', 'tokens')
        sequence('analytic-drawing', 'analytic_drawing', 'analytic-drawing', b, *direction(b))
        field('native-conditioning', typed=True)
    else:
        field('realistic-image-flow')
        field('native-conditioning', typed=True)
    if expected=='E02' and resource_profile.get('corpusFlowProjection') is None:
        cells = math.prod(shapes['state'][2:])
        b = begin('brief_tokens', 'tokens', 'media')
        context, mask = direction(b)
        physical = b.apply(heads['physical-source'], media='media')['context']
        active = b.node('expand', [b.constant([1], [1])], [1, 1, 1, cells], shape=[1, 1, 1, cells])
        sequence('radiometric-construction', 'radiance_scene', 'physical-scene', b,
                 b.concatenate([context, physical], 1), b.concatenate([mask, active], 3))

        # RealisticModel.inverse_context: pre-mask source pixels and mask
        # the projected features again. A zero image alone is insufficient:
        # learned convolution and linear biases can still encode a view.
        views = shapes['reference_valid'][1]
        images = [views, *shapes['media'][1:]]
        b = Join(source['parameters'], dict(brief_tokens=shapes['brief_tokens'], tokens=shapes['inverse_tokens'],
                 reference_images=shapes['reference_images'], reference_valid=shapes['reference_valid']))
        context, mask = direction(b)
        pixels = b.binary('mul', 'reference_images', b.reshape('reference_valid', [1, views, 1, 1, 1]))
        features = b.apply(portable.lower(source, 'realistic.source.context', {'media': images}),
                           media=b.reshape(pixels, images))['context']
        observed = b.binary('mul', features, b.reshape('reference_valid', [views, 1, 1]))
        bank = b.reshape(observed, [1, views * cells, spec.context_width])
        fit = b.node('expand', [b.reshape('reference_valid', [1, views, 1])], [1, views, cells],
                     shape=[1, views, cells])
        sequence('radiometric-inverse', 'radiance_inverse', 'inverse-hypotheses', b,
                 b.concatenate([context, bank], 1),
                 b.concatenate([mask, b.reshape(fit, [1, 1, 1, views * cells])], 3))

    b = begin('brief_tokens', 'image')
    context, mask = direction(b)
    logits = b.apply(heads['edit-localization'], select=('logits',), image='image', native=context, native_mask=mask)
    finish('edit-localization', b, 'edit-localization', logits, [dict(kind='binary_cross_entropy',
           output='logits', target='editable', validity='editable_valid', weight=1)])

    table = parameters(source['parameters'])
    if packed_detail is not None:artwork_detail_packing.neutralize(table,packed_detail)
    selected = {k: deepcopy(resource_profile[k]) for k in
                ('id', 'extent', 'context_capacity', 'token_capacity', 'steps', 'maximum_steps')}
    # A stand-alone curve command has no parent variable or joint table.
    # A complete analytic document must carry the selected coordinate frame;
    # neither branch infers one from artwork or enables clinical release.
    if expected == 'E01' and ('drawingFrame' in resource_profile or 'drawing' in resource_profile):
        frame = resource_profile.get('drawingFrame')
        if 'drawing' in resource_profile:
            drawing = resource_profile['drawing']
            _require(type(drawing) is dict and ('drawingFrame' not in resource_profile or drawing.get('frame') == frame),
                     'The selected drawing and acquisition frames disagree')
            frame = drawing.get('frame')
        _require(type(frame) is str and frame.strip() and len(frame.encode()) <= 256, 'A drawing frame is required')
        selected['drawingFrame'] = frame
    corpus=_corpus_curriculum(resource_profile,expected)
    if corpus is not None:
        # The host derives exact observed gradients and detached flow from
        # the currently acquired codec after the actual source is reopened.
        # Only valid source support participates in these numerical losses.
        for stage in stages:
            name=stage['entry'];stage['corpus']=corpus['corpora'][name]
            if 'stageWeights' in corpus:stage['weight']=corpus['stageWeights'][name]
            for loss in stage['objectives']:
                if name=='codec' and loss['output'] in ('reconstruction','row_delta','column_delta'):
                    loss['validity']={'reconstruction':'media_valid','row_delta':'row_delta_valid','column_delta':'column_delta_valid'}[loss['output']]
                if name in ('image-flow','realistic-image-flow','native-conditioning') and loss['output']=='velocity':
                    loss['validity']='latent_valid'
    selected['adjacentDifferences'] = 'asterion.nchw-adjacent-differences/1'
    if corpus is not None: selected['corpusFlowProjection']=corpus
    if expected in ('E01','E02'):
        if 'architectureLimits' in resource_profile: selected['architectureLimits']=_limits(resource_profile, expected)
        if 'artworkGradientCurriculum' in resource_profile: selected['artworkGradientCurriculum']=deepcopy(resource_profile['artworkGradientCurriculum'])
        if texture is not None: selected['artworkTextureCurriculum']=texture
        if packed_detail is not None: selected['artworkDetailPacking']=packed_detail
    selected['construction'] = {k: resource_profile['construction'][k] for k in ('nodes', 'label_tokens')}
    if expected == 'E02' and corpus is None:
        selected['inverse'] = dict(maximumViews=shapes['reference_valid'][1], tokenCapacity=shapes['inverse_tokens'][1])
        # A camera's output-channel count does not determine the spectral
        # extent of the source scene. Preserve the explicitly selected band
        # count for both native proposal grammars. Older topology-only
        # studies stay readable without pretending they supply this fact.
        physical = resource_profile.get('physical', resource_profile)
        if 'spectralCount' in physical or 'transport' in physical:
            count = physical.get('spectralCount')
            if 'transport' in physical:
                transport = physical['transport']
                wavelengths = transport.get('wavelengthsNm') if type(transport) is dict else None
                _require(type(wavelengths) in (tuple, list) and 0 < len(wavelengths) <= (1 << 17) and
                         all(type(x) in (int, float) and math.isfinite(x) and x > 0 for x in wavelengths) and
                         all(a < b for a, b in zip(wavelengths, wavelengths[1:])) and
                         ('spectralCount' not in physical or type(count) is int and count == len(wavelengths)),
                         'The physical wavelength selection and measured channel count must agree')
                count = len(wavelengths)
            _require(type(count) is int and 0 < count <= (1 << 17),
                     'The signed physical spectrum must fit the bounded native 2x2x2 material grid')
            selected['spectralCount'] = count
    lineage = dict(author='asterion-developed', purpose='native-corpus-acquisition' if corpus is not None else 'initial-owned-acquisition', imageProfile=selected,
                   ownedArchitecture=spec.record(), acquisitionComponents=components,
                   parameterNames={k: k.removeprefix('parameter/') for k in table})
    arch = GraphArchitecture(expected, graphs, table, {k: boundary(expected, k, g) for k, g in graphs.items()},
                             lineage, _limits(resource_profile, expected))
    result = dict(architecture=arch.record(), stages=stages)
    _require(type(maximum_template_bytes) is int and maximum_template_bytes>0 and len(canonical(result)) < maximum_template_bytes, 'The image topology cannot fit its signed source artifact')
    return result


def image_template(spec, resource_profile, *, maximum_template_bytes=1<<20):
    return _template(spec, resource_profile, 'E01',maximum_template_bytes=maximum_template_bytes)


def radiometric_template(spec, resource_profile, *, maximum_template_bytes=1<<20):
    return _template(spec, resource_profile, 'E02',maximum_template_bytes=maximum_template_bytes)


def _proposal(expected, spec, resource_profile, owned_assets, *, approval_binding, steps, seed,
                   checkpoint_every, learning_rate, weight_decay=.01, gradient_clip=1.,
                   maximum_sample_bytes=1 << 20):
    """Bind the schedule and tokenizer to the selected production components.

    Flow rows use detached signed training coordinates. For the typed edit,
    use matched source/media and a nonempty finite NCHW protected mask;
    unobserved localization labels require zero editable_valid support.
    """
    _require(type(approval_binding) is str and re.fullmatch('[a-f0-9]{64}', approval_binding)
             and approval_binding != '0' * 64, 'Independent approval binding required')
    roles = 5 if expected == 'E01' else (4 if resource_profile.get('corpusFlowProjection') is not None else 6)
    _require(type(steps) is int and roles <= steps <= 10_000_000 and type(seed) is int and 0 <= seed < 2**64
             and type(checkpoint_every) is int and 1 <= checkpoint_every <= 64
             and type(maximum_sample_bytes) is int and 1 <= maximum_sample_bytes < (2**63 if expected in ("E01","E02") and "architectureLimits" in resource_profile else (1<<20)+1),
             'Every image role must be visited within its actual acquisition grant')
    _require(all(type(x) in (float, int) and math.isfinite(x) for x in (learning_rate, gradient_clip, weight_decay))
             and 1e-10 <= learning_rate <= 1 and 0 <= weight_decay <= 1 and learning_rate * weight_decay < 1
             and 1e-9 <= gradient_clip <= 1e4, 'Unsupported native image optimizer')
    template = _template(spec, resource_profile, expected)
    _require(type(owned_assets) is dict and type(owned_assets.get('tokenizer')) is dict and
             isinstance(owned_assets['tokenizer'].get('merges'), (list, tuple)),
             'Image acquisition requires the actual acquired literal tokenizer selection')
    merges = owned_assets['tokenizer']['merges']
    _require(len(merges) + 264 <= spec.vocabulary, 'Tokenizer exceeds learned embedding')
    pieces = {i: 1 for i in range(8, 264)}
    total = 256
    for i, pair in enumerate(merges):
        _require(isinstance(pair, (list, tuple)) and len(pair) == 2 and
                 all(type(k) is int and k in pieces for k in pair), 'Invalid ordered tokenizer references')
        pieces[264 + i] = pieces[pair[0]] + pieces[pair[1]]
        total += pieces[264 + i]
        _require(total <= 65536, 'Tokenizer exceeds the native expansion bound')
    ByteTokenizer(merges)
    arch = template['architecture']
    arch['source'].update(approvalBinding=approval_binding, ownedAssets=dict(tokenizer=dict(merges=deepcopy(merges))))
    corpus=_corpus_curriculum(resource_profile,expected)
    if corpus is not None:
        _require(steps>=sum(corpus.get('stageWeights',dict.fromkeys(corpus['corpora'],1)).values()),
                 'The actual granted schedule must reach all selected Artwork roles at least once')
        _require('initialImages' not in owned_assets and 'flowProjection' not in resource_profile,
                 'The full native Artwork corpus detaches from its committed codec, not the private initial-image path')
    if 'initialImages' in owned_assets:
        # A projected journal can become an operative file. Do not spend
        # its signed schedule on a grid whose first brief or supervised
        # answer cannot possibly fit. Numeric studies remain separate.
        image = arch['source']['imageProfile']
        _require(image['context_capacity'] >= 3 and image['token_capacity'] >= 2 and
                 (expected != 'E02' or image['inverse']['tokenCapacity'] >= 2),
                 'Projected image training needs BOS/brief/EOS and a structured token plus EOS')
        originals = owned_assets['initialImages']
        _require(type(originals) is dict and 0 < len(originals) <= 16 and
                 all(type(key) is str and re.fullmatch('[a-f0-9]{64}', key) and key != '0' * 64
                     and kind in ('png', 'jpeg', 'webp') for key, kind in originals.items()),
                 'A private original catalog needs bounded exact image digests and admitted codecs')
        arch['source']['imageProfile']['originalProjection'] = 'asterion.initial-image-originals/1'
        arch['source']['ownedAssets']['initialImages'] = deepcopy(originals)
    if 'flowProjection' in resource_profile or 'initialImageSupervision' in owned_assets:
        study = owned_assets.get('initialImageSupervision')
        _require(isinstance(study, str) and 0 < len(study.encode('utf-8')) <= 16384
                 and resource_profile.get('flowProjection') == 'asterion.initial-owned-codec-flow/1'
                 and 'initialImages' in owned_assets and checkpoint_every == 1,
                 'Live codec supervision requires projected originals and one-step signed checkpoints')
        arch['source']['imageProfile']['flowProjection'] = resource_profile['flowProjection']
        arch['source']['ownedAssets']['initialImageSupervision'] = study
    for stage in template['stages']:
        graph = arch['programs'][stage['entry']]
        sizes = {k: math.prod(d['shape']) for k, d in graph['inputs'].items()}
        shapes = {n['id']: n['shape'] for n in graph['nodes']}
        for loss in stage['objectives']:
            shape = shapes[graph['outputs'][loss['output']]]
            n = math.prod(shape[:-1] if loss['kind'] == 'cross_entropy' else shape)
            sizes[loss['target']] = n
            if 'validity' in loss:
                sizes[loss['validity']] = n
        _require(sum(sizes.values()) * 4 <= maximum_sample_bytes, 'Image fields exceed the signed sample grant')
    plan = dict(steps=steps, seed=seed, checkpoint_every=checkpoint_every, learning_rate=learning_rate,
                weight_decay=weight_decay, gradient_clip=gradient_clip, maximum_sample_bytes=maximum_sample_bytes,
                device='cpu', stages=template['stages'])
    proposal = dict(architecture=arch, acquisition=plan)
    _require(len(canonical(proposal)) < 1 << 20, 'The image proposal exceeds the signed request ceiling')
    return proposal


def image_proposal(spec, resource_profile, owned_assets, **policy):
    """E01 only. Select the learned drawing and native image programs."""
    return _proposal('E01', spec, resource_profile, owned_assets, **policy)


def artwork_corpus_proposal(spec, resource_profile, owned_assets, *, corpora, allow_unlabeled=True, stage_weights=None, self_supervision=None, **policy):
    """E09-selectable full E01 architecture; known corpus IDs reference real
    already approved banks, never embed pixels, rights or optimized weights.
    Unlabeled observations teach only the actual visual distribution.
    """
    profile={**resource_profile,'corpusFlowProjection':{
        'schema':f'asterion.{spec.profile.lower()}-native-corpus-codec-flow/1','allowUnlabeled':allow_unlabeled,'corpora':deepcopy(corpora)}}
    if stage_weights is not None: profile['corpusFlowProjection']['stageWeights']=deepcopy(stage_weights)
    if self_supervision is not None: profile['corpusFlowProjection']['selfSupervision']=deepcopy(self_supervision)
    return _proposal(spec.profile,spec,profile,owned_assets,**policy)


def radiometric_proposal(spec, resource_profile, owned_assets, **policy):
    """E02 only. Select actual physical scene and masked inverse programs.

    Per-view validity identifies observable fit images, not permission to
    supply held-out pixels. Vacant source-bank slots must contain only zeros.
    """
    return _proposal('E02', spec, resource_profile, owned_assets, **policy)


def _verify(profile_id, proposal, *, approval_binding):
    """Rebuild the selected visual programs and compare every acquisition edge."""
    try:
        source = proposal['architecture']['source']
        spec = Architecture.from_record(source['ownedArchitecture'])
        profile = source['imageProfile']
        plan = proposal['acquisition']
        args = {k: plan[k] for k in ('steps', 'seed', 'checkpoint_every', 'learning_rate',
                                     'weight_decay', 'gradient_clip', 'maximum_sample_bytes')}
        expected = _proposal(profile_id, spec, profile, source['ownedAssets'], approval_binding=approval_binding, **args)
        _require(canonical(expected) == canonical(proposal), 'Image selection, evidence roles or schedule changed')
        _, heads, _ = _product(spec, profile, profile_id)
        return {f"owned/{profile['id']}/{entry}": graph for entry, graph in heads.items()}
    except (ValueError, KeyError, TypeError, OverflowError) as error:
        raise OwnedFault('invalid_image_bootstrap', 'Incomplete signed image selection') from error


def verify_image_proposal(proposal, *, approval_binding):
    return _verify('E01', proposal, approval_binding=approval_binding)


def verify_radiometric_proposal(proposal, *, approval_binding):
    return _verify('E02', proposal, approval_binding=approval_binding)
