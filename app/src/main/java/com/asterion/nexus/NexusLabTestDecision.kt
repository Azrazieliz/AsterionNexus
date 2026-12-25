package com.asterion.nexus

import org.json.JSONArray

internal object NexusLabTestDecision {
    internal fun beneficial(before:JSONArray,after:JSONArray):Boolean{
        if(before.length()==0||before.length()!=after.length())return false
        val b=(0 until before.length()).map{before.getDouble(it)}
        val a=(0 until after.length()).map{after.getDouble(it)}
        if((a+b).any{!it.isFinite()||it<0})return false
        val margin={v:Double->1e-8*(1+v)}
        return a.indices.all{a[it]<=b[it]+margin(b[it])}&&a.sum()<b.sum()-margin(b.sum())
    }
}
