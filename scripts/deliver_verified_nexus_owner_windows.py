#!/usr/bin/env python3
"""First verified Nexus release: keep its signing identity local and durable.
Do not create a key before all exact-source native, media, and model gates pass.
On first release, generate one private owner signing certificate using the pinned
Windows JDK; DPAPI-protect its secret and persist the certificate fingerprint.
Subsequent updates MUST reuse the same certificate; never silently rotate.
No donor app/data mutation, automatic install, or fallback to older binaries."""
import base64
import ctypes
from ctypes import wintypes
import secrets
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from urllib.parse import urlparse
import zipfile

REPO = "Azrazieliz/AsterionNexus"
FIRST_RELEASE_BRANCH = "work/nexus-completion-20261128b"
BRANCH = os.environ.get("NEXUS_DELIVERY_BRANCH", FIRST_RELEASE_BRANCH)
FINAL_BRANCHES = (FIRST_RELEASE_BRANCH, "work/nexus-functional-parity-recovery-20261129",
                  "work/nexus-provider-repair-forwardport-20261203",
                  "work/nexus-production-correction-20261206")
INTERIM_INTEGRATION_BRANCH = "dot/nexus-wp09-defects-integration-20261212"
PHYSICAL_CORRECTION_BRANCH = "work/nexus-physical-acceptance-corrections-20261212"
if not __debug__:
    raise RuntimeError("Nexus delivery requires integrity assertions; do not use optimized Python")
assert BRANCH in FINAL_BRANCHES or (
    BRANCH in (INTERIM_INTEGRATION_BRANCH, PHYSICAL_CORRECTION_BRANCH) and __name__ != "__main__"
), "The WP09 integration branch is only eligible for the guarded interim delivery helper"
HEAD = os.environ["NEXUS_DELIVERY_SHA"]
assert re.fullmatch(r"[a-f0-9]{40}", HEAD)
BASE = Path("D:/AsterionNexusBuild")
ROOT = BASE / "output" / ("delivery-" + HEAD[:12])
TOOLS = BASE / "toolchain"
OWNER = Path(os.environ["LOCALAPPDATA"]) / "AsterionNexus" / "signing"
CONTROL = Path("D:/AsterionControlRelease")
API = "https://api.github.com/repos/" + REPO
GATES = ("Nexus Android native compile and regression",
         "Nexus unified Android real acquisition acceptance",
         "Nexus complete model-inclusive release candidate")
ARTIFACT = "Nexus-complete-unsigned-owner-signing-candidate"

def log(name, value):
    print(name + "=" + str(value), flush=True)

def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()

def run(args, **kw):
    return subprocess.run([str(x) for x in args], check=True, **kw)

def auth():
    # Use the established Git credential helper in memory only.
    env = os.environ.copy()
    env["GIT_TERMINAL_PROMPT"] = "0"
    cp = run(["git", "credential", "fill"],
             input=b"protocol=https\nhost=github.com\n\n",
             env=env, capture_output=True, timeout=40)
    v = dict(x.split("=", 1) for x in cp.stdout.decode().splitlines() if "=" in x)
    assert v.get("username") and v.get("password"), "Existing Git authentication unavailable"
    return "Basic " + base64.b64encode((v["username"] + ":" + v["password"]).encode()).decode()

def req(url, authorization=None):
    headers = {"Accept":"application/vnd.github+json","User-Agent":"AsterionNexus-owner-delivery"}
    if authorization:
        headers["Authorization"] = authorization
    return urllib.request.Request(url, headers=headers)

def api(path, authorization):
    with urllib.request.urlopen(req(API+path, authorization), timeout=80) as f:
        return json.load(f)

