"""Shared build-time symbols for owned media curricula, never runtime weights.

The constructor, ordinary production programs and acquisition graphs must agree
on one reachable slot set. In particular, keep actual ConvTranspose dimensions
and never create the unused NativeSequence.state_projection as learned state.
"""
from __future__ import annotations

from copy import deepcopy
import math

from . import portable
from .contracts import OwnedFault
from .resolver_native import native_role


def _require(ok, message):
    if not ok:
        raise OwnedFault("invalid_media_bootstrap", message)


def media_shapes(spec, *, roots, stem=None, dimensions=None, edit=False, temporal_levels=None):
    """Emit the actual active sequence, intent, construction and flow slots."""
    table = {}
    width, ctx, vocab = spec.width, spec.context_width, spec.vocabulary

    def weight(name, *shape, bias=False):
        table[name + '.weight'] = dict(shape=list(shape), dtype='f32le')
        if bias:
            table[name + '.bias'] = dict(shape=[shape[0]], dtype='f32le')

    def attention(name, size, memory):
        for part in ('q', 'k', 'v', 'out'):
            weight(name + '.' + part, size, memory if part in ('k', 'v') else size)

    def ff(name, size):
        hidden = (int(size * 8 / 3) + 63) // 64 * 64
        weight(name + '.up', hidden, size)
        weight(name + '.gate', hidden, size)
        weight(name + '.down', size, hidden)

    def blocks(root):
        for i in range(spec.depth):
            base = f'{root}.blocks.{i}'
            for k in range(3):
                weight(f'{base}.norms.{k}', width)
            attention(base + '.self_attention', width, width)
            attention(base + '.native_attention', width, ctx)
            ff(base + '.ff', width)
        weight(root + '.norm', width)

    for root in roots:
        weight(root + '.tokens', vocab, width)
        blocks(root)
        weight(root + '.logits', vocab, width)
    weight('intent.tokens', vocab, ctx)
    weight('construction.tokens', vocab, ctx)
    weight('construction.numeric.0', ctx, 16, bias=True)
    weight('construction.numeric.2', ctx, ctx, bias=True)
    for i in range(2):
        attention(f'construction.lexical.{i}', ctx, ctx)
        weight(f'construction.lexical_norm.{i}', ctx)
        ff(f'construction.lexical_ff.{i}', ctx)
    for i in range(4):
        attention(f'intent.attention.{i}', ctx, ctx)
        weight(f'intent.norms.{i}', ctx)
        ff(f'intent.ff.{i}', ctx)
        attention(f'construction.graph.{i}', ctx, ctx)
        weight(f'construction.norm.{i}', ctx)
        weight(f'construction.edge.{i}', ctx, ctx)
        ff(f'construction.ff.{i}', ctx)

    if stem is None and dimensions is None and not edit:
        # File Creator shares the sequence, intent and typed context encoders
        # but has its own perceptual branches, not a velocity field or codec.
        return table

    def residual(base, channels, rank=dimensions):
        for name in ('norm1', 'norm2'):
            weight(base + '.' + name, channels, bias=True)
        for name in ('first', 'second'):
            weight(base + '.' + name, channels, channels, *((3,) * rank), bias=True)

    widths = (spec.input_channels, *spec.codec_widths)
    latent = spec.latent_channels
    weight(stem + 'codec.encoder.' + str(2 * len(spec.codec_widths)), latent, widths[-1], *((1,) * dimensions), bias=True)
    weight(stem + 'codec.decoder.0', widths[-1], latent, *((1,) * dimensions), bias=True)
    for i, current in enumerate(spec.codec_widths):
        kernel=((4 if i<temporal_levels else 3),4,4) if temporal_levels is not None else ((4,)*dimensions)
        weight(stem + f'codec.encoder.{2*i}', current, widths[i], *kernel, bias=True)
        residual(stem + f'codec.encoder.{2*i+1}', current)
        reverse = 2 * (len(spec.codec_widths) - i)
        residual(stem + f'codec.decoder.{reverse-1}', current)
        # Transposed weights use [input, output, *kernel].
        weight(stem + f'codec.decoder.{reverse}', current, widths[i], *kernel)
        table[stem + f'codec.decoder.{reverse}.bias'] = dict(shape=[widths[i]], dtype='f32le')
    weight(stem + 'input', width, latent, *((3,) * dimensions), bias=True)
    weight(stem + 'source', width, latent, *((1,) * dimensions), bias=True)
    weight(stem + 'time.0', 4 * width, width, bias=True)
    weight(stem + 'time.2', width, 4 * width, bias=True)
    for i in range(spec.depth):
        base = stem + f'blocks.{i}'
        for k in range(4):
            weight(f'{base}.norms.{k}', width)
        attention(base + '.local', width, width)
        if temporal_levels is not None:
            weight(base+'.temporal_norm',width)
            attention(base+'.temporal',width,width)
        attention(base + '.global_attention', width, width)
        attention(base + '.native', width, ctx)
        ff(base + '.ff', width)
        weight(base + '.modulation', 4 * width, width, bias=True)
    weight(stem + 'output_norm', width)
    weight(stem + 'output', latent, width, *((3,) * dimensions), bias=True)
    if edit:
        # GroundedEditModel is a 2D branch even for temporal generation.
        for i, current in enumerate(spec.codec_widths):
            weight(f'edit.encoder.{i}.0', current, widths[i], 4, 4, bias=True)
            residual(f'edit.encoder.{i}.1', current, 2)
            residual(f'edit.decode.{i}', current, 2)
            output = widths[i] if i else 1
            weight(f'edit.up.{i}', current, output, 4, 4)
            table[f'edit.up.{i}.bias'] = dict(shape=[output], dtype='f32le')
        weight('edit.project', width, widths[-1], 1, 1, bias=True)
        blocks('edit')
        weight('edit.restore', widths[-1], width, 1, 1, bias=True)
    return table


