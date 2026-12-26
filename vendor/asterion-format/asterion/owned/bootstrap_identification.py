"""E08 Identification: build-time shapes of the native, journaled curriculum.

This emits no grants, trainable values, accepted identity, registry, calibrator,
or package. Reuse the production perception, intent, construction adapters and
the knowledge decoder with their exact constructor names and shape contracts.
The selected image bytes are supplied by the host; retained V2 samples must
replay those bytes under the same signed acquisition authority.
"""
from __future__ import annotations

from copy import deepcopy
from hashlib import sha256
import math
import re

from . import portable
from .bootstrap_media import Join, boundary, media_shapes, parameters
from .contracts import Architecture, OwnedFault, canonical, digest
from .graph_contract import GraphArchitecture, validate_graph
from .tokenization import ByteTokenizer

_LIMITS = dict(maximum_nodes=4096, maximum_parameters=4096, maximum_tensor_elements=1 << 20,
               maximum_total_elements=4 << 20)
_ROLES = ('perception', 'native-observation', 'native-conditioning', 'observation-correction')


def _require(ok, message):
    if not ok:
        raise OwnedFault('invalid_identification_bootstrap', message)


def _shapes(spec):
    # Reuse the actual common adapters and sequence block shapes. E08 has
    # a perception pyramid, not a flow/codec or an extra frozen generator.
    shared = media_shapes(spec, roots=('knowledge',), stem='unused.', dimensions=2)
    table = {k: v for k, v in shared.items() if k.startswith(('intent.', 'construction.', 'knowledge.'))}
    for key, row in shared.items():
        if key.startswith('knowledge.blocks.'):
            table[key.removeprefix('knowledge.')] = row.copy()

    def affine(name, *shape):
        table[name + '.weight'] = dict(shape=list(shape), dtype='f32le')
        table[name + '.bias'] = dict(shape=[shape[0]], dtype='f32le')

    incoming = spec.input_channels
    for i, size in enumerate(spec.codec_widths):
        affine(f'stages.{i}.0', size, incoming, 3, 3)
        for name in ('norm1', 'norm2'):
            affine(f'stages.{i}.1.{name}', size)
        for name in ('first', 'second'):
            affine(f'stages.{i}.1.{name}', size, size, 3, 3)
        affine(f'projections.{i}', spec.width, size, 1, 1)
        incoming = size
    table['queries'] = dict(shape=[spec.instances, spec.width], dtype='f32le')
    for key, n in [('region_context', spec.context_width), ('classification', spec.region_classes + 1),
                   ('mask_embedding', spec.width), ('box', 4), ('landmarks', 3 * spec.landmarks),
                   ('knownness', 1), ('variance', 4), ('evidence_context', spec.context_width)]:
        affine(key, n, spec.width)
    affine('depth', 2, spec.width, 1, 1)
    return table


def _inputs(spec, profile):
    n, labels = (profile['construction'][k] for k in ('nodes', 'label_tokens'))
    context, tokens = profile['context_capacity'], profile['token_capacity']
    return dict(brief_tokens=[1, context], image=[1, spec.input_channels, *profile['extent']],
                labels=[1, n, labels], fields=[1, n, 16], adjacency=[1, n, n], valid=[1, n],
                tokens=[1, tokens], features=[1, spec.instances, spec.width],
                native=[1, context + n, spec.context_width])


def actual_graph_limits(programs, bank=None):
    """Structural evidence extent, never simultaneous numerical residency."""
    nodes=params=tensor=total=0
    for graph in programs.values():
        rows=[*graph['inputs'].values(),*graph['parameters'].values(),*graph['nodes']]
        counts=[math.prod(row['shape']) for row in rows]
        nodes=max(nodes,len(graph['nodes']));params=max(params,len(graph['parameters']))
        tensor=max(tensor,max(counts));total=max(total,sum(counts))
    return dict(maximum_nodes=nodes,maximum_parameters=max(params,len(bank or {})),
                maximum_tensor_elements=tensor,maximum_total_elements=total)


