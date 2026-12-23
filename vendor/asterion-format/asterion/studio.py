"""Loopback-only local Studio. Package content is always treated as data by the browser."""
import json,re,secrets,tempfile,shutil,sqlite3
from contextlib import ExitStack
from .store import Package
from .sdk import Session
from pathlib import Path
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from threading import RLock
from urllib.parse import urlsplit,parse_qs,unquote
from .store import Fault,require
STATIC=Path(__file__).with_name("web")

def serve(session,port=0,*,ready=None):
    opened=ExitStack()
    requests=RLock()
    token=secrets.token_urlsafe(24)
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*a): pass
        def headers_for(self,status,mime,n):
            self.send_response(status)
            self.send_header("Content-Type",mime)
            self.send_header("Content-Length",str(n))
            self.send_header("Cache-Control","no-store")
            self.send_header("X-Content-Type-Options","nosniff")
            self.send_header("Referrer-Policy","no-referrer")
            self.send_header("Content-Security-Policy","default-src 'self'; connect-src 'self'; img-src 'self' blob:; media-src 'self'; script-src 'self'; style-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'none'")
        def body(self,status,mime,raw):
            self.headers_for(status,mime,len(raw))
            self.end_headers()
            self.wfile.write(raw)
        def local(self):
            return self.headers.get("Host")==f"127.0.0.1:{self.server.server_port}"
        def do_GET(self):
            with requests:
                self.handle_get()
        def do_POST(self):
            # Native cancellation is an atomic host signal, independent of the
            # serialized session request. A long stage must not block its own
            # pause/cancel control behind the HTTP handler executing it.
            if self.path=="/cancel":
                if not self.local() or not secrets.compare_digest(self.headers.get("X-Asterion",""),token):
                    return self.send_error(403)
                current=session
                if not getattr(current,"native",False):
                    return self.send_error(409)
                current.cancel()
                return self.body(200,"application/json",b'{"ok":true,"interruptionRequested":true}')
            with requests:
                self.handle_post()
        def handle_get(self):
            if not self.local(): return self.send_error(403)
            u=urlsplit(self.path)
            assets={"/":("index.html","text/html"),"/studio.js":("studio.js","text/javascript"),"/style.css":("style.css","text/css")}
            if u.path in assets:
                name,mime=assets[u.path]
                return self.body(200,mime,(STATIC/name).read_bytes())
            if u.path=="/frame":
                try:
                    q={k:v[0] for k,v in parse_qs(u.query).items()}
                    require(secrets.compare_digest(q.pop("token",""),token),"E_PERMISSION","Invalid session")
                    require(getattr(session,"native",False),"E_CAPABILITY","Native viewport requires a neutral file")
                    capabilities=session.request({"method":"capabilities"})
                    require(q.get("revision") and q.get("namespace"),"E_STALE","Viewport requires an exact native source pin")
                    if q.get("namespace")==capabilities["namespace"] and not q.get("outputView"):
                        require(q.get("revision")==capabilities["revision"],"E_STALE","Viewport revision changed")
                    width,height=int(q.pop("width","960")),int(q.pop("height","720"))
                    for key in ("yaw","pitch","zoom","time","sectionPosition"):
                        if key in q: q[key]=float(q[key])
                    for key in ("uvSet","sectionAxis","animation","lease_epoch","generation"):
                        if key in q: q[key]=int(q[key])
                    if "loopAnimation" in q: q["loopAnimation"]=q["loopAnimation"]=="true"
                    if "hostView" in q: q["hostView"]=q["hostView"]=="true"
                    if "outputView" in q: q["outputView"]=q["outputView"]=="true"
                    if "isolation" in q: q["isolation"]=json.loads(q["isolation"]) if q["isolation"] else None
                    q["expected"]=q["revision"]
                    return self.body(200,"image/png",session.frame(width,height,q))
                except (Fault,KeyError,ValueError,TypeError,OverflowError,OSError) as e:
                    return self.body(409,"application/json",json.dumps({"ok":False,"code":getattr(e,"code","E_VIEW"),"message":str(e)}).encode())
            if u.path!="/media": return self.send_error(404)
            try:
                q={k:v[0] for k,v in parse_qs(u.query).items()}
                require(secrets.compare_digest(q.get("token",""),token),"E_PERMISSION","Invalid session")
                name=q["resource"]
                if getattr(session,"native",False):
                    capabilities=session.request({"method":"capabilities"})
                    owner=name.split(":",1)[0]
                    require(q.get("package",owner)==owner,"E_SCOPE","Media owner differs")
                    rev=q.get("revision",capabilities["revision"] if owner==capabilities["namespace"] else None)
                    require(rev,"E_STALE","Clipped media requires its source revision")
                    grant={key:int(q[key]) for key in ("lease_epoch","generation") if key in q}
                    if "lease" in q: grant["lease"]=q["lease"]
                    if "hostView" in q: grant["hostView"]=q["hostView"]=="true"
                    if "outputView" in q: grant["outputView"]=q["outputView"]=="true"
                    info=session.resource_info(name,rev,handle=grant)
                    size,mime=info["size"],info["mime"]
                else:
                    snap=session.env.active[q["package"]]
                    m,rev=snap.manifest,snap.revision
                    if "embedded" in q:
                        rev=m["embedded"][q["embedded"]]
                        m=snap.package.manifest(rev)
                    require(q.get("revision",rev)==rev,"E_STALE","Media revision changed")
                    size=m["resources"][name]["size"]
                    mime=q["mime"]
                require(mime in ("audio/wav","audio/ogg","audio/flac","audio/mpeg","audio/aac","video/mp4","video/webm","video/quicktime","video/x-matroska",
                    "image/png","image/apng","image/jpeg","image/webp","image/gif","image/tiff","image/bmp","model/gltf-binary",
                    "application/zip","application/octet-stream","application/x-asterion","application/pdf","text/plain",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),"E_TYPE","Unsupported media")
                first,last=0,size
                header=self.headers.get("Range")
                if header:
                    match=re.fullmatch(r"bytes=(\d+)-(\d*)",header)
                    require(match,"E_RANGE","Single explicit range required")
                    first=int(match[1])
                    last=min(size,int(match[2])+1) if match[2] else size
                    require(0<=first<last<=size,"E_RANGE","Range outside resource")
                pieces=session.stream(name,rev,first,last,handle=grant) if getattr(session,"native",False) else snap.package.stream(name,rev,first,last)
                chunk=next(pieces,b"")
            except (KeyError,ValueError,TypeError,Fault,OSError):
                return self.send_error(416)
            self.headers_for(206 if header else 200,mime,last-first)
            self.send_header("Accept-Ranges","bytes")
            if header: self.send_header("Content-Range",f"bytes {first}-{last-1}/{size}")
            self.end_headers()
            self.wfile.write(chunk)
            for chunk in pieces: self.wfile.write(chunk)
        def handle_post(self):
            nonlocal session,opened
            if not self.local() or self.path not in ("/session","/open","/link","/import") or not secrets.compare_digest(self.headers.get("X-Asterion",""),token):
                return self.send_error(403)
            try:
                n=int(self.headers.get("Content-Length","0"))
                if self.path in ("/open","/link","/import"):
                    require((1 if self.path=="/import" else 16)<=n<=shutil.disk_usage(tempfile.gettempdir()).free-16*1024*1024,"E_LIMIT","Insufficient staging space")
                    with ExitStack() as stage:
                        directory=Path(stage.enter_context(tempfile.TemporaryDirectory()))
                        path=directory/"selection"
                        with path.open("xb") as f:
                            left=n
                            while left:
                                chunk=self.rfile.read(min(left,1024*1024))
                                require(chunk,"E_IO","Incomplete upload")
                                f.write(chunk)
                                left-=len(chunk)
                        if self.path=="/import":
                            require(getattr(session,"native",False),"E_CAPABILITY","Native production input requires a neutral executable session")
                            filename=Path(unquote(self.headers.get("X-Filename","input"))).name
                            mime=self.headers.get("Content-Type","application/octet-stream").split(";",1)[0].strip()
                            result=session.request({"method":"nativeImport","params":{"path":str(path),"filename":filename,"mime":mime,"maximumBytes":n}})
                            return self.body(200,"application/json",json.dumps({"ok":True,"result":result},allow_nan=False).encode())
                        from .native_host import is_neutral,NativeLibrary
                        if is_neutral(path):
                            library=getattr(session,"library",None) or NativeLibrary()
                            if self.path=="/open":
                                options=dict(getattr(session,"options",{"inspectUntrusted":True,"compute":False,"edit":False}))
                                new=stage.enter_context(library.open(path,**options))
                            else:
                                require(getattr(session,"native",False),"E_DEP","Neutral clips require a compatible native session")
                                expected=self.headers.get("X-Receiver-Revision","")
                                require(bool(expected),"E_STALE","Context selection requires the exact receiving workspace revision")
                                result=session.request({"method":"nativeContextAttach","params":{"path":str(path),"expected":expected,"maximumBytes":n}})
                                require(result.get("attached") and result.get("recipient",{}).get("revision")==expected,"E_DEP","The actual contextual source was not admitted")
                                # The native runtime captured its own immutable
                                # bytes; keep the existing receiver and results.
                                return self.body(200,"application/json",json.dumps({"ok":True,"result":result},allow_nan=False).encode())
                        else:
                            require(self.path=="/open" or not getattr(session,"native",False),"E_DEP","Legacy file cannot impersonate a native clipped source")
                            package=stage.enter_context(Package(path))
                            if self.path=="/open": new=Session(package)
                            else:
                                new=Session(session.root,(*session.packages,package),grants=session.grants,edit=session.edit)
                                require(package.manifest()["id"] in new.env.active,"E_DEP","Selection is not a pinned dependency")
                        if self.path=="/open":
                            opened.close()
                            opened=ExitStack()
                        opened.enter_context(stage.pop_all())
                        session=new
                    return self.body(200,"application/json",b'{"ok":true}')
                require(0<n<=2**20,"E_LIMIT","Request size")
                req=json.loads(self.rfile.read(n))
                require(isinstance(req,dict) and req.get("method") not in ("nativeImport","nativeContextAttach"),"E_PERMISSION","Select local input through the host upload or file chooser")
                result={"ok":True,"result":session.request(req)}
            except (Fault,KeyError,ValueError,TypeError,OverflowError,RecursionError,OSError,sqlite3.Error) as e:
                result={"ok":False,"code":getattr(e,"code","E_SCHEMA"),"message":str(e),"context":getattr(e,"context",{})}
            self.body(200,"application/json",json.dumps(result,allow_nan=False).encode())
    with opened, ThreadingHTTPServer(("127.0.0.1",port),Handler) as server:
        server.timeout=2
        url=f"http://127.0.0.1:{server.server_port}/#{token}"
        print(url,flush=True)
        if ready: ready(url)
        try:
            server.serve_forever()
        finally:
            opened.close()
