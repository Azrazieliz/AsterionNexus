package com.azrael.pixivdumpsync

/** Metadata retained by the existing compact, read-only browser projection.
 * The ordinary player/reader projection is unchanged. No DOM actions, raw
 * scripts, form values or inferred pagination URL are introduced here. */
internal object RenderedCatalogueEvidence {
    const val TOO_LARGE="ASTERION_EXACT_DOM_EXCEEDS_BUDGET"
    const val UNREADABLE="ASTERION_EXACT_DOM_INVALID_METADATA"
    fun projection(maximumCharacters:Long?=null,writtenChapter:Boolean=false):String="""
        (function(){
            // Legacy browser callers retain their existing envelope. The
            // ordinary V11 catalogue supplies an actual resource grant.
            const scaled=${maximumCharacters!=null};
            const maximum=${maximumCharacters?:512L*1024L};
            const names=['aria-label','aria-current','aria-disabled','download','data-filename',
                'data-next-page','data-next-url','data-has-more','data-next-cursor',
                'data-load-more','data-infinite-scroll','data-next','data-file-url','data-download-url'];
            const navigation='.pagination,.pager,.wp-pagenavi,.page-links,.pagination-links,'+
                '.wp-block-query-pagination,nav[aria-label*="pagination" i],[data-pagination]';
            const rejected='[hidden],aside,.related,.recommended,.recommendations,.ads,.advertisement,'+
                '[data-ad],.carousel,.slider';
            function fields(el){
                const extra=names.filter(k=>el.hasAttribute(k)).map(k=>{
                    const value=el.getAttribute(k)||'';
                    // This is a more-results marker, not a transport input.
                    const visible=k==='data-next-cursor'?(value.trim()?'present':''):
                        ['data-infinite-scroll','data-next','data-load-more'].includes(k)?
                        (['false','0'].includes(value.toLowerCase())?'false':'present'):value;
                    return ' '+k+'="'+esc(visible)+'"';
                }).join('');
                return extra+(el.hasAttribute('disabled') ||
                    el.closest('.disabled,[aria-disabled=true],[hidden]')?' disabled':'');
            }
            function scope(el,markup){
                if(el.closest(rejected))return '<aside>'+markup+'</aside>';
                const pager=el.closest(navigation);
                if(el.matches('a,button,[role=button]') &&
                   (el.closest('.pagination-next,.wp-pag__next,.wp-block-query-pagination-next') ||
                    el.matches('.wp-pagenavi .nextpostslink') ||
                    (pager && el.parentElement && el.parentElement.matches('.next'))))
                    markup='<div class="pagination-next">'+markup+'</div>';
                if(pager)return '<nav class="pagination">'+markup+'</nav>';
                if(el.closest('nav,header,footer,.preview,.trailer,.teaser'))return '<nav>'+markup+'</nav>';
                if(el.matches('[download],[data-filename]')&&el.closest('article,.post,.entry,.attachments,.download'))
                    return '<article>'+markup+'</article>';
                if(el.closest('main'))return '<main>'+markup+'</main>';
                return markup;
            }
            const controls=document.querySelectorAll('link[rel~=next i],button,'+
                '[data-file-url][data-filename],[data-download-url][data-filename],'+
                'a:not([href]),[role=button],[data-next],[data-next-url],'+
                '[data-next-page],[data-has-more],[data-next-cursor],[data-load-more],'+
                '[data-infinite-scroll],.load-more,.load-more-pages,.load-more-chapters,'+
                ':is('+navigation+') :is([aria-current=page],.active,.current)');
            if(!scaled&&controls.length>2500)return null;
            let extra='';
            for(const el of controls){
                if(el.matches('a[href],option[value]'))continue;
                const tag=el.tagName==='LINK'?'link':el.tagName==='A'?'a':
                    el.matches('button,[role=button]')?'button':'span';
                const attrs=['href','rel','class','title'].filter(k=>el.hasAttribute(k))
                    .map(k=>' '+k+'="'+esc(el.getAttribute(k))+'"').join('')+fields(el);
                const label=tag==='button'||tag==='a'||el.closest(navigation)?
                    esc((el.innerText||el.textContent||'').trim().slice(0,80)):'';
                extra+=scope(el,'<'+tag+attrs+'>'+(tag==='link'?'':label+'</'+tag+'>'));
                if(extra.length>maximum)return null;
            }
            // The ordinary reader projection emits links and images in two
            // separate groups. Preserve the order of explicitly published
            // members without introducing duplicate clickable links or
            // exporting nearby text, form values, or arbitrary attributes.
            const pictureKeys=['data-full-src','data-full','data-highres','data-original','data-orig-file','data-zoom-image'];
            const pictureSelector=pictureKeys.map(k=>'img['+k+']').join(',');
            const originalSelector='a[download],a[rel~=original i]';
            const excluded=rejected+',nav,header,footer,.preview,.trailer,.teaser';
            // Preserve article boundaries even for a single markup family.
            // The compact stream otherwise flattens adjacent posts into one.
            if(document.querySelector(pictureSelector)||document.querySelector(originalSelector)){
                const claims=document.querySelectorAll(pictureSelector+','+originalSelector);
                if(!scaled&&claims.length>12500)return null;
                const attributes=(el,keys)=>keys.filter(k=>el.hasAttribute(k)).map(
                    k=>' '+k+'="'+esc(el.getAttribute(k)||'')+'"').join('');
                const picture=el=>'<img'+attributes(el,pictureKeys)+'>';
                let grouped='',last=null;
                for(const el of claims){
                    const owner=el.closest('article,main');
                    if(!owner||el.closest(excluded))continue;
                    const link=el.matches('a');
                    if(!link&&el.closest(originalSelector))continue;
                    if(last!==owner){
                        grouped+=(last?'</article>':'')+'<article>';
                        last=owner;
                    }
                    if(link){
                        grouped+='<a'+attributes(el,['download','rel','type','href'])+'>';
                        for(const child of el.querySelectorAll(pictureSelector)){
                            if(child.closest(excluded))continue;
                            if(child.closest('article,main')!==owner)return {invalid:true};
                            grouped+=picture(child);
                            if(grouped.length>maximum)return null;
                        }
                        grouped+='</a>';
                    }else grouped+=picture(el);
                    if(grouped.length>maximum)return null;
                }
                if(last)extra+='<nexus-picture-order data-members="'+esc(grouped+'</article>')+
                    '"></nexus-picture-order>';
                if(extra.length>maximum)return null;
            }
            // Keep just the inert fields used by the on-phone JSON-LD
            // reader. No script execution, network expansion or form
            // fields. Never project an original list by clipping its tail.
            const written=$writtenChapter;
            const keys=['@id','@type','@graph','@list','url','mainEntity',
                'mainEntityOfPage','image','associatedMedia','contentUrl',
                'name','width','height','numberOfItems','itemListElement','item','identifier','version',
                'hasPart','isPartOf','encoding','track','encodingFormat','contentSize','sha256','additionalType','inLanguage',
                'duration','thumbnailUrl','creator','author','byArtist','keywords','genre','position',
                'volumeNumber','bookEdition','workTranslation','translationOfWork','bookFormat','gamePlatform','photoCount','videoCount','path','nextPage','resourceIdentity','requiredRelativePath','recordingId','releaseId','role','roleName','artistId','credits','performer','artist'];
            if(written){
                keys.push('articleBody','headline','chapterNumber');
                // Canonical chapter-root evidence is inert and exact. It is
                // needed to bind an independently observed reader page to
                // its original title-roster chapter.
                for(const canonical of document.querySelectorAll('head link[rel~=canonical i][href]')){
                    extra+='<link rel="canonical" href="'+esc(canonical.getAttribute('href')||'')+'">';
                    if(extra.length>maximum)return null;
                }
            }
            // Only the exact selected typed Chapter can contribute its
            // publisher-supplied prose witness. Other metadata entities
            // retain the normal compact whitelist.
            function exactWrittenBodies(parsed){
                const pending=[parsed];
                const current=new URL(document.location.href);
                while(pending.length){
                    const row=pending.pop();
                    if(!row||typeof row!=='object')continue;
                    if(!Array.isArray(row)&&Object.prototype.hasOwnProperty.call(row,'articleBody')){
                        const type=Array.isArray(row['@type'])?row['@type']:[row['@type']];
                        const chapter=type.some(t=>typeof t==='string'&&t.split('/').pop().split('#').pop()==='Chapter');
                        let exact=false;
                        try{
                            const address=row.url||row['@id'];
                            if(typeof address==='string'&&address.trim()){
                                const target=new URL(address,current.href);
                                const path=u=>u.pathname.endsWith('/')?u.pathname.slice(0,-1):u.pathname;
                                exact=target.origin===current.origin&&path(target)===path(current)&&
                                    target.search===current.search&&target.hash===current.hash;
                            }
                        }catch(_){}
                        if(!chapter||!exact||typeof row.articleBody!=='string')delete row.articleBody;
                    }
                    for(const value of Object.values(row))if(value&&typeof value==='object')pending.push(value);
                }
                return parsed;
            }
            // JSON.parse keeps just the last occurrence of a repeated
            // key. Inspect names before the projection can lose that
            // conflict. Values never leave the normal field whitelist.
            function uniqueFields(raw){
                const stack=[];
                let i=0;
                while(i<raw.length){
                    const ch=raw[i++];
                    if(ch==='{'||ch==='['){
                        if(stack.length>=48)return false;
                        stack.push(ch==='{'?new Set():null);
                    }else if(ch==='}'||ch===']'){
                        if(!stack.length||(stack.pop()===null)!==(ch===']'))return false;
                    }else if(ch==='"'){
                        const start=i-1;
                        while(i<raw.length&&raw[i]!=='"'){
                            if(raw[i]==='\\')i++;
                            i++;
                        }
                        if(i>=raw.length)return false;
                        const end=++i;
                        while(i<raw.length&&/\s/.test(raw[i]))i++;
                        if(raw[i]!==':')continue;
                        const seen=stack[stack.length-1];
                        const key=JSON.parse(raw.slice(start,end));
                        if(!seen||seen.has(key))return false;
                        if((key==='@list'&&seen.size>(seen.has('@index')?1:0))||
                           (seen.has('@list')&&key!=='@index'))return false;
                        seen.add(key);
                    }
                }
                return stack.length===0;
            }
            let allowance=scaled?maximum:12*200000;
            for(const el of document.querySelectorAll('script[type="application/ld+json" i]:not([src])')){
                if(el.closest(rejected+',nav,header,footer,.preview,.trailer,.teaser'))continue;
                const raw=el.textContent||'';
                if(!raw.trim())continue;
                allowance-=raw.length;
                if(allowance<0||!scaled&&raw.length>200000)return null;
                try{
                    if(!uniqueFields(raw))return {invalid:true};
                    const parsed=JSON.parse(raw);
                    const data=JSON.stringify(written?exactWrittenBodies(parsed):parsed,keys).replace(/</g,'\\u003c');
                    extra+='<script type="application/ld+json">'+data+'</script>';
                }catch(_){return {invalid:true};}
                if(extra.length>maximum)return null;
            }
            return {fields,scope,extra,excluded};
        })()
    """.trimIndent()
}
