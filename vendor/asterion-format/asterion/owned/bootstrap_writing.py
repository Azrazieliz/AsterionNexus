"""Author E07's shared, byte-complete V2 curriculum and resolver graphs.

This is a build-time lowering, not a local training or granting API. Every
inference edge is an ordinary Files portable graph. Request resolution uses
the very same owned slots as the intent and document acquisition branches.
"""
from __future__ import annotations

from copy import deepcopy
from hashlib import sha256
import math
import re

from . import portable
from .contracts import Architecture, OwnedFault, canonical, digest
from .graph_contract import GraphArchitecture
from .resolver_native import native_role
from .tokenization import ByteTokenizer

_LIMITS = dict(maximum_nodes=4096, maximum_parameters=4096, maximum_tensor_elements=1 << 20,
               maximum_total_elements=4 << 20)

# (corpus, sequence root, exact context fields, plan-conditioned)
_STAGES = (
    ('discourse-plan', 'planner', ('brief_tokens',), False),
    ('discourse-revision', 'planner', ('brief_tokens', 'prior_plan'), False),
    ('language-realization', '', ('brief_tokens',), True),
    ('document-revision', 'revision', ('brief_tokens', 'source_text'), False),
    ('semantic-repair', 'revision', ('brief_tokens', 'source_text', 'conflict'), False),
    ('duplex-semantic-parser', 'semantic_parser', ('source_text',), False),
    ('semantic-entailment', '', ('brief_tokens',), True),
)
_STUDIES = dict(language='language-realization', narrative='discourse-plan',
                continuity='semantic-entailment', revision='document-revision')


def _require(ok, message):
    if not ok:
        raise OwnedFault('invalid_writing_bootstrap', message)


def _descriptors(spec):
    """The active WritingModel heads. Uncalled projections are not assets."""
    table = {}
    width, ctx, vocab = spec.width, spec.context_width, spec.vocabulary

    def weight(path, *shape):
        table[path + '.weight'] = dict(shape=list(shape), dtype='f32le')

    def attention(path, dim, context):
        for name in ('q', 'k', 'v', 'out'):
            weight(path + '.' + name, dim, context if name in ('k', 'v') else dim)

    def ff(path, dim):
        hidden = (int(dim * 8 / 3) + 63) // 64 * 64
        weight(path + '.up', hidden, dim)
        weight(path + '.gate', hidden, dim)
        weight(path + '.down', dim, hidden)

    weight('intent.tokens', vocab, ctx)
    for i in range(4):
        weight(f'intent.norms.{i}', ctx)
        attention(f'intent.attention.{i}', ctx, ctx)
        ff(f'intent.ff.{i}', ctx)
    for prefix in ('', 'planner.', 'revision.', 'semantic_parser.', 'entailment.'):
        weight(prefix + 'tokens', vocab, width)
        for i in range(spec.depth):
            block = prefix + f'blocks.{i}.'
            for k in range(3):
                weight(block + f'norms.{k}', width)
            attention(block + 'self_attention', width, width)
            attention(block + 'native_attention', width, ctx)
            ff(block + 'ff', width)
        weight(prefix + 'norm', width)
        if prefix != 'entailment.':
            weight(prefix + 'logits', vocab, width)
    weight('planner.state_projection', ctx, width)
    weight('statement_truth', 3, width)
    table['statement_truth.bias'] = dict(shape=[3], dtype='f32le')
    return table


def _apply(builder, manifest, operation, *, root='', **ports):
    """Splice concrete lowered heads together; no trained-key renaming."""
    shapes = {k: list(builder.shapes[v]) for k, v in ports.items()}
    graph = portable.lower(manifest, operation, shapes, root=root)
    for k, v in ports.items():
        if v in builder.inputs:
            builder.inputs[v] = graph['inputs'][k]
    for wire, row in graph['parameters'].items():
        ports[wire] = builder.parameter(row['owned_name'])
        _require(ports[wire] == wire, 'E07 shared canonical slot substitution')
    for node in graph['nodes']:
        ports[node['id']] = builder.node(node['op'], [ports[e] for e in node['inputs']],
                                         node['shape'], **node['attrs'])
    return {k: ports[v] for k, v in graph['outputs'].items()}


