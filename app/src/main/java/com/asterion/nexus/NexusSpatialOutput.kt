package com.asterion.nexus

internal object NexusSpatialOutput {
    fun dimensions(width:String,height:String):Pair<Int,Int>?{
        if(width.isBlank()&&height.isBlank())return null
        val w=width.toIntOrNull();val h=height.toIntOrNull()
        require(w!=null&&w>0){"Width must be a positive pixel value"}
        require(h!=null&&h>0){"Height must be a positive pixel value"}
        Math.multiplyExact(w.toLong(),h.toLong())
        return w to h
    }
    data class Clock(val secondsCeiling:Int,val fps:Int,val frames:Int)
    fun timing(seconds:String,fps:String):Clock{
        val n=seconds.toBigDecimalOrNull()
        val rate=fps.toIntOrNull()
        require(n!=null&&n.signum()>0){"Duration must be a positive number of seconds"}
        require(rate!=null&&rate in 1..65535){"Frame rate must be between 1 and 65535 fps"}
        val exact=try{n.multiply(rate.toBigDecimal()).toBigIntegerExact().intValueExact()}
            catch(_:ArithmeticException){throw IllegalArgumentException("Duration must fit an exact whole number of frames at the selected frame rate")}
        require(exact>0){"Duration must contain at least one frame"}
        return Clock(secondsForFrames(exact,rate),rate,exact)
    }
    fun secondsForFrames(frames:Int,fps:Int):Int{
        require(frames>0&&fps in 1..65535)
        return Math.toIntExact((frames.toLong()+fps-1)/fps)
    }
    fun checkedFrames(seconds:Int,fps:Int,frames:Int?):Int{
        require(seconds>0&&fps in 1..65535)
        if(frames==null)return Math.multiplyExact(seconds,fps)
        require(secondsForFrames(frames,fps)==seconds){"Requested frame clock does not match the retained duration"}
        return frames
    }
    fun steps(raw:String,maximum:Int?=null):Int?{
        if(raw.isBlank())return null
        val count=raw.trim().toIntOrNull()
        require(count!=null&&count>0){"Enter positive integration steps, or leave Automatic."}
        require(maximum==null||count<=maximum){"This acquired edition supports at most $maximum integration steps."}
        return count
    }
    fun ratio(width:Int,height:Int):String {
        var a=width;var b=height
        while(b!=0){val r=a%b;a=b;b=r}
        return "${width/a} : ${height/a}"
    }
}
