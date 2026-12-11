plugins { kotlin("jvm") }
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

// Reuse journal, identity and accepted-canon persistence. Generation, prompts,
// model selection and conventional model ownership belong to no Nexus route.
sourceSets.main {
    kotlin.srcDir(rootProject.file("vendor/astra/writer-core/src/main/kotlin"))
    kotlin.include("**/CanonLedger.kt", "**/Crypto.kt", "**/DurableProjects.kt", "**/ProjectJournal.kt", "**/StoryCatalog.kt")
}
dependencies { testImplementation("junit:junit:4.13.2") }