def _programs(manifest, context, tokens, request_context, request_tokens):
    programs, components, stages = {}, [], []
    for name, root, fields, planned in _STAGES:
        judge = name == 'semantic-entailment'
        sequence = 'statement_tokens' if judge else 'tokens'
        inputs = {k: [1, context] for k in fields}
        inputs[sequence] = [1, tokens]
        if planned:
            inputs['plan_tokens'] = [1, tokens]
        b = portable.ProgramBuilder(manifest['parameters'], inputs)
        # Prior plans, source text and observed contradictions are retained as
        # separate bound fields. Concatenation is ordered and lossless; it
        # does not expose the corrected target to the receiving attention.
        for field in fields:
            b.inputs[field]['conversion'] = dict(to='f32', rounding='exact',
                purpose='lossless-integer-index', **{'from': ['int32']})
        source = b.concatenate(fields, 1) if len(fields) > 1 else fields[0]
        native = _apply(b, manifest, 'intent', tokens=source)['context']
        mask = b.reshape(b.binary('not_equal', source, scalar=0), [1, 1, 1, context * len(fields)])
        if planned:
            projected = _apply(b, manifest, 'sequence.context', root='planner', tokens='plan_tokens',
                               native=native, native_mask=mask)
            native, mask = projected['context'], projected['mask']
        entry = 'writing.entailment' if judge else 'sequence'
        outputs = _apply(b, manifest, entry, root=root, tokens=sequence, native=native, native_mask=mask)
        program = b.finish(outputs)
        program.update(entry=entry, owned_architecture=digest(manifest['architecture']))
        programs[name] = program
        components.append(dict(component=name, objective='writing-entailment' if judge else 'sequence',
                               sequence_root=root, media_root=''))
        loss = dict(kind='cross_entropy', output='logits', class_axis=1 if judge else 2,
                    target='truth' if judge else 'targets', weight=1, ignore_index=-100)
        stages.append(dict(entry=name, corpus=name, inputs={k: k for k in inputs}, objectives=[loss], weight=1))

    # The request encoder/decoder are separate inference specializations.
    # They never appear as training stages or introduce untrained weights.
    r, t, d = request_context, request_tokens, manifest['architecture']['context_width']
    programs['request-encoder'] = portable.lower(manifest, 'intent', {'tokens': [1, r]})
    programs['request-decoder'] = portable.lower(manifest, 'sequence', {
        'tokens': [1, t], 'native': [1, r, d], 'native_mask': [1, 1, 1, r]})
    acquired = {wire for s in stages for wire in programs[s['entry']]['parameters']}
    _require(acquired == {'parameter/' + k for k in manifest['parameters']},
             'E07 contains a slot without real objective supervision')
    return programs, components, stages


def _boundary(name, graph):
    def role(key):
        return native_role('asterion:E07/' + key, 'native:tensor')
    return dict(id=f'asterion.E07.{name}/1', version=1, owner_revision='self',
                inputs={k: role(k) for k in graph['inputs']}, outputs={k: role(k) for k in graph['outputs']},
                effects=[], preconditions=[], postconditions=[], numeric_policy='strict-reference-v1',
                fidelity={}, reference_checks=[], applicability='initial-owned-acquisition')


