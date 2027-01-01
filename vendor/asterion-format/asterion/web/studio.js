// Native file interfaces. No sample content, renderer substitutes or manual
// authoritative property editing are introduced by this host projection.
const token = location.hash.slice(1) || sessionStorage.getItem("asterion.session") || "";
sessionStorage.setItem("asterion.session", token);
history.replaceState(null, "", location.pathname);
const by = id => document.getElementById(id);
const el = (tag, text, className) => { const node = document.createElement(tag); if (text != null) node.textContent = text; if (className) node.className = className; return node; };
const NS = "http://www.w3.org/2000/svg";
const svg = (tag, attrs = {}) => { const node = document.createElementNS(NS, tag); for (const [k, v] of Object.entries(attrs)) node.setAttribute(k, v); return node; };
const state = { file: null, section: null, version: null, selection: null, card: null, generation: 0,
  drafts: new Map(), methodDrafts: new Map(), disposers: [], expandedDisposers: [], lastResolution: null };
function taskFor(card, name = "") {
  const pin = nativePin(card), key = JSON.stringify([pin.namespace, pin.revision, pin.version || null, card.id, name]);
  if (!state.drafts.has(key)) state.drafts.set(key, { selections: [], controls: {}, inputs: {}, parameters: {} });
  return state.drafts.get(key);
}
function methodDraft(card) {
  const pin = nativePin(card), key = JSON.stringify([pin.namespace, pin.revision, pin.version || null]);
  if (!state.methodDrafts.has(key)) state.methodDrafts.set(key, { selections: [], controls: {}, selected: false });
  return state.methodDrafts.get(key);
}
async function rpc(method, params = {}, signal) {
  const response = await fetch("/session", { method: "POST", headers: { "Content-Type": "application/json", "X-Asterion": token }, body: JSON.stringify({ method, params }), signal });
  const body = await response.json();
  if (!response.ok || !body.ok) throw new Error([body.code, body.message || response.statusText].filter(Boolean).join(" · "));
  return body.result;
}
function status(message = "", failed = false) { by("status").textContent = message; by("status").classList.toggle("error", failed); }
function error(reason) { if (reason?.name !== "AbortError") status(reason?.message || String(reason), true); }
function button(label, fn, className) { const node = el("button", label, className); node.type = "button"; node.onclick = async () => { try { await fn(node); } catch (reason) { error(reason); } }; return node; }
function dispose(expanded = false) { for (const fn of (expanded ? state.expandedDisposers : state.disposers).splice(0)) fn(); }
function retain(fn, expanded, scope) { if (scope) { if (scope.disposed) fn(); else scope.disposers.push(fn); } else (expanded ? state.expandedDisposers : state.disposers).push(fn); }
function viewScope(expanded, parent) {
  const scope = { disposed: false, disposers: [], dispose() { if (this.disposed) return; this.disposed = true; for (const fn of this.disposers.splice(0)) fn(); } };
  retain(() => scope.dispose(), expanded, parent); return scope;
}
function native(value) { return value?.native ?? value?.value ?? value?.payload ?? value; }
function nativePin(value, fallback = state.file) {
  const handle = value?.handle || value || {}, inherited = fallback?.handle || fallback || {};
  const namespace = handle.namespace || inherited.namespace, revision = handle.revision || inherited.revision;
  if (!namespace || !revision) throw new Error("This selection has no independently pinned native authority.");
  const same = namespace === inherited.namespace && revision === inherited.revision,
    lease = handle.lease ?? (same ? inherited.lease : undefined), epoch = handle.lease_epoch ?? (same ? inherited.lease_epoch : undefined),
    generation = handle.generation ?? (same ? inherited.generation : undefined), hostView = handle.hostView === true || same && inherited.hostView === true,
    outputView = handle.outputView === true || same && inherited.outputView === true;
  return { namespace, revision, expected: revision, ...(lease ? { lease } : {}),
    ...(epoch == null ? {} : { lease_epoch: epoch }), ...(generation == null ? {} : { generation }),
    ...(hostView ? { hostView: true } : {}), ...(outputView ? { outputView: true } : {}), ...(handle.version || same && inherited.version ? { version: handle.version || inherited.version } : {}) };
}
function words(value) { return String(value).replace(/([a-z])([A-Z])/g, "$1 $2").replace(/[._-]/g, " ").replace(/^./, c => c.toUpperCase()); }
function display(value) {
  if (value == null) return "Unavailable";
  if (typeof value !== "object") return typeof value === "boolean" ? value ? "Yes" : "No" : String(value);
  if (value.label || value.name || value.title) return value.label || value.name || value.title;
  if (value.value !== undefined) return `${display(value.value)}${value.units ? ` ${value.units}` : ""}`;
  if (Array.isArray(value)) return value.map(display).join(", ");
  return Object.entries(value).filter(([k]) => !["id", "sha256", "digest"].includes(k)).map(([k, v]) => `${words(k)}: ${display(v)}`).join("; ");
}
function entries(value) { return Array.isArray(value) ? value.map(v => [v.id, v]) : Object.entries(value || {}); }
function sourceButton(id, label, owner) { return button(label || id?.label || id?.object || id, () => selectNative(id, owner), "source-link"); }
function valueView(value, owner) {
  const box = el("div");
  if (value == null || typeof value !== "object") { box.append(el("p", display(value), "copy")); return box; }
  if (Array.isArray(value)) { const list = el("ul", null, "data-list"); for (const v of value) { const row = el("li"); row.append(valueView(v, owner)); list.append(row); } box.append(list); return box; }
  if (value.text || value.description) box.append(el("p", value.text || value.description, "copy"));
  const list = el("dl");
  for (const [key, item] of Object.entries(value)) {
    if (["text", "description", "id", "sha256", "digest", "body", "weights", "optimizer", "resource", "media", "actions"].includes(key)) continue;
    const row = el("div", null, "pair"), dd = el("dd"); row.append(el("dt", words(key)));
    if (item?.object) dd.append(sourceButton(item, item.label, owner)); else dd.textContent = display(item);
    row.append(dd); list.append(row);
  } box.append(list); return box;
}
function items(card) { const v = native(card) || {}; return Array.isArray(v.media) ? v.media : v.media?.resource ? [v.media] : v.resource ? [{ ...v, mime: v.mime || v.mimeType }] : []; }
function mediaURL(item, card) {
  if (!item.resource || !item.mime) throw new Error("This representation has no bound media resource.");
  const pin = nativePin({ ...card.handle, ...item, namespace: item.namespace || item.package || card.handle?.namespace });
  return "/media?" + new URLSearchParams({ package: pin.namespace, resource: item.resource, mime: item.mime, revision: pin.revision, token,
    ...(pin.hostView ? { hostView: true } : {}), ...(pin.outputView ? { outputView: true } : {}),
    ...(pin.lease ? { lease: pin.lease } : {}), ...(pin.lease_epoch == null ? {} : { lease_epoch: pin.lease_epoch }), ...(pin.generation == null ? {} : { generation: pin.generation }) });
}
function unavailable(box, message = "The required native content is unavailable in this revision.") { box.append(el("p", message, "unavailable")); }
function palette(card) {
  const box = el("div", null, "palette"), swatches = el("div", null, "swatches");
  const colors = native(card.palette ?? card.native.palette), legend = native(card.legend ?? card.native.legend);
  const colorList = Array.isArray(colors) ? colors : colors?.colors || colors?.entries || [];
  for (const color of colorList) {
    const node = button(color.label || color.name || color.role || "Colour", () => selectFeature(card, color.feature || color.object), "swatch"), sample = el("i");
    const css = color.css || color.hex || (Array.isArray(color.rgba) ? `rgba(${color.rgba.slice(0, 3).join(",")},${color.rgba[3] / 255})` : null);
    if (css && CSS.supports("color", css)) sample.style.setProperty("--swatch", css); node.prepend(sample); swatches.append(node);
  }
  box.append(swatches);
  if (typeof legend === "string") box.append(el("p", legend));
  else if (legend) { const list = el("div", null, "legend"); for (const item of Array.isArray(legend) ? legend : legend.items || []) list.append(button(item.label || item.description || item.feature, () => selectFeature(card, item.feature || item.object))); box.append(list); }
  if (!colorList.length && !legend) box.append(el("p", "Palette and legend are unavailable in this revision."));
  return box;
}
function imageExploration(node, expanded, companion, group, scope) {
  let scale = 1, x = 0, y = 0, anchor = null;
  const paint = () => { const transform = `translate(${x}px,${y}px) scale(${scale})`; node.style.transform = transform; if (companion) companion.style.transform = transform; };
  const receive = view => { scale = view.scale; x = view.x; y = view.y; paint(); };
  if (group) { group.listeners ||= new Set(); group.listeners.add(receive); retain(() => group.listeners.delete(receive), expanded, scope); }
  const update = () => { paint(); if (group) for (const listener of group.listeners) if (listener !== receive) listener({ scale, x, y }); };
  node.onwheel = e => { if (!expanded) return; e.preventDefault(); scale = Math.min(20, Math.max(.25, scale * Math.exp(-e.deltaY * .001))); update(); };
  node.onpointerdown = e => { if (!expanded || e.target.closest?.("[data-feature]")) return; anchor = [e.clientX, e.clientY]; node.setPointerCapture(e.pointerId); };
  node.onpointermove = e => { if (anchor) { x += e.clientX - anchor[0]; y += e.clientY - anchor[1]; anchor = [e.clientX, e.clientY]; update(); } };
  node.onpointerup = node.onpointercancel = () => anchor = null;
}
function nativePaint(value) {
  if (value == null || value === "none") return "none";
  if (typeof value === "string" && /^#?[a-fA-F0-9]{6}([a-fA-F0-9]{2})?$/.test(value)) return value.startsWith("#") ? value : "#" + value;
  if (!Array.isArray(value) || ![3, 4].includes(value.length) || !value.every(n => Number.isFinite(n) && n >= 0 && n <= 255)) throw new Error("This native paint has no supported explicit color representation.");
  const scale = value.some(n => n > 1) ? 255 : 1;
  return `rgba(${value[0] * 255 / scale},${value[1] * 255 / scale},${value[2] * 255 / scale},${value.length === 4 ? value[3] / scale : 1})`;
}
function nativePathData(path) {
  const point = value => {
    if (!Array.isArray(value) || value.length !== 2 || !value.every(Number.isFinite)) throw new Error("Native vector control points must retain their actual two-dimensional coordinates.");
    return value.join(" ");
  };
  if (Array.isArray(path.commands)) return path.commands.map(command => {
    switch (command.op) {
      case "move": case "M": return "M" + point(command.point);
      case "line": case "L": return "L" + point(command.point);
      case "quadratic": case "Q": return "Q" + point(command.control) + " " + point(command.point);
      case "cubic": case "C": return "C" + point(command.control1) + " " + point(command.control2) + " " + point(command.point);
      case "close": case "Z": return "Z";
      default: throw new Error("The retained native path declares an unsupported command.");
    }
  }).join(" ") + (path.closed === true ? " Z" : "");
  const points = path.points || path.polygon;
  if (Array.isArray(points) && points.length) return points.map((p, index) => `${index ? "L" : "M"}${point(p)}`).join(" ") + (path.closed === true ? " Z" : "");
  if (typeof path.d === "string") return path.d;
  return null;
}
function variableStrokeOutline(path) {
  const points = [], radii = [], closed = path.closed === true;
  path.points.forEach((point, index) => {
    const previous = points[points.length - 1], radius = path.widths[index] / 2;
    if (previous && previous[0] === point[0] && previous[1] === point[1]) {
      if (radii[radii.length - 1] !== radius) throw new Error("A zero-length native width jump needs its actual explicit contour.");
      return;
    }
    points.push(point); radii.push(radius);
  });
  if (closed && points.length > 1 && points[0][0] === points[points.length - 1][0] && points[0][1] === points[points.length - 1][1]) {
    if (radii[0] !== radii[radii.length - 1]) throw new Error("A closed native stroke endpoint must retain matching widths.");
    points.pop(); radii.pop();
  }
  const cap = path.linecap || "round", join = path.linejoin || "round", limit = path.miterlimit ?? 4, contours = [], segments = [];
  const polygon = points => {
    if (points.length < 3) return;
    const area = points.reduce((sum, p, index) => { const q = points[(index + 1) % points.length]; return sum + p[0] * q[1] - p[1] * q[0]; }, 0);
    if (!Number.isFinite(area)) throw new Error("Native variable stroke geometry exceeded its finite coordinate domain.");
    if (area === 0) return;
    const ordered = area < 0 ? points.slice().reverse() : points;
    contours.push(ordered.map((p, index) => `${index ? "L" : "M"}${p.join(" ")}`).join(" ") + " Z");
  };
  const circle = (p, r) => { if (r > 0) contours.push(`M${p[0] + r} ${p[1]} A${r} ${r} 0 1 1 ${p[0] - r} ${p[1]} A${r} ${r} 0 1 1 ${p[0] + r} ${p[1]} Z`); };
  const add = (p, v, scale) => [p[0] + v[0] * scale, p[1] + v[1] * scale];
  const cross = (a, b) => a[0] * b[1] - a[1] * b[0];
  for (let index = 0; index < points.length - 1 + Number(closed && points.length > 1); index++) {
    const next = (index + 1) % points.length, a = points[index], b = points[next], dx = b[0] - a[0], dy = b[1] - a[1], length = Math.hypot(dx, dy);
    if (!length) continue;
    const tangent = [dx / length, dy / length], normal = [-tangent[1], tangent[0]], wa = radii[index], wb = radii[next];
    const segment = { index, next, tangent, normal, leftA: add(a, normal, wa), leftB: add(b, normal, wb), rightA: add(a, normal, -wa), rightB: add(b, normal, -wb) };
    segments.push(segment); polygon([segment.leftA, segment.rightA, segment.rightB, segment.leftB]);
  }
  if (!segments.length) {
    if (points.length) {
      const [x, y] = points[0], radius = radii[0];
      if (cap === "round") circle(points[0], radius);
      if (cap === "square") polygon([[x - radius, y - radius], [x + radius, y - radius], [x + radius, y + radius], [x - radius, y + radius]]);
    }
    return contours.join(" ");
  }
  const count = segments.length - Number(!closed);
  for (let index = 0; index < count; index++) {
    const before = segments[index], after = segments[(index + 1) % segments.length], centre = points[before.next];
    if (centre[0] !== points[after.index][0] || centre[1] !== points[after.index][1]) throw new Error("Native stroke joins must share their actual centreline point.");
    const radius = Math.max(radii[before.next], radii[after.index]);
    if (join === "round") { circle(centre, radius); continue; }
    for (const side of ["left", "right"]) {
      const a = before[side + "B"], b = after[side + "A"], u = [a[0] - before[side + "A"][0], a[1] - before[side + "A"][1]], v = [after[side + "B"][0] - b[0], after[side + "B"][1] - b[1]], denominator = cross(u, v);
      if (join === "miter" && denominator !== 0 && radius > 0) {
        const parameter = cross([b[0] - a[0], b[1] - a[1]], v) / denominator, tip = add(a, u, parameter);
        if (tip.every(Number.isFinite) && Math.hypot(tip[0] - centre[0], tip[1] - centre[1]) <= radius * limit) { polygon([centre, a, tip, b]); continue; }
      }
      polygon([centre, a, b]);
    }
  }
  if (!closed) {
    const first = segments[0], last = segments[segments.length - 1], a = points[first.index], b = points[last.next], wa = radii[first.index], wb = radii[last.next];
    if (cap === "round") { circle(a, wa); circle(b, wb); }
    if (cap === "square") {
      polygon([first.leftA, first.rightA, add(first.rightA, first.tangent, -wa), add(first.leftA, first.tangent, -wa)]);
      polygon([last.leftB, add(last.leftB, last.tangent, wb), add(last.rightB, last.tangent, wb), last.rightB]);
    }
  }
  return contours.join(" ");
}
function drawing(card, expanded) {
  const v = card.native, extent = v.extent || [v.width, v.height];
  if (!extent.every(n => Number.isFinite(n) && n > 0) || (!Array.isArray(v.paths) && !Array.isArray(v.regions)) || v.layers?.length) return null;
  const scene = svg("svg", { viewBox: `0 0 ${extent[0]} ${extent[1]}`, role: "img", "aria-label": card.title });
  // This is a bounded viewing projection. Native binary64 source quantities
  // remain untouched; browser SVG and the native rasterizer own their separate
  // rasterization precision, within the same admitted stroke-style domain.
  scene.dataset.renderProjection = JSON.stringify({ renderer: "browser-svg", sourceNumeric: "binary64", sourceUnchanged: true, miterLimitDomain: [1, 1000000] });
  const bindFeature = (node, path) => {
    if (!path.feature) return;
    node.dataset.feature = path.feature; node.setAttribute("tabindex", "0"); node.setAttribute("role", "button");
    node.onclick = e => { e.stopPropagation(); selectFeature(card, path.feature).catch(error); };
    node.onkeydown = e => { if (e.key === "Enter" || e.key === " ") { e.preventDefault(); node.onclick(e); } };
  };
  for (const region of v.regions || []) {
    if (region.included === false || region.visible === false) continue;
    if (region.opacity != null && (!Number.isFinite(region.opacity) || region.opacity < 0 || region.opacity > 1)) throw new Error("Native region opacity is outside its actual alpha domain.");
    const d = nativePathData(region);
    if (!d) throw new Error("The retained native region has no actual boundary construction.");
    if (region.fillRule != null && !["nonzero", "winding", "evenodd"].includes(region.fillRule)) throw new Error("This native region declares an unsupported fill rule.");
    const node = svg("path", { d, fill: nativePaint(region.fill ?? region.color), "fill-rule": region.fillRule === "evenodd" ? "evenodd" : "nonzero", opacity: region.opacity ?? 1 });
    bindFeature(node, region); scene.append(node);
  }
  for (const path of v.paths || []) {
    if (path.included === false || path.visible === false) continue;
    if (path.opacity != null && (!Number.isFinite(path.opacity) || path.opacity < 0 || path.opacity > 1)) throw new Error("Native path opacity is outside its actual alpha domain.");
    if (path.width != null && (!Number.isFinite(path.width) || path.width < 0)) throw new Error("Native stroke width must be a nonnegative finite value.");
    const d = nativePathData(path);
    if (!d) throw new Error("The retained native stroke has no actual path construction.");
    if (path.linecap != null && !["butt", "square", "round"].includes(path.linecap)) throw new Error("This native path declares an unsupported line cap.");
    if (path.linejoin != null && !["bevel", "miter", "round"].includes(path.linejoin)) throw new Error("This native path declares an unsupported line join.");
    if (path.miterlimit != null && (!Number.isFinite(path.miterlimit) || path.miterlimit < 1 || path.miterlimit > 1000000)) throw new Error("This view supports finite native miter limits from 1 to 1,000,000.");
    if (path.fillRule != null && !["nonzero", "winding", "evenodd"].includes(path.fillRule)) throw new Error("This native path declares an unsupported fill rule.");
    const node = svg("g", { opacity: path.opacity ?? 1 }), line = svg("path", { d, fill: nativePaint(path.fill), "fill-rule": path.fillRule === "evenodd" ? "evenodd" : "nonzero", stroke: nativePaint(path.strokeColor ?? path.stroke), "stroke-width": path.width ?? 1, "stroke-linecap": path.linecap || "round", "stroke-linejoin": path.linejoin || "round", "stroke-miterlimit": path.miterlimit ?? 4 });
    if (path.widths != null && (!Array.isArray(path.widths) || !Array.isArray(path.points) || path.widths.length !== path.points.length || path.commands != null)) throw new Error("Variable native stroke widths must correspond to one explicit centreline point construction.");
    if (Array.isArray(path.widths)) {
      if (!path.widths.every(width => Number.isFinite(width) && width >= 0)) throw new Error("Native stroke widths must retain their actual nonnegative values.");
      line.setAttribute("stroke", "none"); node.append(line);
      node.append(svg("path", { d: variableStrokeOutline(path), fill: nativePaint(path.strokeColor ?? path.stroke), "fill-rule": "nonzero" }));
    } else node.append(line);
    bindFeature(node, path);
    scene.append(node);
  } imageExploration(scene, expanded, null, card.viewGroup, card.viewScope); return scene;
}
function regions(card, parent) {
  const v = card.native, extent = v.extent || [v.width, v.height];
  if (!Array.isArray(v.regions) || !extent.every(n => n > 0)) return;
  const overlay = el("div", null, "overlay"), scene = svg("svg", { viewBox: `0 0 ${extent[0]} ${extent[1]}`, preserveAspectRatio: "xMidYMid meet" });
  for (const region of v.regions) {
    const d = nativePathData(region), node = region.bounds?.length === 4 ? svg("rect", { x: region.bounds[0], y: region.bounds[1], width: region.bounds[2], height: region.bounds[3] }) : d || region.path ? svg("path", { d: d || region.path }) : null;
    if (!node) continue; node.dataset.feature = region.feature || region.id; node.setAttribute("fill", "transparent"); node.setAttribute("stroke", "transparent");
    node.onclick = e => { e.stopPropagation(); selectFeature(card, region.feature || region.id).catch(error); };
    node.onpointerenter = () => node.setAttribute("stroke", "#d9c79b"); node.onpointerleave = () => node.setAttribute("stroke", "transparent"); scene.append(node);
  } overlay.append(scene); parent.append(overlay); return overlay;
}
async function illustration(card, expanded) {
  const box = el("div"), media = el("div", null, "media image-viewport"), item = items(card).find(m => m.mime?.startsWith("image/"));
  if (item) { const image = el("img"); image.src = mediaURL(item, card); image.alt = card.title; image.loading = "lazy";
    image.onerror = () => { image.remove(); unavailable(media, "The image resource could not be read from this revision."); };
    media.append(image); const overlay = regions(card, media); imageExploration(image, expanded, overlay, card.viewGroup, card.viewScope); if (!expanded) image.onclick = () => expand(card).catch(error);
    const pin=nativePin(card);
    if(card.native.role==="executable.results"&&item.mime==="image/png"&&!pin.outputView&&!pin.hostView&&pin.namespace===state.file.namespace&&pin.revision===state.file.revision&&["E01","E02"].includes(state.file.profile)){
      try{const capability=await rpc("nativeResultCorrection",{...pin,operation:"prepare",object:card.id});
        if(capability.available){
          box.append(button("Correct a selected region",()=>rasterCorrection(card,item,capability,box,expanded)));
          const byExtent=new Map();
          for(const choice of capability.choices){
            const target=choice.enlargementTarget;
            if(!Array.isArray(target)||target.length!==2||!target.every(Number.isSafeInteger))continue;
            const key=target.join(" × ");
            if(!byExtent.has(key)){const group=el("div",null,"actions");byExtent.set(key,group);box.append(group);}
            const group=byExtent.get(key);
            group.append(button("Enlarge to "+key+" · "+choice.title,()=>retainedEnlargement(card,item,capability,choice,group,box,expanded)));
          }
        }
      }catch(error){box.append(el("p","Correction unavailable: "+error.message,"caption"));}
    }
    if(state.file.profile==="E01"&&card.native.analyticConstruction===true&&!pin.outputView&&!pin.hostView&&pin.namespace===state.file.namespace&&pin.revision===state.file.revision){
      try{const offer=await rpc("nativeStructuralCorrection",{...pin,operation:"prepare",object:card.id});
        if(offer.available)box.append(button("Correct native feature",()=>structuralCorrection(card,item,offer,box,expanded)));
        else if(offer.reason)box.append(el("p",offer.reason,"caption"));
      }catch(problem){box.append(el("p","Native correction unavailable: "+problem.message,"caption"));}
    }
  } else { const scene = drawing(card, expanded); if (scene) media.append(scene);
    else if (card.native.layers?.length) { const image = el("img"), extent = card.native.extent || [card.native.width, card.native.height], width = Math.min(2048, Math.max(1, extent[0])), height = Math.min(2048, Math.max(1, extent[1]));
      if (![width, height].every(Number.isFinite)) throw new Error("Native layered illustration dimensions are absent.");
      image.src = "/frame?" + new URLSearchParams({ ...nativePin(card), object: card.id, width, height, token }); image.alt = card.title;
      image.onerror = () => { image.remove(); unavailable(media, "The retained native layers could not be rendered."); }; media.append(image);
      imageExploration(image, expanded, regions(card, media), card.viewGroup, card.viewScope); if (!expanded) image.onclick = () => expand(card).catch(error);
    } else unavailable(media); }
  box.append(media, palette(card)); return box;
}
async function structuralCorrection(card,item,offer,box,expanded){
  const dialog=el("dialog"),panel=el("div",null,"native-form"),feature=el("select"),alternate=el("select"),producer=el("select"),preview=el("img"),original=el("img"),note=el("p",null,"caption");
  original.src=mediaURL(item,card);original.alt="Original native drawing";preview.alt="Retained alternative";
  for(const [i,row] of offer.features.entries()){const option=el("option",row.label+" · "+row.feature);option.value=i;feature.append(option);}
  for(const [i,row] of offer.actions.entries()){const option=el("option",row.title||row.action);option.value=i;producer.append(option);}
  const chosen=()=>offer.features[Number(feature.value)];
  const selected=()=>chosen().alternatives[Number(alternate.value)];
  const show=()=>{const row=selected();preview.src=mediaURL({resource:row.resource,mime:row.mime},{handle:{namespace:offer.namespace,revision:offer.revision,object:row.object}});note.textContent=row.changedParameterCount+" exclusively bound native changes; other construction state remains protected.";};
  const refresh=()=>{alternate.replaceChildren();for(const [i,row] of chosen().alternatives.entries()){const option=el("option",row.title||row.object);option.value=i;alternate.append(option);}show();};
  feature.onchange=refresh;alternate.onchange=show;refresh();
  const close=()=>{dialog.close();dialog.remove();};
  const apply=button("Correct native feature",async node=>{node.disabled=true;try{
    const choice=offer.actions[Number(producer.value)],result=await rpc("nativeStructuralCorrection",{...nativePin(card),operation:"invoke",object:card.id,feature:chosen().feature,alternate:selected().object,productionObject:choice.object,action:choice.action});
    if(result.protocol!=="asterion.action-task/1"||!result.task?.id||!result.correction)throw Error("No actual durable structural correction admitted.");
    close();const comparison=el("section",null,"operation-result");comparison.append(el("h3","Corrected native construction"));box.append(comparison);await durableTask(result,comparison,card,expanded,true);
  }catch(problem){node.disabled=false;error(problem);}},"primary");
  const images=el("div",null,"comparison");images.append(original,preview);
  panel.append(el("h2","Protected structural correction"),images,el("p","Select an actual feature and an existing compatible native alternative. The owned drawing solver rechecks the combined state."),feature,alternate,producer,note,apply,button("Close",close));
  dialog.append(panel);dialog.addEventListener("cancel",e=>{e.preventDefault();close();});document.body.append(dialog);dialog.showModal();
}
async function retainedEnlargement(card,item,offer,choice,group,box,expanded){
  const pin=nativePin(card),raw=offer.rawBaseline,target=choice.enlargementTarget;
  if(!sameRasterIdentity({...pin,object:card.id},raw)||raw.object!==card.id||raw.resource!==item.resource||raw.resource!==card.native.resource||
    raw.replacement!=="not-authorized"||!sameRasterArtifact(raw,raw))throw Error("The enlargement does not bind this retained original.");
  const cohort=rasterCohortFor(group,raw);
  const dialog=el("dialog"),panel=el("div",null,"native-form"),instruction=el("textarea");
  instruction.value="Reconstruct detail while preserving the original composition and identity.";
  instruction.setAttribute("aria-label","Reconstruction instruction");
  const close=()=>{dialog.close();dialog.remove();};
  const apply=button("Enlarge original",async node=>{
    if(!instruction.value.trim()||cohort.candidates.size>=MAX_WEB_RASTER_ALTERNATIVES){
      instruction.setCustomValidity(!instruction.value.trim()?"Specify a reconstruction.":"This comparison already has six retained alternatives.");
      instruction.reportValidity();return;
    }
    node.disabled=true;
    try{
      const result=await rpc("nativeResultCorrection",{...pin,operation:"invoke",object:card.id,
        productionObject:choice.object,action:choice.action,enlargeTo:target,instruction:instruction.value.trim()});
      const receipt=result.correction;
      if(result.protocol!=="asterion.action-task/1"||!result.task?.id||
        !sameRasterArtifact(raw,exactRasterCorrectionBaseline(receipt))||receipt.scope!=="native-proportional-raster-reconstruction"||
        !target.every((n,i)=>receipt.comparisonGrid.targetExtent[i]===n))throw Error("The task did not bind the exact raw and enlarged extent.");
      close();const comparison=el("section",null,"operation-result");box.append(comparison);
      await durableTask(result,comparison,card,expanded,true,null,cohort);
    }catch(problem){node.disabled=false;error(problem);}
  },"primary");
  instruction.oninput=()=>instruction.setCustomValidity("");
  panel.append(el("h2","Reconstruct at "+target.join(" × ")),el("p","New detail is inferred. The retained original remains the default until independent comparison."),
    instruction,apply,button("Close",()=>{if(!apply.disabled)close();}));
  dialog.addEventListener("cancel",e=>{e.preventDefault();if(!apply.disabled)close();});
  dialog.append(panel);document.body.append(dialog);dialog.showModal();
}
async function rasterCorrection(card,item,capability,box,expanded){
  const pin=nativePin(card),width=capability.width,height=capability.height,resource=card.native.resource;
  if(capability.namespace!==pin.namespace||capability.revision!==pin.revision||capability.object!==card.id||
     !Number.isSafeInteger(width)||width<=0||!Number.isSafeInteger(height)||height<=0||
     typeof resource!=="string"||resource!==item.resource)throw Error("The displayed image does not bind the exact native correction result.");
  const raw=capability.rawBaseline;
  if(!sameRasterArtifact(raw,raw)||raw.replacement!=="not-authorized"||raw.object!==card.id||
     raw.namespace!==pin.namespace||raw.revision!==pin.revision||raw.resource!==resource)
    throw new Error("The native correction did not offer this exact retained original.");
  const cohort=rasterCohortFor(box,raw);
  const dialog=el("dialog"),panel=el("div",null,"card-body"),image=el("img"),stage=el("div",null,"media"),circle=el("div"),
    note=el("p","Reading the retained source image…","caption");
  note.setAttribute("role","status");stage.style.position="relative";stage.style.overflow="hidden";
  image.style.width="100%";image.style.display="block";image.alt=card.title;
  Object.assign(circle.style,{position:"absolute",border:"2px solid currentColor",borderRadius:"50%",pointerEvents:"none",transform:"translate(-50%,-50%)",display:"none"});
  stage.append(image,circle);const radius=el("input"),amount=el("output"),producer=el("select"),instruction=el("textarea");
  radius.type="range";radius.min=1;radius.max=100;radius.value=10;radius.setAttribute("aria-label","Correction radius as percentage of shorter edge");
  producer.setAttribute("aria-label","Enrolled correction producer");
  for(const [index,choice] of capability.choices.entries()){const option=el("option",choice.title||"Image producer");option.value=String(index);producer.append(option);}
  instruction.placeholder="Precise change to the selected region";instruction.setAttribute("aria-label","Requested correction");
  const alphaLabel=el("label"),preserveTransparency=el("input");
  preserveTransparency.type="checkbox";preserveTransparency.checked=true;
  alphaLabel.append(preserveTransparency,document.createTextNode(" Keep original transparency"));
  const alphaSupported=()=>capability.choices[Number(producer.value)]?.supportsPreserveSourceAlpha===true;
  const acquiredFeature=el("input");acquiredFeature.type="text";acquiredFeature.maxLength=128;
  const featureLabel=el("label","Narrow to a named feature (optional)");featureLabel.append(acquiredFeature);
  const featureSupported=()=>capability.choices[Number(producer.value)]?.supportsAcquiredFeature===true;
  const gradeBox=el("fieldset"),gradeSliders=[];
  gradeBox.append(el("legend","Adjust generated paint before compositing"));
  for(const [key,title,minimum,initial] of [["paintPercent","Generated paint (%)",1,100],["gain","Gain",-100,0],
      ["contrast","Contrast",-100,0],["saturation","Saturation",-100,0]]){
    const label=el("label",title+" "),slider=el("input"),display=el("output");
    slider.type="range";slider.min=minimum;slider.max=100;slider.step=1;slider.value=initial;
    slider.oninput=()=>{display.textContent=slider.value;};slider.oninput();
    label.append(slider,display);gradeBox.append(label);gradeSliders.push({key,slider,initial});
  }
  gradeBox.append(button("Reset paint adjustments",()=>{
    for(const {slider,initial} of gradeSliders){slider.value=initial;slider.oninput();}
  }));
  const gradeSupported=()=>capability.choices[Number(producer.value)]?.supportsLocalGrade===true;
  producer.onchange=()=>{alphaLabel.hidden=!alphaSupported();featureLabel.hidden=!featureSupported();gradeBox.hidden=!gradeSupported();};producer.onchange();
  const coordinates=el("div",null,"view-controls"),axis=(label,extent)=>{
    const row=el("label",label),input=el("input");input.type="number";input.min=0;input.max=extent-1;input.step=1;
    row.append(input);coordinates.append(row);return input;
  };
  const column=axis("Image column (px)",width),row=axis("Image row (px)",height);
  let ready=false,busy=false;
  const readPoint=()=>{const x=column.valueAsNumber,y=row.valueAsNumber;
    // Typed indices and pointer picks use the very same native sample centre.
    return ready&&Number.isSafeInteger(x)&&Number.isSafeInteger(y)&&x>=0&&x<width&&y>=0&&y<height?[x+.5,y+.5]:null;
  };
  const readRadius=()=>Math.max(1,Math.min(width,height)*Number(radius.value)/100);
  const update=()=>{amount.textContent=radius.value+"% of shorter edge";const point=readPoint();
    circle.style.display=point?"block":"none";if(!point)return;
    const pixels=readRadius();
    circle.style.left=(point[0]/width*100)+"%";circle.style.top=(point[1]/height*100)+"%";
    circle.style.width=(2*pixels/width*100)+"%";circle.style.height=(2*pixels/height*100)+"%";
  };
  const setPoint=(x,y)=>{column.value=x;row.value=y;update();};
  const center=button("Use image center",()=>{if(ready&&!busy)setPoint(Math.floor(width/2),Math.floor(height/2));});
  coordinates.append(center);column.oninput=row.oninput=radius.oninput=update;
  image.onclick=e=>{if(!ready||busy)return;const rect=image.getBoundingClientRect();if(!rect.width||!rect.height)return;
    setPoint(Math.max(0,Math.min(width-1,Math.floor((e.clientX-rect.left)*width/rect.width))),
      Math.max(0,Math.min(height-1,Math.floor((e.clientY-rect.top)*height/rect.height))));
  };
  const close=()=>{dialog.close();dialog.remove();};
  const apply=button("Correct selected region",async ()=>{
    if(busy||!ready)return;const point=readPoint(),radiusPixels=readRadius(),requested=instruction.value.trim(),choice=capability.choices[Number(producer.value)];
    if(!point||!requested||!choice){note.textContent="Select a valid image column and row, then specify the change.";return;}
    if(cohort.candidates.size>=MAX_WEB_RASTER_ALTERNATIVES){
      note.textContent="This original already has six retained alternatives in the active view. Review those before opening a fresh comparison.";return;
    }
    const feature=featureSupported()?acquiredFeature.value.trim():"";
    const localGrade=gradeSupported()&&gradeSliders.some(({slider,initial})=>slider.valueAsNumber!==initial)
      ?{schema:"asterion.local-raster-grade/1",...Object.fromEntries(gradeSliders.map(({key,slider})=>[key,slider.valueAsNumber]))}:null;
    if(new TextEncoder().encode(feature).length>128){note.textContent="Use a shorter feature name.";return;}
    busy=true;refresh();
    try{const result=await rpc("nativeResultCorrection",{...pin,operation:"invoke",object:card.id,productionObject:choice.object,action:choice.action,
      point,radius:radiusPixels,instruction:requested,...(feature?{acquiredFeature:feature}:{}),...(localGrade?{localGrade}:{}),
      ...(choice.supportsPreserveSourceAlpha===true?{preserveSourceAlpha:preserveTransparency.checked}:{})}),receipt=result.correction;
      if(!exactRasterCorrectionBaseline(receipt)||!sameRasterArtifact(capability.rawBaseline,receipt.rawBaseline)||
         receipt.source!==card.id||receipt.resource!==resource||receipt.point?.length!==2||
         receipt.point[0]!==point[0]||receipt.point[1]!==point[1]||receipt.radius!==radiusPixels||
         (localGrade?(!receipt.localGrade||Object.keys(receipt.localGrade).length!==5||
           Object.entries(localGrade).some(([key,value])=>receipt.localGrade[key]!==value)):receipt.localGrade!==undefined)||
         (feature&&(receipt.localization!=="acquired-feature"||receipt.acquiredFeature!==feature)))
        throw Error("The returned native correction does not bind the selected source and region.");
      const durable=result.protocol==="asterion.action-task/1"&&typeof result.task?.id==="string"&&result.task.id.length>0;
      if(durable!==(choice.execution==="task")||receipt.scope!==(durable?"native-sparse-image-region-correction":"raster-samples"))
        throw new Error("The returned correction does not match the enrolled execution path.");
      close();const comparison=el("section",null,"operation-result");
      box.append(comparison);
      if(durable)await durableTask(result,comparison,card,expanded,true,null,cohort);
      else await operationOutputs(result,comparison,card,expanded,cohort);
    }catch(problem){busy=false;refresh();error(problem);}
  },"primary");
  const refresh=()=>{
    for(const node of [apply,column,row,center,radius,producer,instruction,preserveTransparency,acquiredFeature,gradeBox])node.disabled=!ready||busy;
    update();
  };
  image.onload=()=>{ready=image.naturalWidth===width&&image.naturalHeight===height;
    note.textContent=ready?"Click the source or enter a zero-based column and row.":"The displayed source extent does not match the retained image.";
    refresh();
  };
  image.onerror=()=>{ready=false;note.textContent="The retained source image could not be read.";refresh();};
  const controls=el("div",null,"actions");controls.append(apply,button("Close",()=>{if(!busy)close();}));
  dialog.addEventListener("cancel",e=>{e.preventDefault();if(!busy)close();});
  panel.append(el("h2","Localized raster correction"),stage,note,coordinates,producer,radius,amount,instruction,featureLabel,alphaLabel,gradeBox,
    el("p","The original result remains unchanged. Native protection applies to decoded samples outside the selected region, not an asserted structural identity guarantee.","caption"),controls);
  dialog.append(panel);document.body.append(dialog);refresh();image.src=mediaURL(item,card);dialog.showModal();
}
async function retainedSurfaceCorrection(card, offer, box, expanded) {
  const dialog=el("dialog"),panel=el("div",null,"native-form"),note=el("p","Select actual native components or named face regions.","caption"),
    regionBox=el("div"),sourceBox=el("div"),producer=el("select"),instruction=el("textarea"),mode=el("select"),options=el("div");
  let busy=false;const task={inputs:{}},selected=new Map(),modeRows=[],materialFields=new Map(),edgeEdits=[],edgeBox=el("section",null,"native-form");
  for(const [key,title] of [["geometry","Reference-based surface fit"],["material","Selected component or face material revision"],["refine","Selected face refinement"],["retriangulate","Exact interior-diagonal replacement"]]){
    if(key!=="geometry"&&!offer.requestModes?.includes(key))continue;
    const o=el("option",title);o.value=key;mode.append(o);
  }
  mode.setAttribute("aria-label","Scoped surface correction mode");
  for(const [i,row] of offer.choices.entries()){const o=el("option",row.title||row.action);o.value=i;producer.append(o);}
  producer.setAttribute("aria-label","Enrolled surface producer");instruction.setAttribute("aria-label","Precise requested surface correction");
  instruction.placeholder="Describe the requested scoped change.";
  const numeric=(label,min,max,step)=>{const field=el("input");field.type="number";field.min=min;field.max=max;field.step=step;field.setAttribute("aria-label",label);const row=el("label",label);row.append(field);return [row,field];};
  const refinement=numeric("Maximum inserted vertices",1,Number.MAX_SAFE_INTEGER,1);
  for(const region of offer.regions){
    const row=el("details"),whole=el("input"),wholeLabel=el("label","Whole component"),labels=el("div");whole.type="checkbox";wholeLabel.prepend(whole);
    row.append(el("summary",region.label+" · "+region.triangleCount+" triangles"),wholeLabel,labels);regionBox.append(row);
    const chosen=new Set(),boxes=[];
    const fields=["Base red","Base green","Base blue","Base alpha","Metallic","Roughness"].map(label=>numeric(region.label+" "+label,0,1,"any"));
    const materials=el("div");materials.append(el("p","Leave an entire field group empty to preserve it.","caption"),...fields.map(row=>row[0]));row.append(materials);
    materialFields.set(region.component,fields.map(row=>row[1]));
    const sync=()=>{if(whole.checked&&mode.value!=="retriangulate")selected.set(region.component,null);else if(chosen.size)selected.set(region.component,[...chosen]);else selected.delete(region.component);materials.hidden=mode.value!=="material"||!selected.has(region.component);};
    whole.onchange=()=>{for(const node of boxes)node.disabled=whole.checked&&mode.value!=="retriangulate";sync();};
    for(const entry of region.faceLabels||[]){const node=el("input"),label=el("label",entry.label+" · "+entry.triangleCount+" faces");node.type="checkbox";node.onchange=()=>{if(node.checked)chosen.add(entry.label);else chosen.delete(entry.label);sync();};boxes.push(node);label.prepend(node);labels.append(label);}
    modeRows.push(()=>{whole.disabled=mode.value==="retriangulate";if(whole.disabled)whole.checked=false;for(const node of boxes)node.disabled=whole.checked;sync();});
  }
  const edgeComponent=el("select"),edgeChoice=el("select"),edgeNote=el("p","Select actual face labels, then read the native interior edges.","caption"),edgeList=el("div",null,"native-evidence");
  edgeComponent.setAttribute("aria-label","Native component for diagonal selection");edgeChoice.setAttribute("aria-label","Actual interior edge");
  for(const row of offer.regions){const o=el("option",row.label);o.value=row.component;edgeComponent.append(o);}
  let edgeRows=[],edgeNext=null,edgeContext=null,edgeGeneration=0,edgeController=null;
  const invalidateEdges=()=>{edgeGeneration++;edgeController?.abort();edgeRows=[];edgeChoice.replaceChildren();edgeNext=null;edgeContext=null;};
  const inspectEdge=async(after)=>{const component=edgeComponent.value,labels=selected.get(component);
    if(!Array.isArray(labels)||!labels.length){edgeNote.textContent="Select explicit face labels for this actual component.";return;}
    const snapshot=JSON.stringify([component,labels]);if(after!==0&&snapshot!==edgeContext){edgeNote.textContent="Selection changed. Read the first edge page again.";return;}
    const generation=++edgeGeneration;edgeController?.abort();edgeController=new AbortController();edgeRows=[];edgeChoice.replaceChildren();
    try{const page=await rpc("nativeRetainedSurfaceCorrection",{...nativePin(card),operation:"edges",object:card.id,component,faceLabels:labels,after,limit:32},edgeController.signal);
      if(generation!==edgeGeneration||!dialog.open)return;
      if(page.namespace!==offer.namespace||page.revision!==offer.revision||page.object!==card.id||page.component!==component||JSON.stringify(page.faceLabels)!==JSON.stringify(labels)||!Array.isArray(page.rows))throw Error("Actual native edge source changed.");
      edgeRows=page.rows;edgeNext=page.next;edgeContext=snapshot;
      edgeRows.forEach((row,i)=>{const o=el("option",row.faceLabel+" · vertices "+row.edge.join("–")+" · faces "+row.faceSlots.join(", "));o.value=i;edgeChoice.append(o);});
      edgeNote.textContent=edgeRows.length?"Select an actual oriented interior edge. The native producer will verify exact geometry, UV and protected features.":"No actual interior edge in this page.";
      showEdge();
    }catch(problem){if(problem.name!=="AbortError"&&generation===edgeGeneration)edgeNote.textContent=problem.message;}
  };
  const edgeDetail=el("div",null,"native-evidence");
  const showEdge=()=>{edgeDetail.replaceChildren();const row=edgeRows[Number(edgeChoice.value)];if(row)edgeDetail.append(valueView({nativeEndpoints:row.positions,faceSlots:row.faceSlots,faceLabel:row.faceLabel}));};
  edgeChoice.onchange=showEdge;edgeComponent.onchange=()=>{invalidateEdges();edgeDetail.replaceChildren();};
  const showEdits=()=>edgeList.replaceChildren(...edgeEdits.map((row,i)=>{const entry=el("div",null,"actions");entry.append(el("span",row.component+" / "+row.faceLabel+" / "+row.edge.join("–")),button("Remove",()=>{edgeEdits.splice(i,1);showEdits();}));return entry;}));
  edgeBox.append(el("h3","Actual interior diagonals"),edgeComponent,button("Read actual interior edges",()=>inspectEdge(0)),button("Next edge page",()=>{if(edgeNext!=null)inspectEdge(edgeNext);else edgeNote.textContent="End of actual edge pages.";}),edgeChoice,edgeDetail,
    button("Add selected native edge",()=>{const row=edgeRows[Number(edgeChoice.value)],labels=selected.get(edgeComponent.value);
      if(!row||edgeContext!==JSON.stringify([edgeComponent.value,labels])||!labels?.includes(row.faceLabel)){edgeNote.textContent="Read actual edge incidence for the current selected face labels.";return;}
      if(edgeEdits.some(edit=>edit.component===row.component&&edit.edge[0]===row.edge[0]&&edit.edge[1]===row.edge[1])){edgeNote.textContent="This actual edge is already selected.";return;}
      edgeEdits.push({component:row.component,edge:row.edge,faceLabel:row.faceLabel});showEdits();}),edgeNote,edgeList);
  const sources=()=>{task.inputs={};sourceBox.replaceChildren();if(mode.value==="geometry")sourceBox.append(inputSlot(offer.choices[Number(producer.value)].sourceSlot,card,task));};
  const refresh=()=>{for(const update of modeRows)update();options.replaceChildren();
    if(mode.value==="refine")options.append(refinement[0],el("p","Refines only actual selected faces, transferring native vertex and seam data.","caption"));
    if(mode.value==="retriangulate")options.append(edgeBox);else invalidateEdges();
    note.textContent=mode.value==="geometry"?"Import independent original views; the owned fitter checks shared boundaries and UV seams.":mode.value==="material"?"Choose complete components or exact named faces. The owned producer must retain shared materials, geometry and unselected assignments.":mode.value==="retriangulate"?"Choose exact face labels and actual interior diagonals. The native producer verifies equivalent geometry and protected feature ancestry.":"Choose components or face labels and an explicit insertion bound. The actual enrolled producer must verify the refinement and GLB roundtrip.";
    sources();};
  producer.onchange=sources;mode.onchange=refresh;refresh();
  const close=()=>{invalidateEdges();dialog.close();dialog.remove();};
  const apply=button("Submit selected correction",async node=>{
    if(busy)return;
    const selectedMode=mode.value;
    if(!selected.size||!instruction.value.trim()||selectedMode==="geometry"&&!task.inputs.source?.length){note.textContent="Select actual native regions and describe the requested correction; a fit also needs independent original views.";return;}
    if(sourceBox.querySelector('[aria-busy="true"]')){note.textContent="Complete the selected original imports first.";return;}
    const additional={};
    if(selectedMode==="material"){
      additional.materialEdits=[];
      for(const [component,labels] of selected){
        // Scoped face material revisions preserve unselected assignments.
        const fields=materialFields.get(component),color=fields.slice(0,4).map(v=>v.value),edit={component};
        const unit=value=>value!==""&&Number.isFinite(Number(value))&&Number(value)>=0&&Number(value)<=1;
        if(color.some(v=>v!=="")){if(!color.every(unit)){note.textContent="Enter all four finite RGBA values from zero to one.";return;}edit.baseColor=color.map(Number);}
        for(const [i,key] of [[4,"metallic"],[5,"roughness"]]){if(fields[i].value!==""){if(!unit(fields[i].value)){note.textContent="Material values must be finite and between zero and one.";return;}edit[key]=Number(fields[i].value);}}
        if(Object.keys(edit).length===1){note.textContent="Enter at least one actual material change for each selected component.";return;}
        additional.materialEdits.push(edit);
      }
    }else if(selectedMode==="retriangulate"){
      if(!edgeEdits.length||edgeEdits.some(row=>!Array.isArray(selected.get(row.component))||!selected.get(row.component).includes(row.faceLabel))||[...selected].some(([component,labels])=>!Array.isArray(labels)||labels.some(label=>!edgeEdits.some(row=>row.component===component&&row.faceLabel===label)))){note.textContent="Select at least one actual edge in each exact selected face label.";return;}
      additional.edgeFlips=edgeEdits.map(({component,edge})=>({component,edge}));
    }else if(selectedMode==="refine"){
      const n=Number(refinement[1].value);if(!Number.isSafeInteger(n)||n<=0){note.textContent="Enter a positive bounded inserted-vertex count.";return;}additional.maximumInsertedVertices=n;
    }
    busy=true;node.disabled=true;const choice=offer.choices[Number(producer.value)];
    try{const result=await rpc("nativeRetainedSurfaceCorrection",{...nativePin(card),operation:"invoke",object:card.id,productionObject:choice.object,action:choice.action,mode:selectedMode,
      regions:[...selected].map(([component,faceLabels])=>({component,faceLabels})),sources:selectedMode==="geometry"?task.inputs.source:[],instruction:instruction.value.trim(),...additional});
      if(!result.correction||result.correction.source!==card.id||result.correction.mode!==selectedMode||!result.surfaceCorrectionEvidence)throw new Error("No actual scoped native correction and decoded structure evidence returned.");
      close();const comparison=el("section",null,"operation-result");comparison.append(el("h3","Corrected 3D candidate"),valueView(result.surfaceCorrectionEvidence));box.append(comparison);await operationOutputs(result,comparison,card,expanded);
    }catch(problem){busy=false;node.disabled=false;note.textContent=problem.message;}
  },"primary");
  panel.append(el("h2","Protected native surface correction"),mode,note,regionBox,producer,sourceBox,options,instruction,
    el("p","Requested modes require the actual signed producer. An unsupported or unverified correction cannot be accepted by this view.","caption"),apply,button("Close",()=>{if(!busy)close();}));
  dialog.append(panel);dialog.addEventListener("cancel",e=>{e.preventDefault();if(!busy)close();});document.body.append(dialog);dialog.showModal();
}

// A pointer is a request on the frame that reached the canvas, not
// on controls that may have changed while that frame was in flight.
function meshDisplayedPickRequest(frame, bounds, clientX, clientY) {
  if(!frame||!(bounds.width>0)||!(bounds.height>0)||!Number.isFinite(clientX)||!Number.isFinite(clientY))return null;
  const x=Math.floor((clientX-bounds.left)*frame.width/bounds.width),y=Math.floor((clientY-bounds.top)*frame.height/bounds.height);
  return meshFramePixelRequest(frame,x,y);
}
function meshFramePixelRequest(frame,x,y) {
  if(!frame||!Number.isSafeInteger(x)||!Number.isSafeInteger(y)||x<0||y<0||x>=frame.width||y>=frame.height)return null;
  return {...frame.pin,object:frame.object,address:frame.object,width:frame.width,height:frame.height,...frame.view,x,y};
}
function requireDisplayedMeshPick(hit, request) {
  if(hit.object!==request.object||hit.namespace!==request.namespace||hit.revision!==request.revision||
      hit.viewport?.[0]!==request.width||hit.viewport?.[1]!==request.height||hit.pixel?.[0]!==request.x||hit.pixel?.[1]!==request.y)
    throw Error("The returned surface does not belong to the displayed frame.");
  return hit.selection;
}
function meshMaterialFacts(selection) {
  const material=selection?.materialState;
  if(!material||typeof material.activeLaw!=="string")return [];
  const facts=[["Active law",words(material.activeLaw)]];
  for(const [key,label] of [["slot","Material slot"],["opacityMode","Opacity"],["baseLinearRgba","Linear base RGBA"],
      ["emissiveLinearRgb","Linear emission RGB"],["roughness","Roughness"],["metalness","Metalness"],
      ["dielectricIor","Index of refraction"],["maskCutoff","Mask cutoff"],["doubleSided","Two-sided surface"]]){
    if(material[key]!==null&&material[key]!==undefined)facts.push([label,display(material[key])]);
  }
  for(const [key,label] of [["baseTexture","Base texture"],["normalTexture","Normal texture"],
      ["metallicRoughnessTexture","Metallic–roughness texture"],["occlusionTexture","Occlusion texture"],["emissiveTexture","Emission texture"]]){
    const map=material[key];if(map)facts.push([label,map.width+" × "+map.height+" · UV "+map.uvSet]);
  }
  return facts;
}

async function mesh(card, expanded) {
  const box = el("div"), viewport = el("div", null, "mesh-viewport"), canvas = el("canvas"), controls = el("div", null, "view-controls");
  canvas.setAttribute("aria-label", `${card.title}, arrow keys rotate; plus and minus zoom; Enter inspects the centre pixel`); canvas.tabIndex = 0; viewport.append(canvas);
  const pin=nativePin(card), description=await rpc("sceneDescribe",{...pin,object:card.id,address:card.id});
  const materialPane=el("section",null,"detail-section");materialPane.hidden=true;
  const inspectControls=el("fieldset",null,"view-controls"), inspectStatus=el("p","Waiting for the first native frame.","caption");
  inspectControls.append(el("legend","Inspect a displayed surface pixel"));
  inspectStatus.setAttribute("role","status");
  const coordinates=["Column (X)","Row (Y)"].map(label=>{
    const field=el("label",label+" "), input=el("input");
    input.type="number";input.min="0";input.step="1";input.required=true;
    field.append(input);inspectControls.append(field);return input;
  });
  const inspect=button("Inspect pixel",()=>{
    if(!coordinates.every(input=>input.reportValidity()))return;
    const picked=displayed;
    return pickSurface(picked,meshFramePixelRequest(picked,...coordinates.map(input=>input.valueAsNumber)));
  });
  inspectControls.append(inspect);inspectControls.disabled=true;
  const ctx = canvas.getContext("2d"); let yaw = .25, pitch = .1, zoom = 1, mode = "surface", isolation = [], uvSet = 0, sectionAxis = "y", sectionPosition = .5, animationIndex, time = 0, loopAnimation = true, playing = false, playback = 0, lastTick = 0, request;
  let ticket = 0, pointer = null, moved = false, disposed = false, pending = false, displayed = null, pickTicket = 0, pickRequest = null;
  const camera = () => ({ yaw, pitch, zoom, mode, isolation, uvSet, sectionAxis, sectionPosition, time, loopAnimation, ...(animationIndex == null ? {} : { animation: animationIndex }) });
  const render = async () => { const sequence = ++ticket, width = Math.min(2048, Math.max(320, Math.round(viewport.clientWidth * devicePixelRatio))), height = Math.min(2048, expanded ? Math.round(innerHeight * .7 * devicePixelRatio) : Math.round(width * .86));
    const frame={pin,object:card.id,width,height,view:camera()};
    request?.abort(); request=new AbortController();
    const response=await fetch("/frame?"+new URLSearchParams({...pin,object:card.id,width,height,...frame.view,isolation:JSON.stringify(frame.view.isolation),token}),{signal:request.signal});
    if(!response.ok)throw Error("The native asset viewport is unavailable for this representation.");
    const image=await createImageBitmap(await response.blob());
    try {
      if(!disposed&&sequence===ticket){
        if(image.width!==width||image.height!==height)throw Error("The native viewport returned an unexpected pixel extent.");
        const resized=displayed?.width!==width||displayed?.height!==height;
        canvas.width=width;canvas.height=height;ctx.drawImage(image,0,0);displayed=frame;
        if(resized){
          coordinates.forEach((input,i)=>{
            const extent=i===0?width:height, chosen=input.valueAsNumber;
            input.max=String(extent-1);
            input.value=String(Number.isSafeInteger(chosen)?Math.min(extent-1,Math.max(0,chosen)):Math.floor(extent/2));
          });
          inspectControls.disabled=false;
          inspectStatus.textContent=`Native frame: ${width} × ${height} pixels. Coordinates start at zero.`;
        }
      }
    } finally {image.close();}
  };
  const schedule = () => { if (pending || disposed) return; pending = true; requestAnimationFrame(() => { pending = false; if (!disposed) render().catch(reason => { if (reason.name !== "AbortError") error(reason); }); }); };
  canvas.onpointerdown = e => { pointer = [e.clientX, e.clientY]; moved = false; canvas.setPointerCapture(e.pointerId); };
  canvas.onpointermove = e => { if (!pointer) return; const dx = e.clientX - pointer[0], dy = e.clientY - pointer[1]; moved ||= Math.abs(dx) + Math.abs(dy) > 2; yaw += dx * .009; pitch = Math.max(-1.5, Math.min(1.5, pitch + dy * .009)); pointer = [e.clientX, e.clientY]; schedule(); };
  async function pickSurface(picked,params) {
    if(!params||disposed)return;
    const sequence=++pickTicket;
    pickRequest?.abort();pickRequest=new AbortController();materialPane.hidden=true;
    const signal=pickRequest.signal, current=()=>!disposed&&sequence===pickTicket;
    const pendingSelection={...card.handle};
    state.card=card;state.selection=pendingSelection;selectionCaption();by("context").hidden=true;
    inspectStatus.textContent=`Inspecting column ${params.x}, row ${params.y}…`;
    try{
      const hit=await rpc("scenePick",params,signal);
      if(!current()||state.selection!==pendingSelection)return;
      const selection=requireDisplayedMeshPick(hit,params);
      if(!selection){
        inspectStatus.textContent=`No native surface at column ${params.x}, row ${params.y}.`;
        return;
      }
      const frameTime=picked.view.animation==null?"":" at "+timeLabel(picked.view.time);
      inspectStatus.textContent=(selection.name||"Native component")+
        `, triangle ${selection.triangle}, at column ${params.x}, row ${params.y}${frameTime}.`;
      const materials=meshMaterialFacts(selection);
      if(materials.length){
        const facts=el("dl");
        for(const [label,value] of materials)facts.append(el("dt",label),el("dd",value));
        const frameLabel=picked.view.animation==null?"":" · "+timeLabel(picked.view.time);
        materialPane.replaceChildren(el("h3","Picked material"),
          el("p",(selection.name||"Native component")+" · triangle "+selection.triangle+frameLabel,"caption"),facts);
        materialPane.hidden=false;
      }
      if(hit.feature)await selectFeature(card,hit.feature,{signal,current});
      else{
        state.selection={...card.handle,nativeSelection:selection};
        selectionCaption();await showContext(card,{native:selection,evidence:hit.evidence});
      }
    }catch(reason){if(!disposed&&sequence===pickTicket&&reason.name!=="AbortError"){
      inspectStatus.textContent="Surface inspection failed: "+reason.message;
      error(reason);
    }}
  }
  canvas.onpointerup=e=>{
    pointer=null;if(moved||disposed)return;
    const picked=displayed;
    void pickSurface(picked,meshDisplayedPickRequest(picked,canvas.getBoundingClientRect(),e.clientX,e.clientY));
  };
  canvas.onpointercancel = () => pointer = null;
  canvas.onwheel = e => { e.preventDefault(); zoom = Math.min(20, Math.max(.1, zoom * Math.exp(-e.deltaY * .001))); schedule(); };
  canvas.onkeydown = e => {
    if (e.altKey||e.ctrlKey||e.metaKey) return;
    if (e.key === "ArrowLeft") yaw -= .1;
    else if (e.key === "ArrowRight") yaw += .1;
    else if (e.key === "ArrowUp") pitch = Math.max(-1.55,pitch-.1);
    else if (e.key === "ArrowDown") pitch = Math.min(1.55,pitch+.1);
    else if (e.key === "+"||e.key === "=") zoom=Math.min(20,zoom*1.15);
    else if (e.key === "-") zoom=Math.max(.1,zoom/1.15);
    else if(e.key==="Enter"){
      e.preventDefault();
      const picked=displayed;
      if(picked&&!e.repeat)void pickSurface(picked,meshFramePixelRequest(picked,Math.floor(picked.width/2),Math.floor(picked.height/2)));
      return;
    }else return;
    e.preventDefault();schedule();
  };
  const chooser = el("select"); chooser.setAttribute("aria-label", "Asset view"); for (const value of description.viewerModes || card.native.viewModes || ["surface"]) { const option = el("option", words(value)); option.value = value; chooser.append(option); }
  const sliceControls = el("div", null, "view-controls"), axis = el("select"), depth = el("input"); axis.setAttribute("aria-label", "Section axis"); depth.setAttribute("aria-label", "Section position");
  for (const value of ["x", "y", "z"]) { const option = el("option", value.toUpperCase()); option.value = value; axis.append(option); } axis.value = "y"; depth.type = "range"; depth.min = 0; depth.max = 1; depth.step = .001; depth.value = .5;
  axis.onchange = () => { sectionAxis = axis.value; schedule(); }; depth.oninput = () => { sectionPosition = Number(depth.value); schedule(); }; sliceControls.append(axis, depth); sliceControls.hidden = true;
  const uv = el("select"); uv.setAttribute("aria-label", "Authored UV set"); const uvSets = [...new Set((description.components || []).flatMap(component => component.uvSets || []))].sort((a, b) => a - b);
  for (const value of uvSets) { const option = el("option", `UV ${value}`); option.value = value; uv.append(option); } uv.onchange = () => { uvSet = Number(uv.value); schedule(); }; uv.hidden = true;
  chooser.onchange = () => { mode = chooser.value; sliceControls.hidden = mode !== "cross-section"; uv.hidden = mode !== "uv"; schedule(); }; controls.append(chooser, uv);
  const isolate = el("select"); isolate.setAttribute("aria-label", "Isolate native component"); isolate.append(el("option", "Whole asset")); isolate.firstChild.value = "";
  for (const component of description.components || []) { const option = el("option", component.label || component.name || String(component.node)); option.value = JSON.stringify(component.id); isolate.append(option); }
  isolate.onchange = () => { isolation = isolate.value ? [JSON.parse(isolate.value)] : []; schedule(); }; controls.append(isolate, button("Reset view", () => { yaw = .25; pitch = .1; zoom = 1; isolation = []; isolate.value = ""; schedule(); }));
  box.append(viewport, controls, sliceControls, inspectControls, inspectStatus, materialPane);
  const clips = description.animation?.clips || [];
  if (clips.length) { const timeline = el("div", null, "timeline"), clipPicker = el("select"), seek = el("input"), clock = el("output"), looping = el("input"), label = el("label", "Loop");
    clipPicker.setAttribute("aria-label", "Authored animation"); seek.setAttribute("aria-label", "Native animation time"); seek.type = "range"; seek.step = "any"; looping.type = "checkbox"; looping.checked = true; label.prepend(looping);
    for (const clip of clips) { const option = el("option", clip.name || `Animation ${clip.index + 1}`); option.value = clip.index; clipPicker.append(option); }
    const setClip = () => { const clip = clips.find(clip => clip.index === Number(clipPicker.value)); animationIndex = clip.index; time = clip.start; seek.min = clip.start; seek.max = clip.end; seek.value = time; clock.textContent = timeLabel(time); schedule(); };
    const tick = now => { if (disposed || !playing) return; const duration = Number(seek.max) - Number(seek.min); time += (now - lastTick) / 1000; lastTick = now;
      if (time > Number(seek.max)) { if (loopAnimation && duration > 0) time = Number(seek.min) + (time - Number(seek.min)) % duration; else { time = Number(seek.max); playing = false; play.textContent = "Play"; } }
      seek.value = time; clock.textContent = timeLabel(time); schedule(); playback = requestAnimationFrame(tick); };
    const play = button("Play", node => { playing = !playing; node.textContent = playing ? "Pause" : "Play"; cancelAnimationFrame(playback); if (playing) { lastTick = performance.now(); playback = requestAnimationFrame(tick); } });
    looping.onchange = () => { loopAnimation = looping.checked; schedule(); }; clipPicker.onchange = setClip; seek.oninput = () => { time = Number(seek.value); clock.textContent = timeLabel(time); state.selection = { ...card.handle, animation: animationIndex, time }; selectionCaption(); schedule(); };
    timeline.append(clipPicker, play, seek, clock, label); box.append(timeline); setClip(); }
  if(state.file.profile==="E03"&&card.native.role==="executable.results"&&!pin.outputView&&!pin.hostView&&pin.namespace===state.file.namespace&&pin.revision===state.file.revision){
    try{const offer=await rpc("nativeRetainedSurfaceCorrection",{...pin,operation:"prepare",object:card.id});
      if(offer.namespace===pin.namespace&&offer.revision===pin.revision&&offer.object===card.id&&offer.construction&&
          Array.isArray(offer.regions)&&offer.regions.length){
        const panel=el("details",null,"native-details"),select=el("select"),facts=el("div",null,"detail-section");
        select.setAttribute("aria-label","Inspect native surface component");
        for(const row of offer.regions){
          const option=el("option",(row.label||row.component)+" · "+row.component);option.value=row.component;select.append(option);
        }
        let controller=null,read=0;
        const show=async()=>{
          controller?.abort();const version=++read,key=select.value;
          if(!panel.open||disposed)return;
          controller=new AbortController();facts.replaceChildren(el("p","Reading the retained construction…","caption"));
          try{
            const data=await rpc("nativeRetainedSurfaceCorrection",{...pin,operation:"inspect-component",object:card.id,
              construction:offer.construction,component:key},controller.signal);
            if(disposed||version!==read)return;
            if(data.namespace!==pin.namespace||data.revision!==pin.revision||data.object!==card.id||
                data.construction!==offer.construction||data.component!==key||!Array.isArray(data.facts)||
                data.facts.length>16||!data.facts.every(line=>typeof line==="string"&&line.length<=768))
              throw Error("The inspected component or source changed.");
            facts.replaceChildren(...data.facts.map(line=>el("p",line,"copy")));
          }catch(reason){if(!disposed&&version===read&&reason.name!=="AbortError")facts.replaceChildren(el("p",reason.message,"caption"));}
        };
        panel.append(el("summary","Component sources and constraints"),select,facts);box.append(panel);
        panel.ontoggle=show;select.onchange=show;retain(()=>{read++;controller?.abort();},expanded,card.viewScope);
      }
      if(offer.available)box.append(button("Correct selected native surface",()=>retainedSurfaceCorrection(card,offer,box,expanded)));
    }catch(problem){box.append(el("p","Surface correction unavailable: "+problem.message,"caption"));}
  }
  const observer = new ResizeObserver(schedule); observer.observe(viewport);
  retain(() => { disposed = true; ticket++; pickTicket++; request?.abort(); pickRequest?.abort(); cancelAnimationFrame(playback); observer.disconnect(); }, expanded, card.viewScope); requestAnimationFrame(schedule); return box;
}
function timeLabel(value) { return `${Math.floor(value / 60)}:${(value % 60).toFixed(2).padStart(5, "0")}`; }
let audioContext;
function waveform(canvas, samples, position) {
  const w = canvas.width = Math.max(300, canvas.clientWidth * devicePixelRatio), h = canvas.height = 110 * devicePixelRatio, c = canvas.getContext("2d"); c.clearRect(0, 0, w, h); c.strokeStyle = "#b7c8c0"; c.lineWidth = devicePixelRatio; c.beginPath();
  for (let x = 0; x < w; x++) { const start = Math.floor(x * samples.length / w), end = Math.max(start + 1, Math.floor((x + 1) * samples.length / w)); let lo = 1, hi = -1;
    for (let i = start; i < Math.min(end, samples.length); i++) { lo = Math.min(lo, samples[i]); hi = Math.max(hi, samples[i]); } c.moveTo(x, h / 2 - hi * h * .42); c.lineTo(x, h / 2 - lo * h * .42); } c.stroke();
  if (position != null) { c.strokeStyle = "#d9c79b"; c.beginPath(); c.moveTo(position * w, 0); c.lineTo(position * w, h); c.stroke(); }
}
function nativeWaveform(canvas, rows, total, position) {
  const width = canvas.width = Math.max(300, canvas.clientWidth * devicePixelRatio), height = canvas.height = 110 * devicePixelRatio, c = canvas.getContext("2d");
  c.clearRect(0, 0, width, height); c.strokeStyle = "#b7c8c0"; c.lineWidth = devicePixelRatio; c.beginPath();
  for (const row of rows) { const minimum = row.channels.reduce((value, channel) => Math.min(value, channel.min), 1), maximum = row.channels.reduce((value, channel) => Math.max(value, channel.max), -1), x = (row.index + .5) / total * width;
    c.moveTo(x, height / 2 - maximum * height * .42); c.lineTo(x, height / 2 - minimum * height * .42); }
  c.stroke(); if (position != null) { c.strokeStyle = "#d9c79b"; c.beginPath(); c.moveTo(position * width, 0); c.lineTo(position * width, height); c.stroke(); }
}
function nativeQuantity(value) {
  if (typeof value === "number" && Number.isFinite(value)) return value;
  if (Array.isArray(value) && value.length === 2 && value.every(Number.isSafeInteger) && value[1] > 0) return value[0] / value[1];
  if (value && Number.isSafeInteger(value.numerator) && Number.isSafeInteger(value.denominator) && value.denominator > 0) return value.numerator / value.denominator;
  throw new Error("This selection has no finite explicit native clock coordinate.");
}
function musicalClock(score, declared) {
  const events = score.events || score.notes || [], ticks = events.length && events.every(event => event.startTick !== undefined && event.durationTicks !== undefined);
  if (!ticks) return { toSeconds: nativeQuantity, fromSeconds: nativeQuantity };
  const resolution = declared?.ticksPerBeat ?? score.ticksPerBeat;
  if (!Number.isSafeInteger(resolution) || resolution <= 0) return null;
  if (declared?.tempoBeatsPerMinute !== undefined) { const tempo = nativeQuantity(declared.tempoBeatsPerMinute); if (tempo <= 0) throw new Error("The native tempo must be positive.");
    return { toSeconds: value => nativeQuantity(value) * 60 / (tempo * resolution), fromSeconds: value => value * tempo * resolution / 60 }; }
  if (declared?.tempoSegments?.length) { const segments = []; let elapsed = 0, expectedTick = 0;
    for (const segment of declared.tempoSegments) { const start = nativeQuantity(segment.startTick), end = nativeQuantity(segment.endTick), tempo = nativeQuantity(segment.tempoBeatsPerMinute);
      if (start !== expectedTick || end <= start || tempo <= 0) throw new Error("The authored tempo map has a gap, overlap or invalid native interval.");
      const duration = (end - start) * 60 / (tempo * resolution); segments.push({ start, end, tempo, seconds: elapsed, endSeconds: elapsed + duration }); elapsed += duration; expectedTick = end; }
    return { toSeconds: value => { const tick = nativeQuantity(value), segment = segments.find(row => tick >= row.start && tick <= row.end); if (!segment) throw new Error("This event is outside the actual score/audio clock correspondence."); return segment.seconds + (tick - segment.start) * 60 / (segment.tempo * resolution); },
      fromSeconds: value => { const segment = segments.find(row => value >= row.seconds && value <= row.endSeconds); return segment ? segment.start + (value - segment.seconds) * segment.tempo * resolution / 60 : null; } };
  }
  return null;
}
function scoreView(score, selected) {
  const canvas = el("canvas", null, "score"), events = score.events || score.notes || []; if (!events.length) return el("p", "No aligned score is present.", "copy");
  const quantity = nativeQuantity;
  const ticks = events.every(event => event.startTick !== undefined && event.durationTicks !== undefined),
    timed = events.map((event, index) => ({ event, index, start: quantity(ticks ? event.startTick : event.start ?? event.onset), duration: quantity(ticks ? event.durationTicks : event.duration) }));
  if (timed.some(row => row.start < 0 || row.duration <= 0)) throw new Error("This native score contains an invalid event interval.");
  const nativePitch = events.some(event => Number.isFinite(event.pitch)), frequencyPitch = !nativePitch && events.some(event => Number.isFinite(event.frequency_hz) && event.frequency_hz > 0),
    pitchOf = event => nativePitch ? Number.isFinite(event.pitch) ? event.pitch : null : frequencyPitch && Number.isFinite(event.frequency_hz) && event.frequency_hz > 0 ? Math.log2(event.frequency_hz) : null,
    pitched = events.map(pitchOf).filter(value => value !== null), low = pitched.reduce((a, b) => Math.min(a, b), Infinity), high = pitched.reduce((a, b) => Math.max(a, b), -Infinity),
    unpitched = [...new Set(events.filter(event => pitchOf(event) === null).map(event => event.role || event.source || event.kind))],
    end = timed.reduce((end, row) => Math.max(end, row.start + row.duration), 0), rectangles = [], c = canvas.getContext("2d");
  canvas.width = 1200; canvas.height = 280 + 18 * unpitched.length; canvas.tabIndex = 0;
  canvas.setAttribute("role", "img"); canvas.setAttribute("aria-label", `Actual native score, ${events.length} events, ${ticks ? "ticks" : "seconds"}. Use arrow keys to select events.`);
  let active = -1, playhead = null;
  const roles = [...new Set(events.map(event => event.role || event.source || event.kind))], colors = ["#d9c79b", "#8ab2b8", "#a4bca1", "#c2a8c9", "#d2a893", "#a8b8d5"];
  for (const row of timed) { const pitch = pitchOf(row.event), x = row.start / end * 1110 + 70, w = row.duration / end * 1110,
      y = pitch === null ? 244 + unpitched.indexOf(row.event.role || row.event.source || row.event.kind) * 18 : 210 - (pitch - low) / Math.max(Number.EPSILON, high - low) * 170;
    rectangles.push({ ...row, x, y, width: Math.max(2, w - 1), height: 7 }); }
  const paint = () => { c.clearRect(0, 0, canvas.width, canvas.height); c.font = "12px system-ui"; c.fillStyle = "#b7b7c8";
    c.fillText(ticks ? "Native ticks" : "Seconds", 70, 18); c.fillText(end.toPrecision(6), 1110, 18);
    if (pitched.length) { c.fillText(frequencyPitch ? `${(2 ** high).toPrecision(4)} Hz` : high.toPrecision(4), 4, 45); c.fillText(frequencyPitch ? `${(2 ** low).toPrecision(4)} Hz` : low.toPrecision(4), 4, 214); }
    for (const [index, role] of unpitched.entries()) c.fillText(String(role || "Unpitched"), 4, 251 + index * 18);
    for (const row of rectangles) { c.fillStyle = row.index === active ? "#fff0c8" : colors[roles.indexOf(row.event.role || row.event.source || row.event.kind) % colors.length]; c.fillRect(row.x, row.y, row.width, row.height); }
    if (playhead !== null && playhead >= 0 && playhead <= end) { const x = 70 + playhead / end * 1110; c.strokeStyle = "#f6ead0"; c.lineWidth = 2; c.beginPath(); c.moveTo(x, 26); c.lineTo(x, canvas.height - 12); c.stroke(); } };
  const choose = row => { active = row.index; paint(); selected(row.event, row.index); };
  canvas.onclick = event => { const bounds = canvas.getBoundingClientRect(), x = (event.clientX - bounds.left) / bounds.width * canvas.width, y = (event.clientY - bounds.top) / bounds.height * canvas.height,
      hit = rectangles.find(row => x >= row.x && x <= row.x + row.width && y >= row.y - 5 && y <= row.y + row.height + 5); if (hit) choose(hit); };
  canvas.onkeydown = event => { if (!["ArrowLeft", "ArrowRight", "Home", "End", "Enter"].includes(event.key)) return; event.preventDefault();
    const index = event.key === "Home" ? 0 : event.key === "End" ? rectangles.length - 1 : event.key === "ArrowLeft" ? Math.max(0, active - 1) : event.key === "ArrowRight" ? Math.min(rectangles.length - 1, active + 1) : Math.max(0, active); choose(rectangles[index]); };
  canvas.setPlayhead = value => { playhead = Number.isFinite(value) ? value : null; paint(); };
  paint(); return canvas;
}
async function retainedAudioCorrection(card, unit, container, expanded, event=null,revisionMode=false){
  const pin=nativePin(card);if(pin.outputView||pin.hostView||pin.namespace!==state.file.namespace||pin.revision!==state.file.revision)return;
  const result=await rpc("nativeAudioCorrection",{...pin,object:card.id,operation:"prepare",...(unit==null?{}:{unit}),...(event==null?{}:{event}),...(revisionMode?{revisionMode:true}:{})});
  container.replaceChildren();if(!result.choices?.length){container.append(el("p",result.reason||"No applicable native correction is enrolled for this exact retained selection.","caption"));return;}
  for(const d of result.choices){
    const panel=el("section",null,"detail-section"),parameters={...(d.inputDefaults||{})},fixed=d.fixedInputs||{};
    const fields=taskParameters((d.parameterControls||[]).filter(field=>!Object.hasOwn(fixed,field.id)),parameters);
    panel.append(el("h4",d.title||"Native audio correction"),fields);
    if(d.audioRevision){
      const audition=el("div",null,"audio-revision-audition"),listen=el("audio");
      listen.controls=true;listen.preload="none";
      const update=()=>{
        const option=d.audioRevision.alternates.find(row=>JSON.stringify(row.value)===JSON.stringify(parameters.revisionCandidate));
        listen.pause();listen.removeAttribute("src");
        if(option?.resource&&option.mime){listen.src=mediaURL({resource:option.resource,mime:option.mime},{handle:option.value});listen.hidden=false;}else listen.hidden=true;
      };
      fields.addEventListener("change",update);update();audition.append(el("p","Audition selected actual alternate","caption"),listen);panel.append(audition);
      retain(()=>{listen.pause();listen.removeAttribute("src");},expanded,card.viewScope);
    }
    panel.append(button("Apply correction",async node=>{validateTaskFields(panel);node.disabled=true;try{
      const inputs={...parameters,...fixed};
      const bound=Object.fromEntries(Object.keys(d.contract?.inputs||{}).filter(key=>Object.hasOwn(inputs,key)).map(key=>[key,inputs[key]]));
      const corrected=await rpc("derivativeAction",{namespace:d.namespace,revision:d.revision,expected:d.revision,operation:"invoke",object:d.object,action:d.action,inputs:bound,selection:d.selection});
      const outputs=el("div",null,"operation-result");panel.append(outputs);
      if(!await operationOutputs(corrected,outputs,card,expanded))throw new Error("The native correction returned no retained result.");
    }finally{node.disabled=false;}},"primary"));container.append(panel);
  }
}
async function audioView(card, expanded) {
  const box = el("div"), media = [], stemMedia = [];
  let audible = items(card).filter(m => m.mime?.startsWith("audio/"));
  if (!audible.length && card.native.samples?.length && card.native.exports?.some(item => item.format === "wav")) {
    const projection = await rpc("nativeExport", { ...nativePin(card), object: card.id, format: "wav" });
    if (projection.resource && projection.mime) audible = [projection];
  }
  for (const item of audible) {
    const node = el("audio"); node.controls = true; node.preload = "metadata"; node.src = mediaURL(item, card); media.push(node);
    const wrap = el("div", null, "media"); wrap.append(node); if (item.attribution || item.label) wrap.append(el("p", item.attribution || item.label, "caption")); box.append(wrap);
    const analysis = el("div", null, "audio-analysis"), wave = el("canvas"), spectrum = el("canvas");
    wave.setAttribute("aria-label", "Actual waveform"); spectrum.setAttribute("aria-label", "Playing spectrum"); analysis.append(wave, spectrum); box.append(analysis);
    const pcm = ["audio/wav", "audio/x-wav", "audio/wave"].includes(item.mime),
      pin = nativePin({ ...card.handle, ...item, namespace: item.namespace || item.package || card.handle?.namespace }),
      sourceObject = item.previewObject || card.id;
    let samples, analyser, source, raf = 0, disposed = false, decodedBytes = 0, wavePage = null, waveRequest = null, waveTicket = 0, inspectEnabled = false;
    const controller = new AbortController(), windowLabel = el("p", null, "caption"), binLabel = el("label","Inspected waveform bin"), bin = el("input"), binStats = el("output");
    windowLabel.setAttribute("role","status");binStats.setAttribute("aria-live","polite");bin.type="range";bin.min=0;bin.step=1;binLabel.append(bin);
    const geometry = () => Number.isFinite(node.duration)&&node.duration>0;
    const describeBin = () => {
      const row=wavePage?.rows[Number(bin.value)];
      if(!row){binStats.textContent="";return;}
      const actual=row.channels.map((channel,i)=>"Channel "+(i+1)+": min "+channel.min+", max "+channel.max+", RMS "+channel.rms).join("; ");
      binStats.textContent="Samples "+row.startFrame+"–"+(row.endFrame-1)+" at "+wavePage.rate+" Hz. "+actual;
      bin.setAttribute("aria-valuetext",timeLabel(row.startFrame/wavePage.rate)+" · sample "+row.startFrame);
    };
    const seekAt = seconds => {
      if(!geometry())return;
      node.pause();node.currentTime=Math.max(0,Math.min(node.duration,seconds));
      state.selection={...card.handle,time:node.currentTime};selectionCaption();
    };
    const seekBin = index => {
      const entry=wavePage?.rows[index];if(!entry)return;
      bin.value=index;describeBin();seekAt(entry.startFrame/wavePage.rate);
    };
    const jump = button("Seek to inspected sample interval",()=>seekBin(Number(bin.value)));
    const controls = el("div",null,"view-controls");
    const enabled = () => {
      const admitted=!!wavePage&&!waveRequest;
      bin.disabled=jump.disabled=!admitted;binLabel.hidden=jump.hidden=!admitted;
      readWave.disabled=!geometry();
    };
    bin.oninput=describeBin;
    const loadNativeWaveform = async () => {
      if(disposed||!geometry()||!pcm||!inspectEnabled)return;
      const duration=node.duration,position=Math.min(node.currentTime,Math.max(0,duration-1e-6)),
        startSeconds=Math.floor(position/30)*30,endSeconds=Math.min(duration,startSeconds+30);
      if(wavePage?.requestedStart===startSeconds||waveRequest?.start===startSeconds)return;
      waveRequest?.controller.abort(); const own={start:startSeconds,controller:new AbortController()},ticket=++waveTicket;waveRequest=own;
      wavePage=null;wave.hidden=true;binStats.textContent="";windowLabel.textContent="Reading actual source PCM samples…";enabled();
      const bins=Math.min(4096,Math.max(128,Math.round(analysis.clientWidth*devicePixelRatio/2))),rows=[];
      let cursor=0,total=null,rate=null,channels=null,first=null,last=null,nextFrame=null;
      try{
        for(;;){
          const page=await rpc("mediaWaveform",{...pin,object:sourceObject,startSeconds,...(endSeconds<duration?{endSeconds}:{}),bins,startBin:cursor},own.controller.signal);
          if(disposed||ticket!==waveTicket)return;
          const {sampleRate,range}=page;
          if(page.revision!==pin.revision||page.object!==sourceObject||page.resource!==item.resource||
             !Number.isSafeInteger(sampleRate)||sampleRate<8000||sampleRate>384000||
             !Number.isSafeInteger(page.channels)||page.channels<1||page.channels>8||
             !Number.isSafeInteger(page.totalBins)||page.totalBins<1||page.totalBins>bins||
             !Number.isSafeInteger(range?.startFrame)||!Number.isSafeInteger(range?.endFrame)||
             range.startFrame!==startSeconds*sampleRate||range.endFrame<=range.startFrame||
             endSeconds<duration&&range.endFrame!==endSeconds*sampleRate||!Array.isArray(page.bins)||!page.bins.length||
             page.bins.length>page.totalBins-cursor)throw Error("The native waveform did not match the retained source sample window.");
          if(total===null){total=page.totalBins;rate=sampleRate;channels=page.channels;first=range.startFrame;last=range.endFrame;nextFrame=first;}
          else if(total!==page.totalBins||rate!==sampleRate||channels!==page.channels||first!==range.startFrame||last!==range.endFrame)
            throw Error("The pinned waveform changed between pages.");
          for(const row of page.bins){
            if(row.index!==rows.length||row.startFrame!==nextFrame||!Number.isSafeInteger(row.endFrame)||row.endFrame<=nextFrame||row.endFrame>last||
               !Array.isArray(row.channels)||row.channels.length!==channels||
               row.channels.some(c=>![c.min,c.max,c.rms].every(Number.isFinite)||c.min>c.max||c.rms<0))
              throw Error("Invalid native waveform bin or sample statistics.");
            rows.push(row);nextFrame=row.endFrame;
          }
          if(page.nextBin==null)break;
          if(page.nextBin!==rows.length||page.nextBin<=cursor||page.nextBin>=total)throw Error("The waveform cursor did not advance exactly.");
          cursor=page.nextBin;
        }
        if(rows.length!==total||nextFrame!==last)throw Error("The exact source waveform window is incomplete.");
        const start=first/rate,end=last/rate;
        wavePage={requestedStart:startSeconds,start,end,rows,total,rate};wave.hidden=false;
        nativeWaveform(wave,rows,total,(node.currentTime-start)/(end-start));
        bin.max=total-1;bin.value=Math.max(0,rows.findIndex(row=>node.currentTime*rate>=row.startFrame&&node.currentTime*rate<row.endFrame));
        describeBin();windowLabel.textContent=`${timeLabel(start)}–${timeLabel(end)} · Source waveform`;
      }catch(problem){
        if(!disposed&&ticket===waveTicket&&problem.name!=="AbortError")windowLabel.textContent=problem.message;
      }finally{if(waveRequest===own){waveRequest=null;if(!disposed)enabled();}}
    };
    const readWave=button("Read source waveform without playing",async()=>{inspectEnabled=true;await loadNativeWaveform();});
    if(pcm){controls.append(readWave,binLabel,jump,binStats);analysis.append(controls);node.addEventListener("loadedmetadata",enabled);node.addEventListener("durationchange",enabled);enabled();}
    analysis.append(windowLabel);
    const draw = () => { if (disposed || !analyser) return; const bins = new Uint8Array(analyser.frequencyBinCount); analyser.getByteFrequencyData(bins);
      const w = spectrum.width = Math.max(300, spectrum.clientWidth * devicePixelRatio), h = spectrum.height = 110 * devicePixelRatio, c = spectrum.getContext("2d"); c.clearRect(0, 0, w, h); c.fillStyle = "#8ab2b8";
      for (let x = 0; x < w; x += 3) { const bin = Math.min(bins.length - 1, Math.floor(Math.exp(x / w * Math.log(bins.length)) - 1)), a = bins[bin] / 255; c.fillRect(x, h * (1 - a), 2, h * a); } if (!node.paused) raf = requestAnimationFrame(draw); };
    node.addEventListener("play", async () => { try { audioContext ||= new (window.AudioContext || window.webkitAudioContext)(); await audioContext.resume(); if (disposed) return;
      if (!analyser) { analyser = audioContext.createAnalyser(); analyser.fftSize = 2048; source = audioContext.createMediaElementSource(node); source.connect(analyser); analyser.connect(audioContext.destination); }
      if (pcm) { inspectEnabled=true;await loadNativeWaveform(); }
      else if (!samples && !decodedBytes) { const maximum = card.native.analysisByteBudget || 32 * 1024 * 1024, size = item.bytes || item.size;
        if (Number.isFinite(size) && size <= maximum) { const response = await fetch(node.src, { signal: controller.signal }); if (!response.ok) throw new Error("Audio samples are unavailable.");
          const declared = Number(response.headers.get("Content-Length")); if (!Number.isFinite(declared) || declared <= 0 || declared > maximum) throw new Error("The waveform projection exceeds this view's declared memory allowance.");
          const chunks = [], reader = response.body.getReader(); let total = 0;
          for (;;) { const { value, done } = await reader.read(); if (done) break; total += value.byteLength; if (total > maximum) { await reader.cancel(); throw new Error("The waveform resource exceeds its declared extent."); } chunks.push(value); }
          const bytes = new Uint8Array(total); let offset = 0; for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
          decodedBytes = total; const buffer = await audioContext.decodeAudioData(bytes.buffer); if (!disposed) { samples = buffer.getChannelData(0); waveform(wave, samples); }
        } else { decodedBytes = -1; wave.hidden = true; }
      } draw(); } catch (reason) { if (reason.name !== "AbortError") error(reason); } });
    node.addEventListener("timeupdate",()=>{
      if(wavePage){
        nativeWaveform(wave,wavePage.rows,wavePage.total,(node.currentTime-wavePage.start)/(wavePage.end-wavePage.start));
        if(node.currentTime<wavePage.start||node.currentTime>=wavePage.end)loadNativeWaveform();
      }else if(samples&&geometry())waveform(wave,samples,node.currentTime/node.duration);
    });
    wave.onclick=e=>{
      if(!geometry())return;
      const rect=wave.getBoundingClientRect();if(!rect.width)return;
      const fraction=Math.max(0,Math.min(1,(e.clientX-rect.left)/rect.width));
      if(wavePage)seekBin(Math.min(wavePage.total-1,Math.floor(fraction*wavePage.total)));
      else if(!pcm&&samples)seekAt(fraction*node.duration);
    };
    retain(() => { disposed = true; controller.abort(); waveRequest?.controller.abort(); cancelAnimationFrame(raf); node.pause(); source?.disconnect(); analyser?.disconnect(); samples = null; wavePage = null; }, expanded, card.viewScope);
  }
  if (!media.length) unavailable(box, "No playable audio is available in this revision.");
  const artistSource = card.native.nativeScore || card.native.nativeArtistAuthority || card.native.score?.nativeArtistAuthority,
    artistPath = card.native.nativeScore ? "/nativeScore" : card.native.nativeArtistAuthority ? "/nativeArtistAuthority" : "/score/nativeArtistAuthority",
    alignment = artistSource?.score || card.native.score || card.native.alignment,
    scorePath = artistSource?.score ? `${artistPath}/score` : card.native.score ? "/score" : "/alignment";
  let musicalView, scoreTime, selectedPhrase = null, phraseLoop = false;
  const eventCorrection=el("div",null,"operation-result");
  if ((alignment?.events || alignment?.notes)?.length) {
    scoreTime = musicalClock(alignment, artistSource?.clock || card.native.clock || alignment.clock);
    musicalView = scoreView(alignment, (event, index) => { if (scoreTime) { const seconds = scoreTime.toSeconds(event.startTick ?? event.start ?? event.onset); for (const node of media) node.currentTime = seconds; }
      selectFeature(card, { nativePath: `${scorePath}/${alignment.events ? "events" : "notes"}/${index}` }).catch(error);
      if(state.file.profile==="E05"&&alignment.events&&event.id&&!nativePin(card).outputView&&!nativePin(card).hostView){
        eventCorrection.replaceChildren(button("Correct selected score event",()=>retainedAudioCorrection(card,null,eventCorrection,expanded,index)));
      }
    }); box.append(musicalView,eventCorrection);
    if (!scoreTime) box.append(el("p", "The native score/audio clock correspondence is unavailable in this revision.", "caption"));
    const phrases = el("div", null, "phrase-navigation");
    for (const [sectionIndex, section] of (alignment.sections || []).entries()) for (const [phraseIndex, phrase] of (section.phrases || []).entries()) {
      const label = phrase.title || phrase.native?.function || phrase.state || `Phrase ${phraseIndex + 1}`;
      phrases.append(button(label, async node => { for (const sibling of phrases.children) sibling.setAttribute("aria-pressed", "false"); node.setAttribute("aria-pressed", "true");
        if (scoreTime) { const start = scoreTime.toSeconds(phrase.startTick), end = scoreTime.toSeconds(nativeQuantity(phrase.startTick) + nativeQuantity(phrase.durationTicks)); if (end <= start) throw new Error("This phrase has no positive native playback interval."); selectedPhrase = { start, end }; for (const mediaNode of media) mediaNode.currentTime = start; }
        await selectFeature(card, { nativePath: `${scorePath}/sections/${sectionIndex}/phrases/${phraseIndex}` }); }));
    }
    if (phrases.children.length) { box.append(phrases); if (scoreTime) box.append(button("Loop selected phrase", node => { if (!selectedPhrase) throw new Error("Select an actual phrase in the score first."); phraseLoop = !phraseLoop; node.setAttribute("aria-pressed", String(phraseLoop)); }, "quiet")); }
  }
  if (alignment?.words || alignment?.phones) { const row = el("div", null, "legend"); for (const segment of alignment.words || alignment.phones) row.append(button(segment.text || segment.phone, () => { for (const node of media) node.currentTime = segment.start; return selectFeature(card, segment.id); })); box.append(row); }
  if(card.native.performance?.units?.length&&state.file.profile==="E06"&&!nativePin(card).outputView&&!nativePin(card).hostView){
    const choose=el("select"),correction=el("div",null,"operation-result");choose.setAttribute("aria-label","Exact retained voice unit");
    for(const [index,unit] of card.native.performance.units.entries()){const option=el("option",(unit.symbol||unit.phone||"Phoneme")+" · "+unit.startSample+"–"+unit.endSample+" samples");option.value=String(index);choose.append(option);}
    const panel=el("div",null,"view-controls");panel.append(choose,button("Correct selected voiced interval",()=>retainedAudioCorrection(card,Number(choose.value),correction,expanded)),button("Correct pronunciation using retained alternate",()=>retainedAudioCorrection(card,Number(choose.value),correction,expanded,null,true)));box.append(panel,correction);
  }
  if (card.native.stems?.length) { const stems = el("div", null, "stems"); for (const reference of card.native.stems) {
    const stemCard = reference.object ? await resolveCard(reference, card) : card, item = reference.object ? items(stemCard).find(item => item.mime?.startsWith("audio/")) : reference;
    if (!item) throw new Error("A retained Artist stem has no actual playable native resource.");
    const row = el("div", null, "stem"), label = el("label", reference.label || reference.name || item.label || item.role || stemCard.title || "Stem"), mute = el("input"), node = el("audio"); mute.type = "checkbox"; mute.checked = true; node.controls = true; node.preload = "metadata"; node.src = mediaURL(item, stemCard); mute.onchange = () => node.muted = !mute.checked;
    media.push(node); stemMedia.push(node); label.prepend(mute); row.append(label, node); if(reference.object&&state.file.profile==="E05"&&!nativePin(stemCard).outputView&&!nativePin(stemCard).hostView){const correction=el("div",null,"operation-result");row.append(button("Adjust selected stem",()=>retainedAudioCorrection(stemCard,null,correction,expanded)),button("Correct selected sample region",()=>retainedAudioCorrection(stemCard,null,correction,expanded,null,true)),correction);}stems.append(row); retain(() => node.pause(), expanded, card.viewScope); } box.append(stems); }
  const simultaneous = stemMedia.length ? stemMedia : media;
  if (simultaneous.length > 1) { const controls = el("div", null, "view-controls"); controls.append(button(stemMedia.length ? "Play stems" : "Play together", async () => { const time = simultaneous[0].currentTime; for (const node of media) if (!simultaneous.includes(node)) node.pause(); for (const node of simultaneous) node.currentTime = time; await Promise.all(simultaneous.map(node => node.play())); }), button("Pause together", () => simultaneous.forEach(node => node.pause()))); box.append(controls);
    simultaneous[0].addEventListener("timeupdate", () => { for (const node of simultaneous.slice(1)) if (!simultaneous[0].paused && Math.abs(node.currentTime - simultaneous[0].currentTime) > .08) node.currentTime = simultaneous[0].currentTime; }); }
  if (musicalView && scoreTime) { let frame = 0, disposed = false;
    const paint = node => { if (disposed) return; if (phraseLoop && selectedPhrase && node.currentTime >= selectedPhrase.end) {
        const overshoot = (node.currentTime - selectedPhrase.start) % (selectedPhrase.end - selectedPhrase.start); for (const source of media) if (!source.paused || source === node) source.currentTime = selectedPhrase.start + overshoot; }
      musicalView.setPlayhead(scoreTime.fromSeconds(node.currentTime)); };
    const follow = node => { cancelAnimationFrame(frame); const next = () => { paint(node); if (!node.paused && !disposed) frame = requestAnimationFrame(next); }; next(); };
    for (const node of media) { node.addEventListener("play", () => follow(node)); node.addEventListener("seeked", () => paint(node)); node.addEventListener("timeupdate", () => paint(node)); }
    retain(() => { disposed = true; cancelAnimationFrame(frame); }, expanded, card.viewScope);
  }
  if (card.viewGroup && media[0]) { card.viewGroup.audio ||= new Set(); card.viewGroup.audio.add(media[0]); retain(() => card.viewGroup.audio.delete(media[0]), expanded, card.viewScope); }
  return box;
}
// An exact retained native frame, rather than a free-running GIF/APNG
// element, is the selection coordinate frame for this correction.
async function retainedAnimationCorrection(card, offer, box, expanded) {
  const dialog=el("dialog"),panel=el("div",null,"native-form"),canvas=el("canvas"),stage=el("div",null,"media"),note=el("p","Choose an exact frame and a rectangle on the native sample preview.","caption"),controls=el("div",null,"actions");
  canvas.setAttribute("aria-label","Actual selected native animation frame");canvas.style.width="100%";canvas.style.height="auto";canvas.style.touchAction="none";stage.append(canvas);
  const number=(label,min,max,value)=>{const wrap=el("label",label),node=el("input");node.type="number";node.min=min;node.max=max;node.step=1;node.value=value;wrap.append(node);return [wrap,node];};
  const [frameLabel,frame]=number("Preview frame (1-based)",1,offer.frameCount,1),
    [firstLabel,first]=number("First affected frame",1,offer.frameCount,1),
    [lastLabel,last]=number("Last affected frame (inclusive)",1,offer.frameCount,1);
  const coordinates=[number("Left pixel boundary",0,offer.width-1,0),number("Top pixel boundary",0,offer.height-1,0),number("Right boundary (exclusive)",1,offer.width,offer.width),number("Bottom boundary (exclusive)",1,offer.height,offer.height)];
  const targets=[],targetBox=el("section",null,"native-form"),targetList=el("div",null,"native-evidence");
  const producer=el("select"),instruction=el("textarea");producer.setAttribute("aria-label","Enrolled Animation producer");
  for(const [index,row] of offer.choices.entries()){const o=el("option",row.title||row.action);o.value=index;producer.append(o);}
  instruction.placeholder="Describe the precise change within these frames and this region";instruction.setAttribute("aria-label","Requested animation correction");
  let busy=false,preview=null,selected=false,start=null,generation=0,controller=null;
  const rect=()=>coordinates.map(row=>Number(row[1].value));
  const valid=()=>{const r=rect();return r.every(Number.isSafeInteger)&&r[0]>=0&&r[1]>=0&&r[0]<r[2]&&r[1]<r[3]&&r[2]<=offer.width&&r[3]<=offer.height;};
  const paint=()=>{if(!preview)return;const ctx=canvas.getContext("2d");ctx.putImageData(preview,0,0);if(selected&&valid()){
    const [x,y,z,w]=rect();ctx.strokeStyle="#ffb550";ctx.lineWidth=2;ctx.strokeRect(x*canvas.width/offer.width,y*canvas.height/offer.height,(z-x)*canvas.width/offer.width,(w-y)*canvas.height/offer.height);}};
  const pick=e=>{const r=canvas.getBoundingClientRect();return [Math.max(0,Math.min(offer.width-1,Math.floor((e.clientX-r.left)*offer.width/r.width))),Math.max(0,Math.min(offer.height-1,Math.floor((e.clientY-r.top)*offer.height/r.height)))];};
  canvas.onpointerdown=e=>{if(!preview||busy)return;start=pick(e);canvas.setPointerCapture(e.pointerId);};
  canvas.onpointermove=e=>{if(!start)return;const p=pick(e),r=[Math.min(start[0],p[0]),Math.min(start[1],p[1]),Math.max(start[0],p[0])+1,Math.max(start[1],p[1])+1];coordinates.forEach((v,i)=>v[1].value=r[i]);selected=true;paint();};
  canvas.onpointerup=e=>{if(!start)return;canvas.onpointermove(e);start=null;};
  canvas.onpointercancel=()=>{start=null;};
  for(const [,input] of coordinates)input.oninput=()=>{selected=true;paint();};
  const previewFrame=async()=>{const index=Number(frame.value)-1;if(!Number.isSafeInteger(index)||index<0||index>=offer.frameCount){note.textContent="Select a frame in the actual retained sequence.";return;}
    const g=++generation;controller?.abort();controller=new AbortController();preview=null;canvas.width=1;canvas.height=1;
    try{const p=await rpc("nativeRetainedAnimationCorrection",{...nativePin(card),operation:"preview",object:card.id,frame:index,maxEdge:256},controller.signal);
      if(g!==generation||!dialog.open)return;
      if(p.namespace!==offer.namespace||p.revision!==offer.revision||p.object!==offer.object||p.frame!==index||p.sourceExtent?.[0]!==offer.width||p.sourceExtent?.[1]!==offer.height||!Number.isSafeInteger(p.width)||!Number.isSafeInteger(p.height)||p.width<1||p.height<1||p.width>256||p.height>256||p.argb?.length!==p.width*p.height)throw new Error("Native animation preview identity or extent changed.");
      canvas.width=p.width;canvas.height=p.height;const pixels=new Uint8ClampedArray(p.argb.length*4);
      p.argb.forEach((v,i)=>{pixels[i*4]=(v>>>16)&255;pixels[i*4+1]=(v>>>8)&255;pixels[i*4+2]=v&255;pixels[i*4+3]=v>>>24;});
      preview=new ImageData(pixels,p.width,p.height);paint();note.textContent="Native sample preview, frame "+(index+1)+" of "+offer.frameCount+". Drag to select a region, or choose exact pixel boundaries.";
    }catch(e){if(e.name!=="AbortError"&&g===generation)note.textContent=e.message;}};
  let pointGeneration=0,pointController=null,pointRows=[],pointFrame=null,pointNext=null;
  if(offer.kinematicSupported===true){
    const select=el("select"),pointNote=el("p","Inspect actual solved point coordinates for a preview frame strictly inside your selected frame cuts.","caption");
    select.setAttribute("aria-label","Actual native region and point");
    const numeric=(label)=>{const row=el("label",label),input=el("input");input.type="number";input.step="any";row.append(input);return [row,input];};
    const values=["Target x (px)","Target y (px)","Target velocity x (px/s)","Target velocity y (px/s)","Positive soft weight"].map(numeric);
    const show=()=>{const p=pointRows[Number(select.value)];if(!p)return;
      [...p.position,...p.velocity].forEach((value,i)=>values[i][1].value=value);values[4][1].value="";
      pointNote.textContent="Actual point "+p.region+" / "+p.point+" at sample "+(p.frame+1)+". "+(p.actuator?"Enrolled actuator maximum "+p.actuator.maximumForce+" "+p.actuator.forceUnit+"; position tolerance "+p.actuator.positionTolerance+" px; velocity tolerance "+p.actuator.velocityTolerance+" px/s.":"Exact authored bounds enforced by native solver.");
    };
    select.onchange=show;
    const load=async(after)=>{const index=Number(frame.value)-1;
      if(!Number.isSafeInteger(index)||index<0||index>=offer.frameCount){pointNote.textContent="Choose an actual frame.";return;}
      if(after!==0&&index!==pointFrame){pointNote.textContent="The frame changed. Read the first page again.";return;}
      const g=++pointGeneration;pointController?.abort();pointController=new AbortController();pointRows=[];select.replaceChildren();pointNote.textContent="Reading actual solved Motion points…";
      try{
        const page=await rpc("nativeRetainedAnimationCorrection",{...nativePin(card),operation:"points",object:card.id,frame:index,after,limit:32},pointController.signal);
        if(g!==pointGeneration||!dialog.open)return;
        if(page.namespace!==offer.namespace||page.revision!==offer.revision||page.object!==offer.object||page.frame!==index||!Array.isArray(page.points))throw Error("Actual retained point authority changed.");
        pointFrame=index;pointNext=page.next;pointRows=page.points.filter(p=>p.anchor!==true&&p.selectable!==false);
        pointRows.forEach((p,i)=>{const option=el("option",p.region+" / point "+p.point);option.value=i;select.append(option);});
        if(pointRows.length){show();}else pointNote.textContent="No selectable soft point in this page. Authored anchors remain protected.";
      }catch(problem){if(problem.name!=="AbortError"&&g===pointGeneration)pointNote.textContent=problem.message;}
    };
    const refresh=()=>{targetList.replaceChildren(...targets.map((p,i)=>{const row=el("div",null,"actions");row.append(el("span",p.region+" / point "+p.point+" / frame "+(p.frame+1)+" → "+p.position.join(", ")),button("Remove",()=>{targets.splice(i,1);refresh();}));return row;}));};
    const add=button("Add actual point target",()=>{const p=pointRows[Number(select.value)],a=Number(first.value)-1,z=Number(last.value);
      const numbers=values.map(row=>Number(row[1].value));
      if(!p||pointFrame!==Number(frame.value)-1||p.frame<=a||p.frame>=z||values.some(row=>!row[1].value.trim())||!numbers.every(Number.isFinite)||numbers[4]<=0||targets.length>=64){
        pointNote.textContent="Inspect an actual non-anchor point strictly inside the frame cuts; enter all finite targets and a positive weight.";return;}
      if(targets.some(row=>row.region===p.region&&row.point===p.point&&row.frame===p.frame)){pointNote.textContent="Remove the previous target for this exact point and frame first.";return;}
      targets.push({region:p.region,point:p.point,frame:p.frame,position:numbers.slice(0,2),velocity:numbers.slice(2,4),weight:numbers[4]});refresh();
    });
    targetBox.append(el("h3",offer.targetsRequired?"Required native Motion point targets":"Optional native Motion point targets"),button("Read actual points",()=>load(0)),button("Next point page",()=>{if(pointNext!=null)load(pointNext);else pointNote.textContent="End of actual point pages.";}),select,...values.map(row=>row[0]),add,pointNote,targetList);
  }
  const close=()=>{generation++;pointGeneration++;controller?.abort();pointController?.abort();dialog.close();dialog.remove();};
  const apply=button("Correct selected frames",async node=>{const a=Number(first.value)-1,z=Number(last.value);
    if(busy||!preview||!selected||!valid()||!Number.isSafeInteger(a)||!Number.isSafeInteger(z)||a<0||a>=z||z>offer.frameCount||!instruction.value.trim()){
      note.textContent="Inspect a frame, select a region and an exact frame interval, and describe the change.";return;}
    if(offer.targetsRequired&&!targets.length){note.textContent="Select at least one actual eligible Motion target in this interval.";return;}
    if(targets.some(p=>p.frame<=a||p.frame>=z)){note.textContent="All selected native point targets must remain strictly inside the frame cuts.";return;}
    busy=true;node.disabled=true;const choice=offer.choices[Number(producer.value)];
    try{const result=await rpc("nativeRetainedAnimationCorrection",{...nativePin(card),operation:"invoke",object:card.id,productionObject:choice.object,action:choice.action,firstFrame:a,lastFrameExclusive:z,rect:rect(),instruction:instruction.value.trim(),kinematicTargets:targets,...(card.retainedTask?{sourceTask:card.retainedTask}:{})});
      const durable=result.protocol==="asterion.action-task/1";
      if(!result.correction||result.correction.source!==card.id||durable!==(choice.execution==="task")||
        durable&&!result.task?.id||!durable&&!result.animationCorrectionEvidence)throw new Error("No actual scoped native correction execution or owned verification returned.");
      close();const comparison=el("section",null,"operation-result");comparison.append(el("h3","Corrected animation candidate"));
      if(!durable)comparison.append(valueView(result.animationCorrectionEvidence));box.append(comparison);await operationOutputs(result,comparison,card,expanded);
    }catch(problem){busy=false;node.disabled=false;note.textContent=problem.message;}
  },"primary");
  controls.append(apply,button("Close",()=>{if(!busy)close();}));
  panel.append(el("h2","Protected animation correction"),frameLabel,button("Inspect exact frame",previewFrame),stage,note,firstLabel,lastLabel,...coordinates.map(v=>v[0]),targetBox,producer,instruction,
    el("p",offer.motionBound===true?"The owned Motion solver preserves source authority and checks actual unaffected sample values, not a post-hoc splice. Actual point targets preserve the exact cut states and unselected motion regions.":"The owned producer splices only the admitted frame and region samples. Earlier protected samples remain protected. Visual quality is not yet empirically qualified.","caption"),controls);
  dialog.append(panel);dialog.addEventListener("cancel",e=>{e.preventDefault();if(!busy)close();});document.body.append(dialog);dialog.showModal();await previewFrame();
}

async function retainedSpatialAnimationCorrection(card, offer, box, expanded) {
  const dialog=el("dialog"),panel=el("div",null,"native-form"),note=el("p",null,"caption"),clock=el("div",null,"native-evidence");
  const count=offer.intervalCount;
  if(!Number.isSafeInteger(count)||count<=0||!offer.choices?.length)throw Error("No actual native mechanical intervals.");
  const number=label=>{const row=el("label",label),node=el("input");node.type="number";node.min=1;node.max=count;node.step=1;node.value=1;row.append(node);return [row,node];};
  const [firstLabel,first]=number("First mechanical interval"),[lastLabel,last]=number("Last mechanical interval (inclusive)");
  const producer=el("select"),instruction=el("textarea");producer.setAttribute("aria-label","Enrolled spatial Animation action");
  offer.choices.forEach((row,index)=>{const option=el("option",row.title||row.action);option.value=index;producer.append(option);});
  instruction.placeholder="Describe the change within these exact native mechanical intervals";
  let busy=false,version=0,observed=null,controller=null;
  const selection=()=>{const a=Number(first.value)-1,z=Number(last.value);if(!Number.isSafeInteger(a)||!Number.isSafeInteger(z)||a<0||a>=z||z>count)throw Error("Select an actual bounded mechanical interval.");return [a,z];};
  const inspect=async()=>{let a,z;try{[a,z]=selection();}catch(problem){note.textContent=problem.message;return;}
    const g=++version;observed=null;controller?.abort();controller=new AbortController();clock.replaceChildren(el("p","Reading exact native interval clocks."));
    const read=async index=>{const p=await rpc("nativeRetainedSpatialAnimationCorrection",{...nativePin(card),operation:"intervals",object:card.id,after:index,limit:1},controller.signal);
      if(p.namespace!==offer.namespace||p.revision!==offer.revision||p.object!==offer.object||p.intervalCount!==count||p.rows?.length!==1||p.rows[0].index!==index)throw Error("Actual mechanical interval or source changed.");return p.rows[0].clock;};
    try{const [left,right]=await Promise.all([read(a),read(z-1)]);if(g!==version||!dialog.open)return;
      observed=[a,z];clock.replaceChildren(el("h3","Exact first and last interval clocks"),valueView(left),valueView(right));note.textContent="";
    }catch(problem){if(problem.name!=="AbortError"&&g===version)note.textContent=problem.message;}};
  const close=()=>{version++;controller?.abort();dialog.close();dialog.remove();};
  const apply=button("Correct selected mechanical intervals",async node=>{let a,z;try{[a,z]=selection();}catch(problem){note.textContent=problem.message;return;}
    if(busy||!observed||observed[0]!==a||observed[1]!==z||!instruction.value.trim()){note.textContent="Read these exact interval clocks and describe the intended change.";return;}
    busy=true;node.disabled=true;const choice=offer.choices[Number(producer.value)];
    try{const result=await rpc("nativeRetainedSpatialAnimationCorrection",{...nativePin(card),operation:"invoke",object:card.id,
      productionObject:choice.object,action:choice.action,firstStep:a,lastStepExclusive:z,instruction:instruction.value.trim(),
      ...(card.retainedTask?{sourceTask:card.retainedTask}:{})});
      const durable=result.protocol==="asterion.action-task/1";
      if(result.correction?.source!==card.id||durable!==(choice.execution==="task")||durable&&!result.task?.id||!durable&&!result.spatialCorrectionEvidence)throw Error("Actual scoped trajectory correction or owned verification is absent.");
      close();const comparison=el("section",null,"operation-result");comparison.append(el("h3","Scoped spatial trajectory candidate"));box.append(comparison);
      await operationOutputs(result,comparison,card,expanded);
    }catch(problem){busy=false;node.disabled=false;note.textContent=problem.message;}}, "primary");
  panel.append(el("h2","Protected spatial trajectory correction"),el("p",count+" mechanical intervals · "+offer.frameCount+" rendered frames. Select mechanical intervals, not frame indices."),
    firstLabel,lastLabel,button("Read selected native interval clocks",inspect),clock,producer,instruction,
    el("p","The actual enrolled solver preserves the rest scene, camera, Motion source revisions, unselected intervals and exact cut states. No spatial edit is approximated by a pixel splice.","caption"),
    note,apply,button("Close",()=>{if(!busy)close();}));
  dialog.append(panel);dialog.addEventListener("cancel",e=>{e.preventDefault();if(!busy)close();});document.body.append(dialog);dialog.showModal();await inspect();
}
// Inspect actual source samples, independently of conventional player/codec
// timing and without requiring an enrolled correction action.
// Rational cuts come directly from the native journal. Use integer arithmetic
// for admission, frame selection and alignment; milliseconds only pace display.
function inspectedTime(parts) {
  if(!Array.isArray(parts)||parts.length!==2||parts.some(n=>typeof n!=="string"||!/^(0|[1-9][0-9]{0,19})$/.test(n))||parts[1]==="0")
    throw Error("Invalid exact retained source clock.");
  return {n:BigInt(parts[0]),d:BigInt(parts[1]),label:(parts[1]==="1"?parts[0]:parts.join("/"))+" s"};
}
function compareTime(a,b) { return a.n*b.d-b.n*a.d; }
function inspectedClock(data,spatial) {
  const count=BigInt(data.frameCount),index=BigInt(data.frame);
  const duration=inspectedTime(spatial?data.sourceDuration:data.clock?.duration);
  const start=inspectedTime(spatial?data.sourceTime:data.clock?.start);
  const cut=i=>({n:duration.n*i,d:duration.d*count});
  if(duration.n===0n||compareTime(start,cut(index))!==0n)throw Error("Retained sample is off its exact source clock.");
  let label="Frame "+(data.frame+1)+" of "+data.frameCount;
  if(spatial){
    const a=inspectedTime(data.mechanicalStart),b=inspectedTime(data.mechanicalEnd);
    if(compareTime(a,start)>0n||compareTime(start,b)>=0n||compareTime(b,duration)>0n)
      throw Error("Retained spatial sample lies outside the solved interval.");
    label+=" at "+start.label+" · solved interval "+(data.mechanicalInterval+1)+" ["+a.label+", "+b.label+")";
  }else{
    const end=inspectedTime(data.clock?.end);
    if(compareTime(end,cut(index+1n))!==0n)throw Error("Retained sample end differs from its source clock.");
    label+=" · ["+start.label+", "+end.label+")";
  }
  return {duration,label:label+" of "+duration.label};
}
// Merge actual half-open source intervals. Neither rate is rounded onto
// the other. The terminal cut is not another retained sample.
function inspectedCut(counts,position) {
  const total=counts.reduce((p,n)=>p*BigInt(n),1n);
  if(position<0n||position>=total)throw Error("Outside the retained interval.");
  let previous=0n,next=total;
  const indices=counts.map(n=>{
    const step=total/BigInt(n),index=position/step;
    const before=position===0n?0n:((position-1n)/step)*step,after=(index+1n)*step;
    if(before>previous)previous=before;
    if(after<next)next=after;
    return Number(index);
  });
  return {total,indices,previous,next};
}
function checkedMotionStudy(value,frame,track) {
  if(value==null)return null;
  if(value.schema!=="asterion.native-motion-overlay/1"||value.frame!==frame||value.track!==track||
     !Number.isSafeInteger(value.trackCount)||value.trackCount<0||value.trackCount>2147483647||
     !Array.isArray(value.strokes)||value.strokes.length>80||!Array.isArray(value.notes)||value.notes.length>4||
     !value.notes.every(note=>typeof note==="string"&&note.length<=400)||
     (value.dependencies!==undefined&&(!Array.isArray(value.dependencies)||value.dependencies.length>6||
       track>=value.trackCount||!value.dependencies.every(line=>typeof line==="string"&&line.length<=400)))||
     (track>=value.trackCount&&(value.strokes.length>0||value.notes.length>0))||
     !value.strokes.every(s=>Array.isArray(s)&&s.length===5&&Number.isInteger(s[0])&&s[0]>=0&&s[0]<4&&
       s.slice(1).every(n=>Number.isFinite(n)&&n>=0&&n<=1)))
    throw Error("The overlay does not match the retained frame and track.");
  return value;
}
function withMotionStudy(node,clock,data,index,track) {
  if(track==null)return {...clock,node};
  const study=checkedMotionStudy(data.overlay,index,track);
  if(!study||track>=study.trackCount)
    return {...clock,node,label:clock.label+" · No retained track here.",tracks:study?.trackCount||0};
  const w=node.naturalWidth||node.width,h=node.naturalHeight||node.height;
  const holder=el("div"),overlay=el("div",null,"overlay"),
    scene=svg("svg",{viewBox:"0 0 "+w+" "+h,preserveAspectRatio:"xMidYMid meet","aria-hidden":"true"});
  holder.style.position="relative";
  Object.assign(node.style,{display:"block",width:"100%",height:"auto",objectFit:"contain"});
  const colors=["#45f6f1","#ffae54","#bba4ff","#ffffff"];
  for(const [kind,x,y,u,v] of study.strokes){
    const dot=x===u&&y===v;
    for(const border of [true,false]){
      const weight=(dot?7:2)+(border?2:0);
      scene.append(svg("line",{x1:x*w,y1:y*h,x2:u*w,y2:v*h,stroke:border?"#172333":colors[kind],
        "stroke-width":weight,"stroke-linecap":"round","vector-effect":"non-scaling-stroke"}));
    }
  }
  overlay.append(scene);holder.append(node,overlay);
  return {...clock,node:holder,tracks:study.trackCount,
    label:clock.label+" · "+(track+1)+" / "+study.trackCount+" · "+[...study.notes,...(study.dependencies||[])].join(" · ")};
}
async function inspectAnimationSample({card,pin,spatial},index,signal,track=null) {
  const request=track==null?{}:{studyTrack:track};
  const v=card.native,edge=192;
  const data=spatial?
    await rpc("nativeRetainedSpatialAnimationCorrection",{namespace:pin.namespace,revision:pin.revision,
      expected:pin.revision,operation:"inspect-frame",object:card.id,frame:index,...request},signal):
    await rpc("nativeRetainedAnimationCorrection",{...pin,operation:"inspect-frame",object:card.id,frame:index,maxEdge:edge,...request},signal);
  if(data.available===false)throw Error(spatial?"This result has no independently retained spatial frame journal.":"This producer has no retained native source samples.");
  if(data.namespace!==pin.namespace||data.revision!==pin.revision||data.object!==card.id||data.frame!==index||
     data.frameCount!==v.frameCount||data.conventionalExport!==false)throw Error("Actual animation sample identity changed.");
  const clock=inspectedClock(data,spatial);
  if(spatial){
    if(data.width!==v.width||data.height!==v.height||data.mime!=="image/png"||!data.resource||
       !/^[a-f0-9]{64}$/.test(data.sha256)||!Number.isSafeInteger(data.mechanicalInterval)||data.mechanicalInterval<0)
      throw Error("Actual retained spatial image or mechanical interval identity changed.");
    const image=el("img");image.alt="Retained spatial frame "+(index+1);
    if(signal.aborted)throw Error("Sample read was cancelled.");
    const abort=()=>image.removeAttribute("src");
    signal.addEventListener("abort",abort,{once:true});
    try{
      image.src=mediaURL({resource:data.resource,mime:data.mime},card);
      await image.decode();
      if(image.naturalWidth!==v.width||image.naturalHeight!==v.height)throw Error("Retained spatial frame extent changed.");
    }finally{signal.removeEventListener("abort",abort);}
    return withMotionStudy(image,clock,data,index,track);
  }
  if(data.sourceExtent?.[0]!==v.width||data.sourceExtent?.[1]!==v.height||
     !Number.isSafeInteger(data.width)||!Number.isSafeInteger(data.height)||data.width<1||data.height<1||data.width>edge||data.height>edge||
     !Array.isArray(data.argb)||data.argb.length!==data.width*data.height)
    throw Error("Actual retained source sample extent changed.");
  const pixels=new Uint8ClampedArray(data.argb.length*4);
  data.argb.forEach((value,i)=>{
    if(!Number.isSafeInteger(value)||value<0||value>4294967295)throw Error("Invalid retained pixel.");
    pixels[i*4]=(value>>>16)&255;pixels[i*4+1]=(value>>>8)&255;pixels[i*4+2]=value&255;pixels[i*4+3]=value>>>24;
  });
  const canvas=el("canvas");canvas.style.maxWidth="100%";canvas.setAttribute("aria-label","Exact selected native animation source sample");
  canvas.width=data.width;canvas.height=data.height;canvas.getContext("2d").putImageData(new ImageData(pixels,data.width,data.height),0,0);
  return withMotionStudy(canvas,clock,data,index,track);
}
function retainedTimeline(arms,expanded) {
  const pair=arms.length===2,spatial=arms[0].spatial,counts=arms.map(a=>a.card.native.frameCount);
  const base=counts.indexOf(Math.max(...counts)),total=inspectedCut(counts,0n).total;
  const panel=el("section",null,"native-form"),controls=el("div",null,"view-controls"),frame=el("input"),
    stage=el("div",null,pair?"comparison":"media"),note=el("p","","caption");
  frame.type="range";frame.min=1;frame.max=counts[base];frame.value=1;
  frame.setAttribute("aria-label",pair?"Seek both native animations":spatial?"Inspect retained spatial frame":"Inspect native animation frame");
  const show=el("input"),option=el("label"),tracks=el("span"),legend=el("p",null,"caption");
  show.type="checkbox";option.append(show," Inspect motion overlays and sources");
  legend.textContent="Cyan: solved point trail or observed surface only. Amber: contact or interval impact. Violet: phase or mechanical coordinate history. The track number selects each list independently, not a correspondence.";
  legend.hidden=tracks.hidden=true;
  let track=0,available=0;
  let disposed=false,controller=null,timer,playing=false,current=0n,duration=null,shown=false;
  const halt=()=>{playing=false;clearTimeout(timer);controller?.abort();play.textContent=pair?"Play together":"Play";};
  const seek=async position=>{
    if(disposed||position<0n||position>=total)return;
    clearTimeout(timer);controller?.abort();controller=new AbortController();
    const signal=controller.signal,cut=inspectedCut(counts,position);
    note.textContent="Reading exact native source samples…";
    try{
      const samples=await Promise.all(arms.map((arm,i)=>inspectAnimationSample(arm,cut.indices[i],signal,show.checked?track:null)));
      if(disposed||signal.aborted)return;
      const actual=duration||samples[0].duration;
      if(samples.some(s=>compareTime(s.duration,actual)!==0n))throw Error("Retained durations differ. No retiming has been applied.");
      const figures=samples.map((sample,i)=>{
        const figure=el("figure"),caption=el("figcaption",(pair?(arms[i].card.title||arms[i].card.id)+" · ":"")+sample.label);
        const wrap=el("div",null,"media");wrap.append(sample.node);figure.append(wrap,caption);return figure;
      });
      // One display commit only after both exact samples have been decoded.
      stage.replaceChildren(...figures);current=position;duration=actual;shown=true;
      frame.value=cut.indices[base]+1;note.textContent="";
      available=Math.max(...samples.map(s=>s.tracks||0));
      previousTrack.disabled=track===0;nextTrack.disabled=track+1>=available;
      if(playing){
        if(cut.next===total){halt();return;}
        // Review can slow down on a busy host. Never skip or independently
        // advance either sequence to approximate a conventional movie clock.
        const ms=Number((cut.next-position)*duration.n*1000n)/Number(total*duration.d);
        if(ms>2147483647){halt();note.textContent="Interval exceeds the playback timer. Step to the next source sample.";return;}
        timer=setTimeout(()=>seek(cut.next),ms);
      }
    }catch(problem){
      if(disposed||signal.aborted)return;
      halt();stage.replaceChildren();shown=false;note.textContent=problem.message;
    }
  };
  const manual=position=>{halt();seek(position);};
  const play=button("Play together",node=>{
    if(playing){halt();note.textContent="Paused.";return;}
    playing=true;node.textContent=pair?"Pause both":"Pause";
    seek(shown&&inspectedCut(counts,current).next===total?0n:current);
  });
  frame.oninput=()=>manual(BigInt(Number(frame.value)-1)*(total/BigInt(counts[base])));
  const previousTrack=button("Previous track",()=>{if(track>0){track--;manual(current);}});
  const nextTrack=button("Next track",()=>{if(track+1<available){track++;manual(current);}});
  tracks.append(previousTrack,nextTrack);
  show.onchange=()=>{tracks.hidden=legend.hidden=!show.checked;track=0;manual(current);};
  controls.append(play,option,tracks,legend);
  if(!pair)play.textContent="Play";
  controls.append(button(pair?"Previous shared cut":spatial?"Previous spatial sample":"Previous source frame",
    ()=>manual(inspectedCut(counts,current).previous)),frame,
    button(pair?"Next shared cut":spatial?"Next spatial sample":"Next source frame",()=>{
      const next=inspectedCut(counts,current).next;if(next<total)manual(next);
    }));
  const open=button(pair?"Compare synchronized native frames":spatial?"Inspect spatial frames and solved time":"Inspect native animation frames",
    node=>{node.disabled=true;controls.hidden=false;seek(0n);});
  controls.hidden=true;panel.append(open,controls,stage,note);
  if(pair)panel.append(el("p","Equal-duration sources only. Steps follow both source clocks. Review waits for both samples and can play slower than real time.","caption"));
  retain(()=>{disposed=true;halt();},expanded,arms[0].card.viewScope);return panel;
}
function retainedAnimationFrameInspector(card,pin,expanded){
  return retainedTimeline([{card,pin,spatial:false}],expanded);
}
function retainedSpatialFrameInspector(card,pin,expanded){
  return retainedTimeline([{card,pin,spatial:true}],expanded);
}
function animationPair(cards,box,expanded){
  if(cards.length!==2||state.file.profile!=="E04"||cards[0].id===cards[1].id)return;
  const arms=[];
  for(const card of cards){
    const v=card.native,pin=nativePin(card);
    if(!card.id||v?.role!=="executable.results"||v.native3D!==true&&v.native2D!==true||
       ![v.frameCount,v.width,v.height].every(n=>Number.isSafeInteger(n)&&n>0)||
       pin.outputView||pin.hostView||pin.namespace!==state.file.namespace||pin.revision!==state.file.revision)return;
    arms.push({card,pin,spatial:v.native3D===true});
  }
  box.append(retainedTimeline(arms,expanded));return true;
}
// The correction receipt, not the current selection, identifies the baseline.
// A durable task can be reopened before its original has been restored.
function verifyReopenedAnimationSource(receipt,original,pin){
  const wanted=receipt.sourceTask,actual=original?.taskCheckpoint;
  if(!actual||actual.recoveredActualBytes!==true||actual.newExecution!==false||
     ["task","checkpoint","stage"].some(key=>actual[key]!==wanted[key])||
     original.namespace!==pin.namespace||original.revision!==pin.revision||original.construction!==receipt.construction||
     !Array.isArray(original.outputs)||original.outputs.filter(row=>row.object===receipt.source&&row.namespace===pin.namespace&&
       row.revision===pin.revision&&!row.outputView&&!row.hostView).length!==1)
    throw Error("The recovered original differs from the correction checkpoint.");
}
async function resolveAnimationBaseline(receipt,pin,owner){
  const resolve=()=>resolveCard({...pin,object:receipt.source},owner);
  try{return await resolve();}catch(missing){
    const task=receipt.sourceTask,source=receipt.edit?.source;
    if(owner.viewScope?.disposed||!task?.task||!task.checkpoint||!Number.isSafeInteger(task.stage)||task.stage<0||
       !["asterion.retained-planar-animation-correction/1","asterion.retained-spatial-animation-correction/1"].includes(receipt.schema)||
       source?.namespace!==pin.namespace||source.revision!==pin.revision||source.object!==receipt.construction)throw missing;
    // Read the immutable completed result, never start or rerun a producer.
    const original=await rpc("derivativeTask",{...pin,operation:"result",task:task.task,stage:task.stage});
    verifyReopenedAnimationSource(receipt,original,pin);
    if(owner.viewScope?.disposed)throw missing;
    return resolve();
  }
}
function retainedCorrectionPair(result,owner,box,expanded){
  const receipt=result.correction,output=result.outputs?.length===1?result.outputs[0]:null,pin=nativePin(owner);
  if(!receipt?.source||!receipt.construction||!receipt.resource||receipt.canonicalPublication!==false||!output||
     pin.hostView||pin.outputView||pin.namespace!==state.file.namespace||pin.revision!==state.file.revision||state.file.profile!=="E04")return;
  const target=typeof output==="string"?output:output.object;
  if(!target||target===receipt.source||output.hostView||output.outputView||
     output.namespace&&output.namespace!==pin.namespace||output.revision&&output.revision!==pin.revision)return;
  const panel=el("section",null,"detail-section"),note=el("p","","caption");
  const open=button("Review original and corrected motion together",async node=>{
    node.disabled=true;note.textContent="";
    try{
      const [before,after]=await Promise.all([resolveAnimationBaseline(receipt,pin,owner),resolveCard({...pin,object:target},owner)]);
      if(owner.viewScope?.disposed||!panel.isConnected)return;
      if(before.id!==receipt.source||before.native?.resource!==receipt.resource||
         before.native.construction!==receipt.construction||after.id!==target||
         after.native?.construction!==result.construction)throw Error("Original or corrected construction changed.");
      if(!animationPair([{...before,title:"Original"},{...after,title:"Correction"}],panel,expanded))
        throw Error("The pair is not retained by this local Animation revision.");
      node.remove();
    }catch(problem){
      node.disabled=false;note.textContent="Reopen the original result in this exact revision, then retry. "+problem.message;
    }
  });
  panel.append(open,note);box.append(panel);
}
async function animation(card, expanded) {
  const box = el("div"), wrap = el("div", null, "media"), v = card.native, video = items(card).find(m => m.mime?.startsWith("video/")), apng = items(card).find(m => ["image/apng", "image/png"].includes(m.mime));
  if (video) { const node = el("video"); node.src = mediaURL(video, card); node.controls = true; node.loop = v.cyclic === true; node.preload = "metadata"; wrap.append(node); box.append(wrap);
    node.addEventListener("timeupdate", () => { state.selection = { ...card.handle, time: node.currentTime }; selectionCaption(); });
    if (v.framesPerSecond) { const fps = Array.isArray(v.framesPerSecond) ? v.framesPerSecond[0] / v.framesPerSecond[1] : v.framesPerSecond, controls = el("div", null, "view-controls"); controls.append(button("Previous frame", () => { node.pause(); node.currentTime = Math.max(0, node.currentTime - 1 / fps); }), button("Next frame", () => { node.pause(); node.currentTime = Math.min(node.duration, node.currentTime + 1 / fps); })); box.append(controls); } retain(() => node.pause(), expanded, card.viewScope);
  } else if (v.frames?.length) {
    const node = el("img"), frames = v.frames, durations = frames.map(f => f.durationMs); if (durations.some(d => !Number.isFinite(d) || d <= 0)) throw new Error("Frame timing is unavailable or invalid.");
    const duration = durations.reduce((a, b) => a + b, 0), timeline = el("div", null, "timeline"), slider = el("input"), clock = el("output"); slider.type = "range"; slider.min = 0; slider.max = frames.length - 1; slider.value = 0; node.alt = card.title; wrap.append(node);
    let frame = 0, playing = false, timer, targetTime;
    const paint = index => { frame = index; slider.value = index; node.src = mediaURL(frames[index], card); const time = durations.slice(0, index).reduce((a, b) => a + b, 0) / 1000; clock.textContent = `${timeLabel(time)} / ${timeLabel(duration / 1000)}`; state.selection = { ...card.handle, frame: index, time }; selectionCaption(); };
    const schedule = () => { if (!playing) return; targetTime += durations[frame]; timer = setTimeout(() => { paint((frame + 1) % frames.length); schedule(); }, Math.max(0, targetTime - performance.now())); };
    const toggle = button("Play", b => { playing = !playing; b.textContent = playing ? "Pause" : "Play"; clearTimeout(timer); if (playing) { targetTime = performance.now(); schedule(); } });
    const seek = index => { clearTimeout(timer); paint(index); if (playing) { targetTime = performance.now(); schedule(); } };
    slider.oninput = () => seek(Number(slider.value)); timeline.append(toggle, button("Previous", () => seek((frame + frames.length - 1) % frames.length)), slider, button("Next", () => seek((frame + 1) % frames.length)), clock); box.append(wrap, timeline); paint(0); retain(() => { playing = false; clearTimeout(timer); }, expanded, card.viewScope);
  } else if (apng) { const node = el("img"); node.alt = card.title; node.src = mediaURL(apng, card); wrap.append(node); box.append(wrap); }
  else { unavailable(wrap, "The native loop or sequence is unavailable in this revision."); box.append(wrap); }
  const pin=nativePin(card);
  if(state.file.profile==="E04"&&v.role==="executable.results"&&!pin.outputView&&!pin.hostView&&pin.namespace===state.file.namespace&&pin.revision===state.file.revision){
    if(v.native2D===true&&[v.frameCount,v.width,v.height].every(n=>Number.isSafeInteger(n)&&n>0))
      box.append(retainedAnimationFrameInspector(card,pin,expanded));
    try{const offer=await rpc("nativeRetainedAnimationCorrection",{...pin,operation:"prepare",object:card.id,...(card.retainedTask?{sourceTask:card.retainedTask}:{})});
      if(offer.available)box.append(button("Correct selected frames and region",()=>retainedAnimationCorrection(card,offer,box,expanded)));else if(offer.reason&&v.native2D===true)box.append(el("p",offer.reason,"caption"));
    }catch(problem){box.append(el("p","Frame correction unavailable: "+problem.message,"caption"));}
    if(v.native3D===true&&[v.frameCount,v.width,v.height].every(n=>Number.isSafeInteger(n)&&n>0))
      box.append(retainedSpatialFrameInspector(card,pin,expanded));
    if(v.native3D===true)try{const offer=await rpc("nativeRetainedSpatialAnimationCorrection",{...pin,operation:"prepare",object:card.id,...(card.retainedTask?{sourceTask:card.retainedTask}:{})});
      if(offer.available)box.append(button("Correct selected mechanical intervals",()=>retainedSpatialAnimationCorrection(card,offer,box,expanded)));
      else if(offer.reason)box.append(el("p",offer.reason,"caption"));
    }catch(problem){box.append(el("p","Spatial correction unavailable: "+problem.message,"caption"));}
  }
  if (v.phases) box.append(valueView(v.phases)); if (v.contacts) box.append(relationships(v.contacts, card)); return box;
}
function relationships(relations, owner) {
  const box = el("div"), nativeRelations = native(relations), rows = nativeRelations?.ports || nativeRelations?.from || nativeRelations?.subject
    ? [[nativeRelations.id, nativeRelations]] : entries(nativeRelations);
  for (const [id, record] of rows) { const r = native(record);
    const row = el("article", null, "relationship"), head = el("div", null, "relationship-heading"), ports = r.ports || { from: r.from || r.subject, to: r.to || r.target };
    for (const [role, target] of Object.entries(ports)) if (target) head.append(el("span", words(role)), sourceButton(target, target.label || target.object || target, owner));
    row.append(head); for (const value of [r.label || r.type, r.mechanism || r.consequence, r.scope || r.validity].filter(Boolean)) row.append(el("p", display(value))); if (id) row.dataset.relation = id; box.append(row);
  } return box;
}
function nativeCurve(points, card, { x = "time", y = "value", xLabel = "Time (s)", yLabel = "", onSelect } = {}) {
  if (!points?.length) throw new Error("This native curve has no observed samples.");
  const values = points.map(point => Array.isArray(point[y]) ? point[y] : [point[y]]), xs = points.map(point => point[x]);
  if (xs.some(value => !Number.isFinite(value)) || values.some(row => row.some(value => !Number.isFinite(value)))) throw new Error("Native curve coordinates are unavailable.");
  if (!values[0].length || values.some(row => row.length !== values[0].length)) throw new Error("Native curve channels have inconsistent extents.");
  const width = 640, height = 220, margin = 44, minimumX = xs.reduce((a, b) => Math.min(a, b), Infinity), maximumX = xs.reduce((a, b) => Math.max(a, b), -Infinity),
    minimumY = values.reduce((minimum, row) => row.reduce((a, b) => Math.min(a, b), minimum), Infinity), maximumY = values.reduce((maximum, row) => row.reduce((a, b) => Math.max(a, b), maximum), -Infinity),
    spanX = maximumX - minimumX || 1, spanY = maximumY - minimumY || Math.max(1, Math.abs(minimumY)),
    px = value => margin + (value - minimumX) / spanX * (width - 2 * margin), py = value => height - margin - (value - minimumY) / spanY * (height - 2 * margin),
    chart = svg("svg", { viewBox: `0 0 ${width} ${height}`, role: "img", "aria-label": `${yLabel || y} against ${xLabel}` }); chart.classList.add("native-curve");
  chart.append(svg("path", { d: `M${margin},${margin}V${height - margin}H${width - margin}`, fill: "none", stroke: "currentColor", "stroke-opacity": .3 }));
  const colors = ["#a99bea", "#77d3c4", "#edbd7b", "#dc96be"];
  for (let channel = 0; channel < values[0].length; channel++) { const line = svg("polyline", { points: points.map((point, index) => `${px(point[x])},${py(values[index][channel])}`).join(" "),
      fill: "none", stroke: colors[channel % colors.length], "stroke-width": 2.2 }); chart.append(line); }
  for (const [label, x, y, anchor] of [[`${minimumY.toPrecision(4)} ${yLabel}`, margin - 6, height - margin, "end"], [`${maximumY.toPrecision(4)}`, margin - 6, margin + 4, "end"], [xLabel, width / 2, height - 8, "middle"]]) {
    const text = svg("text", { x, y, "text-anchor": anchor, fill: "currentColor", "font-size": 11 }); text.textContent = label; chart.append(text);
  }
  if (onSelect) { chart.tabIndex = 0; const choose = event => { const bounds = chart.getBoundingClientRect(), fraction = Math.max(0, Math.min(1, ((event.clientX - bounds.left) / bounds.width * width - margin) / (width - margin * 2))),
        desired = minimumX + fraction * spanX, index = xs.reduce((best, value, at) => Math.abs(value - desired) < Math.abs(xs[best] - desired) ? at : best, 0); onSelect(points[index], index); };
    chart.onclick = choose; chart.onkeydown = event => { if (event.key === "Enter") onSelect(points[0], 0); };
  }
  return chart;
}
async function motionView(card, expanded) {
  const box = el("div", null, "card-body"), v = card.native;
  for (const value of v.demonstrations || []) box.append(await renderNative(await resolveCard(value, card), expanded));
  const action = card.actions?.["Inspect trajectory"], period = v.period?.[0] / v.period?.[1];
  if (action?.state === "bound" && Number.isFinite(period) && period > 0) {
    const trace = await invoke(card, action, { driver: v.id, samples: 129, start: 0, end: period }); if (card.viewScope.disposed) return box;
    const points = trace.points || trace.observation?.points; if (!points) throw new Error("The owned Motion operation returned no native phase trace.");
    const readout = el("output", null, "native-phase-readout"), slider = el("input"); slider.type = "range"; slider.min = 0; slider.max = points.length - 1; slider.step = 1; slider.value = 0; slider.setAttribute("aria-label", "Inspect native phase");
    const inspect = (point, index) => { slider.value = index; readout.textContent = `${timeLabel(point.time)} · ${point.value.map(value => value.toPrecision(5)).join(", ")} ${display(v.units)} · phase ${(point.time / period).toFixed(3)}`;
      state.selection = { ...card.handle, time: point.time, phase: point.time / period }; state.card = card; selectionCaption(); };
    box.append(nativeCurve(points, card, { yLabel: display(v.units), onSelect: inspect }), nativeCurve(points, card, { y: "derivative", yLabel: `${display(v.units)}/s`, onSelect: inspect }));
    slider.oninput = () => inspect(points[Number(slider.value)], Number(slider.value)); box.append(slider, readout); inspect(points[0], 0);
  }
  box.append(valueView({ target: v.target || v.targets, effect: v.effect, frame: v.frame, period: v.period, contacts: v.contacts, variation: v.variation, closure: v.closureTolerance })); return box;
}
function taxonomy(card) {
  const draft = methodDraft(card);
  const v = card.native, nodes = new Map([...entries(v.nodes), ...entries(v.entries || v.leaves)]), roots = v.roots || [], box = el("div", null, "card-body"), toolbar = el("div", null, "taxonomy-toolbar"), search = el("input", null, "search"), tree = el("div", null, "taxonomy-tree");
  search.type = "search"; search.placeholder = "Find a branch or concept"; search.setAttribute("aria-label", "Search this methodology taxonomy"); toolbar.append(search); box.append(toolbar, tree);
  function branch(id, chain, query) { if (chain.has(id)) throw new Error("A cyclic taxonomy relationship prevents traversal."); const node = nodes.get(id); if (!node) return null;
    const next = new Set(chain); next.add(id); const children = [...(node.children || []), ...(node.leaves || [])].map(c => branch(c, next, query)).filter(Boolean), matches = !query || [node.name, node.label, node.description, id].filter(Boolean).join(" ").toLocaleLowerCase().includes(query);
    if (!matches && !children.length) return null;
    if (node.children || node.leaves || node.kind === "branch") { const item = el("details"); item.open = Boolean(query); item.append(el("summary", node.name || node.label || id), button("Select this branch", () => { draft.selected = true; draft.selections.push({ kind: "constrained", value: id }); return selectFeature(card, id); }, "taxonomy-leaf"), ...children); return item; }
    const leaf = button(node.name || node.label || id, async b => { const current = draft.selections.findIndex(s => s.kind === "fixed" && s.value === id); draft.selected = true; if (current >= 0) draft.selections.splice(current, 1); else draft.selections.push({ kind: "fixed", value: id }); b.setAttribute("aria-pressed", String(current < 0)); await selectFeature(card, id); }, "taxonomy-leaf"); leaf.disabled = node.eligible === false || (v.excludedLeaves || []).includes(id); leaf.setAttribute("aria-pressed", String(draft.selections.some(s => s.kind === "fixed" && s.value === id))); return leaf;
  }
  const render = () => tree.replaceChildren(...roots.map(id => branch(id, new Set(), search.value.toLocaleLowerCase().trim())).filter(Boolean)); search.oninput = render; render(); toolbar.append(button("Wildcard ×", () => { draft.selected = true; draft.selections.push({ kind: "wildcard", value: "X" }); status("A wildcard was added to the current construction request."); })); return box;
}
function methodologyControl(id, declaration, initial, open, onChange) {
  const title = declaration.label || declaration.title || declaration.name || id;
  const row = el("div", null, "control"), label = el("label", title), slider = el("input"), readout = el("output");
  const free = open && initial === "X";
  if (!free && (!Number.isFinite(initial) || initial < -100 || initial > 100)) throw new Error("Saved score is outside the signed visual control range.");
  // A range thumb cannot represent X. Preserve the precise numeric value
  // separately so an unedited saved 70 or a fractional score round-trips.
  let manual = free ? 0 : initial;
  slider.type = "range"; slider.min = -100; slider.max = 100; slider.step = 0.1; slider.value = manual;
  slider.setAttribute("aria-label", title); slider.disabled = free; readout.textContent = String(initial);
  row.append(label);
  if (open) {
    const automatic = el("input"), autoLabel = el("label", "X · let the specialist decide");
    automatic.type = "checkbox"; automatic.checked = free;
    automatic.onchange = () => {
      slider.disabled = automatic.checked;
      const next = automatic.checked ? "X" : manual;
      readout.textContent = String(next); onChange(next);
    };
    autoLabel.prepend(automatic); row.append(autoLabel);
  }
  slider.oninput = () => { if (!slider.disabled) { manual = Number(slider.value); readout.textContent = slider.value; onChange(manual); } };
  row.append(slider, readout);
  return row;
}
function controls(card) {
  const draft = methodDraft(card);
  const source = Array.isArray(card.native) ? card.native : card.native.controls || [card.native]; const box = el("div", null, "card-body"); for (const control of Array.isArray(source) ? source : Object.entries(source).map(([id, value]) => ({ id, ...value }))) {
    const open = card.native.creativeInputPolicy === "asterion.methodology-creative-input/1";
    const initial = draft.controls[control.id] ?? (open ? control.default ?? "X" : 0);
    box.append(methodologyControl(control.id, control, initial, open, value => { draft.controls[control.id] = value; }));
    if (control.description) box.append(el("p", control.description, "copy"));
  } return box;
}
function requirePinnedNativeText(request, reply) {
  if(reply.protocol!=="asterion.native-text/1"||reply.operation!==request.operation||
      ["namespace","revision","object"].some(key=>reply[key]!==request[key])||
      ["lease","lease_epoch","generation","hostView","outputView"].some(key=>request[key]!=null&&reply[key]!==request[key]))
    throw Error("The native document response changed its exact source or inspection route.");
  if(request.operation==="select"){
    const selected=reply.selection, range=selected?.textRange;
    if(!range||["namespace","revision","object"].some(key=>selected[key]!==request[key])||
        ["lease","lease_epoch","generation","hostView","outputView"].some(key=>request[key]!=null&&selected[key]!==request[key])||
        range.path!==request.textPath||range.sha256!==request.sha256||range.start!==request.start||range.end!==request.end||range.text!==request.text||
        !Array.isArray(range.links)||range.links.length>1024)
      throw Error("The selected text changed its exact literal interval or native context.");
  }else if(request.operation==="read"){
    if(reply.offsetUnit!=="unicode-scalar"||reply.start!==(request.start??0)||
        (request.textPath!=null&&reply.textPath!==request.textPath)||(request.sha256!=null&&reply.sha256!==request.sha256)||
        !Array.isArray(reply.structure)||reply.structure.length>128)
      throw Error("The native document page changed its cursor, digest or structure scope.");
  }
  return reply;
}
function textContextFields(value,depth=0){
  if(value===null||typeof value!=="object")return el("p",display(value),"copy");
  if(depth===24) return el("p","This field exceeds the interface’s nesting bound.","caption");
  const box=el("div"), list=el("div"), nav=el("div",null,"actions");
  const keys=Object.keys(value).filter(key=>!["tokens","seed","contextDigest","sourceRevision","candidateRevision"].includes(key));
  const page=after=>{
    list.replaceChildren();nav.replaceChildren();
    for(const key of keys.slice(after,after+16)){
      const item=value[key], label=Array.isArray(value)?String(Number(key)+1):words(key);
      if(item!==null&&typeof item==="object"){
        const branch=el("details",null,"native-details");
        branch.append(el("summary",label));
        branch.ontoggle=()=>{if(branch.open&&branch.children.length===1)branch.append(textContextFields(item,depth+1));};
        list.append(branch);
      }else{
        const row=el("p",null,"copy");row.append(el("strong",label+": "),document.createTextNode(display(item)));list.append(row);
      }
    }
    if(after>0)nav.append(button("Previous fields",()=>page(after-16)));
    if(after+16<keys.length)nav.append(button("More fields",()=>page(after+16)));
  };
  box.append(list,nav);page(0);return box;
}
function nativeSelectedTextContext(range){
  const block=el("section",null,"detail-section"), rows=el("div"), nav=el("div",null,"actions");
  block.append(el("h3","Selected passage"),el("blockquote",range.text),el("h3","Recorded semantic context"),rows,nav);
  const links=range.links;
  if(!links.length){rows.append(el("p","No semantic correspondence is recorded for this interval.","caption"));return block;}
  const page=after=>{
    rows.replaceChildren();nav.replaceChildren();
    for(const entry of links.slice(after,after+12)){
      const observed=el("details",null,"native-details");
      observed.append(el("summary",words(entry.kind)+" · "+entry.start+"–"+entry.end));
      observed.ontoggle=()=>{
        if(!observed.open||observed.children.length!==1)return;
        observed.append(el("p",entry.path,"caption"));
        if(entry.kind==="attributed-source-evidence")observed.append(el("p","An attributed source record, not a finding of truth.","caption"));
        if(entry.kind==="conditional-source-inference")observed.append(el("p","A conditional inference, not an asserted source fact.","caption"));
        observed.append(textContextFields(entry.native));
      };
      rows.append(observed);
    }
    if(after>0)nav.append(button("Previous semantic links",()=>page(after-12)));
    if(after+12<links.length)nav.append(button("More semantic links",()=>page(after+12)));
  };
  page(0);return block;
}
async function textView(card) {
  const box = el("div", null, "native-document"), text = el("pre", null, "document native-document-text"), navigation = el("nav", null, "document-nav"),
    toolbar = el("div", null, "view-controls"), position = el("output"), selected = el("output", null, "caption"), scope = card.viewScope;
  navigation.setAttribute("aria-label", "Written work structure"); text.tabIndex = 0; text.setAttribute("aria-label", "Actual authored text; select a passage");
  position.setAttribute("aria-live", "polite"); selected.setAttribute("aria-live", "polite"); let page = null, generation = 0, selectionTicket = 0, reading = false;
  const interval=el("fieldset",null,"view-controls");
  interval.append(el("legend","Select part of this passage"));
  interval.disabled=true;
  const fields=["First character in this passage","Last character in this passage"].map(label=>{
    const field=el("label",label+" "), input=el("input");
    input.type="number";input.min="1";input.step="1";input.required=true;
    field.append(input);interval.append(field);return input;
  });
  const chooseInterval=button("Select character range",()=>{
    if(!page||!fields.every(input=>input.reportValidity()))return;
    const [first,last]=fields.map(input=>input.valueAsNumber);
    if(last<first){
      selected.textContent="Last character must be at or after the first character.";
      fields[1].focus();
      return;
    }
    const units=Array.from(page.text);
    return select(units.slice(0,first-1).join("").length,units.slice(0,last).join("").length);
  });
  interval.append(chooseInterval);
  let correctionSelection = null, shownSelection = null;
  const correctionForm = el("section",null,"production-form"), corrections = el("div",null,"operation-result");
  const correct = button("Correct selected text",async node=>{
    if(!correctionSelection)return;
    const captured=correctionSelection, ticket=selectionTicket, revision=generation;node.disabled=true;
    try{
      const prepared=await rpc("nativeText",{...captured.request,prepareRevision:true},request.signal);
      if(scope.disposed||ticket!==selectionTicket||revision!==generation)return;
      requirePinnedNativeText(captured.request,prepared);
      if(JSON.stringify(prepared.selection)!==JSON.stringify(captured.selection))throw new Error("The native correction no longer points to the exact selected passage.");
      const choices=prepared.revisionChoices||[];
      if(!choices.length)throw new Error("No compatible protected Writing action is available.");
      const choose=el("select"), fields=el("div"), quote=el("p",captured.selection.textRange.text,"copy");
      choose.setAttribute("aria-label","Native Writing operation");
      for(const [index,choice] of choices.entries()){const option=el("option",(choice.title||"Writing")+" · "+words(choice.action));option.value=String(index);choose.append(option);}
      const show=()=>{
        fields.replaceChildren();
        const d=choices[Number(choose.value)], defaults=d.inputDefaults||{}, fixed=d.fixedInputs||{}, roles=d.contract?.inputs||{};
        if(JSON.stringify(d.selection)!==JSON.stringify(captured.selection)||fixed.documentAction!=="revise-selected")throw new Error("The prepared task does not bind the actual selected source.");
        const parameters={...defaults}, instruction=el("textarea",null,"task-instructions");
        instruction.placeholder=d.instructionPlaceholder||"Describe the change to this selected passage.";instruction.setAttribute("aria-label","Selected text correction");
        fields.append(taskParameters((d.parameterControls||[]).filter(p=>!Object.hasOwn(fixed,p.id)),parameters),instruction,
          button("Correct",async submit=>{
            validateTaskFields(fields);if(!instruction.value.trim())throw new Error("Describe the change to the selected passage.");
            submit.disabled=true;
            try{
              const inputs={...defaults,...parameters,instruction:instruction.value,...fixed};
              const bound=Object.fromEntries(Object.keys(roles).filter(key=>Object.hasOwn(inputs,key)).map(key=>[key,inputs[key]]));
              const result=await rpc("derivativeTask",{namespace:d.namespace,revision:d.revision,operation:"start",object:d.object,
                action:d.action,inputs:bound,selection:d.selection});
              if(result.protocol!=="asterion.action-task/1"||!result.task?.id)throw new Error("No durable correction task was admitted.");
              correctionForm.replaceChildren();
              await durableTask(result,corrections,card,true);
            }finally{submit.disabled=false;}
          },"primary"));
      };
      choose.onchange=()=>show();correctionForm.replaceChildren(el("h3","Correct selected text"),quote,
        el("p","The original remains retained. The owned document producer protects unselected source text.","caption"),choose,fields,
        button("Cancel",()=>correctionForm.replaceChildren()));show();
    }finally{if(!scope.disposed&&ticket===selectionTicket&&revision===generation)node.disabled=false;}
  });
  correct.hidden=true;correct.disabled=true;
  const request = new AbortController(); retain(() => request.abort(), false, scope);
  const scalars = value => { let count = 0; for (const _ of value) count++; return count; };
  const boundary = (value, offset) => !(offset > 0 && offset < value.length && value.charCodeAt(offset) >= 0xdc00 && value.charCodeAt(offset) <= 0xdfff && value.charCodeAt(offset - 1) >= 0xd800 && value.charCodeAt(offset - 1) <= 0xdbff);
  const select = async (start, end) => {
    if (reading || !page || start === end || !boundary(page.text, start) || !boundary(page.text, end)) return;
    const captured = page, ticket = ++selectionTicket, revision = generation;
    correct.disabled=true;correctionSelection=null;correctionForm.replaceChildren();
    const selectionRequest={ ...nativePin(card), operation: "select", object: card.id, textPath: captured.textPath,
      sha256: captured.sha256, start: captured.start + scalars(captured.text.slice(0, start)), end: captured.start + scalars(captured.text.slice(0, end)),
      text: captured.text.slice(start, end) };
    const result = await rpc("nativeText",selectionRequest,request.signal);
    if (scope.disposed || revision !== generation || ticket !== selectionTicket) return;
    requirePinnedNativeText(selectionRequest,result);
    state.selection = { ...result.selection, ...nativePin(card) }; shownSelection=state.selection; state.card = card; selectionCaption();
    selected.textContent = `Selected ${result.selection.textRange.end - result.selection.textRange.start} characters`;
    if(result.retainedCorrectionAvailable){correctionSelection={request:selectionRequest,selection:result.selection};correct.hidden=false;correct.disabled=false;}
    else correct.hidden=true;
    await showContext(card, { textRange: result.selection.textRange });
  };
  const read = async changes => {
    const ticket = ++generation; selectionTicket++; reading=true; interval.disabled=true;
    correctionSelection=null;correct.disabled=true;correct.hidden=true;correctionForm.replaceChildren();
    const q = { ...nativePin(card), operation: "read", object: card.id, maximumCharacters: 8192, structureLimit: 32,
      ...(page ? { textPath: page.textPath, sha256: page.sha256, start: page.start, structureAfter: page.structureAfter || 0 } : {}), ...changes };
    if (changes?.textPath && changes.textPath !== page?.textPath) delete q.sha256;
    let value;
    try {
      value = await rpc("nativeText", q, request.signal); if (scope.disposed || ticket !== generation) return;
      requirePinnedNativeText(q,value);
    } catch (reason) {
      if (scope.disposed || ticket !== generation) return;
      interval.disabled=!page||page.end===page.start;
      throw reason;
    } finally { if(ticket===generation)reading=false; }
    if(shownSelection&&state.selection===shownSelection){state.selection=card.handle;state.card=card;selectionCaption();by("context").hidden=true;}
    shownSelection=null;
    page = { ...value, structureAfter: q.structureAfter || 0 }; text.textContent = page.text; selected.textContent = "";
    position.textContent = `${page.start + (page.characters ? 1 : 0)}–${page.end} of ${page.characters} characters`;
    const length=page.end-page.start;
    interval.disabled=length===0;
    fields.forEach((input,index)=>{input.max=String(Math.max(1,length));input.value=length===0?"":String(index===0?1:length);});
    previous.disabled = page.start === 0; next.disabled = page.next == null;
    navigation.replaceChildren();
    for (const entry of page.structure || []) navigation.append(button(entry.title || `${words(entry.kind || "passage")} ${entry.index + 1}`,
      () => read({ textPath: entry.textPath, start: entry.start, maximumCharacters: Math.min(8192, Math.max(1, entry.end - entry.start)) }), "source-link"));
    if (page.structureAfter) navigation.prepend(button("Previous structure", () => read({ structureAfter: Math.max(0, page.structureAfter - 32) })));
    if (page.structureNext != null) navigation.append(button("More structure", () => read({ structureAfter: page.structureNext })));
  };
  const selectionChanged = () => { const selection = getSelection(); if (!selection || selection.rangeCount !== 1 || selection.isCollapsed || !page) return;
    const range = selection.getRangeAt(0); if (!text.contains(range.startContainer) || !text.contains(range.endContainer)) return;
    const prefix = document.createRange(); prefix.selectNodeContents(text); prefix.setEnd(range.startContainer, range.startOffset);
    const until = document.createRange(); until.selectNodeContents(text); until.setEnd(range.endContainer, range.endOffset);
    select(prefix.toString().length, until.toString().length).catch(error);
  };
  text.addEventListener("pointerup", selectionChanged); text.addEventListener("keyup", selectionChanged);
  const previous = button("Previous passage", () => read({ start: Math.max(0, page.start - 8192) })), next = button("Next passage", () => read({ start: page.next }));
  toolbar.append(previous, position, next, button("Select displayed passage", () => select(0, page.text.length)));
  box.append(navigation, toolbar, text, interval, selected,correct,correctionForm,corrections); await read({ start: 0 }); return box;
}
async function identity(card, expanded) {
  const box = el("div", null, "card-body"), list = el("dl", null, "identity-data"); for (const key of ["name", "species", "transformation", "series", "personality", "lore", "powers", "status", "taxonomy"]) if (card.native[key] !== undefined) list.append(el("dt", words(key)), el("dd", display(card.native[key]))); box.append(list);
  const voice = el("section", null, "voice"); voice.append(el("h3", "Voice")); for (const sample of card.voiceSamples || []) { for (const item of items(sample)) { const audio = el("audio"); audio.controls = true; audio.preload = "metadata"; audio.src = mediaURL(item, sample); voice.append(audio); retain(() => audio.pause(), expanded, card.viewScope); } voice.append(el("p", display(sample.native.attribution || sample.native.source || sample.title))); }
  const availability = card.voiceAvailability || card.native.voice?.availability;
  if (availability?.summary) voice.append(el("p", availability.summary, "copy"));
  else if (!card.voiceSamples?.length) voice.append(el("p", card.native.voiceStatus || "Attributed voice samples are unavailable.", "copy"));
  if (availability?.missingObligations?.length) {
    const remaining = el("ul"); remaining.setAttribute("aria-label", "Remaining vocal evidence");
    for (const obligation of availability.missingObligations) remaining.append(el("li", obligation.reason || display(obligation.state)));
    voice.append(remaining);
  }
  box.append(voice); return box;
}
async function resolveCard(value, owner) {
  const object = typeof value === "string" ? value : value?.object;
  if (!object) return value;
  const result = await rpc("derivativeSelect", { ...nativePin(typeof value === "object" ? value : {}, owner || state.file), object });
  return { ...result.content, handle: { ...result.content.handle, ...nativePin(typeof value === "object" ? value : {}, owner || state.file) },
    ...(value?.label ? { title: value.label } : {}), ...(owner?.viewScope ? { viewScope: owner.viewScope } : {}), viewPath: owner?.viewPath || [], fileView: owner?.fileView };
}
async function studies(card, expanded) {
  const box = el("div", null, "card-body"), v = card.native; if (v.role || v.status) box.append(el("div", words(v.role || v.status), "study-label")); if (v.brief) box.append(el("p", display(v.brief), "copy"));
  for (const pair of v.comparisons || []) { const row = el("div", null, "comparison"), group = {}, compared = [];
    for (const value of [pair.before || pair.reference, pair.after || pair.generated].filter(Boolean)) { const item = { ...await resolveCard(value, card), viewGroup: group }, figure = el("figure"); figure.append(await renderNative(item, expanded), el("figcaption", item.title)); row.append(figure); compared.push(item); }
    if(!pair.alignment||pair.alignment.offsetSeconds===0)animationPair(compared,box,expanded);
    box.append(row); if (group.audio?.size === 2) { const tracks = [...group.audio], controls = el("div", null, "view-controls");
      controls.append(button("Hear reference", async () => { tracks[1].pause(); await tracks[0].play(); }), button("Hear construction", async () => { tracks[0].pause(); await tracks[1].play(); }), button("Pause comparison", () => tracks.forEach(track => track.pause())));
      if (pair.alignment?.offsetSeconds != null) { const seek = button("Compare at the same passage", () => { tracks[1].currentTime = Math.max(0, tracks[0].currentTime + pair.alignment.offsetSeconds); }); controls.append(seek); }
      box.append(controls); }
  }
  for (const value of v.demonstrations || v.examples || []) box.append(await renderNative(await resolveCard(value, card), expanded));
  for (const key of ["mechanism", "conclusions", "boundaries", "counterexamples", "evidence", "improvements", "regressions"]) if (v[key] !== undefined) { const section = el("section", null, "detail-section"); section.append(el("h3", words(key)), valueView(v[key])); box.append(section); }
  if (!box.children.length) box.append(el("p", "This revision contains no accepted study evidence for this selection.", "copy")); return box;
}
async function styleGrammar(card, expanded) {
  const box = el("div", null, "card-body"), rule = card.native, examples = rule.examples || [], chooser = el("select"), sourceView = el("div"), output = el("div", null, "operation-result");
  if (rule.description) box.append(el("p", rule.description, "copy"));
  box.append(valueView(Object.fromEntries(Object.entries(rule).filter(([key]) => !["actions", "examples", "description"].includes(key)))));
  if (rule.widthKnots?.length) box.append(nativeCurve(rule.widthKnots.map(([position, width]) => ({ position, width })), card,
    { x: "position", y: "width", xLabel: "Normalized stroke distance", yLabel: rule.units || "native width", onSelect: (_, index) => selectFeature(card, { nativePath: `/widthKnots/${index}` }).catch(error) }));
  if (!examples.length) { unavailable(box, "This grammar has no bound native study source in this revision."); return box; }
  chooser.setAttribute("aria-label", "Native grammar study source"); let current, sourceScope, generation = 0;
  for (const [index, reference] of examples.entries()) { const option = el("option", reference.label || `Study ${index + 1}`); option.value = index; chooser.append(option); }
  const select = async () => { const ticket = ++generation; sourceScope?.dispose(); sourceScope = viewScope(expanded, card.viewScope);
    const selected = await resolveCard(examples[Number(chooser.value)], { ...card, viewScope: sourceScope }); if (ticket !== generation || sourceScope.disposed) return;
    const rendered = await renderNative(selected, expanded); if (ticket !== generation || sourceScope.disposed) return; current = selected; sourceView.replaceChildren(rendered);
    chooser.options[Number(chooser.value)].textContent = selected.title; };
  chooser.onchange = () => select().catch(error); box.append(chooser, sourceView);
  const action = card.actions?.["Construct study"];
  if (action?.state === "bound") box.append(button("Construct with this grammar", async node => { if (!current) return; node.disabled = true;
    try { const protectedFeatures = [...new Set([...(rule.protectedFeatures || []), ...(current.native.protectedFeatures || [])])],
        result = await invoke(card, action, { source: current.id, protectedFeatures }); if (card.viewScope.disposed) return;
      output.replaceChildren(); const count = await operationOutputs(result, output, card, expanded); if (!count) throw new Error("The owned style construction returned no retained native study.");
      output.prepend(el("p", "Constructed native study; independent stylistic acceptance is separate.", "caption"));
    } finally { node.disabled = false; } }, "primary"));
  box.append(output); await select(); return box;
}
async function musicGrammar(card, expanded) {
  const box = el("div", null, "card-body"), era = card.native, form = el("section", null, "musical-form"), detail = el("section", null, "detail-section");
  if (era.description) box.append(el("p", era.description, "copy"));
  const segment = value => String(value).replace(/~/g, "~0").replace(/\//g, "~1"),
    entryPath = (collection, id, value, base) => `${base}/${Array.isArray(collection) ? collection.indexOf(value) : segment(id)}`;
  let detailScope, detailTicket = 0;
  const showRecord = async (label, record, path, additional) => { const ticket = ++detailTicket; detailScope?.dispose(); detailScope = viewScope(expanded, card.viewScope);
    detail.replaceChildren(el("h3", label), valueView(record)); if (additional) await additional(detail);
    for (const example of record.examples || []) { const child = await resolveCard(example, { ...card, viewScope: detailScope });
      if (ticket !== detailTicket || detailScope.disposed) return; detail.append(await renderNative(child, expanded)); }
    if (ticket === detailTicket && !detailScope.disposed) await selectFeature(card, { nativePath: path }); };
  const graph = (grammar, base, onChoose) => {
    const rows = entries(grammar?.states); if (!rows.length) { const missing = el("div"); unavailable(missing, "This native musical grammar is unavailable in the selected revision."); return missing; }
    const canvas = svg("svg", { viewBox: `0 0 960 ${Math.max(200, Math.ceil(rows.length / 3) * 112 + 40)}`, class: "music-graph", role: "group", "aria-label": "Actual musical states and permitted transitions" }), locations = new Map();
    rows.forEach(([id], index) => locations.set(id, { x: 30 + index % 3 * 315, y: 30 + Math.floor(index / 3) * 112 }));
    for (const [id, record] of rows) for (const target of record.next || []) { const next = typeof target === "string" ? target : target.value, a = locations.get(id), b = locations.get(next);
      if (!b) throw new Error("This native musical transition points outside its retained grammar.");
      const path = id === next ? `M ${a.x + 220} ${a.y + 16} C ${a.x + 290} ${a.y - 28}, ${a.x + 290} ${a.y + 94}, ${a.x + 220} ${a.y + 56}`
        : `M ${a.x + 240} ${a.y + 36} C ${a.x + 290} ${a.y + 36}, ${b.x - 50} ${b.y + 36}, ${b.x} ${b.y + 36}`;
      canvas.append(svg("path", { d: path, fill: "none", stroke: "#53616d", "stroke-width": "2", "data-from": id, "data-to": next }));
    }
    for (const [id, record] of rows) { const point = locations.get(id), group = svg("g", { role: "button", tabindex: "0", "aria-label": record.title || record.name || id, transform: `translate(${point.x} ${point.y})` }),
        rectangle = svg("rect", { width: "240", height: "72", rx: "13" }), title = svg("text", { x: "16", y: "29" }), subtitle = svg("text", { x: "16", y: "51", class: "music-state-caption" });
      title.textContent = record.title || record.name || id; subtitle.textContent = (record.functions || [record.function]).filter(Boolean).join(" · "); group.append(rectangle, title, subtitle);
      const choose = () => { for (const node of canvas.querySelectorAll("g")) node.setAttribute("aria-pressed", String(node === group)); return onChoose(id, record, entryPath(grammar.states, id, record, base + "/states")); };
      group.onclick = () => choose().catch(error); group.onkeydown = event => { if (["Enter", " "].includes(event.key)) { event.preventDefault(); choose().catch(error); } }; canvas.append(group); }
    return canvas;
  };
  const showPhrase = async (id, phase, path) => showRecord(phase.title || phase.function || id, phase, path, async target => {
    const harmonyId = phase.harmonyGrammar, harmony = era.construction?.harmonyGrammars?.[harmonyId];
    if (harmony) { target.append(el("h3", "Harmonic continuation"), graph(harmony, `/construction/harmonyGrammars/${segment(harmonyId)}`,
      async (chordId, chord, chordPath) => showRecord(chord.title || chord.function || chordId, chord, chordPath, async panel => {
        const tones = el("div", null, "musical-tones"); for (const [index, tone] of (chord.pitchClasses || []).entries()) tones.append(button(String(tone),
          () => selectFeature(card, { nativePath: `${chordPath}/pitchClasses/${index}` }), chord.requiredPitchClasses?.includes(tone) ? "required-tone" : "quiet"));
        panel.append(el("p", `Pitch classes in this era's ${era.pitch?.tuning?.semitonesPerOctave ?? "declared"}-unit period`, "caption"), tones); })));
    }
    const familyId = phase.material?.family, family = era.construction?.motifFamilies?.[familyId];
    if (family) target.append(button(`Explore ${family.title || familyId} development`, () => showRecord(family.title || familyId, family, `/construction/motifFamilies/${segment(familyId)}`,
      async panel => { for (const [index, relation] of (family.observedRelations || []).entries()) panel.append(button(`${relation.from} → ${relation.to}`,
        () => selectFeature(card, { nativePath: `/construction/motifFamilies/${segment(familyId)}/observedRelations/${index}` }))); })));
  });
  form.append(el("h3", "Form and return"), graph(era.form, "/form", async (id, phase, path) => showRecord(phase.title || phase.name || id, phase, path, async target => {
    const grammarId = phase.phraseGrammar, grammar = era.construction?.phraseGrammars?.[grammarId];
    if (grammar) target.append(el("h3", "Phrase construction"), graph(grammar, `/construction/phraseGrammars/${segment(grammarId)}`, showPhrase));
  })), detail); box.append(form);
  const clock = el("section", null, "musical-clock"); if (era.metre) clock.append(el("p", `${display(era.metre)} · ${era.rhythmTicksPerBeat} ticks per tempo beat`, "caption"));
  if (era.pitch?.scale) { const pitches = el("div", null, "musical-tones"); for (const [index, degree] of era.pitch.scale.entries()) pitches.append(button(String(degree), () => selectFeature(card, { nativePath: `/pitch/scale/${index}` }))); clock.append(pitches); } box.append(clock);
  if (era.arrangement?.roles) { const voices = el("section", null, "musical-voices"), rows = entries(era.arrangement.roles), minimum = Math.min(...rows.map(([, role]) => role.minimum)), maximum = Math.max(...rows.map(([, role]) => role.maximum));
    voices.append(el("h3", "Arrangement and playable roles")); for (const [id, role] of rows) { const path = entryPath(era.arrangement.roles, id, role, "/arrangement/roles"), row = button("", () => showRecord(role.title || id, role, path), "musical-voice"), extent = el("span", null, "voice-range"), range = el("i"), label = el("span", role.title || id);
      range.style.left = `${100 * (role.minimum - minimum) / Math.max(1, maximum - minimum)}%`; range.style.width = `${Math.max(.7, 100 * (role.maximum - role.minimum) / Math.max(1, maximum - minimum))}%`;
      extent.append(range); row.append(label, extent, el("span", `${role.minimum}–${role.maximum}`, "native-unit")); voices.append(row); } box.append(voices); }
  if (era.signalChains?.roles) { const chains = el("section", null, "signal-chains"); chains.append(el("h3", "Native production chains"));
    for (const [role, effects] of Object.entries(era.signalChains.roles)) { const row = el("div", null, "signal-chain"); row.append(el("span", role));
      for (const [index, effect] of effects.entries()) row.append(button(effect.title || words(effect.operation), () => showRecord(words(effect.operation), effect, `/signalChains/roles/${segment(role)}/${index}`)));
      chains.append(row); } box.append(chains); }
  const action = card.actions?.["Audition composition"];
  if (action?.state === "bound") { const parameters = {}, output = el("div", null, "operation-result"); box.append(nativeProducer(card), taskParameters(era.parameterControls, parameters));
    box.append(button("Construct and hear an original passage", async node => { node.disabled = true;
      try { validateTaskFields(box);for (const name of ["bars", "tonic", "ticksPerBeat", "tempoBeatsPerMinute"]) if (!Number.isFinite(parameters[name])) throw new Error(`Set ${words(name)} using this era's native musical units.`);
        const offer = card.taskProducer; if (!offer) throw new Error("Attach and select a Sound executable with the native score role.");
        const producer = { namespace: offer.namespace, revision: offer.revision, operation: offer.operation, constructionRole: offer.constructionRole,
          inputs: producerInputs(offer, { inputs: {}, parameters }), ...(offer.lease ? { lease: offer.lease, lease_epoch: offer.lease_epoch, generation: offer.generation } : {}), ...(offer.binding ? { binding: offer.binding } : {}) },
          result = await invoke(card, action, { ...parameters, producer }); if (card.viewScope.disposed) return; output.replaceChildren();
        if (result.scoreObject) output.append(await renderNative(await resolveCard(result.scoreObject, card), expanded));
        if (!await operationOutputs(result, output, card, expanded)) throw new Error("The scoped Sound operation returned no retained audible construction.");
      } finally { node.disabled = false; }
    }, "primary")); box.append(output);
  }
  return box;
}
async function invoke(card, action, inputs = {}, captured = null) {
  if (action.state !== "bound") throw new Error("The selected operation is not available in this file.");
  if (["nativeCreator", "nativeCollection"].includes(action.binding?.hostOperation)) return creatorForm(card, action, inputs);
  const name = Object.entries(card.actions || {}).find(([, candidate]) => candidate === action)?.[0];
  const declaration = native(action.declaration) || {}, creative = (action.mode || action.binding?.mode || declaration.mode) === "creative",
    resumable = action.binding?.taskOperation || declaration.continuationProtocol === "asterion.continuation/1";
  const task = captured?.task || taskFor(card, name), selection = captured ? captured.selection : state.selection;
  const fixed = captured?.fixed || action.binding?.inputs || {};
  const roles = captured?.contract?.inputs || (resumable ? declaration.requestContract?.inputs : declaration.contract?.inputs);
  const availableInputs = { ...(card.native?.inputDefaults || {}), ...(declaration.inputDefaults || {}), ...(declaration.requestDefaults || {}), ...(action.binding?.requestDefaults || {}),
    ...(captured?.defaults || {}), ...task.parameters, ...inputs };
  // Supply these optional typed roles only if the action's actual contract
  // declares them, or the native request defaults already own that role.
  for (const [key, value] of Object.entries({selections:task.selections, controls:task.controls, nativeInputs:task.inputs, task})) {
    if (!Object.hasOwn(inputs,key) && (roles ? Object.hasOwn(roles,key) : Object.hasOwn(availableInputs,key))) availableInputs[key] = value;
  }
  for (const [key, value] of Object.entries(fixed)) {
    if (Object.hasOwn(inputs,key) && JSON.stringify(inputs[key]) !== JSON.stringify(value)) throw new Error("The request conflicts with signed input "+words(key));
    availableInputs[key] = value;
  }
  const boundInputs = roles ? Object.fromEntries(Object.keys(roles).filter(key => Object.hasOwn(availableInputs,key)).map(key => [key,availableInputs[key]])) : availableInputs;
  if (resumable) {
    if (!name) throw new Error("This task action is not bound to the selected native object.");
    return rpc("derivativeTask", { ...nativePin(card), operation: "start", object: card.id, action: name,
      inputs: boundInputs, selection, taskContext: task });
  }
  const result = name
    ? await rpc("derivativeAction", { ...nativePin(card), operation: "invoke", object: card.id, action: name, inputs: boundInputs, selection, task })
    : await rpc("derivativeInvoke", { ...nativePin(card), object: card.id, operation: action.operation, creative, inputs: boundInputs, selection, task });
  if (card.handle.namespace === state.file.namespace && result.revision && result.revision !== state.file.revision) await load(); return result;
}
async function contextualAction(card, action) {
  const destination = action.binding?.destination;
  if (destination) {
    const file = card.fileView || state.file;
    if (!(file.sections || []).some(section => section.id === destination)) throw new Error("This file revision has no declared destination for the selected native action.");
    if (card.fileView?.selectSection) return card.fileView.selectSection(destination);
    if (card.handle.namespace !== state.file.namespace || card.handle.revision !== state.file.revision) throw new Error("Open the independently pinned file to use this action.");
    if (by("expanded").open) by("expanded").close();
    return showSection(destination);
  }
  const result = await invoke(card, action);
  if (["asterion.action-task/1", "asterion.native-creator/1", "asterion.native-collection/1"].includes(result.protocol)) {
    dispose(true); const box = el("div"), owner = { ...card, viewScope: viewScope(true) };
    by("expanded-title").textContent = card.title || "Production task"; by("expanded-role").textContent = "Retained work";
    by("expanded-content").replaceChildren(box); if (!by("expanded").open) by("expanded").showModal();
    if (result.protocol === "asterion.native-collection/1") await durableCollection(result, box, owner, true);
    else if (result.protocol === "asterion.native-creator/1") await durableCreator(result, box, owner, true);
    else await durableTask(result, box, owner, true); return;
  }
  await showContext(card, result.observation || result);
}
function acceptsInput(slot, file) {
  const types = slot.acceptedMimeTypes || slot.mimeTypes || [], extensions = slot.extensions || [];
  return types.some(type => type === file.type || type.endsWith("/*") && file.type?.startsWith(type.slice(0, -1))) || extensions.some(ext => file.name?.toLocaleLowerCase().endsWith(ext.startsWith(".") ? ext.toLocaleLowerCase() : "." + ext.toLocaleLowerCase()));
}
function inputSlot(slot, card, task) {
  const box = el("section", null, "native-input-slot"), title = el("h3", slot.label || words(slot.id)), list = el("div", null, "input-assets"), field = el("input"), message = el("output"), target = el("div", null, "input-drop-target");
  if (!slot.id || !(slot.acceptedMimeTypes?.length || slot.mimeTypes?.length || slot.extensions?.length)) throw new Error("This operation has an incomplete native input declaration.");
  field.type = "file"; field.multiple = slot.multiple === true; field.accept = [...(slot.acceptedMimeTypes || slot.mimeTypes || []), ...(slot.extensions || []).map(ext => ext.startsWith(".") ? ext : "." + ext)].join(","); field.hidden = true;
  task.inputs[slot.id] ||= [];
  const render = () => { list.replaceChildren(); for (const [index, handle] of task.inputs[slot.id].entries()) { const row = el("article", null, "input-asset"), details = el("div");
    details.append(el("strong", handle.filename || handle.label || slot.label), el("span", `${handle.mime} · ${(handle.size / 1048576).toFixed(2)} MiB`, "caption"));
    if (handle.mime?.startsWith("image/")) { const image = el("img"); image.src = mediaURL(handle, { handle }); image.alt = handle.filename || slot.label; row.append(image); }
    else if (handle.mime?.startsWith("audio/")) { const audio = el("audio"); audio.controls = true; audio.preload = "metadata"; audio.src = mediaURL(handle, { handle }); row.append(audio); }
    row.append(details, button("Remove from task", () => { task.inputs[slot.id].splice(index, 1); render(); })); list.append(row); } };
  const importFiles = async files => { const selected = Array.from(files); if (!selected.length) return;
    if (!slot.multiple && selected.length !== 1) throw new Error(`${slot.label || words(slot.id)} accepts one file.`);
    if (slot.maximumItems && selected.length + (slot.multiple ? task.inputs[slot.id].length : 0) > slot.maximumItems) throw new Error(`This input accepts at most ${slot.maximumItems} files.`);
    for (const file of selected) { if (!acceptsInput(slot, file)) throw new Error(`${file.name} does not match the declared native input types.`); if (slot.maxBytes && file.size > slot.maxBytes) throw new Error(`${file.name} exceeds this input's declared resource limit.`); }
    const imported = []; target.setAttribute("aria-busy", "true");
    try { for (const file of selected) { message.textContent = `Importing ${file.name}…`; const response = await fetch("/import", { method: "POST", headers: { "X-Asterion": token, "X-Filename": encodeURIComponent(file.name), "Content-Type": file.type || "application/octet-stream" }, body: file }), body = await response.json();
      if (!response.ok || !body.ok) throw new Error(body.message || "The input file could not be imported."); const handle = body.result;
      if (!handle?.namespace || !handle.revision || !handle.object || !handle.resource || !handle.sha256) throw new Error("The imported resource has no exact native identity."); imported.push(handle); }
      task.inputs[slot.id] = slot.multiple ? [...task.inputs[slot.id], ...imported] : imported; message.textContent = `${imported.length} ${imported.length === 1 ? "input is" : "inputs are"} ready for this task.`; render();
    } finally { target.removeAttribute("aria-busy"); } };
  field.onchange = () => { importFiles(field.files).catch(error); field.value = ""; };
  target.append(button(slot.chooseLabel || "Choose file", () => field.click()), el("span", "or drop a matching file here", "copy")); target.tabIndex = 0;
  target.ondragover = event => { event.preventDefault(); target.classList.add("dragging"); }; target.ondragleave = () => target.classList.remove("dragging"); target.ondrop = event => { event.preventDefault(); target.classList.remove("dragging"); importFiles(event.dataTransfer.files).catch(error); };
  target.onkeydown = event => { if (event.key === "Enter" || event.key === " ") { event.preventDefault(); field.click(); } };
  box.append(title); if (slot.description) box.append(el("p", slot.description, "copy")); box.append(field, target, message, list); render(); return box;
}
function taskParameters(declarations, parameters = {}) {
  const box = el("div", null, "task-parameters");
  for (const declaration of declarations || []) { if (!declaration.id) continue; const row = el("label", declaration.label || words(declaration.id)); let field;
    if (declaration.options) { field = el("select"); for (const option of declaration.options) { const choice = el("option", option.label || display(option.value ?? option)); choice.value = JSON.stringify(option.value ?? option); field.append(choice); }
      if (parameters[declaration.id] !== undefined || declaration.default !== undefined) field.value = JSON.stringify(parameters[declaration.id] ?? declaration.default);
      field.onchange = () => parameters[declaration.id] = JSON.parse(field.value);
    } else if (declaration.type === "number" || declaration.type === "integer") { field = el("input"); field.type = "number"; if (declaration.minimum !== undefined) field.min = declaration.minimum; if (declaration.maximum !== undefined) field.max = declaration.maximum; field.step = declaration.step || (declaration.type === "integer" ? 1 : "any"); field.value = parameters[declaration.id] ?? declaration.default ?? "";
      field.required = !declaration.nullable;
      let range=null;const lo=declaration.minimum,hi=declaration.maximum;
      const update=()=>{const valid=field.checkValidity()&&field.value!==""&&Number.isFinite(field.valueAsNumber);
        if(valid)parameters[declaration.id]=field.valueAsNumber;else if(declaration.nullable&&field.value==="")parameters[declaration.id]=null;else delete parameters[declaration.id];
        if(range){range.disabled=!valid;if(valid)range.value=field.value;}};
      if(Number.isFinite(lo)&&Number.isFinite(hi)&&hi>lo&&Number.isFinite(hi-lo)){
        range=el("input");range.type="range";range.min=lo;range.max=hi;range.step=field.step;range.setAttribute("aria-label",(declaration.label||words(declaration.id))+" visual adjustment");
        range.oninput=()=>{field.value=range.value;update();};row.append(range);
      }
      field.oninput=update;update(); }
    else if (declaration.type === "boolean") { field = el("input"); field.type = "checkbox"; field.checked = parameters[declaration.id] ?? declaration.default ?? false; field.onchange = () => parameters[declaration.id] = field.checked; }
    else if (declaration.type === "text") { field = el(declaration.multiline ? "textarea" : "input"); if (!declaration.multiline) field.type = "text"; field.value = parameters[declaration.id] ?? declaration.default ?? ""; field.oninput = () => { const tooLong=declaration.maximumCharacters!=null&&[...field.value].length>declaration.maximumCharacters; field.setCustomValidity(tooLong?"Exceeds the native text extent.":""); parameters[declaration.id] = declaration.nullable&&field.value===""?null:field.value; }; }
    else continue;
    if (declaration.default !== undefined && parameters[declaration.id] === undefined) parameters[declaration.id] = declaration.default;
    row.append(field); if (declaration.units) row.append(el("span", declaration.units, "caption")); box.append(row);
  } return box;
}
function validateTaskFields(root){
  for(const field of root.querySelectorAll(".task-parameters input,.task-parameters select,.task-parameters textarea")){
    if(!field.disabled&&!field.reportValidity())throw new Error("Complete the selected native operation controls before continuing.");
  }
}
async function creatorForm(card, action, supplied = {}) {
  const name = Object.entries(card.actions || {}).find(([, candidate]) => candidate === action)?.[0];
  if (!name) throw new Error("This File Creator action is not bound to the selected native object.");
  const prepared = await rpc("derivativeAction", { ...nativePin(card), operation: "prepare", object: card.id, action: name });
  const descriptor = prepared.actionPrompt;
  if (!["nativeCreator", "nativeCollection"].includes(descriptor?.hostOperation)) throw new Error("The selected file did not expose its authorized native construction form.");
  return new Promise((resolve, reject) => {
    const dialog = el("dialog", null, "native-creator-form"), form = el("div", null, "card-body"), values = { ...(descriptor.inputDefaults || {}) },
      instructions = el("textarea", null, "task-instructions"), controls = el("div", null, "actions");
    instructions.placeholder = descriptor.instructionPlaceholder || "Describe the file to construct."; instructions.value = supplied.instruction || "";
    instructions.hidden = descriptor.hideInstruction === true;
    instructions.setAttribute("aria-label", "File construction request");
    form.append(el("h2", descriptor.title || "File Creator"), taskParameters(descriptor.parameterControls, values), instructions);
    for (const field of descriptor.parameterControls || []) {
      const source = field.source, handle = source?.nativeResource; if (!handle?.object || !source.mime) continue;
      const row = el("div", null, "input-asset"); row.append(el("span", field.label || words(field.id)));
      const resource = { ...handle, resource: handle.object, mime: source.mime };
      if (source.mime.startsWith("image/")) { const image = el("img"); image.src = mediaURL(resource, { handle }); image.alt = field.label || "Authorized original"; row.append(image); }
      else if (source.mime.startsWith("audio/")) { const audio = el("audio"); audio.controls = true; audio.preload = "metadata"; audio.src = mediaURL(resource, { handle }); row.append(audio); }
      form.append(row);
    }
    let settled = false;
    const finish = value => { if (!settled) { settled = true; dialog.close(); dialog.remove(); resolve(value); } };
    controls.append(button("Start construction", async node => {
      node.disabled = true;
      try { validateTaskFields(form);const result = await rpc("derivativeAction", { ...nativePin(card), operation: "invoke", object: card.id, action: name,
          inputs: { ...values, instruction: instructions.value }, selection: state.selection }); finish(result); }
      catch (problem) { node.disabled = false; error(problem); }
    }, "primary"), button("Close", () => finish({ state: "cancelled", canonicalWrite: false })));
    dialog.addEventListener("cancel", event => { event.preventDefault(); finish({ state: "cancelled", canonicalWrite: false }); });
    form.append(controls); dialog.append(form); document.body.append(dialog);
    try { dialog.showModal(); } catch (problem) { dialog.remove(); settled = true; reject(problem); }
  });
}
async function durableCreator(initial, box, owner, expanded, automaticallyRun = true) {
  const id = initial.job; if (!id) throw new Error("The native Creator did not return its durable job identity.");
  const section = el("section", null, "native-task"), status = el("p", null, "copy"), detail = el("div", null, "caption"), controls = el("div", null, "actions"), output = el("div");
  section.append(el("h3", "File construction"), status, detail, controls, output); box.append(section);
  let latest = initial, live = true, running = false, stopping = false, opened = "";
  const scope = owner?.viewScope; retain(() => { live = false; stopping = true; }, expanded, scope);
  const terminal = phase => ["complete", "rejected", "cancelled"].includes(phase);
  const promotion=initial.promotion;
  const request = async operation => {
    const value=promotion?await rpc("nativeOriginalCharacter",{operation,namespace:promotion.selection.namespace,revision:promotion.selection.revision,
      expected:promotion.selection.revision,selection:promotion.selection,route:promotion.route,identity:promotion.identity}):
      await rpc("nativeCreator", { operation, job: id, consumerRevision: initial.producerRevision });
    if(operation!=="preview"&&value.job!==id)throw new Error("The returned construction job changed.");
    if(promotion&&(value.promotion?.route!==promotion.route||value.promotion?.identity!==promotion.identity||
      Object.keys(promotion.selection).some(key=>value.promotion?.selection?.[key]!==promotion.selection[key])))throw new Error("The selected original Character job changed.");
    return value;
  };
  const draw = async value => {
    latest = value; if (!live) return;
    status.textContent = `${words(value.phase || "pending")} · ${words(value.derivative || "file")} · checkpoint ${value.sequence ?? 0}`;
    detail.textContent = value.pending ? display(value.pending) : value.published ? "The independently reviewed file has been published." : "Construction, independent native inspection and publication retain separate checkpoints.";
    proceed.disabled = running || terminal(value.phase); pause.disabled = terminal(value.phase); cancel.disabled = terminal(value.phase);
    preview.disabled = running || !value.previewAvailable;
    review.replaceChildren();
    if(value.verification?.witnesses){review.append(el("h4","Independent review"),valueView({verifierNamespace:value.verification.verifierNamespace,verifierRevision:value.verification.verifierRevision,candidateRevision:value.verification.candidateRevision,candidateSha256:value.verification.candidateSha256,independent:value.verification.independent===true,actualExecution:value.verification.actualExecution===true}));for(const [name,witness] of Object.entries(value.verification.witnesses))review.append(el("p",`${words(name)}: ${String(witness.verdict ?? "unknown")}`,"copy"));}
    if(value.uncertainty!=null){review.append(el("h4","Retained uncertainty"),valueView(value.uncertainty));}
    if (value.phase === "complete" && value.targetFile?.hostView && opened !== value.targetFile.revision) {
      opened = value.targetFile.revision; output.replaceChildren(await embeddedFile(value.targetFile, expanded, scope));
    }
  };
  const run = async () => {
    if (running || !live) return; running = true; stopping = false;
    try { await draw(await request("inspect"));
      while (live && !stopping && !terminal(latest.phase)) await draw(await request("advance"));
    } finally { running = false; if (live) await draw(await request("inspect")); }
  };
  const interrupt = async operation => {
    stopping = true;
    if (running) { const result = await fetch("/cancel", { method: "POST", headers: { "X-Asterion": token } }); if (!result.ok) throw new Error("The host could not interrupt the active construction phase."); }
    const value = await request(operation === "cancel" ? "cancel" : "inspect"); await draw(value);
    if (live && operation !== "cancel") detail.textContent = "Paused at the last durable construction checkpoint. Continue retains the exact request, source pins and independent policy.";
  };
  const review=el("section",null,"detail-section");section.insertBefore(review,output);
  const preview=button("Inspect unpublished candidate",async()=>{if(running||!latest.previewAvailable)return;const handle=await request("preview");if(!live)return;opened="";output.replaceChildren(el("p","Private candidate — not admitted or published.","incomplete-note"),await embeddedFile(handle,expanded,scope));});
  const proceed = button("Continue", run, "primary"), pause = button("Pause", () => interrupt("pause")), cancel = button("Cancel construction", () => interrupt("cancel"));
  controls.append(proceed, pause, cancel, preview, button("Refresh", async () => draw(await request("inspect")))); await draw(initial);
  if (automaticallyRun && live && !terminal(latest.phase)) run().catch(error);
}

/** E09 owner review is a contextual Laboratory workspace, not a taxonomy
 * destination. All durable state and identity decisions remain in WP07. */
function researchScope(file, capability) {
  const pin = nativePin(file);
  if (file.profile !== "E09" || capability?.protocol !== "asterion.research-view/1" || capability.available !== true ||
      capability.namespace !== pin.namespace || capability.revision !== pin.revision || pin.outputView || pin.hostView)
    return null;
  return { namespace: pin.namespace, revision: pin.revision, ownerSubmission: capability.ownerSubmission === true,
    canonicalAdmission: capability.canonicalAdmission === true };
}
function researchRequest(scope, run, operation, fields = {}) {
  const allowed = new Set(["start","inspect","advance","review","continueResearch","select","placement","submit","admit","cancel"]);
  if (!allowed.has(operation) || !run || typeof run !== "string") throw new Error("Unbound native research operation.");
  // A browser never submits host receipts, paths, discovery contents, keys
  // or K07 mutation payloads. Those belong to the authorized opening host.
  return rpc("nativeResearch", { ...fields, operation, run, namespace: scope.namespace, consumerRevision: scope.revision }).then(value => {
    if (value.protocol !== "asterion.native-research/1" || value.run !== run || !Number.isSafeInteger(value.sequence) || value.sequence < 0)
      throw new Error("Actual retained research checkpoint does not match this run.");
    return value;
  });
}
function researchChoice(parent, label, options) {
  const row=el("label",label,"parameter"), select=el("select");
  for (const option of options) {const node=el("option",option.label);node.value=String(select.options.length);select.append(node);}
  row.append(select);parent.append(row);
  return {node:select,value:()=>options[Number(select.value)]?.value};
}
function researchCheck(parent,label) {
  const row=el("label",null,"parameter"), input=el("input");input.type="checkbox";
  row.append(input,document.createTextNode(label));parent.append(row);return input;
}
function researchModal(title, build) {
  const dialog=el("dialog",null,"native-creator-form"), pane=el("div",null,"card-body");
  pane.append(el("h2",title));dialog.append(pane);document.body.append(dialog);
  const close=()=>{if(dialog.open)dialog.close();dialog.remove();};
  dialog.addEventListener("cancel",e=>{e.preventDefault();close();});
  try { build(pane,close,dialog);dialog.showModal(); } catch(problem) {close();throw problem;}
  return close;
}
async function researchPortrait(item, mount, alive) {
  const source=item?.source,handle=source?.resource;
  if (!handle?.object || !handle.namespace || !handle.revision || !source.mime?.startsWith("image/") ||
      !/^[0-9a-f]{64}$/.test(source.sha256) || !Number.isSafeInteger(source.bytes) || source.bytes <= 0)
    throw new Error("No exact original portrait resource is retained.");
  const pin=nativePin(handle,handle);
  const actual=await rpc("nativeQuery",{...pin,operation:"resourceInfo",id:handle.object});
  if(actual.info?.sha256!==source.sha256||actual.info?.size!==source.bytes||actual.info?.mime!==source.mime)
    throw new Error("Retained original portrait descriptor changed.");
  if(!alive())return;
  const image=el("img",null,"research-portrait");image.alt="Actual retained original portrait";image.loading="lazy";
  image.src=mediaURL({...handle,resource:handle.object,mime:source.mime},{handle});
  image.onerror=()=>{if(alive())mount.replaceChildren(el("p","Original image cannot be read with the current source grant.","unavailable"));};
  mount.replaceChildren(image,el("p",item.identityVerified===true?"Native identity observation recorded; owner review remains separate.":"Unverified original portrait.","caption"));
}
function showResearchPortrait(item) {
  researchModal("Retained original portrait",(pane,close,dialog)=>{
    const preview=el("div",null,"research-original");pane.append(preview,button("Close",close));
    preview.textContent="Reading actual original…";researchPortrait(item,preview,()=>dialog.isConnected).catch(problem=>{if(dialog.isConnected)unavailable(preview,problem.message);});
  });
}
function launchResearch(scope, mount) {
  const pin={...scope};
  researchModal("Series and character research",(pane,close,dialog)=>{
    const mode=researchChoice(pane,"Research objective",[{label:"Investigate a new series",value:"add-series"},{label:"Update characters in an existing SE",value:"update-characters"}]);
    const input=el("input"), locale=el("input"), previous=el("input");input.type=locale.type=previous.type="text";
    input.placeholder="Series title or exact existing SE identifier";locale.value=navigator.language||"en";
    previous.placeholder="Existing durable run (optional)";
    for(const [label,control] of [["Series reference",input],["Evidence language",locale],["Resume run",previous]]){
      const row=el("label",label,"parameter");row.append(control);pane.append(row);
    }
    const message=el("p","Suggestions are not owner decisions. Canonical admission is a separately authorized operation.","caption");pane.append(message);
    pane.append(button("Open research",async node=>{
      node.disabled=true;
      try{
        const resume=previous.value.trim(),reference=input.value.trim(),language=locale.value.trim();
        if(!resume&&(!reference||!language))throw new Error("Enter the actual series reference and evidence language.");
        const run=resume||"research-"+crypto.randomUUID(), selected=mode.value();
        const fields=resume?{}:{mode:selected,reference,locale:language,...(selected==="update-characters"?{series:reference}:{})};
        const actual=await researchRequest(pin,run,resume?"inspect":"start",fields);
        if(!dialog.isConnected||state.file?.namespace!==pin.namespace||state.file?.revision!==pin.revision||state.section!=="laboratory")return;
        close();mount.replaceChildren();durableResearch(actual,pin,mount);
      }catch(problem){if(dialog.isConnected){message.textContent=problem.message;node.disabled=false;}}
    },"primary"),button("Close",close));
  });
}
function durableResearch(initial,scope,mount) {
  const run=initial.run, section=el("section",null,"native-task research-workspace"), heading=el("h3","Series and character research"),
    status=el("p",null,"copy"), detail=el("p",null,"caption"), controls=el("div",null,"actions"), series=el("div"), roster=el("div");
  section.append(heading,status,detail,controls,series,roster);mount.append(section);
  let latest=initial, live=true, busy=false, offset=0, generation=0;const PAGE=8;
  retain(()=>{live=false;generation++;},false);
  const active=()=>live&&state.file?.namespace===scope.namespace&&state.file?.revision===scope.revision;
  async function change(operation, fields={}) {
    if(busy||!active())return;busy=true;
    const captured=latest;section.setAttribute("aria-busy","true");for(const b of section.querySelectorAll("button"))b.disabled=true;
    try{
      const payload={...fields,...(operation==="inspect"?{}:{expectedSequence:captured.sequence}),
        ...(["select","placement","submit"].includes(operation)?{proposalDigest:captured.proposalDigest}:{})};
      const next=await researchRequest(scope,run,operation,payload);if(!active())return;latest=next;busy=false;draw();
    }catch(problem){if(active()){busy=false;draw();detail.textContent=problem.message;}}
    finally{section.removeAttribute("aria-busy");}
  }
  const decide=(row,decision,choice)=>change("select",{keys:[row.key],decision,...(choice?{identityChoices:{[row.key]:choice}}:{})});
  function inspect(row) {
    researchModal("Candidate evidence",(pane,close)=>{
      pane.append(el("h3",row.name),valueView({aliases:row.aliases,affiliations:row.affiliations,classificationAlternatives:row.classificationAlternatives,
        continuity:row.continuity,transformations:row.transformations,identityAlternatives:row.identityAlternatives,canonicalMatches:row.canonicalMatches,
        evidence:row.evidence,unresolved:row.unresolved,portraitAttributions:row.portraitAttributions,portraitAttributionConflicts:row.portraitAttributionConflicts}));
      for(const [i,item] of (row.portraits||[]).entries())pane.append(button("Inspect original "+(i+1)+" · "+(item.identityVerified?"native observation":"unverified"),()=>showResearchPortrait(item)));
      pane.append(button("Close",close));
    });
  }
  function include(row) {
    const captured=latest.sequence,digest=latest.proposalDigest;
    researchModal("Include "+row.name,(pane,close)=>{
      const matches=row.canonicalMatches?.entries||[], identities=[{label:"Distinct new identity",value:null},
        ...matches.filter(x=>x.lifecycle!=="retired").map(x=>({label:x.canonicalId+" · "+x.canonicalName,value:x.canonicalId}))];
      const identity=researchChoice(pane,"Investigated identity",identities);
      const distinct=researchCheck(pane,"Confirm distinct identity despite existing matches");
      const portraits=row.portraits||[], portrait=researchChoice(pane,"Original portrait for reviewed identity",[
        {label:"Let the native witness choose a compatible verified original",value:null},
        ...portraits.map((x,i)=>({label:"Original "+(i+1)+" · "+(x.identityVerified?"native observation":"unverified"),value:x}))]);
      const preview=el("div",null,"research-original");pane.append(preview);
      let selection=0;portrait.node.onchange=()=>{const token=++selection,item=portrait.value();preview.replaceChildren();
        if(item)researchPortrait(item,preview,()=>preview.isConnected&&token===selection).catch(problem=>{if(preview.isConnected&&token===selection)unavailable(preview,problem.message);});};
      pane.append(button("Inspect selected original",()=>{const item=portrait.value();if(item)showResearchPortrait(item);}));
      const ack=researchCheck(pane,"I explicitly acknowledge unavailable or unresolved visual evidence if no compatible verified portrait exists");
      pane.append(button("Record inclusion",async()=>{
        if(!active()||captured!==latest.sequence||digest!==latest.proposalDigest)throw new Error("Research evidence has changed. Reopen this candidate.");
        const canonicalId=identity.value(), item=portrait.value();
        if(!canonicalId&&matches.length&&!distinct.checked)throw new Error("Explicitly resolve the existing identity alternatives.");
        const choice={mode:canonicalId?"existing":"new",...(canonicalId?{canonicalId}:{distinctFromMatches:distinct.checked}),
          ...(item?{portraitSha256:item.source.sha256}:{}),acknowledgeUnverifiedPortrait:ack.checked};
        close();await decide(row,"include",choice);
      },"primary"),button("Back",close));
    });
  }
  function choosePlacement(placement) {
    const captured=latest.sequence,digest=latest.proposalDigest, names=placement.names||[], matches=placement.canonicalMatches?.entries||[],
      related=placement.relatedCanonicalMatches?.entries||[], relations=placement.relations||[];
    researchModal("Choose series placement",(pane,close)=>{
      const choices=matches.filter(x=>x.lifecycle!=="retired").map(x=>({label:"Existing "+x.canonicalId+" · "+x.canonicalName,value:{mode:"existing",canonicalId:x.canonicalId}}));
      if(latest.objective?.mode==="add-series")for(const name of names){
        choices.push({label:"New independent series · "+name,value:{mode:"new-root",name}});
        for(const entry of related){const parentId=entry.franchise||entry.canonicalId;if(!parentId||entry.lifecycle==="retired")continue;
          for(const [relation,link] of relations.entries())if(!link.contested&&choices.length<256)choices.push({label:"New child "+name+" · "+parentId+" · "+link.role,value:{mode:"new-child",name,parentId,relation}});
        }
      }
      if(!choices.length){unavailable(pane,"No currently investigated series placement is available.");pane.append(button("Close",close));return;}
      const choice=researchChoice(pane,"Actual investigated series choices",choices), distinct=researchCheck(pane,"Confirm a distinct series despite existing alternatives"),
        aliases=names.map(name=>({name,control:researchCheck(pane,"Admit investigated alias: "+name)}));
      pane.append(valueView({relations,canonicalAlternatives:matches,relatedCanonicalMatches:related}));
      pane.append(button("Record placement",async()=>{
        if(!active()||captured!==latest.sequence||digest!==latest.proposalDigest)throw new Error("Research evidence has changed. Reopen placement.");
        const value={...choice.value()};if(value.mode!=="existing"){value.aliases=aliases.filter(x=>x.control.checked).map(x=>x.name);value.distinctFromMatches=distinct.checked;}
        close();await change("placement",{placement:value});
      },"primary"),button("Back",close));
    });
  }
  function draw(){
    if(!active())return;const page=++generation,phase=latest.phase,proposal=latest.proposal,admission=latest.admission,objective=latest.objective||{};
    status.textContent=(objective.reference||"Research")+" · "+words(phase)+" · checkpoint "+latest.sequence+" · Run: "+run;
    detail.textContent=(latest.knowledgeOperationallyAdmitted?"Native report records operational Knowledge admission.":"Research and owner decisions do not themselves establish operational Knowledge.")+
      (latest.boundedFrontierExhausted?" The bounded frontier is exhausted, not a proof of complete research.":"")+
      (latest.boundedStop?" "+display(latest.boundedStop):"")+
      (phase==="awaiting-host"?" Waiting for the opening host's authenticated discovery/acquisition receipt.":"")+
      (admission?.blocked?" "+display(admission.blocked):"")+(latest.recoveryRequiresReplan?" Original-source recovery requires replanning before owner review.":"")+(latest.constructionQueueRenewalRequired?" Construction queue source authority must be renewed.":"");
    controls.replaceChildren(button("Refresh retained checkpoint",()=>change("inspect")));series.replaceChildren();roster.replaceChildren();
    if(phase==="investigating"){controls.append(button("Investigate next native step",()=>change("advance"),"primary"));if(proposal&&!latest.recoveryRequiresReplan)controls.append(button("Review current evidence",()=>change("review")));}
    if(phase==="review"){
      controls.append(button("Continue investigating",()=>change("continueResearch")));
      if(scope.ownerSubmission){const submit=button("Authorize reviewed series and roster",()=>researchModal("Submit owner decisions",(pane,close)=>{
        pane.append(el("p","Authorize only the retained inclusion and exclusion decisions and selected series placement. Unreviewed candidates remain undecided. Canonical admission is separate.","copy"),
          button("Authorize",async()=>{close();await change("submit");},"primary"),button("Back",close));
      }),"primary");submit.disabled=!latest.placementDecision||(latest.staleSelections||[]).length>0||latest.recoveryRequiresReplan===true;controls.append(submit);}
    }
    if(phase==="submitted")controls.append(button("Record authorized selection and learn preferences",()=>change("advance"),"primary"));
    if(["approved","admitting"].includes(phase)&&scope.canonicalAdmission)controls.append(button("Continue authorized canonical admission",()=>change("admit"),"primary"));
    if(["investigating","review","awaiting-host"].includes(phase))controls.append(button("Cancel investigation",()=>researchModal("Cancel investigation?",(pane,close)=>{
      pane.append(el("p","Retained evidence and previous decisions are not silently replaced."),button("Cancel investigation",async()=>{close();await change("cancel");}),button("Back",close));
    })));
    if(latest.sourceRecovery?.length)series.append(el("h4","Retained source recovery"),valueView(latest.sourceRecovery));
    if(latest.withdrawnSelections?.length)series.append(el("h4","Withdrawn selections"),valueView(latest.withdrawnSelections));
    if(admission){series.append(el("h4","Canonical outcome"),el("p","Canonical write: "+(latest.canonicalWrite?"recorded":"not recorded")+" · External canonical write: "+(latest.externalCanonicalWrite?"recorded":"not recorded"),"caption"));if(admission.series)series.append(el("p",display(admission.series)));
      series.append(el("p",Object.keys(admission.characters||{}).length+" actual Character admission records; operational construction remains separate.","caption"));}
    if(!proposal)return;
    const placement=proposal.placement||{};series.append(el("h4","Series placement"));
    if(latest.placementDecision)series.append(valueView(latest.placementDecision));
    if(phase==="review"&&scope.ownerSubmission&&!latest.recoveryRequiresReplan)series.append(button("Choose investigated series placement",()=>choosePlacement(placement)));
    const candidates=proposal.candidates||[], stale=latest.staleSelections||[];
    roster.append(el("h4",candidates.length+" investigated candidates"),el("p",stale.length+" selections require renewed review.","caption"));
    if(phase==="review"&&scope.ownerSubmission)for(const key of stale.filter(k=>!candidates.some(c=>c.key===k)).slice(0,PAGE))
      roster.append(button("Withdraw disappeared selection "+key,()=>decide({key},"undecided")));
    offset=Math.min(offset,Math.max(0,Math.floor((candidates.length-1)/PAGE)*PAGE));
    const grid=el("div",null,"research-roster");
    for(const row of candidates.slice(offset,offset+PAGE)){
      const card=el("article",null,"card-body research-candidate"),original=el("div",null,"research-original"),portraits=row.portraits||[];
      const first=portraits.find(x=>x.identityVerified===true)||portraits[0];
      if(first){original.append(el("p","Reading actual retained portrait…","caption"));researchPortrait(first,original,()=>active()&&page===generation&&original.isConnected).catch(problem=>{if(active()&&page===generation)unavailable(original,problem.message);});}
      else unavailable(original,"No retained original portrait.");
      card.append(original,el("h3",row.name),el("p",[row.classification||"Unresolved",row.identityConfidence,row.visualConfidence].filter(Boolean).map(words).join(" · "),"caption"),
        el("p","Affiliation: "+display(row.affiliations)+" · Continuity: "+display(row.continuity),"copy"),
        el("p","Owner decision: "+words(latest.decisions?.[row.key]||"undecided")+" · Suggestion: "+words(row.recommendation?.suggestion||"undecided"),"copy"),
        button("Inspect candidate evidence and portrait alternatives",()=>inspect(row)));
      if(phase==="review"&&scope.ownerSubmission&&!latest.recoveryRequiresReplan)card.append(button("Include with identity and portrait review",()=>include(row),"primary"),button("Exclude",()=>decide(row,"exclude")),button("Leave undecided",()=>decide(row,"undecided")));
      grid.append(card);
    }
    roster.append(grid);const nav=el("div",null,"actions");
    if(offset>0)nav.append(button("Previous candidates",()=>{offset=Math.max(0,offset-PAGE);draw();}));
    if(offset+PAGE<candidates.length)nav.append(button("Next candidates",()=>{offset+=PAGE;draw();}));
    roster.append(nav);
  }
  draw();
}

async function durableCollection(initial, box, owner, expanded, automaticallyRun = true) {
  const id = initial.run; if (!id) throw new Error("The actual native collection has no durable identity.");
  const section = el("section", null, "native-task"), status = el("p", null, "copy"), detail = el("div", null, "caption"), controls = el("div", null, "actions"), entries = el("div"), output = el("div");
  section.append(el("h3", "Character collection maintenance"), status, detail, controls, entries, output); box.append(section);
  let latest = initial, live = true, running = false, stopping = false, after = null;
  retain(() => { live = false; stopping = true; }, expanded, owner?.viewScope);
  const request = (operation, fields = {}) => rpc("nativeCollection", { operation, run: id, consumerRevision: initial.producerRevision, ...fields });
  const draw = value => { latest = value; if (!live) return;
    const counts = value.counts || {}; status.textContent = value.populationComplete ? "The complete population passed its independent requirements and current association inspection." :
      `${value.entries ?? 0} canonical entries enumerated${value.expected == null ? "" : " of " + value.expected} · ${Object.entries(counts).filter(([, n]) => n).map(([name, n]) => `${n} ${words(name)}`).join(" · ")}`;
    proceed.disabled = running || value.status === "cancelled" || value.populationComplete; pause.disabled = value.status === "cancelled"; cancel.disabled = value.status === "cancelled";
  };
  const run = async () => { if (running || !live) return; running = true; stopping = false;
    try { let value = await request("inspect"); if (value.status === "paused") value = await request("resume"); draw(value);
      let recovery = null; do { const result = await request("retry", { after: recovery, limit: 16 });
        if ((result.recovery || []).some(item => item.status === "retry-limit")) { detail.textContent = "An interrupted item reached its granted retry limit. Its evidence and candidate remain retained."; return; }
        recovery = result.complete ? null : result.after; } while (live && !stopping && recovery != null);
      while (live && !stopping && latest.status !== "cancelled" && !latest.populationComplete) {
        if (!latest.enumerated) { await request("enumerate"); draw(await request("inspect")); continue; }
        const step = await request("advance"); draw(await request("inspect"));
        if (step.advanced !== true) {
          detail.textContent = step.reason || "Some entries need current source access, owner authority or further independent evidence.";
          let inspected; do { inspected = await request("sweep"); detail.textContent = `Inspecting current associations: ${inspected.sweep?.verified ?? 0} verified of ${inspected.sweep?.expected ?? 0}.`; }
          while (live && !stopping && inspected.sweep?.traversed !== true);
          draw(await request("inspect")); break;
        }
        detail.textContent = `${step.identity || "Character"} · ${words(step.phase || step.status || "in progress")}`;
      }
    } finally { running = false; if (live) draw(await request("inspect")); }
  };
  const interrupt = async operation => { stopping = true;
    if (running) { const result = await fetch("/cancel", { method: "POST", headers: { "X-Asterion": token } }); if (!result.ok) throw new Error("The host could not interrupt the active collection stage."); }
    draw(await request(operation)); detail.textContent = operation === "pause" ? "Paused. Original evidence, existing identities and completed files remain retained." : "Cancelled. Independently published files remain preserved.";
  };
  const page = async () => { const result = await request("list", { after, limit: 16 }); after = result.after;
    entries.replaceChildren(); for (const item of result.entries || []) { const row = el("article", null, "card-body"); row.append(el("strong", item.identity), el("p", words(item.status) + (item.taskStatus ? " · " + words(item.taskStatus) : ""), "copy"));
      if (item.reason) row.append(el("p", item.reason, "caption")); if (item.inspection?.reason) row.append(el("p", item.inspection.reason, "caption"));
      if (["unavailable", "paused"].includes(item.status) || item.taskStatus === "paused") row.append(button("Retry with current access", async () => { await request("retry", { identity: item.identity }); draw(await request("inspect")); }));
      if (["associated", "unchanged"].includes(item.status)) row.append(button("Open Character", async () => { const actual = await request("inspectEntry", { identity: item.identity }); output.replaceChildren(await embeddedFile(actual.targetFile, expanded, owner?.viewScope)); })); entries.append(row); }
    more.hidden = result.complete === true;
  };
  const proceed = button("Continue", run, "primary"), pause = button("Pause", () => interrupt("pause")), cancel = button("Cancel maintenance", () => interrupt("cancel")), more = button("More entries", page);
  controls.append(proceed, pause, cancel, button("Refresh", async () => draw(await request("inspect"))), button("Inspect entries", async () => { after = null; entries.replaceChildren(); await page(); }), more); more.hidden = true;
  draw(initial); if (automaticallyRun && live && !latest.populationComplete && latest.status !== "cancelled") run().catch(error);
}
function nativeProducer(card, suppliedOffers = null, suppliedRole = null) {
  const file = card.fileView || state.file, semanticRole = suppliedRole || card.native.producerRole, box = el("label", "Production executable", "producer-binding"), select = el("select"), note = el("p", null, "caption");
  const candidates = suppliedOffers || file.contextualOffers || (file.clips || []).flatMap(clip => (clip.offers || []).map(offer => ({ ...clip, ...offer }))), unique = new Map();
  for (const offer of candidates) {
    const roles = offer.contract?.inputs || {}, constructionRole = offer.constructionRole || Object.keys(roles).find(name => roles[name].semantic_id === semanticRole);
    if (!constructionRole || roles[constructionRole]?.semantic_id !== semanticRole || !offer.namespace || !offer.revision || !offer.operation) continue;
    unique.set(`${offer.namespace}:${offer.revision}:${offer.operation}`, { ...offer, constructionRole });
  }
  const offers = [...unique.values()], empty = el("option", offers.length ? "Choose a compatible executable" : "No compatible executable is attached"); empty.value = ""; select.append(empty);
  for (const [index, offer] of offers.entries()) { const option = el("option", offer.label || offer.title || `${offer.profile || "Executable"} · ${offer.operation}`); option.value = String(index); option.disabled = offer.bindingStatus !== "bound"; if (offer.reason) option.title = offer.reason; select.append(option); }
  const choose = () => { const offer = select.value === "" ? null : offers[Number(select.value)]; if (!offer) { card.taskProducer = null; note.textContent = offers.length ? "Choose the executable that will realize this native construction." : "Attach a compatible executable with a scoped construction capability to use this Laboratory."; return; }
    if (offer.bindingStatus !== "bound") { card.taskProducer = null; note.textContent = offer.reason || "This native operation has no admitted scoped binding."; return; }
    card.taskProducer = offer; note.textContent = "This native role is bound to the attached executable."; };
  select.onchange = choose; const admitted = offers.map((offer, index) => ({ offer, index })).filter(row => row.offer.bindingStatus === "bound"); if (admitted.length === 1) select.value = String(admitted[0].index); choose(); box.append(select, note); return box;
}
function nativeCooperation(card, slot) {
  const file = card.fileView || state.file, box = el("fieldset", null, "producer-binding"), legend = el("legend", slot.label || words(slot.id)); box.append(legend);
  const candidates = slot.offers || file.contextualOffers || (file.clips || []).flatMap(clip => (clip.offers || []).map(offer => ({ ...clip, ...offer }))), unique = new Map();
  for (const offer of candidates) {
    if (offer.bindingStatus !== "bound" || !offer.binding || !offer.namespace || !offer.revision || !offer.operation || !offer.lease) continue;
    const roles = Object.values(offer.contract?.inputs || {});
    if (offer.semanticRole !== slot.semanticRole || !roles.some(role => role.semantic_id === slot.semanticRole)) continue;
    if (slot.requiredFingerprint && offer.binding.requirement !== slot.requiredFingerprint) continue;
    if (slot.requiresQuery && !(offer.grantedOperations || []).includes("query")) continue;
    unique.set(`${offer.namespace}:${offer.revision}:${offer.operation}`, offer);
  }
  const offers = [...unique.values()], selected = new Set(), controls = [], driverPanels = [], driverSelections = new Map(), periodSelections = new Map(), intensitySelections = new Map(), knowledgeSelections = new Map(), drawings = [];
  card.taskCooperation ||= {}; card.taskCooperation[slot.id] = { slot, offers, selected, driverSelections, periodSelections, intensitySelections, knowledgeSelections, drawings };
  for (const [index, offer] of offers.entries()) {
    const row = el("label"), field = el("input"); field.type = "checkbox";
    const driverPanel = el("fieldset",null,"motion-drivers");driverPanel.hidden=true;driverPanels.push(driverPanel);
    if(Array.isArray(offer.driverChoices)){
      driverPanel.append(el("legend","Movements and affected source regions"));
      const chosen=new Set(offer.driverChoices.map(driver=>driver.id));driverSelections.set(index,chosen);
      const periods=new Map();periodSelections.set(index,periods);
      const intensities=new Map();intensitySelections.set(index,intensities);
      for(const driver of offer.driverChoices){
        const label=el("label"), pick=el("input");pick.type="checkbox";pick.checked=true;
        const periodPane=el("div",null,"motion-period"), intensityPane=el("div",null,"motion-intensity");
        pick.onchange=()=>{if(pick.checked)chosen.add(driver.id);else chosen.delete(driver.id);periodPane.hidden=!pick.checked;intensityPane.hidden=!pick.checked;};
        label.append(pick,el("span",driver.label||driver.id));driverPanel.append(label);
        const info=[driver.effect,driver.target==null?null:"Affected source region: "+(typeof driver.target==="string"?driver.target:JSON.stringify(driver.target)),
          driver.period==null?null:"Period: "+JSON.stringify(driver.period),driver.periodInterval==null?null:"Allowed: "+JSON.stringify(driver.periodInterval),
          driver.dependencies?.length?"Requires: "+driver.dependencies.join(", "):null].filter(Boolean).join(" · ");
        if(info)driverPanel.append(el("p",info,"caption"));
        if(Array.isArray(driver.periodOptions)&&driver.periodOptions.length){
          const label=el("label","Cycle period"), field=el("input"), caption=el("output","Automatic (within native interval)");
          field.type="range";field.min="0";field.max=String(driver.periodOptions.length);field.step="1";field.value="0";
          field.setAttribute("aria-label","Exact cycle period for "+(driver.label||driver.id));
          field.oninput=()=>{
            const option=Number(field.value);
            if(!option){periods.delete(driver.id);caption.textContent="Automatic (within native interval)";return;}
            const pair=driver.periodOptions[option-1];
            if(!Array.isArray(pair)||pair.length!==2||!pair.every(n=>Number.isSafeInteger(n)&&n>0))throw new Error("Unrepresentable exact Motion period");
            periods.set(driver.id,pair);caption.textContent=(pair[0]/pair[1]).toPrecision(4)+" s ("+pair.join("/")+" s)";
          };
          label.append(field,caption);periodPane.append(label);driverPanel.append(periodPane);
        }
        const intensity=driver.intensityControl;
        if(intensity&&Number.isFinite(intensity.minimum)&&Number.isFinite(intensity.maximum)&&intensity.maximum>intensity.minimum){
          const label=el("label","Movement intensity"), slider=el("input"), exact=el("input"), note=el("output","Original amplitude (1×)");
          slider.type="range";slider.min="0";slider.max="1000";slider.step="1";
          exact.type="number";exact.min=String(intensity.minimum);exact.max=String(intensity.maximum);exact.step="any";exact.value="1";
          slider.setAttribute("aria-label","Movement intensity for "+(driver.label||driver.id));exact.setAttribute("aria-label","Exact intensity multiplier for "+(driver.label||driver.id));
          const synchronize=()=>{
            const n=exact.value.trim()===""?NaN:Number(exact.value);
            if(!Number.isFinite(n)||n<intensity.minimum||n>intensity.maximum){intensities.set(driver.id,NaN);note.textContent="Outside authored intensity interval";return;}
            slider.value=String(Math.round((n-intensity.minimum)/(intensity.maximum-intensity.minimum)*1000));
            if(n===1)intensities.delete(driver.id);else intensities.set(driver.id,n);
            note.textContent=n===1?"Original amplitude (1×)":n+"× authored harmonic amplitude";
          };
          exact.oninput=synchronize;slider.oninput=()=>{exact.value=String(intensity.minimum+(intensity.maximum-intensity.minimum)*Number(slider.value)/1000);synchronize();};
          synchronize();label.append(slider,exact,note);intensityPane.append(label);driverPanel.append(intensityPane);
        }
      }
    }
    if(slot.id==="characterSources"&&Array.isArray(offer.knowledgeChoices)){
      driverPanel.append(el("legend","Character features"));
      const picked=new Map();knowledgeSelections.set(index,picked);
      const filter=el("input");filter.type="search";filter.placeholder="Find a feature";filter.setAttribute("aria-label","Find actual Character features");
      const entries=el("div",null,"knowledge-feature-list"),count=el("p","0 selected","caption");
      for(const feature of offer.knowledgeChoices){
        const label=el("label"),check=el("input");check.type="checkbox";
        const representation=el("select");representation.setAttribute("aria-label","Representation of "+(feature.label||feature.id));
        const all=el("option","All corresponding representations");all.value="";representation.append(all);
        for(const row of feature.representations||[]){const option=el("option",row.label||row.id);option.value=row.id;representation.append(option);}
        representation.disabled=true;
        check.onchange=()=>{if(check.checked)picked.set(feature.id,representation.value||null);else picked.delete(feature.id);representation.disabled=!check.checked;count.textContent=picked.size+" selected";};
        representation.onchange=()=>{if(check.checked)picked.set(feature.id,representation.value||null);};
        label.dataset.search=[feature.label,feature.role,feature.id].filter(Boolean).join(" ").toLowerCase();
        label.append(check,el("span",feature.label||feature.id),representation);entries.append(label);
      }
      filter.oninput=()=>{const q=filter.value.trim().toLowerCase();for(const row of entries.children)row.hidden=!row.dataset.search.includes(q);};
      driverPanel.append(filter,count,entries);
    }else if(slot.id==="themeSource"&&Array.isArray(offer.knowledgeChoices)){
      driverPanel.append(el("legend","Theme version"));
      const select=el("select");select.setAttribute("aria-label","Exact Theme version");
      const empty=el("option","Choose version");empty.value="";select.append(empty);
      for(const version of offer.knowledgeChoices){const option=el("option",version.label||version.id);option.value=version.id;select.append(option);}
      select.onchange=()=>knowledgeSelections.set(index,select.value);
      knowledgeSelections.set(index,"");
      driverPanel.append(select,el("p","Construct the first verified feasible native state within the actual search grant.","caption"));
    }else if(slot.id==="styleKnowledgeSource"){
      const subject=el("select"),features=el("div",null,"knowledge-feature-list"),preview=el("img");
      subject.setAttribute("aria-label","Actual native Art Style subject");preview.alt="Retained native subject";preview.hidden=true;
      const theme=el("option","Use constructed Theme or already bound native subject");theme.value="";subject.append(theme);
      for(const [i,row] of (offer.retainedSubjectChoices||[]).entries()){const option=el("option",row.label||row.handle.object);option.value=i;subject.append(option);}
      const chosen={source:null,protected:new Set()};knowledgeSelections.set(index,chosen);
      subject.onchange=()=>{
        features.replaceChildren();chosen.protected.clear();
        const row=subject.value===""?null:offer.retainedSubjectChoices[Number(subject.value)];chosen.source=row?.handle||null;
        preview.hidden=!row?.resource;if(row?.resource)preview.src=mediaURL({resource:row.resource,mime:row.mime},{handle:row.handle});else preview.removeAttribute("src");
        for(const id of row?.protectedFeatureChoices||[]){const check=el("input"),label=el("label");check.type="checkbox";check.onchange=()=>{if(check.checked)chosen.protected.add(id);else chosen.protected.delete(id);};label.append(check,el("span",id));features.append(label);}
      };
      driverPanel.append(el("p","Apply this Art Style to an actual retained native depiction or constructed Theme.","caption"),subject,preview,el("p","Protect existing native features","caption"),features);
    }
    field.onchange = () => {
      if(field.checked){if(!slot.multiple){selected.clear();controls.forEach((other,i)=>{if(other!==field){other.checked=false;driverPanels[i].hidden=true;}});}selected.add(index);}
      else selected.delete(index);
      driverPanel.hidden=!field.checked||!(driverSelections.has(index)||knowledgeSelections.has(index));
    };
    controls.push(field); row.append(field, el("span", offer.title || `${offer.profile || "Knowledge"} · ${offer.namespace}`)); box.append(row,driverPanel);
    if (slot.nativeVectorResultChoice) {
      const available = offer.vectorDrawingOptions || [], pane = el("div", null, "view-controls"),
        painting = el("select"), layer = el("select");
      painting.setAttribute("aria-label", "Saved drawing"); layer.setAttribute("aria-label", "Layer to animate");
      for (const [index, record] of available.entries()) {
        const option = el("option", record.title); option.value = String(index); painting.append(option);
      }
      const selectLayer = () => {
        layer.replaceChildren();
        for (const paint of available[Number(painting.value)]?.layers || []) {
          const option = el("option", paint.label); option.value = String(paint.value); layer.append(option);
        }
      };
      painting.onchange = selectLayer; selectLayer(); pane.hidden = true; pane.append(painting, layer); box.append(pane);
      const toggle = field.onchange;
      field.onchange = () => { toggle(); for (const [at, drawing] of drawings.entries()) if (drawing) drawing.pane.hidden = !selected.has(at); };
      drawings[index] = { available, painting, layer, pane };
      if (!available.length) { field.disabled = true; box.append(el("p", "No compatible saved editable drawing found.", "caption")); }
    } else if (slot.nativeRetainedSceneChoice) {
      const available = offer.retainedSceneOptions || [], pane = el("div", null, "view-controls"), scene = el("select");
      scene.setAttribute("aria-label", "Saved editable 3D scene");
      for (const [at, record] of available.entries()) {
        const option = el("option", record.title); option.value = String(at); scene.append(option);
      }
      pane.hidden = true; pane.append(scene); box.append(pane);
      const toggle = field.onchange;
      field.onchange = () => { toggle(); for (const [at, pick] of drawings.entries()) if (pick) pick.pane.hidden = !selected.has(at); };
      drawings[index] = { available, scene, pane };
      if (!available.length) { field.disabled = true; box.append(el("p", "No saved editable 3D scene found in this clip.", "caption")); }
    }
  }
  if (!offers.length) box.append(el("p", "Attach a compatible Knowledge file to make a selection.", "caption"));
  return box;
}
function cooperationInputs(card) {
  const result = {};
  for (const { slot, offers, selected, driverSelections, periodSelections, intensitySelections, knowledgeSelections, drawings } of Object.values(card.taskCooperation || {})) {
    if (slot.required && !selected.size) throw new Error(`Choose ${slot.label || words(slot.id)} before continuing.`);
    if ((!slot.multiple && selected.size > 1) || (slot.maximumSelections !== undefined && selected.size > slot.maximumSelections)) throw new Error(`Too many files selected for ${slot.label || words(slot.id)}.`);
    const handles = [...selected].sort((a, b) => a - b).map(index => {
      const offer = offers[index], handle = {};
      for (const key of ["namespace", "revision", "operation", "lease", "lease_epoch", "generation", "selector", "binding", "object"]) if (offer[key] !== undefined) handle[key] = offer[key];
      for (const key of Object.keys(slot.requiredRelatedContracts || {})) {
        if (!offer[key]) throw new Error(`The related ${key} operation is unavailable.`);
        handle[key] = offer[key];
      }
      if(driverSelections?.has(index)){
        const chosen=driverSelections.get(index);
        if(!chosen.size)throw new Error("Select at least one movement in "+(offer.title||"Motion"));
        for(const driver of offer.driverChoices)if(chosen.has(driver.id))for(const dependency of driver.dependencies||[]){
          if(!chosen.has(dependency))throw new Error((driver.label||driver.id)+" requires "+dependency);
        }
        handle.drivers=offer.driverChoices.filter(driver=>chosen.has(driver.id)).map(driver=>driver.id);
        const periods=Object.fromEntries([...(periodSelections?.get(index)||new Map())].filter(([id])=>chosen.has(id)));
        if(Object.keys(periods).length)handle.periods=periods;
        const intensities=Object.fromEntries([...(intensitySelections?.get(index)||new Map())].filter(([id])=>chosen.has(id)));
        if(Object.values(intensities).some(value=>!Number.isFinite(value)))throw new Error("Enter an intensity within the actual Motion interval.");
        if(Object.keys(intensities).length)handle.intensities=intensities;
      }
      if (slot.nativeVectorResultChoice) {
        const pick = drawings[index], record = pick.available[Number(pick.painting.value)], layer = Number(pick.layer.value);
        if (!record?.object || !record.layers?.some(option => option.value === layer)) throw new Error("Choose a saved drawing and a layer.");
        result.drawingObject = record.object; result.vectorLayer = layer;
      } else if (slot.nativeRetainedSceneChoice) {
        const pick = drawings[index], record = pick?.available[Number(pick.scene.value)];
        if (!record?.object) throw new Error("Choose a saved editable 3D scene.");
        result.retainedSceneObject = record.object;
      }
      return handle;
    });
    result[slot.id] = slot.multiple ? handles : handles[0] || null;
    if(slot.id==="characterSources"){
      result.characterSelections=[];
      for(const index of selected){
        const offer=offers[index],picked=knowledgeSelections?.get(index);
        if(!(picked instanceof Map)||!picked.size)throw new Error("Choose actual features of each selected Character.");
        for(const feature of offer.knowledgeChoices)if(picked.has(feature.id))
          result.characterSelections.push({namespace:offer.namespace,revision:offer.revision,feature:feature.id,representation:picked.get(feature.id),conditioningPaths:[]});
      }
    }else if(slot.id==="themeSource"){
      result.themeSelection=null;
      if(selected.size){
        const index=[...selected][0],offer=offers[index],version=knowledgeSelections?.get(index);
        if(!version||!offer.themeSearch||!offer.knowledgeChoices.some(row=>row.id===version))throw new Error("Choose an actual Theme version.");
        result.themeSelection={version,context:{},conditioningPaths:[],directRealization:"conditioning",...offer.themeSearch};
      }
    }else if(slot.id==="styleKnowledgeSource"){
      const chosen=selected.size?knowledgeSelections.get([...selected][0]):null;
      result.styleSelection=chosen?{subject:null,subjectSource:chosen.source,subjectPath:"",protectedFeatures:[...chosen.protected],conditioningPaths:[],directRealization:"conditioning"}:null;
    }
  }
  return result;
}
function producerInputs(offer, task) {
  const declared = offer.contract.inputs, result = {}, defaults = offer.inputs || offer.inputDefaults || offer.defaults || {};
  for (const name of Object.keys(declared)) {
    if (name === offer.constructionRole || ["instruction", "seed", "revision"].includes(name)) continue;
    if (name === "nativeInputs") result[name] = task.inputs;
    else if (name === "deterministic") result[name] = false;
    else if (task.parameters[name] !== undefined) result[name] = task.parameters[name];
    else if (defaults[name] !== undefined) result[name] = defaults[name];
    else if (!(offer.contract.preconditions || []).some(predicate => predicate.op === "present" && predicate.value?.path === `/${name}`)) result[name] = null;
    else throw new Error(`The selected executable requires its declared ${words(name)} input.`);
  }
  return result;
}
async function durableTask(result, box, owner, expanded, automaticallyRun = true, comparisonOriginal = null, rasterCohort = null) {
  const id = result.task?.id; if (!id) throw new Error("The scheduler returned no actual task identity.");
  const section = el("section", null, "native-task"), heading = el("h3", "Retained production task"),
    stateText = el("p", null, "caption"), detail = el("p", null, "copy"), controls = el("div", null, "actions"), output = el("div", null, "operation-result"), pin = nativePin(owner);
  stateText.setAttribute("role", "status"); stateText.setAttribute("aria-live", "polite"); section.append(heading, stateText, detail, controls, output); box.append(section);
  let live = true, running = false, stopping = false, latest = result, renderedCheckpoint = null;
  retain(() => { live = false; stopping = true; }, expanded, owner.viewScope);
  const request = (operation, extra = {}) => rpc("derivativeTask", { ...pin, operation, task: id, ...extra });
  const draw = async value => {
    latest = value; if (!live) return; const task = value.task || {}, checkpoint = value.checkpoint || {};
    stateText.textContent = `${words(task.status || "pending")} · retained stage ${task.stage ?? checkpoint.stage ?? 0}${checkpoint.phase ? " · " + words(checkpoint.phase) : ""}`;
    proceed.disabled = running || ["completed", "cancelled", "invalidated", "failed"].includes(task.status);
    pause.disabled = !running && !["queued", "running"].includes(task.status); cancel.disabled = ["completed", "cancelled", "invalidated"].includes(task.status);
    if (task.status === "completed" && renderedCheckpoint !== task.checkpoint) {
      const restored = await request("result"); if (!live) return; output.replaceChildren();
      const rendered = await operationOutputs(restored, output, owner, expanded, rasterCohort); if (!rendered) output.append(valueView(restored));
      if(comparisonOriginal&&restored.reinspection?.scope==="same-native-evidence-reinspection"){
        const originals=(comparisonOriginal.outputs||[]).filter(row=>row.object),alternatives=(restored.outputs||[]).filter(row=>row.object);
        for(const row of originals)output.append(button("Verify protected reinspection comparison",async()=>{const original=await resolveCard(row,owner);await protectedRecognitionReview(original,alternatives,0);}));
      }
      if(restored.reinspection?.scope==="same-native-evidence-reinspection"&&restored.reinspection.task===id){
        const inquiry=el("textarea");inquiry.setAttribute("aria-label","Reinspection instruction");inquiry.placeholder="Describe the observation, ambiguity or identity evidence you want reconsidered";
        output.append(el("p","Reinspect the same captured originals and pinned Knowledge. This creates a separate evidence candidate; it does not assert protected-field equality or change canonical facts.","caption"),inquiry,
          button("Reinspect retained evidence",async node=>{const instruction=inquiry.value.trim();if(!instruction)throw new Error("Describe the evidence to reconsider.");
            node.disabled=true;try{const submitted=await request("reinspect",{instruction});
              if(submitted.protocol!=="asterion.action-task/1"||!submitted.task?.id)throw new Error("No actual reinspection task was admitted.");
              await durableTask(submitted,box,owner,expanded,true,restored);
            }finally{if(live)node.disabled=false;}
          }));
      }
      if(restored.variation?.scope==="same-native-request-fresh-seed"&&restored.variation.task===id){
        output.append(button("Generate another variation from the same inputs",async node=>{
          node.disabled=true;
          try{
            const submitted=await request("variation");
            if(submitted.protocol!=="asterion.action-task/1"||!submitted.task?.id)throw new Error("No actual variation task was admitted.");
            // Preserve the original output alongside the new durable task.
            await durableTask(submitted,box,owner,expanded,true,null,rasterCohort);
          }finally{if(live)node.disabled=false;}
        }));
      }
      renderedCheckpoint = task.checkpoint; detail.textContent = "The complete output and its original execution evidence are retained. Canonical publication is a separate action.";
    }
  };
  const run = async () => {
    if (running || !live) return; running = true; stopping = false; proceed.disabled = true;
    try {
      let value = await request("recover");
      if (value.task?.status === "paused") value = await request("resume");
      await draw(value);
      while (live && !stopping && latest.task?.status === "queued") {
        detail.textContent = "Computing the next bounded stage. Pause or cancel keeps the last durable checkpoint.";
        const stage = await request("run");
        value = await request("state"); await draw(value);
        if (stage.reason?.error) { detail.textContent = stage.reason.error; break; }
        if (stage.executed === false || stage.stageExecuted !== true) { detail.textContent = "The task is waiting for its recorded dependencies or resource reservation."; break; }
      }
    } finally { running = false; if (live) await draw(await request("state")); }
  };
  const interrupt = async operation => {
    stopping = true;
    if (running) { const interrupted = await fetch("/cancel", { method: "POST", headers: { "X-Asterion": token } });
      if (!interrupted.ok) throw new Error("The host could not signal the active native stage."); }
    const value = await request(operation); await draw(value);
    if (live) detail.textContent = operation === "cancel" ? "The task was cancelled. No unfinished stage was promoted." : "Paused at the last durable stage. Continue resumes the same recorded inputs and source revisions.";
  };
  const proceed = button("Continue", run, "primary"), pause = button("Pause", () => interrupt("pause")), cancel = button("Cancel task", () => interrupt("cancel")),
    refresh = button("Refresh", async () => draw(await request("state")));
  controls.append(proceed, pause, cancel, refresh); await draw(result);
  if (automaticallyRun && live && latest.task?.status === "queued") run().catch(error);
}
function retainedTasks(card, output, expanded) {
  if (!state.capabilities?.tasks) return null;
  const history = el("section", null, "native-task-history"), list = el("div"), load = button("Retained tasks", async () => { cursor = null; list.replaceChildren(); await page(); });
  let cursor = null;
  const more = button("More tasks", async () => page()); more.hidden = true;
  const page = async () => {
    const result = await rpc("derivativeTask", { ...nativePin(card), operation: "list", object: card.id, after: cursor, limit: 16 }); cursor = result.after;
    for (const row of result.tasks || []) { const entry = el("div", null, "actions");
      entry.append(el("span", `${row.instruction || words(row.action)} · ${words(row.task.status)} · stage ${row.task.stage}`), button("Open task", async () => {
        const actual = await rpc("derivativeTask", { ...nativePin(card), operation: "state", task: row.task.id });
        output.replaceChildren(); await durableTask(actual, output, card, expanded, false);
      })); list.append(entry); }
    more.hidden = result.complete === true; if (!list.children.length && result.complete) list.append(el("p", "No retained tasks for this native action object.", "caption"));
  };
  history.append(load, list, more); return history;
}
function retainedMethodologyInspection(handle, owner, expanded){
  const box=el("details",null,"native-details"),content=el("div",null,"detail-section"),promotion=el("div",null,"actions"),work=el("div");
  box.append(el("summary","Inspect native construction and provenance"),promotion,content,work);
  const selection=Object.fromEntries(["namespace","revision","task","checkpoint","stage","index"].map(key=>[key,handle[key]]));
  const promotionRequest=(operation,extra={})=>rpc("nativeOriginalCharacter",{operation,namespace:selection.namespace,revision:selection.revision,
    expected:selection.revision,selection,...extra});
  async function preparePromotion(){
    promotion.replaceChildren();
    const offer=await promotionRequest("prepare");
    if(!offer.available||owner.viewScope?.disposed)return;
    if(offer.protocol!=="asterion.original-character/1"||Object.keys(selection).some(key=>offer.selection?.[key]!==selection[key])||!offer.routes?.length)
      throw new Error("The original Character offer does not bind this retained candidate.");
    const inventory=offer.originalInventory;
    if(inventory?.schema!=="asterion.original-character-source-inventory/1"||!inventory.completeNativeEnvelopeRetained||inventory.claimsCanonicalTruth!==false||!/^([a-f0-9]{64})$/.test(offer.sourceRoot)||!Array.isArray(inventory.rows)||!inventory.rows.length||inventory.rows.length>4096||inventory.rows.some(row=>typeof row.sourcePointer!=="string"||!row.sourcePointer.startsWith("/")||typeof row.role!=="string"||typeof row.contextEligible!=="boolean"||!/^([a-f0-9]{64})$/.test(row.digest)||!Number.isSafeInteger(row.nativeBytes)||row.nativeBytes<0))throw new Error("The producer has not exposed the authenticated original source inventory.");
    if(digest!==null&&digest!==offer.sourceRoot)throw new Error("Original source inventory does not match the retained construction.");
    digest=offer.sourceRoot;
    promotion.append(button("Create independent Character Knowledge",()=>{
      const dialog=el("dialog",null,"native-creator-form"),form=el("div",null,"card-body"),route=el("select"),name=el("input");
      name.type="text";name.maxLength=256;name.placeholder="Character name";name.setAttribute("aria-label","Character name");
      route.setAttribute("aria-label","Authorized File Creator destination");
      for(const row of offer.routes){const option=el("option",row.title);option.value=row.route;route.append(option);}
      const setIdentity=()=>{const chosen=offer.routes.find(row=>row.route===route.value);name.value=chosen?.identity??"";name.disabled=chosen?.identityFixed===true;};
      route.addEventListener("change",setIdentity);setIdentity();
      const controls=el("div",null,"actions");
      controls.append(button("Create or reopen job",async node=>{
        if(!name.value.trim())throw new Error("Enter the Character name.");node.disabled=true;
        try{
          const initial=await promotionRequest("start",{route:route.value,identity:name.value.trim()});
          if(initial.protocol!=="asterion.native-creator/1"||initial.promotion?.route!==route.value||
            Object.keys(selection).some(key=>initial.promotion?.selection?.[key]!==selection[key]))throw new Error("No exact original Character construction job was admitted.");
          dialog.close();dialog.remove();if(owner.viewScope?.disposed)return;
          work.replaceChildren();await durableCreator(initial,work,owner,expanded,true);
        }catch(problem){node.disabled=false;error(problem);}
      },"primary"),button("Close",()=>{dialog.close();dialog.remove();}));
      const inventoryPane=el("section",null,"native-source-inventory"),rows=el("div"),navigation=el("div",null,"actions");let offset=0;
      const renderInventory=()=>{rows.replaceChildren();navigation.replaceChildren();for(const fragment of inventory.rows.slice(offset,offset+16)){
        const card=el("div",null,"record");card.append(el("strong",fragment.role),el("code",fragment.sourcePointer),el("small",fragment.nativeBytes+" native bytes · "+(fragment.contextEligible?"Context eligible; not omitted":"Requires operative preservation")),button("Inspect exact source fragment",async()=>{dialog.close();dialog.remove();await page(fragment.sourcePointer,0);}));rows.append(card);
      }navigation.append(el("span",(offset+1)+"–"+Math.min(offset+16,inventory.rows.length)+" of "+inventory.rows.length));
        if(offset>0)navigation.append(button("Previous",()=>{offset-=16;renderInventory();}));if(offset+16<inventory.rows.length)navigation.append(button("Next",()=>{offset+=16;renderInventory();}));};
      inventoryPane.append(el("h3","Authenticated original source inventory"),el("p","Source root: "+offer.sourceRoot),el("p","This inventory is not an independent preservation verdict or canonical identity. The Creator's independent review must establish actual preservation."),rows,navigation);renderInventory();
      dialog.addEventListener("cancel",()=>dialog.remove());form.append(el("h2","Create independent Character Knowledge"),
        el("p","Preserve the selected native construction and its representations. Independent review precedes publication; canonical registration is separate.","copy"),
        inventoryPane,route,name,controls);dialog.append(form);document.body.append(dialog);dialog.showModal();
    },"primary"));
  }
  let digest=null,ticket=0,loaded=false;
  async function page(pointer="",after=0){
    const current=++ticket;
    const pin=Object.fromEntries(["namespace","revision","task","checkpoint","stage","index"].map(key=>[key,handle[key]]));
    const reply=await rpc("derivativeTask",{...pin,expected:pin.revision,operation:"candidate",pointer,after,limit:16});
    if(current!==ticket||owner.viewScope?.disposed)return;
    if(reply.protocol!=="asterion.methodology-candidate-inspection/1"||reply.pointer!==pointer||Object.keys(pin).some(key=>reply.selection?.[key]!==pin[key]))throw new Error("The returned page does not match the retained candidate.");
    if(digest!==null&&reply.sourceDigest!==digest)throw new Error("The retained native construction changed.");digest=reply.sourceDigest;
    const navigation=el("div",null,"view-controls");content.replaceChildren(el("p",pointer||"Complete retained native construction","caption"),el("p","Independent admission pending.","caption"),navigation);
    if(pointer)navigation.append(button("Parent",()=>page(pointer.slice(0,pointer.lastIndexOf("/")))));
    if(reply.kind==="text")content.append(el("p",reply.text,"copy"));
    else for(const row of reply.entries||[]){
      if(["object","array"].includes(row.kind)||row.truncated)content.append(button(row.key+" · "+row.kind+(row.extent==null?"":" ("+row.extent+")"),()=>page(row.pointer)));
      else{const line=el("p",null,"copy");line.append(el("strong",row.key+": "),document.createTextNode(display(row.value)));content.append(line);}
    }
    if(after>0)navigation.append(button("First page",()=>page(pointer)));
    if(reply.after!=null){if(reply.after<=after)throw new Error("Invalid candidate pagination cursor.");navigation.append(button("More",()=>page(pointer,reply.after)));}
  }
  box.addEventListener("toggle",()=>{if(box.open&&!loaded){loaded=true;page().catch(problem=>{loaded=false;error(problem);});preparePromotion().catch(problem=>{promotion.replaceChildren(el("p",String(problem.message||problem),"caption"));});}});return box;
}
function retainedConsumption(value, owner, expanded) {
  const box=el("details",null,"native-details"), contents=el("div",null,"detail-section"), pin=nativePin(value,owner);
  box.append(el("summary","Knowledge used for this result"),contents);
  let request=null, generation=0, rendered=false;
  async function page(after=0){
    request?.abort(); request=new AbortController();
    const current=++generation;
    contents.replaceChildren(el("p","Reading the retained result's source-use record…","caption"));
    try {
      const reply=await rpc("resultConsumption",{...pin,object:value.object,after,limit:12},request.signal);
      if(current!==generation||owner?.viewScope?.disposed)return;
      if(reply.protocol!=="asterion.result-consumption/1"||reply.namespace!==pin.namespace||reply.revision!==pin.revision||reply.object!==value.object||!Array.isArray(reply.recordedUses)||reply.recordedUses.length>12||
          (reply.after!=null&&(!Number.isSafeInteger(reply.after)||reply.after!==after+reply.recordedUses.length||reply.after<=after)))throw Error("The returned source-use page changed result or cursor.");
      contents.replaceChildren(el("p","Actual recorded cross-file use for this result, not a feature-by-feature attribution.","caption"));
      if(!reply.recordedUses.length)contents.append(el("p","No cross-file use was recorded for this result.","caption"));
      for(const row of reply.recordedUses){
        const item=el("div",null,"record");
        item.append(el("strong",(row.access==="invoke"?"Invoked":"Read")+(row.operation?": "+row.operation:"")),
          el("p",row.namespace+" · "+row.revision,"caption"));
        if(row.object)item.append(el("p",row.object,"copy"));
        if(row.selector)item.append(el("p","Selected path: "+row.selector,"caption"));
        contents.append(item);
      }
      const controls=el("div",null,"actions");
      if(after)controls.append(button("First sources",()=>page()));
      if(reply.after!=null)controls.append(button("Next sources",()=>page(reply.after)));
      contents.append(controls);rendered=true;
    } catch (problem) {
      if(current!==generation||problem?.name==="AbortError")return;
      contents.replaceChildren(el("p",String(problem.message||problem),"caption"),button("Retry source-use inspection",()=>page(after)));
    }
  }
  box.ontoggle=()=>{
    if(box.open){if(!rendered)page();}
    else { request?.abort();generation++;rendered=false;contents.replaceChildren(); }
  };
  retain(()=>{request?.abort();generation++;},expanded,owner?.viewScope);
  return box;
}

function sameRasterIdentity(left,right) {
  return Boolean(left&&right&&["namespace","revision","object"].every(key=>typeof left[key]==="string"&&left[key]&&left[key]===right[key]));
}
function sameRasterArtifact(left,right) {
  return sameRasterIdentity(left,right)&&["construction","resource","sha256"].every(key=>typeof left[key]==="string"&&left[key]&&left[key]===right[key]);
}
function exactRasterCorrectionBaseline(correction) {
  const scope=correction?.scope, outside=correction?.outsideRegion, raw=correction?.rawBaseline;
  const exactScope=scope==="native-sparse-image-region-correction"&&outside==="protected-exact-source-samples"||
    scope==="raster-samples"&&outside==="protected-decoded-source-samples"||
    scope==="native-proportional-raster-reconstruction"&&correction.comparisonGrid?.schema==="asterion.retained-raster-evaluation-grid/1"&&
      Array.isArray(correction.comparisonGrid.targetExtent)&&correction.comparisonGrid.targetExtent.length===2;
  if(!exactScope||correction.canonicalPublication!==false||!sameRasterIdentity(raw,raw)||raw.replacement!=="not-authorized"||
    typeof raw.sha256!=="string"||!/^[0-9a-f]{64}$/.test(raw.sha256)||typeof raw.resource!=="string"||!raw.resource||typeof raw.construction!=="string"||!raw.construction||
    raw.object!==correction.source||raw.construction!==correction.construction||raw.resource!==correction.resource)return null;
  return raw;
}
const MAX_WEB_RASTER_ALTERNATIVES=6;
const webRasterCohorts=new WeakMap();
function rasterCohortFor(box,raw) {
  const prior=webRasterCohorts.get(box);
  if(prior&&sameRasterArtifact(prior.raw,raw))return prior;
  const cohort={raw,candidates:new Map(),retireReview:null};
  webRasterCohorts.set(box,cohort);
  return cohort;
}

async function retainedRasterComparison(result,box,owner,expanded,suppliedCohort=null) {
  const raw=exactRasterCorrectionBaseline(result.correction), pin=nativePin(owner);
  if(!raw||pin.hostView||pin.outputView||raw.namespace!==pin.namespace||raw.revision!==pin.revision||
    raw.namespace!==state.file.namespace||raw.revision!==state.file.revision||
    suppliedCohort&&!sameRasterArtifact(suppliedCohort.raw,raw))
      throw new Error("The correction does not name this view's exact immutable original.");
  const output=result.outputs?.length===1?result.outputs[0]:null;
  if(!output||!sameRasterIdentity(output,output)||sameRasterIdentity(raw,output)||output.namespace!==raw.namespace||
    output.revision!==raw.revision||output.hostView===true||output.outputView===true)
      throw new Error("No distinct local retained correction candidate was returned.");
  if(result.previousResult&&!result.previousResult.outputs?.some(member=>sameRasterIdentity(raw,member)))
      throw new Error("The recovered original differs from the native correction baseline.");

  const panel=el("section",null,"detail-section"), statusLine=el("p","Original is the default. No verified independent restoration review yet.","caption"),
    main=el("figure"), primary=el("img"), mainCaption=el("figcaption"),
    peer=el("figure"), secondary=el("img"), peerCaption=el("figcaption"), controls=el("div",null,"actions");
  for(const image of [primary,secondary]){
    image.className="media";
    image.onerror=()=>{if(panel.isConnected)statusLine.textContent="The exact retained PNG could not be read.";};
  }
  statusLine.setAttribute("role","status");statusLine.setAttribute("aria-live","polite");
  main.append(primary,mainCaption);peer.append(secondary,peerCaption);peer.hidden=true;
  panel.append(el("h3","Retained restoration comparison"),statusLine,controls,main,peer);box.append(panel);
  const localPin={namespace:raw.namespace,revision:raw.revision,expected:raw.revision,object:raw.object};
  const sourceURL=member=>mediaURL({...member,mime:"image/png"},{handle:localPin});
  let chosen=null,selected=raw,manual=false,verified=false,verifiedWinner=null,retired=false;
  const title=member=>sameRasterIdentity(raw,member)?"Exact original · unchanged":
    sameRasterIdentity(verifiedWinner,member)?"Independently selected correction":"Retained correction candidate · not independently selected";
  const setImage=(image,caption,member)=>{const src=sourceURL(member);if(image.getAttribute("src")!==src)image.setAttribute("src",src);
    image.alt=title(member);caption.textContent=image.alt;};
  const paint=()=>{setImage(primary,mainCaption,selected);if(chosen&&!peer.hidden)setImage(secondary,peerCaption,sameRasterIdentity(raw,selected)?chosen:raw);};
  paint();
  const controller=new AbortController();
  retain(()=>controller.abort(),expanded,owner?.viewScope);
  const alive=()=>!controller.signal.aborted&&state.file?.namespace===raw.namespace&&state.file?.revision===raw.revision;
  const activeReview=()=>panel.isConnected&&alive()&&!retired;
  const request=(operation,extra={},signal=controller.signal)=>rpc("nativeResultCorrection",{...localPin,operation,...extra},signal);
  const cohort=suppliedCohort&&
    (suppliedCohort.candidates.size<MAX_WEB_RASTER_ALTERNATIVES||suppliedCohort.candidates.has(output.object))?
      suppliedCohort:{raw,candidates:new Map(),retireReview:null};
  let roster;
  try{
    const response=await request("prepareIndependentComparison",{candidateObject:output.object});
    if(!alive())return;
    if(response.schema!=="asterion.retained-raster-refinement-comparison/1"||response.canonicalPublication!==false||
      response.candidatePromoted!==false||!sameRasterArtifact(raw,response.rawBaseline)||
      response.rawBaseline.replacement!=="not-authorized"||!sameRasterIdentity(output,response.candidate)||
      !sameRasterArtifact(response.candidate,response.candidate)||!/^[0-9a-f]{64}$/.test(response.candidate.sha256)||
      response.candidate.resource===raw.resource||response.candidate.construction===raw.construction||
      (result.correction.scope==="native-proportional-raster-reconstruction"?
        !result.correction.comparisonGrid.targetExtent.every((n,i)=>response.comparisonGrid?.targetExtent?.[i]===n):
        response.comparisonGrid!==undefined))
        throw new Error("The native comparison did not reopen this exact retained pair.");
    chosen=response.candidate;
    const existing=cohort.candidates.get(chosen.object);
    if(existing&&!sameRasterArtifact(existing,chosen))throw new Error("A retained alternative changed artifact.");
    // The full cohort is fixed at native pair admission. A simultaneous task
    // can fill the sixth slot while this candidate was being reopened.
    if(!existing&&cohort.candidates.size>=MAX_WEB_RASTER_ALTERNATIVES){
      roster=new Map([[chosen.object,chosen]]);
    }else{
      cohort.candidates.set(chosen.object,chosen);
      roster=new Map(cohort.candidates);
    }
  }catch(problem){
    if(alive())statusLine.textContent="Exact independent comparison is unavailable. The original remains displayed.";
    return;
  }
  const enrolled=cohort.candidates.has(chosen.object), ranking=roster.size>1;
  statusLine.textContent=ranking?"Original is the default. "+roster.size+" retained alternatives await independent comparison.":
    suppliedCohort&&(!enrolled||cohort!==suppliedCohort)?"The previous cohort is full. This exact pair is separate; its original remains the default.":
    "Original is the default. No verified independent restoration review yet.";

  const picker=el("select");picker.setAttribute("aria-label","Exact retained restoration alternatives");picker.hidden=!ranking;
  for(const member of roster.values()){
    const option=el("option","Restoration "+member.sha256.slice(0,12)+" · "+member.object.slice(-10));
    option.value=member.object;picker.append(option);
  }
  picker.value=chosen.object;
  const original=button("Show exact original",()=>{manual=true;selected=raw;paint();});
  const candidate=button("Inspect retained candidate",()=>{manual=true;selected=chosen;paint();});
  const sideBySide=button("Compare both images",node=>{peer.hidden=!peer.hidden;node.textContent=peer.hidden?"Compare both images":"Hide second image";paint();});
  picker.onchange=()=>{const member=roster.get(picker.value);if(!member)return;manual=true;chosen=member;
    if(!sameRasterIdentity(raw,selected))selected=member;paint();};
  controls.append(picker,original,candidate,sideBySide);
  const readout=el("details",null,"native-details");
  readout.append(el("summary","Exact retained review roster"),el("pre",JSON.stringify({rawBaseline:raw,candidates:[...roster.values()]},null,2)));
  panel.append(readout,retainedConsumption(output,owner,expanded));

  // The reviewer generates and signs this file independently. This view
  // forwards only one bounded envelope over its exact retained roster.
  const label=el("label",ranking?"Apply signed independent cohort review":"Apply signed independent review"),file=el("input");
  file.type="file";file.accept=".json,application/json";label.append(file);controls.append(label);
  let reviewRequest=null;
  retain(()=>reviewRequest?.abort(),expanded,owner?.viewScope);
  if(enrolled){
    cohort.retireReview?.();
    cohort.retireReview=()=>{
      retired=true;file.disabled=true;reviewRequest?.abort();
      verifiedWinner=null;if(!manual)selected=raw;
      paint();statusLine.textContent="A newer comparison is open for this original. This view remains available for manual inspection.";
    };
  }
  file.onchange=async()=>{
    const chosenFile=file.files?.[0];file.value="";
    if(!chosenFile||!activeReview())return;
    file.disabled=true;
    try{
      if(chosenFile.size<2||chosenFile.size>(ranking?98304:24576))throw new Error("Invalid signed review size.");
      const offered=JSON.parse(await chosenFile.text());
      if(!activeReview())return;
      const operation=ranking?"selectIndependentRefinementSet":"selectIndependentRefinement";
      if(offered?.method!=="nativeResultCorrection"||offered.operation!==operation||
        !sameRasterIdentity(raw,offered)||!offered.refinementPolicy)
          throw new Error("This signed review names a different retained comparison.");
      const fields={refinementPolicy:offered.refinementPolicy,updateViewSelection:false};
      if(ranking){
        if(!Array.isArray(offered.refinementCandidates)||offered.refinementCandidates.length!==roster.size)
          throw new Error("Signed evidence is required for every retained alternative.");
        const seen=new Set();
        fields.refinementCandidates=offered.refinementCandidates.map(row=>{
          const object=row?.candidateObject;
          if(!roster.has(object)||seen.has(object)||!row.refinementReview)
            throw new Error("A signed alternative is outside the visible retained roster.");
          seen.add(object);return {candidateObject:object,refinementReview:row.refinementReview};
        });
      }else{
        const object=roster.keys().next().value;
        if(offered.candidateObject!==object||!offered.refinementReview)
          throw new Error("This signed review names a different retained alternative.");
        fields.candidateObject=object;fields.refinementReview=offered.refinementReview;
      }
      reviewRequest=new AbortController();
      const review=await request(operation,fields,reviewRequest.signal);
      if(!activeReview())return;
      const schema=ranking?"asterion.retained-raster-refinement-set-selection/1":"asterion.retained-raster-refinement-selection/1";
      if(review.schema!==schema||review.canonicalPublication!==false||typeof review.candidateSelected!=="boolean"||
        !sameRasterArtifact(raw,review.rawBaseline)||review.rawBaseline.replacement!=="not-authorized")
          throw new Error("The native signed comparison returned different original authority.");
      const admitted=new Set(),reviewed=new Set();
      const alternatives=ranking?review.alternatives:[{candidate:review.candidate,individuallyAdmissible:review.candidateSelected}];
      if(!Array.isArray(alternatives)||alternatives.length!==roster.size)throw new Error("The verified ranking is incomplete.");
      for(const row of alternatives){
        const object=row?.candidate?.object;
        if(reviewed.has(object)||!sameRasterArtifact(roster.get(object),row?.candidate)||typeof row.individuallyAdmissible!=="boolean")
          throw new Error("The verified ranking substituted a retained candidate.");
        reviewed.add(object);if(row.individuallyAdmissible)admitted.add(object);
      }
      const won=review.candidateSelected, expected=won?roster.get(review.selected?.object):raw;
      const tied=ranking&&review.reason==="tied-best-immutable-raw-fallback"&&admitted.size>=2;
      if((won?review.reason!==(ranking?"unique-best-measured-fidelity":"strict-measured-fidelity-improvement")||!admitted.has(expected?.object):
        !tied&&(review.reason!=="immutable-raw-fallback"||admitted.size!==0))||
        !sameRasterArtifact(expected,review.selected)||!sameRasterIdentity(expected,review.selection))
          throw new Error("The native signed comparison did not select the original or an exact independently admitted alternative.");
      verified=true;verifiedWinner=won?expected:null;
      if(!manual)selected=expected;
      paint();statusLine.textContent=won?(ranking?"Independent comparison selected the uniquely best measured restoration. Original retained.":
        "Independent comparison verified restoration improvement. Original retained."):tied?
        "Best measured alternatives tied. Original remains the default.":
        "No restoration met the independent comparison criteria. Original retained.";
    }catch(problem){
      if(activeReview())statusLine.textContent=verified?
        "That review did not verify; the previous verified comparison is unchanged.":
        "The independent review could not be verified. The original remains the default.";
    }finally{if(activeReview())file.disabled=false;}
  };
}
async function operationOutputs(result, box, owner, expanded, rasterCohort = null) {
  if (result.protocol === "asterion.native-collection/1") { await durableCollection(result, box, owner, expanded); return 1; }
  if (result.protocol === "asterion.native-creator/1") { await durableCreator(result, box, owner, expanded); return 1; }
  if (result.protocol === "asterion.action-task/1") { await durableTask(result, box, owner, expanded, true, null, rasterCohort); return 1; }
  let count = 0;
  if(result.recognitionCorrection){
    const correction=result.recognitionCorrection,report=el("section",null,"detail-section");
    report.append(el("h3","Scoped Identification reinspection"),el("p",correction.status==="verified-protected-candidates"?"Verified selected semantic changes; independent acceptance pending.":"No candidate met the exact protection check. Original evidence retained.","caption"));
    for(const proof of correction.verified||[])report.append(el("h4","Verified selected observation"),valueView(proof.before),valueView(proof.after),valueView(proof.verification),
      button("Inspect verified observation",async()=>{const selected=await resolveCard(proof.selection,owner);await selectFeature(selected,{nativePath:proof.selection.nativePath});}));
    for(const rejected of correction.rejected||[])report.append(el("p","Unaccepted reading "+(Number(rejected.reading)+1)+": "+rejected.reason,"caption"));
    box.append(report);
  }
  if(result.animationCorrectionEvidence){const evidence=el("section",null,"detail-section");evidence.append(el("h3","Actual owned animation correction verification"),valueView(result.animationCorrectionEvidence));box.append(evidence);}
  if(result.spatialCorrectionEvidence){
    const evidence=el("section",null,"detail-section");evidence.append(el("h3","Actual owned spatial correction verification"),valueView(result.spatialCorrectionEvidence));box.append(evidence);
  }
  if(result.animationCorrectionEvidence||result.spatialCorrectionEvidence)retainedCorrectionPair(result,owner,box,expanded);
  const rasterComparison=["native-sparse-image-region-correction","raster-samples","native-proportional-raster-reconstruction"].includes(result.correction?.scope);
  if(rasterComparison){await retainedRasterComparison(result,box,owner,expanded,rasterCohort);count++;}
  if(!rasterComparison) for (const value of result.outputs || []) {
    if (value.production) { const section = el("section", null, "native-population-result"); section.append(el("h3", `Candidate ${Number(value.index) + 1}`));
      const retained=(result.methodologyCandidates||[]).find(handle=>handle.index===value.index);
      if(retained)section.append(retainedMethodologyInspection(retained,owner,expanded));
      count += await operationOutputs(value.production, section, owner, expanded); box.append(section);
    } else { const card=await resolveCard(value,owner);if(result.taskCheckpoint)card.retainedTask=result.taskCheckpoint;box.append(await renderNative(card,expanded));if(value.object)box.append(retainedConsumption(value,owner,expanded));count++; }
  }
  if (!rasterComparison && !result.outputs?.length && result.objects?.length) for (const object of result.objects) {
    if (object.namespace && object.revision && object.object) { const card=await resolveCard(object,owner);if(result.taskCheckpoint)card.retainedTask=result.taskCheckpoint;box.append(await renderNative(card,expanded),retainedConsumption(object,owner,expanded));count++; }
  }
  const saveOffer = result.nativeSceneSaveOffer;
  if (saveOffer?.object && saveOffer.namespace && saveOffer.revision) {
    const saveBox = el("div", null, "actions");
    const source = { object: saveOffer.object, namespace: saveOffer.namespace, revision: saveOffer.revision, expected: saveOffer.revision };
    saveBox.append(button("Save editable scene", async node => {
      node.disabled = true;
      try {
        const staged = await rpc("nativeSaveE03Scene", { ...source, operation: "prepare" });
        if (staged.status !== "staged" || !staged.candidateRevision || staged.published) throw new Error("The file did not return an exact unpublished scene revision.");
        const message = staged.nativeOnly === true
          ? "Save the editable scene and its measured material to this Asterion file. No GLB will be created."
          : "Save this scene and its GLB to the current Asterion file.";
        saveBox.replaceChildren(el("p", message, "caption"),
          button("Save to this file", async confirmation => {
            confirmation.disabled = true;
            try {
              const saved = await rpc("nativeSaveE03Scene", { ...source, operation: "commit",
                candidateRevision: staged.candidateRevision, publicationGrant: true });
              if (saved.status === "awaiting-joint-publication") {
                saveBox.replaceChildren(el("p", "Save is pending the required joint publication.", "caption"));
              } else if (saved.status !== "committed") {
                throw new Error("The scene has not been saved.");
              } else if (saved.sessionState === "reopen-required") {
                saveBox.replaceChildren(el("p", "Scene saved. Reopen this file to use the new revision.", "caption"));
              } else {
                await load();
                status("Editable scene saved.");
              }
            } finally { confirmation.disabled = false; }
          }, "primary"),
          button("Cancel", () => saveBox.replaceChildren(node)));
      } finally { node.disabled = false; }
    }));
    box.append(saveBox);
  }
  if (result.artifacts?.length) { const downloads = el("div", null, "actions");
    for (const artifact of result.artifacts) { if (!artifact.resource || !artifact.mime) continue; downloads.append(button(artifact.filename || words(artifact.format || "Download output"), async () => {
      const pin = nativePin(artifact, owner);
      const admitted = await rpc("nativeExport", { ...pin, object: artifact.resource, format: "retained-artifact" });
      if (admitted.resource !== artifact.resource || admitted.namespace !== pin.namespace || admitted.revision !== pin.revision || admitted.sha256 !== artifact.sha256 || admitted.size !== artifact.size) throw new Error("Export descriptor differs from the retained artifact.");
      const link = el("a"); link.href = mediaURL(admitted, { handle: pin }); link.download = admitted.filename || "native-output";
      document.body.append(link); link.click(); link.remove();
    })); }
    if (downloads.children.length) box.append(downloads);
  }
  return count;
}
function methodologySelection(descriptor, defaults = {}, draft = null, fixed = {}) {
  const box = el("section", null, "card-body"), search = el("input"), picker = el("select"), selected = el("div", null, "actions"), count = el("output");
  const choices = [], slots = [], scores = {};
  const allowed = new Set(descriptor.allowedKinds ?? ["fixed", "constrained", "wildcard", ...(descriptor.openLiteral ? ["literal"] : [])]);
  const modes = new Set(["fixed", "constrained", "wildcard", "literal"]);
  if ((descriptor.allowedKinds && allowed.size !== descriptor.allowedKinds.length) || [...allowed].some(kind => !modes.has(kind)) ||
      (allowed.has("literal") && !descriptor.openLiteral)) throw new Error("Invalid signed Methodology selection modes.");
  const fixedSelections = Object.hasOwn(fixed, "selections"), fixedControls = Object.hasOwn(fixed, "controls");
  // Traverse each signed identity once. Shared descendants stay searchable
  // from every branch without creating duplicated selectable concepts.
  const branches = new Map(), ordered = new Map(), eligibleIds = new Set();
  for (const root of descriptor.roots) {
    if (branches.has(root)) continue;
    const stack = [root];
    while (stack.length) {
      const id = stack[stack.length - 1];
      let branch = branches.get(id);
      if (!branch) {
        const node = descriptor.nodes[id]; if (!node || Object.hasOwn(descriptor.entries, id)) throw new Error("Unavailable Methodology branch.");
        branch = {node, next:0, eligible:false, done:false}; branches.set(id, branch);
        if (allowed.has("constrained")) ordered.set(id, {kind:"constrained",value:id,label:node.name+" · any eligible concept"});
        for (const leaf of node.leaves || []) {
          const row = descriptor.entries[leaf]; if (!row || Object.hasOwn(descriptor.nodes, leaf)) throw new Error("Unavailable Methodology leaf.");
          if (!row.eligible) continue;
          if(row.delegatedEligible!==false){branch.eligible=true;eligibleIds.add(leaf);}
          if (allowed.has("fixed")) ordered.set(leaf, {kind:"fixed",value:leaf,label:row.name+" · "+leaf});
        }
      }
      const children = branch.node.children || [];
      if (branch.next === children.length) {
        branch.done = true; stack.pop(); if (!branch.eligible) ordered.delete(id);
        continue;
      }
      const childId = children[branch.next], child = branches.get(childId);
      if (!child) {stack.push(childId); continue;}
      if (!child.done) throw new Error("Cyclic Methodology branch.");
      branch.eligible ||= child.eligible; branch.next++;
    }
  }
  choices.push(...ordered.values());
  const views=descriptor.views||[];
  if(allowed.has("constrained")) for(const view of views) if(view.kind==="constrained"&&view.eligibleCount>0)
    choices.push({kind:"constrained", value:view.id,label:view.name+" · scoped view"});
  const eligibleLeaves = eligibleIds.size;
  const wildcard = { kind: "wildcard", value: "X", label: "Wildcard ×" };
  const wireSlot = ({kind,value,openLiteral}) => ({kind,value,...(openLiteral ? {openLiteral:true} : {})});
  for (const row of (fixedSelections ? fixed.selections : defaults.selections) || []) {
    const kind = row.kind === "fixed" && row.openLiteral === true ? "literal" : row.kind === "branch" ? "constrained" : row.kind;
    if (descriptor.allowedKinds && !allowed.has(kind)) throw new Error("A retained Methodology selection mode is not declared at this revision: " + kind);
    const choice = kind === "wildcard" && allowed.has(kind) && row.value === "X" ? wildcard : choices.find(c => c.kind === kind && c.value === row.value);
    if (allowed.has("literal") && kind === "literal" && typeof row.value === "string" && row.value.trim())
      slots.push({ kind: "fixed", value: row.value, label: row.value + " · fixed input", openLiteral: true });
    else if (choice) slots.push(choice);
    else if (fixedSelections) slots.push({ kind: row.kind, value: row.value, label: row.value + " · " + row.kind });
    else throw new Error("A selected Methodology slot is unavailable at this exact revision: "+row.value);
  }
  let visible = [];
  search.type = "search"; search.placeholder = "Find a branch or leaf"; search.setAttribute("aria-label", "Find a Methodology concept");
  picker.setAttribute("aria-label", "Choose a Methodology branch or leaf");
  const filter = () => {
    const query = search.value.trim().toLocaleLowerCase();
    if (!query) visible = choices;
    else {
      const matching = new Set(), pending = [];
      for (const choice of choices) if ((choice.label+" "+choice.value).toLocaleLowerCase().includes(query)) matching.add(choice.value);
      const visited = new Set();
      for(const row of views){
        if(!(row.name+" "+row.id+" "+JSON.stringify(row.terms||[])).toLocaleLowerCase().includes(query)) continue;
        matching.add(row.id);if(row.fixedTarget)matching.add(row.fixedTarget);
        for(const target of row.targets||[]){matching.add(target);if(branches.has(target)&&!visited.has(target)){pending.push(target);visited.add(target);}}
      }
      for (const [id, branch] of branches) if ((id+" "+branch.node.name).toLocaleLowerCase().includes(query)) {pending.push(id); visited.add(id);}
      while (pending.length) {
        const node = branches.get(pending.pop()).node;
        for (const leaf of node.leaves || []) matching.add(leaf);
        for (const child of node.children || []) if (!visited.has(child)) {visited.add(child);matching.add(child);pending.push(child);}
      }
      visible = choices.filter(choice=>matching.has(choice.value));
    }
    picker.replaceChildren(...visible.map((c, i) => { const option = el("option", c.label); option.value = String(i); return option; }));
  };
  const refresh = () => {
    count.textContent = slots.length + (fixedSelections ? " concept slots bound by this operation" : " selected concept slots");
    if(draft&&!fixedSelections){draft.selected = true; draft.selections = slots.map(wireSlot);}
    selected.replaceChildren(...slots.map((choice, index) => fixedSelections ? el("p", choice.label, "caption")
      : button(choice.label + " · Remove", () => { slots.splice(index, 1); refresh(); })));
  };
  search.oninput = filter;
  const addWildcard = button("Add wildcard ×", () => { slots.push(wildcard); refresh(); }); addWildcard.disabled = !eligibleLeaves;
  box.append(el("h3", "Concept selection"));
  if(!fixedSelections) {
    if (allowed.has("fixed") || allowed.has("constrained") || allowed.has("literal")) box.append(search);
    if (allowed.has("fixed") || allowed.has("constrained")) box.append(picker, button("Add selected concept or branch", () => {
      if (picker.value !== "" && visible[Number(picker.value)]) { slots.push(visible[Number(picker.value)]); refresh(); }
    }));
    if (allowed.has("wildcard")) box.append(addWildcard);
    if (allowed.has("literal")) {
      search.placeholder = "Find a branch or type a fixed concept";
      box.append(button("Add typed fixed concept", () => {
        const value = search.value.trim();
        if (!value) { search.focus(); status("Type the fixed concept first."); return; }
        slots.push({kind:"fixed",value,label:value+" · fixed input",openLiteral:true}); refresh();
      }));
    }
    filter();
  }
  box.append(count, selected); refresh();
  if(fixedControls)box.append(el("p","Scores bound by this operation","caption"));
  for (const [id, declaration] of Object.entries(descriptor.controls || {})) {
    if(fixedControls){
      if(fixed.controls&&Object.hasOwn(fixed.controls,id))box.append(el("p",(declaration.label||id)+" · "+fixed.controls[id],"caption"));
      continue;
    }
    const initial = defaults.controls?.[id] ?? declaration.default;
    scores[id] = initial;
    box.append(methodologyControl(id, declaration, initial, declaration.autonomous === true,
      value => { scores[id] = value; if (draft) draft.controls[id] = value; }));
    if (declaration.description) box.append(el("p", declaration.description, "copy"));
  }
  return { box, bind() {
    const minimum = descriptor.minimumTerms ?? 1;
    if (!fixedSelections && slots.length < minimum) throw new Error("Select at least "+minimum+" concept slots, including any wildcards.");
    // Locked fields are injected by the exact prepared action, not rebuilt
    // from a displayed draft (which may contain default or extra slots).
    return { ...(fixedSelections ? {} : {selections:slots.map(wireSlot)}),
      ...(fixedControls ? {} : {controls:{...scores}}),
      ...(descriptor.fixedCount == null || Object.hasOwn(fixed,"count") ? {} : {count:descriptor.fixedCount}) };
  }};
}
function contextKnowledge(card) {
  const box=el("details",null,"native-details"), content=el("div",null,"card-body"), pin=nativePin(card);
  box.append(el("summary","Contextual Knowledge"),content);
  let generation=0, busy=false;
  async function page(after=null) {
    const current=++generation;
    content.replaceChildren(el("p","Reading the current signed source grants…","caption"));
    const request={operation:"list",expected:pin.revision,limit:16,...(after?{after}:{})};
    const result=await rpc("nativeContextClips",request);
    if(current!==generation||card.viewScope?.disposed)return;
    if(result.protocol!=="asterion.context-clips/1"||result.receiverRevision!==pin.revision)throw new Error("The receiving workspace revision changed.");
    content.replaceChildren(el("p","Select independently authorized source grants for this task. Changing context refreshes the production form.","copy"));
    if(result.attachmentAvailable&&result.maximumAttachmentBytes>0)content.append(button("Attach independent Asterion file",()=>openSelection("/link",pin.revision,result.maximumAttachmentBytes)));
    if(!result.entries?.length)content.append(el("p","No source grants on this page. Attach an independently authorized Knowledge file using the host's file selection.","caption"));
    for(const entry of result.entries||[]){
      const row=el("div",null,"clipped-knowledge"), details=el("div",null,"copy");
      details.append(el("strong",entry.title||entry.namespace),el("p",[entry.profile,entry.purpose,entry.selected?"In context":entry.available?"Available":"Unavailable"].filter(Boolean).join(" · "),"caption"));
      row.append(details);
      if(entry.readHandle)row.append(button("Inspect source",()=>selectNative(entry.readHandle,state.file)));
      const change=button(entry.selected?"Detach":"Select",async node=>{
        if(busy)return;busy=true;node.disabled=true;
        try{
          const changed=await rpc("nativeContextClips",{operation:entry.selected?"detach":"select",expected:pin.revision,sourceNamespace:entry.namespace,sourceRevision:entry.revision});
          if(entry.selected?!changed.detached:!changed.attached)throw new Error("The exact source context did not change.");
          await load();
        }finally{busy=false;node.disabled=false;}
      });
      change.disabled=!entry.available&&!entry.selected;row.append(change);content.append(row);
    }
    const nav=el("div",null,"actions");
    if(after)nav.append(button("First sources",()=>page()));
    if(result.after)nav.append(button("Next sources",()=>page(result.after)));
    content.append(nav);
  }
  box.ontoggle=()=>{if(box.open)page().catch(error);else generation++;};
  return box;
}
async function production(card, expanded) {
  const box = el("div", null, "card-body"), v = card.native;
  if (v.description || v.purpose) box.append(el("p", v.description || display(v.purpose), "copy"));
  const output = el("div", null, "operation-result"), form = el("section", null, "production-form"), actions = el("div", null, "actions"),
    bound = Object.entries(card.actions || {}).filter(([, a]) => a.state === "bound");
  let generation = 0;
  const renderResult = async result => { output.replaceChildren(); const rendered = await operationOutputs(result, output, card, expanded);
    if (!rendered) output.append(valueView(result.observation || result.answer || { state: result.state, reason: result.reason, validation: result.validation })); };
  const prepare = async (name, action) => {
    const current = ++generation; form.replaceChildren(); form.setAttribute("aria-busy","true");
    if (["nativeCreator","nativeCollection"].includes(action.binding?.hostOperation)) {
      form.removeAttribute("aria-busy"); form.append(button(v.actionLabels?.[name] || words(name), async node => {
        node.disabled = true; try { await renderResult(await creatorForm(card, action)); } finally { node.disabled = false; }
      },"primary")); return;
    }
    const declaration = native(action.declaration) || {}, resumable = action.binding?.taskOperation || declaration.continuationProtocol === "asterion.continuation/1";
    const prepared = await rpc(resumable ? "derivativeTask" : "derivativeAction", { ...nativePin(card), operation:"prepare", object:card.id, action:name });
    if(current!==generation||card.viewScope?.disposed)return;
    const d = prepared.taskPrompt || prepared.actionPrompt;
    if(!d || d.action!==name || d.object!==card.id || d.namespace!==nativePin(card).namespace || d.revision!==nativePin(card).revision)throw new Error("The prepared form does not belong to this exact operation.");
    const fixed = d.fixedInputs || {}, defaults = d.inputDefaults || {}, task = taskFor(card,name), local = {...card, taskCooperation:{}, taskProducer:null};
    const method = d.methodologySelection ? methodDraft(card) : null;
    const ownMethod = method ? methodologySelection(d.methodologySelection, {...defaults,...(method.selected ? {selections:method.selections}:{}),controls:{...(defaults.controls||{}),...method.controls}},method,fixed) : null;
    if(ownMethod)form.append(ownMethod.box);
    const controls = (d.parameterControls || []).filter(p => !Object.hasOwn(fixed,p.id) && !(ownMethod && p.id==="count" && d.methodologySelection.fixedCount!=null));
    for(const field of controls)if(!Object.hasOwn(task.parameters,field.id)&&Object.hasOwn(defaults,field.id))task.parameters[field.id]=defaults[field.id];
    if(ownMethod&&!d.methodologySelection.singleConstruction&&(Object.hasOwn(fixed,"count")||d.methodologySelection.fixedCount!=null))
      form.append(el("p","Population: "+(Object.hasOwn(fixed,"count")?fixed.count:d.methodologySelection.fixedCount),"caption"));
    if(d.producerRole)form.append(nativeProducer(local,d.producers || [],d.producerRole));
    for(const slot of d.cooperationSlots || []){if(Object.hasOwn(fixed,slot.id))form.append(el("p",(slot.label||words(slot.id))+": bound by this operation","caption"));else form.append(nativeCooperation(local,slot));}
    for(const slot of d.inputSlots || []){
      if(Object.hasOwn(fixed,"nativeInputs")){form.append(el("p",slot.label+": bound by this operation","caption"));continue;}
      if(!Object.hasOwn(task.inputs,slot.id)&&Array.isArray(defaults.nativeInputs?.[slot.id]))task.inputs[slot.id]=defaults.nativeInputs[slot.id].slice();
      form.append(inputSlot(slot,local,task));
    }
    const isBaselineControl=field=>field.id.startsWith("study.Baseline.");
    const sharedStudy=()=>d.historicalBenchmark===true&&
      (Boolean(fixed.baselineSource) || Boolean(local.taskCooperation?.baselineSource?.selected.size));
    if(d.historicalBenchmark===true){
      const baseline=taskParameters(controls.filter(isBaselineControl),task.parameters),
        shared=el("p","These controls and originals are applied to both exact revisions. Neither producer file is changed.","caption");
      const mode=()=>{
        baseline.hidden=sharedStudy();shared.hidden=!baseline.hidden;
        for(const element of baseline.querySelectorAll("input,select,textarea"))element.disabled=baseline.hidden;
      };
      form.append(shared,baseline,taskParameters(controls.filter(field=>!isBaselineControl(field)),task.parameters));
      form.addEventListener("change",mode);mode();
    }else form.append(taskParameters(controls,task.parameters));
    const optional = el("details",null,"native-details"), instructions = el("textarea",null,"task-instructions");
    instructions.placeholder=d.instructionPlaceholder||"Describe the result you want."; instructions.setAttribute("aria-label","Production request");
    instructions.value=task.instruction ?? defaults.instruction ?? ""; optional.open=Boolean(instructions.value);
    instructions.oninput=()=>task.instruction=instructions.value;
    if(!d.hideInstruction && !Object.hasOwn(fixed,"instruction") && (d.contract?.inputs?.instruction || Object.hasOwn(defaults,"instruction"))){
      optional.append(el("summary","Add a written instruction (optional)"),instructions);form.append(optional);
    }
    form.append(button(v.actionLabels?.[name] || words(name),async node=>{
      node.disabled=true;
      try{
        validateTaskFields(form);
        for(const slot of d.inputSlots||[])if(slot.required&&!(Object.hasOwn(fixed,"nativeInputs")?fixed.nativeInputs?.[slot.id]:task.inputs[slot.id])?.length)throw new Error("Choose "+(slot.label||words(slot.id))+" before continuing.");
        const sharedControls=sharedStudy();
        for(const field of controls){
          if(sharedControls&&isBaselineControl(field))continue;
          const value=task.parameters[field.id];
          if(["number","integer"].includes(field.type)&&!(field.nullable&&value===null)&&(!Number.isFinite(value)||field.type==="integer"&&!Number.isInteger(value)||field.minimum!=null&&value<field.minimum||field.maximum!=null&&value>field.maximum))throw new Error("Set "+(field.label||words(field.id))+" within its native control range.");
        }
        const inputs={...cooperationInputs(local),...(ownMethod ? ownMethod.bind():{})};
        if(d.studyForm){
          let baseline={};const candidate={};
          for(const field of controls){
            if(!Object.hasOwn(task.parameters,field.id))continue;
            if(field.id.startsWith("study.Baseline."))baseline[field.id.slice("study.Baseline.".length)]=task.parameters[field.id];
            else if(field.id.startsWith("study.Candidate."))candidate[field.id.slice("study.Candidate.".length)]=task.parameters[field.id];
          }
          if(sharedControls)baseline={...candidate};
          if(d.inputSlots?.length){baseline.nativeInputs={...task.inputs};candidate.nativeInputs={...task.inputs};}
          inputs.baselineInputs=baseline;inputs.candidateInputs=candidate;
        }
        if(!d.hideInstruction&&!Object.hasOwn(fixed,"instruction")&&(d.contract?.inputs?.instruction||Object.hasOwn(defaults,"instruction")))inputs.instruction=optional.open?instructions.value:"";
        if(d.producerRole){const offer=local.taskProducer;if(!offer)throw new Error("Choose an attached executable with the required native construction role.");
          inputs.producer={namespace:offer.namespace,revision:offer.revision,operation:offer.operation,constructionRole:offer.constructionRole,inputs:producerInputs(offer,task),
            ...(offer.lease?{lease:offer.lease,lease_epoch:offer.lease_epoch,generation:offer.generation}:{}),...(offer.binding?{binding:offer.binding}:{})};
        }
        await renderResult(await invoke(card,action,inputs,{task,selection:d.selection,contract:d.contract,fixed,defaults}));
      }finally{node.disabled=false;}
    },"primary"));
    form.removeAttribute("aria-busy");
  };
  if(bound.length){
    if(bound.length>1){const picker=el("select");picker.setAttribute("aria-label","Creation operation");
      for(const [name] of bound){const option=el("option",v.actionLabels?.[name]||words(name));option.value=name;picker.append(option);}
      picker.onchange=()=>{const row=bound.find(([name])=>name===picker.value);if(row)prepare(...row).catch(error);};
      const label=el("label","Creation operation");label.append(picker);box.append(label);}
    box.append(form,actions,output);await prepare(...bound[0]);
  }else box.append(el("p",v.unavailabilityReason||"The file has no available production operation in this revision.","copy"));
  const history=retainedTasks(card,output,expanded);if(history)box.append(history);
  const pin=nativePin(card);
  if(!pin.outputView&&!pin.hostView&&pin.namespace===state.file.namespace&&pin.revision===state.file.revision&&
      (state.file.profile.startsWith("E")||["K02","K05"].includes(state.file.profile)))box.prepend(contextKnowledge(card));
  return box;
}
function requireRetainedEvidenceRoute(reply, request, descriptor) {
  const selected=reply?.selection, address=selected?.evidenceResource, page=reply?.page;
  if(reply?.readOnly!==true||!selected||!address||!page||selected.namespace!==request.namespace||selected.revision!==request.revision||
    selected.object!==request.object||selected.nativePath!==request.pagePath||address.pointer!==request.pointer||
    typeof page.resource!=="string"||!page.resource||typeof page.sha256!=="string"||!page.sha256||page.mime!=="application/json"||
    address.object!==page.resource||address.sha256!==page.sha256)throw Error("Recognition evidence no longer matches the exact selected result and field.");
  if(request.operation==="read"&&reply.schema!=="asterion.recognition-evidence-read/1")throw Error("Recognition evidence read protocol changed.");
  if(descriptor&&(["resource","sha256","contentDigest","mime","kind","scope"].some(key=>page[key]!==descriptor[key])||
    ["reading","ordinal","start","count","subject"].some(key=>page.selection?.[key]!==descriptor.selection?.[key])))
    throw Error("Recognition evidence differs from its owned page descriptor.");
  return {...selected,...(request.outputView?{outputView:true}:{}),...(request.hostView?{hostView:true}:{})};
}
function retainedPartitionValue(alternatives, suffix) {
  let selected=alternatives;
  for(const segment of suffix.split("/")){
    if(/~(?![01])/.test(segment))throw Error("Noncanonical retained partition field.");
    const key=segment.replaceAll("~1","/").replaceAll("~0","~");
    if(selected===null||typeof selected!=="object"||!Object.hasOwn(selected,key)||
      Array.isArray(selected)&&!(/^(0|[1-9][0-9]*)$/.test(key)))throw Error("The selected partition field was not retained.");
    selected=selected[key];
  }
  return selected;
}
function showRetainedPartitionField(card, page, suffix, selection) {
  const value=retainedPartitionValue(page.alternatives,suffix), parts=suffix.split("/"), number=page.start+Number(parts[0])+1;
  const title=parts.length===1?`Subject partition ${number}`:
    parts[1]==="subjects"&&/^[0-9]+$/.test(parts[2])?`Partition ${number} · subject ${Number(parts[2])+1}`:
    parts[1]==="identifications"&&/^[0-9]+$/.test(parts[2])?`Partition ${number} · identity evidence ${Number(parts[2])+1}`:`Subject partition ${number} evidence`;
  const panel=el("section",null,"detail-section"); panel.append(el("h3",title),el("p",selection.evidenceResource.pointer,"caption"));
  if(value===null||typeof value!=="object")panel.append(el("p",display(value).slice(0,512),"copy"));
  else if(Array.isArray(value.subjects))panel.append(el("p",`${value.subjects.length} actual observed subjects`,"copy"));
  else if(parts.length===3&&parts[1]==="subjects"&&Array.isArray(value.regions))panel.append(el("p",`${value.regions.length} retained source regions. A retained subject mask, when available, is overlaid on the source image.`,"copy"));
  else if(parts.length===3&&parts[1]==="identifications")panel.append(el("p",`${display(value.identity||"Unresolved")} · ${words(value.status||"retained observation")}`,"copy"));
  else if(Array.isArray(value))panel.append(el("p",`${value.length} actual entries`,"copy"));
  else panel.append(el("p",Object.keys(value).slice(0,12).map(words).join(", "),"copy"));
  panel.append(el("p","Inspection does not choose a canonical identity or establish independent acceptance.","caption"));
  state.card=card;state.selection=selection;selectionCaption();
  by("context-title").textContent=title;by("context-content").replaceChildren(panel);by("context").hidden=false;
}
function recognitionPageBrowser(card, pagePath, title, descriptor) {
  const box = el("details", null, "native-details"), content = el("div"); box.append(el("summary", title), content);
  let loading = false, loaded = false, displayed=0;
  const open = async (pointer = "/content", offset = 0) => {
    const generation=++displayed, request={ ...nativePin(card), object: card.id, operation: "read", pagePath, pointer };
    const reply = await rpc("viewRecognitionEvidence", request);
    if(card.viewScope.disposed||displayed!==generation)return;
    requireRetainedEvidenceRoute(reply,request,descriptor);
    const value = reply.value, controls = el("div", null, "view-controls"); content.replaceChildren(controls);
    if (pointer !== "/content") controls.append(button("Parent field", () => open(pointer.slice(0, pointer.lastIndexOf("/")))));
    controls.append(button("Select this evidence", async () => {
      const selection={...request,operation:"open"};
      const selected = await rpc("viewRecognitionEvidence",selection);
      if(!card.viewScope.disposed&&displayed===generation)state.selection=requireRetainedEvidenceRoute(selected,selection,descriptor);
    }));
    content.append(el("p", pointer, "caption"));
    if (value === null || typeof value !== "object") { content.append(el("pre", typeof value === "string" ? value : JSON.stringify(value), "copy")); return; }
    const rows = Array.isArray(value) ? value.map((v, i) => [String(i), v]) : Object.entries(value), end = Math.min(rows.length, offset + 24);
    for (let index = offset; index < end; index++) { const [key, child] = rows[index], path = pointer + "/" + key.replaceAll("~", "~0").replaceAll("/", "~1");
      const summary = Array.isArray(child) ? `${child.length} actual entries` : child && typeof child === "object" ? `${Object.keys(child).length} recorded fields` : String(child);
      content.append(button(`${words(key)} · ${summary.length > 100 ? summary.slice(0, 100) + "…" : summary}`, () => open(path), "source-link"));
    }
    if (offset > 0) controls.append(button("Previous values", () => open(pointer, Math.max(0, offset - 24))));
    if (end < rows.length) controls.append(button("Next values", () => open(pointer, end)));
  };
  box.addEventListener("toggle", async () => { if (!box.open || loaded || loading) return; loading = true;
    try { await open(); loaded = true; } catch (failure) { error(failure); } finally { loading = false; }
  }); return box;
}
// Only exact producer-retained handles and actual observed subjects enter
// this comparison. Selecting a compatible alternative is not new inference.
async function protectedRecognitionReview(card, candidates, initialReading=0, work=null, expanded=false) {
  const pin=nativePin(card);
  if(pin.hostView||pin.outputView)throw Error("Open the exact local Identification producer for protected comparison.");
  const dialog=el("dialog"),panel=el("div",null,"native-form"),note=el("p",null,"caption"),evidence=el("section",null,"native-evidence");
  const baseline=el("select"),alternate=el("select"),otherReading=el("select"),subject=el("select"),kind=el("select"),family=el("select");
  for(const [node,label] of [[baseline,"Original interpretation"],[alternate,"Actual alternative output"],[otherReading,"Alternative interpretation"],[subject,"Observed subject region"],[kind,"Protected correction scope"],[family,"Actual observation family"]])node.setAttribute("aria-label",label);
  const option=(node,label,value)=>{const row=el("option",label);row.value=value;node.append(row);};
  const available=[{object:card.id,namespace:pin.namespace,revision:pin.revision,title:card.title},...candidates.filter(row=>row.object!==card.id&&row.namespace===pin.namespace&&row.revision===pin.revision&&!row.outputView&&!row.hostView)];
  const unique=[...new Map(available.map(row=>[row.object,row])).values()];
  unique.forEach((row,i)=>option(alternate,row.title||"Retained output "+(i+1),i));
  if(unique.length>1)alternate.value="1";
  for(const [key,label] of [["hypothesis","Identity hypothesis"],["attribute","One observation family"],["region","One region's semantic observation"]])option(kind,label,key);
  let rows=[],next=null,generation=0,controller=null,baseCount=0,compared=null;
  const invalidate=()=>{compared=null;evidence.replaceChildren();};
  const read=async(object,index,after,signal)=>{const reply=await rpc("nativeRecognitionCorrection",{...pin,operation:"prepare",object,reading:index,after,limit:24},signal);
    if(reply.namespace!==pin.namespace||reply.revision!==pin.revision||reply.object!==object||reply.reading!==index||!Number.isSafeInteger(reply.readingCount)||!Array.isArray(reply.subjects))throw Error("Actual retained recognition scope changed.");return reply;};
  const subjectFields=()=>{family.replaceChildren();const row=rows[Number(subject.value)];
    for(const key of row?.families||[])option(family,words(key),key);
    family.disabled=kind.value!=="attribute";invalidate();};
  const readBase=async(after=0)=>{const g=++generation;controller?.abort();controller=new AbortController();invalidate();note.textContent="Reading exact retained subject page…";
    try{const index=baseline.value===""?initialReading:Number(baseline.value),page=await read(card.id,index,after,controller.signal);if(g!==generation||!dialog.open)return;
      if(baseCount!==page.readingCount){baseCount=page.readingCount;baseline.replaceChildren();for(let i=0;i<baseCount;i++)option(baseline,"Interpretation "+(i+1),i);baseline.value=String(index);}
      rows=page.subjects;next=page.next;subject.replaceChildren();rows.forEach((row,i)=>option(subject,"Region "+(Number(row.region)+1)+" · "+row.subject,i));subjectFields();note.textContent="Original interpretation and subject scope loaded.";
    }catch(problem){if(problem.name!=="AbortError"&&g===generation)note.textContent=problem.message;}
  };
  const readAlternate=async()=>{invalidate();const row=unique[Number(alternate.value)];if(!row)return;
    const g=++generation;controller?.abort();controller=new AbortController();otherReading.replaceChildren();
    try{const page=await read(row.object,0,0,controller.signal);if(g!==generation||!dialog.open)return;
      for(let i=0;i<page.readingCount;i++)option(otherReading,"Interpretation "+(i+1),i);
      if(row.object===card.id&&page.readingCount>1)otherReading.value=String(Number(baseline.value)===0?1:0);
    }catch(problem){if(problem.name!=="AbortError"&&g===generation)note.textContent=problem.message;}
  };
  baseline.onchange=()=>readBase();alternate.onchange=readAlternate;subject.onchange=subjectFields;kind.onchange=subjectFields;family.onchange=invalidate;otherReading.onchange=invalidate;
  const compare=button("Verify actual protected fields",async node=>{const row=rows[Number(subject.value)],target=unique[Number(alternate.value)];
    invalidate();if(!row||!target||otherReading.value===""||kind.value==="attribute"&&!family.value||kind.value==="hypothesis"&&!row.hasDecision){note.textContent="Select an actual observation and another retained interpretation.";return;}
    node.disabled=true;const g=++generation;controller?.abort();controller=new AbortController();note.textContent="Comparing actual source evidence and all unselected semantic fields…";
    try{const proof=await rpc("nativeRecognitionCorrection",{...pin,operation:"compare",object:card.id,reading:Number(baseline.value),alternativeObject:target.object,
      alternativeReading:Number(otherReading.value),subject:row.subject,kind:kind.value,...(kind.value==="attribute"?{family:family.value}:{})},controller.signal);
      if(g!==generation||!dialog.open)return;
      if(proof.schema!=="asterion.retained-recognition-correction/1"||proof.object!==card.id||proof.alternativeObject!==target.object||proof.subject!==row.subject||
        proof.verification?.sourceEvidence!=="exact"||proof.verification?.unselectedSemanticFields!=="exact"||proof.verification?.canonicalPublication!==false||!(proof.verification?.actualSemanticChanges>0))throw Error("The native operation did not certify actual protected comparison.");
      compared=proof;note.textContent="Compatible retained alternative. Independent acceptance remains pending.";
      evidence.replaceChildren(el("h3","Actual original observation"),valueView(proof.before),el("h3","Actual alternative observation"),valueView(proof.after),el("h3","Protected comparison evidence"),valueView(proof.verification),
        button("Inspect this exact retained alternative",async()=>{if(compared!==proof)return;const selected=await resolveCard(proof.selection,card);await selectFeature(selected,{nativePath:proof.selection.nativePath});close();}));
    }catch(problem){if(problem.name!=="AbortError"&&g===generation)note.textContent=problem.message;}finally{node.disabled=false;}
  },"primary");
  const close=()=>{generation++;controller?.abort();dialog.close();dialog.remove();};
  const scoped=el("section",null,"native-form");
  if(card.retainedTask&&work){
    const instruction=el("textarea");instruction.setAttribute("aria-label","Scoped reinspection instruction");instruction.placeholder="Describe the actual selected observation to reconsider";
    scoped.append(el("h3","Reinspect selected observation"),el("p","Reuses the original completed task and its captured evidence. A new interpretation must pass the independent protection check; rejected candidates remain inspectable.","caption"),instruction,
      button("Start scoped reinspection",async node=>{
        const row=rows[Number(subject.value)],text=instruction.value.trim();
        if(!row||!text||kind.value==="attribute"&&!family.value||kind.value==="hypothesis"&&!row.hasDecision){note.textContent="Select the actual subject, scope and instruction first.";return;}
        node.disabled=true;const scope={object:card.id,reading:Number(baseline.value),subject:row.subject,kind:kind.value,sourceTask:card.retainedTask,...(kind.value==="attribute"?{family:family.value}:{})};
        try{
          const submitted=await rpc("derivativeTask",{...pin,operation:"reinspect",task:card.retainedTask.task,instruction:text,scope});
          if(submitted.protocol!=="asterion.action-task/1"||!submitted.task?.id)throw Error("No actual scoped task was admitted.");
          close();await durableTask(submitted,work,card,expanded,true,{outputs:[{namespace:pin.namespace,revision:pin.revision,object:card.id}],taskCheckpoint:card.retainedTask});
        }catch(problem){note.textContent=problem.message;node.disabled=false;}
      },"primary"));
  }
  panel.append(el("h2","Protected Identification alternative review"),el("p","Choose actual retained interpretations. The native comparison rejects changed source evidence and unrelated fields. It neither edits canonical Knowledge nor performs new inference.","caption"),
    el("label","Original interpretation"),baseline,subject,button("First subject page",()=>readBase()),button("Next subject page",()=>{if(next!=null)readBase(next);else note.textContent="End of subject pages.";}),
    kind,family,alternate,otherReading,compare,note,evidence,scoped,button("Close",close));dialog.append(panel);dialog.addEventListener("cancel",e=>{e.preventDefault();close();});document.body.append(dialog);dialog.showModal();
  await readBase();await readAlternate();
}
function identificationView(card, expanded) {
  const v = card.native, box = el("div", null, "identification-result"), toolbar = el("div", null, "view-controls"),
    stateLabel = el("p", words(v.interpretationState || "unresolved interpretation"), "caption"),
    layout = el("div", null, "identification-layout"), viewport = el("div", null, "identification-evidence image-viewport"),
    stage = el("div", null, "identification-stage"), detail = el("section", null, "identification-detail"), choices = el("div", null, "identification-subjects");
  const interpretations = Array.isArray(v.interpretations) ? v.interpretations : [], measurements = v.measurements?.measurements || [],
    shape = v.pixels?.shape, sourceExtent = measurements[0]?.support?.sourceExtent,
    height = sourceExtent?.[0] ?? (shape?.length === 4 ? shape[2] : null), width = sourceExtent?.[1] ?? (shape?.length === 4 ? shape[3] : null),
    maskShape = measurements[0]?.support?.maskShape ?? v.observations?.mask_logits?.shape?.slice(2),
    maskHeight = maskShape?.[0], maskWidth = maskShape?.[1];
  if (!Number.isSafeInteger(width) || !Number.isSafeInteger(height) || width <= 0 || height <= 0) throw new Error("Identification evidence lacks its actual source image extent.");
  stage.style.aspectRatio = `${width}/${height}`;
  const source = v.source, sourceObject = source?.object || source?.object_id;
  if (source?.resource && source?.mime?.startsWith("image/")) {
    const image = el("img"); image.alt = "Original identification evidence"; image.src = mediaURL(source, { ...card, handle: { ...source, object: sourceObject } }); stage.append(image);
  } else {
    if (!Array.isArray(shape) || shape.length !== 4 || shape[0] !== 1 || ![3, 4].includes(shape[1]) || shape[2] !== height || shape[3] !== width ||
      !Array.isArray(v.pixels?.values) || v.pixels.values.length !== shape[1] * height * width) throw new Error("Identification evidence has no retained readable source or actual decoded pixel tensor.");
    const canvas = el("canvas"), area = width * height; canvas.width = width; canvas.height = height;
    const context = canvas.getContext("2d"); if (!context) throw new Error("The source evidence canvas is unavailable."); const pixels = context.createImageData(width, height);
    for (let index = 0; index < area; index++) for (let channel = 0; channel < 4; channel++) {
      const sample = channel < shape[1] ? v.pixels.values[channel * area + index] : 1;
      if (!Number.isFinite(sample) || sample < -1 || sample > 1) throw new Error("Decoded evidence pixels exceed their declared signed-unit domain.");
      pixels.data[4 * index + channel] = Math.round((sample + 1) * 127.5);
    }
    context.putImageData(pixels, 0, 0); canvas.setAttribute("role", "img"); canvas.setAttribute("aria-label", "Retained decoded evidence pixels"); stage.append(canvas);
  }
  const maskCanvas = el("canvas", null, "identification-mask"), landmarks = svg("svg", { viewBox: `0 0 ${width} ${height}`, "aria-label": "Actual measured source landmarks" });
  landmarks.classList.add("identification-landmarks"); stage.append(maskCanvas, landmarks); viewport.append(stage, choices); layout.append(viewport, detail);
  let readingIndex = 0, partitionIndex = null, partitionPage = null, subjects = [], subjectsPath = "", decisions = [], decisionsPath = "";
  let displayedPage = 0, selectionEpoch = 0;
  const nativePath = parts => "/" + parts.map(part => String(part).replaceAll("~", "~0").replaceAll("/", "~1")).join("/");
  const selectPath = async path => {
    const prefix = `/interpretations/${readingIndex}/partitions/alternatives/`;
    if (partitionPage && path.startsWith(prefix)) {
      const generation=++selectionEpoch, page=partitionPage;
      const request={ ...nativePin(card), object: card.id, operation: "open",
        pagePath: page.path, pointer: "/content/alternatives/" + path.slice(prefix.length) };
      const selected = await rpc("viewRecognitionEvidence",request);
      if(!card.viewScope.disposed&&partitionPage===page&&generation===selectionEpoch){
        const selection=requireRetainedEvidenceRoute(selected,request,page.descriptor);
        showRetainedPartitionField(card,page,path.slice(prefix.length),selection);
      }
      return selected;
    }
    selectionEpoch++;
    return selectFeature(card, { nativePath: path });
  };
  const table = (values, path, title) => { const section = el("section", null, "detail-section"), rows = el("table", null, "evidence-table"); section.append(el("h3", title));
    const head = el("thead"), header = el("tr"); for (const text of ["Observed role", "Retained value", "Evidence state"]) header.append(el("th", text)); head.append(header); rows.append(head);
    const body = el("tbody"); for (const [key, value] of Object.entries(values || {})) { const row = el("tr"), name = el("td"), observed = el("td"), status = el("td");
      name.append(button(words(key), () => selectPath(path + "/" + key.replaceAll("~", "~0").replaceAll("/", "~1")), "source-link"));
      observed.textContent = display(value?.values ?? value?.value ?? value?.identity ?? value); status.textContent = words(value?.status || value?.state || "retained evidence");
      row.append(name, observed, status); body.append(row); } rows.append(body); section.append(rows); return section; };
  const maskFor = subject => { if (Array.isArray(subject.mask)) return subject.mask;
    const regionIDs = Array.isArray(subject.regions) ? subject.regions : Number.isSafeInteger(subject.region) ? [subject.region] : [];
    if (!regionIDs.length) return null;
    const masks = regionIDs.map(region => v.masks?.[region]); if (masks.some(mask => !Array.isArray(mask))) return null;
    const count = maskWidth * maskHeight; if (!Number.isSafeInteger(count) || count <= 0 || masks.some(mask => mask.length !== count)) throw new Error("Subject masks disagree with their actual native extent.");
    if (masks.length === 1) return masks[0];
    return Array.from({ length: count }, (_, pixel) => masks.some(mask => mask[pixel] === true)); };
  const clearMask = () => { const context = maskCanvas.getContext("2d"); if (context) context.clearRect(0, 0, maskCanvas.width, maskCanvas.height); landmarks.replaceChildren(); };
  const highlight = subject => { clearMask(); const mask = maskFor(subject);
    if (mask && Number.isSafeInteger(maskWidth) && Number.isSafeInteger(maskHeight) && maskWidth > 0 && maskHeight > 0) {
      if (mask.length !== maskWidth * maskHeight || mask.some(value => typeof value !== "boolean")) throw new Error("The selected subject has no exact Boolean native region mask.");
      maskCanvas.width = maskWidth; maskCanvas.height = maskHeight; const context = maskCanvas.getContext("2d"); if (!context) throw new Error("The evidence mask canvas is unavailable.");
      const pixels = context.createImageData(maskWidth, maskHeight); for (let index = 0; index < mask.length; index++) if (mask[index]) pixels.data.set([217, 199, 155, 90], index * 4); context.putImageData(pixels, 0, 0);
    }
    const regionIDs = subject.regions || (Number.isSafeInteger(subject.region) ? [subject.region] : []);
    for (const region of regionIDs) { const measurementIndex = measurements.findIndex(value => value.region === region), measured = measurements[measurementIndex];
      for (let index = 0; index < (measured?.landmarks?.length || 0); index++) { const landmark = measured.landmarks[index], point = landmark.position;
        if (landmark.status !== "observed-inferred" || !Array.isArray(point) || point.length !== 2 || !point.every(Number.isFinite)) continue;
        const node = svg("circle", { cx: point[0] * width, cy: point[1] * height, r: Math.max(width, height) / 180,
          tabindex: 0, role: "button", "aria-label": `Measured landmark ${landmark.index ?? index + 1}` });
        const select = () => selectPath(nativePath(["measurements", "measurements", measurementIndex, "landmarks", index])); node.onclick = event => { event.stopPropagation(); select().catch(error); };
        node.onkeydown = event => { if (["Enter", " "].includes(event.key)) { event.preventDefault(); select().catch(error); } }; landmarks.append(node);
      }
    }
  };
  const showSubject = async (index, inspect = true) => { if (card.viewScope.disposed) return; const subject = subjects[index]; if (!subject) return;
    for (const [ordinal, node] of [...choices.children].entries()) node.setAttribute("aria-pressed", ordinal === index ? "true" : "false");
    highlight(subject); detail.replaceChildren(el("h3", subject.label || subject.name || `Subject ${index + 1}`));
    const decisionIndex = decisions.findIndex(value => value.subject === subject.identity), decision = decisions[decisionIndex];
    detail.append(el("p", decision?.identity ? `Identity: ${display(decision.identity)}` : "Identity remains unresolved.", "identification-status"));
    if (decision) { const section = el("section", null, "detail-section"); section.append(el("h3", words(decision.status || "Identification evidence")),
      button("Inspect identity evidence", () => selectPath(`${decisionsPath}/${decisionIndex}`), "source-link"), valueView(decision, card));
      const pageOwners = decision.members?.length ? decision.members : [decision];
      for (const owner of pageOwners) for (const [pageIndex, page] of (owner.candidatePages || []).entries()) {
        const sourceReading = interpretations[page.selection.reading], sourceIndex = sourceReading?.identifications?.findIndex(row => row.subject === page.selection.subject);
        if (sourceIndex === undefined || sourceIndex < 0 || sourceReading.identifications[sourceIndex].candidatePages?.[pageIndex]?.resource !== page.resource)
          throw new Error("Comparison evidence page has no exact retained observed-subject owner.");
        section.append(recognitionPageBrowser(card, `/interpretations/${page.selection.reading}/identifications/${sourceIndex}/candidatePages/${pageIndex}`,
          `Actual comparison page ${pageIndex + 1} · ${page.selection.count} candidates`,page));
      } detail.append(section); }
    const members = subject.members?.length ? subject.members : [subject];
    for (const [memberIndex, member] of members.entries()) { const path = subject.members?.length ? `${subjectsPath}/${index}/members/${memberIndex}` : `${subjectsPath}/${index}`;
      detail.append(table(member.observations, `${path}/observations`, members.length > 1 ? `Region ${member.region + 1}` : "Subject observations"));
      const measurementIndex = measurements.findIndex(value => value.region === member.region);
      if (measurementIndex >= 0) { const measured = measurements[measurementIndex], section = el("details", null, "native-details"); section.append(el("summary", "Source measurements"));
        for (const field of ["color", "shape", "landmarks", "ratios", "support"]) if (measured[field] != null) section.append(button(words(field), () => selectPath(nativePath(["measurements", "measurements", measurementIndex, field])), "source-link"), valueView(measured[field], card)); detail.append(section); }
    }
    if (inspect) await selectPath(`${subjectsPath}/${index}`);
  };
  const readingSelect = el("select"), partitionSelect = el("select"), partitionPageSelect = el("select"); partitionPageSelect.setAttribute("aria-label", "Retained partition evidence page"); readingSelect.setAttribute("aria-label", "Retained interpretation"); partitionSelect.setAttribute("aria-label", "Subject partition");
  const imageFacts = el("section", null, "identification-image-facts");
  const update = () => { clearMask(); choices.replaceChildren(); detail.replaceChildren(); const reading = interpretations[readingIndex]; imageFacts.replaceChildren();
    if (!reading) { unavailable(detail, "The owned analysis retained no complete interpretation. Its source evidence and correction record remain available."); return; }
    const alternatives = partitionPage?.alternatives || reading.partitions?.alternatives || []; partitionSelect.replaceChildren(); partitionPageSelect.replaceChildren();
    const inline = el("option", "Region observations / inline partition"); inline.value = ""; partitionPageSelect.append(inline);
    for (const [index, page] of (reading.partitions?.alternativePages || []).entries()) { const option = el("option", `Evidence page ${index + 1} · ${page.selection.count} alternatives`); option.value = String(index); partitionPageSelect.append(option); }
    partitionPageSelect.value = partitionPage === null ? "" : String(partitionPage.index);
    const regions = el("option", "Individual region observations"); regions.value = ""; partitionSelect.append(regions);
    alternatives.forEach((value, index) => { const option = el("option", `Subject partition ${(partitionPage?.start || 0) + index + 1} · ${value.subjects?.length ?? 0} subjects`); option.value = String(index); partitionSelect.append(option); });
    if (partitionIndex !== null && !alternatives[partitionIndex]) partitionIndex = null;
    partitionSelect.value = partitionIndex === null ? "" : String(partitionIndex);
    const partition = partitionIndex === null ? null : alternatives[partitionIndex]; subjects = partition?.subjects || reading.subjects || []; decisions = partition?.identifications || reading.identifications || [];
    subjectsPath = nativePath(partition ? ["interpretations", readingIndex, "partitions", "alternatives", partitionIndex, "subjects"] : ["interpretations", readingIndex, "subjects"]);
    decisionsPath = nativePath(partition ? ["interpretations", readingIndex, "partitions", "alternatives", partitionIndex, "identifications"] : ["interpretations", readingIndex, "identifications"]);
    subjects.forEach((subject, index) => { const node = button(subject.label || subject.name || `Subject ${index + 1}`, () => showSubject(index)); node.setAttribute("aria-pressed", "false"); choices.append(node); });
    stateLabel.textContent = `${words(v.interpretationState || "unresolved interpretation")} · Viewing interpretation ${readingIndex + 1} of ${interpretations.length}` +
      (reading.partitions?.complete === false ? " · Subject partition search is incomplete" : "");
    imageFacts.append(table(reading.imageObservations, nativePath(["interpretations", readingIndex, "imageObservations"]), "Image observations"));
    for (const [index, relation] of (reading.sceneRelations || []).entries()) imageFacts.append(button(relation.label || relation.type || relation.predicate || `Scene relation ${index + 1}`,
      () => selectPath(nativePath(["interpretations", readingIndex, "sceneRelations", index])), "source-link"), valueView(relation, card));
    if (subjects.length === 1) showSubject(0, false).catch(error); else detail.append(el("p", subjects.length ? "Select an actual subject region to inspect its evidence and identity alternatives." : "This interpretation retains no established subject region.", "copy"));
  };
  interpretations.forEach((value, index) => { const option = el("option", `Interpretation ${index + 1}`); option.value = String(index); readingSelect.append(option); });
  readingSelect.onchange = () => { displayedPage++; selectionEpoch++; partitionPageSelect.disabled=false; readingIndex = Number(readingSelect.value);
    partitionIndex = null; partitionPage = null; update(); selectPath(nativePath(["interpretations", readingIndex])).catch(error); };
  partitionPageSelect.onchange = async () => { const index = partitionPageSelect.value === "" ? null : Number(partitionPageSelect.value), requestedReading = readingIndex;
    const generation=++displayedPage;selectionEpoch++;partitionPageSelect.disabled = true;
    const current=()=>!card.viewScope.disposed&&generation===displayedPage&&readingIndex===requestedReading;
    try { if (index === null) partitionPage = null; else {
      const path = `/interpretations/${requestedReading}/partitions/alternativePages/${index}`, descriptor = interpretations[requestedReading].partitions.alternativePages[index];
      if(descriptor?.kind!=="subject-partitions"||descriptor.selection?.reading!==requestedReading||
        descriptor.selection.ordinal!==index||!Number.isSafeInteger(descriptor.selection.start)||descriptor.selection.start<0)throw Error("Invalid owned partition page index.");
      const request={ ...nativePin(card), object: card.id, operation: "read", pagePath: path, pointer: "/content/alternatives" };
      const reply = await rpc("viewRecognitionEvidence",request);
      if(!current())return;
      requireRetainedEvidenceRoute(reply,request,descriptor);
      if (!Array.isArray(reply.value) || reply.value.length !== descriptor.selection.count) throw new Error("Retained partition evidence page coverage changed.");
      partitionPage = { path, index, start: descriptor.selection.start, alternatives: reply.value, descriptor };
    } partitionIndex = null; update(); } catch (failure) { if(current()){partitionPageSelect.value=partitionPage===null?"":String(partitionPage.index);error(failure);} }
    finally { if(current())partitionPageSelect.disabled = false; }
  };
  partitionSelect.onchange = () => { selectionEpoch++;partitionIndex = partitionSelect.value === "" ? null : Number(partitionSelect.value); update();
    if (partitionIndex !== null) selectPath(nativePath(["interpretations", readingIndex, "partitions", "alternatives", partitionIndex])).catch(error); };
  let press = null; stage.addEventListener("pointerdown", event => { press = [event.clientX, event.clientY]; });
  stage.onclick = event => { if (press && Math.hypot(event.clientX - press[0], event.clientY - press[1]) > 4) return;
    if (!Number.isSafeInteger(maskWidth) || !Number.isSafeInteger(maskHeight)) return; const rect = stage.getBoundingClientRect(),
    x = Math.floor((event.clientX - rect.left) / rect.width * maskWidth), y = Math.floor((event.clientY - rect.top) / rect.height * maskHeight);
    if (x < 0 || y < 0 || x >= maskWidth || y >= maskHeight) return;
    const matches = subjects.map((subject, index) => maskFor(subject)?.[y * maskWidth + x] === true ? index : null).filter(index => index !== null);
    if (matches.length === 1) showSubject(matches[0]).catch(error);
    else if (matches.length > 1) { detail.replaceChildren(el("h3", "Overlapping subject evidence")); for (const index of matches) detail.append(button(subjects[index].label || `Subject ${index + 1}`, () => showSubject(index))); }
  };
  toolbar.append(readingSelect, partitionPageSelect, partitionSelect);
  if(!nativePin(card).hostView&&!nativePin(card).outputView&&(interpretations.length>1||card.retainedTask))toolbar.append(button("Review or reinspect protected observations",()=>protectedRecognitionReview(card,[],readingIndex,box,expanded))); if (sourceObject && source?.namespace && source?.revision) toolbar.append(sourceButton({ ...source, object: sourceObject }, "Open source evidence", card));
  const correction = el("details", null, "native-details"); correction.append(el("summary", "Correction and evidence search"), button("Inspect recorded corrections", () => selectPath("/correction"), "source-link"), valueView(v.correction, card));
  box.append(toolbar, stateLabel, layout, imageFacts, correction); imageExploration(stage, expanded, null, card.viewGroup, card.viewScope); update(); return box;
}
async function renderNative(card, expanded = false) {
  if (!card?.native) return el("p", "The referenced native content is unavailable.", "unavailable");
  const key = `${card.handle?.namespace}:${card.handle?.revision}:${card.id}`;
  if (card.viewPath?.includes(key)) return sourceButton(card.handle, `Open ${card.title}`, card);
  card = { ...card, viewScope: card.viewScope || viewScope(expanded), viewPath: [...(card.viewPath || []), key] };
  if (card.viewScope.disposed) return el("div");
  switch (card.medium) {
    case "illustration": return illustration(card, expanded);
    case "mesh": return mesh(card, expanded);
    case "identity": return identity(card, expanded);
    case "independent-asset": { const row = el("div", null, "comparison"); row.append(await renderNative({ ...card.illustration, viewScope: card.viewScope, viewPath: card.viewPath }, expanded), await renderNative({ ...card.mesh, viewScope: card.viewScope, viewPath: card.viewPath }, expanded)); return row; }
    case "audio": return audioView(card, expanded);
    case "animation": return animation(card, expanded);
    case "taxonomy": return taxonomy(card);
    case "controls": return controls(card);
    case "relations": return relationships(card.native.relations || card.native, card);
    case "production": return production(card, expanded);
    case "theme-version": { const box = el("div", null, "card-body"); if (card.native.description) box.append(el("p", card.native.description, "copy")); box.append(button("Explore this version", async () => { const version = card.native.version || card.native.id || card.id;
        if (card.fileView?.selectVersion) return card.fileView.selectVersion(version);
        if (card.handle.namespace === state.file.namespace) { state.version = version; await load(); }
        else { dispose(true); const scope = viewScope(true), content = await embeddedFile(card.handle, true, scope, version); if (!scope.disposed) { by("expanded-title").textContent = card.title; by("expanded-role").textContent = "Complete Theme version"; by("expanded-content").replaceChildren(content); if (!by("expanded").open) by("expanded").showModal(); } }
      }, "primary")); return box; }
    case "theme-system": { const box = el("div", null, "card-body"); for (const value of card.native.representations || []) box.append(await renderNative(await resolveCard(value, card), expanded)); for (const key of ["requirements", "dependencies", "variation", "interaction", "verification"]) { const section = el("section", null, "detail-section"); section.append(el("h3", words(key)), valueView(card.native[key])); box.append(section); } return box; }
    case "motion": return motionView(card, expanded);
    case "study": case "audio-study": case "animation-study": case "mechanism-study": case "evolution": return studies(card, expanded);
    case "style-grammar": return styleGrammar(card, expanded);
    case "music-grammar": return musicGrammar(card, expanded);
    case "mechanism": { const box = el("div", null, "card-body"); if (card.native.description) box.append(el("p", card.native.description, "copy")); for (const value of card.native.examples || []) box.append(await renderNative(await resolveCard(value, card), expanded));
      box.append(valueView(card.native.rules || card.native.observables || card.native.grammar || Object.fromEntries(Object.entries(card.native).filter(([key]) => !["actions", "examples", "description"].includes(key)))));
      const actions = el("div", null, "actions"); for (const [name, action] of Object.entries(card.actions || {})) if (action.state === "bound") actions.append(button(words(name), () => contextualAction(card, action))); box.append(actions); return box; }
    case "result": case "native": { const v = card.native, media = items(card); if (Array.isArray(v.interpretations) && v.pixels && v.measurements) return identificationView(card, expanded); if (v.blocks || v.text) return textView(card); if (v.vertices || v.assetType === "gltf" || media.some(i => i.mime?.startsWith("model/"))) return mesh(card, expanded); if (media.some(i => i.mime?.startsWith("audio/"))) return audioView(card, expanded); if (v.frames || media.some(i => i.mime?.startsWith("video/"))) return animation(card, expanded); if (v.paths || v.regions || v.layers || media.some(i => i.mime?.startsWith("image/"))) return illustration(card, expanded);
      if (v.score?.events) { const box = el("div", null, "card-body"); box.append(scoreView(v.score, (_, index) => selectFeature(card, { nativePath: `/score/events/${index}` }).catch(error)), valueView(v.clock), valueView(v.source)); return box; }
      if (v.targetFile) { const handle = typeof v.targetFile === "object" ? v.targetFile : { object: v.targetFile };
        if (!handle.namespace || !handle.revision || !handle.object) throw new Error("The constructed file has no independent pinned inspection handle.");
        return embeddedFile(handle, expanded, card.viewScope); } return valueView(v.observations || v); }
    default: { const box = el("div", null, "card-body"); box.append(valueView(card.native));
      const actions = el("div", null, "actions"); for (const [name, action] of Object.entries(card.actions || {})) if (action.state === "bound") actions.append(button(words(name), () => contextualAction(card, action))); if (actions.children.length) box.append(actions); return box; }
  }
}
async function embeddedFile(handle, expanded, parentScope, version) {
  let currentVersion = version || handle.version || null;
  let target = await rpc("derivativeDescribe", { ...nativePin(handle), object: handle.object, headerOnly: true });
  const box = el("div"), navigation = el("nav", null, "nested-sections"), content = el("div");
  if (!target.humanFacing) { box.append(el("p", "This native Identification Taxonomy is available to machine queries.", "copy")); return box; }
  let nestedScope = null, generation = 0, versionGeneration = 0;
  const controller = { get namespace() { return target.namespace; }, get revision() { return target.revision; }, get sections() { return target.sections; },
    get contextualOffers() { return target.contextualOffers; }, get clips() { return target.clips; },
    async selectSection(id) { return open(id); },
    async selectVersion(selected) { const ticket = ++versionGeneration; currentVersion = selected;
      await open("overview"); if (ticket !== versionGeneration || parentScope.disposed) return; } };
  const open = async id => { const current = ++generation; nestedScope?.dispose(); nestedScope = viewScope(expanded, parentScope);
    for (const node of navigation.children) node.setAttribute("aria-current", node.dataset.section === id ? "page" : "false");
    const request = new AbortController(); retain(() => request.abort(), expanded, nestedScope);
    const next = await rpc("derivativeDescribe", { ...nativePin(handle), object: handle.object, section: id,
      ...(currentVersion ? { version: currentVersion } : {}) }, request.signal);
    if (current !== generation || parentScope.disposed) return; target = next;
    const rendered = await renderSections(target, id, expanded, nestedScope, controller); if (current === generation && !parentScope.disposed) content.replaceChildren(rendered); };
  for (const section of target.sections || []) { const node = button(section.title, () => open(section.id)); node.dataset.section = section.id; navigation.append(node); }
  box.append(navigation, content); if (target.sections?.length) await open(target.sections[0].id); return box;
}
async function renderCard(card, expanded) {
  const outer = el("article", null, `card ${card.medium === "identity" ? "identity" : ""} ${card.medium === "illustration" ? "illustration" : ""}`);
  if (card.role === "character.model") outer.classList.add("hero"); if (["production", "taxonomy", "theme-system", "theme-version", "evolution", "result", "relations"].includes(card.medium)) outer.classList.add("wide");
  const head = el("header", null, "card-header"); head.append(el("h2", card.title), button("Explore", () => expand(card))); outer.append(head, await renderNative(card, expanded));
  outer.onfocusin = () => { state.card = card; state.selection = card.handle; selectionCaption(); };
  outer.onclick = event => { if (!event.target.closest("button,audio,video,input,select,textarea,canvas,svg")) selectNative(card.handle).catch(error); }; return outer;
}
async function renderSections(file, id, expanded = false, scope = viewScope(expanded), fileView) { const atlas = el("div", null, "atlas"), section = file.sections?.find(s => s.id === id); if (section) for (const card of section.cards) { if (scope.disposed) break; atlas.append(await renderCard({ ...card, viewScope: scope, fileView }, expanded)); } return atlas; }
async function showSection(id) {
  state.section = id; const generation = ++state.generation; dispose(); for (const node of by("sections").children) node.setAttribute("aria-current", node.dataset.section === id ? "page" : "false");
  const request = new AbortController(); retain(() => request.abort(), false);
  const selected = await rpc("derivativeDescribe", { ...nativePin(state.file), section: id, ...(state.version ? { version: state.version } : {}) }, request.signal);
  if (generation !== state.generation) return; state.file = selected;
  const content = await renderSections(state.file, id); if (generation !== state.generation) return; by("content").replaceChildren();
  if (state.file.missing?.length) by("content").append(el("p", "Required native content or operations for this section are unavailable in this revision.", "incomplete-note"));
  if (state.file.selectedVersion) by("content").append(el("p", `Version: ${state.file.selectedVersion}`, "copy"));
  if(id==="evolution"&&state.file.matchedEvolution){
    const m=state.file.matchedEvolution, panel=el("section",null,"card-body");
    panel.append(el("h2","Independent matched review"),el("p","Baseline "+m.baseline+" → candidate "+m.candidate,"copy"),
      el("p","Coverage "+m.coverage+". "+words(m.disposition)+". "+(m.initialExperiment?"Initial comparison only; promotion prohibited.":"No promotion implied."),"copy"),
      el("p","Paired loss = candidate minus baseline. Lower is better. Statistical bounds are reported separately from the observed direction.","copy"));
    for(const row of m.metrics)panel.append(el("p",row.metric+" / "+row.stratum+": "+row.direction+" ("+row.pairedMean+"), upper bound "+row.upperBound+
      ", "+row.groups+" independent groups. Metric bound "+(row.pass?"met.":"not met."),"copy"));
    panel.append(el("p","Review "+m.reviewDigest+". Development examples below are separate from protected evaluation.","caption"));
    by("content").append(panel);
  }
  if(id==="laboratory"){const scope=researchScope(state.file,state.capabilities?.research);if(scope){const panel=el("section",null,"card-body"),output=el("div");panel.append(button("Research series and review characters",()=>launchResearch(scope,output),"primary"),output);by("content").append(panel);}}
  by("content").append(content);
}
async function expand(card) { dispose(true); const scope = viewScope(true); card = { ...card, viewScope: scope, viewPath: [] }; state.card = card; state.selection = card.handle; selectionCaption(); by("expanded-title").textContent = card.title; by("expanded-role").textContent = words(card.role || card.medium); const content = await renderNative(card, true); if (scope.disposed) return; by("expanded-content").replaceChildren(content); if (!by("expanded").open) by("expanded").showModal(); await selectNative(card.handle); }
function selectionCaption() { const selected = state.selection, parts = [state.card?.title || state.file?.title || "This file"]; if (selected?.feature) parts.push(selected.feature); if (selected?.time !== undefined) parts.push(timeLabel(selected.time)); const quote = selected?.textRange?.text || selected?.text; if (quote) parts.push(`“${quote.slice(0, 100)}”`); by("selection-caption").textContent = parts.join(" · "); }
async function showContext(card, context, related = []) {
  by("context-title").textContent = card.title; by("context-content").replaceChildren();
  if(context.textRange)by("context-content").append(nativeSelectedTextContext(context.textRange));
  for (const key of ["requirements", "dependencies", "variation", "interaction", "verification", "evidence", "provenance"]) { const value = context[key] ?? card.native?.[key]; if (value == null) continue; const section = el("section", null, "detail-section"); section.append(el("h3", words(key)), valueView(value)); by("context-content").append(section); }
  if (context.correspondences?.length) { const section = el("section", null, "detail-section"); section.append(el("h3", "Corresponding representations")); for (const relation of context.correspondences) section.append(sourceButton(relation.representation, relation.native?.title, card)); by("context-content").append(section); }
  if (card.relations?.length || context.relations?.length) by("context-content").append(relationships(context.relations || card.relations, card));
  if (related.length) { const section = el("section", null, "detail-section"); section.append(el("h3", "Related knowledge")); for (const object of related) section.append(sourceButton(object.id, native(object)?.title || object.id, card)); by("context-content").append(section); }
  if (!by("context-content").children.length) by("context-content").append(valueView(context.native ?? card.native)); by("context").hidden = false;
}
async function selectNative(reference, owner) { const handle = typeof reference === "object" ? reference : { object: reference }, source = owner || state.card || state.file, result = await rpc("derivativeSelect", { ...nativePin(handle, source), object: handle.object }); state.selection = result.selection; state.card = { ...result.content, fileView: source.fileView }; selectionCaption(); await showContext(state.card, result.context || {}, result.related || []); }
async function selectFeature(card, feature, request = {}) { if (!feature) return selectNative(card.handle); const selector = typeof feature === "object" && feature.nativePath ? { nativePath: feature.nativePath } : { feature };
  const selection={...card.handle,...selector}, current=()=>!card.viewScope?.disposed&&state.selection===selection&&(request.current?.()??true);
  state.card=card;state.selection=selection;selectionCaption();
  const result = await rpc("derivativeSelect", { ...nativePin(card), object: card.id, ...selector },request.signal);
  if(!current())return;
  const featureNative = native(result.featureRecord), selected = result.featureRecord ? { ...card, native: featureNative, title: featureNative?.title || featureNative?.name || featureNative?.canonicalLabel || (typeof feature === "string" ? feature : feature.nativePath) } : card;
  await showContext(selected, { ...(result.context || {}), native: featureNative ?? result.context?.native, correspondences: result.correspondence?.correspondences, relations: result.featureRelations || result.context?.relations }, result.related || []);
  if (current() && !result.featureRecord && result.featureMatches?.length > 1) { const choices = el("section", null, "detail-section"); choices.append(el("h3", "Choose the corresponding native role"));
    for (const match of result.featureMatches) choices.append(button(native(match)?.title || native(match)?.name || match.nativePath, () => selectFeature(card, { nativePath: match.nativePath })));
    by("context-content").prepend(choices); } }
async function load() {
  state.capabilities = await rpc("capabilities");
  const file = await rpc("derivativeDescribe", { headerOnly: true }); state.file = file; state.selection = null; state.card = null;
  by("title").textContent = file.title || file.profileTitle; by("profile").textContent = file.profileTitle || file.profile; by("clip").hidden = !file.profile?.startsWith("E") && !["K02", "K05"].includes(file.profile); by("conversation").hidden = !file.humanFacing; by("context").hidden = true; by("sections").replaceChildren();
  if (!file.humanFacing) { dispose(); by("content").replaceChildren(el("div", "Identification Taxonomy is available through native queries and the Identification laboratory.", "scope-note")); return; }
  for (const section of file.sections) { const node = button(section.title, () => showSection(section.id)); node.dataset.section = section.id; by("sections").append(node); }
  const id = file.sections.some(s => s.id === state.section) ? state.section : file.sections[0]?.id; if (id) await showSection(id); selectionCaption(); status();
}
function openSelection(mode,revision=state.file?.revision,maximumBytes=null) {
  const picker = by("file"); picker.value = ""; picker.onchange = async () => { if (!picker.files.length) return; try {
    if(mode==="/link"&&revision!==state.file?.revision)throw new Error("The receiving workspace revision changed.");
    if(maximumBytes!==null&&picker.files[0].size>maximumBytes)throw new Error("Selected file exceeds the actual contextual source byte grant.");
    status(mode === "/open" ? "Opening file…" : "Binding selected knowledge…");
    const headers={"X-Asterion":token,...(mode==="/link"&&revision?{"X-Receiver-Revision":revision}:{})};
    const response=await fetch(mode,{method:"POST",headers,body:picker.files[0]}),reply=await response.json();
    if(!response.ok||!reply.ok)throw new Error(reply.message||"The file could not be opened.");
    if(mode==="/link"&&state.file?.native&&(!reply.result?.attached||reply.result.recipient?.revision!==revision))throw new Error("The exact contextual source was not admitted.");
    if (mode === "/open") { state.version = null; state.section = null; state.drafts.clear(); state.methodDrafts.clear(); by("conversation-log").replaceChildren(); } await load();
  } catch(reason){error(reason);} }; picker.click();
}
async function ask(utterance, clarification, capturedContext, capturedPin) {
  const pin = capturedPin || nativePin(state.selection || state.file), context = capturedContext || { namespace: pin.namespace, revision: pin.revision, version: state.selection?.version || state.version, section: state.section, selection: state.selection, locale: navigator.language, units: "file-native" };
  const response = await rpc("conversationResolve", { ...pin, utterance, context, selection: state.selection, clarification, previous: state.lastResolution }); state.lastResolution = response.resolution || response.id || null;
  const entry = el("article", null, "conversation-entry"); entry.append(el("p", utterance, "question"));
  if (response.state === "ambiguous" || response.alternatives?.length) { entry.append(el("p", response.question || "Which interpretation do you mean?")); const resolution = response.resolution || response.id;
    for (const alternative of response.alternatives || []) entry.append(button(alternative.label || display(alternative.intent), () => ask(utterance, { resolution, choice: alternative.id }, response.record.context, pin))); }
  else { entry.append(el("p", display(response.answer?.text || response.text || response.answer || response.reason || response.result))); for (const reference of response.references || []) entry.append(sourceButton(reference.object, reference.label));
    if (response.patch && response.state === "awaiting-authorization") { const resolution = state.lastResolution; entry.append(button("Apply this change", async () => { const committed = await rpc("conversationCommit", { ...pin, resolution, patch: response.patch }); entry.append(el("p", display(committed.answer?.text || committed.reason || (committed.status === "committed" ? "The recorded change was applied." : committed.status === "awaiting-joint-publication" ? "The candidate is retained; the current revision is unchanged pending the common decision." : committed.status)))); if (committed.status === "committed") await load(); })); }
    if (response.state === "constructing" && response.result?.protocol === "asterion.native-creator/1") await durableCreator(response.result, entry, state.file, false, true);
    if (response.state === "constructing" && response.result?.protocol === "asterion.native-collection/1") await durableCollection(response.result, entry, state.file, false, true);
    if (response.revision && response.revision !== state.file.revision) await load(); }
  by("conversation-log").append(entry); entry.scrollIntoView({ block: "nearest" });
}
by("ask-form").onsubmit = async event => { event.preventDefault(); const text = by("utterance").value.trim(); if (!text || !state.file) return; by("ask").disabled = true; try { await ask(text); by("utterance").value = ""; by("utterance").style.height = ""; } catch (reason) { error(reason); } finally { by("ask").disabled = false; } };
by("utterance").oninput = () => { by("utterance").style.height = "auto"; by("utterance").style.height = `${Math.min(180, by("utterance").scrollHeight)}px`; };
by("utterance").onkeydown = event => { if (event.key === "Enter" && !event.shiftKey) { event.preventDefault(); by("ask-form").requestSubmit(); } };
by("open").onclick = by("welcome-open").onclick = () => openSelection("/open"); by("clip").onclick = () => openSelection("/link");
by("home").onclick = event => { event.preventDefault(); if (state.file?.sections?.length) showSection(state.file.sections[0].id).catch(error); };
by("file-menu").onclick = () => { const open = by("file-options").hidden; by("file-options").hidden = !open; by("file-menu").setAttribute("aria-expanded", String(open)); };
by("context-dismiss").onclick = () => by("context").hidden = true; by("expanded-close").onclick = () => by("expanded").close(); by("expanded").onclose = () => { dispose(true); by("expanded-content").replaceChildren(); };
by("export").onclick = async () => { by("file-options").hidden = true; if (!state.card) { status("Select the content you want to export."); return; } try {
  dispose(true); by("expanded-title").textContent = `Export ${state.card.title}`; by("expanded-role").textContent = "Conventional files"; const box = el("div", null, "actions"), card = state.card;
  for (const format of card.native.exports || []) box.append(button(format.label || format.format, async () => { const result = await rpc("nativeExport", { ...nativePin(card), object: card.id, format: format.format }); if (!result.resource || !result.mime) throw new Error(result.reason || "The export has no materialized file."); const anchor = el("a"); anchor.href = mediaURL(result, card); anchor.download = result.filename; anchor.click(); }));
  if (!box.children.length) unavailable(box, "No conventional export is available for this selection in this revision."); by("expanded-content").replaceChildren(box); if (!by("expanded").open) by("expanded").showModal(); } catch (reason) { error(reason); } };
by("revisions").onclick = async () => { by("file-options").hidden = true; try { dispose(true); const history = await rpc("history"), box = el("div"); for (const revision of history.revisions || history) { const id = typeof revision === "string" ? revision : revision.id || revision.revision, row = el("article", null, "revision-entry"); row.append(el("h3", revision.title || id.slice(0, 16))); if (revision.reason) row.append(el("p", revision.reason)); row.append(button("Compare with current revision", async () => row.append(valueView(await rpc("compare", { before: id, after: state.file.revision }))))); box.append(row); }
  by("expanded-role").textContent = "Retained history"; by("expanded-title").textContent = state.file.title; by("expanded-content").replaceChildren(box); if (!by("expanded").open) by("expanded").showModal(); } catch (reason) { error(reason); } };
document.addEventListener("click", event => { if (!event.target.closest("#file-menu,#file-options")) by("file-options").hidden = true; });
load().catch(reason => { if (!reason.message.includes("E_NO_FILE")) error(reason); });
