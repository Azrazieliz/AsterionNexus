"""E09 initial acquisition on the owned program and observation decoders.

These unsigned graphs do not authorize any originals, construct a Knowledge
instance, or attest to Motion. The existing independent witness and ordered
first-edition gates remain downstream of checkpoint generation.
"""
from __future__ import annotations

from copy import deepcopy
import math
import re

from . import portable
from .bootstrap_media import Join, boundary, media_shapes, parameters
from .contracts import Architecture, OwnedFault, canonical, digest
from .graph_contract import GraphArchitecture, validate_graph
from .tokenization import ByteTokenizer

_LIMITS = dict(maximum_nodes=4096, maximum_parameters=4096,
               maximum_tensor_elements=1 << 20, maximum_total_elements=4 << 20)
_MEDIA = {'image': 2, 'audio': 1, 'video': 3}
_TYPED = ('labels', 'fields', 'adjacency', 'valid')
_ROLES = ('native-construction', 'operator-induction', 'source-image', 'source-audio',
          'source-video', 'source-geometry', 'source-text', 'architecture-synthesis')


def _require(ok, message):
    if not ok:
        raise OwnedFault('invalid_creator_bootstrap', message)


def _selection(spec, profile, exact_resources=False):
    """Project only the dimensions needed by actual E09 weighted paths."""
    # Larger signed topology profiles derive resource extents from actual
    # graphs; historical profiles retain their byte-exact old validation.
    cap = (1 << 53)-1 if exact_resources else _LIMITS['maximum_tensor_elements']
    _require(type(spec) is Architecture and spec.profile == 'E09' and spec.input_channels == 4 and
             not spec.context_width % 2 and spec.vocabulary >= 264 and (exact_resources or spec.depth <= 100) and
             len(spec.codec_widths) <= 16 and all(n <= cap for n in
             (spec.memory_slots, spec.window, spec.sample_rate, spec.region_classes, spec.latent_channels,
              spec.landmarks, spec.instances, spec.source_audio_channels)) and
             spec.vocabulary * max(spec.width, spec.context_width) <= cap and
             max(spec.width, spec.context_width)**2 * 4 <= cap and
             all(n**2 * 27 <= cap for n in spec.codec_widths),
             'Expected a bounded E09 topology with RGBA observations and paired positional channels')
    _require(type(profile) is dict and isinstance(profile.get('id'), str) and
             re.fullmatch(r'[A-Za-z0-9._-]{1,128}', profile['id']) and
             type(profile.get('observation_profiles')) is dict,
             'Expected an E09 resource profile')
    selected = profile['observation_profiles']
    _require(set(selected) == {*_MEDIA, 'geometry', 'text'} and
             all(type(p) is dict for p in selected.values()) and
             type(selected['geometry'].get('construction_profile')) is dict,
             'File Creator requires five distinct observation routes')
    context, tokens = profile.get('context_capacity'), profile.get('token_capacity')
    nodes, labels = (selected['geometry']['construction_profile'].get(k) for k in ('nodes', 'label_tokens'))
    _require(all(type(x) is int and 0 < x <= cap for x in (context, tokens, nodes, labels)) and
             context >= 3 and tokens * spec.vocabulary <= cap and nodes * labels * spec.context_width <= cap and
             (context + nodes) * spec.context_width <= cap and nodes**2 <= cap,
             'E09 sequence or construction extent exceeds native bounds')
    routes = dict(text={}, geometry=dict(construction_profile=dict(nodes=nodes, label_tokens=labels)))
    stride = 2 ** len(spec.codec_widths)
    counts = dict(text=0, geometry=nodes)
    for modality, rank in _MEDIA.items():
        extent = selected[modality].get('source_extent')
        channels = spec.source_audio_channels if modality == 'audio' else spec.input_channels
        _require(isinstance(extent, (list, tuple)) and len(extent) == rank + 1 and
                 all(type(x) is int and 0 < x <= cap for x in extent) and extent[0] == channels and
                 math.prod(extent) <= cap and channels * spec.codec_widths[0] * 3**rank <= cap,
                 'Expected matched raw source channels, rank and extent')
        counts[modality] = math.prod((n + stride - 1) // stride for n in extent[1:])
        _require((context + counts[modality]) * spec.context_width <= cap,
                 'Source positions exceed native conditioning capacity')
        routes[modality] = dict(source_extent=list(extent))
    result = dict(id=profile['id'], context_capacity=context, token_capacity=tokens,
                  observation_profiles=routes)
    if 'induction_obligation_width' in profile:
        width = profile['induction_obligation_width']
        _require(type(width) is int and 0 < width <= cap and tokens * width <= cap,
                 'Actual semantic induction-label width is outside native extent')
        result['induction_obligation_width'] = width
    return result, counts


def _exact_limits(graphs):
    graphs=tuple(graphs)
    extents=[[math.prod(row['shape']) for row in (*g['inputs'].values(),*g['parameters'].values(),*g['nodes'])] for g in graphs]
    return dict(maximum_nodes=max(len(g['nodes']) for g in graphs),
                maximum_parameters=len(set().union(*(set(g['parameters']) for g in graphs))),
                maximum_tensor_elements=max(max(e) for e in extents),
                maximum_total_elements=max(sum(e) for e in extents))


def _product(spec, profile, exact_resources=False):
    selected, counts = _selection(spec, profile, exact_resources)
    slots = media_shapes(spec, roots=('program', 'observation'))

    def layer(name, size, *tail):
        slots[name + '.weight'] = dict(shape=[size, *tail], dtype='f32le')
        slots[name + '.bias'] = dict(shape=[size], dtype='f32le')

    for head, output in (('obligation', selected.get('induction_obligation_width',spec.context_width)), ('family', 16), ('cost', 3), ('parameter', 8)):
        layer(head, output, spec.width)
    routes = selected['observation_profiles']
    for modality, rank in _MEDIA.items():
        incoming = routes[modality]['source_extent'][0]
        for i, current in enumerate(spec.codec_widths):
            stage = f'{modality}_source.stages.{i}'
            layer(stage + '.0', current, incoming, *([3] * rank))
            for norm in ('norm1', 'norm2'):
                layer(stage + '.1.' + norm, current)
            for conv in ('first', 'second'):
                layer(stage + '.1.' + conv, current, current, *([3] * rank))
            incoming = current
        layer(modality + '_source.project', spec.context_width, incoming, *([1] * rank))
    source = dict(architecture=spec.record(), parameters=slots)
    context, tokens = selected['context_capacity'], selected['token_capacity']
    shape = routes['geometry']['construction_profile']
    nodes = shape['nodes']
    typed = dict(labels=[1, nodes, shape['label_tokens']], fields=[1, nodes, 16],
                 adjacency=[1, nodes, nodes], valid=[1, nodes])
    heads = {'context': portable.lower(source, 'intent', {'tokens': [1, context]}),
             'observed-geometry-fields': portable.lower(source, 'native.construction', typed)}
    for modality in _MEDIA:
        heads[modality + '-source-features'] = portable.lower(source, 'creator.source.' + modality,
            {'media': [1, *routes[modality]['source_extent']]})
    for role in _ROLES:
        modality = role.removeprefix('source-') if role.startswith('source-') else None
        count = context + counts.get(modality, 0)
        entry = 'creator' if role == 'operator-induction' else 'sequence'
        root = 'observation' if modality else 'program'
        key = modality + '-source-interpretation' if modality else role
        heads[key] = portable.lower(source, entry, dict(tokens=[1, tokens], native=[1, count, spec.context_width],
                                    native_mask=[1, 1, 1, count]), root=root)
    limits=_exact_limits(heads.values()) if exact_resources else _LIMITS
    for graph in heads.values():
        validate_graph(graph, **limits)
    _require({d['owned_name'] for g in heads.values() for d in g['parameters'].values()} == set(slots),
             'The selected E09 slots and production programs disagree')
    return source, heads, selected, typed


def creator_template(spec, resource_profile, *, exact_resources=False):
    """Build eight supervised graphs sharing one canonical trainable slot table."""
    source, heads, selected, typed = _product(spec, resource_profile, exact_resources)
    components, stages, graphs = [], [], {}
    context = selected['context_capacity']
    for role in _ROLES:
        modality = role.removeprefix('source-') if role.startswith('source-') else None
        induction = role == 'operator-induction'
        objective = 'creator' if induction else 'sequence'
        brief = {'source-text': 'source_text', 'architecture-synthesis': 'architecture_brief'}.get(role, 'brief_tokens')
        terms = 'terms' if induction else 'tokens'
        inputs = {brief: [1, context], terms: [1, selected['token_capacity']]}
        if modality in _MEDIA:
            inputs['media'] = [1, *selected['observation_profiles'][modality]['source_extent']]
        elif modality == 'geometry':
            inputs.update(typed)
        b = Join(source['parameters'], inputs)
        direction = b.apply(heads['context'], tokens=brief)['context']
        mask = b.reshape(b.binary('not_equal', brief, scalar=0), [1, 1, 1, context])
        if modality in _MEDIA:
            # Preserve every position in the actual source encoder, including
            # the final partial stride. No external latent/summary is accepted.
            features = b.apply(heads[modality + '-source-features'], media='media')['context']
            extent = b.shapes[features][1]
            direction = b.concatenate([direction, features], 1)
            mask = b.concatenate([mask, b.constant([1, 1, 1, extent], [1] * extent)], 3)
        elif modality == 'geometry':
            scene = b.apply(heads['observed-geometry-fields'], **{k: k for k in _TYPED})
            direction = b.concatenate([direction, scene['context']], 1)
            mask = b.concatenate([mask, scene['mask']], 3)
        key = modality + '-source-interpretation' if modality else role
        outputs = b.apply(heads[key], tokens=terms, native=direction, native_mask=mask)
        graph = b.finish(outputs)
        graph.update(entry=objective, owned_architecture=digest(source['architecture']))
        graphs[role] = graph
        losses = [dict(kind='cross_entropy', output='logits', target='targets', class_axis=2, ignore_index=-100, weight=1)]
        if induction:
            losses.append(dict(kind='cross_entropy', output='family', target='family', class_axis=2,
                               ignore_index=-100, weight=1))
            for port in ('obligations', 'resource_prediction', 'parameters'):
                losses.append(dict(kind='mse', output=port, target=port, weight=1))
        stages.append(dict(entry=role, corpus=role, inputs={k: k for k in graph['inputs']}, weight=1, objectives=losses))
        components.append(dict(component=role, objective=objective, media_root='',
                               sequence_root='' if induction else 'observation' if modality else 'program',
                               **({'observation_modality': modality} if modality else {}),
                               **({'requires_native_construction': True} if modality == 'geometry' else {})))

    table = parameters(source['parameters'])
    lineage = dict(author='asterion-developed', purpose='initial-owned-acquisition', creatorProfile=selected,
                   ownedArchitecture=spec.record(), acquisitionComponents=components,
                   parameterNames={k: k.removeprefix('parameter/') for k in table})
    arch = GraphArchitecture('E09', graphs, table, {k: boundary('E09', k, g) for k, g in graphs.items()},
                             lineage, _exact_limits(graphs.values()) if exact_resources else _LIMITS)
    result = dict(architecture=arch.record(), stages=stages)
    _require(exact_resources or len(canonical(result)) < 1 << 20, 'The historical E09 topology cannot fit its signed request')
    return result


def creator_proposal(spec, resource_profile, owned_assets, *, approval_binding, steps, seed,
                       checkpoint_every, learning_rate, weight_decay=.01, gradient_clip=1.,
                       maximum_sample_bytes=1 << 20):
    """Bind the schedule and tokenizer; grants and originals stay independent.

    Each source-text V2 sample retains its exact UTF-8 literal in creatorText,
    with its SHA-256 first in evidence. Supply only tokens and targets in the
    numeric fields. The private reader derives source_text at fit and reopen.
    """
    _require(type(approval_binding) is str and re.fullmatch('[a-f0-9]{64}', approval_binding)
             and approval_binding != '0' * 64, 'Independent approval binding required')
    _require(type(steps) is int and len(_ROLES) <= steps <= 10_000_000 and type(seed) is int and 0 <= seed < 2**64
             and type(checkpoint_every) is int and 1 <= checkpoint_every <= 64
             and type(maximum_sample_bytes) is int and 1 <= maximum_sample_bytes <= 1 << 20,
             'Every E09 role must be visited within its actual acquisition grant')
    _require(all(type(x) in (float, int) and math.isfinite(x) for x in (learning_rate, gradient_clip, weight_decay))
             and 1e-10 <= learning_rate <= 1 and 0 <= weight_decay <= 1 and learning_rate * weight_decay < 1
             and 1e-9 <= gradient_clip <= 1e4, 'Unsupported native E09 optimizer')
    template = creator_template(spec, resource_profile)
    _require(type(owned_assets) is dict and type(owned_assets.get('tokenizer')) is dict and
             isinstance(owned_assets['tokenizer'].get('merges'), (list, tuple)),
             'E09 requires the actual acquired literal tokenizer selection')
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
    if 'initialCreator' in owned_assets:
        arch['source']['ownedAssets']['initialCreator'] = _retained(owned_assets['initialCreator'])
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
        _require(sum(sizes.values()) * 4 <= maximum_sample_bytes, 'Creator fields exceed the signed sample grant')
    plan = dict(steps=steps, seed=seed, checkpoint_every=checkpoint_every, learning_rate=learning_rate,
                weight_decay=weight_decay, gradient_clip=gradient_clip, maximum_sample_bytes=maximum_sample_bytes,
                device='cpu', stages=template['stages'])
    proposal = dict(architecture=arch, acquisition=plan)
    _require(len(canonical(proposal)) < 1 << 20, 'The E09 proposal exceeds the signed request ceiling')
    return proposal


def verify_creator_proposal(proposal, *, approval_binding):
    """Rebuild the selected Creator programs and compare every acquisition edge."""
    try:
        source = proposal['architecture']['source']
        spec = Architecture.from_record(source['ownedArchitecture'])
        profile = source['creatorProfile']
        plan = proposal['acquisition']
        args = {k: plan[k] for k in ('steps', 'seed', 'checkpoint_every', 'learning_rate',
                                     'weight_decay', 'gradient_clip', 'maximum_sample_bytes')}
        expected = creator_proposal(spec, profile, source['ownedAssets'], approval_binding=approval_binding, **args)
        _require(canonical(expected) == canonical(proposal), 'Creator selection, evidence roles or schedule changed')
        _, heads, _, _ = _product(spec, profile)
        return {f"owned/{profile['id']}/{entry}": graph for entry, graph in heads.items()}
    except (ValueError, KeyError, TypeError, OverflowError) as error:
        raise OwnedFault('invalid_creator_bootstrap', 'Incomplete signed creator selection') from error


def _retained(policy):
    """Retained UTF-8 lessons, not a model or a grant. Media stays in sample pages."""
    _require(type(policy) is dict and set(policy) == {'lessons', 'declaredBoundaries'},
             'Expected retained Creator lessons and limitations')
    lessons, limits = policy['lessons'], policy['declaredBoundaries']
    _require(type(lessons) is dict and len(lessons) == len(_ROLES) and
             all(type(lessons.get(role)) is str and 0 < len(lessons[role].encode()) <= 65536 for role in _ROLES)
             and type(limits) is list and 1 <= len(limits) <= 64 and
             all(type(v) is str and v.strip() and len(v.encode()) <= 2048 for v in limits),
             'Eight original lessons and explicit boundaries required')
    return deepcopy(policy)


def creator_samples(proposal, media, *, approval_binding):
    """Prepare a bounded, single observed example per stage, not synthetic features.

    media contains exact, uncompressed signed-unit little-endian f32 observations
    in the selected channel-first grids, never feature vectors. The immutable
    lesson names their full raw SHA-256 and shape. Geometry retains its literal
    typed scene; text retains its actual UTF-8. The native reader independently
    checks every source and supervised field before fit, replay and lowering.
    Caller must separately grant and disjointly partition the returned roots.
    """
    import hashlib
    import json
    import struct
    from ..knowledge_providers import decode_native_candidate, encode_native_candidate
    from .contracts import Budget

    verify_creator_proposal(proposal, approval_binding=approval_binding)
    arch = proposal['architecture']
    source = arch['source']
    profile = source['creatorProfile']
    assets = source['ownedAssets']
    policy = _retained(assets.get('initialCreator'))
    tok = ByteTokenizer(assets['tokenizer']['merges'])
    context, capacity = profile['context_capacity'], profile['token_capacity']
    _require(context >= 7 and capacity >= 2, 'Insufficient Creator decoding capacities')
    _require(type(media) is dict and set(media) == set(_MEDIA),
             'Separate raw image, audio and video observations required')

    def sha(raw):
        return hashlib.sha256(raw).hexdigest()

    def tensor(shape, values, index=False):
        _require(type(values) is list and len(values) == math.prod(shape) and all(
            (type(x) is int and 0 <= x < source['ownedArchitecture']['vocabulary']) if index else
            (type(x) in (float, int) and math.isfinite(x) and abs(x) <= 3.4028234e38) for x in values),
            'Invalid Creator observation extent, value or token index')
        return dict(shape=shape, dtype='int32' if index else 'f32le', values=values)

    def decode(text):
        def unique(rows):
            _require(len(dict(rows)) == len(rows), 'Duplicate lesson field')
            return dict(rows)
        try:
            def reject(value):
                raise ValueError(f'not a JSON number: {value}')
            return json.loads(text, object_pairs_hook=unique, parse_constant=reject)
        except (ValueError, RecursionError, TypeError) as error:
            raise OwnedFault('invalid_creator_bootstrap', 'Expected bounded original JSON') from error

    result = []
    for i, role in enumerate(_ROLES):
        raw = policy['lessons'][role]
        lesson = decode(raw)
        modality = role[7:] if role.startswith('source-') else None
        induction = role == 'operator-induction'
        _require(type(lesson) is dict and set(lesson) == {'schema', 'role', 'brief', 'answer'} |
                 ({'source'} if modality and modality != 'text' else {'induction'} if induction else set()) and
                 lesson['schema'] == 'asterion.creator-lesson/1' and lesson['role'] == role
                 and all(type(lesson[k]) is str and lesson[k].strip() for k in ('brief', 'answer'))
                 and isinstance(decode(lesson['answer']), dict) and decode(lesson['answer']),
                 'Exact role-specific Creator observation, nonempty JSON target and brief required')
        brief, answer = lesson['brief'], lesson['answer']
        if role == 'native-construction':
            tree = decode(answer)
            _require(isinstance(tree.get('nodes'), list) and 3 <= len(tree['nodes']) <= 1024
                     and all(type(row) is dict for row in tree['nodes']),
                     'Bounded native construction tree required')
            try:
                budget = Budget(4 << 20, 1 << 16, 1 << 20)
                candidate = decode_native_candidate(tree, budget)
                _require(len(candidate) >= 2 and brief.startswith(candidate['derivative'] + ':')
                         and brief[4:].strip() and canonical(encode_native_candidate(candidate, budget)) == canonical(tree),
                         'Distinct bounded Knowledge tree and matching derivative brief required')
            except (TypeError, KeyError, ValueError, AttributeError, RecursionError, OverflowError) as error:
                raise OwnedFault('invalid_creator_bootstrap', 'Invalid typed native construction tree') from error
        ids = tok.encode(brief, bos=True, eos=True)
        words = tok.encode(answer)
        pad = capacity - len(words) - 1
        _require(pad >= 0 and len(ids) <= context, 'No truncation of Creator observations')
        fields = {'terms' if induction else 'tokens': tensor([1, capacity], [1, *words, *([0] * pad)], True),
                  'targets': tensor([1, capacity], [*words, 2, *([-100] * pad)])}
        evidence = [sha(raw.encode())]
        sample = dict(stage=f'stage-{i}', evidence=evidence, fields=fields)
        inputs = arch['programs'][role]['inputs']
        if modality == 'text':
            sample['creatorText'] = brief
            evidence.insert(0, sha(brief.encode()))
        else:
            name = 'architecture_brief' if role == 'architecture-synthesis' else 'brief_tokens'
            fields[name] = tensor([1, context], ids + [0] * (context - len(ids)), True)
        if modality in _MEDIA:
            original = media[modality]
            shape = inputs['media']['shape']
            _require(type(original) is bytes and len(original) == math.prod(shape) * 4 and
                     lesson['source'] == dict(shape=shape, dtype='f32le', sha256=sha(original)),
                     'Wrong Creator source extent, type or original digest')
            values = [v for (v,) in struct.iter_unpack('<f', original)]
            _require(all(-1 <= v <= 1 for v in values), 'Signed-unit raw observations required')
            fields['media'] = tensor(shape, values)
            evidence.append(sha(original))
        if modality == 'geometry':
            raw_scene = lesson['source']
            scene = decode(raw_scene)
            _require(type(raw_scene) is str and type(scene) is dict and set(scene) == set(_TYPED),
                     'Separate original geometry record required')
            for k in _TYPED:
                fields[k] = tensor(inputs[k]['shape'], scene[k], k == 'labels')
            _require(1 in scene['valid'] and set(scene['valid']) <= {0, 1},
                     'At least one observed geometry node required')
            evidence.append(sha(raw_scene.encode()))
        if induction:
            aux = lesson['induction']
            dims = dict(family=0, obligations=profile.get('induction_obligation_width',source['ownedArchitecture']['context_width']),
                        parameters=8, resource_prediction=3)
            _require(type(aux) is dict and set(aux) == set(dims), 'Full induction annotations required')
            for k, width in dims.items():
                fields[k] = tensor([1, capacity, width] if width else [1, capacity], aux[k])
            _require(all(type(x) is int and 0 <= x < 16 for x in aux['family'][:len(words)+1])
                     and aux['family'][len(words)+1:] == [-100] * pad
                     and all(x >= 0 for x in aux['resource_prediction']), 'Wrong induction labels or resources')
        _require(len(canonical(sample)) <= 4 << 20, 'Creator page exceeds immutable page limit')
        result.append(sample)
    _require(len({k for row in result for k in row['evidence']}) == 13, 'Distinct Creator source roots required')
    return result