def _assets(assets, vocabulary):
    _require(type(assets) is dict and type(assets.get('initialWriting')) is dict
             and type(assets.get('tokenizer')) is dict, 'Actual E07 writing studies and tokenizer required')
    writing = assets['initialWriting']
    _require(set(writing) == {'studies', 'declaredBoundaries'} and type(writing['studies']) is dict
             and set(writing['studies']) == set(_STUDIES), 'Missing exact E07 study roles')
    limits = writing['declaredBoundaries']
    _require(type(limits) is list and 0 < len(limits) <= 64 and
             all(type(t) is str and t.strip() and len(t.encode('utf-8')) <= 2048 for t in limits),
             'State the actual writing limitations')
    roots = {}
    for role, name in _STUDIES.items():
        t = writing['studies'][role]
        _require(type(t) is str and t.strip() and len(t.encode('utf-8')) <= 65536,
                 'Writing requires bounded, exact retained UTF-8 evidence')
        roots[name] = sha256(t.encode('utf-8')).hexdigest()
    _require(len(set(roots.values())) == 4, 'Distinct E07 roles cannot alias one original')
    merges = assets['tokenizer'].get('merges')
    _require(type(merges) in (list, tuple) and len(merges) + 264 <= vocabulary,
             'E07 lexical capacity must cover all owned pieces')
    sizes, total = [1] * 256, 256
    for pair in merges:
        _require(type(pair) in (list, tuple) and len(pair) == 2 and
                 all(type(k) is int and 8 <= k < len(sizes) + 8 for k in pair), 'Invalid BPE merge')
        size = sizes[pair[0] - 8] + sizes[pair[1] - 8]
        total += size
        _require(total <= 65536, 'Unbounded E07 tokenizer expansion')
        sizes.append(size)
    ByteTokenizer(merges)
    return roots


def exact_graph_limits(programs):
    """Exact static maxima of actual, separately invoked graph edges.
    This does not declare device RAM, authorization, learned capacity or
    simultaneously live tensors. Every graph is independently type-checked.
    """
    graphs=tuple(programs)
    _require(bool(graphs), 'At least one actual writing graph required')
    sizes=[]
    for graph in graphs:
        edges=(*graph['inputs'].values(), *graph['parameters'].values(), *graph['nodes'])
        counts=[math.prod(row['shape']) for row in edges]
        sizes.append((max(counts),sum(counts)))
    return dict(maximum_nodes=max(len(g['nodes']) for g in graphs),
                maximum_parameters=len(set().union(*(set(g['parameters']) for g in graphs))),
                maximum_tensor_elements=max(s[0] for s in sizes),
                maximum_total_elements=max(s[1] for s in sizes))


def writing_template(spec, *, context, tokens, request_context, request_tokens, exact_resources=False):
    """Lower only unsigned, reusable topology. No rights, samples, study
    content, seed, optimizer schedule or learned parameter bytes are baked
    into a build-time asset. The host must bind all of those independently.
    """
    _require(type(spec) is Architecture and spec.profile == 'E07' and spec.context_width % 2 == 0
             and (exact_resources or (spec.depth <= 64 and spec.vocabulary * max(spec.width, spec.context_width) <= 1 << 20)),
             'E07 architecture requires aligned actual semantic operands')
    _require(all(type(n) is int and 1 <= n for n in (context, tokens, request_context, request_tokens))
             and request_context >= 2944 and request_tokens >= 256
             and (exact_resources or (max(context,tokens,request_context,request_tokens)<=1 << 20
                and tokens * spec.vocabulary <= 1 << 20 and request_tokens * spec.vocabulary <= 1 << 20)),
             'Invalid exact training or captured request extent')
    manifest = dict(architecture=spec.record(), parameters=_descriptors(spec))
    programs, components, stages = _programs(manifest, context, tokens, request_context, request_tokens)
    parameters = {}
    for name, slot in manifest['parameters'].items():
        shape = slot['shape']
        init = (dict(kind='constant', value=0 if name.endswith('.bias') else 1) if len(shape) == 1 else
                dict(kind='normal', mean=0, standard_deviation=shape[1] ** -0.5))
        parameters['parameter/' + name] = {**slot, 'trainable': True, 'initializer': init}
    source = dict(author='asterion-developed', purpose='initial-owned-acquisition',
                  ownedArchitecture=spec.record(), acquisitionComponents=components,
                  parameterNames={k: k.removeprefix('parameter/') for k in parameters})
    # The symbolic extent is the actual graph, not an arbitrary small
    # development quota. Native opening and signed acquisition still meter
    # physical resources; the largest active stage is distinct from the total
    # independently teachable language, planning, revision and semantic bank.
    limits = exact_graph_limits(programs.values()) if exact_resources else _LIMITS
    arch = GraphArchitecture('E07', programs, parameters, {k: _boundary(k, g) for k, g in programs.items()},
                             source, limits)
    return dict(architecture=arch.record(), stages=stages)


