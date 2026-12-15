package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Propagate spatial extent only over edges derived from raster inputs.
 * Token memory happens to equal the initial latent area. Numeric equality
 * alone must never rebind it, a channel axis, or any acquired parameter. */
internal object NexusVisualGrid {
    internal fun accepts(w:Int,h:Int)=w in 16..128&&h in 16..128&&w%8==0&&h%8==0&&w*h<=8192

    /** The same non-shrinking image lattice as the learning intake and
     * Files' visual-grid-growth contract. Not an original-image size cap. */
    internal fun developments(w:Int,h:Int,use:(Int,Int)->Unit){
        use(w,h)
        if(!accepts(w,h))return
        for(y in h..128 step 8)for(x in w..128 step 8){
            if((x!=w||y!=h)&&accepts(x,y))use(x,y)
        }
    }

    fun adapt(architecture:JSONObject,height:Int,width:Int,prior:JSONObject?){
        val profile=architecture.getJSONObject("source").getJSONObject("imageProfile")
        val extent=profile.getJSONArray("extent")
        require(extent.toString()=="[16,16]")
        val old=prior?.getJSONObject("imageProfile")?.getJSONArray("extent")
        require(height>=(old?.getInt(0)?:16)&&width>=(old?.getInt(1)?:16)){
            "The learning grid cannot shrink. Use originals at least as large as the acquired grid in both axes."
        }
        if(height==16&&width==16)return
        val cells=height*width/4
        val windows=cells/4
        val programs=architecture.getJSONObject("programs")
        for(key in programs.keys()){
            val g=programs.getJSONObject(key)
            val inputs=g.getJSONObject("inputs")
            val live=mutableSetOf<String>()
            for(port in listOf("media","image","source","state","reference_images")){
                val shape=inputs.optJSONObject(port)?.getJSONArray("shape")?:continue
                val divisor=if(port=="state")2 else 1
                val n=shape.length()
                require(shape.getInt(n-2)==16/divisor&&shape.getInt(n-1)==16/divisor)
                shape.put(n-2,height/divisor).put(n-1,width/divisor)
                live.add(port)
            }
            if(live.isEmpty())continue
            val nodes=g.getJSONArray("nodes")
            val views=if(key=="radiometric-inverse")3 else 1
            val camera=key in setOf("radiometric-construction","radiometric-inverse")
            for(i in 0 until nodes.length()){
                val node=nodes.getJSONObject(i)
                val op=node.getString("op")
                val attrs=node.getJSONObject("attrs")
                val args=node.getJSONArray("inputs")
                val shape=node.getJSONArray("shape")
                val grid=op=="position_grid"&&attrs.getJSONArray("spatial").length()==2
                val mask=op=="constant"&&shape.toString()=="[16,1,1,4]"
                val viewMask=camera&&op=="expand"
                val linked=args.optString(0) in live||op in setOf("concat","mul","add","sub")&&(0 until args.length()).any{args.getString(it) in live}
                if(!(grid||mask||viewMask||linked)||op=="adaptive_avg_pool")continue
                val last=shape.length()-1
                val a=shape.getInt(last-1);val b=shape.getInt(last)
                when{
                    mask->{
                        shape.put(0,windows)
                        val values=attrs.getJSONArray("values")
                        require(values.length()==64&&(0 until 64).all{values.getInt(it)==1})
                        attrs.put("values",JSONArray(List(cells){1}))
                    }
                    last>=3&&a==8&&b==8->shape.put(last-1,height/2).put(last,width/2)
                    last>=3&&a in 15..16&&b in 15..16->shape.put(last-1,height+a-16).put(last,width+b-16)
                    last==2&&shape.getInt(0)==16&&a==4->shape.put(0,windows)
                    last==2&&a==64->shape.put(1,cells)
                    last==2&&b==64->shape.put(2,cells)
                    camera&&last==2&&a==views*64->shape.put(1,views*cells)
                    camera&&last==2&&a==64+views*64->shape.put(1,64+views*cells)
                    camera&&last==3&&b==views*64->shape.put(3,views*cells)
                    camera&&last==3&&b==64+views*64->shape.put(3,64+views*cells)
                    else->error("Unsupported spatial dependency in $key · $op")
                }
                if(grid)attrs.put("spatial",JSONArray(listOf(height/2,width/2)))
                if(attrs.has("shape"))attrs.put("shape",JSONArray(shape.toString()))
                live.add(node.getString("id"))
            }
        }
        profile.put("extent",JSONArray(listOf(height,width)))
    }
}
