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
    if not sys.stdin.isatty():
        raise CorpusError("local_interactive_console_required")
    with warnings.catch_warnings():
        warnings.simplefilter("error",getpass.GetPassWarning)
        return session_value(getpass.getpass("Paste your existing TeraBox ndus (input hidden), then Enter: "))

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
    # Validate exactly the explicitly selected folder with the actual provider,
    # before granting anything. Failed enrollment discards the temporary secret.
    secret=_save_secret(root,prompt())
    try:
        reader=reader_factory(actual,dict(credential_file=str(secret)))
        identity=reader.directory_identity(folder)
        enroll(cfg,dict(account=actual,credential_file=str(secret),token_file=str(token),
            roots=[dict(path=folder,provider_directory_id=identity["asset_id"],permissions=["read"])]),
            reader_factory)
        with _edit(cfg) as (config,save):
            config["accounts"][actual]["identity_binding"]=(
                "explicit_existing_namespace_unverified" if scope is not None else "provisional_host_original_only")
            save()
    except Exception:
        # Keep a committed credential only if the account was actually enrolled.
        if actual not in Gateway(cfg).config().get("accounts",{}):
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
    try:
        directory=securefs.private_directory(args.directory)
        cfg=directory/"nexus-corpus.json"
        existing=Gateway(cfg).config()
        folder=cloud_path(args.root)
        if not existing.get("accounts"):
            if not sys.stdin.isatty():
                raise CorpusError("local_interactive_console_required")
            print("Authorize original read only for folder: "+folder)
            answer=input("Press Enter to confirm this folder, or type the exact intended folder: ").strip()
            folder=cloud_path(answer or folder)
            print("This will use your existing TeraBox account, not create another account.")
        cfg,token=provision(directory,folder,args.account_namespace,args.replace_session)
        print("Private host account configured. Testing direct original access...")
        try:
            result=verify(Gateway(cfg),private_file(token,512).decode("ascii").strip(),folder)
        except CorpusError as error:
            result=dict(state="blocked",error=error.code,retry_after_seconds=error.retry_after,
                        original_bytes_retrieved=0)
        _checkpoint(directory/"first-read-result.json",result)
        print(json.dumps(result,ensure_ascii=False))
        if result.get("state")!="passed":
            raise SystemExit(2)
    except (CorpusError,OSError,ValueError,TypeError,getpass.GetPassWarning) as error:
        print(json.dumps(dict(state="blocked",error=error.code if isinstance(error,CorpusError)
            else "private_local_setup_failed")))
        raise SystemExit(2)
    except (KeyboardInterrupt,EOFError):
        print("Setup cancelled.")
        raise SystemExit(2)

if __name__=="__main__":
    main()
