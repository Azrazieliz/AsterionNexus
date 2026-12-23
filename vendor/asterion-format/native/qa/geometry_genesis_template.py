"""Reproducible, file-owned E03 program. No corpus, weights or dynamic code input.

This private window selects an open triangle strip and a translation-rest
rig. It is not a general captured-surface reconstruction or D/G witness.
"""
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from asterion.owned.contracts import canonical
from asterion.owned.production_native import (integer as I, arithmetic as A,
    length, uuid_functions, native_invocation, native_result)
from asterion.owned.resolver_native import (const as C, var as V, record as R, array as L,
    get as G, at, branch, compare as Q, concat, require, bind, map_ as M, filter_, merge)


def window():
    def invoke(name, **args):
        return G(native_invocation('@owner', '@' + name, R(**args)), '/result')

    def indices(n):
        return {'op': 'range', 'start': C(0), 'end': n}

    def fold(items, name, initial, body):
        return dict(op='fold', value=items, itemName=name, initial=initial, body=body)

    def cut(x, n, width, stride=None):
        return M(indices(n), 'row', M(indices(C(width)), 'col', at(x,
                 I('add', I('mul', V('row'), C(stride or width)), V('col')))))

    def flat(rows):
        return fold(rows, 'row', C([]), concat(V('acc'), V('row')))

    def padding(n):
        return M(indices(C(n)), 'i', C(0))

    def predict(vertices, joints):
        return G(invoke('geometry', native=V('context'), native_mask=V('mask'),
                        tokens=V('tokens'),
                        vertices=R(shape=C('@vertexShape'), values=vertices),
                        joints=R(shape=C('@jointShape'), values=joints)), '/outputs')

    def output(k, pass_='driven'):
        return G(V(pass_), '/' + k + '/values')

    # Each triangle corner is one learned pointer distribution. Find the
    # maximum joint score for the whole window, with each generated vertex
    # occupying exactly one strip slot. Shifting per row keeps costs nonnegative.
    Vn, Jn = C('@vertexCount'), C('@jointCount')
    slot_scores = M(C('@incidence'), 'edges', M(indices(Vn), 'vertex',
        fold(V('edges'), 'edge', C(0), A('add', V('acc'),
            at(output('vertex_pointer'), I('add', I('mul', V('edge'), Vn), V('vertex')))))))
    costs = M(V('scores'), 'row', bind([
        ('max', fold(V('row'), 'v', at(V('row'), C(0)), A('max', V('acc'), V('v')))),
    ], M(V('row'), 'v', A('sub', V('max'), V('v')))))
    triangles = M(C('@strip'), 'face', M(V('face'), 'slot', at(V('columns'), V('slot'))))
    # Root-first parent constraints rule out cycles. The actual score for
    # each valid predecessor is read from the learned joint-pointer tensor.
    parent = branch(Q('eq', V('joint'), C(0)), C(None), at({
        'op': 'sort', 'order': 'numeric', 'value': indices(V('joint')),
        'key': A('sub', C(0), at(output('joint_parent_pointer'),
                                 I('add', I('mul', V('joint'), Jn), V('item'))))}, C(0)))
    local = M(indices(C(3)), 'axis', A('sub', at(V('origin'), V('axis')), at(V('base'), V('axis'))))
    rig = M(indices(Jn), 'joint', bind([
        ('parent', parent), ('origin', at(V('pivots'), V('joint'))),
        ('base', branch(Q('eq', V('parent'), C(None)), C([0, 0, 0]), at(V('pivots'), V('parent')))),
    ], R(id=at(C('@jointNames'), V('joint')), parent=V('parent'), translation=local)))
    inverse = M(V('pivots'), 'pos', concat(C([[1, 0, 0, 0], [0, 1, 0, 0], [0, 0, 1, 0]]),
                             L(concat(M(V('pos'), 'axis', A('sub', C(0), V('axis'))), C([1])))))
    # Refuse a zero-area face rather than substituting a canned mesh.
    def edge(i):
        return M(indices(C(3)), 'axis', A('sub',
            at(at(V('vertices'), at(V('tri'), C(i))), V('axis')), at(V('origin'), V('axis'))))

    def area(k):
        n = (k + 1) % 3
        return Q('ne', A('mul', at(V('u'), C(k)), at(V('v'), C(n))),
                       A('mul', at(V('u'), C(n)), at(V('v'), C(k))))
    nondegenerate = bind([
        ('origin', at(V('vertices'), at(V('tri'), C(0)))),
        ('u', edge(1)), ('v', edge(2)),
    ], {'op': 'or', 'items': [area(k) for k in range(3)]})
    bounded = lambda i: A('max', C(0), A('min', C(1), at(V('parameters'), C(i))))
    inputs = {'op': 'input', 'path': ''}
    body = bind([
        ('brief', invoke('context', text=G(inputs, '/instruction'))),
        ('literal', invoke('construction-tokens', text=G(inputs, '/construction'))),
        ('tokens', merge(G(V('literal'), '/tokens'), R(dtype=C('int32')))),
        ('context', R(shape=C('@contextShape'), values=concat(G(V('brief'), '/context/values'),
                                                             padding('@contextPad')))),
        ('mask', R(shape=C('@maskShape'), values=concat(G(V('brief'), '/mask/values'), padding('@maskPad')))),
        # Coordinate and joint projections precede and do not read either
        # pointer bank. Rebind the predicted rows for actual pointer scores.
        ('proposal', predict(padding('@vertexSize'), padding('@jointSize'))),
        ('vertices', cut(output('coordinates', 'proposal'), Vn, 3)),
        ('pivots', cut(output('joint', 'proposal'), Jn, 3, 16)),
        ('driven', predict(flat(V('vertices')), flat(V('pivots')))),
        ('scores', slot_scores),
        ('columns', G(dict(op='linear.assign', costs=costs), '/columns')),
        ('faces', triangles),
        ('valid', require(Q('eq', length(filter_(V('faces'), 'tri', nondegenerate)), length(V('faces'))),
                          C(True), 'degenerate-learned-surface')),
        ('parameters', at(cut(output('material'), C(1), 12), C(0))),
        ('material', G(invoke('texture-material', native=V('context'),
                         material=R(shape=C([1, 1, 12]), values=V('parameters'))), '/outputs/context')),
        ('noise', dict(op='random', seed=G(inputs, '/seed'), stream='owned-e03-surface-texture',
                       shape=C('@latentShape'), distribution='normal')),
        ('latent', G(invoke('texture-flow', native=V('material'), state=V('noise'),
                           time=C({'shape': [1], 'values': [0]}), native_mask=R(shape=C('@textureMask'),
                           values=concat(G(V('mask'), '/values'), C([1])))), '/outputs/state')),
        ('decoded', G(invoke('texture-decode', latent=V('latent')), '/outputs/media')),
        ('texture', require(Q('eq', G(V('decoded'), '/shape'), C('@textureShape')),
                          {'op': 'image.rgba8', 'tensor': V('decoded')}, 'actual-owned-UV-texture')),
        ('asset', R(name=C('Learned surface'), vertices=V('vertices'), faces=V('faces'),
                    normals=cut(output('normals'), Vn, 3), uv=cut(output('uv'), Vn, 2),
                    joints=rig, matrixConvention=C('column-major'), inverse_bind_matrices=inverse,
                    joint_indices=M(indices(Vn), 'i', indices(Jn)),
                    weights=M(indices(Vn), 'row', M(indices(Jn), 'col',
                        at(output('skin_weights'), I('add', I('mul', V('row'), Jn), V('col'))))),
                    material=R(id=C('Learned UV material'), texture_rgba=V('texture'),
                        base_color=L(*(bounded(i) for i in range(4))),
                        metallic=bounded(4), roughness=bounded(5), doubleSided=C(True)))),
        ('encoded', invoke('glb', mesh=V('asset'))),
    ], native_result('E03', '@owner', dict(operation='produce/geometry', filename='Asterion-surface.glb'),
         encoded=V('encoded'), format_='glb',
         payload=R(nativeStateRetained=C(True), mesh=V('asset')),
         construction=R(source_revision=G(inputs, '/revision'), seed=G(inputs, '/seed'),
             descriptor=G(inputs, '/construction'), instruction=G(inputs, '/instruction'),
             asset=V('asset'), geometry=V('driven'), latent=V('latent'), decoded=V('decoded'),
             policy=C('one open strip, translation-rest hierarchy, learned UV texture'),
             empiricalAcceptance=C('pending'))))
    condition = {'op': 'and', 'items': [Q('gt', length(G(inputs, '/' + k)), C(0))
                                         for k in ('instruction', 'construction')]}
    return dict(schema='asterion.program/1', numericPolicy='strict-reference-v1',
                functions=uuid_functions(), body=require(condition, body, 'actual-geometry-instruction-and-construction'))


if __name__ == '__main__':
    sys.stdout.buffer.write(canonical(window()) + b'\n')
