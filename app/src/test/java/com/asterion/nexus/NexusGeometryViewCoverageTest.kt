package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusGeometryViewCoverageTest {
    private val w=7;private val h=5
    private fun picture(shape:(Int,Int)->Boolean,tint:Int=255):ByteArray{val data=ByteArray(w*h*4);for(y in 0 until h)for(x in 0 until w){val i=(y*w+x)*4;if(shape(x,y)){data[i]=tint.toByte();data[i+1]=tint.toByte();data[i+2]=tint.toByte();data[i+3]=255.toByte()}};return data}
    private fun view(group:String,source:String,rgba:ByteArray,canonical:Boolean=false,project:String=source)=NexusGeometryViewCoverage.View(group,source,project,canonical,rgba,source)
    @Test fun exactOriginalAnchorAndIndependentDistinctViewsOutrankNearCopies(){val bank=NexusGeometryViewCoverage<String>(3,w,h,1,{})
        val frontal=picture({x,y->x in 2..4&&y in 1..3});val almostFront=picture({x,y->x in 2..4&&y in 1..3},250);val side=picture({x,y->x in 2..3&&y in 0..4});val back=picture({x,y->x in 0..5&&y==2})
        assertEquals("selected-canonical",bank.offer(view("one","front",frontal,true)));assertEquals("duplicate-projection",bank.offer(view("one","encoded-copy",frontal,false,"front")));assertEquals("selected-distinct-view",bank.offer(view("one","near",almostFront)));assertEquals("selected-distinct-view",bank.offer(view("one","side",side)));assertEquals("selected-coverage-improvement",bank.offer(view("one","back",back)));assertEquals(setOf("front","back","side"),bank.views.map{it.source}.toSet())}
    @Test fun eachCanonicalAnchorIsReservedAndTransparencyCannotFabricateSupport(){val bank=NexusGeometryViewCoverage<String>(3,w,h,2,{})
        val frontal=picture({x,y->x==2&&y>0});val side=picture({x,y->x==3&&y<4});val blank=ByteArray(w*h*4){i->if(i%4==3)0 else 255.toByte()};bank.offer(view("one","front",frontal,true));assertEquals("no-observed-image-structure",bank.offer(view("one","hidden",blank)));bank.offer(view("one","side",side));assertEquals(2,bank.views.size);assertEquals("selected-canonical",bank.offer(view("two","anchor",side,true)));assertEquals(2,bank.views.count{it.canonical});assertEquals(3,bank.views.size);assertEquals("unavailable-canonical-slot",bank.offer(view("three","unknown",side)))}
    @Test fun twoCompleteIndependentCharacterViewGroupsOutrankExtraViewsOfOne(){
        val bank=NexusGeometryViewCoverage<String>(6,w,h,2,{})
        val first=picture({x,y->x==1&&y>0});val second=picture({x,y->x==5&&y<4})
        bank.offer(view("one","a0",first,true));for(i in 1..4)bank.offer(view("one","a$i",picture({x,y->x==i||y==i%h})))
        bank.offer(view("two","b0",second,true))
        assertEquals("selected-independent-character-view-coverage",bank.offer(view("two","b1",picture({x,y->x==4||y==0}))))
        assertEquals("selected-independent-character-view-coverage",bank.offer(view("two","b2",picture({x,y->x==6||y==3}))))
        assertEquals(mapOf("one" to 3,"two" to 3),bank.views.groupingBy{it.group}.eachCount())
        bank.offer(view("one","extra",picture({x,y->(x+y)%2==0})))
        assertEquals(mapOf("one" to 3,"two" to 3),bank.views.groupingBy{it.group}.eachCount())
    }
}