def _product(spec, profile, *, exact_limits=False):
    source = dict(architecture=spec.record(), parameters=_shapes(spec))
    if profile.get('supervision') == 'observed-2d-regions/1':
        source['parameters'] = {k:v for k,v in source['parameters'].items() if not k.startswith(('depth.', 'variance.'))}
    shapes = _inputs(spec, profile)
    c = profile['context_capacity']
    total = shapes['native'][1] + spec.instances
    heads = {
        'context': portable.lower(source, 'intent', {'tokens': shapes['brief_tokens']}),
        'native-construction': portable.lower(source, 'native.construction',
            {k: shapes[k] for k in ('labels', 'fields', 'adjacency', 'valid')}),
        'perception': portable.lower(source, 'perception',
            {'image': shapes['image'], 'native': [1, c, spec.context_width]}),
        'evidence-context': portable.lower(source, 'perception.context',
            {k: shapes[k] for k in ('features', 'native')}),
        'native-evidence': portable.lower(source, 'sequence',
            {'tokens': shapes['tokens'], 'native': [1, total, spec.context_width],
             'native_mask': [1, 1, 1, total]}, root='knowledge'),
    }
    limits=actual_graph_limits(heads,source["parameters"]) if exact_limits else _LIMITS
    for graph in heads.values():
        validate_graph(graph, **limits)
    _require({slot['owned_name'] for g in heads.values() for slot in g['parameters'].values()}
             == set(source['parameters']), 'Unreachable or missing owned perception parameters')
    return source, heads


