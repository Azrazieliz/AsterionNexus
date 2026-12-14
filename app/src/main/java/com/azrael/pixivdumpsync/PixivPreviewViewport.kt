package com.azrael.pixivdumpsync

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView

/** An attached artist/feed row is not necessarily on screen. Only a visible
 * preview slot owns the decoder and drawable. Leaving it never deletes the
 * revision-scoped disk cache or retained artist metadata. */
internal object PixivPreviewViewport {
    fun bind(image:ImageView,scope:View=image,allowed:()->Boolean,load:()->Unit){
        val rect=Rect()
        var observer:ViewTreeObserver?=null
        var live=false
        fun release(){
            if(!live)return
            live=false
            ViewPreviewRequests.clear(image)
            image.setImageDrawable(null)
        }
        fun reconcile(){
            if(image.isAttachedToWindow&&scope.isShown&&scope.hasWindowFocus()&&scope.windowVisibility==View.VISIBLE&&
                scope.getGlobalVisibleRect(rect)&&!rect.isEmpty&&allowed()){
                if(!live){live=true;load()}
            }else release()
        }
        val onScroll=ViewTreeObserver.OnScrollChangedListener{reconcile()}
        val onLayout=ViewTreeObserver.OnGlobalLayoutListener{reconcile()}
        val onWindow=ViewTreeObserver.OnWindowFocusChangeListener{reconcile()}
        fun detach(){
            observer?.takeIf{it.isAlive}?.let{
                it.removeOnScrollChangedListener(onScroll)
                it.removeOnGlobalLayoutListener(onLayout)
                it.removeOnWindowFocusChangeListener(onWindow)
            }
            observer=null;release()
        }
        fun attach(){
            if(observer!=null)return
            scope.viewTreeObserver.takeIf{it.isAlive}?.let{
                observer=it;it.addOnScrollChangedListener(onScroll);it.addOnGlobalLayoutListener(onLayout)
                it.addOnWindowFocusChangeListener(onWindow)
            }
            reconcile()
        }
        image.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(v:View)=attach()
            override fun onViewDetachedFromWindow(v:View)=detach()
        })
        if(image.isAttachedToWindow)attach()
    }
}
