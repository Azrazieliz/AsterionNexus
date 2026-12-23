"""Protected future Linux acceptance trials, with actual kernel measurements.

The independent host selects the native library, files, grants and scratch.
The child receives a frozen experiment, never its independently held truth.
No worker, build, acquisition or qualification runs on import.
"""
from __future__ import annotations

from dataclasses import asdict, dataclass
from hashlib import sha256
from pathlib import Path
import ctypes
import errno
import os
import signal
import stat
import subprocess
import sys
import tempfile
import time

from .contracts import Budget, OwnedFault, canonical, digest
from .conformance import reserved, strict_json
from .experiment_authority import ExperimentCapability
from .native_backend import _native_grant
from .native_evaluation import observed_fingerprint
from .native_experiments import CreatedPackageGrant, ExperimentFile, ExperimentGrant, NativeExperimentSession
from .retained_trial import RetainedTrialStore
from .ownership import MemoryOwner


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


@dataclass(frozen=True)
class ProcessTrialAllocation:
    library: Path
    library_sha256: str
    files: dict
    primary: str
    grant: ExperimentGrant
    artifact_roots: tuple = ()
    capture_root: Path | None = None

    def record(self):
        if (not isinstance(self.grant, ExperimentGrant) or self.primary not in self.files
                or any(not isinstance(file, ExperimentFile) for file in self.files.values())):
            fail("invalid_experiment", "Missing actual independently allocated native process inputs")
        files = {}
        for role, file in self.files.items():
            file.validate()
            files[role] = {"path": str(file.path.resolve(strict=True)), "namespace": file.namespace,
                "revision": file.revision, "profile": file.profile, "options": file.options,
                "writable_root": str(file.writable_root.resolve(strict=True)) if file.writable_root else None,
                "allowed_effects": sorted(file.allowed_effects),
                "operation_capabilities": {name: asdict(value) for name, value in file.operation_capabilities.items()},
                "closure_variants": {name: str(value.resolve(strict=True)) for name, value in file.closure_variants.items()},
                "created_package_targets": {name: {**asdict(value), "path": str(value.path.absolute())}
                    for name, value in file.created_package_targets.items()}}
        return {"library": str(self.library.resolve(strict=True)), "librarySha256": self.library_sha256,
            "files": files, "primary": self.primary, "grant": asdict(self.grant),
            "artifactRoots": [str(Path(root).resolve(strict=True)) for root in self.artifact_roots],
            "captureRoot": str(self.capture_root.resolve(strict=True)) if self.capture_root else None}


LIMITS = frozenset({"maximumAddressSpaceBytes", "maximumRssBytes", "maximumCpuNanoseconds",
    "maximumWallNanoseconds", "maximumRecordBytes", "maximumWork", "maximumOutputBytes"})


def process_policy(value):
    if (not isinstance(value, dict) or set(value) != LIMITS | {"requireCpuDispatch"}
            or any(type(value[key]) is not int or not 0 < value[key] <= (1 << 63) - 1 for key in LIMITS)
            or type(value["requireCpuDispatch"]) is not bool):
        fail("invalid_budget", "Independent process needs its exact pre-feedback resource and dispatch policy")
    return dict(value)


def pin_library(path, expected, budget):
    if not isinstance(expected, str) or len(expected) != 64 or any(c not in "0123456789abcdef" for c in expected):
        fail("invalid_experiment", "Independent native library SHA256 is required")
    state = sha256()
    with Path(path).open("rb") as stream:
        before = os.fstat(stream.fileno())
        if not stat.S_ISREG(before.st_mode):
            fail("invalid_experiment", "Native library is not an ordinary file")
        with reserved(budget, 65536):
            while block := stream.read(65536):
                budget.charge(work=len(block))
                state.update(block)
        after = os.fstat(stream.fileno())
    if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) != (
            after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns) or state.hexdigest() != expected:
        fail("changed_evaluator", "Actual process library differs from the frozen host allocation")