def gate(authorization):
    deadline = time.monotonic() + 3600
    last = None
    while time.monotonic() < deadline:
        latest = api("/branches/"+BRANCH.replace("/", "%2F"),authorization)["commit"]["sha"]
        assert latest == HEAD, "Source revision superseded; no delivery"
        runs = api("/actions/runs?head_sha="+HEAD+"&per_page=100",authorization)["workflow_runs"]
        chosen = {}
        for r in sorted(runs,key=lambda v:v["id"],reverse=True):
            if r["head_sha"]==HEAD and r["name"] in GATES and r["name"] not in chosen:
                chosen[r["name"]]=r
        state = [(n,chosen[n]["id"],chosen[n]["status"],chosen[n]["conclusion"])
                 if n in chosen else (n,None,"not-created",None) for n in GATES]
        if state != last:
            log("NEXUS_GATE",json.dumps(state));last=state
        for n,r in chosen.items():
            if r["status"]=="completed" and r["conclusion"]!="success":
                raise RuntimeError("Gate failed: "+n+" "+str(r["id"])+" "+str(r["conclusion"]))
        if len(chosen)==len(GATES) and all(r["conclusion"]=="success" for r in chosen.values()):
            return chosen[GATES[-1]]["id"], state
        time.sleep(30)
    raise TimeoutError("Exact source acceptance not completed within gate deadline")

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

def obtain(authorization, run_id):
    artifacts=api("/actions/runs/"+str(run_id)+"/artifacts",authorization)["artifacts"]
    matches=[a for a in artifacts if a["name"]==ARTIFACT and not a.get("expired")]
    assert len(matches)==1, "Release artifact not uniquely available"
    a=matches[0]
    digest=a.get("digest","")
    assert re.fullmatch(r"sha256:[a-f0-9]{64}",digest), "Missing trusted archive digest"
    archive=ROOT/"candidate.zip"
    if not archive.is_file() or sha(archive)!=digest[7:]:
        assert shutil.disk_usage(ROOT).free>6*a["size_in_bytes"], "Insufficient D: space"
        endpoint=API+"/actions/artifacts/"+str(a["id"])+"/zip"
        try:
            response=urllib.request.build_opener(NoRedirect).open(req(endpoint,authorization),timeout=90)
            code,target=response.status,response.headers.get("Location")
        except urllib.error.HTTPError as e:
            code,target=e.code,e.headers.get("Location")
        assert code in (302,307) and target, "Missing artifact download redirect"
        u=urlparse(target)
        assert u.scheme=="https" and ((u.hostname or "").endswith(".blob.core.windows.net") or (u.hostname or "").endswith(".githubusercontent.com") or (u.hostname or "").endswith(".actions.githubusercontent.com")), "Untrusted artifact endpoint"
        part=archive.with_suffix(".part")
        with urllib.request.urlopen(req(target),timeout=180) as src,part.open("wb") as dst:
            shutil.copyfileobj(src,dst,4*1024*1024)
        assert sha(part)==digest[7:],"Archive digest mismatch"
        part.replace(archive)
    unsigned=ROOT/"app-release-unsigned.apk"
    with zipfile.ZipFile(archive) as z:
        def unique(name):
            matches=[p for p in z.namelist() if p.rsplit("/",1)[-1]==name]
            assert len(matches)==1,"Unexpected artifact layout: "+name
            return matches[0]
        receipt=json.loads(z.read(unique("nexus-release-receipt.json")))
        assert receipt["commit"]==HEAD and receipt["signing"]=="unsigned_private_owner_signing_required"
        part=unsigned.with_suffix(".part")
        with z.open(unique("app-release-unsigned.apk")) as src,part.open("wb") as dst:
            shutil.copyfileobj(src,dst,4*1024*1024)
        assert part.stat().st_size==receipt["bytes"] and sha(part)==receipt["sha256"],"APK digest mismatch"
        part.replace(unsigned)
    with zipfile.ZipFile(unsigned) as z:
        required={"assets/bundled_wd_vit_v3.zip","assets/bundled_ppocrv5_cjk.zip","assets/bundled_ppocrv5_korean.zip",
                  "assets/bundled_anime_person_v11_n.onnx","lib/arm64-v8a/libonnxruntime.so",
                  "lib/arm64-v8a/libonnxruntime4j_jni.so",
                  "lib/arm64-v8a/libnexus_sentencepiece.so","lib/arm64-v8a/libfilament-jni.so",
                  "assets/yt_dlp-2026.10.26-py3-none-any.whl"}
        required.update("assets/video-models/"+n for n in ("transnetv2.onnx","transnetv2.json","LICENSE-TransNetV2.txt"))
        for lang in ("ja","ko"):
            required.update("assets/translation-models/"+lang+"/"+n for n in
                ("manifest.json","encoder.onnx","decoder.onnx","source.spm","target.spm","vocab.json","config.json"))
        assert required <= set(receipt["model_components"]) and required <= set(z.namelist())
        assert all(z.getinfo(n).file_size>0 for n in required)
        taxonomy = "assets/nexus_reference_knowledge/owner_taxonomy_20261128/"
        manifest = json.loads(z.read(taxonomy+"manifest.json"))
        assert manifest["taxonomy_entries"] == 1278 and manifest["series_entries"] == 1621
        assert manifest["character_knowledge_complete"] is False and len(manifest["files"]) == 16
        required.update({taxonomy+"manifest.json", "assets/nexus_reference_knowledge/series_1623_entries.json"})
        required.update(taxonomy+n for n in manifest["files"])
        digests = receipt["component_sha256"]
        assert required <= set(digests) and set(digests) == set(receipt["model_components"])
        assert digests["assets/bundled_anime_person_v11_n.onnx"] == "6fcdfc6af18b3a26aca62aad0e00faffbeea23413abf868808d2d98d399999c9"
        assert z.getinfo("assets/bundled_anime_person_v11_n.onnx").file_size == 12102560
        assert digests["assets/video-models/transnetv2.onnx"] == "43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436"
        for n in required:
            assert re.fullmatch(r"[a-f0-9]{64}", digests[n])
            with z.open(n) as stream:
                assert hashlib.file_digest(stream, "sha256").hexdigest() == digests[n], n
        for n, metadata in manifest["files"].items():
            assert digests[taxonomy+n] == metadata["sha256"], n
    log("NEXUS_VERIFIED_UNSIGNED",json.dumps({"sha256":receipt["sha256"],"bytes":receipt["bytes"],"source":HEAD}))
    return unsigned


