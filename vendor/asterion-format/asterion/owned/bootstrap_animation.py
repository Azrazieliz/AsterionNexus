"""E04 build-time selector for the ordinary native acquisition kernel.

One retained journal trains the same slots used by both the direct temporal
field and the independent artwork, spatial-scene and mechanical planners.
No source, solver outcome, optimizer receipt, approval, permit or acquired
state is embedded in the unsigned topology. This is not a package writer.
"""
from __future__ import annotations

from copy import deepcopy
from hashlib import sha256
import json
import math
import re

from . import portable
from .bootstrap_media import Join, boundary, media_shapes, parameters
from .contracts import Architecture, OwnedFault, canonical, digest
from .graph_contract import GraphArchitecture, validate_graph
from .tokenization import ByteTokenizer

_LIMITS = dict(maximum_nodes=4096, maximum_parameters=4096,
               maximum_tensor_elements=1 << 20, maximum_total_elements=4 << 20)
_PLANNERS = (('spatial-motion', 'spatial_plan', 'spatial-motion'),
             ('spatial-construction', 'spatial_scene', 'spatial-scene'),
             ('artwork-correspondence', 'artwork_plan', 'artwork-correspondence'))
_DIFFERENCES = ((2, 'frame_delta'), (3, 'row_delta'), (4, 'column_delta'))
_TYPED = ('labels', 'fields', 'adjacency', 'valid')


def _require(ok, message):
    if not ok:
        raise OwnedFault('invalid_animation_bootstrap', message)


