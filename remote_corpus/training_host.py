"""Start or reuse the private Nexus HTTPS service on the paired training PC."""
import argparse
import json
import os
from pathlib import Path
import shutil
import socket
import ssl
import subprocess
import sys
import time

from . import securefs
from .client import Client, _checkpoint
from .provider import CorpusError

DEFAULT_PORT = 9443


def _tls(directory):
    tls = directory / "training-tls"
    if not tls.exists():
        openssl = shutil.which("openssl")
        if not openssl and os.name == "nt":
            candidate = Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "Git/usr/bin/openssl.exe"
            if candidate.is_file():
                openssl = str(candidate)
        if not openssl:
            raise CorpusError("host_certificate_tool_unavailable", 503)
        staging = securefs.temp_directory(directory, ".training-tls-")
        try:
            config = staging / "openssl.cnf"
            config.write_text("[req]\ndistinguished_name=subject\nprompt=no\nx509_extensions=server\n"
                              "[subject]\nCN=Nexus local training gateway\n[server]\n"
                              "subjectAltName=IP:127.0.0.1\nbasicConstraints=critical,CA:FALSE\n"
                              "keyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n",
                              encoding="ascii")
            key = staging / "server.key"
            cert = staging / "server.crt"
            for target in (key, cert):
                os.close(securefs.safe_fd(target, os.O_CREAT | os.O_EXCL | os.O_WRONLY))
            subprocess.run([openssl, "req", "-config", str(config), "-x509", "-sha256",
                            "-newkey", "rsa:3072", "-nodes", "-days", "365",
                            "-keyout", str(key), "-out", str(cert)], check=True,
                           timeout=45, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            config.unlink()
            securefs.check_file(key)
            securefs.check_file(cert)
            securefs.publish_directory(staging, tls)
        finally:
            if staging.exists():
                shutil.rmtree(staging)
    securefs.private_directory(tls)
    key, cert = tls / "server.key", tls / "server.crt"
    securefs.check_file(key)
    securefs.check_file(cert)
    return cert, key


def connect(directory, port=DEFAULT_PORT):
    """Return an authenticated corpus Client. It also works after a PC restart."""
    directory = securefs.private_directory(directory)
    config, token = directory / "nexus-corpus.json", directory / "machine.token"
    securefs.check_file(config)
    securefs.check_file(token)
    lock = securefs.safe_fd(directory / "training-start.lock", os.O_RDWR | os.O_CREAT)
    child = None
    try:
        deadline = time.monotonic() + 55
        while True:
            try:
                securefs.lock_fd(lock)
                break
            except BlockingIOError:
                if time.monotonic() >= deadline:
                    raise CorpusError("training_start_busy", 503)
                time.sleep(0.1)
        cert, key = _tls(directory)
        origin = f"https://127.0.0.1:{port}"
        client = Client(origin, token, ca_file=str(cert))
        with socket.socket() as probe:
            probe.settimeout(1)
            listening = probe.connect_ex(("127.0.0.1", port)) == 0
        if not listening:
            flags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
            child = subprocess.Popen([sys.executable, "-m", "remote_corpus.service",
                                      "--config", str(config), "--key", str(key), "--cert", str(cert),
                                      "--bind", "127.0.0.1", "--port", str(port)],
                                     cwd=Path(__file__).resolve().parents[1], creationflags=flags,
                                     start_new_session=os.name != "nt", stdin=subprocess.DEVNULL,
                                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        deadline = time.monotonic() + 15
        while True:
            if child is not None and child.poll() is not None:
                raise CorpusError("training_service_start_failed", 503)
            try:
                scopes = client.scopes()
                break
            except CorpusError as error:
                if child is None or error.code != "gateway_network_error" or time.monotonic() >= deadline:
                    raise
                time.sleep(0.1)
        if not any(row.get("account_wide_read") is True for row in scopes.get("roots", [])):
            raise CorpusError("training_account_read_absent", 403)
        _checkpoint(directory / "training-client.json", dict(version=1, origin=origin,
                    ca_file=str(cert), token_file=str(token)))
        return client
    except BaseException:
        if child is not None and child.poll() is None:
            child.terminate()
            child.wait(timeout=10)
        raise
    finally:
        os.close(lock)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", required=True)
    args = parser.parse_args()
    try:
        connect(args.directory)
        print(json.dumps(dict(ready=True, loopback_only=True, authenticated=True)))
    except (OSError, CorpusError, subprocess.SubprocessError, ssl.SSLError) as error:
        print(json.dumps(dict(ready=False, error=getattr(error, "code", "training_host_setup_failed"))))
        raise SystemExit(2)


if __name__ == "__main__":
    main()