def writing_proposal(spec, owned_assets, *, approval_binding, context, tokens, request_context,
                     request_tokens, steps, seed, checkpoint_every, learning_rate, weight_decay=.01,
                     gradient_clip=1.0, maximum_sample_bytes=1 << 20):
    """Emit one V2 proposal. A proposal conveys no grant and contains no learned bytes."""
    _require(isinstance(approval_binding, str) and re.fullmatch('[a-f0-9]{64}', approval_binding)
             and approval_binding != '0' * 64, 'Independent approval binding required')
    template = writing_template(spec, context=context, tokens=tokens, request_context=request_context,
                                request_tokens=request_tokens)
    _require(type(steps) is int and len(_STAGES) <= steps <= 10_000_000 and type(seed) is int and 0 <= seed < 2**64
             and type(checkpoint_every) is int and 1 <= checkpoint_every <= 64
             and type(maximum_sample_bytes) is int and 1 <= maximum_sample_bytes <= 1 << 20
             and 4 * max(3 * context + 2 * tokens, context + 3 * tokens) <= maximum_sample_bytes,
             'Every E07 acquisition role must be visited within its actual native grant')
    _require(all(type(n) in (int, float) and math.isfinite(n) for n in (learning_rate, weight_decay, gradient_clip))
             and 1e-10 <= learning_rate <= 1 and 0 <= weight_decay <= 1 and learning_rate * weight_decay < 1
             and 1e-9 <= gradient_clip <= 1e4, 'Unsupported native E07 optimizer')
    _assets(owned_assets, spec.vocabulary)
    arch = template['architecture']
    arch['source'].update(approvalBinding=approval_binding, ownedAssets=deepcopy(owned_assets))
    plan = dict(steps=steps, seed=seed, checkpoint_every=checkpoint_every, learning_rate=learning_rate,
                weight_decay=weight_decay, gradient_clip=gradient_clip, maximum_sample_bytes=maximum_sample_bytes,
                device='cpu', stages=template['stages'])
    proposal = dict(architecture=arch, acquisition=plan)
    _require(len(canonical(proposal)) < 1 << 20, 'The Writing proposal exceeds the signed request ceiling')
    return proposal


def verify_writing_proposal(proposal, *, approval_binding):
    """Independently reconstruct the graph selection before preparing pages.

    This checks symbolic parity only. Authentication, current owner selection,
    actual tensor lineage, native acquisition and acceptance are separate.
    """
    try:
        arch, plan = proposal['architecture'], proposal['acquisition']
        source, graphs = arch['source'], arch['programs']
        spec = Architecture.from_record(source['ownedArchitecture'])
        sizes = graphs['discourse-plan']['inputs']
        args = {k: plan[k] for k in ('steps', 'seed', 'checkpoint_every', 'learning_rate',
                                     'weight_decay', 'gradient_clip', 'maximum_sample_bytes')}
        rebuilt = writing_proposal(spec, source['ownedAssets'], approval_binding=approval_binding,
            context=sizes['brief_tokens']['shape'][1], tokens=sizes['tokens']['shape'][1],
            request_context=graphs['request-encoder']['inputs']['tokens']['shape'][1],
            request_tokens=graphs['request-decoder']['inputs']['tokens']['shape'][1], **args)
        _require(canonical(rebuilt) == canonical(proposal), 'Substituted E07 program, recipe or owner binding')
        return _assets(source['ownedAssets'], spec.vocabulary)
    except (KeyError, IndexError, TypeError, ValueError, OverflowError) as error:
        raise OwnedFault('invalid_writing_bootstrap', 'Incomplete E07 proposal') from error


