"""E06's owned Voice topology and measured-observation V2 page contract.

The template is a build asset, not a model or independent grant. A trusted
host still supplies actual construction observations, the approved phone
inventory and schedule. The Android writer never needs Python at runtime.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
from hashlib import sha256
import json
import math
import re

from . import portable
from .bootstrap_media import Join, boundary, media_shapes, parameters
from .contracts import Architecture, OwnedFault, canonical, digest
from .graph_contract import GraphArchitecture
from .tokenization import ByteTokenizer

_LIMITS = dict(maximum_nodes=4096, maximum_parameters=4096,
               maximum_tensor_elements=1 << 20, maximum_total_elements=4 << 20)
_SEQUENCES = {'phonology': 'frontend', 'singing-score': 'voice_score',
              'singing-alignment': 'singing_alignment', 'vocal-identity-construction': 'identity_structure'}
_OBSERVED = {'acoustic-alignment', 'speech-transcription', 'waveform-codec'}


def _require(ok, message):
    if not ok:
        raise OwnedFault('invalid_voice_bootstrap', message)


def _shapes(spec, specialists=None):
    """VoiceModel uses phone and acoustic context, not E05's graph adapter."""
    roots = (*_SEQUENCES.values(), 'transcription', 'linguistic')
    table = media_shapes(spec, roots=roots, stem='waveform.', dimensions=1)
    # Distinct lexical/acoustic-expression specialists can grow separately
    # without changing the continuous waveform or shared context interfaces.
    for root,member in (specialists or {}).items():
        selected=media_shapes(member,roots=(root,),stem='waveform.',dimensions=1)
        table={k:v for k,v in table.items() if not k.startswith(root+'.')}
        table.update({k:v for k,v in selected.items() if k.startswith(root+'.')})
    table = {k: v for k, v in table.items() if not k.startswith('construction.')}
    del table['linguistic.logits.weight']  # performance projects hidden states

    def affine(name, out, incoming, *kernel):
        table[name + '.weight'] = dict(shape=[out, incoming, *kernel], dtype='f32le')
        table[name + '.bias'] = dict(shape=[out], dtype='f32le')

    incoming = spec.input_channels
    for i, size in enumerate(spec.codec_widths):
        affine(f'alignment_features.{2*i}', size, incoming, 9)
        incoming = size
    affine('alignment_logits', spec.vocabulary, incoming)
    affine('transcription_context', spec.context_width, incoming)
    for name, count in [('duration', 1), ('pitch', 2), ('note_pitch_delta', 1), ('effort', 1),
                        ('register', spec.region_classes), ('acoustic', spec.context_width)]:
        affine(name, count, (specialists or {}).get('linguistic',spec).width)
    for name, count in [('performance', 3), ('timeline', 2), ('expression', spec.region_classes + 1),
                        ('identity', spec.context_width)]:
        affine(name + '_controls', spec.context_width, count)
    return table


def _validate_profile(spec, profile, limits=None):
    limits = _LIMITS if limits is None else limits
    _require(set(limits) == set(_LIMITS) and all(type(n) is int and n > 0 for n in limits.values()), 'Exact owned Voice graph resource profile required')
    cap = limits['maximum_tensor_elements']
    _require(type(spec) is Architecture and spec.profile == 'E06' and spec.context_width % 2 == 0
             and spec.depth <= 64 and len(spec.codec_widths) <= 16 and spec.vocabulary >= 264
             and max(spec.width, spec.context_width, spec.codec_widths[-1]) * spec.vocabulary <= cap
             and spec.region_classes >= 2 and max(spec.window, spec.sample_rate) <= cap
             and all(n * n <= cap for n in spec.codec_widths), 'Bounded Voice architecture required')
    _require(type(profile) is dict and type(profile.get('extent')) in (list, tuple)
             and len(profile['extent']) == 1 and type(profile.get('id')) is str
             and re.fullmatch('[A-Za-z0-9._-]{1,128}', profile['id']), 'Expected an exact E06 profile')
    dims = [profile['extent'][0], *(profile.get(k) for k in ('phone_capacity', 'token_capacity',
            'context_capacity', 'maximum_source_bytes', 'steps', 'maximum_steps'))]
    _require(all(type(n) is int and 0 < n <= cap for n in dims), 'Invalid Voice resource policy')
    samples, phones, tokens, context, maximum, steps, limit = dims
    features = (samples - 1) // (4 ** len(spec.codec_widths)) + 1
    _require(steps <= limit and maximum >= 44 and 4 * samples * spec.input_channels <= cap
             and max(tokens, features) * spec.vocabulary <= cap and context * spec.context_width <= cap
             and phones * max(spec.region_classes, spec.context_width) <= cap,
             'Voice clocks or observations exceed signed topology grants')


