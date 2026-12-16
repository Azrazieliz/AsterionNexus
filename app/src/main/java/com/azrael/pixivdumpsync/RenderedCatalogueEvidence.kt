package com.azrael.pixivdumpsync

/** Metadata retained by the existing compact, read-only browser projection.
 * The ordinary player/reader projection is unchanged. No DOM actions, raw
 * scripts, form values or inferred pagination URL are introduced here. */
internal object RenderedCatalogueEvidence {
    const val TOO_LARGE="ASTERION_EXACT_DOM_EXCEEDS_BUDGET"
    fun projection():String="""
        (function(){
            const names=['aria-label','aria-current','aria-disabled','download','data-filename',
                'data-next-page','data-next-url','data-has-more','data-next-cursor',
                'data-load-more','data-infinite-scroll','data-next','data-file-url','data-download-url'];
            const navigation='.pagination,.pager,.wp-pagenavi,.page-links,.pagination-links,'+
                '.wp-block-query-pagination,nav[aria-label*="pagination" i],[data-pagination]';
            const rejected='aside,.related,.recommendations,.ads,.advertisement,'+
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
                if(el.closest(rejected)||el.closest('[hidden]'))return '<aside>'+markup+'</aside>';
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
                'a:not([href]):is([rel~=next i],.next,[title],[aria-label]),[data-next-url],'+
                '[data-next-page],[data-has-more],[data-next-cursor],[data-load-more],'+
                '[data-infinite-scroll],.load-more,.load-more-pages,.load-more-chapters,'+
                ':is('+navigation+') :is([data-next],[role=button],[aria-current=page],.active,.current)');
            if(controls.length>2500)return null;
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
                if(extra.length>512*1024)return null;
            }
            return {fields,scope,extra};
        })()
    """.trimIndent()
}
