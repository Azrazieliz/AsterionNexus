#!/usr/bin/env python3
"""Verify four exact locked/offline Rust tests in an already prepared Windows lab.

Host-native-only. Does not launch the AAR builder, read QAIRT, sign, install,
or edit the prepared lab's source/AAR admission receipt.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

MANIFEST = Path(__file__).with_name("library-native-series-01-09.json")
MANIFEST_SHA256 = "8a5ff6d2876d5bf099aa83e8a35a179b1760f319970162f07326325c5ead33e8"
SUBMODULE = "vendor/asterion-format"
HEX40 = re.compile(r"[0-9a-f]{40}\Z")
TARGET = re.compile(r"host: ((?:x86_64|aarch64|i686)-pc-windows-(?:msvc|gnu|gnullvm))\r?$", re.MULTILINE)
MIN_FREE = 4 << 30

def require(condition, reason):
    if not condition:
        raise ValueError(reason)

def sha(data):
    return hashlib.sha256(data).hexdigest()

def checksum(data):
    return {"gitBlob": hashlib.sha1(f"blob {len(data)}\0".encode("ascii") + data).hexdigest(),
            "sha256": sha(data), "byteLength": len(data)}

def unique(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "Duplicate verification metadata key")
        result[key] = value
    return result

def decode(raw):
    require(len(raw) <= 1 << 20, "Oversized verification metadata")
    return json.loads(raw, object_pairs_hook=unique)

def env_only():
    omitted = ("GIT_", "ANDROID_", "QNN_", "ASTERION_", "CARGO_TARGET_", "CARGO_BUILD_", "RUSTC_")
    env = {k: v for k, v in os.environ.items()
           if not k.upper().startswith(omitted) and
           k.upper() not in ("JAVA_HOME", "NDK_HOME", "NEXUS_ANDROID_NDK_HOME", "CARGO_BUILD_TARGET",
                             "RUSTC", "RUSTFLAGS", "CARGO_ENCODED_RUSTFLAGS", "RUSTDOCFLAGS")}
    env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull, GIT_TERMINAL_PROMPT="0",
               GIT_PROTOCOL_FROM_USER="0", GIT_ALLOW_PROTOCOL="file", CARGO_NET_OFFLINE="true",
               CARGO_INCREMENTAL="0", CARGO_PROFILE_TEST_DEBUG="0", RUSTUP_NO_UPDATE_CHECK="1",
               RUSTC_WRAPPER="", RUSTC_WORKSPACE_WRAPPER="")
    return env

def git(root, env, *args):
    result = subprocess.run(["git", "-C", str(root), *args], env=env, stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, check=False)
    require(result.returncode == 0, "Prepared lab Git check failed: " + args[0])
    return result.stdout

def is_exact_dir(path):
    return path.is_dir() and path.resolve(strict=True) == path

def exact_head(root, env, recorded, base):
    require(set(recorded) == {"commit", "tree"} and
            all(HEX40.fullmatch(x) for x in recorded.values()), "Invalid prepared lab Git identity")
    head = git(root, env, "rev-list", "--parents", "--max-count=1", "HEAD").strip().decode("ascii")
    require(head == recorded["commit"] + " " + base["commit"], "Prepared lab revision or exact parent differs")
    for spec, expected in (("HEAD^{tree}", recorded["tree"]), (base["commit"] + "^{tree}", base["tree"])):
        require(git(root, env, "rev-parse", "--verify", spec).strip().decode("ascii") == expected,
                "Prepared lab Git tree differs")
    require(not git(root, env, "remote").strip() and
            not git(root, env, "status", "--porcelain=v1", "--untracked-files=all", "--ignore-submodules=none"),
            "The prepared lab must remain clean and have no remotes")

def verify_lab(lab, plan, exact_receipt, env):
    receipt = lab / "isolated-candidate.json"
    require(receipt.is_file() and receipt.resolve(strict=True) == receipt and receipt.read_bytes() == exact_receipt,
            "The original prepared lab receipt changed")
    claim = decode(exact_receipt)
    nexus = lab / "nexus"
    files = nexus / SUBMODULE
    require(is_exact_dir(nexus) and is_exact_dir(files) and
            claim["schema"] == "asterion-nexus-library-native-lab/1" and
            claim["seriesManifestSha256"] == MANIFEST_SHA256 and
            claim["baseNexus"] == plan["nexusCombined"] and claim["baseFiles"] == plan["filesBase"] and
            claim["installed"] is False and claim["published"] is False,
            "This is not the exact isolated 01–09 source lab")
    require(all(Path(git(x, env, "rev-parse", "--show-toplevel").decode("utf-8").strip()).resolve() == x
                for x in (nexus, files)), "A source directory is outside the prepared lab")
    exact_head(nexus, env, claim["labNexus"], plan["nexusCombined"])
    exact_head(files, env, claim["labFiles"], plan["filesBase"])
    linked = f"160000 commit {claim['labFiles']['commit']}\t{SUBMODULE}"
    require(git(nexus, env, "ls-tree", "HEAD", "--", SUBMODULE).strip().decode("ascii") == linked,
            "Prepared Nexus/Files gitlink changed")
    changed = git(files, env, "diff", "--name-only", "--no-renames", "-z", plan["filesBase"]["commit"], "HEAD")
    paths = set(changed.decode("utf-8").split("\0")) - {""}
    require(paths == set(plan["final"]), "Prepared Files source differs from the nine-patch inventory")
    for path, state in {**plan["final"], **plan["unchangedFiles"]}.items():
        local = files / path
        require(local.is_file() and local.resolve(strict=True) == local, "Prepared source is not an ordinary lab file")
        data = git(files, env, "cat-file", "blob", "HEAD:" + path)
        require(checksum(data) == state and local.read_bytes() == data, "Prepared source bytes differ: " + path)
    return claim, files

def selected_exe(value, name):
    found = value or shutil.which(name)
    require(found, "Install or select the existing Windows " + name)
    exe = Path(found).resolve(strict=True)
    require(exe.is_file() and exe.name.lower() == name + ".exe", "Use the installed Windows " + name + ".exe")
    return exe

def host_triple(rustc, out, env):
    actual = subprocess.run([str(rustc), "--version", "--verbose"], cwd=out, env=env,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
    require(actual.returncode == 0, "Could not read the installed Rust host toolchain")
    version = actual.stdout.decode("utf-8", "strict")
    matches = TARGET.findall(version)
    require(len(matches) == 1, "The selected Rust compiler is not a native Windows host compiler")
    return matches[0], version

def rust_test_binary(cargo, rustc, host, files, out, env):
    # Compile a host unit-test binary once. Execute it directly below, so a
    # Cargo runner cannot replace local tests with an emulator/device path.
    target = out / "target"
    target.mkdir()
    manifest = files / "native/Cargo.toml"
    log = out / "cargo-host-test-build.jsonl"
    cmd = [str(cargo), "test", "--locked", "--offline", "--lib", "--no-run",
           "--target", host, "--manifest-path", str(manifest), "--target-dir", str(target),
           "--message-format", "json", "--jobs", "2"]
    with log.open("xb") as stdout, (out / "cargo-host-test-build.stderr").open("xb") as stderr:
        code = subprocess.run(cmd, cwd=out, env=dict(env, RUSTC=str(rustc)),
                              stdout=stdout, stderr=stderr, check=False).returncode
    require(code == 0, "Locked offline host test binary did not build; see " + str(log))
    binaries = set()
    with log.open("rb") as stream:
        for line in stream:
            event = json.loads(line)
            if (event.get("reason") == "compiler-artifact" and event.get("profile", {}).get("test") is True
                    and event.get("target", {}).get("name") == "asterion_store" and event.get("executable")):
                source = Path(event["target"]["src_path"]).resolve(strict=True)
                require(source == files / "native/src/lib.rs", "Unexpected native unit-test source identity")
                exe = Path(event["executable"]).resolve(strict=True)
                require(exe.is_relative_to(target / host) and exe.is_file() and exe.suffix.lower() == ".exe",
                        "Unexpected compiled host unit-test executable")
                binaries.add(exe)
    require(len(binaries) == 1, "No unique native Files host unit-test executable")
    return binaries.pop()

def file_sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def test_one(binary, selector, index, out, env):
    require(re.fullmatch(r"[a-z0-9_]+(?:::[a-z0-9_]+)+", selector), "Unexpected native test selector")
    logfile = out / (f"host-{index:02}.log")
    with logfile.open("xb") as log:
        code = subprocess.run([str(binary), selector, "--exact", "--test-threads=1"],
                              cwd=out, env=env, stdout=log, stderr=subprocess.STDOUT, check=False).returncode
    raw = logfile.read_bytes()
    lines = raw.decode("utf-8", "replace").splitlines()
    tally = [line for line in lines if line.startswith("test result:")]
    matches = [line for line in lines if line == f"test {selector} ... ok"]
    require(code == 0 and lines.count("running 1 test") == 1 and len(matches) == 1 and len(tally) == 1
            and re.match(r"^test result: ok[.] 1 passed; 0 failed; 0 ignored; 0 measured;", tally[0]),
            "Exact host test did not pass exactly once: " + selector + "; see " + str(logfile))
    print("HOST_NATIVE_TEST_PASSED " + selector, flush=True)
    return {"selector": selector, "testsRun": 1, "passed": 1, "logSha256": sha(raw)}

def main():
    menu = argparse.ArgumentParser(description=__doc__)
    menu.add_argument("--host-tests-only", action="store_true", required=True, help="Explicit host-native tests, no Android build")
    menu.add_argument("--prepared-lab", type=Path, required=True, help="Existing exact source-checked lab directory")
    menu.add_argument("--cargo", help="Path to installed Windows cargo.exe")
    menu.add_argument("--rustc", help="Path to installed Windows rustc.exe")
    args = menu.parse_args()
    require(os.name == "nt" and sys.version_info >= (3, 11), "Use Python 3.11+ on the isolated Windows host")
    raw = MANIFEST.read_bytes()
    require(sha(raw) == MANIFEST_SHA256, "The exact 01–09 host verification manifest differs")
    plan = decode(raw)
    require(plan["schema"] == "nexus.experimental-library-series/1" and len(set(plan["selectors"])) == 4
            and len(plan["selectors"]) == 4, "Expected four exact native test selectors")
    lab = args.prepared_lab.resolve(strict=True)
    claim_file = lab / "isolated-candidate.json"
    require(is_exact_dir(lab) and claim_file.is_file() and claim_file.resolve(strict=True) == claim_file,
            "The selected directory does not contain a normal isolated source receipt")
    claim_bytes = claim_file.read_bytes()
    env = env_only()
    claim, files = verify_lab(lab, plan, claim_bytes, env)
    require(shutil.disk_usage(lab).free >= MIN_FREE, "Keep at least 4 GiB available for the isolated host test build")
    cargo, rustc = selected_exe(args.cargo, "cargo"), selected_exe(args.rustc, "rustc")
    out = Path(tempfile.mkdtemp(prefix="host-native-only-", dir=lab)).resolve()
    private_temp = out / "temp"
    private_temp.mkdir()
    env.update(TEMP=str(private_temp), TMP=str(private_temp), TMPDIR=str(private_temp))
    print("HOST_NATIVE_ONLY_WORKSPACE " + str(out), flush=True)
    triple, version = host_triple(rustc, out, env)
    binary = rust_test_binary(cargo, rustc, triple, files, out, env)
    binary_sha = file_sha(binary)
    tests = [test_one(binary, selector, i, out, env) for i, selector in enumerate(plan["selectors"], 1)]
    verify_lab(lab, plan, claim_bytes, env)
    require(file_sha(binary) == binary_sha, "The exact host test executable changed during verification")
    proof = {"schema": "nexus.experimental-library-host-test/1", "scope": "host-native-only",
             "seriesManifestSha256": MANIFEST_SHA256, "preparedSourceReceiptSha256": sha(claim_bytes),
             "labFiles": claim["labFiles"], "labNexus": claim["labNexus"],
             "rustHostTarget": triple, "rustVersionSha256": sha(version.encode("utf-8")),
             "testBinarySha256": binary_sha,
             "testsRun": 4, "testsPassed": 4, "tests": tests, "androidAarVerified": False,
             "qairtUsed": False, "deviceTested": False, "installed": False}
    receipt = out / "host-native-tests.json"
    with receipt.open("x", encoding="utf-8", newline="\n") as result:
        result.write(json.dumps(proof, indent=2, sort_keys=True) + "\n")
    print("ISOLATED_LIBRARY_HOST_NATIVE_TESTS_PASSED count=4 androidAarVerified=false receipt=" + str(receipt),
          flush=True)

if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError) as error:
        raise SystemExit("Host-native-only verification stopped: " + str(error))
