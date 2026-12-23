"""Drive normal Studio controls over loopback in an actual Chromium renderer."""
from contextlib import contextmanager
import json,shutil,tempfile,subprocess,sys,os,time
from pathlib import Path
from playwright.sync_api import sync_playwright
from asterion.store import Package,digest
PKG=Path("samples/packages")
@contextmanager
def studio(file,*args):
    p=subprocess.Popen([sys.executable,"-m","asterion","studio",str(file),*map(str,args)],stdout=subprocess.PIPE,text=True)
    try:yield p.stdout.readline().strip()
    finally:p.terminate();p.wait(timeout=10)
def until(test):
    deadline=time.monotonic()+15
    while not test():
        if time.monotonic()>deadline: raise AssertionError("Browser condition timed out")
        time.sleep(.075)
def protected_companion_review(*, reviewer, plan, slot, studio_url, width, height, wall_milliseconds):
    """D29/G17, explicitly authorized foreground inspection only. Pass an
    independent NativeSession with taskRuntime.qualityReview, and the private
    ready URL of a separate, already-open native Studio target. Never invoke
    run() or its historical samples. The reviewer session stays off HTTP.
    Freeze deviceScope using targetProfile=browser-companion and the chosen
    actual browserEngine, browserVersion, viewportWidth, viewportHeight,
    platform or userAgent fields. Device strings never come from policy."""
    import hashlib,re
    from asterion.native_host import NativeSession

    def require(value,message):
        if not value:
            raise RuntimeError(message)
    require(isinstance(reviewer,NativeSession) and all(type(n) is int and 0<n<=4096 for n in (width,height))
            and width*height<=8_388_608 and type(wall_milliseconds) is int and 0<wall_milliseconds<=86_400_000,
            "Bounded native companion review grant required")
    require(re.fullmatch(r"http://127\.0\.0\.1:[0-9]{1,5}/#[a-zA-Z0-9_-]{32}",studio_url),"Use the exact Studio ready URL")
    base,token=studio_url.split("#")
    host=reviewer.options["taskRuntime"]["qualityReview"]
    assigned=host["plans"][plan]
    policy=assigned["policy"]
    require(all(host.get(k) is True for k in ("executionAuthorized","evaluationGrant","reviewGrant"))
            and re.fullmatch(r"D29/owner-review/(K0[1-6]|E0[1-9])/browser-companion",policy["metric"])
            and policy["requireNativeInspection"] is True and policy["blinded"] is False
            and isinstance(assigned["maximumScreenBytes"],int) and assigned["maximumScreenBytes"]>0
            and policy["deviceScope"]["targetProfile"]=="browser-companion","Independent companion allocation required")
    target=assigned["nativeTargets"][slot]
    pin={key:target[key] for key in ("namespace","revision")}
    root=Path(assigned["evidenceDirectory"])
    require(root.is_absolute() and root.resolve(strict=True)==root and root.is_dir(),"Exact protected capture directory required")
    deadline=time.monotonic()+wall_milliseconds/1000

    def remaining():
        milliseconds=int((deadline-time.monotonic())*1000)
        require(milliseconds>0,"Companion inspection timed out; retain as pending")
        return milliseconds

    def call(operation,**values):
        remaining()
        return reviewer.request({"method":"nativeReview","plan":plan,"operation":operation,"slot":slot,**values})

    allocation=call("start")
    require(slot in allocation["slots"] and not allocation["blinded"] and allocation["criteria"]==policy["criteria"],
            "Actual review allocation changed")
    with sync_playwright() as pw:
        browser=pw.chromium.launch(executable_path=os.environ.get("CHROMIUM"),headless=False,timeout=remaining())
        target_context=browser.new_context(viewport={"width":width,"height":height},device_scale_factor=1,service_workers="block")
        target_context.route("**/*",lambda route: route.continue_() if route.request.url.startswith(base)
                             and route.request.url.split("?",1)[0]!=base+"open" else route.abort())
        page=target_context.new_page()
        with page.expect_response(lambda reply: reply.url==base+"session" and reply.request.method=="POST"
                                  and reply.request.post_data_json.get("method")=="derivativeDescribe",timeout=remaining()) as first:
            page.goto(studio_url,wait_until="domcontentloaded",timeout=remaining())
        description=first.value.json()["result"]
        require(description["humanFacing"] and description["profile"]==policy["metric"].split("/")[2]
                and all(description.get(k)==v for k,v in pin.items()),"Studio rendered a different native subject")

        def inspect_pin():
            require(page.url==base,"Studio left the assigned target")
            response=target_context.request.post(base+"session",headers={"X-Asterion":token},
                       data={"method":"capabilities"},max_redirects=0,timeout=remaining())
            try:
                actual=response.json()["result"]
                require(all(actual.get(k)==v for k,v in pin.items()),"Studio subject revision changed")
            finally:
                response.dispose()

        def presentation():
            page.bring_to_front()
            page.wait_for_function("() => !document.hidden && document.hasFocus() && document.querySelector('#content .atlas > *') !== null",
                                   timeout=remaining())
            start=time.monotonic_ns()
            inspect_pin()
            device=page.evaluate("() => ({viewportWidth:innerWidth,viewportHeight:innerHeight,platform:navigator.platform,userAgent:navigator.userAgent})")
            device.update(targetProfile="browser-companion",browserEngine=browser.browser_type.name,browserVersion=browser.version)
            require((device["viewportWidth"],device["viewportHeight"])==(width,height),"Companion viewport changed")
            image=page.screenshot(type="png",full_page=False,scale="css",timeout=remaining())
            elapsed=time.monotonic_ns()-start
            inspect_pin()
            require(page.evaluate("() => !document.hidden && document.hasFocus()")
                    and 0<len(image)<=assigned["maximumScreenBytes"] and image[:8]==b"\x89PNG\r\n\x1a\n"
                    and int.from_bytes(image[16:20],"big")==width and int.from_bytes(image[20:24],"big")==height,
                    "Actual visible companion capture required")
            digest=hashlib.sha256(image).hexdigest()
            filename=root/("screen-"+digest+".png")
            with tempfile.TemporaryDirectory(dir=root) as temporary:
                staged=Path(temporary)/"capture.png"
                with staged.open("xb") as output:
                    output.write(image);output.flush();os.fsync(output.fileno())
                try:
                    os.link(staged,filename)
                except FileExistsError:
                    require(filename.is_file() and filename.resolve(strict=True)==filename and filename.stat().st_size==len(image),
                            "Screen evidence path changed")
                    with filename.open("rb") as existing:
                        require(existing.read(len(image)+1)==image,"Retained companion capture changed")
            if hasattr(os,"O_DIRECTORY"):
                directory=os.open(root,os.O_DIRECTORY|os.O_RDONLY)
                try: os.fsync(directory)
                finally: os.close(directory)
            return {"schema":"asterion.actual-review-presentation/1","mode":"native","slot":slot,"nativePin":pin,
                    "producerIdentityShown":True,"device":device,"visibleNanoseconds":elapsed,
                    "screen":{"sha256":digest,"bytes":len(image),"width":width,"height":height,"mediaType":"image/png"}}

        call("present",presentation=presentation())
        # A separate, networkless browser context collects an explicit human
        # answer. No candidate-controlled DOM, script or answer enters it.
        review=browser.new_page()
        review.route("**/*",lambda route: route.abort())
        review.set_content("<title>Independent owner review</title><h1>Inspect Studio, then return to this window</h1><p></p><button id=inspect>Inspect Studio now</button><form hidden></form>",
                           timeout=remaining())
        review.evaluate("""({instructions,criteria})=>{
          document.querySelector('p').textContent=instructions;
          const form=document.querySelector('form'), rows=[];
          document.getElementById('inspect').onclick=e=>{if(e.isTrusted)window.beginInspection=true;};
          for(const c of criteria){
            const box=document.createElement('fieldset'), title=document.createElement('legend'), choice=document.createElement('select');
            title.textContent=c.label; box.append(title,choice); form.append(box); choice.required=true;
            const rating=c.kind==='rating'?document.createElement('input'):null;
            for(const label of ['',...(rating?['observed']:['approve','reject']),'uncertain','not-observed','inapplicable'])
              choice.add(new Option(label||'Choose an observation',label));
            if(rating){rating.type='number';rating.min=c.minimum;rating.max=c.maximum;rating.step='any';
              rating.required=true;rating.disabled=true;choice.onchange=()=>rating.disabled=choice.value!=='observed';box.append(rating);}
            rows.push({id:c.id,choice,rating});
          }
          const save=document.createElement('button'), stop=document.createElement('button');
          save.textContent='Record my review';stop.type='button';stop.textContent='Leave pending';form.append(save,stop);
          stop.onclick=e=>{if(e.isTrusted)window.ownerAnswers=null;};
          form.onsubmit=e=>{e.preventDefault();if(!e.isTrusted)return;
            window.ownerAnswers=Object.fromEntries(rows.map(({id,choice,rating})=>{
              const state=choice.value, approval=state==='approve'||state==='reject';
              return [id,{state:approval?'observed':state,value:approval?state==='approve':state==='observed'?rating.valueAsNumber:null}];
            }));};
        }""",{"instructions":allocation["instructions"],"criteria":allocation["criteria"]})
        review.wait_for_function("() => window.beginInspection === true",timeout=remaining())
        page.bring_to_front()
        page.wait_for_function("() => !document.hidden && document.hasFocus()",timeout=remaining())
        inspect_pin()
        review.evaluate("() => { document.getElementById('inspect').remove(); document.querySelector('form').hidden=false; }")
        review.wait_for_function("() => window.ownerAnswers !== undefined",timeout=remaining())
        answers=review.evaluate("() => window.ownerAnswers")
        if answers is None:
            return {"review":allocation["review"],"slot":slot,"recorded":False,"releaseAccepted":False}
        return call("judge",presentation=presentation(),answers=answers)

