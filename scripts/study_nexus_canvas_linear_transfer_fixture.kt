package com.asterion.nexus

import java.io.File
import java.io.RandomAccessFile

/** Actual production projector; source pixels are never overwritten. */
object NexusCanvasLinearTransferStudy {
    @JvmStatic fun main(args:Array<String>){
        val source=File(args[0]);val w=args[1].toInt();val h=args[2].toInt();val target=File(args[3])
        require(source.length()==w.toLong()*h*4)
        val tw=w*2;val th=h*2
        RandomAccessFile(source,"r").use{input->
            for(linear in listOf(false,true))File(target,if(linear)"linear.rgba" else "encoded.rgba").outputStream().buffered().use{output->
                for(y in 0 until th)output.write(if(linear)NexusCanvasProjection.projectLinear(input,w,h,0,y,tw,1,tw,th)
                    else NexusCanvasProjection.project(input,w,h,0,y,tw,1,tw,th,true))
            }
        }
    }
}