def user_dpapi(data, decrypt=False):
    """Encrypt/decrypt only for the current authenticated Windows user."""
    assert os.name == "nt", "Windows DPAPI required for release signing"
    class Blob(ctypes.Structure):
        _fields_ = [("cbData", wintypes.DWORD),
                    ("pbData", ctypes.POINTER(ctypes.c_ubyte))]
    raw = ctypes.create_string_buffer(data)
    original = Blob(len(data), ctypes.cast(raw, ctypes.POINTER(ctypes.c_ubyte)))
    result = Blob()
    crypt = ctypes.WinDLL("Crypt32.dll", use_last_error=True)
    crypt.CryptProtectData.argtypes = [ctypes.POINTER(Blob), ctypes.c_wchar_p,
        ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, wintypes.DWORD,
        ctypes.POINTER(Blob)]
    crypt.CryptProtectData.restype = wintypes.BOOL
    crypt.CryptUnprotectData.argtypes = [ctypes.POINTER(Blob), ctypes.c_void_p,
        ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, wintypes.DWORD,
        ctypes.POINTER(Blob)]
    crypt.CryptUnprotectData.restype = wintypes.BOOL
    action = crypt.CryptUnprotectData if decrypt else crypt.CryptProtectData
    if decrypt:
        ok = action(ctypes.byref(original), None, None, None, None, 0,
                    ctypes.byref(result))
    else:
        ok = action(ctypes.byref(original), "Asterion Nexus signing",
                    None, None, None, 0, ctypes.byref(result))
    if not ok:
        raise OSError(ctypes.get_last_error(), "Windows owner DPAPI unavailable")
    try:
        return ctypes.string_at(result.pbData, result.cbData)
    finally:
        native = ctypes.WinDLL("Kernel32.dll", use_last_error=True)
        native.LocalFree.argtypes = [ctypes.c_void_p]
        native.LocalFree.restype = ctypes.c_void_p
        native.LocalFree(ctypes.cast(result.pbData, ctypes.c_void_p))