def run(out):
    out.mkdir(exist_ok=True,parents=True)
    with sync_playwright() as pw,tempfile.TemporaryDirectory() as d:
        browser=pw.chromium.launch(executable_path=os.environ.get("CHROMIUM"),headless=True,args=["--no-sandbox","--disable-dev-shm-usage"])
        page=browser.new_page(viewport={"width":1200,"height":800})
        errors=[];page.on("pageerror",lambda e:errors.append(str(e)))
        with studio(PKG/"FieldNotes.asterion") as url:
            page.goto(url);page.get_by_role("button",name="Explore the station measurements").click()
            page.wait_for_selector("tbody,tr")
            assert page.locator("tr").count()==4
            page.get_by_role("spinbutton").fill("90")
            until(lambda:page.locator("tr").count()==2)
            page.get_by_role("button",name="FieldNotes/listen",exact=True).click()
            page.locator("audio").wait_for()
            until(lambda:page.locator("audio").evaluate("a=>a.readyState>=1"))
            duration=page.locator("audio").evaluate("a=>a.duration")
            assert duration==1
        local=Path(d)/"waves"
        shutil.copyfile(PKG/"Waves.asterion",local)
        with studio(local,"--edit") as url:
            page.goto(url);page.locator("#play").wait_for()
            page.wait_for_timeout(150)
            before=page.locator("canvas").evaluate("c=>c.toDataURL()")
            page.get_by_role("button",name="Play",exact=True).click()
            until(lambda:int(page.locator("#clock").inner_text())>=3)
            page.get_by_role("button",name="Pause").click()
            assert before!=page.locator("canvas").evaluate("c=>c.toDataURL()")
            page.screenshot(path=out/"studio-motion.png")
            page.get_by_role("button",name="Waves/amplitude",exact=True).click()
            page.locator("summary").click()
            page.get_by_role("textbox",name="Object value").fill("5")
            page.get_by_role("button",name="Save revision").click()
            until(lambda:json.loads(page.locator("#inspect").text_content())["value"]==5)
        with Package(local) as p: assert p.object("amplitude")["value"]==5
        with studio(PKG/"Cranial.asterion","--wasm","--dep",PKG/"Ione.astk","--dep",PKG/"ConceptMechanics.astk") as url:
            page.goto(url);page.get_by_role("button",name="Construct surface").click()
            until(lambda:page.locator("canvas").evaluate("c=>c.getContext('2d').getImageData(0,0,1,1).data[3]===255"))
            first=page.locator("canvas").evaluate("c=>c.toDataURL()")
            page.get_by_label("strategy",exact=False).first.fill("2")
            page.get_by_label("strategy",exact=False).first.dispatch_event("change")
            until(lambda:page.locator("canvas").evaluate("c=>c.toDataURL()")!=first)
            page.screenshot(path=out/"studio-cranial.png")
        with studio(PKG/"SignalStudy.astk") as url:
            page.goto(url);page.get_by_role("button",name="Play together").click()
            until(lambda:page.locator("video").evaluate("e=>e.currentTime>0.1"))
            delta=page.evaluate("Math.abs(document.querySelector('video').currentTime-document.querySelector('audio').currentTime)")
            assert delta<.25,delta
        with studio(PKG/"Array.astk") as url:
            page.goto(url);page.get_by_role("button",name="Play",exact=True).click()
            until(lambda:int(page.locator("#clock").inner_text())>=3);page.get_by_role("button",name="Pause").click()
        with studio(PKG/"Cells.asterion") as url:
            page.goto(url);until(lambda:page.locator("#clock").text_content()=="12")
            page.get_by_role("button",name="Play",exact=True).click()
            until(lambda:int(page.locator("#clock").inner_text())>=13);page.get_by_role("button",name="Pause").click()
        section=Path(d)/"section.astk";shutil.copyfile(PKG/"Section.astk",section)
        with studio(section,"--edit") as url:
            page.goto(url);box=page.locator("canvas").bounding_box()
            x=box["x"]+70*box["width"]/256;y=box["y"]+45*box["height"]/112
            page.mouse.move(x,y);page.mouse.down();page.mouse.move(x+20,y-12);page.mouse.up()
            until(lambda:"saved" in page.locator("#status").text_content())
            page.get_by_role("button",name="Relationships",exact=True).click()
            page.locator("svg").get_by_role("button",name="Section/ridge").click()
            until(lambda:page.locator("#package").text_content().startswith("Section/ridge"))
            with page.expect_file_chooser() as chooser: page.get_by_role("button",name="Open file",exact=True).click()
            chooser.value.set_files(PKG/"Inclusion.asterion")
            until(lambda:"proven" in page.locator("#surface").text_content())
        with Package(section) as p: assert p.object("ridge")["value"]["points"][1]!=[70,45]
        browser.close()
        assert not errors,errors
        print(json.dumps({"browser":"Chromium","documentTable":True,"audioSeconds":duration,"changedCanvasDuringPlayback":True,
                          "editReopened":True,"wasmMeshRendered":True,"strategyChangedCanvas":True,"rigPlayback":True,"simulationPlayback":True,"openedFile":True,"inverseEditReopened":True,"relationshipNavigation":True,"mediaClockDriftMs":round(1000*delta),"browserErrors":errors}))
if __name__=="__main__":run(Path(sys.argv[1]) if len(sys.argv)>1 else Path("evidence"))