def _curriculum(spec, profile, source, heads):
    shapes = _inputs(spec, profile)
    programs, components, stages = {}, [], []
    count = profile['context_capacity']
    for role in _ROLES:
        perception = role == 'perception'
        names = ['image', 'brief_tokens']
        if not perception:
            names.extend(('tokens', 'labels', 'fields', 'adjacency', 'valid'))
        inputs = {k: shapes[k] for k in names}
        # A previous disputed interpretation is an explicit part of the
        # correction context. It is not the supervised corrected sequence.
        prior = ('prior_tokens' if role == 'observation-correction' else
                 'condition_tokens' if role == 'native-conditioning' else None)
        if prior:
            inputs[prior] = [1, count // 2]
            inputs['brief_tokens'] = [1, count - count // 2]
        b = Join(source['parameters'], inputs)
        if prior:
            for column in ('brief_tokens', prior):
                b.inputs[column]['conversion'] = deepcopy(heads['context']['inputs']['tokens']['conversion'])
            brief = b.concatenate(['brief_tokens', prior], 1)
        else:
            brief = 'brief_tokens'
        intent = b.apply(heads['context'], tokens=brief)['context']
        outputs = b.apply(heads['perception'], select=None if perception else ['features'],
                          image='image', native=intent)
        if perception:
            # Independent query-aligned measurements only. No knownness
            # target is synthesized from missing taxonomy/Character support.
            del outputs['features']
            points = outputs['landmarks']
            outputs['positions'] = b.slice(points, [0, 0, 0, 0], [1, spec.instances, spec.landmarks, 2])
            outputs['visibility'] = b.slice(points, [0, 0, 0, 2], [1, spec.instances, spec.landmarks, 1])
            losses = [dict(output='class_logits', kind='cross_entropy', target='classes',
                           class_axis=2, ignore_index=-100, weight=1)]
            for name, kind, target, valid in (
                    ('mask_logits', 'binary_cross_entropy', 'masks', 'mask_valid'),
                    ('knownness', 'binary_cross_entropy', 'knownness', 'knownness_valid'),
                    ('boxes', 'mse', 'boxes', 'boxes_valid'),
                    ('variance', 'mse', 'box_variance', 'boxes_valid'),
                    ('positions', 'l1', 'positions', 'positions_valid'),
                    ('visibility', 'binary_cross_entropy', 'visibility', 'visibility_valid'),
                    ('relative_inverse_depth', 'l1', 'inverse_depth', 'depth_valid'),
                    ('depth_variance', 'mse', 'depth_variance', 'depth_valid')):
                if name in outputs:
                    losses.append(dict(output=name, kind=kind, target=target, validity=valid, weight=1))
        else:
            typed = b.apply(heads['native-construction'], labels='labels', fields='fields',
                            adjacency='adjacency', valid='valid')
            context = b.concatenate([intent, typed['context']], 1)
            fused = b.apply(heads['evidence-context'], native=context, features=outputs['features'])['context']
            mask = b.reshape(b.binary('not_equal', brief, scalar=0), [1, 1, 1, count])
            queries = b.constant([1, 1, 1, spec.instances], [1] * spec.instances)
            mask = b.concatenate([mask, typed['mask'], queries], 3)
            outputs = b.apply(heads['native-evidence'], tokens='tokens', native=fused, native_mask=mask)
            losses = [dict(output='logits', kind='cross_entropy', target='targets',
                           class_axis=2, ignore_index=-100, weight=1)]
        objective = 'perception' if perception else 'sequence'
        graph = b.finish(outputs)
        graph.update(entry=objective, owned_architecture=digest(source['architecture']))
        programs[role] = graph
        components.append(dict(component=role, objective=objective, media_root='',
                               sequence_root='' if perception else 'knowledge',
                               requires_native_construction=not perception))
        stages.append(dict(entry=role, corpus=role, weight=1,
                           inputs={k: k for k in b.inputs}, objectives=losses))
    return programs, components, stages


def identification_proposal(spec, profile, assets, *, approval_binding, steps, seed,
                            checkpoint_every, learning_rate, weight_decay=.01, gradient_clip=1.,
                            maximum_sample_bytes=1 << 20):
    """Lower a bounded, approved E08 selection; do not identify or calibrate."""
    _require(isinstance(spec, Architecture) and spec.profile == 'E08' and spec.input_channels in (3, 4)
             and 1 <= len(spec.codec_widths) <= 16 and spec.depth <= 4096 and spec.context_width % 2 == 0,
             'Expected a supported E08 recognition architecture')
    _require(type(profile) is dict and type(profile.get('id')) is str
             and re.fullmatch('[a-zA-Z0-9_-]{1,64}', profile['id'])
             and type(profile.get('construction')) is dict and isinstance(profile.get('extent'), (tuple, list))
             and len(profile['extent']) == 2, 'Expected one recognition resource selection')
    required = profile['construction']
    dims = (*profile['extent'], profile.get('token_capacity'), profile.get('context_capacity'),
            required.get('nodes'), required.get('label_tokens'), spec.instances, spec.landmarks)
    _require(all(type(v) is int and 0 < v <= 1 << 20 for v in dims) and profile['context_capacity'] >= 2
             and all(math.prod(shape) <= 1 << 20 for shape in _inputs(spec, profile).values())
             and math.prod(profile['extent']) * spec.instances <= 4 << 20
             and spec.vocabulary * profile['token_capacity'] <= 1 << 20
             and spec.vocabulary * max(spec.width, spec.context_width) <= 1 << 20,
             'Image, token or construction bounds exceed the native profile')
    _require(type(approval_binding) is str and re.fullmatch('[a-f0-9]{64}', approval_binding)
             and approval_binding != '0' * 64, 'An exact approved construction selection is required')
    _require(type(steps) is int and 4 <= steps <= 10_000_000 and type(seed) is int and 0 <= seed < 2**64
             and type(checkpoint_every) is int and 1 <= checkpoint_every <= 64
             and type(maximum_sample_bytes) is int and 1 <= maximum_sample_bytes <= 1 << 20,
             'Steps must cover the four required roles and fit the native journal')
    _require(all(type(v) in (float, int) and math.isfinite(v) for v in (learning_rate, gradient_clip, weight_decay))
             and 1e-10 <= learning_rate <= 1 and 0 <= weight_decay <= 1 and learning_rate * weight_decay < 1
             and 1e-9 <= gradient_clip <= 1e4, 'Invalid native optimizer bounds')
    _require(type(assets) is dict and type(assets.get('tokenizer')) is dict and
             isinstance(assets['tokenizer'].get('merges'), (tuple, list)), 'Selected literal tokenizer required')
    merges = assets['tokenizer']['merges']
    _require(len(merges)+264 <= spec.vocabulary, 'Vocabulary does not cover the selected tokenizer')
    sizes, total = {i: 1 for i in range(8, 264)}, 256
    for i, pair in enumerate(merges):
        _require(isinstance(pair, (tuple, list)) and len(pair) == 2 and
                 all(type(v) is int and v in sizes for v in pair), 'Invalid tokenizer dependency')
        sizes[264+i] = sizes[pair[0]] + sizes[pair[1]]
        total += sizes[264+i]
        _require(total <= 65536, 'Tokenizer exceeds the bounded bootstrap envelope')
    ByteTokenizer(merges)
    originals = assets.get('initialRecognition')
    _require(isinstance(originals, dict) and 1 <= len(originals) <= 16,
             'Select signed original pictures, not externally prepared parameters')
    for sha, codec in originals.items():
        _require(type(sha) is str and re.fullmatch('[a-f0-9]{64}', sha) and sha != '0' * 64
                 and codec in ('png', 'jpeg', 'webp'), 'Expected an exact selected image digest and codec')
    source, heads = _product(spec, profile)
    programs, components, stages = _curriculum(spec, profile, source, heads)
    for graph in programs.values():
        _require(sum(math.prod(row['shape']) * 4 for row in graph['inputs'].values()) <= maximum_sample_bytes,
                 'Even the input tensors exceed the exact E08 sample grant')
    table = parameters(source['parameters'])
    lineage = dict(author='asterion-developed', purpose='initial-owned-acquisition', approvalBinding=approval_binding,
                   ownedArchitecture=spec.record(), ownedAssets=deepcopy(assets),
                   acquisitionComponents=components, recognitionProfile=deepcopy(profile),
                   parameterNames={k: k.removeprefix('parameter/') for k in table})
    if profile.get('supervision') == 'observed-2d-regions/1':
        lineage['recognitionSupervision'] = profile['supervision']
    arch = GraphArchitecture('E08', programs, table, {k: boundary('E08', k, g) for k, g in programs.items()},
                             lineage, _LIMITS)
    plan = dict(steps=steps, seed=seed, checkpoint_every=checkpoint_every, learning_rate=learning_rate,
                weight_decay=weight_decay, gradient_clip=gradient_clip, maximum_sample_bytes=maximum_sample_bytes,
                device='cpu', stages=stages)
    result = dict(architecture=arch.record(), acquisition=plan)
    _require(len(canonical(result)) < 1 << 20, 'The signed E08 selection exceeds the V2 envelope')
    return result


def verify_identification_proposal(proposal, *, approval_binding):
    """Independent regeneration, including every port and supervision path."""
    try:
        source = proposal['architecture']['source']
        spec = Architecture.from_record(source['ownedArchitecture'])
        profile = source['recognitionProfile']
        args = {k: proposal['acquisition'][k] for k in ('steps', 'seed', 'checkpoint_every',
                'learning_rate', 'weight_decay', 'gradient_clip', 'maximum_sample_bytes')}
        fresh = identification_proposal(spec, profile, source['ownedAssets'], approval_binding=approval_binding, **args)
        _require(canonical(fresh) == canonical(proposal), 'Altered E08 graph, training selection or measured role')
        return {f"owned/{profile['id']}/{name}": graph for name, graph in _product(spec, profile)[1].items()}
    except (ValueError, KeyError, TypeError, OverflowError) as error:
        raise OwnedFault('invalid_identification_bootstrap', 'Incomplete signed E08 selection') from error

def identification_sample(proposal, role, original, annotations, *, approval_binding):
    """Keep the original in its own immutable journal page, not in the model.

    The native reader reproduces the image tensor from the exact selected
    original on both fit and reopen. Only independent annotations and
    conditioning fields are accepted from the evidence host.
    """
    verify_identification_proposal(proposal, approval_binding=approval_binding)
    _require(role in _ROLES and type(annotations) is dict and type(original) is bytes
             and 0 < len(original) < 1 << 19, 'Bounded source and recognition role required')
    source = proposal['architecture']['source']
    sha = sha256(original).hexdigest()
    codec = source['ownedAssets']['initialRecognition'].get(sha)
    _require({'png': original.startswith(b'\x89PNG\r\n\x1a\n'),
              'jpeg': original.startswith(b'\xff\xd8\xff'),
              'webp': original.startswith(b'RIFF') and original[8:12] == b'WEBP'}.get(codec),
             'The original is missing or its exact approved codec does not match')
    index = _ROLES.index(role)
    stage = proposal['acquisition']['stages'][index]
    keys = set(stage['inputs'].values()) - {'image'}
    for loss in stage['objectives']:
        keys.add(loss['target'])
        if 'validity' in loss:
            keys.add(loss['validity'])
    _require(keys == set(annotations), 'Expected only the precise supervised fields of the E08 selection')
    row = dict(stage=f'stage-{index}', evidence=[sha], recognition=original.hex(), fields=deepcopy(annotations))
    _require(len(canonical(row)) <= 1 << 20, 'Image and annotations exceed one private source page')
    return row
