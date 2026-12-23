"""Private host regression for paired plans larger than a standalone request.

Use a separately signed temporary E07 *only* to open an edit-authorized
host session with an explicit bounded parser budget. It is not the resolver,
a predecessor, a publication or part of the target's signed payload. The
target keeps its own scope, exact plan, key and native writer constraints.
"""
from hashlib import sha256
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from types import SimpleNamespace

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, NoEncryption, PrivateFormat, PublicFormat

from initial_genesis_smoke import ROOT, confirm, journal
from asterion.owned.contracts import Budget
from asterion.owned.initial_seed import _inspect_initial_seed
from asterion.store import Fault


def stage_in_host(library, plan, jar):
    if not __debug__ or plan.get('construct') is not True or plan.get('edit') is not True:
        raise ValueError('This regression needs assertions and private staging authority')
    with TemporaryDirectory(prefix='private-staging-host-') as name:
        root = Path(name).resolve()
        source = ROOT / 'native/android/src/org/asterion/runtime/InitialAcquisition.java'
        harness = ROOT / 'native/qa/InitialGenesisSmoke.java'
        subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-source', '8', '-target', '8',
                        '-cp', jar, '-d', root, source, harness], check=True)
        job = journal(root)
        subprocess.run(['java', '-Xmx220m', '-XX:ActiveProcessorCount=1', '-Djava.library.path=' + str(library.path.parent),
                        '-cp', os.pathsep.join([str(root), str(jar)]), 'InitialGenesisSmoke', '--synthetic',
                        job / 'spans'], check=True)
        row, host = confirm(job)
        assert host['profile'] == 'E07' and host['namespace'] != plan['namespace']
        key, path, forbidden = root / 'ephemeral', root / 'host.private.asterion', root / 'never.asterion'
        owner = Ed25519PrivateKey.generate()
        public = owner.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw).hex()
        assert public not in plan['trustedKeys'][plan['namespace']]
        trust = dict(trustedKeys={host['namespace']: [public]}, revokedKeys=[], minimumEpochs={})
        maximum = 128 << 20
        limits = dict(work=2_000_000_000, read_bytes=512 << 20, output_bytes=128 << 20,
                      memory_bytes=1 << 30, depth=128, branches=500000)
        with os.fdopen(os.open(key, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), 'wb') as f:
            f.write(owner.private_bytes(Encoding.Raw, PrivateFormat.Raw, NoEncryption()))
        host.update(construct=True, edit=True, maximumCandidateBytes=maximum, stagingPath=str(path),
                    path=str(forbidden), signingKeyFile=str(key), **trust, budget=limits)
        receipt = library.stage_candidate(host)
        assert receipt['state'] == 'private_unpublished_candidate' and not receipt['published']
        item = SimpleNamespace(derivative='E07', authority=host['namespace'])
        closure = _inspect_initial_seed(path, item, receipt, maximum, trust, Budget(1 << 30, 2_000_000_000, maximum),
                                        expected_model=(row['modelRevision'], row['selectorDigest']))
        assert closure['complete'] and closure['initialOwnedExecutable']['qualityAccepted'] is False
        options = dict(**trust, compute=False, budget=limits, revision=receipt['revision'])
        call = dict(plan, method='nativeStageCandidate')
        with library.open(path, **options, edit=False) as read_only:
            try:
                read_only.request(call)
            except Fault as error:
                assert error.code == 'E_PERMISSION', error
            else:
                raise AssertionError('A read-only host staged a candidate')
        assert not Path(plan['stagingPath']).exists() and not Path(plan['path']).exists()
        with library.open(path, **options, edit=True, construct=True, signingKeyFile=str(key)) as writer:
            key.unlink()
            result = writer.request(call)
            assert writer.request(dict(method='capabilities'))['revision'] == receipt['revision']
        assert not forbidden.exists() and sha256(path.read_bytes()).hexdigest() == receipt['candidateSha256']
        print('PASS read-only refusal and private live staging; separate signed host unchanged')
        return result
