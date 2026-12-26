"""Build-time lowering of one selected E05 profile into the native V2 curriculum.

No signing key, document path, model, sample or quality decision is created
here. The caller supplies the approved selection digest and original assets.
The ordinary constructor still requires its E07 resolver, studies, policies,
actual optimization receipts and an independent readback before admission.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import replace
import math
import re

from . import portable
from .contracts import Architecture, OwnedFault, canonical, digest
from .graph_contract import GraphArchitecture, validate_graph
from .bootstrap_media import Join as _Join, boundary, media_shapes, parameters as _parameters
from .tokenization import ByteTokenizer

_LIMITS = dict(maximum_nodes=4096, maximum_parameters=4096, maximum_tensor_elements=1 << 20,
               maximum_total_elements=4 << 20)


def _require(ok, message):
    if not ok:
        raise OwnedFault("invalid_sound_bootstrap", message)


def _shapes(spec, specialists=None):
    """Symbolic shapes of *reachable* networks.SoundModel slots only.

    No torch allocation/initializer. The generic NativeSequence.state_projection
    modules are not used in either Sound decoder: the scorer owns score_context.
    Reconcile the complete table against the production lowerings below.
    """
    table = media_shapes(spec, roots=('structure', 'long_form'), stem='audio.', dimensions=1)
    for root,member in (specialists or {}).items():
        # The sequence roots own independent parameters. Shared codec, media
        # and conditioning dimensions stay identical and never get inflated
        # merely because musical-form reasoning needs greater depth.
        selected=media_shapes(member,roots=(root,),stem='audio.',dimensions=1)
        table={k:v for k,v in table.items() if not k.startswith(root+'.')}
        table.update({k:v for k,v in selected.items() if k.startswith(root+'.')})
    structure=(specialists or {}).get('structure',spec)
    table['score_context.weight'] = dict(shape=[spec.context_width, structure.width], dtype='f32le')
    table['score_context.bias'] = dict(shape=[spec.context_width], dtype='f32le')
    return table


def _input_shapes(spec, profile):
    samples, = profile['extent']
    factor = 2 ** len(spec.codec_widths)
    count, tokens = profile['context_capacity'], profile['token_capacity']
    nodes, labels = (profile['construction'][name] for name in ('nodes', 'label_tokens'))
    native = count + nodes
    latent = [1, spec.latent_channels, (samples + factor - 1) // factor]
    return {'brief_tokens': [1, count], 'score_tokens': [1, tokens],
            'tokens': [1, tokens], 'form': [1, profile['long_form']['formTokenCapacity']],
            'labels': [1, nodes, labels], 'fields': [1, nodes, 16], 'adjacency': [1, nodes, nodes],
            'valid': [1, nodes], 'media': [1, spec.input_channels, samples], 'state': latent,
            'time': [1], 'native': [1, native, spec.context_width], 'native_mask': [1, 1, 1, native]}


def _product(spec, profile, limits=_LIMITS, specialists=None):
    """Exactly the tensor-bearing inner graphs used by ExecutableNativeConstructor.

    The two sequence.tokenize operations have no learned slots. Do not insert
    invented schemas, decoders, artist studies or evidence for their wrappers.
    """
    source = {'architecture': spec.record(), 'parameters': _shapes(spec,specialists)}
    def member(root):
        return {**source,'architecture':(specialists or {}).get(root,spec).record()}
    shapes = _input_shapes(spec, profile)
    context = {k: shapes[k] for k in ('native', 'native_mask')}
    score = {**context, 'tokens': shapes['tokens']}
    inputs = {'state': shapes['state'], 'time': [1],
              'native': [1, shapes['native'][1] + shapes['tokens'][1], spec.context_width],
              'native_mask': [1, 1, 1, shapes['native'][1] + shapes['tokens'][1]]}
    programs = {
        'context': portable.lower(source, 'intent', {'tokens': shapes['brief_tokens']}),
        'native-construction': portable.lower(source, 'native.construction',
            {k: shapes[k] for k in ('labels', 'fields', 'adjacency', 'valid')}),
        'structure': portable.lower(member('structure'), 'sequence', score, root='structure'),
        'long-form': portable.lower(member('long_form'), 'sequence', {**context, 'tokens': shapes['form']}, root='long_form'),
        'score-context': portable.lower(member('structure'), 'sound.context', score),
        'source-audio-context': portable.lower(source, 'codec.encode', {'media': shapes['media']}, root='audio'),
        'decode': portable.lower(source, 'codec.decode', {'latent': shapes['state']}, root='audio',
                                 output_extent=profile['extent']),
        'flow': portable.lower(source, 'media.velocity', inputs, root='audio'),
        'flow-continuation': portable.lower(source, 'media.velocity',
            {**inputs, 'source': shapes['state']}, root='audio'),
    }
    for program in programs.values():
        validate_graph(program, **limits)
    used = {slot['owned_name'] for g in programs.values() for slot in g['parameters'].values()}
    _require(used == set(source['parameters']), 'The primary E05 constructor and acquired slots diverged')
    return source, programs


def _curriculum(spec, profile, source, heads):
    shapes = _input_shapes(spec, profile)
    count = profile['context_capacity']
    length = profile['long_form']['prefixSamples']
    channels = spec.input_channels
    programs, components, stages = {}, [], []

    def begin(*names):
        return _Join(source['parameters'], {name: shapes[name] for name in names})

    def finish(component, b, objective, outputs, losses, root='', **options):
        graph = b.finish(outputs)
        graph.update(entry={'flow': 'media.velocity', 'sequence': 'sequence', 'codec': 'codec'}[objective],
                     owned_architecture=digest(source['architecture']))
        programs[component] = graph
        stages.append(dict(entry=component, corpus=component, weight=1,
                           inputs={k: k for k in b.inputs}, objectives=losses))
        components.append(dict(component=component, objective=objective, sequence_root=root,
                               media_root='' if root else 'audio', **options))

    def brief(b, typed=False):
        context = b.apply(heads['context'], tokens='brief_tokens')['context']
        mask = b.reshape(b.binary('not_equal', 'brief_tokens', scalar=0), [1, 1, 1, count])
        if not typed:
            # Absent construction has zero influence, as in construction.context.
            return b.pad(context, shapes['native']), b.pad(mask, shapes['native_mask'])
        fields = b.apply(heads['native-construction'], labels='labels', fields='fields',
                         adjacency='adjacency', valid='valid')
        return b.concatenate([context, fields['context']], 1), b.concatenate([mask, fields['mask']], 3)

    for component, root, entry in [('sound-structure', 'structure', 'structure'),
                                   ('long-form-sound', 'long_form', 'long-form')]:
        b = begin('brief_tokens', 'tokens' if entry == 'structure' else 'form')
        context, mask = brief(b)
        out = b.apply(heads[entry], tokens='tokens' if entry == 'structure' else 'form',
                      native=context, native_mask=mask)
        finish(component, b, 'sequence', out, [dict(kind='cross_entropy', output='logits',
               target='targets', class_axis=2, ignore_index=-100, weight=1)], root)

    b = begin('media')
    latent = b.apply(heads['source-audio-context'], media='media')['latent']
    decoded = b.apply(heads['decode'], latent=latent)['media']
    finish('audio-codec', b, 'codec', dict(reconstruction=decoded),
           [dict(kind='l1', output='reconstruction', target='media', weight=1)])

    for component in ('audio-flow', 'audio-continuation', 'native-conditioning'):
        typed = component == 'native-conditioning'
        continuation = component == 'audio-continuation'
        required = ['labels', 'fields', 'adjacency', 'valid'] if typed else ['media'] if continuation else []
        b = begin('brief_tokens', 'state', 'time', 'score_tokens', *required)
        context, mask = brief(b, typed)
        score = b.apply(heads['score-context'], tokens='score_tokens', native=context, native_mask=mask)
        args = dict(state='state', time='time', native=score['context'], native_mask=score['mask'])
        options = dict(requires_native_construction=True) if typed else {}
        if continuation:
            # No suffix, even if a caller supplies a full observation. No
            # independent source field can introduce a mismatched prefix.
            prefix = b.slice('media', [0, 0, 0], [1, channels, length])
            source_edge = b.pad(prefix, shapes['media'])
            args['source'] = b.apply(heads['source-audio-context'], media=source_edge)['latent']
            options['audio_prefix_samples'] = length
        outputs = b.apply(heads['flow-continuation' if continuation else 'flow'], **args)
        losses = [dict(kind='mse', output='velocity', target='target_velocity', weight=1)]
        if continuation:
            remaining = b.binary('add', b.binary('mul', 'time', scalar=-1), scalar=1)
            endpoint = b.binary('add', 'state', b.binary('mul', remaining, outputs['velocity']))
            wave = b.apply(heads['decode'], latent=endpoint)['media']
            outputs['retained_prefix'] = b.slice(wave, [0, 0, 0], [1, channels, length])
            before, after = [b.slice(wave, [0, 0, start], [1, channels, 3]) for start in (length - 2, length - 1)]
            outputs['splice_delta'] = b.binary('sub', after, before)
            losses.extend([dict(kind='l1', output='retained_prefix', target='prefix', weight=1),
                           dict(kind='l1', output='splice_delta', target='boundary_delta', weight=0.1)])
        finish(component, b, 'flow', outputs, losses, **options)
    return programs, components, stages


def _profile(spec, profile, limits=_LIMITS):
    _require(type(spec) is Architecture and spec.profile == 'E05' and spec.context_width % 2 == 0,
             'Expected a paired E05 Sound architecture')
    cap = limits['maximum_tensor_elements']
    _require(spec.depth <= 100 and len(spec.codec_widths) <= 24 and spec.window <= cap and
             spec.vocabulary * max(spec.width, spec.context_width) <= cap and
             spec.width ** 2 * 4 <= cap and all(n ** 2 * 3 <= cap for n in spec.codec_widths),
             'Sound topology exceeds the native V2 resource grant')
    _require(isinstance(profile, dict) and isinstance(profile.get('construction'), dict)
             and isinstance(profile.get('long_form'), dict) and isinstance(profile.get('id'), str)
             and re.fullmatch(r'[A-Za-z0-9._-]{1,128}', profile['id'])
             and isinstance(profile.get('extent'), (list, tuple)) and len(profile['extent']) == 1,
             'Supply a selected complete window and long-form Sound resource profile')
    construction, long_form = profile['construction'], profile['long_form']
    samples, = profile['extent']
    prefix = long_form.get('prefixSamples')
    dimensions = (samples, profile.get('context_capacity'), profile.get('token_capacity'),
                  construction.get('nodes'), construction.get('label_tokens'),
                  long_form.get('formTokenCapacity'), prefix, profile.get('steps'), profile.get('maximum_steps'))
    _require(all(type(n) is int and 0 < n <= cap for n in dimensions) and 2 <= prefix <= samples - max(prefix, 4)
             and profile['steps'] <= profile['maximum_steps'], 'Invalid Sound clock or positive resource bounds')
    shapes = _input_shapes(spec, profile)
    _require(all(math.prod(s) <= cap for s in shapes.values()) and max(spec.window, shapes['state'][2]) * 2 <= cap
             and max(profile['token_capacity'], long_form['formTokenCapacity']) * spec.vocabulary <= cap,
             'The selected Sound profile cannot be represented within the signed tensor grant')


def _boundary(name, graph):
    return boundary('E05', name, graph)


def sound_template(spec, resource_profile, *, maximum_sample_bytes=1 << 20, architecture_limits=None, specialist_dimensions=None):
    """Emit only the fixed E05 programs, tensor shapes and objective table.

    The topology can ship without a grant. No dummy selection, recording,
    tokenizer, score, model state, seed or schedule is needed to lower it.
    """
    limits=_LIMITS if architecture_limits is None else architecture_limits
    _profile(spec, resource_profile, limits)
    _require(type(maximum_sample_bytes) is int and 1 <= maximum_sample_bytes <= (1 << 20 if architecture_limits is None else limits['maximum_total_elements']*4),
             'Invalid bounded sample envelope')
    specialists={}
    for root,dimensions in (specialist_dimensions or {}).items():
        _require(root in ('structure','long_form') and isinstance(dimensions,dict) and set(dimensions)=={'width','depth','heads'},
                 'Only independently acquired Sound sequence roots can change internal topology')
        selected=replace(spec,**dimensions)
        _profile(selected,resource_profile,limits)
        specialists[root]=selected
    source, heads = _product(spec, resource_profile, limits, specialists)
    programs, components, stages = _curriculum(spec, resource_profile, source, heads)
    for graph in programs.values():
        _require(sum(math.prod(row['shape']) * 4 for row in graph['inputs'].values()) <= maximum_sample_bytes,
                 'An E05 source cannot fit even its input fields under this grant')
    parameters = _parameters(source['parameters'])
    lineage = dict(author='asterion-developed', purpose='initial-owned-acquisition',
                   ownedArchitecture=spec.record(),
                   acquisitionComponents=components, soundProfile=deepcopy(resource_profile),
                   parameterNames={key: key.removeprefix('parameter/') for key in parameters})
    if specialists:
        lineage["soundSpecialistTopology"]={root:{"width":member.width,"depth":member.depth,"heads":member.heads,
            "sharedContextWidth":spec.context_width,"parameterRoot":root} for root,member in specialists.items()}
        # Capacity counts are exact declarations, not resident memory or
        # achieved quality. Stage graphs own independently addressable
        # parameters; read/gradient/optimizer scheduling is native policy.
        def elements(table):return sum(math.prod(row["shape"]) for row in table.values())
        total=elements(parameters)
        lineage["specialistCapacityLedger"]={"schema":"asterion.specialist-capacity-ledger/1","totalElements":total,
            "fullFp32MasterBytes":4*total,"fullNativeCheckpointF32MasterF64MomentsBytes":20*total,
            "additionalFullRollbackCopyBytes":20*total,"residentClaim":False,
            "activationAndWorkspaceExcluded":True,"freshIndependentEdition":True,
            "stages":{name:{"parameterElements":elements(graph["parameters"]),"fp32ParameterBytes":4*elements(graph["parameters"]),
                "nativeCheckpointF32MasterF64MomentsBytes":20*elements(graph["parameters"]),
                "additionalStageRollbackCopyBytes":20*elements(graph["parameters"]),
                "largestParameterBytes":max(4*math.prod(p["shape"]) for p in graph["parameters"].values())}
              for name,graph in programs.items()}}

    architecture = GraphArchitecture('E05', programs, parameters, {k: _boundary(k, g) for k, g in programs.items()},
                                     lineage, limits)
    return dict(architecture=architecture.record(), stages=stages)


def sound_proposal(spec, resource_profile, owned_assets, *, approval_binding, steps, seed,
                   checkpoint_every, learning_rate, weight_decay=0.01, gradient_clip=1.0,
                   maximum_sample_bytes=1 << 20):
    """Return the signed-request *proposal* only, not a grant or package.

    Source-bound score/brief tokens and typed native fields come from the
    separately granted bank. Flow stages consume detached ``state``, ``time``
    and ``target_velocity`` from flow_training_coordinates, not raw samples
    pretending to be latent targets. Acquisition can still be denied by the
    host; graph completeness alone is not evidence of any acquisition.
    """
    _profile(spec, resource_profile)
    _require(type(approval_binding) is str and re.fullmatch('[a-f0-9]{64}', approval_binding)
             and approval_binding != '0' * 64, 'Expected a bound independent selection digest')
    _require(type(steps) is int and 6 <= steps <= 10_000_000 and type(seed) is int and 0 <= seed < 2**64
             and type(checkpoint_every) is int and 1 <= checkpoint_every <= 64
             and type(maximum_sample_bytes) is int and 1 <= maximum_sample_bytes <= 1 << 20,
             'The signed schedule must cover every E05 stage within the native grant')
    _require(all(type(x) in (float, int) and math.isfinite(x) for x in (learning_rate, gradient_clip, weight_decay))
             and 1e-10 <= learning_rate <= 1 and 0 <= weight_decay <= 1 and learning_rate * weight_decay < 1
             and 1e-9 <= gradient_clip <= 1e4, 'Invalid native optimizer bounds')
    _require(type(owned_assets) is dict and type(owned_assets.get('tokenizer')) is dict
             and type(owned_assets['tokenizer'].get('merges')) in (list, tuple),
             'E05 requires the selected literal tokenizer, not an invented vocabulary')
    merges = owned_assets['tokenizer']['merges']
    _require(len(merges) + 264 <= spec.vocabulary, 'The registered tokenizer exceeds its learned embedding')
    # Bound cumulative pieces before instantiating the ordinary BPE table.
    sizes = {k: 1 for k in range(8, 264)}
    total = 256
    for i, pair in enumerate(merges):
        _require(type(pair) in (list, tuple) and len(pair) == 2 and all(type(k) is int and k in sizes for k in pair),
                 'Invalid exact tokenizer references')
        sizes[264 + i] = sizes[pair[0]] + sizes[pair[1]]
        total += sizes[264 + i]
        _require(total <= 1 << 20, 'Tokenizer exceeds the bounded bootstrap envelope')
    ByteTokenizer(merges)
    template = sound_template(spec, resource_profile, maximum_sample_bytes=maximum_sample_bytes)
    architecture = template['architecture']
    architecture['source'].update(approvalBinding=approval_binding, ownedAssets=deepcopy(owned_assets))
    stages = template['stages']
    plan = dict(steps=steps, seed=seed, checkpoint_every=checkpoint_every, learning_rate=learning_rate,
                weight_decay=weight_decay, gradient_clip=gradient_clip, maximum_sample_bytes=maximum_sample_bytes,
                device='cpu', stages=stages)
    proposal = dict(architecture=architecture, acquisition=plan)
    _require(len(canonical(proposal)) < 1 << 20, 'The E05 proposal exceeds the signed request ceiling')
    return proposal


def verify_sound_proposal(proposal, *, approval_binding):
    """Re-lower the signed selection, not just its role names or parameter set.

    Return exact symbolic tensor entries named as in the ordinary constructor;
    their descriptors have shapes only. The build host must still authenticate
    the request, compare its full selection and verify acquired bytes separately.
    """
    try:
        source = proposal['architecture']['source']
        spec = Architecture.from_record(source['ownedArchitecture'])
        profile = source['soundProfile']
        plan = proposal['acquisition']
        parameters = {k: plan[k] for k in ('steps', 'seed', 'checkpoint_every', 'learning_rate',
                                          'weight_decay', 'gradient_clip', 'maximum_sample_bytes')}
        rebuilt = sound_proposal(spec, profile, source['ownedAssets'], approval_binding=approval_binding, **parameters)
        _require(canonical(rebuilt) == canonical(proposal), 'The E05 recipient, programs or acquisition recipe changed')
        _, programs = _product(spec, profile)
        return {f"owned/{profile['id']}/{entry}": graph for entry, graph in programs.items()}
    except (ValueError, KeyError, TypeError, OverflowError) as error:
        raise OwnedFault('invalid_sound_bootstrap', 'Incomplete signed Sound selection') from error
