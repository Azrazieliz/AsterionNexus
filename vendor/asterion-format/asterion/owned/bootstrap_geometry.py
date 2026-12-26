"""E03: select the real geometry, multiview, surface and solid-depth graphs.

This is the unsigned build-time half of the stored-page acquisition path.
Neither a triangulated example nor camera metadata replaces supervision of
a head. An acquisition proposal is not an acquired or released Executable.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import replace
from hashlib import sha256
import json
import math
import re

from . import portable
from .bootstrap_media import Join, boundary, media_shapes, parameters
from .contracts import Architecture, OwnedFault, canonical, digest
from .geometry_native import texture_policy
from .geometry_poisson_native import poisson_policy
from .graph_contract import GraphArchitecture, validate_graph
from .tokenization import ByteTokenizer

_LIMITS = dict(maximum_nodes=4096, maximum_parameters=4096,
               maximum_tensor_elements=1 << 20, maximum_total_elements=4 << 20)
_TYPED = ('labels', 'fields', 'adjacency', 'valid')
_CONTINUOUS = dict(coordinates=3, normals=3, uv=2, material=12, joint=16)
_SURFACE = 'surface_texture'


def _require(ok, message):
    if not ok:
        raise OwnedFault('invalid_geometry_bootstrap', message)


def _slots(spec):
    # A reference may be RGB. GeometryModel's separate UV codec is always RGBA.
    slots = media_shapes(replace(spec, input_channels=4), roots=('program', 'native_structure',
                          'reference_observation'), stem=_SURFACE + '.', dimensions=2)
    # geometry_native._texture_steps does not paint inherited/source textures.
    # Do not train or certify MediaFlow's unreachable repaint projection.
    for key in ('weight', 'bias'):
        del slots[_SURFACE + '.source.' + key]

    def weight(name, *shape, bias=True):
        slots[name + '.weight'] = dict(shape=list(shape), dtype='f32le')
        if bias:
            slots[name + '.bias'] = dict(shape=[shape[0]], dtype='f32le')

    for name, count in _CONTINUOUS.items():
        weight(name, count, spec.width)
    weight('material_context', spec.context_width, 12)
    weight('vertex_encoding.0', spec.width, 3)
    weight('vertex_encoding.2', spec.width, spec.width)
    for name in ('pointer_query', 'skin_query', 'joint_parent'):
        weight(name, spec.width * (3 if name == 'pointer_query' else 1), spec.width, bias=False)
    for stem, incoming in (('depth', 6), ('reference', spec.input_channels)):
        for i, size in enumerate(spec.codec_widths):
            base = f'{stem}_stages.{i}.'
            weight(base + '0', size, incoming, 3, 3)
            for head in ('norm1', 'norm2'):
                weight(base + '1.' + head, size)
            for head in ('first', 'second'):
                weight(base + '1.' + head, size, size, 3, 3)
            incoming = size
        weight(stem + '_projection', spec.context_width, incoming, 1, 1)
    return slots


def _selection(spec, profile, limits=None):
    limits = _LIMITS if limits is None else limits
    cap = limits['maximum_tensor_elements']
    _require(type(spec) is Architecture and spec.profile == 'E03' and spec.input_channels in (3, 4)
             and not spec.context_width % 2 and spec.vocabulary >= 264 and spec.depth <= 100
             and len(spec.codec_widths) <= 16 and max(spec.codec_widths) ** 2 * 16 <= cap
             and max(spec.width, spec.context_width) * spec.vocabulary <= cap
             and 4 * spec.width ** 2 <= cap
             and max(spec.window, spec.memory_slots, spec.sample_rate, spec.region_classes,
                     spec.instances, spec.landmarks, spec.source_audio_channels) <= cap,
             'Expected a bounded E03 geometry architecture')
    _require(type(profile) is dict and isinstance(profile.get('id'), str)
             and re.fullmatch(r'[A-Za-z0-9._-]{1,128}', profile['id'])
             and all(type(profile.get(k)) is dict for k in ('construction', 'texture', 'references',
                     'depth_conditioning', 'solid_reconstruction')), 'Missing E03 acquisition selectors')
    dim = {k: profile.get(k) for k in ('context_capacity', 'token_capacity', 'vertex_capacity', 'joint_capacity')}
    nodes, labels = (profile['construction'].get(k) for k in ('nodes', 'label_tokens'))
    refs, depths = profile['references'].get('maximum_views'), profile['solid_reconstruction'].get('maximumSources')
    ref, depth = (profile[k].get('extent') for k in ('references', 'depth_conditioning'))
    _require(all(type(s) in (list, tuple) and len(s) == 2 for s in (ref, depth)) and
             all(type(n) is int and 0 < n <= cap for n in
                 (*dim.values(), nodes, labels, refs, depths, *ref, *depth, *profile['texture'].values()))
             and dim['vertex_capacity'] >= 3 and dim['joint_capacity'] >= 2,
             'Geometry requires actual triangle and joint banks and bounded raster grids')
    tex = texture_policy(profile['texture'], spec, cap)
    # A prior fit/evaluation assignment is required. Never infer one from
    # position or place independent depth truth in an acquisition page.
    solid = poisson_policy(profile['solid_reconstruction'])
    _require(solid.get('requireExplicitDepthPartition') is True and
             math.prod(depth) <= solid['maximumDepthPixels'] and solid['maximumLabelBytes'] <= 65536,
             'Explicitly partitioned depth and a bounded projection are required')
    brief, tokens = dim['context_capacity'], dim['token_capacity']
    count, width = brief + nodes, spec.context_width
    factor = 2 ** len(spec.codec_widths)
    pixels = math.prod(tex['latent_shape'][2:])
    shapes = dict(brief_tokens=[1, brief], tokens=[1, tokens], vertices=[1, dim['vertex_capacity'], 3],
                  joints=[1, dim['joint_capacity'], 3], material=[1, 1, 12], time=[1],
                  state=tex['latent_shape'], media=[1, 4, tex['height'], tex['width']],
                  labels=[1, nodes, labels], fields=[1, nodes, 16], adjacency=[1, nodes, nodes], valid=[1, nodes],
                  reference_images=[1, refs, spec.input_channels, *ref], reference_valid=[1, refs],
                  depth_images=[1, depths, 6, *depth], depth_valid=[1, depths])
    _require(all(math.prod(s) <= cap for s in shapes.values()) and tokens * spec.vocabulary <= cap
             and tokens * max(dim['vertex_capacity'] * 3, dim['joint_capacity']) <= cap
             and nodes * labels * width <= cap and count * width <= cap
             and pixels * factor ** 2 * 4 <= cap and math.ceil(pixels / spec.window) * spec.window * spec.width <= cap,
             'Grid, vertex pointers or padded texture exceed the native tensor grant')
    # portable.lower emits actual trigonometric constants for spatial features.
    # Bound these before constructing any arrays or parameter sets.
    for views, extent in ((refs, ref), (depths, depth)):
        area = math.prod((n + factor - 1) // factor for n in extent)
        _require(area * views * width <= cap // 16, 'Too many multiview context elements for one signed page')
    selected = dict(id=profile['id'], **dim, construction=dict(nodes=nodes, label_tokens=labels),
                    references=dict(extent=list(ref), maximum_views=refs), depth_conditioning=dict(extent=list(depth)),
                    solid_reconstruction=solid, texture=deepcopy(profile['texture']),
                    observations='asterion.e03-private-originals/1')
    return selected, shapes


def _product(spec, profile, limits=None):
    limits = _LIMITS if limits is None else limits
    selected, s = _selection(spec, profile, limits)
    slots = _slots(spec)
    source = dict(architecture=spec.record(), parameters=slots)
    base = s['brief_tokens'][1] + s['labels'][1]

    def context(count):
        return dict(native=[1, count, spec.context_width], native_mask=[1, 1, 1, count])

    heads = {
        'context': portable.lower(source, 'intent', {'tokens': s['brief_tokens']}),
        'native-construction': portable.lower(source, 'native.construction', {k: s[k] for k in _TYPED}),
        'texture-material': portable.lower(source, 'geometry.material-context',
                                          dict(native=context(base)['native'], material=s['material'])),
        'texture-flow': portable.lower(source, 'media.velocity',
                                      dict(state=s['state'], time=s['time'], **context(base + 1)), root=_SURFACE),
        'texture-encode': portable.lower(source, 'codec.encode', dict(media=s['media']), root=_SURFACE),
        'texture-decode': portable.lower(source, 'codec.decode', dict(latent=s['state']),
                                        root=_SURFACE, output_extent=s['media'][2:]),
    }
    counts = {}
    for stem in ('reference', 'depth'):
        # The production invocation processes one view at a time. Training
        # stacks them into a single batch with identical weights and positions.
        _, num, *extent = s[stem + '_images']
        g = portable.lower(source, f'geometry.{stem}-context', dict(media=[1, *extent]))
        heads[stem + '-fields'] = g
        counts[stem] = num * g['nodes'][-1]['shape'][1]
    bank = dict(vertices=s['vertices'], joints=s['joints'], tokens=s['tokens'])
    heads['geometry'] = portable.lower(source, 'geometry', dict(**bank, **context(base)))
    heads['reference-reconstruction'] = portable.lower(source, 'geometry',
                                                       dict(**bank, **context(base + counts['reference'])))
    for entry, root, extra in [('surface', 'native_structure', sum(counts.values())),
                               ('rig-construction', 'native_structure', 0),
                               ('reference-correspondence', 'reference_observation', counts['reference'])]:
        heads[entry] = portable.lower(source, 'sequence', dict(tokens=s['tokens'], **context(base + extra)), root=root)
    for g in heads.values():
        validate_graph(g, **limits)
    _require({p['owned_name'] for g in heads.values() for p in g['parameters'].values()} == set(slots),
             'Geometry production and acquisition have different model slots')
    return selected, s, source, heads


def geometry_template(spec, resource_profile, *, architecture_limits=None, maximum_proposal_bytes=1 << 20, reference_surface=False):
    """Build the eight shared-slot roles without approval, originals, keys or parameters."""
    limits=deepcopy(_LIMITS if architecture_limits is None else architecture_limits)
    _require(set(limits)==set(_LIMITS) and all(type(v) is int and v>0 for v in limits.values()) and
             type(maximum_proposal_bytes) is int and maximum_proposal_bytes>0,
             "Actual signed native geometry architecture and request budget required")
    profile, shapes, source, heads = _product(spec, resource_profile, limits)
    stages, graphs, components = [], {}, []
    base = shapes['brief_tokens'][1] + shapes['labels'][1]

    def start(*keys):
        return Join(source['parameters'], {k: shapes[k] for k in keys})

    def finish(name, b, objective, outputs, losses, root='', media='', typed=False):
        graph = b.finish(outputs)
        graph.update(entry='media.velocity' if objective == 'flow' else objective,
                     owned_architecture=digest(source['architecture']))
        graphs[name] = graph
        stages.append(dict(entry=name, corpus=name, inputs={k: k for k in graph['inputs']},
                           weight=1, objectives=losses))
        components.append(dict(component=name, objective=objective, sequence_root=root, media_root=media,
                               **({'requires_native_construction': True} if typed else {})))

    def direction(b, typed=False, stem=None):
        width = spec.context_width
        x = b.apply(heads['context'], tokens='brief_tokens')['context']
        mask = b.reshape(b.binary('not_equal', 'brief_tokens', scalar=0), [1, 1, 1, shapes['brief_tokens'][1]])
        if typed:
            fields = b.apply(heads['native-construction'], **{k: k for k in _TYPED})
            return b.concatenate([x, fields['context']], 1), b.concatenate([mask, fields['mask']], 3)
        x, mask = b.pad(x, [1, base, width]), b.pad(mask, [1, 1, 1, base])
        if not stem:
            return x, mask
        images = stem + '_images'
        _, views, *extent = shapes[images]
        shape = [views, *extent]
        graph = portable.lower(source, f'geometry.{stem}-context', dict(media=shape))
        fields = b.apply(graph, media=b.reshape(images, shape))['context']
        length = b.shapes[fields][1]
        # Production reserves reference slots BEFORE the depth slots.
        # An absent reference must not shift a depth view to the wrong offset.
        if stem == 'depth':
            n = heads['surface']['inputs']['native']['shape'][1] - views * length
            x, mask = b.pad(x, [1, n, width]), b.pad(mask, [1, 1, 1, n])
        fields = b.reshape(fields, [1, views, length, width])
        position = [(math.sin if i % 2 == 0 else math.cos)(v * math.exp(-math.log(10000.) * (i // 2 * 2) / width))
                    for v in range(views) for i in range(width)]
        fields = b.binary('add', fields, b.constant([1, views, 1, width], position))
        active = b.reshape(stem + '_valid', [1, views, 1, 1])
        fields = b.reshape(b.binary('mul', fields, active), [1, views * length, width])
        valid = b.node('expand', [active], [1, views, length, 1], shape=[1, views, length, 1])
        valid = b.reshape(valid, [1, 1, 1, views * length])
        return b.concatenate([x, fields], 1), b.concatenate([mask, valid], 3)

    def ce(output='logits', target='targets', axis=2):
        return dict(kind='cross_entropy', output=output, target=target, class_axis=axis, ignore_index=-100, weight=1)

    for name in ('geometry', 'reference-reconstruction'):
        ref = name == 'reference-reconstruction'
        b = start('brief_tokens', 'tokens', 'vertices', 'joints', *(('reference_images', 'reference_valid') if ref else ()))
        x, mask = direction(b, stem='reference' if ref else None)
        outputs = b.apply(heads[name], tokens='tokens', vertices='vertices', joints='joints', native=x, native_mask=mask)
        losses = [ce(), ce('vertex_pointer', 'vertex_target', 3), ce('joint_parent_pointer', 'joint_parent_target')]
        for head in (*_CONTINUOUS, 'skin_weights'):
            losses.append(dict(kind='mse', output=head, target=head, validity=head + '_valid', weight=1))
        finish(name, b, 'geometry', outputs, losses)

    for name, head, stem in (('native-surface', 'surface', 'reference' if reference_surface else None), ('solid-depth-construction', 'surface', 'depth'),
                             ('reference-correspondence', 'reference-correspondence', 'reference'),
                             ('native-conditioning', 'rig-construction', None)):
        typed = name == 'native-conditioning'
        extra = (stem + '_images', stem + '_valid') if stem else (_TYPED if typed else ())
        b = start('brief_tokens', 'tokens', *extra)
        x, mask = direction(b, typed, stem)
        count = heads[head]['inputs']['native']['shape'][1]
        if head == 'surface' and stem != 'depth':
            x, mask = b.pad(x, [1, count, spec.context_width]), b.pad(mask, [1, 1, 1, count])
        logits = b.apply(heads[head], tokens='tokens', native=x, native_mask=mask)
        finish(name, b, 'sequence', logits, [ce()],
               'reference_observation' if name == 'reference-correspondence' else 'native_structure', typed=typed)

    b = start('media')
    latent = b.apply(heads['texture-encode'], media='media')['latent']
    decoded = b.apply(heads['texture-decode'], latent=latent)['media']
    finish('surface-codec', b, 'codec', dict(reconstruction=decoded),
           [dict(kind='l1', output='reconstruction', target='media', weight=1)], media=_SURFACE)
    b = start('brief_tokens', 'material', 'state', 'time')
    x, mask = direction(b)
    x = b.apply(heads['texture-material'], native=x, material='material')['context']
    mask = b.concatenate([mask, b.constant([1, 1, 1, 1], [1])], 3)
    outputs = b.apply(heads['texture-flow'], native=x, native_mask=mask, state='state', time='time')
    finish('surface-flow', b, 'flow', outputs, [dict(kind='mse', output='velocity',
           target='target_velocity', weight=1)], media=_SURFACE)

    table = parameters(source['parameters'])
    lineage = dict(author='asterion-developed', purpose='initial-owned-acquisition', geometryProfile=profile,
                   ownedArchitecture=spec.record(), acquisitionComponents=components,
                   parameterNames={k: k.removeprefix('parameter/') for k in table})
    arch = GraphArchitecture('E03', graphs, table, {k: boundary('E03', k, g) for k, g in graphs.items()},
                             lineage, limits)
    result = dict(architecture=arch.record(), stages=stages)
    _require(len(canonical(result)) < maximum_proposal_bytes, 'The geometry topology exceeds the actual signed native request budget')
    return result


def _fields(graph, stage):
    shapes = {k: v['shape'] for k, v in graph['inputs'].items()}
    outputs = {n['id']: n['shape'] for n in graph['nodes']}
    for loss in stage['objectives']:
        shape = outputs[graph['outputs'][loss['output']]]
        shapes[loss['target']] = shape[:-1] if loss['kind'] == 'cross_entropy' else shape
        if 'validity' in loss:
            shapes[loss['validity']] = shape
    return shapes


def geometry_proposal(spec, resource_profile, owned_assets, *, approval_binding, steps, seed,
                      checkpoint_every, learning_rate, weight_decay=.01, gradient_clip=1.,
                      maximum_sample_bytes=1 << 20):
    """Select the V2 schedule, not a signing grant, original bank or fitted state."""
    _require(type(approval_binding) is str and re.fullmatch('[a-f0-9]{64}', approval_binding)
             and approval_binding != '0' * 64, 'Independent approval binding required')
    _require(type(steps) is int and 8 <= steps <= 10_000_000 and type(seed) is int and 0 <= seed < 2**64
             and type(checkpoint_every) is int and 1 <= checkpoint_every <= 64
             and type(maximum_sample_bytes) is int and 1 <= maximum_sample_bytes <= 1 << 20,
             'Every E03 role must be visited within its actual acquisition grant')
    _require(all(type(x) in (float, int) and abs(x) <= 1e4 for x in (learning_rate, gradient_clip, weight_decay))
             and 1e-10 <= learning_rate <= 1 and 0 <= weight_decay <= 1 and learning_rate * weight_decay < 1
             and 1e-9 <= gradient_clip <= 1e4, 'Unsupported native E03 optimizer')
    template = geometry_template(spec, resource_profile)
    _require(type(owned_assets) is dict and type(owned_assets.get('tokenizer')) is dict and
             isinstance(owned_assets['tokenizer'].get('merges'), (list, tuple)),
             'E03 requires the actual selected literal tokenizer')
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
    if 'initialGeometry' in owned_assets:
        # Keep the actual, exact mesh text (including number spelling). The
        # retained sample index pins its digest. Camera originals stay in the
        # independently verified signed acquisition pages, never in this selector.
        initial = owned_assets['initialGeometry']
        _require(type(initial) is dict and set(initial) == {'mesh', 'declaredBoundaries'} and
                 type(initial['mesh']) is str and 0 < len(initial['mesh'].encode()) <= 1 << 18 and
                 type(initial['declaredBoundaries']) is list and 1 <= len(initial['declaredBoundaries']) <= 64 and
                 all(type(v) is str and v.strip() and len(v.encode()) <= 2048 for v in initial['declaredBoundaries']),
                 'Exact measured mesh and explicit private study limits required')
        try:
            mesh = json.loads(initial['mesh'])
        except (ValueError, RecursionError) as error:
            raise OwnedFault('invalid_geometry_bootstrap', 'Unreadable measured mesh') from error
        _require(isinstance(mesh, dict) and set(mesh) == {'surface', 'triangles', 'parents'} and
                 isinstance(mesh['surface'], dict) and set(mesh['surface']) == {*_CONTINUOUS, 'skin_weights'} and
                 all(isinstance(v, list) and v for v in [mesh['triangles'], mesh['parents'], *mesh['surface'].values()]),
                 'Incomplete measured geometry source')
        arch['source']['ownedAssets']['initialGeometry'] = deepcopy(initial)
    for stage in template['stages']:
        sizes = _fields(arch['programs'][stage['entry']], stage)
        _require(sum(math.prod(s) for s in sizes.values()) * 4 <= maximum_sample_bytes,
                 'Geometry fields exceed the signed sample grant')
    plan = dict(steps=steps, seed=seed, checkpoint_every=checkpoint_every, learning_rate=learning_rate,
                weight_decay=weight_decay, gradient_clip=gradient_clip, maximum_sample_bytes=maximum_sample_bytes,
                device='cpu', stages=template['stages'])
    proposal = dict(architecture=arch, acquisition=plan)
    _require(len(canonical(proposal)) < 1 << 20, 'The geometry proposal exceeds the signed request ceiling')
    return proposal


def verify_geometry_proposal(proposal, *, approval_binding):
    """Return ordinary tensor heads only after reselecting all edges and objectives."""
    try:
        source = proposal['architecture']['source']
        spec = Architecture.from_record(source['ownedArchitecture'])
        profile = source['geometryProfile']
        plan = proposal['acquisition']
        args = {k: plan[k] for k in ('steps', 'seed', 'checkpoint_every', 'learning_rate',
                                     'weight_decay', 'gradient_clip', 'maximum_sample_bytes')}
        expected = geometry_proposal(spec, profile, source['ownedAssets'], approval_binding=approval_binding, **args)
        _require(canonical(expected) == canonical(proposal), 'Geometry selection, evidence roles or schedule changed')
        *_, heads = _product(spec, profile)
        return {f"owned/{profile['id']}/{entry}": graph for entry, graph in heads.items()}
    except (ValueError, KeyError, TypeError, OverflowError) as error:
        raise OwnedFault('invalid_geometry_bootstrap', 'Incomplete signed geometry selection') from error


def geometry_observation(proposal, role, originals, annotations, *, approval_binding, label_roots=()):
    """Bind the exact raster originals to a V2 private observation page.

    Native acquisition decodes each selected byte stream on fit and every
    verified reopen, never accepting replacement pixels, view masks, depth
    features, or held-out depth. Label roots are separate authorized hashes,
    not media aliases; the ordinary journal independently enforces the grant.
    """
    verify_geometry_proposal(proposal, approval_binding=approval_binding)
    profile = proposal['architecture']['source']['geometryProfile']
    stages = proposal['acquisition']['stages']
    depth = role == 'solid-depth-construction'
    texture = role == 'surface-codec'
    _require(depth or texture or role in ('reference-correspondence', 'reference-reconstruction'),
             'Expected a geometry role with original rasters')
    count = (profile['solid_reconstruction']['maximumSources'] if depth else
             1 if texture else profile['references']['maximum_views'])
    _require(type(originals) in (tuple, list) and 1 <= len(originals) <= count and
             type(label_roots) in (tuple, list) and len(originals) + len(label_roots) <= 16 and
             all(type(x) is bytes and 0 < len(x) < (1 << (20 if depth else 19)) for x in originals) and
             sum(map(len, originals)) < 1 << 20 and all(type(pin) is str and
             re.fullmatch('[a-f0-9]{64}', pin) and pin != '0' * 64 for pin in label_roots),
             'Expected bounded original byte sequences and independent annotation roots')
    index = next(i for i, stage in enumerate(stages) if stage['corpus'] == role)
    stage = stages[index]
    expected = _fields(proposal['architecture']['programs'][stage['entry']], stage)
    derived = {'media'} if texture else ({'depth_images', 'depth_valid'} if depth else
                                        {'reference_images', 'reference_valid'})
    _require(type(annotations) is dict and set(annotations) == set(expected) - derived,
             'Only independent supervision, never precomputed raster or mask fields')
    for name, field in annotations.items():
        _require(type(field) is dict and set(field) == {'dtype', 'shape', 'values'} and
                 field['shape'] == expected[name] and field['dtype'] in ('int32', 'f32le') and
                 isinstance(field['values'], (list, tuple)) and len(field['values']) == math.prod(expected[name]),
                 'Incomplete measured geometry field')
    evidence = [sha256(raw).hexdigest() for raw in originals] + list(label_roots)
    _require(len(set(evidence)) == len(evidence), 'Repeated geometry source or label')
    records = []
    for raw in originals:
        if depth:
            try:
                text = raw.decode('utf-8')
                obj = json.loads(text)
                _require(type(obj) is dict and obj.get('schema') == 'asterion.depth-observations/1'
                         and type(obj.get('independentPartition')) is dict and
                         obj['independentPartition'].get('schema') == 'asterion.depth-independent-partition/1'
                         and obj['independentPartition'].get('role') == 'fit',
                         'An explicit fitting source is required; no protected depth original belongs in training')
            except (ValueError, RecursionError) as error:
                raise OwnedFault('invalid_geometry_bootstrap', 'Unreadable original depth document') from error
            records.append(text)
        else:
            codec = ('png' if raw.startswith(b'\x89PNG\r\n\x1a\n') else 'jpeg' if raw.startswith(b'\xff\xd8\xff')
                     else 'webp' if raw.startswith(b'RIFF') and raw[8:12] == b'WEBP' else None)
            _require(codec, 'Expected an original PNG, JPEG or WebP observation')
            records.append(dict(codec=codec, bytes=raw.hex()))
    sample = dict(stage=f'stage-{index}', evidence=evidence, geometryOriginals=records, fields=deepcopy(annotations))
    _require(len(canonical(sample)) <= 4 << 20, 'The geometry observation exceeds the private sample page')
    return sample
