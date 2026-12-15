package com.azrael.pixivdumpsync

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONTokener

/** Authenticated X media and specific-list downloader: never copies post videos. */
class XMediaCaptureActivity:Activity() {
    companion object {
        const val EXTRA_HANDLE="x_handle"
        const val EXTRA_LIST_URL="x_list_url"
        const val EXTRA_FEED="x_following_feed"
        internal fun normalizeList(value:String):String?{
            val id=Regex("^https://(?:www\\.)?(?:x\\.com|twitter\\.com)/i/lists/([0-9]{4,25})/?$")
                .matchEntire(value.trim())?.groupValues?.getOrNull(1)
            return if(id==null)null else "https://x.com/i/lists/"+id
        }
    }
    private lateinit var browser:WebView
    private lateinit var status:TextView
    private lateinit var stop:TextView
    private var handle=""
    private var listUrl=""
    private var feed=false
    private val observed=linkedSetOf<String>()
    private val pending=linkedMapOf<String,XCaptureSelection.Observation>()
    private var captureOwner:String?=null
    private var capturing=false
    private var pageGeneration=0L
    private fun selectedRoute()=if(feed)"https://x.com/home" else if(listUrl.isBlank())"https://x.com/"+handle+"/media" else listUrl
    private var queued=0
    private var auto=false
    private var passes=0
    private var idlePasses=0
    private var previousCount=0
    private val handler=Handler(Looper.getMainLooper())
    private val runner=object:Runnable{
        override fun run(){
            if(!auto || passes>=3000){auto=false;queueObserved();XPhotoEngine.start(this@XMediaCaptureActivity,selection=XPhotoRun.TRANSFERS);update();return}
            if(observed.size>previousCount){idlePasses=0;previousCount=observed.size}
            else if(passes>20)idlePasses++
            if(idlePasses>=40){auto=false;queueObserved();XPhotoEngine.start(this@XMediaCaptureActivity,selection=XPhotoRun.TRANSFERS);update();return}
            capture()
            if(!auto||XCaptureSelection.route(browser.url.orEmpty())!=selectedRoute()||
                XCaptureSelection.currentOwner()!=captureOwner)return
            browser.evaluateJavascript("""if(location.origin==='https://x.com'){
                window.scrollBy(0,Math.floor(window.innerHeight*0.8));
            }""",null)
            passes++
            handler.postDelayed(this,950L)
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        handle=intent.getStringExtra(EXTRA_HANDLE).orEmpty()
        listUrl=normalizeList(intent.getStringExtra(EXTRA_LIST_URL).orEmpty()).orEmpty()
        feed=intent.getBooleanExtra(EXTRA_FEED,false)
        if(listUrl.isBlank() && !feed && !handle.matches(Regex("[A-Za-z0-9_]{1,15}"))){
            finish();return
        }
        val ui=NocturneDesign
        val outer=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(ui.background)
            setPadding(ui.px(this@XMediaCaptureActivity,10),ui.px(this@XMediaCaptureActivity,10),
                ui.px(this@XMediaCaptureActivity,10),ui.px(this@XMediaCaptureActivity,10))
        }
        val title=if(feed)"X · Following" else if(listUrl.isBlank())"X · @"+handle else "X · selected list"
        val header=ui.row(this)
        header.addView(ui.text(this,title,16f,ui.white,true).apply{
            maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
            isAccessibilityHeading=true
        },LinearLayout.LayoutParams(0,-2,1f))
        header.addView(ui.action(this,"Photos"){showActions(header)})
        outer.addView(header)
        status=ui.text(this,"Sign in if needed. Open Photos to collect visible images.",13f,ui.secondary)
        outer.addView(status,ui.lp(this,2,6))
        browser=WebView(this).apply{
            settings.javaScriptEnabled=true
            settings.domStorageEnabled=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
            webViewClient=object:WebViewClient(){
                override fun onPageStarted(view:WebView?,url:String?,favicon:android.graphics.Bitmap?){
                    super.onPageStarted(view,url,favicon)
                    pageGeneration++
                    capturing=false
                    if(auto){
                        auto=false;handler.removeCallbacks(runner)
                        if(::stop.isInitialized)update()
                    }
                }
                override fun onPageFinished(view:WebView?,url:String?){
                    super.onPageFinished(view,url)
                    val generation=pageGeneration
                    if(feed)view?.let{browser->browser.postDelayed(following@{
                        if(isFinishing||isDestroyed||generation!=pageGeneration||
                            XCaptureSelection.route(browser.url.orEmpty())!=selectedRoute())return@following
                        browser.evaluateJavascript("""(function(){
                          const tabs=Array.from(document.querySelectorAll('[role="tab"]'));
                          const following=tabs.find(x=>x.textContent.trim().toLowerCase()==='following');
                          if(following)following.click();
                        })()""",null)
                    },1300)}
                }
            }
        }
        outer.addView(browser,LinearLayout.LayoutParams(-1,0,1f))
        // Always put stopping within a single tap while a collection is running.
        stop=ui.action(this,"Stop auto-collection and queue captured photos"){
            auto=false;handler.removeCallbacks(runner);queueObserved()
            XPhotoEngine.start(this,selection=XPhotoRun.TRANSFERS);update()
        }.apply { visibility=android.view.View.GONE }
        outer.addView(stop,ui.lp(this,4))
        com.asterion.nexus.NexusViewRoles.install(this,outer)
        browser.loadUrl(if(feed)"https://x.com/home" else if(listUrl.isBlank())"https://x.com/"+handle+"/media" else listUrl)
    }
    private fun showActions(anchor:android.view.View){
        val menu=android.widget.PopupMenu(this,anchor,android.view.Gravity.END)
        if(!auto){
            menu.menu.add("Capture visible photos").setOnMenuItemClickListener {
                capture();true
            }
            menu.menu.add("Download captured photos · "+pending.size).setOnMenuItemClickListener {
                if(pending.isEmpty())Toast.makeText(this,"Capture visible photos first",Toast.LENGTH_SHORT).show()
                else { queueObserved();XPhotoEngine.start(this,selection=XPhotoRun.TRANSFERS);update() }
                true
            }
            menu.menu.add("Auto-scroll and download photos").setOnMenuItemClickListener {
                auto=true;passes=0;idlePasses=0;previousCount=observed.size
                handler.removeCallbacks(runner);handler.post(runner);update()
                true
            }
        }else menu.menu.add("Stop auto-collection and queue captured photos").setOnMenuItemClickListener {
            if(auto)stop.performClick()
            true
        }
        menu.menu.add("Collection details").setOnMenuItemClickListener {
            android.app.AlertDialog.Builder(this).setTitle("Selected X page")
                .setMessage("Capture keeps photos only until you leave. Download queues the captures. "+
                    "Auto-scroll queues as you go. TeraBox publication follows original verification. "+
                    "Remain in your original signed-in account.").setPositiveButton("Done",null).show()
            true
        }
        menu.show()
    }
    private fun capture(){
        if(capturing)return
        val owner=XCaptureSelection.currentOwner()
        val route=selectedRoute()
        if(owner==null||XCaptureSelection.route(browser.url.orEmpty())!=route||
            captureOwner?.let{it!=owner}==true){
            auto=false;handler.removeCallbacks(runner);update()
            Toast.makeText(this,"Open the selected X page in its original signed-in account",Toast.LENGTH_SHORT).show()
            return
        }
        captureOwner=owner
        val generation=pageGeneration
        capturing=true
        browser.evaluateJavascript("""(function(){
          const rows=[];
          if(location.origin!=='https://x.com')return JSON.stringify(rows);
          if(location.pathname==='/home'){
            const following=Array.from(document.querySelectorAll('[role="tab"][aria-selected="true"]')).some(t=>t.textContent.trim().toLowerCase()==='following');
            if(!following)return JSON.stringify(rows);
          }
          document.querySelectorAll('article').forEach(article=>{
            if(rows.length>=128)return;
            const visible=article.getBoundingClientRect();
            if(visible.bottom<=0||visible.top>=window.innerHeight||visible.right<=0||visible.left>=window.innerWidth)return;
            const posts=new Set();
            article.querySelectorAll('time').forEach(t=>{
              const link=t.closest('a[href]');
              if(link){const u=new URL(link.href,location.href);
                const parts=u.pathname.split('/');
                if(u.origin===location.origin&&parts.length===4&&parts[0]===''&&
                    /^[A-Za-z0-9_]{1,15}$/.test(parts[1])&&parts[2]==='status'&&/^[0-9]+$/.test(parts[3]))posts.add(u.origin+u.pathname);
              }
            });
            if(posts.size!==1)return;
            article.querySelectorAll('[data-testid="tweetPhoto"] img').forEach(img=>{
              const u=img.currentSrc||img.src||'';
              if(rows.length<128&&u.length<=2048&&u.startsWith('https://pbs.twimg.com/media/')){
                rows.push({post:Array.from(posts)[0],photo:u});
              }
            });
          });
          return JSON.stringify(rows);
        })()"""){raw->
            if(generation!=pageGeneration)return@evaluateJavascript
            capturing=false
            if(isDestroyed||isFinishing||XCaptureSelection.currentOwner()!=owner||
                XCaptureSelection.route(browser.url.orEmpty())!=route||raw==null||raw.length>524288)return@evaluateJavascript
            val rows=runCatching{JSONArray(JSONTokener(raw).nextValue() as String)}.getOrNull()?:return@evaluateJavascript
            if(rows.length()>128)return@evaluateJavascript
            for(i in 0 until rows.length()){
                val row=rows.optJSONObject(i)?:continue
                val post=XCaptureSelection.post(row.optString("post"))?:continue
                val photo=runCatching{XOriginalPhotoSelection.original(row.optString("photo"))}.getOrNull()?:continue
                val key=post+" "+photo
                if(observed.add(key))pending[key]=XCaptureSelection.Observation(owner,route,post,photo)
            }
            if(auto){
                queueObserved()
                if(passes%15==0)XPhotoEngine.start(this@XMediaCaptureActivity,selection=XPhotoRun.TRANSFERS)
            }
            update()
        }
    }
    private fun queueObserved(){
        if(pending.isEmpty())return
        if(XCaptureSelection.currentOwner()!=captureOwner){
            Toast.makeText(this,"Return to the original X account to queue captured photos",Toast.LENGTH_SHORT).show()
            return
        }
        XPhotoQueue(this).use{db->
            val iterator=pending.iterator()
            while(iterator.hasNext()){
                val row=iterator.next()
                val result=runCatching{db.addCapturedPhoto(row.value)}
                if(result.isFailure){
                    Toast.makeText(this,result.exceptionOrNull()?.message?:"X capture retained for retry",Toast.LENGTH_SHORT).show()
                    break
                }
                if(result.getOrThrow())queued++
                iterator.remove()
            }
        }
    }
    private fun update(){
        stop.visibility=if(auto)android.view.View.VISIBLE else android.view.View.GONE
        status.text=observed.size.toString()+" found · "+pending.size+" captured · "+queued+
            " queued"+(if(auto)" · auto "+passes+"/3000" else "")
    }
    override fun onDestroy(){
        auto=false;handler.removeCallbacks(runner)
        if(::browser.isInitialized){browser.stopLoading();browser.destroy()}
        super.onDestroy()
    }
}
