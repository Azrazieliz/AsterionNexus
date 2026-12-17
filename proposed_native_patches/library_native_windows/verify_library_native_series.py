#!/usr/bin/env python3
"""Future isolated Windows verification. No build unless --compile is explicit.

Reads exact local Git objects and writes only into a new disposable lab.
Does not release, sign, install, fetch remotes or train on owner data.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

MANIFEST = Path(__file__).with_name("library-native-series-01-09.json")
MANIFEST_SHA256 = "8a5ff6d2876d5bf099aa83e8a35a179b1760f319970162f07326325c5ead33e8"
SUBMODULE = "vendor/asterion-format"
SESSION = "asterion-nexus-library-native-lab/1"
LIMIT = 1 << 20
LICENSED_QAIRT_SHA256 = "e821833cff67b0c55a413c920658cf9132a92e06309b6c26900149fd1a8809da"
AAR_HANDOFF = ("asterion-runtime.aar", "asterion-runtime.aar.sha256",
               "native-build-receipt.json", "nexus-runtime-source.json")
DSP_MANIFEST = "assets/asterion/qairt/v81/manifest.json"
SHA40 = re.compile(r"[0-9a-f]{40}\Z")
SAFE_NATIVE = re.compile(r"native/(?:[A-Za-z0-9_.-]+/)*[A-Za-z0-9_.-]+\Z")

def require(value, message):
    if not value:
        raise ValueError(message)

def sha(data):
    return hashlib.sha256(data).hexdigest()

def checksum(data):
    return {"gitBlob": hashlib.sha1(f"blob {len(data)}\0".encode("ascii") + data).hexdigest(),
            "sha256": sha(data), "byteLength": len(data)}

def same(data, expected, message):
    require(len(data) <= LIMIT and checksum(data) == expected, message)

def text(raw):
    return raw.decode("utf-8", "strict")

def unique(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "Duplicate series manifest property")
        result[key] = value
    return result

def manifest():
    raw = MANIFEST.read_bytes()
    require(len(raw) <= LIMIT and sha(raw) == MANIFEST_SHA256, "Series manifest fingerprint differs")
    plan = json.loads(raw, object_pairs_hook=unique)
    require(plan["schema"] == "nexus.experimental-library-series/1" and len(plan["steps"]) == 9,
            "Unsupported experimental patch series")
    require(set(plan["preimages"]) == set(plan["final"]), "Files source inventory differs")
    for path in plan["final"]:
        require(SAFE_NATIVE.fullmatch(path) and not any(p in (".", "..") for p in path.split("/")),
                "Unexpected Files patch path")
    return plan

def isolated_env():
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull, GIT_TERMINAL_PROMPT="0",
               GIT_PROTOCOL_FROM_USER="0", GIT_ALLOW_PROTOCOL="file")
    return env

def capture(argv, *, env, directory=None, data=None, mode="command"):
    out = subprocess.run(argv, cwd=directory, env=env, input=data, stdout=subprocess.PIPE,
                         stderr=subprocess.PIPE, check=False)
    if out.returncode:
        # Keep terminal output for engineering commands below. Never echo
        # environment variables, credentials or command lines on failure.
        raise RuntimeError(f"{mode} exited with code {out.returncode}")
    return out.stdout

def git(root, env, *args, data=None):
    return capture(["git", "-C", str(root), *args], env=env, data=data,
                   mode=f"Git {args[0]}")

def object_exists(root, env, data):
    return subprocess.run(["git", "-C", str(root), "cat-file", "-e", data],
                          env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                          check=False).returncode == 0

def match_revision(root, env, revision):
    oid, tree = revision["commit"], revision["tree"]
    require(SHA40.fullmatch(oid) and SHA40.fullmatch(tree) and
            git(root, env, "rev-parse", "--verify", oid + "^{commit}").strip().decode("ascii") == oid and
            git(root, env, "rev-parse", "--verify", oid + "^{tree}").strip().decode("ascii") == tree,
            "Stale or unavailable exact local revision/tree")

def blob(root, env, spec):
    return git(root, env, "cat-file", "blob", spec)

def changed(root, env, *selectors):
    return set(text(git(root, env, "diff", "--name-only", "--no-renames", "-z", *selectors)).split("\0")) - {""}

def disposable(root, env, local_source, revision, template):
    root.mkdir(exist_ok=True, parents=True)
    require(not any(root.iterdir()), "Lab clone destination is not empty")
    git(root, env, "init", "--quiet", "--object-format=sha1", "--template=" + str(template))
    git(root, env, "config", "core.autocrlf", "false")
    git(root, env, "config", "core.eol", "lf")
    git(root, env, "config", "core.hooksPath", str(template))
    git(root, env, "config", "fetch.recurseSubmodules", "false")
    git(root, env, "config", "submodule.recurse", "false")
    git(root, env, "-c", "protocol.file.allow=always", "fetch", "--quiet", "--no-tags",
        "--no-recurse-submodules", "--no-write-fetch-head", local_source.as_uri(), revision["commit"])
    match_revision(root, env, revision)
    git(root, env, "checkout", "--quiet", "--detach", revision["commit"])
    require(not git(root, env, "remote").strip(), "Disposable Git lab must not have a remote")

def lab_commit(root, env, parent, message):
    tree = git(root, env, "write-tree").strip().decode("ascii")
    identity = dict(env, GIT_AUTHOR_NAME="Isolated Library Lab", GIT_COMMITTER_NAME="Isolated Library Lab",
                    GIT_AUTHOR_EMAIL="local-library-lab@invalid", GIT_COMMITTER_EMAIL="local-library-lab@invalid",
                    GIT_AUTHOR_DATE="2026-12-17T00:00:00Z", GIT_COMMITTER_DATE="2026-12-17T00:00:00Z")
    commit = git(root, identity, "commit-tree", tree, "-p", parent,
                 data=("[skip ci] " + message + "\n").encode("ascii")).strip().decode("ascii")
    require(SHA40.fullmatch(tree) and SHA40.fullmatch(commit), "Invalid local candidate object")
    git(root, env, "update-ref", "--no-deref", "HEAD", commit, parent)
    return {"commit": commit, "tree": tree}

def clean(root, env):
    require(not git(root, env, "status", "--porcelain=v1", "--untracked-files=all", "--ignore-submodules=none"),
            "Unexpected change in the disposable candidate checkout")
    require(not git(root, env, "remote").strip(), "A remote was added to the disposable checkout")

def apply_exact(plan, files, patch_bytes, env):
    parent = plan["filesBase"]["commit"]
    for path, state in plan["preimages"].items():
        if state is None:
            require(not object_exists(files, env, f"{parent}:{path}"), "New Files source already exists: " + path)
        else:
            same(blob(files, env, f"{parent}:{path}"), state, "Files source preimage differs: " + path)
    for path, state in plan["unchangedFiles"].items():
        same(blob(files, env, f"{parent}:{path}"), state, "Files prerequisite fingerprint differs: " + path)
    admitted = set()
    for row, raw in zip(plan["steps"], patch_bytes):
        require(set(row["paths"]) <= set(plan["final"]), "Patch escaped the exact Files source inventory")
        physical = [m.group(1).decode("ascii") for m in re.finditer(rb"^diff --git a/(native/[A-Za-z0-9_.\-/]+) b/\1$", raw, re.M)]
        require(len(physical) == len(row["paths"]) and set(physical) == set(row["paths"]),
                "Patch headers differ from the expected files")
        git(files, env, "apply", "--whitespace=error-all", "--index", "--check", "-", data=raw)
        git(files, env, "apply", "--whitespace=error-all", "--index", "-", data=raw)
        admitted.update(row["paths"])
        require(changed(files, env, "--cached") == admitted and not changed(files, env),
                "Patch touched unapproved files or has unstaged content")
        for path, state in row["paths"].items():
            same(blob(files, env, ":" + path), state, "Wrong exact postimage: " + path)
    require(admitted == set(plan["final"]), "Incomplete series")
    for path, state in plan["final"].items():
        same(blob(files, env, ":" + path), state, "Final Files source differs: " + path)
    for path, state in plan["unchangedFiles"].items():
        same(blob(files, env, ":" + path), state, "Patch altered a pinned prerequisite: " + path)
    return lab_commit(files, env, parent, "isolated whole-Library Files series 01-09")

def verifier_overlay(plan, candidate, upstream):
    def replace_one(data, old, new):
        require(data.count(old) == 1, "The pinned upstream verifier requires a reviewed overlay")
        return data.replace(old, new, 1)
    original = plan["filesBase"]
    code = text(upstream)
    code = replace_one(code, f'FILES_COMMIT = "{original["commit"]}"',
                       f'FILES_COMMIT = "{candidate["commit"]}"')
    code = replace_one(code, f'FILES_TREE = "{original["tree"]}"',
                       f'FILES_TREE = "{candidate["tree"]}"')
    anchor = "# Reviewed isolated Files source, not a floating branch, build or product acceptance result."
    code = replace_one(code, anchor, "ISOLATED_LIBRARY_PAIR = (\"" + candidate["commit"] + "\", \"" +
                       candidate["tree"] + "\")\n" + anchor)
    code = replace_one(code, '    return CREATOR_PAIR is not None and (FILES_COMMIT, FILES_TREE) == CREATOR_PAIR',
                       '    return (FILES_COMMIT, FILES_TREE) in (CREATOR_PAIR, ISOLATED_LIBRARY_PAIR)')
    api = '''# Isolated full-Library extension. Keep exact old symbols and add only these.
if (FILES_COMMIT, FILES_TREE) == ISOLATED_LIBRARY_PAIR:
    _library_dir = b"Ljava/security/PublicKey;" * 2 + b"Ljava/io/File;J"
    INITIAL_PUBLIC.update({
        b"wholeLibraryVisualComponentSchema": b"()Ljava/lang/String;",
        b"linkedWholeLibraryVisualComponentSchema": b"()Ljava/lang/String;",
        b"advanceLibraryVisualComponentStored": b"(" + b"[B" * 11 + _library_dir + b")[B",
        b"verifyLibraryVisualComponentStored": b"(" + b"[B" * 7 + _library_dir + b")V",
        b"inspectLibraryVisualComponentStorage": b"(" + b"[B" * 5 + b"Ljava/lang/String;" + _library_dir + b")[B",
    })
    INITIAL_NATIVE.update({
        b"wholeLibraryVisualComponentSchema0": b"()Ljava/lang/String;",
        b"libraryVisual0": b"(" + b"[B" * 10 + b"JZ)[B",
        b"libraryStorageInspection0": b"(" + b"[B" * 9 + b"J)[B",
    })

'''
    code = replace_one(code, 'INITIAL_JNI = b"Java_"', api + 'INITIAL_JNI = b"Java_"')
    guard = '''if __name__ == "__main__":
    if os.environ.get("ASTERION_ISOLATED_LIBRARY_LAB_ID") != FILES_COMMIT:
        raise SystemExit("Experimental Library ABI verifier is confined to the exact disposable candidate")
'''
    code = replace_one(code, 'if __name__ == "__main__":\n', guard)
    return code.encode("utf-8")

def merge_local_host(plan, candidate, nexus, env):
    base = plan["nexusCombined"]["commit"]
    for name, state in plan["unchangedHost"].items():
        same(blob(nexus, env, base + ":" + name), state, "Unexpected host build-phase source: " + name)
    verifier = "scripts/admit_asterion_runtime.py"
    layered = verifier_overlay(plan, candidate, blob(nexus, env, base + ":" + verifier))
    (nexus / verifier).write_bytes(layered)
    git(nexus, env, "add", "--", verifier)
    git(nexus, env, "update-index", "--cacheinfo", f"160000,{candidate['commit']},{SUBMODULE}")
    require(changed(nexus, env, "--cached") == {verifier, SUBMODULE}, "Unexpected Nexus lab changes")
    result = lab_commit(nexus, env, base, "isolated whole-Library ABI verification only")
    clean(nexus, env)
    return result, sha(layered)

def future_compile_prerequisites(args, env):
    require(os.name == "nt" and args.git_bash and Path(args.git_bash).is_absolute() and Path(args.git_bash).is_file(),
            "Compilation needs --git-bash pointing to the installed Git for Windows bash.exe")
    require(env.get("ASTERION_QAIRT_LOCAL_LICENSE_ACK") == "1",
            "The existing licensed local QAIRT packaging acknowledgement is required")
    archive = Path(env.get("QNN_SDK_ARCHIVE", "")).expanduser()
    require(archive.is_absolute() and archive.is_file(), "The exact licensed local QAIRT ZIP must already be configured")
    require(not any(env.get(k) for k in ("QNN_SDK_ROOT", "QNN_ANDROID_LIB_DIR", "QNN_DSP_LIB_DIR",
                "ASTERION_NDK_RETRY_STAGE", "ASTERION_PREPARED_RUNTIME_DIR")),
            "An alternate runtime/SDK/staging override is set; the lab uses only checked local archive extraction")
    require(env.get("ASTERION_PHONE_QUALIFICATION_FIXTURES", "0") == "0" and
            env.get("ASTERION_COOPERATIVE_SHADERS", "1") == "1" and
            env.get("ASTERION_ANDROID_HOST", "ndk") == "ndk",
            "This lab requires the normal complete NDK profile, without experimental packaging flags")
    require(env.get("ASTERION_EXPECTED_SOURCE_REVISION", "") == "",
            "Clear the existing release source override before starting a separate candidate lab")
    sdk = env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT")
    require(sdk and (Path(sdk) / "platforms/android-36/android.jar").is_file(),
            "The installed Android API 36 platform is required")
    # Keep cancellation and reserve decisions in the owner-host build. The
    # existing extraction verifies QAIRT archive identity; no copy or upload.
    env.update(ASTERION_ANDROID_HOST="ndk", CARGO_NET_OFFLINE="true",
               ASTERION_PYTHON=Path(sys.executable).as_posix(),
               QNN_SDK_ARCHIVE=archive.resolve().as_posix())

def check_archive_receipt(approved):
    # The original NDK verifier also supports an independently installed SDK.
    # This isolated path permits only the owner's digest-checked archive; its
    # already authenticated in-package manifest must report that provenance.
    with zipfile.ZipFile(approved / AAR_HANDOFF[0]) as package:
        info = package.getinfo(DSP_MANIFEST)
        require(0 < info.file_size <= 64 << 10, "Invalid isolated QAIRT receipt extent")
        body = json.loads(package.read(info), object_pairs_hook=unique)
        require(isinstance(body, dict) and body.get("archiveSha256") == LICENSED_QAIRT_SHA256,
                "The isolated NDK AAR does not attest the exact local licensed QAIRT archive")

def complete_android_handoff(args, nexus, files, workspace, env, verifier):
    final = workspace / "aar"
    require(not final.exists() and not final.is_symlink(),
            "Refusing to overwrite an existing verified or partial AAR handoff")
    # Keep extraction, compiler scratch and all unverified candidates on the
    # isolated lab's volume. Only create the stable aar/ after verification.
    # On a normal failure clean up this invocation's private scratch while
    # leaving its diagnostics and existing authenticated lab receipt intact.
    with tempfile.TemporaryDirectory(prefix="unverified-android-aar-", dir=workspace,
                                   ignore_cleanup_errors=True) as scratch:
        attempt = Path(scratch).resolve()
        temp = attempt / "temp"
        payload = attempt / "build"
        checked = attempt / "checked"
        for private in (temp, payload, checked):
            private.mkdir()
        isolated = dict(env, TMPDIR=temp.as_posix(), TEMP=str(temp), TMP=str(temp))
        log = workspace / (attempt.name + ".log")
        print("ISOLATED_ANDROID_BUILD_LOG file=" + str(log), flush=True)
        relative = "../" + attempt.name + "/build"
        with log.open("xb") as diagnostics:
            build = subprocess.run([args.git_bash, "scripts/build_asterion_runtime.sh", relative],
                                   cwd=nexus, env=isolated, stdout=diagnostics,
                                   stderr=subprocess.STDOUT, check=False)
            require(build.returncode == 0, "Original AAR build/record failed; see " + str(log))
            for name in AAR_HANDOFF:
                component = payload / name
                require(component.is_file() and component.resolve(strict=True) == component,
                        "An exact AAR handoff component is missing or redirected: " + name)
                os.replace(component, checked / name)
            # sha256sum recorded the old attempt's absolute file name. Keep
            # the observed digest, but make the sidecar checkable after the
            # directory move; the verifier below recomputes the AAR digest.
            sidecar = checked / AAR_HANDOFF[1]
            raw_checksum = sidecar.read_bytes()
            fields = raw_checksum.split()
            require(len(raw_checksum) <= 8192 and fields and re.fullmatch(rb"[0-9a-f]{64}", fields[0]),
                    "Invalid isolated AAR checksum sidecar")
            sidecar.write_bytes(fields[0] + b"  " + AAR_HANDOFF[0].encode("ascii") + b"\n")
            verified = subprocess.run([sys.executable, str(verifier), "verify", str(nexus), str(checked), "ndk"],
                                      cwd=workspace, env=isolated, stdout=diagnostics,
                                      stderr=subprocess.STDOUT, check=False)
            require(verified.returncode == 0, "Exact Java/JNI/AAR verification failed; see " + str(log))
            check_archive_receipt(checked)
            clean(files, isolated)
            clean(nexus, isolated)
        require(not final.exists() and not final.is_symlink(), "The stable AAR handoff appeared during verification")
        os.rename(checked, final)
    return final / "nexus-runtime-source.json"

def future_compile(args, plan, candidate, nexus, files, workspace, env):
    env = dict(env, ASTERION_ISOLATED_LIBRARY_LAB_ID=candidate["commit"],
               ASTERION_EXPECTED_SOURCE_REVISION=candidate["commit"],
               CARGO_TARGET_DIR=str(workspace / "test-target"))
    verifier = nexus / "scripts/admit_asterion_runtime.py"
    checks = [
        [sys.executable, str(verifier), "check-source", str(nexus)],
        *[["cargo", "test", "--locked", "--offline", "--lib", "--manifest-path",
           str(files / "native/Cargo.toml"), selector, "--", "--exact", "--nocapture"]
          for selector in plan["selectors"]],
    ]
    for cmd in checks:
        if cmd[0] == "cargo":
            selector = cmd[-4]
            out = subprocess.run(cmd, cwd=workspace, env=env, stdout=subprocess.PIPE,
                                 stderr=subprocess.STDOUT, check=False)
            with (workspace / "native-test.log").open("ab") as log:
                log.write(out.stdout)
            proof = b"test " + selector.encode("ascii") + b" ... ok"
            require(out.returncode == 0 and b"running 1 test" in out.stdout and proof in out.stdout,
                    "Exact native test did not pass: " + selector)
        else:
            subprocess.run(cmd, cwd=workspace, env=env, check=True)
    clean(files, env)
    clean(nexus, env)
    return complete_android_handoff(args, nexus, files, workspace, env, verifier)

def main():
    require(sys.version_info >= (3, 11), "Python 3.11 or newer is required by the pinned license verifier")
    menu = argparse.ArgumentParser(description=__doc__)
    menu.add_argument("--nexus", type=Path, required=True, help="Local Nexus repo containing the exact combined commit")
    menu.add_argument("--files", type=Path, required=True, help="Local Files repo containing the exact original commit")
    menu.add_argument("--scratch", type=Path, required=True, help="Separate local directory for a new disposable lab")
    menu.add_argument("--compile", action="store_true", help="Run the later authorized isolated tests and AAR verification")
    menu.add_argument("--git-bash", help="Absolute path to the installed Git for Windows bash.exe")
    args = menu.parse_args()
    plan, env = manifest(), isolated_env()
    nexus_src, files_src, scratch = (p.resolve(strict=True) for p in (args.nexus,args.files,args.scratch))
    require(all(p.is_dir() for p in (nexus_src,files_src,scratch)), "Local repository and scratch directories are required")
    require(all(scratch != p and not scratch.is_relative_to(p) for p in (nexus_src,files_src)),
            "The disposable scratch directory must be outside both working copies")
    for path, pin in ((nexus_src, plan["nexusCombined"]), (files_src, plan["filesBase"])):
        require(Path(text(git(path, env, "rev-parse", "--show-toplevel")).strip()).resolve() == path,
                "Use the actual local working-copy roots")
        match_revision(path, env, pin)
    parent = plan["nexusCombined"]["commit"]
    anchor = plan["nexusExperimentParent"]
    match_revision(nexus_src, env, anchor)
    require(git(nexus_src, env, "rev-list", "--parents", "--max-count=1", parent).strip().decode("ascii") ==
            parent + " " + anchor["commit"], "The linked readiness patch is not based on the exact combined 08 checkpoint")
    expected = f"160000 commit {plan['filesBase']['commit']}\t{SUBMODULE}"
    require(text(git(nexus_src, env, "ls-tree", parent, "--", SUBMODULE)).strip() == expected,
            "The exact Nexus branch no longer pairs with the pinned Files revision")
    patches = []
    for index, row in enumerate(plan["steps"],1):
        require(re.fullmatch(f"{index:02d}-[a-z0-9-]+[.]patch", row["file"]), "Unexpected ordered patch member")
        raw = blob(nexus_src, env, parent + ":" + plan["patchDirectory"] + "/" + row["file"])
        same(raw, {k: row[k] for k in ("gitBlob", "sha256", "byteLength")}, "Pinned patch differs: " + row["file"])
        patches.append(raw)
    if args.compile:
        future_compile_prerequisites(args, env)
    lab = Path(tempfile.mkdtemp(prefix="nexus-experimental-library-", dir=scratch))
    blank = lab / "empty-git-settings"
    blank.mkdir()
    nexus = lab / "nexus"
    disposable(nexus, env, nexus_src, plan["nexusCombined"], blank)
    files = nexus / SUBMODULE
    disposable(files, env, files_src, plan["filesBase"], blank)
    candidate = apply_exact(plan, files, patches, env)
    clean(files, env)
    host, overlay = merge_local_host(plan, candidate, nexus, env)
    record = {"schema": SESSION, "seriesManifestSha256": MANIFEST_SHA256,
              "baseNexus": plan["nexusCombined"], "baseFiles": plan["filesBase"],
              "labNexus": host, "labFiles": candidate, "guardedVerifierSha256": overlay,
              "runtimeEvidence": None, "published": False, "installed": False}
    proof = lab / "isolated-candidate.json"
    proof.write_text(json.dumps(record, sort_keys=True, indent=2) + "\n", encoding="utf-8")
    print("SOURCE_CHECKED_ONLY file=" + str(proof), flush=True)
    if args.compile:
        receipt = future_compile(args, plan, candidate, nexus, files, lab, env)
        raw = receipt.read_bytes()
        record["runtimeEvidence"] = {"kind": "host-native-fixtures and Android AAR/ABI only",
                                     "handoffMetadataSha256": sha(raw)}
        proof.write_text(json.dumps(record, sort_keys=True, indent=2) + "\n", encoding="utf-8")
        print("ISOLATED_LIBRARY_RUNTIME_ABI_VERIFIED file=" + str(proof), flush=True)

if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, RuntimeError, KeyError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        raise SystemExit("Experimental Library series stopped: " + str(error))
