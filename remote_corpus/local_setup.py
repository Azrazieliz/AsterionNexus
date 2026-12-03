"""Interactive, local-only original-access setup for the existing private host.

No secret in arguments, environment, stdout or a remote command. This does
not create a TeraBox account. Until the actual Android account namespace is
verified, the host uses a separately marked original-only identity; never
bind its assets to the existing Nexus knowledge as though they were identical.
"""
import argparse
import getpass
import json
import os
import sys
import time
import uuid
import warnings
from pathlib import Path
from . import securefs
from .client import _checkpoint
from .enroll import enroll,refresh
from .first_read import verify
from .grants import _edit
from .provider import CorpusError, TeraBoxReader, checked_scope, cloud_path, private_file,session_value
from .service import Gateway

def _save_secret(root,value):
    path=root/("provider-session-"+uuid.uuid4().hex+".ndus")
    fd=securefs.safe_fd(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL)
    with os.fdopen(fd,"wb") as file:
        file.write(value.encode("ascii")+b"\n")
        file.flush();os.fsync(file.fileno())
    securefs.sync_directory(root)
    return path

def _prompt():
    # Windows consoles can treat pasted characters differently in getpass's
    # native input mode. A local masked entry widget permits ordinary Ctrl+V.
    if os.name=="nt":
        try:
            import tkinter as tk
            from tkinter import simpledialog
        except ImportError:
            pass
        else:
            window=None
            try:
                window=tk.Tk()
                window.withdraw()
                window.attributes("-topmost",True)
                raw=simpledialog.askstring("Connect Nexus to TeraBox",
                    "Paste your existing NDUS value or Cookie header.\n"
                    "The value is hidden and stored only on this PC.\nA verified session is retained for a local retry if folder setup fails.",
                    show="*",parent=window)
                if raw is None:
                    raise CorpusError("local_entry_cancelled")
                return session_value(raw)
            except tk.TclError:
                # A headless console can use getpass instead.
                pass
            finally:
                if window is not None:
                    window.destroy()
    if not sys.stdin.isatty():
        raise CorpusError("local_interactive_console_required")
    with warnings.catch_warnings():
        warnings.simplefilter("error",getpass.GetPassWarning)
        return session_value(getpass.getpass("Paste your existing TeraBox ndus (input hidden), then Enter: "))

def _report(directory,stage,result):
    if directory is not None:
        _checkpoint(directory/"first-read-result.json",dict(result,stage=stage))
    messages={
        "provider_credential_invalid":"The entered value was not in a valid NDUS format.",
        "provider_ndus_not_unique_or_missing":"The pasted cookie header does not contain exactly one NDUS value.",
        "invalid_path":"Invalid folder path. Press Enter at the folder prompt to retain /Art/Artworks.",
        "provider_session_expired":"TeraBox rejected the session as expired.",
        "provider_access_denied_or_expired":"TeraBox denied the session or folder access.",
        "directory_missing":"The selected folder was not found in this TeraBox account.",
        "provider_metadata_error":"TeraBox rejected a metadata request. The provider operation and numeric code are shown below.",
        "directory_verification_page_limit":"The selected folder could not be verified within the bounded parent listing.",
        "local_entry_cancelled":"Credential entry cancelled.",
        "provider_rate_limited":"TeraBox rate-limited the request; respect the reported retry delay.",
        "provider_destination_not_approved":"The original link uses a host not approved by the reader.",
    }
    error=result.get("error")
    if error in messages:
        print(messages[error])
    print(json.dumps(dict(result,stage=stage),ensure_ascii=False))