def certificate_digest_from_keytool(keytool, key, env):
    v = run([keytool, "-list", "-v", "-alias", "nexus",
             "-storetype", "PKCS12", "-keystore", key,
             "-storepass:env", "NEXUS_OWNER_STORE_PASS"],
            env=env, capture_output=True, text=True, timeout=180).stdout
    match = re.search(r"\bSHA256:\s*([0-9a-fA-F:]{64,100})", v)
    assert match, "Unable to verify private Nexus certificate identity"
    digest = match.group(1).lower().replace(":", "")
    assert re.fullmatch(r"[a-f0-9]{64}", digest)
    return digest

def ensure_owner_signing_identity(env, *, allow_initial_provision=True):
    """Serialize first-release identity creation and verification on Windows."""
    assert os.name == "nt"
    if not allow_initial_provision:
        assert OWNER.is_dir(), "Existing owner signing identity required for update"
    OWNER.mkdir(parents=True, exist_ok=True)
    import msvcrt
    lock_path = OWNER / "nexus-signing-identity.lock"
    with lock_path.open("a+b") as lock:
        lock.seek(0, os.SEEK_END)
        if lock.tell() == 0:
            lock.write(b"0")
            lock.flush()
        lock.seek(0)
        msvcrt.locking(lock.fileno(), msvcrt.LK_LOCK, 1)
        try:
            return _ensure_owner_signing_identity_locked(env, allow_initial_provision=allow_initial_provision)
        finally:
            lock.seek(0)
            msvcrt.locking(lock.fileno(), msvcrt.LK_UNLCK, 1)

def _ensure_owner_signing_identity_locked(env, *, allow_initial_provision=True):
    """Provision ONCE, only after all mandatory source acceptance gates passed.

    The first real APK requires a certificate; it is not pre-existing.
    Keep the key and an encrypted password in LOCALAPPDATA, and record a
    fingerprint so an incomplete/mismatched identity cannot be silently reset.
    """
    assert os.name == "nt"
    OWNER.mkdir(parents=True, exist_ok=True)
    key = OWNER / "nexus-release.p12"
    encrypted = OWNER / "nexus-signing-password.dpapi"
    pin = OWNER / "nexus-signing-cert.sha256"
    legacy_secret = OWNER / "nexus-signing-password.txt"
    assert not legacy_secret.exists(), "Legacy plaintext signing secret present; manual reconciliation required"
    keytool = TOOLS / "jbr" / "bin" / "keytool.exe"
    assert keytool.is_file(), "Pinned first-release JDK keytool unavailable"
    existing = [p.is_file() for p in (key, encrypted, pin)]
    if not any(existing):
        assert allow_initial_provision, "Existing owner signing identity required for update"
        assert BRANCH == FIRST_RELEASE_BRANCH, "Existing owner signing identity required for recovery update"
        # Creating a new identity is valid only on the FIRST verified release.
        password = secrets.token_urlsafe(48)
        env["NEXUS_OWNER_STORE_PASS"] = password
        unique = secrets.token_hex(8)
        part_key = OWNER / ("nexus-release-" + unique + ".p12")
        part_secret = OWNER / ("nexus-signing-password-" + unique + ".dpapi")
        part_pin = OWNER / ("nexus-signing-cert-" + unique + ".sha256")
        try:
            run([keytool, "-genkeypair", "-noprompt", "-alias", "nexus",
                 "-keyalg", "RSA", "-keysize", "3072", "-validity", "36500",
                 "-storetype", "PKCS12", "-keystore", part_key,
                 "-dname", "CN=Asterion Nexus,OU=Owner Release,O=Asterion",
                 "-storepass:env", "NEXUS_OWNER_STORE_PASS",
                 "-keypass:env", "NEXUS_OWNER_STORE_PASS"],
                env=env, capture_output=True, timeout=300)
            digest = certificate_digest_from_keytool(keytool, part_key, env)
            part_secret.write_bytes(user_dpapi(password.encode("utf-8")))
            part_pin.write_text(digest + "\n", encoding="ascii")
            # Refuse another process racing the first release signer. A
            # partially committed identity fails closed rather than rotating.
            assert not any(p.exists() for p in (key, encrypted, pin)), "Signing identity created concurrently"
            part_key.replace(key)
            part_secret.replace(encrypted)
            part_pin.replace(pin)
        finally:
            for part in (part_key, part_secret, part_pin):
                part.unlink(missing_ok=True)
    else:
        assert all(existing), "Incomplete Nexus signing identity; do not generate a replacement"
        env["NEXUS_OWNER_STORE_PASS"] = user_dpapi(
            encrypted.read_bytes(), decrypt=True).decode("utf-8")
    expected = pin.read_text(encoding="ascii").strip().lower()
    assert re.fullmatch(r"[a-f0-9]{64}", expected), "Invalid pinned signing fingerprint"
    assert certificate_digest_from_keytool(keytool, key, env) == expected, (
        "Local Nexus signing identity has changed; refusing APK")
    return key, expected

