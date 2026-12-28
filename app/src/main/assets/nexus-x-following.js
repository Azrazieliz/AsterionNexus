/* Observe the signed-in site's own Following metadata request. No endpoint
 * identifier, bearer token, credential, account ID or list is fabricated.
 * Headers remain within the same-origin WebView page and are never exported.
 * No document scrolling, DOM cell harvesting or external browser is used. */
(function(){
  "use strict";
  if(window.top!==window || window.__nexusFollowingReader) return;
  const nativeFetch=window.fetch.bind(window);
  const ownProfile=()=>{
    const link=document.querySelector('a[data-testid="AppTabBar_Profile_Link"]')||
      document.querySelector('nav a[aria-label="Profile"]')||
      document.querySelector('a[role="link"][aria-label="Profile"]');
    try{
      const url=new URL(link?.href||"",location.href);
      if(url.origin!==location.origin)return "";
      const path=url.pathname.replace(/\/$/,"");
      return /^\/[A-Za-z0-9_]{1,15}$/.test(path)?path:"";
    }catch(_){return "";}
  };
  const pageOwner=()=>{
    const match=location.pathname.match(/^\/([A-Za-z0-9_]{1,15})\/following\/?$/i);
    const profile=ownProfile();
    return match&&profile.slice(1).toLowerCase()===match[1].toLowerCase()?match[1]:"";
  };
  const describe=(url,method,headers,body)=>{
    try{
      const target=new URL(url,location.href);
      method=method.toUpperCase();
      if(target.origin!==location.origin||!["GET","POST"].includes(method)||
         !/^\/i\/api\/graphql\/[^/]+\/Following\/?$/.test(target.pathname))return null;
      let envelope=null,variables=null;
      if(method==="GET")variables=JSON.parse(target.searchParams.get("variables")||"null");
      else{
        if(typeof body!=="string")return null;
        envelope=JSON.parse(body);
        if(!envelope||Array.isArray(envelope)||Object.prototype.hasOwnProperty.call(envelope,"query")||
           (envelope.operationName!=null&&envelope.operationName!=="Following"))return null;
        variables=envelope.variables;
      }
      if(!variables||!/^[0-9]+$/.test(String(variables.userId||"")))return null;
      if(variables.cursor!=null&&typeof variables.cursor!=="string")return null;
      // Record the actual document route at request initiation. A result
      // requested on another person's Following route may not be reused
      // after navigating back to the signed-in owner's list.
      const path=location.pathname.replace(/\/$/,"").toLowerCase();
      if(!/^\/[a-z0-9_]{1,15}\/following$/.test(path))return null;
      return {url:target.href,method,envelope,variables,headers:new Headers(headers),cursor:variables.cursor||"",path};
    }catch(_){return null;}
  };
  let template=null, problem="", active=null, requested=null,statusCode=0,failedCursor="";
  const pages=new Map();
  function decode(desc,body){
    const raw=body?.data?.user?.result,target=raw?.user||raw;
    if(!target)throw Error("Following response has no account timeline");
    const id=String(desc.variables.userId);
    if(String(target.rest_id||"")!==id||!/[1-9]/.test(id))
      throw Error("Following response account identity missing or mismatched");
    const name=target.core?.screen_name||target.legacy?.screen_name||"";
    if(!/^[A-Za-z0-9_]{1,15}$/.test(name)||
       desc.path!==("/"+name+"/following").toLowerCase())
      throw Error("Following response profile identity missing or mismatched");
    const instructions=target.timeline?.timeline?.instructions||
      target.timeline_v2?.timeline?.instructions;
    if(!Array.isArray(instructions))
      throw Error("Following response structure changed");
    const users=new Map();
    let bottom=null,terminated=false,recognized=false;
    for(const instruction of instructions){
      if(instruction.type==="TimelineTerminateTimeline"&&
          String(instruction.direction).toLowerCase()==="bottom"){
        terminated=true;recognized=true;
      }
      const entries=instruction.type==="TimelineAddEntries"?instruction.entries:
        instruction.type==="TimelineReplaceEntry"?[instruction.entry]:[];
      if(!Array.isArray(entries))continue;
      if(entries.length||instruction.type==="TimelineAddEntries")recognized=true;
      for(const entry of entries){
        if(!entry)continue;
        const content=entry.content;
        if(!content)continue;
        if(content.cursorType==="Bottom"){
          if(typeof content.value==="string")bottom=content.value;
          continue;
        }
        // Only actual top-level user entries from this Following query.
        // Never traverse recommendation modules, promoted cells or search.
        if(!String(entry.entryId||"").startsWith("user-"))continue;
        const item=content.itemContent;
        if(!item||item.promotedMetadata)continue;
        const raw=item.user_results?.result;
        const user=raw?.user||raw;
        const handle=user?.core?.screen_name||user?.legacy?.screen_name||"";
        const userId=String(user?.rest_id||"");
        if(!/^[A-Za-z0-9_]{1,15}$/.test(handle)||!/^[0-9]+$/.test(userId))
          throw Error("A followed account could not be resolved");
        // When the response explicitly says the account is not followed,
        // do not treat it as a valid subscription.
        if(user?.legacy?.following===false||user?.relationship_perspectives?.following===false)
          continue;
        if(users.has(userId)&&users.get(userId).toLowerCase()!==handle.toLowerCase())throw Error("Conflicting followed account identity");
        users.set(userId,handle);
      }
    }
    if(bottom===null&&!terminated)throw Error("Following continuation unavailable");
    if(!recognized)throw Error("Following page did not contain timeline instructions");
    const rawCount=target.legacy?.friends_count;
    const count=rawCount==null?NaN:Number(rawCount);
    return {account:id,owner:name,cursor:desc.cursor,path:desc.path,
      users:Array.from(users.entries(),([id,handle])=>({id,handle})),next:bottom||"",
      terminal:terminated||bottom===null||bottom==="",
      total:Number.isInteger(count)&&count>=0?count:null};
  }
  function received(desc,status,body){
    if(!desc||desc.path!==location.pathname.replace(/\/$/,"").toLowerCase())return;
    if(status!==200){problem="Following request returned HTTP "+status;statusCode=status;failedCursor=desc.cursor;return;}
    try{
      const packet=decode(desc,body);
      // Bind the retained request to the actual initial page. Continuation
      // uses that exact query and its server-issued cursor only.
      if(desc.cursor==="")template=desc;
      if(template&&String(template.variables.userId)!==packet.account)return;
      if(desc.cursor===""||requested===desc.cursor){
        pages.set(desc.cursor,packet);
        problem="";statusCode=0;failedCursor="";
      }
    }catch(error){problem=String(error.message||"Following response unavailable");}
  }
  window.fetch=function(input,options){
    let desc=Promise.resolve(null);
    try{
      const request=input instanceof Request?input:null,url=request?request.url:String(input),
        method=options?.method||request?.method||"GET",headers=options?.headers||request?.headers;
      if(String(method).toUpperCase()==="POST"&&request&&options?.body==null)
        desc=request.clone().text().then(body=>describe(url,method,headers,body)).catch(()=>null);
      else desc=Promise.resolve(describe(url,method,headers,options?.body));
    }catch(_){}
    const promise=nativeFetch(input,options);
    promise.then(response=>{
      const clone=response.clone();
      desc.then(d=>{
        if(!d||new URL(response.url||d.url).origin!==location.origin)return;
        if(!response.ok){received(d,response.status,null);return;}
        clone.json().then(body=>received(d,response.status,body)).catch(()=>{problem="Following response could not be read";});
      }).catch(()=>{});
    }).catch(()=>{});
    return promise;
  };
  const metadata=new WeakMap();
  const originalOpen=XMLHttpRequest.prototype.open;
  const originalHeader=XMLHttpRequest.prototype.setRequestHeader;
  const originalSend=XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open=function(method,url){
    metadata.set(this,{method,url,headers:new Headers()});
    return originalOpen.apply(this,arguments);
  };
  XMLHttpRequest.prototype.setRequestHeader=function(name,value){
    const meta=metadata.get(this);
    if(meta)try{meta.headers.append(name,value);}catch(_){}
    return originalHeader.apply(this,arguments);
  };
  XMLHttpRequest.prototype.send=function(body){
    const meta=metadata.get(this);
    const desc=meta&&describe(meta.url,meta.method,meta.headers,body);
    if(desc)this.addEventListener("loadend",()=>{
      try{
        if(new URL(this.responseURL||desc.url,location.href).origin!==location.origin)return;
        const body=this.status===200?(this.responseType==="json"?this.response:JSON.parse(this.responseText)):null;
        received(desc,this.status,body);
      }catch(_){problem="Following response could not be read";}
    },{once:true});
    return originalSend.apply(this,arguments);
  };
  function status(cursor){
    const profile=ownProfile(), owner=pageOwner();
    const result={profile,path:location.pathname,owner,problem,statusCode,failedCursor,pending:!!active};
    if(owner&&pages.has(cursor)){
      const packet=pages.get(cursor);
      if(packet.path===("/"+owner+"/following").toLowerCase()&&
         packet.owner.toLowerCase()===owner.toLowerCase())result.page=packet;
      else result.problem="Authenticated profile and Following response differ";
    }
    return JSON.stringify(result);
  }
  async function next(cursor){
    const owner=pageOwner();
    if(!owner||!template||template.path!==("/"+owner+"/following").toLowerCase()||
        typeof cursor!=="string"||!cursor){
      problem="The verified Following request is no longer available";return false;
    }
    if(active)return false;
    requested=cursor;problem="";statusCode=0;failedCursor="";
    if(pages.has(cursor))return true;
    const target=new URL(template.url);
    const variables=Object.assign({},template.variables,{cursor});
    let body;
    if(template.method==="GET")target.searchParams.set("variables",JSON.stringify(variables));
    else body=JSON.stringify({...template.envelope,variables});
    const desc=describe(target.href,template.method,template.headers,body);
    if(!desc){problem="Following continuation request changed";return false;}
    const controller=new AbortController();
    active=controller;
    try{
      const init={method:template.method,headers:template.headers,
        credentials:"include",mode:"same-origin",redirect:"error",signal:controller.signal};
      if(body!=null)init.body=body;
      const response=await nativeFetch(target.href,init);
      if(!response.ok){received(desc,response.status,null);return false;}
      received(desc,response.status,await response.json());
      if(!pages.has(cursor))problem=problem||"The continuation returned no verified page";
      return pages.has(cursor);
    }catch(error){
      if(!controller.signal.aborted)problem="Following continuation failed";
      return false;
    }finally{if(active===controller)active=null;}
  }
  function acknowledge(cursor){pages.delete(cursor);}
  function stop(){if(active){active.abort();active=null;}}
  window.__nexusFollowingReader={status,next,acknowledge,stop};
})();