def _inputs(spec, profile, limits=_LIMITS):
    _require(type(spec) is Architecture and spec.profile == 'E04' and not spec.context_width % 2,
             'Expected the E04 owned architecture with paired positional channels')
    cap = limits['maximum_tensor_elements']
    _require(spec.depth <= 100 and len(spec.codec_widths) <= 16 and
             all(n <= cap for n in (spec.memory_slots, spec.window, spec.sample_rate, spec.region_classes,
                                     spec.landmarks, spec.instances, spec.source_audio_channels)) and
             spec.vocabulary * max(spec.width, spec.context_width) <= cap and
             spec.width ** 2 * 4 <= cap and all(n ** 2 * 27 <= cap for n in spec.codec_widths),
             'The selected temporal topology exceeds the native V2 resource envelope')
    _require(type(profile) is dict and type(profile.get('construction')) is dict and
             isinstance(profile.get('id'), str) and re.fullmatch(r'[A-Za-z0-9._-]{1,128}', profile['id']) and
             isinstance(profile.get('extent'), (list, tuple)) and len(profile['extent']) == 3,
             'Select a bounded E04 grid with a native construction context')
    frames, height, width = profile['extent']
    nodes, labels = (profile['construction'].get(k) for k in ('nodes', 'label_tokens'))
    context, tokens, steps, maximum = (profile.get(k) for k in
                                       ('context_capacity', 'token_capacity', 'steps', 'maximum_steps'))
    _require(all(type(n) is int and 0 < n <= cap for n in
                 (nodes, labels, frames, height, width, context, tokens, steps, maximum))
             and min(frames, height, width) > 1 and steps <= maximum and spec.vocabulary >= 264,
             'Animation requires distinct frames, a 2D grid, and positive profile bounds')
    count, channels = context + nodes, spec.input_channels
    factor = 2 ** len(spec.codec_widths)
    temporal=profile.get('temporal_downsample_levels')
    if temporal is not None:
        _require(type(temporal) is int and 0<=temporal<len(spec.codec_widths), 'Preserve an explicit temporal latent axis')
    factors=(2**temporal,factor,factor) if temporal is not None else (factor,)*3
    latent = [(n + f - 1) // f for n,f in zip((frames,height,width),factors)]
    if profile.get('motion_prefix_frames') is not None:
        _require(profile['motion_prefix_frames']==2 and temporal is not None and frames>2,'Two observed opening frames with a distinct temporal latent')
    if temporal is not None:_require(latent[0]>1,'Actual temporal attention requires distinct latent samples')
    shapes = dict(brief_tokens=[1, context], tokens=[1, tokens], media=[1, channels, frames, height, width],
                  image=[1, channels, height, width], state=[1, spec.latent_channels, *latent], time=[1],
                  labels=[1, nodes, labels], fields=[1, nodes, 16], adjacency=[1, nodes, nodes], valid=[1, nodes],
                  native=[1, count, spec.context_width], native_mask=[1, 1, 1, count])
    _require(all(math.prod(s) <= cap for s in shapes.values()) and tokens * spec.vocabulary <= cap
             and channels * math.prod(latent) * math.prod(factors) <= cap and nodes * labels * spec.context_width <= cap
             and (count + math.prod(latent[1:])) * spec.context_width <= cap
             and math.ceil(math.prod(latent) / spec.window) * spec.window * spec.width <= cap,
             'A padded animation tensor cannot fit the selected native topology')
    return shapes


def _product(spec, profile, limits=_LIMITS):
    """Lower the weighted interiors of ExecutableNativeConstructor entries.

    The one-frame artwork projection and the repeated-source flow projection
    intentionally differ. Neither passes a future video frame to the model.
    The input clip encoder is used only for the reconstruction curriculum.
    """
    s = _inputs(spec, profile, limits)
    temporal=profile.get('temporal_downsample_levels')
    slots = media_shapes(spec, roots=[row[1] for row in _PLANNERS], stem='', dimensions=3, edit=True,temporal_levels=temporal)
    slots['artwork_source_context.weight'] = dict(shape=[spec.context_width, spec.latent_channels], dtype='f32le')
    slots['artwork_source_context.bias'] = dict(shape=[spec.context_width], dtype='f32le')
    source = dict(architecture=spec.record(), parameters=slots,animationTemporalCodecLevels=temporal)
    native = {k: s[k] for k in ('native', 'native_mask')}
    source_inputs={'media':s['image']}
    if profile.get('motion_prefix_frames')==2:
        source_inputs['next']=s['image'];s['next_image']=s['image']
    flow = dict(state=s['state'], time=s['time'], **native)
    heads = {
        'context': portable.lower(source, 'intent', {'tokens': s['brief_tokens']}),
        'native-construction': portable.lower(source, 'native.construction', {k: s[k] for k in _TYPED}),
        'decode': portable.lower(source, 'codec.decode', {'latent': s['state']}, output_extent=profile['extent']),
        'flow': portable.lower(source, 'media.velocity', flow),
        'flow-source': portable.lower(source, 'media.velocity', {**flow, 'source': s['state']}),
        'source-encode': portable.lower(source, 'source.animation', source_inputs,
                                        output_extent=profile['extent']),
        'edit-localization': portable.lower(source, 'visual.edit-localization', {**native, 'image': s['image']}),
        'artwork-source': portable.lower(source, 'animation.source.context', {'media': s['image']}),
    }
    for _, root, entry in _PLANNERS:
        count = s['native'][1] + (math.prod(s['state'][-2:]) if root == 'artwork_plan' else 0)
        heads[entry] = portable.lower(source, 'sequence', dict(tokens=s['tokens'],
                native=[1, count, spec.context_width], native_mask=[1, 1, 1, count]), root=root)
    for graph in heads.values():
        validate_graph(graph, **limits)
    _require({d['owned_name'] for g in heads.values() for d in g['parameters'].values()} == set(slots),
             'The selected E04 slots and the ordinary production graphs disagree')
    return source, heads, s


def animation_template(spec, resource_profile, *, architecture_limits=None, maximum_proposal_bytes=1<<20):
    """Pure reusable topology; no learned parameters, sample bytes or permissions."""
    limits = _LIMITS if architecture_limits is None else architecture_limits
    source, heads, shapes = _product(spec, resource_profile, limits)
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

    b = begin('media')
    encoded = b.apply(portable.lower(source, 'codec.encode', {'media': shapes['media']}), media='media')
    sequence = b.apply(heads['decode'], latent=encoded['latent'])['media']
    outputs = {'reconstruction': sequence}
    losses = [dict(kind='l1', output='reconstruction', target='media', weight=1)]
    # training.reconstruction_loss supervises all three adjacent differences.
    # Slice the actual decoded clip, not latent fields or an identity branch.
    for axis, key in _DIFFERENCES:
        shape = shapes['media'].copy()
        shape[axis] -= 1
        start = [0] * 5
        start[axis] = 1
        outputs[key] = b.binary('sub', b.slice(sequence, start, shape), b.slice(sequence, [0] * 5, shape))
        losses.append(dict(kind='l1', output=key, target=key, weight=1))
    finish('temporal-codec', b, 'codec', outputs, losses)

    for name in ('temporal-flow', 'native-conditioning'):
        typed = name == 'native-conditioning'
        prefix=('image','next_image',*_TYPED) if resource_profile.get('motion_prefix_frames')==2 else ('image',*_TYPED)
        b = begin('brief_tokens', 'state', 'time', *(prefix if typed else ()))
        context, mask = direction(b, typed)
        args = dict(state='state', time='time', native=context, native_mask=mask)
        if typed:
            source_edges={'media':'image'}
            if resource_profile.get('motion_prefix_frames')==2:source_edges['next']='next_image'
            args['source'] = b.apply(heads['source-encode'], **source_edges)['latent']
        velocity = b.apply(heads['flow-source' if typed else 'flow'], **args)
        finish(name, b, 'flow', velocity, [dict(kind='mse', output='velocity',
               target='target_velocity', weight=1)], typed=typed)

    for name, root, entry in _PLANNERS:
        artwork = root == 'artwork_plan'
        # The 3D motion plan reads a real typed scene; the independent scene
        # producer has no dependency on that plan or a pre-existing K06 file.
        typed = root == 'spatial_plan'
        other = _TYPED if typed else ()
        b = begin('brief_tokens', 'tokens', *other)
        context, mask = direction(b, typed)
        if artwork:
            b.inputs['media'] = dict(shape=shapes['image'], dtype='f32le')
            b.shapes['media'] = tuple(shapes['image'])
            visual = b.apply(heads['artwork-source'], media='media')['context']
            extent = b.shapes[visual][1]
            context = b.concatenate([context, visual], 1)
            mask = b.concatenate([mask, b.constant([1, 1, 1, extent], [1] * extent)], 3)
        logits = b.apply(heads[entry], tokens='tokens', native=context, native_mask=mask)
        finish(name, b, 'sequence', logits, [dict(kind='cross_entropy', output='logits', target='targets',
               class_axis=2, ignore_index=-100, weight=1)], root=root, typed=typed)

    b = begin('brief_tokens', 'image')
    context, mask = direction(b)
    logits = b.apply(heads['edit-localization'], select=('logits',), image='image', native=context, native_mask=mask)
    finish('edit-localization', b, 'edit-localization', logits, [dict(kind='binary_cross_entropy',
           output='logits', target='editable', validity='editable_valid', weight=1)])

    table = parameters(source['parameters'])
    selected = {k: deepcopy(resource_profile[k]) for k in
                ('id', 'extent', 'context_capacity', 'token_capacity', 'steps', 'maximum_steps')}
    if resource_profile.get('temporal_downsample_levels') is not None:selected['temporal_downsample_levels']=resource_profile['temporal_downsample_levels']
    if resource_profile.get('motion_prefix_frames')==2:selected['motion_prefix_frames']=2
    selected['adjacentDifferences'] = 'asterion.ncthw-adjacent-differences/1'
    selected['construction'] = {k: resource_profile['construction'][k] for k in ('nodes', 'label_tokens')}
    lineage = dict(author='asterion-developed', purpose='initial-owned-acquisition', animationProfile=selected,
                   ownedArchitecture=spec.record(), acquisitionComponents=components,
                   parameterNames={k: k.removeprefix('parameter/') for k in table})
    arch = GraphArchitecture('E04', graphs, table, {k: boundary('E04', k, g) for k, g in graphs.items()},
                             lineage, limits)
    result = dict(architecture=arch.record(), stages=stages)
    _require(len(canonical(result)) < maximum_proposal_bytes, 'The E04 topology cannot fit its signed request')
    return result


def _digital_studies(policy, spec, profile, steps):
    """Bound the selected original bank before the enclosing request is signed.

    Each entry contains an unchanged lower-case hex APNG and its original
    UTF-8 annotation string. The codec page has [clipSHA] as evidence; each
    other page has [clipSHA, annotationSHA]. Native replay independently
    decodes the APNG and checks its clock, exact signed-unit RGBA samples
    (round once to f32), frame-zero conditioning, tokens and measured labels.
    """
    _require(type(policy) is dict and set(policy) == {'studies', 'declaredBoundaries'}
             and spec.input_channels == 4 and type(policy['studies']) is list
             and 1 <= len(policy['studies']) <= min(8, steps // 7)
             and type(policy['declaredBoundaries']) is list and 1 <= len(policy['declaredBoundaries']) <= 64
             and all(type(t) is str and t.strip() and len(t.encode()) <= 2048 for t in policy['declaredBoundaries']),
             'Select only reached digital RGBA studies and state their limitations')
    ids = set()
    for study in policy['studies']:
        _require(type(study) is dict and set(study) == {'apng', 'annotations'}
                 and type(study['apng']) is str and len(study['apng']) <= 1 << 20
                 and study['apng'].startswith('89504e470d0a1a0a') and len(study['apng']) % 2 == 0
                 and re.fullmatch('[a-f0-9]+', study['apng']) and type(study['annotations']) is str
                 and 0 < len(study['annotations'].encode()) <= 1 << 20, 'Expected an intact APNG and annotated source')
        clip = sha256(bytes.fromhex(study['apng'])).hexdigest()
        notes = sha256(study['annotations'].encode()).hexdigest()
        _require(clip not in ids and notes not in ids and clip != notes, 'Duplicate digital study source')
        ids.update((clip, notes))
        try:
            row = json.loads(study['annotations'])
        except (ValueError, RecursionError) as error:
            raise OwnedFault('invalid_animation_bootstrap', 'Unreadable digital annotation document') from error
        _require(type(row) is dict and set(row) == {'schema', 'clipSha256', 'durations', 'plays',
                 'instruction', 'plans', 'construction', 'correction'}
                 and row['schema'] == 'asterion.digital-animation-study/1' and row['clipSha256'] == clip
                 and type(row['instruction']) is str and row['instruction'].strip()
                 and type(row['plays']) is int and 0 <= row['plays'] < 2**32
                 and type(row['durations']) is list and len(row['durations']) == profile['extent'][0]
                 and all(type(t) is dict and set(t) == {'numerator', 'denominator'}
                         and all(type(v) is int and v > 0 for v in t.values()) for t in row['durations'])
                 and type(row['plans']) is dict and set(row['plans']) == {x[0] for x in _PLANNERS}
                 and all(type(t) is str and t.strip() for t in row['plans'].values())
                 and type(row['construction']) is dict and set(row['construction']) == set(_TYPED)
                 and type(row['correction']) is dict and set(row['correction']) == {'editable', 'editable_valid'},
                 'Digital annotations do not match the animation, clock, plans and correction')
    return deepcopy(policy)


def animation_proposal(spec, resource_profile, owned_assets, *, approval_binding, steps, seed,
                       checkpoint_every, learning_rate, weight_decay=.01, gradient_clip=1.,
                       maximum_sample_bytes=1 << 20):
    """Select the V2 schedule and, optionally, explicit digital originals.

    A V2 temporal-codec page can carry only the signed media clip. Native
    intake derives all adjacent targets from that exact grid; any separately
    supplied targets must be complete and agree. Flow rows require detached
    flow_training_coordinates at the codec's full
    NCTHW latent extent. Edit supervision has its own measured validity mask.
    Independent truth never enters this projection. No initialAnimation bank
    means a study journal only, not a production-bound E04 input.
    """
    _require(type(approval_binding) is str and re.fullmatch('[a-f0-9]{64}', approval_binding)
             and approval_binding != '0' * 64, 'Independent approval binding required')
    _require(type(steps) is int and 7 <= steps <= 10_000_000 and type(seed) is int and 0 <= seed < 2**64
             and type(checkpoint_every) is int and 1 <= checkpoint_every <= 64
             and type(maximum_sample_bytes) is int and 1 <= maximum_sample_bytes <= 1 << 20,
             'Every E04 role must be visited within its actual acquisition grant')
    _require(all(type(x) in (float, int) and math.isfinite(x) for x in (learning_rate, gradient_clip, weight_decay))
             and 1e-10 <= learning_rate <= 1 and 0 <= weight_decay <= 1 and learning_rate * weight_decay < 1
             and 1e-9 <= gradient_clip <= 1e4, 'Unsupported native E04 optimizer')
    template = animation_template(spec, resource_profile)
    _require(type(owned_assets) is dict and type(owned_assets.get('tokenizer')) is dict and
             isinstance(owned_assets['tokenizer'].get('merges'), (list, tuple)),
             'E04 requires the actual acquired literal tokenizer selection')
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
    if 'initialAnimation' in owned_assets:
        arch['source']['ownedAssets']['initialAnimation'] = _digital_studies(
            owned_assets['initialAnimation'], spec, resource_profile, steps)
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
        _require(sum(sizes.values()) * 4 <= maximum_sample_bytes, 'Animation fields exceed the signed sample grant')
    plan = dict(steps=steps, seed=seed, checkpoint_every=checkpoint_every, learning_rate=learning_rate,
                weight_decay=weight_decay, gradient_clip=gradient_clip, maximum_sample_bytes=maximum_sample_bytes,
                device='cpu', stages=template['stages'])
    proposal = dict(architecture=arch, acquisition=plan)
    _require(len(canonical(proposal)) < 1 << 20, 'The E04 proposal exceeds the signed request ceiling')
    return proposal


def verify_animation_proposal(proposal, *, approval_binding):
    """Rebuild the selected motion programs and compare every acquisition edge."""
    try:
        source = proposal['architecture']['source']
        spec = Architecture.from_record(source['ownedArchitecture'])
        profile = source['animationProfile']
        plan = proposal['acquisition']
        args = {k: plan[k] for k in ('steps', 'seed', 'checkpoint_every', 'learning_rate',
                                     'weight_decay', 'gradient_clip', 'maximum_sample_bytes')}
        expected = animation_proposal(spec, profile, source['ownedAssets'], approval_binding=approval_binding, **args)
        _require(canonical(expected) == canonical(proposal), 'Animation selection, evidence roles or schedule changed')
        _, heads, _ = _product(spec, profile)
        return {f"owned/{profile['id']}/{entry}": graph for entry, graph in heads.items()}
    except (ValueError, KeyError, TypeError, OverflowError) as error:
        raise OwnedFault('invalid_animation_bootstrap', 'Incomplete signed animation selection') from error