def require_compiled_update_identity(badging, resources, head, installed_version):
    """Compare the actual package/resource dump with the live installed version."""
    if type(installed_version) is not int or installed_version <= 0:
        raise ValueError("A verified installed Nexus version code is required")
    if not re.fullmatch(r"[a-f0-9]{40}", head):
        raise ValueError("An exact Nexus source revision is required")
    package = re.search(
        r"^package: name='com[.]asterion[.]nexus' versionCode='([0-9]+)' versionName='([^'\r\n]+)'(?:[ \t]|$)",
        badging, flags=re.MULTILINE,
    )
    if not package or int(package[1]) <= installed_version:
        raise ValueError("Not a newer in-place production Nexus update")
    rows = resources.splitlines()
    hits = [i for i, line in enumerate(rows) if re.match(
        r"^\s*resource 0x[0-9a-fA-F]+ (?:com[.]asterion[.]nexus:)?string/nexus_source_revision(?:\s|$)",
        line,
    )]
    if len(hits) != 1:
        raise ValueError("Missing or ambiguous compiled Nexus source revision")
    values = []
    for line in rows[hits[0] + 1:]:
        stripped = line.strip()
        if stripped.startswith(("resource ", "type ", "Package ")):
            break
        if stripped:
            values.append(stripped)
    if values != ['() "' + head + '"']:
        raise ValueError("Compiled Nexus source does not match the authorized revision")
    return int(package[1]), package[2]


