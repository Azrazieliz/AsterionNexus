package com.asterion.nexus

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.azrael.pixivdumpsync.NocturneDesign

/** Host the existing shared document runtime in the same Nexus surface.
 * No document operations, package formats, execution grants or storage
 * semantics are replaced here. */
class NexusAsterionWorkspaceActivity : org.asterion.runtime.DocumentWorkspaceActivity() {
    private var heading:TextView?=null
    override fun home(){
        super.home()
        action("Embedded data and migration source"){
            startActivity(android.content.Intent(this,NexusEmbeddedDataActivity::class.java))
        }
    }
    override fun setTitle(title:CharSequence?){
        super.setTitle(title)
        heading?.text=title
    }

    override fun setContentView(view:View){
        WindowCompat.setDecorFitsSystemWindows(window,false)
        val ui=NocturneDesign
        val root=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(ui.background)
        }
        heading=TextView(this).apply{
            text=title
            textSize=17f
            setTextColor(ui.white)
            setTypeface(typeface,android.graphics.Typeface.BOLD)
            gravity=Gravity.CENTER_VERTICAL
            maxLines=2
            ellipsize=android.text.TextUtils.TruncateAt.END
            minHeight=ui.px(this@NexusAsterionWorkspaceActivity,48)
            setPadding(ui.px(this@NexusAsterionWorkspaceActivity,16),0,
                ui.px(this@NexusAsterionWorkspaceActivity,16),0)
            setBackgroundColor(ui.surface)
        }
        root.addView(heading,LinearLayout.LayoutParams(-1,-2))
        root.addView(view,LinearLayout.LayoutParams(-1,0,1f))
        // The shared runtime also respects insets. Consume the ones applied
        // here so its own content does not receive duplicate bar padding.
        ViewCompat.setOnApplyWindowInsetsListener(root){v,insets->
            val safe=insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(safe.left,safe.top,safe.right,safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        super.setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }
}