class Join(portable.ProgramBuilder):
    """Compose actual portable programs by alpha-renaming temporary edges only."""
    def apply(self, graph, *, select=None, **edges):
        _require(set(edges) == set(graph['inputs']), 'Incomplete media portable graph binding')
        for name, descriptor in graph['inputs'].items():
            target = edges[name]
            _require(list(self.shapes[target]) == descriptor['shape'], 'Mismatched media producer shape')
            if target in self.inputs:
                self.inputs[target] = deepcopy(descriptor)
        outputs = graph['outputs'] if select is None else {k: graph['outputs'][k] for k in select}
        reached = set(outputs.values())
        for row in reversed(graph['nodes']):
            if row['id'] in reached:
                reached.update(row['inputs'])
        for key, slot in graph['parameters'].items():
            if key not in reached:
                continue
            _require(self.parameter(slot['owned_name']) == key and self.parameters[key] == slot,
                     'Acquisition key changed between owned media programs')
            edges[key] = key
        for row in graph['nodes']:
            if row['id'] not in reached:
                continue
            edges[row['id']] = self.node(row['op'], [edges[k] for k in row['inputs']], row['shape'], **row['attrs'])
        return {k: edges[v] for k, v in outputs.items()}


def parameters(table):
    parameters = {}
    for key, descriptor in table.items():
        shape = descriptor['shape']
        if len(shape) == 1:
            init = dict(kind='constant', value=0 if key.endswith('.bias') else 1)
        else:
            init = dict(kind='normal', mean=0, standard_deviation=math.prod(shape[1:]) ** -0.5)
        parameters['parameter/' + key] = {**descriptor, 'trainable': True, 'initializer': init}
    return parameters


def boundary(profile, name, graph):
    def role(key):
        return native_role(f'asterion:{profile}/' + key, 'native:tensor')
    return dict(id=f'asterion.{profile}.{name}/1', version=1, owner_revision='self',
                inputs={k: role(k) for k in graph['inputs']}, outputs={k: role(k) for k in graph['outputs']},
                effects=[], preconditions=[], postconditions=[], numeric_policy='strict-reference-v1',
                fidelity={}, reference_checks=[], applicability='initial-owned-acquisition')