def writing_samples(proposal, originals, selections, *, approval_binding):
    """Yield the exact V2 stage pages, not an authorization or acquisition.

    ``originals`` maps each study role to its independently reopened bytes.
    ``selections`` supplies ordered examples per component. Every field and
    every target must name an exact (role, start, end) half-open byte range.
    No generated paraphrase, inferred truth, arbitrary fallback, or truncation.
    The host must stage *all* pages before signing the request. Call only for
    evidence already granted for unsealed construction by the host.
    """
    bound = verify_writing_proposal(proposal, approval_binding=approval_binding)
    assets = proposal['architecture']['source']['ownedAssets']
    _require(type(originals) is dict and set(originals) == set(_STUDIES), 'Exact E07 originals required')
    for role, component in _STUDIES.items():
        raw = originals[role]
        _require(type(raw) is bytes and 0 < len(raw) <= 65536 and sha256(raw).hexdigest() == bound[component],
                 'Writing study bytes differ from the selected original')
    tokenizer = ByteTokenizer(assets['tokenizer']['merges'])
    plan, programs = proposal['acquisition'], proposal['architecture']['programs']
    schedule = plan['stages']
    _require(type(selections) is dict and set(selections) == {s['corpus'] for s in schedule}
             and all(type(v) in (tuple, list) and v for v in selections.values())
             and sum(map(len, selections.values())) <= 4096, 'A complete bounded observation bank is required')
    labels = ('entailed', 'contradicted', 'unknown')
    for index, stage in enumerate(schedule):
        name = stage['corpus']
        visits = plan['steps'] // len(schedule) + (index < plan['steps'] % len(schedule))
        _require(len(selections[name]) <= visits, 'An observation would be retained without being consumed')
        graph = programs[stage['entry']]
        judge = graph['entry'] == 'writing.entailment'
        direct = set(graph['inputs']) - {'tokens'}
        answer = 'truth' if judge else 'targets'
        for row in selections[name]:
            _require(type(row) is dict and set(row) == direct | {answer}, 'Incomplete source or target selection')
            fields, evidence, decoded = {}, set(), {}
            for k, selection in row.items():
                _require(type(selection) in (tuple, list) and len(selection) == 3, 'Expected one source byte range')
                role, start, end = selection
                _require(type(role) is str and role in originals and type(start) is int and type(end) is int
                         and 0 <= start < end <= len(originals[role]), 'Unbound or empty UTF-8 selection')
                try:
                    decoded[k] = originals[role][start:end].decode('utf-8')
                except UnicodeDecodeError as error:
                    raise OwnedFault('invalid_writing_bootstrap', 'Selection splits an original scalar') from error
                evidence.add(bound[_STUDIES[role]])
            _require(name not in bound or bound[name] in evidence, 'Writing role not supported by the selected original')
            target_role, start, end = row[answer]
            for k in sorted(direct):
                role, lo, hi = row[k]
                _require(decoded[k] != decoded[answer] and (role != target_role or hi <= start or end <= lo),
                         'Direct target leakage into Writing context')
                indices = tokenizer.encode(decoded[k], bos=True, eos=True)
                n = graph['inputs'][k]['shape'][1]
                _require(len(indices) <= n, 'Complete original context requires a larger resource profile')
                fields[k] = dict(shape=[1, n], dtype='int32', values=indices + [0] * (n - len(indices)))
            if judge:
                _require(decoded[answer] in labels, 'A separately supplied exact three-way observation is required')
                fields[answer] = dict(shape=[1], dtype='f32le', values=[labels.index(decoded[answer])])
            else:
                raw = tokenizer.encode(decoded[answer])
                n = graph['inputs']['tokens']['shape'][1]
                _require(len(raw) < n, 'The actual target and EOS must fit without truncation')
                pad = n - len(raw) - 1
                fields['tokens'] = dict(shape=[1, n], dtype='int32', values=[tokenizer.BOS] + raw + [0] * pad)
                fields[answer] = dict(shape=[1, n], dtype='f32le', values=raw + [tokenizer.EOS] + [-100] * pad)
            yield dict(stage=f'stage-{index}', evidence=sorted(evidence), fields=fields)
