plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

val donor = rootProject.layout.projectDirectory.dir("vendor/astra")
val generated = layout.buildDirectory.dir("generated/taxonomy")
val compileCharacterTaxonomy by tasks.registering(Exec::class) {
    val source = donor.file("spec/methodologies/concepts_full_v3.md")
    val compiler = donor.file("tools/compile_character_taxonomy.py")
    inputs.files(source, compiler)
    outputs.file(generated.map { it.file("character-taxonomy.json") })
    commandLine(providers.environmentVariable("ART_PYTHON").orElse(
        if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3").get(),
        compiler.asFile, source.asFile, generated.get().file("character-taxonomy.json").asFile)
}
sourceSets {
    main {
        kotlin.srcDir(donor.dir("creation/src/main/kotlin"))
        resources.srcDir(generated)
    }
    test { kotlin.srcDir(donor.dir("creation/src/test/kotlin")) }
}
tasks.processResources { dependsOn(compileCharacterTaxonomy) }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    testImplementation("junit:junit:4.13.2")
}
