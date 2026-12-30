/* Capture only actual same-origin read-only timeline requests from the
 * authenticated X web application. Header values and cookies never leave
 * this document. The common agent receives observed identities and media. */
(function(){
  "use strict";
  if(window.top!==window||window.__nexusArtworks)return;
  const nativeFetch=window.fetch.bind(window),pages=new Map(),templates=new Map(),problems=new Map();
  let active=null;
  const names=new Set(["HomeTimeline","HomeLatestTimeline","SearchTimeline","UserTweets","UserTweetsAndReplies","UserMedia","TweetDetail"]);
  const profile=()=>{
    const a=document.querySelector('a[data-testid="AppTabBar_Profile_Link"]')||
      document.querySelector('nav a[aria-label="Profile"]')||
      document.querySelector('a[role="link"][aria-label="Profile"]');
    try{const u=new URL(a?.href||"",location.href);return u.origin===location.origin&&/^\/[A-Za-z0-9_]{1,15}$/.test(u.pathname)?u.pathname.slice(1):"";}catch(_){return ""}
  };
  const decimal=value=>/^[1-9][0-9]*$/.test(String(value||""));
  function selection(kind,variables){
    const path=location.pathname.replace(/\/$/,"");
    if(kind==="HomeTimeline"||kind==="HomeLatestTimeline")return path==="/home"?path:"";
    if(kind==="SearchTimeline"){
      const query=new URL(location.href).searchParams.get("q");
      return path==="/search"&&typeof variables.rawQuery==="string"&&query===variables.rawQuery?"/search?"+query:"";
    }
    if(kind==="TweetDetail"){
      const id=String(variables.focalTweetId||variables.tweetId||"");
      return decimal(id)&&new RegExp("^/(?:[A-Za-z0-9_]{1,15}|i/web)/status/"+id+"$").test(path)?"/status/"+id:"";
    }
    const match=path.match(/^\/([A-Za-z0-9_]{1,15})(?:\/(media|with_replies))?$/i);
    const suffix=kind==="UserMedia"?"media":kind==="UserTweetsAndReplies"?"with_replies":"";
    if(!match||(match[2]||"").toLowerCase()!==suffix||!decimal(variables.userId))return "";
    return "/"+match[1].toLowerCase()+"/"+suffix+"#"+String(variables.userId);
  }
  function descriptor(url,method,headers,body){
    try{
      const u=new URL(url,location.href),m=u.pathname.match(/^\/i\/api\/graphql\/[^/]+\/([^/]+)\/?$/);
      method=String(method).toUpperCase();
      if(u.origin!==location.origin||!m||!names.has(m[1])||!["GET","POST"].includes(method))return null;
      let envelope=null,variables=null;
      if(method==="GET")variables=JSON.parse(u.searchParams.get("variables")||"null");
      else{
        // Persisted, exact observed read-query envelope only. Do not accept
        // arbitrary GraphQL query text, multiple operations or mutation bodies.
        if(typeof body!=="string")return null;
        envelope=JSON.parse(body);
        if(!envelope||Array.isArray(envelope)||typeof envelope!=="object"||
           Object.prototype.hasOwnProperty.call(envelope,"query")||
           (envelope.operationName!=null&&envelope.operationName!==m[1]))return null;
        variables=envelope.variables;
      }
      if(!variables||Array.isArray(variables)||typeof variables!=="object"||
          variables.cursor!=null&&typeof variables.cursor!=="string")return null;
      const selected=selection(m[1],variables);
      if(!selected)return null;
      return {url:u.href,kind:m[1],method,variables,envelope,headers:new Headers(headers),
        cursor:variables.cursor||"",profile:profile(),selection:selected};
    }catch(_){return null}
  }
  const key=(kind,cursor)=>kind+":"+cursor;
  function normalizeMedia(legacy){
    const values=new Map();
    const media=[...(Array.isArray(legacy.extended_entities?.media)?legacy.extended_entities.media:[]),
      ...(Array.isArray(legacy.entities?.media)?legacy.entities.media:[])];
    for(const item of media){
      if(!item||typeof item!=="object"){values.set("unresolved:"+values.size,{id:"",type:"",url:"",variants:[],conflicted:true});continue;}
      const id=String(item.id_str||item.media_key||item.media_url_https||"");
      if(!id){values.set("unresolved:"+values.size,{id:"",type:"",url:"",variants:[],conflicted:true});continue;}
      const old=values.get(id);
      const variants=new Map();
      for(const row of [...(old?.variants||[]),...(Array.isArray(item.video_info?.variants)?item.video_info.variants:[])])
        if(row?.url)variants.set(row.url,{url:row.url,content_type:row.content_type||"",bitrate:row.bitrate??null});
      const type=item.type||old?.type||"",url=item.media_url_https||old?.url||"";
      const conflict=Boolean(old?.conflicted||old?.type&&type&&old.type!==type||old?.url&&url&&old.url!==url);
      const size=item.original_info||{};
      values.set(id,{id,type,url,expanded:item.expanded_url||old?.expanded||"",variants:Array.from(variants.values()),
        durationMs:item.video_info?.duration_millis??old?.durationMs??null,width:size.width??old?.width??null,height:size.height??old?.height??null,conflicted:conflict});
    }
    return Array.from(values.values());
  }
  function unwrap(raw){return raw?.tweet||raw}
  function tweetId(raw){const t=unwrap(raw);return String(t?.rest_id||t?.legacy?.id_str||"")}
  function unpack(raw,out,allIds,replyIds,promoted){
    const stack=[{raw,via:null,role:"entry",promoted:Boolean(promoted)}],visited=new WeakSet();
    while(stack.length){
      const node=stack.pop(),tweet=unwrap(node.raw);
      if(!tweet||typeof tweet!=="object"||visited.has(tweet))continue;
      visited.add(tweet);
      const legacy=tweet.legacy||{};
      const id=tweetId(tweet);
      const authorRaw=tweet.core?.user_results?.result;
      const author=authorRaw?.user||authorRaw;
      const authorId=String(author?.rest_id||legacy.user_id_str||"");
      const quoted=tweet.quoted_status_result?.result||legacy.quoted_status_result?.result;
      const retweeted=legacy.retweeted_status_result?.result||tweet.retweeted_status_result?.result;
      if(quoted)stack.push({raw:quoted,via:decimal(id)?id:node.via,role:"quote",promoted:node.promoted});
      if(retweeted)stack.push({raw:retweeted,via:decimal(id)?id:node.via,role:"repost",promoted:node.promoted});
      if(!decimal(id)||!decimal(authorId))continue;
      allIds.add(id);
      // A reply may be text-only. Preserve its referenced parent as
      // internal discovery evidence, not as a Library object.
      const reply=String(legacy.in_reply_to_status_id_str||"");
      if(decimal(reply)&&reply!==id)replyIds.add(reply);
      let members=normalizeMedia(legacy);
      // A repeated wrapper media identity from the observed retweet source
      // is attribution to that original. Keep any genuine additional
      // wrapper attachment without inventing a second copy of the original.
      if(retweeted&&decimal(tweetId(retweeted))){
        const keys=new Set(normalizeMedia(unwrap(retweeted)?.legacy||{}).map(x=>x.id+"\n"+x.url));
        members=members.filter(x=>!keys.has(x.id+"\n"+x.url));
      }
      if(!members.length)continue;
      const old=out.get(id);
      const references=new Map((old?.references||[]).map(r=>[r.postId+":"+r.role,r]));
      if(node.via)references.set(node.via+":"+node.role,{postId:node.via,role:node.role});
      if(old){
        if(old.author.id!==authorId)throw Error("Conflicting X post author identity");
        const byId=new Map(old.media.map(x=>[x.id,x]));
        for(const member of members){
          const prior=byId.get(member.id);
          if(!prior)byId.set(member.id,member);
          else{
            const variants=new Map([...prior.variants,...member.variants].map(v=>[v.url,v]));
            byId.set(member.id,{...prior,variants:Array.from(variants.values()),
              conflicted:prior.conflicted||member.conflicted||prior.type!==member.type||prior.url!==member.url});
          }
        }
        members=Array.from(byId.values());
      }
      out.set(id,{id,author:{id:authorId,screen_name:author?.core?.screen_name||author?.legacy?.screen_name||""},
        text:legacy.full_text||old?.text||"",media:members,references:Array.from(references.values()),
        via:node.via||old?.via||null,quoted:tweetId(quoted),reposted:tweetId(retweeted),created:legacy.created_at||"",
        replyTo:legacy.in_reply_to_status_id_str||"",promoted:Boolean(node.promoted||old?.promoted),
        tags:(legacy.entities?.hashtags||[]).map(x=>x.text||"").filter(Boolean)});
    }
  }
  function decode(desc,body){
    let t,subject=null;
    if(desc.kind==="SearchTimeline")t=body?.data?.search_by_raw_query?.search_timeline?.timeline;
    else if(desc.kind==="HomeTimeline"||desc.kind==="HomeLatestTimeline"){
      t=body?.data?.home?.home_timeline_urt||body?.data?.home?.home_timeline;
    }else if(desc.kind==="TweetDetail"){
      t=body?.data?.threaded_conversation_with_injections_v2||body?.data?.threaded_conversation_with_injections;
      subject=String(desc.variables.focalTweetId||desc.variables.tweetId);
    }else{
      const raw=body?.data?.user?.result,user=raw?.user||raw;
      subject=String(user?.rest_id||"");
      if(subject!==String(desc.variables.userId)||!decimal(subject))throw Error("X artist timeline identity differs");
      const handle=user?.core?.screen_name||user?.legacy?.screen_name||"";
      if(!handle||!desc.selection.startsWith("/"+handle.toLowerCase()+"/"))throw Error("X artist timeline handle changed");
      t=user.timeline_v2?.timeline||user.timeline?.timeline||user.timeline_v2||user.timeline;
    }
    const instructions=t?.instructions||t?.timeline?.instructions;
    if(!Array.isArray(instructions))throw Error("Actual X timeline structure unavailable");
    const items=new Map(),allIds=new Set(),replyIds=new Set();
    let bottom=null,terminal=false,observed=false;
    const entry=(e,top)=>{
      if(!e)return;const content=e.content||e.item||e;
      if(content.cursorType==="Bottom"){
        if(top){
          if(typeof content.value!=="string")throw Error("Invalid X timeline cursor");
          if(bottom!==null&&bottom!==content.value)throw Error("Conflicting X bottom cursors");
          bottom=content.value;observed=true;
        }
        return;
      }
      const item=content.itemContent||content.item?.itemContent;
      if(item?.tweet_results?.result){unpack(item.tweet_results.result,items,allIds,replyIds,item.promotedMetadata!=null);observed=true;}
      if(Array.isArray(content.items))content.items.forEach(x=>entry(x,false));
    };
    for(const instruction of instructions){
      if(instruction.type==="TimelineTerminateTimeline"&&String(instruction.direction).toLowerCase()==="bottom"){terminal=true;observed=true;}
      if(instruction.type==="TimelineAddEntries"&&Array.isArray(instruction.entries)){observed=true;instruction.entries.forEach(e=>entry(e,true))}
      if(instruction.type==="TimelineReplaceEntry"){observed=true;entry(instruction.entry,true)}
      if(instruction.type==="TimelineAddToModule"&&Array.isArray(instruction.moduleItems)){observed=true;instruction.moduleItems.forEach(e=>entry(e,false))}
      if(instruction.type==="TimelinePinEntry"){observed=true;entry(instruction.entry,false)}
    }
    if(!observed)throw Error("Unrecognized X timeline instructions");
    // A selected post is complete only if the actual focal entry was seen.
    // Its surrounding conversation can contain additional attributed media,
    // but unrelated replies do not become selected originals automatically.
    if(desc.kind==="TweetDetail"){
      if(!allIds.has(subject))throw Error("Selected X post is not available in the authenticated response");
      terminal=true;bottom="";
    }
    if(bottom===null&&!terminal)throw Error("X timeline continuation unavailable");
    return {kind:desc.kind,cursor:desc.cursor,query:desc.variables.rawQuery||"",subject:subject||"",
      owner:desc.profile||profile(),selection:desc.selection,posts:Array.from(items.values()),
      postIds:Array.from(allIds),relatedPostIds:Array.from(replyIds).filter(id=>!allIds.has(id)),next:bottom||"",terminal:terminal||bottom===""};
  }
  function received(desc,status,body){
    if(selection(desc.kind,desc.variables)!==desc.selection)return;
    const account=profile();
    if(desc.profile&&account&&desc.profile.toLowerCase()!==account.toLowerCase())return;
    if(status!==200){problems.set(desc.kind,{message:"X "+desc.kind+" HTTP "+status,status,cursor:desc.cursor});return;}
    try{
      const p=decode(desc,body);
      if(desc.cursor==="")templates.set(desc.kind,desc);
      pages.set(key(desc.kind,desc.cursor),p);problems.delete(desc.kind);
    }catch(error){problems.set(desc.kind,{message:String(error.message||error),status:0,cursor:desc.cursor})}
  }
  window.fetch=function(input,options){
    let descriptorPromise=Promise.resolve(null);
    try{
      const req=input instanceof Request?input:null,url=req?req.url:String(input),
        method=options?.method||req?.method||"GET",headers=options?.headers||req?.headers;
      if(String(method).toUpperCase()==="POST"&&req&&options?.body==null)
        descriptorPromise=req.clone().text().then(body=>descriptor(url,method,headers,body)).catch(()=>null);
      else descriptorPromise=Promise.resolve(descriptor(url,method,headers,options?.body));
    }catch(_){}
    const promise=nativeFetch(input,options);
    promise.then(r=>{
      const response=r.clone();
      descriptorPromise.then(d=>{
        if(!d||new URL(r.url||d.url).origin!==location.origin)return;
        if(!r.ok){received(d,r.status,null);return;}
        response.json().then(j=>received(d,r.status,j)).catch(()=>{});
      }).catch(()=>{});
    }).catch(()=>{});
    return promise;
  };
  const tracked=new WeakMap(),open=XMLHttpRequest.prototype.open,header=XMLHttpRequest.prototype.setRequestHeader,send=XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open=function(method,url){tracked.set(this,{method,url,headers:new Headers()});return open.apply(this,arguments)};
  XMLHttpRequest.prototype.setRequestHeader=function(k,v){const d=tracked.get(this);if(d)try{d.headers.append(k,v)}catch(_){}return header.apply(this,arguments)};
  XMLHttpRequest.prototype.send=function(body){
    const m=tracked.get(this),d=m&&descriptor(m.url,m.method,m.headers,body);
    if(d)this.addEventListener("loadend",()=>{try{if(new URL(this.responseURL||d.url).origin===location.origin)received(d,this.status,this.responseType==="json"?this.response:JSON.parse(this.responseText))}catch(_){}},{once:true});
    return send.apply(this,arguments);
  };
  async function next(kind,cursor){
    if(active||!cursor)return false;
    const template=templates.get(kind),owner=profile();
    if(!template||!owner||template.profile&&template.profile.toLowerCase()!==owner.toLowerCase()||
        selection(kind,template.variables)!==template.selection)return false;
    const vars={...template.variables,cursor},u=new URL(template.url);
    let body;
    if(template.method==="GET")u.searchParams.set("variables",JSON.stringify(vars));
    else body=JSON.stringify({...template.envelope,variables:vars});
    const d=descriptor(u.href,template.method,template.headers,body);if(!d)return false;
    const controller=new AbortController();active={controller,kind};problems.delete(kind);
    try{
      const init={method:template.method,headers:template.headers,credentials:"include",mode:"same-origin",redirect:"error",signal:controller.signal};
      if(body!=null)init.body=body;
      const r=await nativeFetch(u.href,init);
      if(!r.ok){problems.set(kind,{message:"X "+kind+" HTTP "+r.status,status:r.status,cursor});return false}
      received(d,r.status,await r.json());return pages.has(key(kind,cursor));
    }catch(e){if(!controller.signal.aborted)problems.set(kind,{message:String(e.message||"X continuation failed"),status:0,cursor});return false}
    finally{active=null}
  }
  function status(kind,cursor){
    const p=pages.get(key(kind,cursor)),owner=profile(),first=templates.get(kind),problem=problems.get(kind);
    const valid=first&&selection(kind,first.variables)===first.selection;
    const error=problem&&problem.cursor===cursor?problem:null;
    return JSON.stringify({owner,path:location.pathname,problem:error?.message||"",statusCode:error?.status||0,
      failedCursor:error?.cursor||"",pending:active?.kind===kind,
      page:valid&&p&&p.selection===first.selection&&owner&&(!p.owner||p.owner.toLowerCase()===owner.toLowerCase())?{...p,owner}:null,
      first:Boolean(valid&&pages.has(key(kind,"")))});
  }
  window.__nexusArtworks={profile,status,next,stop(){active?.controller.abort()}};
})();
