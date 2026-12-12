package com.ailm.android.ui.screens

/** Core's index is not the connected Library. Incomplete account coverage is
 * not evidence of an empty Library, or that a worker is currently running. */
internal data class ArtworkSearchFeedback(val label:String,val offerRecovery:Boolean){
    companion object{
        fun from(coverage:Map<String,Int>,semantic:Boolean,busy:Boolean,hasResults:Boolean):ArtworkSearchFeedback?{
            if(busy&&!hasResults)return null
            val indexed=coverage["indexed"]
            val pending=coverage["pending_accounts"]?:0
            val scope=if(semantic)"Semantic ranking" else "Artwork index"
            val incomplete=if(pending==1)"1 account incomplete" else "$pending accounts incomplete"
            val label=when{
                indexed==null->"Artwork index coverage unavailable."
                indexed==0&&hasResults->"Index changed during search. Refresh to check coverage."
                indexed==0&&pending>0->"No indexed artwork yet · $incomplete"
                indexed==0->"No accessible artwork indexed. Library folders can still contain files."
                else->buildString{
                    append("$scope · $indexed indexed")
                    coverage["analysed"]?.let{append(" · $it analysed")}
                    if(pending>0)append(" · $incomplete")
                    if(!hasResults){
                        append("\n")
                        append(when{
                            pending>0->"No matches in the indexed portion."
                            semantic->"No ranked matches in these candidates."
                            else->"No matches in the current index. Try broader filters."
                        })
                    }
                }
            }
            return ArtworkSearchFeedback(label,!hasResults&&(indexed==null||indexed==0||pending>0))
        }
    }
}
