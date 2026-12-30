package com.asterion.nexus

/** Evidence labels, not causal inference or permission to train. */
internal object NexusImprovementEvidencePolicy {
    /** Actual existing independent local laboratories, not a heuristic
     * claim that every failure has the same cause. Unsupported failures
     * remain diagnoses and do not silently trigger unrelated lessons. */
    fun localDiagnosticCodes(profile:String):Set<String> = when(profile){
        "E03"->setOf("geometry-native-local-defect-unresolved")
        "E04"->setOf("animation-projection-gap-unresolved")
        "E06"->setOf("voice-native-silent-phrase","voice-native-boundary-unresolved")
        else->emptySet()
    }
    fun ideation(code:String):Boolean=code in setOf("native-idea-incomplete","native-idea-repetition","native-musical-arrangement-unresolved")
    fun attributedIdeation(profile:String,role:String,operation:String,downstream:String,downstreamSha:String):Boolean=
        profile=="E07"&&role=="ideation"&&operation=="nativeWritingSection"&&downstream in NexusIntentContract.creative&&
            NexusCorpusProtocol.sha.matches(downstreamSha)
    fun diagnostic(reason:String,metric:String,exact:String):Boolean=
        reason in setOf("measured_regression","no_meaningful_gain","failed_or_unverified")&&(metric.isNotEmpty()||exact.isNotEmpty())
    fun production(code:String,operation:String):String?=when(code){
        "native-idea-incomplete","native-idea-repetition","native-musical-arrangement-unresolved","writing-repeated-sections","writing-native-incomplete","voice-native-silent-phrase",
        "voice-native-boundary-unresolved","audio-master-boundary-unresolved","artwork-native-construction-defect",
        "geometry-native-local-defect-unresolved","animation-projection-gap-unresolved","specialist-output-repetition",
        "geometry-required-original-not-consumed","artwork-required-composition-not-consumed","animation-required-original-not-consumed","animation-required-rig-not-consumed"->"native-output"
        "native-software-operation-unavailable"->if(operation.isNotBlank())"software-capability" else null
        "native-ordinary-job-blocked","native-worker-failure","geometry-native-correction-blocked","native-musical-arrangement-unavailable",
        "native-producer-replaced-before-dispatch","native-producer-replaced-before-completion"->"operational"
        else->null
    }
    fun route(source:String,kind:String,reason:String,selectedAction:String,verifiedUnsupported:Boolean=false):String=when{
        selectedAction.isNotBlank()->"qualified-correction-previously-selected"
        source=="production"&&kind=="software-capability"||source=="diagnosis"&&verifiedUnsupported->"software-capability-investigation"
        source=="production"&&kind=="operational"->"operational-blocker-investigation"
        source=="diagnosis"&&reason=="failed_or_unverified"->"exact-criterion-unverified"
        source=="diagnosis"&&reason=="no_meaningful_gain"->"no-meaningful-gain"
        else->"controlled-investigation-needed"
    }
}
