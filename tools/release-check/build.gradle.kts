import kotlinx.validation.api.dump
import kotlinx.validation.api.filterOutNonPublic
import kotlinx.validation.api.loadApiFromJvmClasses
import java.util.jar.JarFile

buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
        classpath("org.jetbrains.kotlinx:binary-compatibility-validator:0.18.2")
        // Reads the metadata of the Kotlin version that builds the library.
        classpath("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.21")
    }
}

plugins {
    id("com.android.library") version "9.5.3" apply false
    id("com.android.application") version "9.5.3" apply false
}

val library = "io.github.lindevhard:media3-usershader"
val baseline = providers.gradleProperty("baseline").get()
val candidate = providers.gradleProperty("candidate").get()
val staging = rootDir.resolve("../../build/staging")

/** The published release comes from Central and the candidate only from the staging folder. */
fun Project.libraryFrom(staged: Boolean) = repositories {
    if (staged) {
        exclusiveContent {
            forRepository { maven(staging) }
            filter { includeGroup("io.github.lindevhard") }
        }
    }
    google()
    mavenCentral()
}

project(":old-client") { libraryFrom(staged = false) }
project(":old-client-0.4.1") { libraryFrom(staged = false) }
project(":new-client") { libraryFrom(staged = true) }
project(":runner") { libraryFrom(staged = true) }
project(":translator-client") { libraryFrom(staged = true) }
libraryFrom(staged = false)

val published = configurations.create("published") { isTransitive = false }
dependencies { add(published.name, "$library:$baseline@aar") }

/**
 * Every declaration that a client can link to must still exist with the same JVM signature. A new value of an
 * existing enum passes that test but breaks a `when` without `else`, so it needs a minor version and a migration note.
 */
tasks.register("compareApi") {
    group = "verification"
    val old = published.elements
    val new = staging.resolve("io/github/lindevhard/media3-usershader/$candidate/media3-usershader-$candidate.aar")
    val out = layout.buildDirectory.dir("api")
    val guide = rootDir.resolve("../../docs/migration.md")
    inputs.files(new, guide)
    outputs.dir(out)
    outputs.upToDateWhen { false }
    doLast {
        val folder = out.get().asFile.apply { mkdirs() }
        fun signatures(aar: File, name: String): File {
            val jar = folder.resolve("$name.jar")
            zipTree(aar).matching { include("classes.jar") }.singleFile.copyTo(jar, overwrite = true)
            return folder.resolve("$name.api").also { file ->
                file.printWriter().use { JarFile(jar).loadApiFromJvmClasses().filterOutNonPublic().dump(it) }
            }
        }
        /** Members keyed by their class, since a member line alone does not name it. */
        fun members(api: File): Set<String> {
            var owner = ""
            return api.readLines().filter { it.isNotBlank() && it != "}" }.map { line ->
                if (line.startsWith("\t")) "$owner: ${line.trim()}" else line.removeSuffix(" {").also { owner = it.substringBefore(" :") }
            }.toSet()
        }
        val before = members(signatures(old.get().single().asFile, "baseline"))
        val after = members(signatures(new, "candidate"))
        // Opening a final class breaks no client. Its members keep their own modifiers.
        val removed = (before - after).filterNot { it.replaceFirst(" final class ", " class ") in after }
        val added = after - before
        println("${before.size} public declarations in $baseline, ${after.size} in $candidate")
        added.sorted().forEach { println("+ $it") }
        removed.sorted().forEach { println("- $it") }
        check(removed.isEmpty()) { "${removed.size} public declarations of $baseline changed or disappeared" }

        val constant = Regex("public final class (\\S+): public static final field (\\w+) L(\\S+);")
        val enums = before.filter { it.endsWith(" : java/lang/Enum") }.map { it.substringBefore(" :").substringAfterLast(' ') }.toSet()
        val values = added.mapNotNull { constant.matchEntire(it)?.destructured }
            .filter { (owner, _, type) -> owner == type && owner in enums }
            .map { (owner, name) -> "${owner.substringAfterLast('/').replace('$', '.')}.$name" }
            .sorted()
        if (values.isNotEmpty()) {
            println("New values of existing enums: ${values.joinToString()}")
            fun minor(version: String) = version.split('.').take(2)
            check(minor(baseline) != minor(candidate)) { "New enum values need a new minor version, not $candidate: $values" }
            val missing = values.filterNot { "`$it`" in guide.readText() }
            check(missing.isEmpty()) { "docs/migration.md does not name these new enum values: $missing" }
        }
    }
}

tasks.register("releaseCheck") {
    group = "verification"
    description = "Everything that needs no device."
    dependsOn(
        "compareApi", ":new-client:assembleRelease", ":runner:assembleDebug", ":runner:assembleDebugAndroidTest",
        ":translator-client:assembleRelease",
    )
}
