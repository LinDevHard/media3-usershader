import kotlinx.validation.api.dump
import kotlinx.validation.api.filterOutNonPublic
import kotlinx.validation.api.loadApiFromJvmClasses
import java.util.jar.JarFile
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Opcodes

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

/** Every published artifact and the release that it first came with. Add a new one here, or nothing checks its API. */
val artifacts = mapOf(
    "media3-usershader" to "0.1.2",
    "media3-usershader-translator" to "0.4.0",
    "media3-usershader-exoplayer" to "0.5.0",
)

fun parts(version: String) = version.split('.').map { it.toInt() }
fun isBefore(version: String, other: String) =
    compareValuesBy(parts(version), parts(other), { it[0] }, { it[1] }, { it[2] }) < 0

val published = artifacts.filterValues { !isBefore(baseline, it) }.keys.associateWith { name ->
    configurations.create("published-$name") { isTransitive = false }.also {
        dependencies.add(it.name, "io.github.lindevhard:$name:$baseline@aar")
    }.elements
}

/** Subtypes of the sealed types in [jar], by type. Clients cannot implement these. */
fun sealedTypes(jar: File): Map<String, Set<String>> {
    val types = mutableMapOf<String, MutableSet<String>>()
    JarFile(jar).use { file ->
        for (entry in file.entries().asSequence().filter { it.name.endsWith(".class") }) {
            val reader = ClassReader(file.getInputStream(entry).use { it.readBytes() })
            reader.accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitPermittedSubclass(subclass: String) {
                    types.getOrPut(reader.className) { mutableSetOf() } += subclass
                }
            }, ClassReader.SKIP_CODE)
        }
    }
    return types
}

/** What breaks a client between two versions of one artifact. Prints everything that changed. */
fun breaks(name: String, old: File, new: File, folder: File, guide: String): List<String> {
    fun jar(aar: File, side: String) = folder.resolve("$name-$side.jar").also { jar ->
        zipTree(aar).matching { include("classes.jar") }.singleFile.copyTo(jar, overwrite = true)
    }
    /** Members keyed by their class, since a member line alone does not name it. */
    fun members(jar: File): Set<String> {
        val api = folder.resolve("${jar.nameWithoutExtension}.api")
        api.printWriter().use { out -> JarFile(jar).use { it.loadApiFromJvmClasses().filterOutNonPublic().dump(out) } }
        var owner = ""
        return api.readLines().filter { it.isNotBlank() && it != "}" }.map { line ->
            if (line.startsWith("\t")) "$owner: ${line.trim()}" else line.removeSuffix(" {").also { owner = it.substringBefore(" :") }
        }.toSet()
    }
    val oldJar = jar(old, "baseline")
    val newJar = jar(new, "candidate")
    val before = members(oldJar)
    val after = members(newJar)
    // Opening a final class breaks no client. Its members keep their own modifiers.
    val removed = (before - after).filterNot { it.replaceFirst(" final class ", " class ") in after }
    val added = after - before
    println("$name: ${before.size} public declarations in $baseline, ${after.size} in $candidate")
    added.sorted().forEach { println("+ $it") }
    removed.sorted().forEach { println("- $it") }
    val problems = removed.sorted().map { "changed or disappeared: $it" }.toMutableList()

    fun type(owner: String) = owner.substringAfterLast(' ')
    fun short(type: String) = type.substringAfterLast('/').replace('$', '.')
    val owners = before.map { it.substringBefore(": ").substringBefore(" :") }.toSet()
    val sealed = sealedTypes(newJar)
    // A class that an app compiled against the baseline does not have the new method.
    problems += added.filter { ": public abstract " in it || ": protected abstract " in it }
        .filter { line -> line.substringBefore(": ").let { it in owners && type(it) !in sealed } }
        .map { "apps that implement the type lack this new abstract member: $it" }
    val sealedBefore = sealedTypes(oldJar)
    problems += sealedBefore.flatMap { (parent, subtypes) ->
        // A type that apps cannot name cannot be in their `when`.
        if (owners.none { type(it) == parent }) emptyList() else (sealed[parent].orEmpty() - subtypes).map {
            "a `when` over the sealed type ${short(parent)} does not know its new subtype ${short(it)}"
        }
    }

    val constant = Regex("public final class (\\S+): public static final field (\\w+) L(\\S+);")
    val enums = before.filter { it.endsWith(" : java/lang/Enum") }.map { type(it.substringBefore(" :")) }.toSet()
    val values = added.mapNotNull { constant.matchEntire(it)?.destructured }
        .filter { (owner, _, type) -> owner == type && owner in enums }
        .map { (owner, value) -> "${short(owner)}.$value" }
        .sorted()
    if (values.isNotEmpty()) {
        println("New values of existing enums: ${values.joinToString()}")
        if (parts(baseline).take(2) == parts(candidate).take(2)) {
            problems += "new enum values need a new minor version, not $candidate: $values"
        }
        val missing = values.filterNot { "`$it`" in guide }
        if (missing.isNotEmpty()) problems += "docs/migration.md does not name these new enum values: $missing"
    }
    return problems
}

/**
 * Every declaration that a client can link to must still exist with the same JVM signature. A new value of an
 * existing enum passes that test but breaks a `when` without `else`, so it needs a minor version and a migration note.
 */
tasks.register("compareApi") {
    group = "verification"
    val group = staging.resolve("io/github/lindevhard")
    val out = layout.buildDirectory.dir("api")
    val guide = rootDir.resolve("../../docs/migration.md")
    outputs.upToDateWhen { false }
    doLast {
        val unknown = group.listFiles().orEmpty().filter { it.resolve(candidate).isDirectory }.map { it.name } - artifacts.keys
        check(unknown.isEmpty()) { "Add these artifacts to the list in tools/release-check/build.gradle.kts: $unknown" }
        val folder = out.get().asFile.apply { deleteRecursively(); mkdirs() }
        val problems = artifacts.keys.flatMap { name ->
            val new = group.resolve("$name/$candidate/$name-$candidate.aar")
            check(new.isFile) { "$name $candidate is not staged" }
            val old = published[name]
            if (old == null) {
                println("$name: not in $baseline yet, nothing to compare")
                emptyList()
            } else {
                breaks(name, old.get().single().asFile, new, folder, guide.readText()).map { "$name: $it" }
            }
        }
        check(problems.isEmpty()) { "$candidate breaks apps that use $baseline:\n" + problems.joinToString("\n") }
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
