package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.content.ContentValues
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import java.text.Normalizer
import java.util.Locale

/** Durable cross-module name vocabulary. Only observed or user-added names are suggested. */
class CreatorNameDb(context:Context):
    SQLiteOpenHelper(context,"asterion_creator_names.sqlite",null,2){
    private fun normalize(value:String)=Normalizer.normalize(value,Normalizer.Form.NFKC)
        .trim().replace(Regex("\\s+")," ").lowercase(Locale.ROOT)
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE names(
            key TEXT PRIMARY KEY,label TEXT NOT NULL,category TEXT NOT NULL,
            chosen INTEGER NOT NULL DEFAULT 0,seen_at INTEGER NOT NULL,
            normalized TEXT NOT NULL)""")
        db.execSQL("CREATE INDEX names_category ON names(category,label)")
        db.execSQL("CREATE INDEX names_normalized ON names(category,normalized)")
    }
    override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int){
        if(a<2){
            db.execSQL("ALTER TABLE names ADD COLUMN normalized TEXT NOT NULL DEFAULT ''")
            // Preserve every old label and chosen flag. Normalize spellings
            // independently of the phone's language, not publisher identities.
            val rows=mutableListOf<Triple<String,String,String>>()
            db.rawQuery("SELECT key,label,category FROM names",null).use{c->
                while(c.moveToNext())rows.add(Triple(c.getString(0),c.getString(1),c.getString(2)))
            }
            val update=db.compileStatement("UPDATE names SET normalized=?,category=? WHERE key=?")
            update.use{stmt->
                for((key,label,category) in rows){
                    stmt.bindString(1,normalize(label))
                    stmt.bindString(2,category.uppercase(Locale.ROOT))
                    stmt.bindString(3,key)
                    stmt.executeUpdateDelete()
                }
            }
            db.execSQL("CREATE INDEX IF NOT EXISTS names_normalized ON names(category,normalized)")
        }
    }
    fun remember(label:String,category:String="ALL",userChosen:Boolean=false){
        val name=label.trim().replace(Regex("\\s+")," ").take(120)
        if(name.length<2)return
        val normalized=normalize(name)
        val scope=category.uppercase(Locale.ROOT)
        val key=scope+"|"+normalized
        val now=System.currentTimeMillis()
        val db=writableDatabase
        db.beginTransaction()
        try{
            val update=db.compileStatement(
                "UPDATE names SET seen_at=?,chosen=MAX(chosen,?) WHERE category=? AND normalized=?")
            val existing=update.use{stmt->
                stmt.bindLong(1,now);stmt.bindLong(2,if(userChosen)1L else 0L)
                stmt.bindString(3,scope);stmt.bindString(4,normalized)
                stmt.executeUpdateDelete()
            }
            if(existing==0){
                val v=ContentValues().apply{
                    put("key",key);put("label",name);put("category",scope)
                    put("normalized",normalized);put("seen_at",now)
                    put("chosen",if(userChosen)1 else 0)
                }
                db.insertOrThrow("names",null,v)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun names(sql:String,args:Array<String>,limit:Int):List<String>{
        val seen=HashSet<String>()
        val out=ArrayList<String>()
        readableDatabase.rawQuery(sql,args).use{c->
            while(out.size<limit&&c.moveToNext()){
                if(seen.add(c.getString(1)))out.add(c.getString(0))
            }
        }
        return out
    }
    fun suggest(prefix:String,category:String?=null,limit:Int=50):List<String>{
        val needle=normalize(prefix)
        if(needle.isEmpty())return emptyList()
        val scope=category.orEmpty().uppercase(Locale.ROOT)
        val scoped=scope.isNotBlank()&&scope!="ALL"
        val restrict=if(scoped)"AND (category=? OR category='ALL')" else ""
        // Exact identities first, then prefix and literal substring matches.
        // Deduplicate before applying the UI limit; '%' and '_' are literal.
        val args=if(scoped)arrayOf(needle,scope,needle,needle)
            else arrayOf(needle,needle,needle)
        return names(
            "SELECT label,normalized FROM names WHERE instr(normalized,?)>0 $restrict "+
                "ORDER BY CASE WHEN normalized=? THEN 0 WHEN instr(normalized,?)=1 THEN 1 ELSE 2 END,"+
                "chosen DESC,seen_at DESC,key ASC",args,limit.coerceIn(1,500))
    }
    fun chosen(category:String?=null,limit:Int=300):List<String>{
        val restrict=if(category==null)"" else "AND (category=? OR category='ALL')"
        val args=if(category==null)emptyArray<String>() else arrayOf(category.uppercase(Locale.ROOT))
        return names("SELECT label,normalized FROM names WHERE chosen=1 $restrict "+
            "ORDER BY seen_at DESC,key ASC",args,limit.coerceIn(1,500))
    }
}
object CreatorNames {
    fun remember(c:Context,label:String,category:String,userChosen:Boolean=false)=
        CreatorNameDb(c).use{it.remember(label,category,userChosen)}
    fun input(a:Activity,hint:String,category:String):AutoCompleteTextView{
        val ui=NocturneDesign
        val view=AutoCompleteTextView(a).apply{
            this.hint=hint
            threshold=1
            setSingleLine(true)
            textSize=15f
            setTextColor(ui.white);setHintTextColor(ui.secondary)
            background=ui.shape(a,ui.raised,12)
            setPadding(ui.px(a,12),ui.px(a,10),ui.px(a,12),ui.px(a,10))
        }
        // ArrayAdapter.clear() mutates its backing list. Kotlin emptyList() is
        // immutable and crashes the keyboard text callback on Android 17.
        val adapter=ArrayAdapter(a,android.R.layout.simple_dropdown_item_1line,
            ArrayList<String>())
        view.setAdapter(adapter)
        // SQLite vocabulary lookup must not block a keyboard callback or
        // deliver a stale result to a detached/recreated specialist panel.
        var lookup:LatestSuggestionWork?=null
        view.addOnAttachStateChangeListener(object:android.view.View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(v:android.view.View)=Unit
            override fun onViewDetachedFromWindow(v:android.view.View){
                lookup?.close();lookup=null
            }
        })
        view.addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
            override fun afterTextChanged(s:Editable?){
                val query=s?.toString().orEmpty()
                if(query.isBlank()){
                    lookup?.close();lookup=null
                    adapter.clear()
                    adapter.notifyDataSetChanged()
                    view.dismissDropDown()
                    return
                }
                val request=lookup?:LatestSuggestionWork().also{lookup=it}
                request.submit({CreatorNameDb(a.applicationContext).use{it.suggest(query,category)}}){token,outcome->
                    view.post{
                        if(lookup!==request||!request.isCurrent(token)||!view.isAttachedToWindow||
                            a.isFinishing||a.isDestroyed||view.text.toString()!=query)return@post
                        val results=outcome.getOrDefault(emptyList())
                        adapter.clear()
                        adapter.addAll(results)
                        adapter.notifyDataSetChanged()
                        if(results.isNotEmpty()&&view.hasFocus())runCatching{view.showDropDown()}
                        else view.dismissDropDown()
                    }
                }
            }
        })
        return view
    }
    /** Reuse known users from the native databases; no generated fake performer names. */
    fun seed(c:Context){
        CreatorNameDb(c).use{db->
            AppDb(c).use{it.listArtists().forEach{x->
                x.label?.takeIf{v->v.length>=2}?.let{v->db.remember(v,"PIXIV")}
            }}
            NameWatchDb(c).use{it.list().forEach{x->db.remember(x.name,"PERFORMERS",true)}}
            XPhotoQueue(c).use{it.allSources().forEach{x->
                db.remember("@"+x.handle,"X")
            }}
            GalleryDbBridge.readNames(c).forEach{db.remember(it,"COSPLAY")}
            KoikatsuFollowDb(c).use{it.follows().forEach{x->
                db.remember(x.name,"KOIKATSU",true)
            }}
        }
    }
}
/** Bridge keeps GalleryDb imports localized; never rewrites their database. */
private object GalleryDbBridge {
    fun readNames(c:Context):List<String> =
        com.azrael.galleryflow.GalleryDb(c).use{db->
            db.listEntities().filterNot{CosplayGalleryVisibility.hasGalleryCards(it.kind)}
                .map{it.displayName}
        }
}
