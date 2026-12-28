/* Capture only actual same-origin read-only timeline requests from the
 * authenticated X web application. Header values and cookies never leave
 * this document. The common agent receives only observed catalogue rows. */
(function(){
  "use strict";
  if(window.top!==window||window.__nexusArtworks)return;
  const nativeFetch=window.fetch.bind(window), pages=new Map(), templates=new Map();
  let active=null,problem="";
  const profile=()=>{
    const a=document.querySelector('a[data-testid="AppTabBar_Profile_Link"]')||
      document.querySelector('nav a[aria-label="Profile"]');
    try{const u=new URL(a?.href||"",location.href);return u.origin===location.origin&&/^\/[A-Za-z0-9_]{1,15}$/.test(u.pathname)?u.pathname.slice(1):"";}catch(_){return ""}
  };
  function descriptor(url,method,headers){
    try{
      const u=new URL(url,location.href);
      const m=u.pathname.match(/^\/i\/api\/graphql\/[^/]+\/(HomeTimeline|HomeLatestTimeline|SearchTimeline)\/?$/);
      if(u.origin!==location.origin||method.toUpperCase()!=="GET"||!m)return null;
      const variables=JSON.parse(u.searchParams.get("variables")||"null");
      if(!variables||variables.cursor!=null&&typeof variables.cursor!=="string")return null;
      if(m[1]==="SearchTimeline"&&!location.pathname.startsWith("/search"))return null;
      if(m[1]!=="SearchTimeline"&&location.pathname!=="/home")return null;
      return {url:u.href,kind:m[1],variables,headers:new Headers(headers),cursor:variables.cursor||"",profile:profile()};
    }catch(_){return null}
  }
  function unpack(raw,out,via,depth=0){
    if(depth>4||!raw)return;
    const tweet=raw.tweet||raw;
    const legacy=tweet.legacy||{};
    const id=String(tweet.rest_id||legacy.id_str||"");
    const author=tweet.core?.user_results?.result;
    const authorId=String(author?.rest_id||legacy.user_id_str||"");
    if(/^[0-9]+$/.test(id)&&/^[0-9]+$/.test(authorId)){
      const media=legacy.extended_entities?.media||legacy.entities?.media||[];
      if(Array.isArray(media)&&media.length){
        const members=media.map((item,index)=>({id:String(item.id_str||item.media_key||index),
          type:item.type||"",url:item.media_url_https||"",expanded:item.expanded_url||"",
          variants:(item.video_info?.variants||[]).map(v=>({url:v.url||"",content_type:v.content_type||"",bitrate:v.bitrate??null}))}));
        out.set(id,{id,author:{id:authorId,screen_name:author?.core?.screen_name||author?.legacy?.screen_name||""},
          text:legacy.full_text||"",media:members,via,quoted:tweet.quoted_status_result?.result?.rest_id||"",created:legacy.created_at||"",
          tags:(legacy.entities?.hashtags||[]).map(x=>x.text||"").filter(Boolean)});
      }
    }
    unpack(tweet.quoted_status_result?.result,out,id||via,depth+1);
    unpack(legacy.retweeted_status_result?.result||tweet.retweeted_status_result?.result,out,id||via,depth+1);
  }
  function decode(desc,body){
    const t=desc.kind==="SearchTimeline"?body?.data?.search_by_raw_query?.search_timeline?.timeline:
      body?.data?.home?.home_timeline_urt;
    const instructions=t?.instructions||t?.timeline?.instructions;
    if(!Array.isArray(instructions))throw Error("Actual X timeline structure unavailable");
    const items=new Map();let bottom=null,terminal=false,observed=false;
    const entry=e=>{
      if(!e)return;const content=e.content||e.item||e;
      if(content.cursorType==="Bottom"){
        if(typeof content.value!=="string")throw Error("Invalid X timeline cursor");
        bottom=content.value;observed=true;return;
      }
      const item=content.itemContent||content.item?.itemContent;
      // Do not discard an actual media attachment merely because the
      // surrounding post promotes something. Preserve source attribution.
      if(item?.tweet_results?.result){unpack(item.tweet_results.result,items,null);observed=true;}
      if(Array.isArray(content.items))content.items.forEach(entry);
    };
    for(const instruction of instructions){
      if(instruction.type==="TimelineTerminateTimeline"&&String(instruction.direction).toLowerCase()==="bottom"){terminal=true;observed=true;}
      if(instruction.type==="TimelineAddEntries"&&Array.isArray(instruction.entries)){observed=true;instruction.entries.forEach(entry)}
      if(instruction.type==="TimelineReplaceEntry"){observed=true;entry(instruction.entry)}
      if(instruction.type==="TimelineAddToModule"&&Array.isArray(instruction.moduleItems)){observed=true;instruction.moduleItems.forEach(entry)}
    }
    if(!observed)throw Error("Unrecognized X timeline instructions");
    // A missing bottom cursor alone is not reliable terminal evidence.
    if(bottom===null&&!terminal)throw Error("X timeline continuation unavailable");
    return {kind:desc.kind,cursor:desc.cursor,query:desc.variables.rawQuery||"",owner:desc.profile||profile(),
      posts:Array.from(items.values()),next:bottom||"",terminal:terminal||bottom===""};
  }
  function received(desc,status,body){
    if(status!==200){problem="X timeline HTTP "+status;return;}
    try{
      const p=decode(desc,body);
      if(desc.cursor==="")templates.set(desc.kind,desc);
      pages.set(desc.kind+":"+desc.cursor,p);problem="";
    }catch(error){problem=String(error.message||error)}
  }
  window.fetch=function(input,options){
    let d=null;
    try{const req=input instanceof Request?input:null;d=descriptor(req?req.url:String(input),options?.method||req?.method||"GET",options?.headers||req?.headers)}catch(_){}
    const promise=nativeFetch(input,options);
    if(d)promise.then(r=>{if(new URL(r.url||d.url).origin===location.origin)r.clone().json().then(j=>received(d,r.status,j)).catch(()=>{})}).catch(()=>{});
    return promise;
  };
  const tracked=new WeakMap(),open=XMLHttpRequest.prototype.open,header=XMLHttpRequest.prototype.setRequestHeader,send=XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open=function(method,url){tracked.set(this,{method,url,headers:new Headers()});return open.apply(this,arguments)};
  XMLHttpRequest.prototype.setRequestHeader=function(k,v){const d=tracked.get(this);if(d)try{d.headers.append(k,v)}catch(_){}return header.apply(this,arguments)};
  XMLHttpRequest.prototype.send=function(){
    const m=tracked.get(this),d=m&&descriptor(m.url,m.method,m.headers);
    if(d)this.addEventListener("loadend",()=>{try{if(new URL(this.responseURL||d.url).origin===location.origin)received(d,this.status,this.responseType==="json"?this.response:JSON.parse(this.responseText))}catch(_){}},{once:true});
    return send.apply(this,arguments);
  };
  async function next(kind,cursor){
    if(active||!cursor)return false;
    const template=templates.get(kind),owner=profile();
    if(!template||!owner||template.profile&&template.profile.toLowerCase()!==owner.toLowerCase())return false;
    const u=new URL(template.url);u.searchParams.set("variables",JSON.stringify({...template.variables,cursor}));
    const d=descriptor(u.href,"GET",template.headers);if(!d)return false;
    const controller=new AbortController();active=controller;problem="";
    try{const r=await nativeFetch(u.href,{method:"GET",headers:template.headers,credentials:"include",mode:"same-origin",redirect:"error",signal:controller.signal});
      received(d,r.status,await r.json());return pages.has(kind+":"+cursor);
    }catch(e){if(!controller.signal.aborted)problem=String(e.message||"X continuation failed");return false}
    finally{active=null}
  }
  function status(kind,cursor){
    const p=pages.get(kind+":"+cursor),owner=profile();
    return JSON.stringify({owner,path:location.pathname,problem,pending:!!active,
      page:p&&owner&&(!p.owner||p.owner.toLowerCase()===owner.toLowerCase())?{...p,owner}:null,
      first:pages.has(kind+":")});
  }
  window.__nexusArtworks={profile,status,next,stop(){active?.abort()}};
})();