def atomic_record(path, value, maximum):
    raw = canonical(value)
    if len(raw) > maximum:
        fail("resource_exhausted", "Independent process record exceeds its admitted extent")
    fd, temporary = tempfile.mkstemp(prefix=".observation-", dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(raw)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
        fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def read_record(path, maximum, budget):
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    with os.fdopen(fd, "rb") as stream:
        before = os.fstat(stream.fileno())
        if not stat.S_ISREG(before.st_mode) or before.st_size > maximum:
            fail("invalid_observation", "Process observation is not an admitted ordinary file")
        with reserved(budget, before.st_size * 64 + 65536):
            raw = stream.read(before.st_size + 1)
            after = os.fstat(stream.fileno())
            if len(raw) != before.st_size or (before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) != (
                    after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns):
                fail("stale_receipt", "Process record changed during observation")
            return strict_json(raw, budget)


def process_status(pid):
    with open(f"/proc/{pid}/status", encoding="ascii") as stream:
        rows = dict(line.rstrip().split(":", 1) for line in stream if ":" in line)
    return {key: int(rows[key].strip().split()[0]) for key in
            ("Seccomp", "NoNewPrivs", "Threads", "Seccomp_filters")}


def install_offline_filter():
    """Kernel socket isolation, inherited by every native thread.

    A fresh exec with close_fds has no inherited network sockets. Reject
    network submission and process replacement, allow native threads. This
    is not a general sandbox for malicious native code.
    """
    import socket
    try:
        lib = ctypes.CDLL("libseccomp.so.2", use_errno=True)
    except OSError as error:
        raise OwnedFault("unavailable_process_isolation", "Actual Linux seccomp library unavailable") from error

    class Comparison(ctypes.Structure):
        _fields_ = [("arg", ctypes.c_uint), ("op", ctypes.c_int),
                    ("datum_a", ctypes.c_uint64), ("datum_b", ctypes.c_uint64)]

    lib.seccomp_init.argtypes = [ctypes.c_uint32]
    lib.seccomp_init.restype = ctypes.c_void_p
    lib.seccomp_release.argtypes = [ctypes.c_void_p]
    lib.seccomp_syscall_resolve_name.argtypes = [ctypes.c_char_p]
    lib.seccomp_syscall_resolve_name.restype = ctypes.c_int
    lib.seccomp_rule_add_array.argtypes = [ctypes.c_void_p, ctypes.c_uint32, ctypes.c_int,
                                            ctypes.c_uint, ctypes.POINTER(Comparison)]
    lib.seccomp_rule_add_array.restype = ctypes.c_int
    lib.seccomp_load.argtypes = [ctypes.c_void_p]
    lib.seccomp_load.restype = ctypes.c_int
    context = lib.seccomp_init(0x7fff0000)
    if not context:
        fail("unavailable_process_isolation", "Cannot allocate kernel filter")
    installed = []
    try:
        def deny(name, error=errno.EPERM, comparison=None, required=True):
            number = lib.seccomp_syscall_resolve_name(name.encode("ascii"))
            if number < 0:
                if required:
                    fail("unavailable_process_isolation", "Required syscall cannot be filtered", syscall=name)
                return
            status = lib.seccomp_rule_add_array(context, 0x00050000 | error, number, int(comparison is not None),
                                                 ctypes.byref(comparison) if comparison is not None else None)
            if status != 0:
                fail("unavailable_process_isolation", "Kernel filter rule rejected", syscall=name, status=status)
            installed.append(name)
        for name in ("socket", "socketpair", "connect", "bind", "listen", "accept", "accept4",
                     "sendto", "sendmsg", "sendmmsg", "recvfrom", "recvmsg", "recvmmsg",
                     "execve", "execveat", "setns", "unshare", "io_uring_setup", "io_uring_enter",
                     "io_uring_register", "pidfd_getfd", "bpf"):
            deny(name)
        for name in ("socketcall", "fork", "vfork"):
            deny(name, required=False)
        # Allow pthreads only; clone3 falls back to filterable legacy clone.
        deny("clone", comparison=Comparison(0, 7, 0x10000, 0))
        deny("clone3", error=errno.ENOSYS)
        if lib.seccomp_load(context) != 0:
            fail("unavailable_process_isolation", "Actual offline filter installation failed")
    finally:
        lib.seccomp_release(context)
    probes = {}
    for family in (socket.AF_INET, socket.AF_INET6, socket.AF_UNIX):
        try:
            with socket.socket(family, socket.SOCK_STREAM):
                pass
        except OSError as error:
            if error.errno != errno.EPERM:
                fail("unavailable_process_isolation", "Unexpected socket probe result")
            probes[str(int(family))] = error.errno
        else:
            fail("unavailable_process_isolation", "Socket creation escaped the actual filter")
    return {"rules": sorted(installed), "socketProbeErrnos": probes, "status": process_status(os.getpid())}


def dispatch_observation(receipts):
    """Count actual native runtime dispatch receipts, not producer flags."""
    cpu, accelerator = 0, 0
    def visit(value):
        nonlocal cpu, accelerator
        if isinstance(value, dict):
            if value.get("schema") == "asterion.actual-dispatch-receipt/1":
                for row in value.get("paths", ()):
                    path = row.get("path", "").rsplit("/", 3)
                    calls = row.get("calls")
                    if len(path) != 4 or type(calls) is not int or calls <= 0:
                        fail("invalid_receipt", "Malformed actual dispatch observation")
                    if path[-1] == "0":
                        if path[-3] in {"cpu-reference", "cpu-neon"}:
                            cpu += calls
                        elif path[-3] in {"vulkan", "qnn-htp"}:
                            accelerator += calls
                        else:
                            fail("invalid_receipt", "Unknown successful native dispatch route")
                return
            for item in value.values():
                visit(item)
        elif isinstance(value, (tuple, list)):
            for item in value:
                visit(item)
    for observation in receipts:
        visit(observation.get("nativeReceipt", {}))
    return {"successfulCpuCalls": cpu, "successfulAcceleratorCalls": accelerator}


def worker_main(directory, maximum, memory):
    """Fresh trusted Python process entry, only invoked by protected host."""
    import resource
    directory = Path(directory)
    budget = Budget(memory, 1 << 62, maximum)
    resource.setrlimit(resource.RLIMIT_AS, (memory, memory))
    resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
    request = read_record(directory / "request.json", maximum, budget)
    policy = process_policy(request["policy"])
    if policy["maximumRecordBytes"] != maximum or policy["maximumAddressSpaceBytes"] != memory:
        fail("invalid_budget", "Worker bootstrap and frozen process allocation differ")
    crash_boundary=request.get("d22CrashBoundary")
    protected_parent=request.get("d22ProtectedParent")
    if protected_parent is not None:
        # A controller loss cannot leave an effectful trial worker running
        # unattended. Recheck the parent after setting Linux PDEATHSIG.
        libc=ctypes.CDLL(None,use_errno=True)
        if (type(protected_parent) is not int or protected_parent<=1
                or libc.prctl(1,int(signal.SIGKILL),0,0,0)!=0 or os.getppid()!=protected_parent):
            fail("unavailable_process_isolation","D22 worker could not bind its protected parent lifetime")
    if crash_boundary is not None:
        from .d22_crash_trials import BOUNDARIES
        if protected_parent is None or crash_boundary not in BOUNDARIES:
            fail("invalid_experiment","Only a protected D22 native durable checkpoint can stop a worker")
    budget = Budget(memory, policy["maximumWork"], policy["maximumOutputBytes"])
    seconds = (policy["maximumCpuNanoseconds"] + 999999999) // 1000000000
    resource.setrlimit(resource.RLIMIT_CPU, (seconds, seconds))
    file_limit = max(maximum, policy["maximumOutputBytes"])
    resource.setrlimit(resource.RLIMIT_FSIZE, (file_limit, file_limit))
    try:
        observed = install_offline_filter()
        atomic_record(directory / "isolated.json", {"pid": os.getpid(), "experiment": digest(request["experiment"]),
            "filter": observed, "limits": {"addressSpace": list(resource.getrlimit(resource.RLIMIT_AS)),
            "cpuSeconds": list(resource.getrlimit(resource.RLIMIT_CPU))}}, maximum)
        deadline = time.monotonic_ns() + policy["maximumWallNanoseconds"]
        while not (directory / "admit").exists():
            if time.monotonic_ns() >= deadline:
                fail("resource_exhausted", "Parent did not observe the actual isolation boundary")
            time.sleep(0.005)
        config = request["allocation"]
        pin_library(config["library"], config["librarySha256"], budget)
        from ..native_host import NativeLibrary
        library = NativeLibrary(config["library"])
        files = {}
        for role, value in config["files"].items():
            value = dict(value)
            value["path"] = Path(value["path"])
            value["writable_root"] = Path(value["writable_root"]) if value["writable_root"] else None
            value["allowed_effects"] = frozenset(value["allowed_effects"])
            value["operation_capabilities"] = {name: ExperimentCapability(**item)
                                                 for name, item in value["operation_capabilities"].items()}
            value["closure_variants"] = {name: Path(path) for name, path in value["closure_variants"].items()}
            value["created_package_targets"] = {name: CreatedPackageGrant(**{**item, "path": Path(item["path"])})
                                                 for name, item in value["created_package_targets"].items()}
            files[role] = ExperimentFile(**value)
        store = RetainedTrialStore(Path(request["journal"]))
        with NativeExperimentSession(library, files, primary=config["primary"], grant=ExperimentGrant(**config["grant"]),
                budget=budget, phase_grants=frozenset(request["grants"]),
                artifact_roots=tuple(config["artifactRoots"]), capture_root=config["captureRoot"]) as session:
            with session.run(request["experiment"], retained_store=store if request["submission"] else None,
                    submission_binding=request["submission"]) as outcome:
                evidence = store.capture(outcome, request["experiment"], budget)
                if crash_boundary is not None:
                    # Still inside both native session/outcome lifetimes.
                    # Never reach a normal release or result for this phase.
                    pin_library(config["library"],config["librarySha256"],budget)
                    with reserved(budget,maximum*4+65536):
                        atomic_record(directory/"d22-stopped.json",{"evidence":evidence,"work":budget.work,
                            "outputBytes":budget.output_bytes,"pid":os.getpid(),"boundary":crash_boundary},maximum)
                    while True:
                        time.sleep(.005)
        pin_library(config["library"], config["librarySha256"], budget)
        atomic_record(directory / "result.json", {"evidence": evidence, "work": budget.work,
            "outputBytes": budget.output_bytes}, maximum)
    except Exception as error:
        atomic_record(directory / "error.json", {"code": getattr(error, "code", "unclassified_execution_failure"),
            "message": str(error)[:4096]}, maximum)
        raise


class ProcessTrialHost:
    def __init__(self, allocation_factory, scratch_root):
        self.allocation_factory = allocation_factory
        self.scratch_root = Path(scratch_root).resolve(strict=True)
        if not self.scratch_root.is_dir():
            fail("invalid_experiment", "Independent process needs its protected scratch directory")

    def run(self, identity, side, experiment, policy, *, store, budget, grants, submission=None,
            independent_instruments=None,d22_crash=None):
        if sys.platform != "linux" or not hasattr(os, "wait4"):
            fail("unavailable_process_isolation", "Actual Linux process observer unavailable")
        if not {"product_execution", "independent_evaluation"} <= set(grants):
            fail("execution_not_authorized", "Independent process trials require their separate phase grant")
        policy = process_policy(policy)
        if any(step.get("kind") == "threeReaders" for step in experiment.get("steps", ())):
            fail("invalid_experiment", "Allocate the three-reader comparison separately from the isolated single-process trial")
        allocation = self.allocation_factory(identity, side)
        if not isinstance(allocation, ProcessTrialAllocation):
            fail("invalid_experiment", "No actual protected process file allocation")
        config = allocation.record()
        if independent_instruments is not None:
            from .wp04_instrument_enrollment import verify_trial_runtime_independence
            verify_trial_runtime_independence(independent_instruments,config["files"])
        if d22_crash is not None:
            from .d22_crash_trials import crash_plan,run_crash
            exact,aggregate=crash_plan(d22_crash.get("phases"))
            if exact!=d22_crash or aggregate!=policy or submission is not None or not independent_instruments:
                fail("invalid_experiment","Actual crash execution requires the original protected D22 trial and exact independent evaluator")
            return run_crash(self,identity,side,experiment,exact,store=store,budget=budget,grants=grants,config=config)
        return self._run_phase(experiment,policy,store=store,budget=budget,grants=grants,config=config,submission=submission)

    def _run_phase(self,experiment,policy,*,store,budget,grants,config,submission=None,
                   crash_boundary=None,prove_boundary=None,d22_parent=None):
        maximum,memory=policy["maximumRecordBytes"],policy["maximumAddressSpaceBytes"]
        if config["grant"]["memory_bytes"]>memory or config["grant"]["wall_seconds"]*1000000000>policy["maximumWallNanoseconds"]:
            fail("invalid_budget","Native session grant exceeds the independent process boundary")
        request={"allocation":config,"policy":policy,"experiment":experiment,"journal":str(store.journal.absolute()),
                 "grants":sorted(grants),"submission":submission}
        if d22_parent is not None:
            request.update(d22ProtectedParent=d22_parent,d22CrashBoundary=crash_boundary)
        pin_library(config["library"], config["librarySha256"], budget)
        with (tempfile.TemporaryDirectory(prefix="native-process-",dir=self.scratch_root) as name,
              MemoryOwner(budget) as stopped_owner):
            directory = Path(name)
            with reserved(budget, maximum * 4 + 65536):
                atomic_record(directory / "request.json", request, maximum)
            root = str(Path(__file__).resolve().parents[2])
            bootstrap = ("import sys, resource; m=int(sys.argv[4]); "
                         "resource.setrlimit(resource.RLIMIT_AS, (m,m)); "
                         "resource.setrlimit(resource.RLIMIT_CORE, (0,0)); sys.path.insert(0, sys.argv[1]); "
                         "from asterion.owned.process_trial import worker_main; "
                         "worker_main(sys.argv[2], int(sys.argv[3]), int(sys.argv[4]))")
            limits = {"work": policy["maximumWork"], "output_bytes": policy["maximumOutputBytes"]}
            with _native_grant(budget, limits) as debit:
                with reserved(budget, memory):
                    start = time.monotonic_ns()
                    process = subprocess.Popen([sys.executable, "-I", "-B", "-c", bootstrap, root, name, str(maximum), str(memory)],
                        stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                        close_fds=True, start_new_session=True, cwd=name,
                        env={"LANG": "C.UTF-8", "TZ": "UTC", "HOME": name, "XDG_CACHE_HOME": name})
                    isolated,reaped=None,False
                    stopped=checkpoint=None
                    try:
                        while True:
                            if budget.cancelled():
                                fail("cancelled", "Independent process cancelled")
                            if time.monotonic_ns() - start > policy["maximumWallNanoseconds"]:
                                fail("resource_exhausted", "Actual isolated process exceeded wall grant")
                            if isolated is None and (directory / "isolated.json").exists():
                                isolated = read_record(directory / "isolated.json", maximum, budget)
                                import resource
                                status = process_status(process.pid)
                                parent_limits = {"addressSpace": list(resource.prlimit(process.pid, resource.RLIMIT_AS)),
                                    "cpuSeconds": list(resource.prlimit(process.pid, resource.RLIMIT_CPU))}
                                if (isolated["pid"] != process.pid or isolated["experiment"] != digest(experiment)
                                        or status != isolated["filter"]["status"] or status["Seccomp"] != 2
                                        or status["NoNewPrivs"] != 1 or status["Threads"] != 1
                                        or parent_limits != isolated["limits"]
                                        or parent_limits["addressSpace"] != [memory, memory]
                                        or parent_limits["cpuSeconds"] != [(policy["maximumCpuNanoseconds"] + 999999999) // 1000000000] * 2
                                        or isolated["filter"]["socketProbeErrnos"] != {"1": errno.EPERM, "2": errno.EPERM, "10": errno.EPERM}):
                                    fail("unavailable_process_isolation", "Parent could not independently observe required kernel confinement")
                                isolated["parentObservedStatus"] = status
                                isolated["parentObservedLimits"] = parent_limits
                                atomic_record(directory / "admit", {"pid": process.pid}, maximum)
                            if (crash_boundary is not None and isolated is not None and stopped is None
                                    and (directory/"d22-stopped.json").exists()):
                                candidate=read_record(directory/"d22-stopped.json",maximum,budget)
                                stopped_owner.claim(candidate)
                                if (candidate.get("pid")!=process.pid or candidate.get("boundary")!=crash_boundary
                                        or candidate.get("evidence",{}).get("experiment")!=digest(experiment)):
                                    fail("invalid_observation","D22 crash marker does not bind this actual confined child and phase")
                                with reserved(budget,maximum*4+65536):
                                    retained=candidate["evidence"]
                                    if (observed_fingerprint({key:value for key,value in retained.items()
                                                               if key!="retainedDigest"},budget)!=retained["retainedDigest"]):
                                        fail("stale_receipt","D22 retained checkpoint differs from actual child output")
                                    checkpoint=prove_boundary(retained)
                                stopped_owner.claim([candidate,checkpoint])
                                os.kill(process.pid,signal.SIGKILL)
                                stopped=candidate
                            pid, wait_status, usage = os.wait4(process.pid, os.WNOHANG)
                            if pid:
                                reaped = True
                                process.returncode = os.waitstatus_to_exitcode(wait_status)
                                break
                            time.sleep(0.005)
                        elapsed = time.monotonic_ns() - start
                    finally:
                        if not reaped:
                            try:
                                os.killpg(process.pid, signal.SIGKILL)
                            except ProcessLookupError:
                                pass
                            _, wait_status, _ = os.wait4(process.pid, 0)
                            process.returncode = os.waitstatus_to_exitcode(wait_status)
                if crash_boundary is not None:
                    if (stopped is None or checkpoint is None or not os.WIFSIGNALED(wait_status)
                            or os.WTERMSIG(wait_status)!=signal.SIGKILL or (directory/"result.json").exists()):
                        fail("unavailable_observation","D22 has no observed SIGKILL after the exact durable checkpoint")
                    row=stopped
                else:
                    if process.returncode!=0:
                        if (directory/"error.json").exists():
                            error=read_record(directory/"error.json",maximum,budget)
                            fail(error["code"],error["message"])
                        fail("unavailable_observation","Actual isolated native process did not complete",exitCode=process.returncode)
                    row=read_record(directory/"result.json",maximum,budget)
                if isolated is None:
                    fail("unavailable_process_isolation","No actual independent kernel confinement boundary")
                for key, bound in (("work", "work"), ("outputBytes", "output_bytes")):
                    if type(row.get(key)) is not int or not 0 <= row[key] <= limits[bound]:
                        fail("invalid_receipt", "Actual process resource debit exceeds its admitted slice")
                if crash_boundary is None:
                    debit["work"],debit["output"]=row["work"],row["outputBytes"]
                # A killed worker never refunds its fully admitted effectful slice.
            rss = usage.ru_maxrss * 1024  # Linux wait4 reports KiB.
            cpu_ns = round((usage.ru_utime + usage.ru_stime) * 1000000000)
            if rss <= 0 or cpu_ns < 0 or elapsed <= 0:
                fail("unavailable_observation", "Linux did not provide actual process resource counters")
            evidence = row["evidence"]
            original = {key: value for key, value in evidence.items() if key != "retainedDigest"}
            if observed_fingerprint(original, budget) != evidence["retainedDigest"] or evidence["experiment"] != digest(experiment):
                fail("stale_receipt", "Actual isolated process evidence changed")
            dispatch = dispatch_observation(evidence["receipts"])
            if policy["requireCpuDispatch"] and (dispatch["successfulAcceleratorCalls"] or not dispatch["successfulCpuCalls"]):
                fail("unavailable_observation", "Actual isolated trial did not establish required CPU-only dispatch")
            observation = {"schema": "asterion.independent-process-observation/1", "experiment": digest(experiment),
                "librarySha256": config["librarySha256"], "policy": policy,
                "kernelConfinement": isolated, "exitCode": process.returncode,
                "peakRssBytes": rss, "cpuNanoseconds": cpu_ns, "wallNanoseconds": elapsed,
                "dispatch": dispatch, "resourceLimitsSatisfied": rss <= policy["maximumRssBytes"]
                    and cpu_ns <= policy["maximumCpuNanoseconds"] and elapsed <= policy["maximumWallNanoseconds"]}
            evidence["native"]["processObservation"] = observation
            if crash_boundary is not None:
                evidence["native"]["d22Stop"]={"boundary":crash_boundary,"signal":os.WTERMSIG(wait_status),
                    "terminationObserved":True,"proof":checkpoint,"child":process.pid,"checkpoint":str(stopped["evidence"]["retainedDigest"])}
            evidence["retainedDigest"] = observed_fingerprint({key: value for key, value in evidence.items()
                if key != "retainedDigest"}, budget)
            return evidence