def provision(root,folder,scope=None,replace=False,prompt=_prompt,reader_factory=TeraBoxReader):
    root=securefs.private_directory(root)
    cfg=root/"nexus-corpus.json"
    token=root/"machine.token"
    existing=Gateway(cfg).config()
    accounts=existing.get("accounts",{})
    if accounts:
        if len(accounts)!=1 or not token.is_file():
            raise CorpusError("existing_host_configuration_requires_administrator",409)
        actual=next(iter(accounts))
        if scope is not None and scope!=actual:
            raise CorpusError("existing_account_namespace_conflict",409)
        if replace:
            fresh=_save_secret(root,prompt())
            try:
                refresh(cfg,dict(account=actual,credential_file=str(fresh)),reader_factory)
            except Exception:
                # A failed refresh must not replace the previously valid session.
                fresh.unlink()
                raise
        return cfg,token
    if existing.get("grants") or token.exists():
        raise CorpusError("existing_host_configuration_requires_administrator",409)
    folder=cloud_path(folder)
    if folder=="/":
        raise CorpusError("account_wide_scope_not_supported",403)
    actual=checked_scope(scope) if scope is not None else str(uuid.uuid4())
    # Keep a login-verified session locally for a limited retry window.
    # This file is owner-only and is never read by diagnostics. A failed
    # login creates no pending session and the attempted credential is removed.
    pending=root/"pending-enrollment.json"
    secret=None
    verified=False
    if pending.exists():
        record=json.loads(private_file(pending))
        name=record.get("credential_name","")
        if (isinstance(name,str) and name.startswith("provider-session-") and name.endswith(".ndus")
            and Path(name).name==name):
            candidate=root/name
            if (record.get("folder")==folder and record.get("expires_at",0)>time.time()
                and (scope is None or record.get("account")==scope) and not replace):
                securefs.check_file(candidate)
                actual=checked_scope(record["account"])
                secret=candidate
                print("Reusing the login-verified local session for this folder.")
            else:
                securefs.check_file(candidate)
                candidate.unlink()
        if secret is None:
            pending.unlink()
    if secret is None:
        secret=_save_secret(root,prompt())
    try:
        reader=reader_factory(actual,dict(credential_file=str(secret),native_media_hosts=True))
        if hasattr(reader,"check_login"):
            reader.check_login()
            verified=True
            _checkpoint(pending,dict(account=actual,folder=folder,credential_name=secret.name,
                                    expires_at=int(time.time())+86400))
            print("TeraBox login accepted. Verifying the selected folder...")
        identity=reader.directory_identity(folder)
        enroll(cfg,dict(account=actual,credential_file=str(secret),token_file=str(token),
            native_media_hosts=True,
            roots=[dict(path=folder,provider_directory_id=identity["asset_id"],permissions=["read"])]),
            reader_factory)
        with _edit(cfg) as (config,save):
            config["accounts"][actual]["identity_binding"]=(
                "explicit_existing_namespace_unverified" if scope is not None else "provisional_host_original_only")
            save()
        if pending.exists():
            pending.unlink()
    except Exception as error:
        # Keep a verified temporary session only when the folder/transport
        # operation failed, not when authentication itself was denied.
        if actual not in Gateway(cfg).config().get("accounts",{}):
            if verified and not (isinstance(error,CorpusError) and error.status in (401,403)):
                print("The validated session remains private on this PC for a retry of the same folder (24 hours).")
            else:
                if pending.exists():
                    pending.unlink()
                secret.unlink()
        raise
    return cfg,token

def main():
    parser=argparse.ArgumentParser(description="Enter your existing TeraBox session locally. No credential is sent to ChatGPT or GitHub.")
    parser.add_argument("--directory",required=True)
    parser.add_argument("--root",default="/Art/Artworks")
    parser.add_argument("--account-namespace",help="Optional actual existing Nexus namespace, if independently known")
    parser.add_argument("--replace-session",action="store_true")
    args=parser.parse_args()
    directory=None
    stage="local_storage"
    try:
        directory=securefs.private_directory(args.directory)
        cfg=directory/"nexus-corpus.json"
        existing=Gateway(cfg).config()
        stage="folder_selection"
        folder=cloud_path(args.root)
        if not existing.get("accounts"):
            if not sys.stdin.isatty():
                raise CorpusError("local_interactive_console_required")
            print("Authorize original read only for folder: "+folder)
            answer=input("Press Enter to confirm this folder, or type the exact intended folder: ").strip()
            folder=cloud_path(answer or folder)
            print("This will use your existing TeraBox account, not create another account.")
        stage="account_enrollment"
        cfg,token=provision(directory,folder,args.account_namespace,args.replace_session)
        stage="original_read"
        print("Private host account configured. Testing direct original access...")
        try:
            result=verify(Gateway(cfg),private_file(token,512).decode("ascii").strip(),folder)
        except CorpusError as error:
            result=dict(state="blocked",error=error.code,retry_after_seconds=error.retry_after,
                        provider_errno=error.provider_errno,provider_operation=error.provider_operation,
                        original_bytes_retrieved=0)
        _report(directory,stage,result)
        if result.get("state")!="passed":
            raise SystemExit(2)
    except (CorpusError,OSError,ValueError,TypeError,getpass.GetPassWarning) as error:
        result=dict(state="blocked",error=error.code if isinstance(error,CorpusError)
                    else "private_local_setup_failed",original_bytes_retrieved=0,
                    retry_after_seconds=error.retry_after if isinstance(error,CorpusError) else None,
                    provider_errno=error.provider_errno if isinstance(error,CorpusError) else None,
                    provider_operation=error.provider_operation if isinstance(error,CorpusError) else None)
        try:
            _report(directory,stage,result)
        except OSError:
            print(json.dumps(dict(result,stage=stage)))
        raise SystemExit(2)
    except (KeyboardInterrupt,EOFError):
        print("Setup cancelled.")
        raise SystemExit(2)

if __name__=="__main__":
    main()