def sign(unsigned, *, expected_cert=None, installed_version=None):
    if installed_version is not None and not re.fullmatch(r"[a-f0-9]{64}", expected_cert or ""):
        raise ValueError("An in-place update requires the retained signer fingerprint")
    env=os.environ.copy()
    temp=TOOLS/"tmp"
    temp.mkdir(parents=True,exist_ok=True)
    env.update({"JAVA_HOME":str(TOOLS/"jbr"),"TEMP":str(temp),"TMP":str(temp),
                "JAVA_TOOL_OPTIONS":"-Djava.io.tmpdir="+str(temp)})
    buildtools=TOOLS/"android-sdk"/"build-tools"
    signer=next((x for x in (buildtools/"36.1.0"/"apksigner.bat",buildtools/"36.0.0"/"apksigner.bat") if x.is_file()),None)
    assert signer,"Existing signer unavailable"
    aapt=signer.parent/"aapt.exe"
    assert aapt.is_file()
    def compiled_identity(apk):
        badging = run([aapt, "dump", "badging", apk], env=env, capture_output=True,
                      text=True, timeout=180).stdout
        if installed_version is None:
            assert "package: name='com.asterion.nexus'" in badging, "Wrong package"
            return None
        aapt2 = aapt.with_name("aapt2.exe")
        if not aapt2.is_file():
            raise ValueError("Compiled Nexus source revision inspector unavailable")
        resources = run([aapt2, "dump", "resources", apk], env=env, capture_output=True,
                        text=True, timeout=180).stdout
        return require_compiled_update_identity(badging, resources, HEAD, installed_version)

    package_identity = compiled_identity(unsigned)
    key, cert = ensure_owner_signing_identity(env, allow_initial_provision=expected_cert is None)
    if expected_cert is not None:
        assert cert == expected_cert, "Unexpected signing identity for this update"
    signed=ROOT/("AsterionNexus-"+HEAD[:12]+".apk")
    part=signed.with_suffix(".part.apk")
    part.unlink(missing_ok=True)
    run([signer,"sign","--ks",key,"--ks-type","PKCS12","--ks-key-alias","nexus",
         "--ks-pass","env:NEXUS_OWNER_STORE_PASS","--key-pass","env:NEXUS_OWNER_STORE_PASS",
         "--v2-signing-enabled","true","--v3-signing-enabled","true","--out",part,unsigned],
        env=env,stdout=subprocess.DEVNULL,timeout=900)
    verify=run([signer,"verify","--verbose","--print-certs",part],env=env,capture_output=True,text=True,timeout=240).stdout
    actual=re.search(r"Signer #1 certificate SHA-256 digest:\s*([0-9a-fA-F:]+)",verify)
    assert actual and actual.group(1).lower().replace(":","")==cert,"Owner signing certificate mismatch"
    assert "Verified using v2 scheme (APK Signature Scheme v2): true" in verify or "Verified using v3 scheme (APK Signature Scheme v3): true" in verify, "No supported APK signature scheme verified"
    if installed_version is not None and compiled_identity(part) != package_identity:
        raise ValueError("Signed Nexus APK identity differs from verified unsigned APK")
    part.replace(signed)
    log("NEXUS_SIGNED",json.dumps({"sha256":sha(signed),"bytes":signed.stat().st_size,"cert_sha256":cert}))
    return signed

def transfer(signed):
    sys.path.insert(0,str(CONTROL))
    from asterion_remote.native_transfer import TransferRequest,start_transfer,transfer_status
    expected_sha=sha(signed)
    size=signed.stat().st_size
    def authorize(path):
        actual=Path(path).resolve(strict=True)
        assert actual==signed.resolve(strict=True) and actual.stat().st_size==size and sha(actual)==expected_sha
        return actual
    job=start_transfer(TransferRequest(pc_path=str(signed),name=signed.name),authorize)
    assert job.get("id"),"Native transfer job not accepted"
    log("NEXUS_TRANSFER_ID",job["id"])
    deadline=time.monotonic()+3600
    while time.monotonic()<deadline:
        state=transfer_status(job["id"])
        if state.get("state") in ("completed","failed","cancelled"):
            receipt=state.get("result") or {}
            assert state["state"]=="completed" and receipt.get("verified") is True and receipt.get("sha256")==expected_sha and receipt.get("size")==size,"Phone transfer verification failed"
            return {"source":HEAD,"package":"com.asterion.nexus","sha256":expected_sha,"bytes":size,
                    "cert_sha256":(OWNER/"nexus-signing-cert.sha256").read_text(encoding="ascii").strip(),"transfer_id":job["id"],"phone_verified":True,"installed":False}
        time.sleep(5)
    raise TimeoutError("Native transfer deadline reached; no verified receipt")

def main():
    assert os.name=="nt" and BRANCH in FINAL_BRANCHES
    ROOT.mkdir(parents=True,exist_ok=True)
    authorization=auth()
    run_id,gates=gate(authorization)
    unsigned=obtain(authorization,run_id)
    signed=sign(unsigned)
    receipt=transfer(signed)
    receipt["gates"]=gates
    (ROOT/"verified-phone-transfer.json").write_text(json.dumps(receipt,indent=2),encoding="utf-8")
    log("NEXUS_PHONE_DELIVERY_VERIFIED",json.dumps(receipt))
    # Retain signed APK and receipt; remove only our verified staging copies.
    unsigned.unlink(missing_ok=True)
    (ROOT/"candidate.zip").unlink(missing_ok=True)

if __name__=="__main__":
    main()
