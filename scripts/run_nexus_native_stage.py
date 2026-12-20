#!/usr/bin/env python3
"""Serialized local desktop-NDK production builds; no online cache, SDK or signer access."""
import contextlib
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile
import time
import tomllib
import uuid
import zipfile

import admit_asterion_runtime as admission


class Uncacheable(ValueError):
    """Cold builds remain available when an input cannot be safely fingerprinted."""


def digest_mapping(data):
    raw = json.dumps(data, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode()
    return hashlib.sha256(raw).hexdigest()


def content_id(path):
    path = Path(path)
    if path.is_file():
        return admission.sha(path)
    if not path.is_dir():
        raise Uncacheable("declared input missing")
    result = hashlib.sha256()
    for current, dirs, names in os.walk(path, followlinks=False, onerror=lambda e: (_ for _ in ()).throw(e)):
        dirs.sort()
        for d in dirs:
            if (Path(current) / d).is_symlink():
                raise Uncacheable("unresolved directory link in input")
        for name in sorted(names):
            p = Path(current) / name
            if not p.is_file():
                raise Uncacheable("non-file toolchain input")
            result.update(p.relative_to(path).as_posix().encode() + b"\x00")
            result.update(bytes.fromhex(admission.sha(p)))
    return result.hexdigest()


def fingerprint(repo, profile, platform_sha):
    env = os.environ
    files = repo / "vendor/asterion-format"
    # Common controlled release profile only. Arbitrary wrappers, flags with
    # paths, replacement sources and custom Cargo configuration can introduce
    # undeclared native inputs; compile instead of trusting an incomplete key.
    allowed_cargo = {"CARGO_HOME", "CARGO_TARGET_DIR", "CARGO_NET_OFFLINE", "CARGO_BUILD_JOBS",
                     "CARGO_HTTP_MULTIPLEXING", "CARGO_TERM_COLOR"}
    allowed_rust = {"RUSTUP_HOME", "RUSTUP_TOOLCHAIN", "RUSTFLAGS", "RUST_BACKTRACE"}
    if any(v and (k.startswith(("CC_", "CXX_", "AR_", "CFLAGS_", "CXXFLAGS_", "LDFLAGS_", "BINDGEN_", "PKG_CONFIG_")) or
                  (k.startswith("CARGO_") and k not in allowed_cargo) or
                  (k.startswith("RUST") and k not in allowed_rust))
           for k, v in env.items()):
        raise Uncacheable("nonstandard Rust/Cargo environment")
    if any(env.get(k) for k in ("RUSTFLAGS", "CC", "CXX", "AR", "CFLAGS", "CXXFLAGS", "CPPFLAGS",
                                "LDFLAGS", "BASH_ENV", "ENV", "LD_PRELOAD", "LD_LIBRARY_PATH",
                                "DYLD_LIBRARY_PATH", "CLASSPATH", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS",
                                "JDK_JAVAC_OPTIONS", "CMAKE_TOOLCHAIN_FILE")):
        raise Uncacheable("custom compiler, wrapper or flags")
    if env.get("JAVA_TOOL_OPTIONS", "") and not (
        env["JAVA_TOOL_OPTIONS"].startswith("-Djava.io.tmpdir=")
        and len(env["JAVA_TOOL_OPTIONS"].split()) == 1
    ):
        raise Uncacheable("custom Java tool options")
    if env.get("ASTERION_PHONE_QUALIFICATION_FIXTURES", "0") != "0":
        raise ValueError("fixture-enabled builds cannot be cached or released")
    cargo_home = Path(env.get("CARGO_HOME") or Path.home() / ".cargo").resolve()
    for folder in [cargo_home, *(p / ".cargo" for p in (files / "native", files, repo, *repo.parents))]:
        if any((folder / f).exists() for f in ("config.toml", "config")):
            raise Uncacheable("custom Cargo configuration")
    values = {"version": 1, "files": [admission.FILES_COMMIT, admission.FILES_TREE],
              "lock": admission.LOCK_SHA, "manifest": admission.MANIFEST_SHA,
              "profile": profile, "abis": ["arm64-v8a"] if profile == "ndk-arm64" else ["arm64-v8a", "x86_64"],
              "platform": platform_sha, "host": [platform.system(), platform.release(), platform.version(), platform.machine()]}
    for p in ("scripts/build_asterion_runtime.sh", "scripts/admit_asterion_runtime.py",
              "scripts/run_nexus_native_stage.py"):
        values[p] = content_id(repo / p)
    # Hash options, not credentials. The app commit, app resources, staging
    # directory and Gradle/signing state are intentionally absent.
    for k in ("CARGO_NET_OFFLINE", "CARGO_BUILD_JOBS", "ASTERION_ANDROID_API", "ASTERION_COOPERATIVE_SHADERS", "ANDROID_NDK_HOST",
              "ASTERION_NDK_RETRY_STAGE", "RUSTFLAGS", "RUSTUP_TOOLCHAIN", "JAVA_TOOL_OPTIONS",
              "QNN_ANDROID_LIB_DIR", "QNN_DSP_LIB_DIR", "PATH", "PATHEXT"):
        values[k] = env.get(k, "")
    if env.get("QNN_ANDROID_LIB_DIR") or env.get("QNN_DSP_LIB_DIR"):
        raise Uncacheable("custom SDK library mapping")
    sdk = env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT")
    if not sdk:
        raise Uncacheable("explicit installed SDK required for cache identity")
    ndk = Path(env.get("NEXUS_ANDROID_NDK_HOME") or env.get("ANDROID_NDK_HOME") or
               Path(sdk) / "ndk/26.3.11579264").resolve()
    sdk_java = env.get("JAVA_HOME")
    if not sdk_java:
        raise Uncacheable("explicit JDK required for cache identity")
    java = Path(sdk_java).resolve()
    if not (java / "release").is_file() or not (ndk / "source.properties").is_file():
        raise Uncacheable("unidentified JDK/NDK installation")
    for t in ("javac", "jar", "java"):
        executable = shutil.which(t)
        if not executable or Path(executable).resolve().parent != (java / "bin").resolve():
            raise Uncacheable("PATH and selected JDK disagree")
    for t in ("bash", "git", "rustc", "cargo"):
        exe = shutil.which(t)
        if not exe:
            raise Uncacheable("required local tool not found")
        values[t] = content_id(exe)
    values["python"] = [sys.version, content_id(sys.executable)]
    # rustup frequently puts identically named proxies on PATH. Hash the
    # selected compiler, real Cargo binary and Rust sysroot, without ever
    # invoking Cargo on a cache hit.
    rust = Path(subprocess.check_output(["rustc", "--print", "sysroot"], cwd=repo,
                                        text=True).strip()).resolve()
    exe_suffix = ".exe" if os.name == "nt" else ""
    if not (rust / "bin" / ("cargo" + exe_suffix)).is_file():
        raise Uncacheable("selected real Cargo is not in the compiler sysroot")
    cargo = Path(shutil.which("cargo")).resolve()
    selected_cargo = rust / "bin" / ("cargo" + exe_suffix)
    if content_id(cargo) != content_id(selected_cargo):
        proxy = shutil.which("rustup")
        if not proxy or content_id(cargo) != content_id(proxy):
            raise Uncacheable("opaque Cargo launcher")
        resolved = subprocess.check_output(["rustup", "which", "cargo"], cwd=repo, text=True).strip()
        if Path(resolved).resolve() != selected_cargo.resolve():
            raise Uncacheable("selected toolchains disagree")
    for key, path in (("rust_bin", rust / "bin"), ("rust_lib", rust / "lib"),
                      ("java_release", java / "release"), ("java_bin", java / "bin"),
                      ("java_lib", java / "lib"), ("ndk_manifest", ndk / "source.properties"),
                      ("ndk_llvm", ndk / "toolchains/llvm"), ("ndk_shaders", ndk / "shader-tools")):
        values[key] = content_id(path)
    java_jmods = java / "jmods"
    if java_jmods.is_dir():
        values["java_modules"] = content_id(java_jmods)
    for k in ("GLSLC", "ASTERION_GLSLANG"):
        if env.get(k):
            exe = Path(env[k]).resolve(strict=True)
            values[k] = content_id(exe)
            # External shader compilers can resolve libraries outside their
            # installation. Don't assume an executable hash is its closure.
            if not exe.is_relative_to(ndk):
                sdk_path = env.get("VULKAN_SDK")
                if not sdk_path:
                    raise Uncacheable("external shader compiler dependency closure is not sealed")
                vk_sdk = Path(sdk_path).resolve()
                if exe.parent != (vk_sdk / "Bin").resolve() or not (vk_sdk / "Include/vulkan/vulkan_core.h").is_file():
                    raise Uncacheable("external shader compiler must come from the selected Vulkan SDK")
                values["vulkan_tools"] = content_id(vk_sdk / "Bin")
                vk_lib = vk_sdk / "Lib"
                values["vulkan_libs"] = content_id(vk_lib) if vk_lib.is_dir() else None
    if env.get("ASTERION_VULKAN_HEADERS"):
        base = Path(env["ASTERION_VULKAN_HEADERS"])
        for d in ("vulkan", "vk_video"):
            values[d] = content_id(base / d) if (base / d).is_dir() else None
    if env.get("QNN_SDK_ROOT"):
        q = Path(env["QNN_SDK_ROOT"])
        if not (q / "include/QNN/QnnInterface.h").is_file():
            raise Uncacheable("configured QAIRT missing")
        values["qheaders"] = content_id(q / "include/QNN")
        for hardware, names in (("aarch64-android", admission.QNN | {"libc++_shared.so"}),
                                ("hexagon-v81/unsigned", admission.DSP)):
            for name in sorted(names):
                p = q / "lib" / hardware / name
                if name != "libc++_shared.so" and not p.is_file():
                    raise Uncacheable("required configured QAIRT file is missing")
                values["q/" + hardware + "/" + name] = content_id(p) if p.is_file() else None
        values["qarchive_marker"] = (q / ".owner-archive-sha256").is_file()
    else:
        archive = env.get("QNN_SDK_ARCHIVE")
        if not archive or content_id(archive) != admission.QAIRT_SHA:
            raise ValueError("exact licensed local QAIRT archive required")
        values["qarchive"] = admission.QAIRT_SHA
    # Hash only material used by this lockfile, not other projects, account
    # settings, Cargo credentials, or unrelated registry contents.
    lock = tomllib.loads((files / "native/Cargo.lock").read_text(encoding="utf-8"))
    src = cargo_home / "registry/src"
    for package in lock["package"]:
        if "source" not in package:
            continue
        if package["source"] != "registry+https://github.com/rust-lang/crates.io-index":
            raise Uncacheable("nonstandard dependency source")
        name = package["name"] + "-" + package["version"]
        matches = list(src.glob("*/" + name))
        if len(matches) > 1:
            raise Uncacheable("locked registry sources not uniquely present")
        # Unused target-conditional packages need not be installed. If the
        # first cold build materializes any, the post-build key changes and
        # this attempt is not silently promoted under its old identity.
        values["crate/" + name] = content_id(matches[0]) if matches else None
    return digest_mapping(values)


@contextlib.contextmanager
def exclusive(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a+b") as lock:
        if lock.seek(0, os.SEEK_END) == 0:
            lock.write(b"0")
            lock.flush()
        lock.seek(0)
        if os.name == "nt":
            import msvcrt
            try:
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            except OSError as e:
                raise RuntimeError("another Nexus native release is active; not starting a compiler") from e
        else:
            import fcntl
            try:
                fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError as e:
                raise RuntimeError("another Nexus native release is active; not starting a compiler") from e
        yield  # closing the OS handle releases the lock, including after process death


def atomic(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile("w", dir=path.parent, delete=False, encoding="utf-8") as f:
        json.dump(data, f, sort_keys=True)
        f.flush()
        os.fsync(f.fileno())
    os.replace(f.name, path)


def object_dir(objects, key, record):
    return objects / key / (record["aarSha256"] + "-" + record["receiptSha256"])


def restore(repo, out, objects, pins, key):
    ledger = pins / (key + ".json")
    if not ledger.is_file():
        return False
    record = admission.read_meta(ledger)
    admission.require(record.get("fingerprint") == key and
                      all(isinstance(record.get(k), str) and admission.HEX.fullmatch(record[k])
                          for k in ("aarSha256", "receiptSha256")), "Corrupt independent cache record")
    source = object_dir(objects, key, record)
    if not source.exists():
        return False  # evicted artifacts; never infer replacement input
    for name, field in zip(admission.FILES[:2], ("aarSha256", "receiptSha256")):
        admission.require(admission.sha(source / name) == record[field], "Runtime differs from independent pins")
    old = {}
    env = {"ASTERION_PREPARED_RUNTIME_AAR_SHA256": record["aarSha256"],
           "ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256": record["receiptSha256"],
           "ASTERION_PREPARED_RUNTIME_PROFILE": os.environ.get("ASTERION_ANDROID_HOST", "")}
    for k, v in env.items():
        old[k] = os.environ.get(k)
        os.environ[k] = v
    try:
        # Re-read source, SDK, receipt, every ELF/JNI and Java bridge; this
        # also validates the staged copy. No compiler runs on this branch.
        admission.admit(repo, source, out)
    finally:
        for k, v in old.items():
            if v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = v
    return True


def publish(out, objects, pins, key, record):
    pinned = {k: record[k] for k in ("aarSha256", "receiptSha256")}
    target = object_dir(objects, key, pinned)
    target.parent.mkdir(parents=True, exist_ok=True)
    if not target.exists():
        with tempfile.TemporaryDirectory(dir=target.parent) as temp:
            payload = Path(temp) / "object"
            payload.mkdir()
            for name in admission.FILES:
                shutil.copyfile(out / name, payload / name)
            if any(admission.sha(payload / name) != pinned[field] for name, field in
                   zip(admission.FILES[:2], ("aarSha256", "receiptSha256"))):
                raise ValueError("native output changed while retained")
            os.rename(payload, target)
    # Never derive trust from the cache object, even when reusing identical
    # filenames after eviction/interruption.
    for name in admission.FILES:
        if admission.sha(out / name) != admission.sha(target / name):
            raise ValueError("retained runtime differs from verified output")
    atomic(pins / (key + ".json"), {"fingerprint": key, **pinned})


def stage_locations(repo, out):
    home_state = Path(os.environ.get("LOCALAPPDATA") or Path.home() / ".local/state")
    home_cache = Path(os.environ.get("LOCALAPPDATA") or Path.home() / ".cache")
    default_state = (home_state / "Asterion/NexusRelease").resolve()
    default_objects = (home_cache / "Asterion/NexusNativeObjects").resolve()

    def location(name, default):
        raw = os.environ.get(name)
        if not raw:
            return default
        path = Path(raw)
        if not path.is_absolute():
            raise ValueError(name + " must be an absolute path")
        return path.resolve()

    state = location("ASTERION_NATIVE_STATE_ROOT", default_state)
    objects = location("ASTERION_NATIVE_CACHE_ROOT", default_objects)
    # This small lock stays at its established per-Windows-user host path
    # even when different checkouts/volumes select different state roots.
    lock = (default_state / "native-build.lock").resolve()
    repo, out = repo.resolve(), out.resolve()
    pairs = [(state, objects), (state, repo), (objects, repo), (state, out), (objects, out),
             (lock, objects), (lock, repo), (lock, out)]
    if lock.parent != default_state or state != default_state:
        pairs.append((lock, state))
    for left, right in pairs:
        if left.is_relative_to(right) or right.is_relative_to(left):
            raise ValueError("native cache, retained pins, host lock and checkout/output must be independent")
    return state, objects, lock


def main(repo, out):
    profile = os.environ.get("ASTERION_ANDROID_HOST", "")
    if profile not in ("ndk", "ndk-arm64") or os.environ.get("ASTERION_QAIRT_LOCAL_LICENSE_ACK") != "1":
        raise ValueError("explicit licensed desktop NDK release profile required")
    # Keep mutable cache objects separate from the independently retained
    # identity ledger. Neither is in an input checkout, the AAR or its bundle.
    state, objects, lock = stage_locations(repo, out)
    pins = state / "pins"
    out.mkdir(parents=True, exist_ok=True)
    with exclusive(lock):
        attempt = state / "attempts" / (uuid.uuid4().hex + ".json")
        events = []
        key = None
        @contextlib.contextmanager
        def step(name):
            item = {"stage": name, "status": "running", "input": key}
            events.append(item)
            atomic(attempt, events)
            start = time.monotonic()
            try:
                yield item
            except BaseException:
                item["status"] = "failed"
                raise
            else:
                item["status"] = "complete"
            finally:
                item["elapsedSeconds"] = round(time.monotonic() - start, 3)
                atomic(attempt, events)
        with step("source-preflight") as event:
            revision = admission.pin(repo)
            admission.source_lock(repo, revision, initialize=True)
            platform_sha = admission.platform(repo)
            event.update(files=revision, tree=admission.FILES_TREE, androidPlatformSha256=platform_sha)
        with step("native-fingerprint") as event:
            try:
                key = fingerprint(repo, profile, platform_sha)
                event["fingerprint"] = key
            except (Uncacheable, OSError, subprocess.CalledProcessError) as error:
                # The build still validates all production inputs through its
                # normal compiler and admission path; no cache is accepted.
                event["cache"] = "disabled: " + (str(error) if isinstance(error, Uncacheable) else type(error).__name__)
        with step("admitted-cache-lookup") as event:
            if key is not None and restore(repo, out, objects, pins, key):
                if fingerprint(repo, profile, admission.platform(repo)) != key:
                    raise ValueError("native inputs changed during cache admission")
                event.update(cache="hit", **{name: admission.sha(out / name) for name in admission.FILES})
                print("Verified native cache hit; Cargo was not invoked.", flush=True)
                return
            event["cache"] = "miss" if key is not None else "disabled"
        with step("native-compile-and-assemble"):
            subprocess.run(["bash", str(repo / "scripts/build_asterion_runtime.sh"), str(out)], cwd=repo, check=True)
        with step("admit-and-retain") as event:
            record = admission.verify_record(repo, out, profile)
            event.update(aarSha256=record["aarSha256"], receiptSha256=record["receiptSha256"])
            if key is not None:
                try:
                    after = fingerprint(repo, profile, admission.platform(repo))
                except (Uncacheable, OSError, subprocess.CalledProcessError):
                    after = None
                if after == key:
                    publish(out, objects, pins, key, record)
                    event["cache"] = "retained"
                else:
                    event["cache"] = "not retained: native inputs changed while building"


if __name__ == "__main__":
    try:
        main(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve())
    except (ValueError, RuntimeError, OSError, KeyError, zipfile.BadZipFile, subprocess.CalledProcessError) as exc:
        sys.exit("Nexus native release stage stopped: " + str(exc))