def _curriculum(spec, profile, manifest, specialists=None):
    """Compose the same acoustic, speech, performance and waveform producers
    used in executable_providers. No imported model or external AI service.
    """
    t, p = profile['token_capacity'], profile['phone_capacity']
    count, samples = profile['context_capacity'], profile['extent'][0]
    depth, ctx = len(spec.codec_widths), spec.context_width
    frames = (samples - 1) // (4 ** depth) + 1
    latent = [1, spec.latent_channels, (samples - 1) // (2 ** depth) + 1]
    shapes = dict(brief_tokens=[1, count], tokens=[1, t], phones=[1, p],
                  media=[1, spec.input_channels, samples], speech_mask=[1, 1, 1, frames],
                  identity=[1, p, ctx], start=[1, p], end=[1, p], state=latent, time=[1], source=latent)
    programs, components, stages = {}, [], []

    def begin(*names):
        return Join(manifest['parameters'], {k: shapes[k] for k in names})

    def apply(b, entry, root='', output_extent=None, **inputs):
        role='linguistic' if entry=='voice.performance' else root if entry=='sequence' else None
        actual=(specialists or {}).get(role,spec)
        member={**manifest,'architecture':actual.record()}
        selected = portable.lower(member, entry, {k: list(b.shapes[v]) for k, v in inputs.items()},
                                  root=root, output_extent=output_extent)
        return b.apply(selected, **inputs)

    def brief(b):
        intent = apply(b, 'intent', tokens='brief_tokens')['context']
        mask = b.reshape(b.binary('not_equal', 'brief_tokens', scalar=0), [1, 1, 1, count])
        return dict(native=intent, native_mask=mask)

    def finish(b, component, objective, outputs, losses, root='', media=''):
        entry = {'voice-alignment': 'voice.alignment', 'voice-performance': 'voice.performance',
                 'flow': 'media.velocity', 'speech-transcription': 'sequence'}.get(objective, objective)
        programs[component] = dict(b.finish(outputs), entry=entry, owned_architecture=digest(spec.record()))
        components.append(dict(component=component, objective=objective, sequence_root=root, media_root=media))
        stages.append(dict(entry=component, corpus=component, weight=1,
                           inputs={k: k for k in b.inputs}, objectives=losses))

    def loss(kind, output, target, **kw):
        return dict(kind=kind, output=output, target=target, weight=1, **kw)

    def classes(output='logits', target='targets'):
        return loss('cross_entropy', output, target, class_axis=2, ignore_index=-100)

    for name, root in _SEQUENCES.items():
        b = begin('brief_tokens', 'tokens')
        out = apply(b, 'sequence', root=root, tokens='tokens', **brief(b))
        finish(b, name, 'sequence', out, [classes()], root=root)

    b = begin('tokens', 'media', 'speech_mask')
    memory = apply(b, 'voice.transcription.context', media='media')['context']
    out = apply(b, 'sequence', root='transcription', tokens='tokens', native=memory, native_mask='speech_mask')
    finish(b, 'speech-transcription', 'speech-transcription', out, [classes()], root='transcription')

    b = begin('media')
    out = apply(b, 'voice.alignment', media='media')
    finish(b, 'acoustic-alignment', 'voice-alignment', out, [loss('ctc', 'logits', 'ctcLabels')])

    # Expose *logits* to the fused BCE adjoint, not the sigmoid probabilities
    # returned by voice.performance. Learn log F0 before the output safety
    # clamp, so a newly initialized head below log(30) can still learn.
    b = begin('brief_tokens', 'phones')
    b.inputs['phones']['conversion'] = dict(to='f32', rounding='exact',
        purpose='lossless-integer-index', **{'from': ['int32']})
    native = brief(b)
    hidden = portable.sequence_hidden(b, 'phones', native['native'], (specialists or {}).get('linguistic',spec), 'linguistic',
                                      causal=False, native_mask=native['native_mask'])
    pitch = b.linear(hidden, 'pitch')

    def row(edge):
        return b.reshape(edge, [1, p])

    duration = b.binary('add', b.unary('softplus', b.linear(hidden, 'duration')), scalar=1)
    outputs = dict(acoustic=b.linear(hidden, 'acoustic'), duration=row(b.unary('log', duration)),
                   hz=row(b.slice(pitch, [0, 0, 0], [1, p, 1])),
                   voiced_logits=row(b.slice(pitch, [0, 0, 1], [1, p, 1])),
                   effort_logits=row(b.linear(hidden, 'effort')), register_logits=b.linear(hidden, 'register'),
                   note_delta=row(b.binary('mul', b.unary('tanh', b.linear(hidden, 'note_pitch_delta')),
                                           scalar=math.log(2) / 12)))
    finish(b, 'performance', 'voice-performance', outputs, [
        loss('mse', 'acoustic', 'acoustic', validity='acoustic_valid'),
        loss('l1', 'duration', 'log_duration', validity='phone_valid'),
        loss('l1', 'hz', 'log_hz', validity='voiced'),
        loss('binary_cross_entropy', 'voiced_logits', 'voiced', validity='phone_valid'),
        loss('binary_cross_entropy', 'effort_logits', 'effort', validity='phone_valid'),
        classes('register_logits', 'register'),
        loss('l1', 'note_delta', 'observed_log_note_ratio', validity='note_valid')])

    b = begin('media')
    encoded = apply(b, 'codec.encode', root='waveform', media='media')['latent']
    restored = apply(b, 'codec.decode', root='waveform', latent=encoded, output_extent=profile['extent'])
    finish(b, 'waveform-codec', 'codec', dict(reconstruction=restored['media']),
           [loss('l1', 'reconstruction', 'media')], media='waveform')

    # Source, state, time and target_velocity are the detached conditioning
    # and flow coordinates, *not* a target waveform fed to its own predictor.
    b = begin('brief_tokens', 'phones', 'identity', 'start', 'end', 'state', 'time', 'source')
    native = brief(b)
    performance = apply(b, 'voice.performance', tokens='phones', **native)
    mask = b.reshape(b.binary('not_equal', 'phones', scalar=0), [1, 1, 1, p])
    conditioned = apply(b, 'voice.context', identity='identity', start='start', end='end',
                        phone_mask=mask, **native, **performance)
    out = apply(b, 'media.velocity', root='waveform', state='state', time='time', source='source',
                native=conditioned['context'], native_mask=conditioned['mask'])
    finish(b, 'waveform-flow', 'flow', out, [loss('mse', 'velocity', 'target_velocity')], media='waveform')
    return programs, components, stages


def voice_template(spec, resource_profile, *, limits=None, specialist_dimensions=None, capacity_edition=None):
    """No original bytes, annotations, approval binding, schedule, or weights."""
    limits = resource_profile.get('graph_limits', _LIMITS) if limits is None else limits
    _require(resource_profile.get('graph_limits', _LIMITS) == limits, 'The signed resource topology must retain its graph limits')
    _validate_profile(spec, resource_profile, limits)
    specialists={}
    for root,dimensions in (specialist_dimensions or {}).items():
        _require(root in (*_SEQUENCES.values(),'transcription','linguistic') and isinstance(dimensions,dict) and set(dimensions)=={'width','depth','heads'},
                 'Only independently acquired Voice sequence roots can change internal topology')
        selected=replace(spec,**dimensions)
        _validate_profile(selected,resource_profile,limits)
        specialists[root]=selected
    manifest = dict(architecture=spec.record(), parameters=_shapes(spec,specialists))
    programs, components, stages = _curriculum(spec, resource_profile, manifest, specialists)
    params = parameters(manifest['parameters'])
    source = dict(author='asterion-developed', purpose='initial-owned-acquisition',
                  ownedArchitecture=spec.record(), acquisitionComponents=components,
                  voiceProfile=deepcopy(resource_profile), parameterNames={k: k.removeprefix('parameter/') for k in params})
    if specialists:
        source["voiceSpecialistTopology"]={root:{"width":member.width,"depth":member.depth,"heads":member.heads,
            "sharedContextWidth":spec.context_width,"parameterRoot":root} for root,member in specialists.items()}
        # Capacity counts are exact declarations, not resident memory or
        # achieved quality. Stage graphs own independently addressable
        # parameters; read/gradient/optimizer scheduling is native policy.
        def elements(table):return sum(math.prod(row["shape"]) for row in table.values())
        total=elements(params)
        source["specialistCapacityLedger"]={"schema":"asterion.specialist-capacity-ledger/1","totalElements":total,
            "fullFp32MasterBytes":4*total,"fullNativeCheckpointF32MasterF64MomentsBytes":20*total,
            "additionalFullRollbackCopyBytes":20*total,"residentClaim":False,
            "activationAndWorkspaceExcluded":True,"freshIndependentEdition":True,
            "stages":{name:{"parameterElements":elements(graph["parameters"]),"fp32ParameterBytes":4*elements(graph["parameters"]),
                "nativeCheckpointF32MasterF64MomentsBytes":20*elements(graph["parameters"]),
                "additionalStageRollbackCopyBytes":20*elements(graph["parameters"]),
                "largestParameterBytes":max(4*math.prod(p["shape"]) for p in graph["parameters"].values())}
              for name,graph in programs.items()}}

    if capacity_edition is not None:
        _require(isinstance(capacity_edition,str) and re.fullmatch('[A-Za-z0-9._-]{1,128}',capacity_edition),'Exact Voice capacity edition')
        source["voiceCapacityEdition"]=capacity_edition
    topology = GraphArchitecture('E06', programs, params, {k: boundary('E06', k, g) for k, g in programs.items()},
                                 source, limits)
    return dict(architecture=topology.record(), stages=stages)


def voice_proposal(spec, resource_profile, owned_assets, *, approval_binding, steps, seed,
                   checkpoint_every, learning_rate, weight_decay=.01, gradient_clip=1.,
                   maximum_sample_bytes=1 << 20):
    """Bind the host-selected observations to the unsealed acquisition plan."""
    _require(type(approval_binding) is str and re.fullmatch('[a-f0-9]{64}', approval_binding)
             and approval_binding != '0' * 64, 'An independent enrollment binding is required')
    _require(type(steps) is int and 9 <= steps <= 10_000_000 and type(seed) is int and 0 <= seed < 2**64
             and type(checkpoint_every) is int and 1 <= checkpoint_every <= 64
             and type(maximum_sample_bytes) is int and 1 <= maximum_sample_bytes <= (4 << 20 if resource_profile.get('id') == 'nexus.voice.library48k.v2' else 1 << 20),
             'All nine Voice roles must be visited within signed V2 grants')
    _require(all(type(v) in (float, int) and math.isfinite(v) for v in (learning_rate, gradient_clip, weight_decay))
             and 1e-10 <= learning_rate <= 1 and 0 <= weight_decay <= 1 and learning_rate * weight_decay < 1
             and 1e-9 <= gradient_clip <= 1e4, 'Invalid Voice optimizer')
    template = voice_template(spec, resource_profile)
    _require(type(owned_assets) is dict and owned_assets.get('tokenizer') == {'merges': []}
             and type(owned_assets.get('phone_inventory')) is list and owned_assets['phone_inventory'],
             'The observed literal bootstrap requires a byte-complete tokenizer and phoneme inventory')
    seen = set()
    for phone in owned_assets['phone_inventory']:
        _require(type(phone) is dict and type(phone.get('id')) is int
                 and 0 < phone['id'] < spec.vocabulary and phone['id'] not in seen
                 and all(type(phone.get(k)) is str and phone[k].strip() for k in ('symbol', 'language'))
                 and type(phone.get('features')) in (list, dict) and phone['features'],
                 'Expected distinct, nonblank articulated phones')
        seen.add(phone['id'])
    arch = template['architecture']
    # The private numerical grant covers labels and nonduplicated evidence
    # masks as well as predictors. Count the waveform once for autoencoding.
    p, t = resource_profile['phone_capacity'], resource_profile['token_capacity']
    target_counts = {**{k: t for k in _SEQUENCES}, 'speech-transcription': t,
                     'acoustic-alignment': p + 2, 'waveform-codec': 0,
                     'waveform-flow': math.prod(arch['programs']['waveform-flow']['inputs']['state']['shape']),
                     # acoustic, acoustic_valid, and eight per-phone controls.
                     'performance': p * (2 * spec.context_width + 8)}
    for role, graph in arch['programs'].items():
        size = target_counts[role] + sum(math.prod(r['shape']) for r in graph['inputs'].values())
        _require(size * 4 <= maximum_sample_bytes, 'Observed Voice page exceeds its signed numerical grant')
    arch['source'].update(ownedAssets=deepcopy(owned_assets), approvalBinding=approval_binding)
    policy = dict(steps=steps, seed=seed, checkpoint_every=checkpoint_every, learning_rate=learning_rate,
                  weight_decay=weight_decay, gradient_clip=gradient_clip, maximum_sample_bytes=maximum_sample_bytes,
                  device='cpu', stages=template['stages'])
    proposal = dict(architecture=arch, acquisition=policy)
    _require(len(canonical(proposal)) < 1 << 20, 'The signed Voice request exceeds its grant')
    return proposal


def verify_voice_proposal(proposal, *, approval_binding):
    """Reconstruct the exact topology, losses, optimizer and source binding."""
    try:
        source, policy = proposal['architecture']['source'], proposal['acquisition']
        spec = Architecture.from_record(source['ownedArchitecture'])
        options = {k: policy[k] for k in ('steps', 'seed', 'checkpoint_every', 'learning_rate', 'weight_decay',
                                          'gradient_clip', 'maximum_sample_bytes')}
        actual = voice_proposal(spec, source['voiceProfile'], source['ownedAssets'],
                                approval_binding=approval_binding, **options)
        _require(canonical(actual) == canonical(proposal), 'Substituted Voice topology or enrollment')
    except (ValueError, KeyError, TypeError, OverflowError) as error:
        raise OwnedFault('invalid_voice_bootstrap', 'Incomplete signed Voice selection') from error


def voice_recording_page(proposal, component, original, annotation=None, *, approval_binding):
    """V2 journal projection, with literal bytes retained inside the signed sample.

    These are *already enrolled* construction bytes, not a grant. For codec
    only the WAVE is needed. The other roles also retain one paired UTF-8
    annotation, independently hash-pinned by the host. Native replay derives
    all PCM, actual clocks, acoustic masks, CTC rows and teacher-forcing tokens.
    """
    verify_voice_proposal(proposal, approval_binding=approval_binding)
    profile = proposal['architecture']['source']['voiceProfile']
    _require(component in _OBSERVED and type(original) is bytes and 0 < len(original) <= profile['maximum_source_bytes'],
             'Original recording or acoustic role is unavailable')
    index = next(i for i, s in enumerate(proposal['acquisition']['stages']) if s['corpus'] == component)
    evidence = [sha256(original).hexdigest()]
    observation = dict(waveHex=original.hex())
    if component == 'waveform-codec':
        _require(annotation is None, 'Codec has no text supervision')
    else:
        _require(type(annotation) is bytes and 0 < len(annotation) <= 65536, 'Missing bounded annotation')
        try:
            observation['annotationUtf8'] = annotation.decode('utf-8')
        except UnicodeDecodeError as error:
            raise OwnedFault('invalid_voice_bootstrap', 'Invalid annotation encoding') from error
        evidence.append(sha256(annotation).hexdigest())
    return dict(stage=f'stage-{index}', evidence=evidence, voice=observation)


def _checked_score(score, text, spec, profile):
    _require(type(score) is dict and set(score) == {'kind', 'notes'} and type(score['notes']) is list
             and ((score['kind'] == 'speech' and not score['notes'])
                  or (score['kind'] == 'singing' and score['notes'])), 'Unobserved singing score')
    rate = spec['sample_rate']

    def samples(clock):
        _require(type(clock) is dict and set(clock) == {'numerator', 'denominator'}
                 and type(clock['numerator']) is int and type(clock['denominator']) is int
                 and clock['numerator'] >= 0 and clock['denominator'] > 0, 'Invalid note clock')
        result = Fraction(clock['numerator'] * rate, clock['denominator'])
        _require(result.denominator == 1, 'Sub-sample note boundary')
        return result.numerator

    notes = {}
    end = 0
    for i, note in enumerate(score['notes']):
        _require(type(note) is dict and set(note) == {'id', 'start', 'duration', 'frequency_hz', 'text_start',
                 'text_end', 'register', 'effort', 'dynamics'} and type(note['id']) is str and note['id']
                 and note['id'] not in notes and type(note['register']) is str and note['register']
                 and type(note['frequency_hz']) in (int, float) and 1 <= note['frequency_hz'] < rate / 2
                 and type(note['text_start']) is int and type(note['text_end']) is int
                 and 0 <= note['text_start'] < note['text_end'] <= len(text)
                 and all(type(note[k]) in (int, float) and 0 <= note[k] <= 1 for k in ('effort', 'dynamics')),
                 'Invalid sung identity, literal range, pitch or effort')
        onset, duration = samples(note['start']), samples(note['duration'])
        _require(end <= onset and duration > 0 and onset + duration <= profile['extent'][0],
                 'Sung note is outside the actual waveform clock')
        end = onset + duration
        notes[note['id']] = i
    return notes


def voice_sequence_page(proposal, component, original, *, approval_binding, enrolled_sha256):
    """Project an already reviewed paired construction observation to V2.

    No rule, predicted label, or speaker identity is minted here. The selected
    original is the canonical UTF-8 pair for one exact sequence objective, not
    the user's recording or a substitute for its independent authorization.
    Only captured context enters intent. The complete paired value is shifted
    by one step, with an explicit EOS and no gradient on padding. The host
    signs the resulting index; this preparation routine cannot grant access.
    """
    verify_voice_proposal(proposal, approval_binding=approval_binding)
    _require(component in _SEQUENCES and type(original) is bytes and 0 < len(original) <= 65536
             and sha256(original).hexdigest() == enrolled_sha256, 'Expected one pinned Voice sequence pair')
    source = proposal['architecture']['source']
    profile = source['voiceProfile']
    try:
        pair = json.loads(original.decode('utf-8'))
        _require(type(pair) is dict and set(pair) == {'component', 'captured_context', 'value'}
                 and pair['component'] == component and canonical(pair) == original,
                 'Duplicate keys, unpaired fields or wrong Voice objective')
        context, target = pair['captured_context'], pair['value']
        _require(type(context) is dict and context and type(target) is dict and target
                 and canonical(target) not in canonical(context), 'Missing context or direct label leakage')
    except (ValueError, RecursionError, OverflowError) as error:
        raise OwnedFault('invalid_voice_bootstrap', 'Voice pair requires bounded canonical UTF-8') from error

    if component != 'vocal-identity-construction':
        text = context.get('transcript')
        _require(type(text) is str and text.strip(), 'A literal vocal transcript is required')
        pronunciation = target if component == 'phonology' else context.get('pronunciation')
        _require(type(pronunciation) is dict and type(pronunciation.get('units')) is list
                 and 0 < len(pronunciation['units']) <= profile['phone_capacity'],
                 'Missing complete pronunciation')
        inventory = {v['id']: v['language'] for v in source['ownedAssets']['phone_inventory']}
        next_start = 0
        covered = set()
        for row in pronunciation['units']:
            _require(type(row) is dict and set(row) == {'phone', 'stress', 'boundary', 'start', 'end'}
                     and type(row['phone']) is int and row['phone'] in inventory
                     and type(row['stress']) in (int, float) and 0 <= row['stress'] <= 1
                     and row['boundary'] in ('none', 'syllable', 'word', 'phrase', 'sentence')
                     and inventory[row['phone']] == pronunciation.get('language')
                     and type(row.get('start')) is int and type(row.get('end')) is int
                     and next_start <= row['start'] <= row['end'] <= len(text),
                     'Phone is not grounded in its admitted inventory and literal clock')
            next_start = row['start']
            covered.update(range(row['start'], row['end']))
        _require(all(c.isspace() or i in covered for i, c in enumerate(text)), 'Unobserved pronunciation')
        if component == 'phonology':
            _require(set(context) in ({'transcript', 'instruction', 'sourceScore'},
                                      {'transcript', 'instruction', 'sourceScore', 'locale'})
                     and type(context['instruction']) is str
                     and context.get('locale', target['language']) == target['language'],
                     'Substituted Voice phonology context')
        else:
            score = target if component == 'singing-score' else context.get('score')
            notes = _checked_score(score, text, source['ownedArchitecture'], profile)
            if component == 'singing-score':
                _require(set(context) in ({'transcript', 'instruction', 'pronunciation'},
                                          {'transcript', 'instruction', 'pronunciation', 'deliveryMode'})
                         and type(context['instruction']) is str
                         and context.get('deliveryMode', target['kind']) == target['kind'],
                         'Substituted Voice score context')
            else:
                _require(set(context) == {'transcript', 'pronunciation', 'score'}
                         and score['kind'] == 'singing' and type(target.get('segments')) is list
                         and 0 < len(target['segments']) <= profile['phone_capacity'],
                         'Unpaired singing alignment')
                phones = pronunciation['units']
                last = (-1, -1)
                for segment in target['segments']:
                    _require(type(segment) is dict and type(segment.get('phone_index')) is int
                             and 0 <= segment['phone_index'] < len(phones)
                             and type(segment.get('note_id')) is str and segment['note_id'] in notes
                             and type(segment.get('weight')) in (int, float) and segment['weight'] >= 1e-12,
                             'Missing observed note or phone assignment')
                    at = (segment['phone_index'], notes[segment['note_id']])
                    unit, note = phones[at[0]], score['notes'][at[1]]
                    _require(max(unit['start'], note['text_start']) < min(unit['end'], note['text_end']),
                             'Sung segment is detached from its literal range')
                    _require(all(prior <= now <= prior + 1 for prior, now in zip(last, at)),
                             'Reordered or omitted singing observation')
                    last = at
                _require(last == (len(phones) - 1, len(notes) - 1), 'Incomplete singing alignment')

    def index_row(values):
        return dict(shape=[1, len(values)], dtype='int32', values=values)

    tokenizer = ByteTokenizer(source['ownedAssets']['tokenizer']['merges'])
    brief = tokenizer.encode(canonical(context).decode(), bos=True, eos=True)
    label = tokenizer.encode(canonical(target).decode())
    n, t = profile['context_capacity'], profile['token_capacity']
    _require(len(brief) <= n and len(label) < t, 'Voice observation would be truncated')
    padding = t - len(label) - 1
    fields = dict(brief_tokens=index_row(brief + [tokenizer.PAD] * (n - len(brief))),
                  tokens=index_row([tokenizer.BOS] + label + [tokenizer.PAD] * padding),
                  targets=index_row(label + [tokenizer.EOS] + [-100] * padding))
    index = next(i for i, s in enumerate(proposal['acquisition']['stages']) if s['corpus'] == component)
    return dict(stage=f'stage-{index}', evidence=[enrolled_sha256], fields=fields)
