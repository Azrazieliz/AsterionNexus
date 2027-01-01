package com.asterion.nexus

/** Exact committed pixel dimensions; linked editing derives the opposite
 * dimension with nearest-pixel rounding, never silently bounds either axis. */
internal data class NexusArtworkOutputControls(val width:Int,val height:Int,val linked:Boolean=true){
    init { require(width>0){"Width must be a positive pixel count"};require(height>0){"Height must be a positive pixel count"} }
    val orientation:String get()=if(width==height)"Square" else if(width<height)"Portrait" else "Landscape"
    val ratio:Pair<Int,Int> get(){
        var a=width;var b=height
        while(b!=0){val r=a%b;a=b;b=r}
        return width/a to height/a
    }
    private fun scaled(value:Int,numerator:Int,denominator:Int):Int{
        require(value>0&&numerator>0&&denominator>0){"Ratio and pixels must be positive"}
        val result=(value.toLong()*numerator+denominator/2L)/denominator
        require(result in 1..Int.MAX_VALUE.toLong()){"The linked dimension is outside the supported pixel extent"}
        return result.toInt()
    }
    fun width(value:Int)=copy(width=value,height=if(linked)scaled(value,height,width)else height)
    fun height(value:Int)=copy(width=if(linked)scaled(value,width,height)else width,height=value)
    fun swap()=copy(width=height,height=width)
    fun ratio(w:Int,h:Int)=copy(height=scaled(width,h,w))
    fun orientation(value:String)=when(value){
        "Portrait"->if(width<height)this else if(width==height)ratio(2,3)else swap()
        "Landscape"->if(width>height)this else if(width==height)ratio(3,2)else swap()
        "Square"->copy(height=width)
        else->error("Unsupported orientation")
    }
}
