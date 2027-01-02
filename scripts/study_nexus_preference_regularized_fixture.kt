package com.asterion.nexus
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
private data class R(val u:Int,val w:Int,val score:Int,val whenRated:Long)
private fun orderKey(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it)}
fun main(a:Array<String>){
 val root=File(a.single())
 val features=File(root,"u.item").readLines(Charsets.ISO_8859_1).associate{r->val x=r.split('|');x[0].toInt() to x.takeLast(19).map(String::toDouble)}
 val ratings=File(root,"u.data").readLines().map{val x=it.split('\t');R(x[0].toInt(),x[1].toInt(),50*(x[2].toInt()-3),x[3].toLong())}.groupBy{it.u}
 require(features.size==1682&&ratings.size==943&&ratings.values.sumOf{it.size}==100000)
 // Same preassigned population hash as the earlier study, strictly disjoint
 // from its first 360 users. No held rating participates in family choice.
 val population=ratings.entries.sortedBy{orderKey("independent-user:20270102:"+it.key)}.drop(360).take(100)
 var n=0;var h=0;var base=0.0;var neutral=0.0;var changed=0.0;var selected=0;var selectedH=0;var selBase=0.0;var selNew=0.0;var gains=0;var regress=0;val families=IntArray(3)
 for((_,rs) in population){
   val ordered=rs.groupBy{it.whenRated}.toSortedMap().values.flatten()
   if(ordered.size<20)continue
   val t0=ordered[(ordered.size*0.60).toInt()].whenRated;val t1=ordered[(ordered.size*0.80).toInt()].whenRated
   if(t0>=t1)continue
   val fit=ordered.filter{it.whenRated<t0};val dev=ordered.filter{it.whenRated in t0 until t1};val held=ordered.filter{it.whenRated>=t1}
   if(fit.size<8||dev.size<5||held.size<3)continue
   fun rows(data:List<R>)=data.map{NexusObservedPreferenceRegressor.Observation("film:${it.w}","${it.u}:${it.w}",it.score,features.getValue(it.w))}
   val m=fit.map{it.score}.average()
   val models=(0..2).map{if(it==0)NexusObservedPreferenceRegressor.Model.fit(rows(fit)) else NexusObservedPreferenceRegressor.Model.fitResearch(rows(fit),it)}
   val errors=models.map{model->dev.map{val p=model?.predict(features.getValue(it.w))?.rating?:m;abs(p-it.score)}}
   val neutralDev=dev.sumOf{abs(m-it.score)}
   val choices=(1..2).filter{i->models[i]!=null&&errors[i].sum()<0.95*errors[0].sum()&&errors[i].sum()<0.95*neutralDev&&
     errors[i].indices.none{errors[i][it]>errors[0][it]+20}}
   val family=choices.minByOrNull{errors[it].sum()}?:0
   val all=fit+dev;val mean=all.map{it.score}.average();val incumbent=NexusObservedPreferenceRegressor.Model.fit(rows(all))
   val candidate=if(family==0)incumbent else NexusObservedPreferenceRegressor.Model.fitResearch(rows(all),family)
   var b=0.0;var c=0.0
   for(item in held){val v=features.getValue(item.w);b+=abs((incumbent?.predict(v)?.rating?:mean)-item.score);c+=abs((candidate?.predict(v)?.rating?:mean)-item.score);neutral+=abs(mean-item.score)}
   base+=b;changed+=c;n++;h+=held.size;families[family]++
   if(family!=0){selected++;selectedH+=held.size;selBase+=b;selNew+=c;if(c<b-1e-10)gains++ else if(c>b+1e-10)regress++}
 }
 println("users=$n held=$h neutralMAE=${neutral/h} incumbentMAE=${base/h} challengerMAE=${changed/h} selected=$selected selectedHeld=$selectedH selectedIncumbentMAE=${if(selectedH>0)selBase/selectedH else null} selectedChallengerMAE=${if(selectedH>0)selNew/selectedH else null} selectedGains=$gains selectedRegressions=$regress families=${families.toList()}")
 println("researchOnly=true noPersonalData=true modelAdmitted=false noPopulationOrDataExport=true")
}
