package com.ampairs.architecture

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Checks the source of every module against the rules in `.claude/rules.md`. Violations that existed when
 * a rule was introduced are counted per file in `known-violations.txt`. See `docs/architecture-rules.md`.
 */
class ArchitectureRulesTest {

    private val root = File("..").canonicalFile
    private val knownFile = File("src/desktopTest/resources/architecture/known-violations.txt")

    @Test
    fun `no module breaks a rule in a new place`() {
        val actual = violations(sourcesOf(root))
        if (System.getProperty("updateArchRules") != null) knownFile.writeText(format(shrink(parse(knownFile), actual)))
        val known = parse(knownFile)

        assertEquals(RULES.map { it.name }.toSet(), known.keys, "Record a new rule with -PupdateArchRules, see docs/architecture-rules.md")
        val new = RULES.flatMap { rule ->
            actual.getValue(rule.name).filter { (path, lines) -> lines.size > (known.getValue(rule.name)[path] ?: 0) }.map { (path, lines) ->
                "${rule.name}: ${rule.advice}\n  $path (allowed: ${known.getValue(rule.name)[path] ?: 0})\n    ${lines.joinToString("\n    ")}"
            }
        }
        assertTrue(new.isEmpty(), "Change the code, not the list (docs/architecture-rules.md).\n${new.joinToString("\n")}")

        assertEquals(format(known), format(shrink(known, actual)), "Fixed violations: refresh the list with -PupdateArchRules")
    }

    @Test
    fun `each rule finds its violation and ignores comments`() {
        val examples = mapOf(
            "platform-import" to ("feature/x/src/commonMain/kotlin/X.kt" to "import java.util.Date"),
            "jvm-only-call" to ("feature/x/src/commonMain/kotlin/X.kt" to "val now = System.currentTimeMillis()"),
            "print" to ("feature/x/src/commonMain/kotlin/X.kt" to "println(\"x\")"),
            "ios-io-dispatcher" to ("feature/x/src/iosMain/kotlin/X.kt" to "withContext(Dispatchers.IO) {}"),
            "graph-in-ui" to ("feature/x/src/commonMain/kotlin/X.kt" to "val graph = LocalAppGraph.current"),
            "feature-database" to ("feature/x/src/commonMain/kotlin/X.kt" to "@Database(entities = [A::class])"),
            "destructive-migration" to ("data/database/src/commonMain/kotlin/X.kt" to ".fallbackToDestructiveMigration(true)"),
            "second-datastore" to ("feature/x/src/commonMain/kotlin/X.kt" to "PreferenceDataStoreFactory.create {}"),
            "hardcoded-currency" to ("feature/x/src/commonMain/kotlin/X.kt" to "val price = \"₹5\""),
            "hardcoded-text" to ("feature/x/src/commonMain/kotlin/X.kt" to "Text(text = \"Save\")"),
            "collect-without-lifecycle" to ("feature/x/src/commonMain/kotlin/X.kt" to "val s by vm.state.collectAsState()"),
            "repository-calls-api" to ("feature/x/src/commonMain/kotlin/XRepository.kt" to "    private val api: XApi,"),
            "viewmodel-syncs" to ("feature/x/src/commonMain/kotlin/XViewModel.kt" to "repository.syncAll()"),
            "hardcoded-url" to ("feature/x/src/commonMain/kotlin/XApiImpl.kt" to "client.get(\"https://example.com\")"),
            "feature-depends-on-feature" to ("feature/x/build.gradle.kts" to "implementation(projects.feature.invoice)"),
            "hardcoded-version" to ("feature/x/build.gradle.kts" to "implementation(\"io.ktor:ktor-core:3.0.0\")"),
        )
        assertEquals(RULES.map { it.name }.toSet(), examples.keys)

        for ((rule, example) in examples) {
            val (path, line) = example
            assertEquals(setOf(rule), violations(mapOf(path to line)).filterValues { it.isNotEmpty() }.keys, line)
            val commented = "// $line\n/* $line */\n/**\n * $line\n */\n"
            assertTrue(violations(mapOf(path to commented)).values.all { it.isEmpty() }, "in a comment: $line")
        }
    }
}

/** [pattern] must not occur in a file whose path from the project root matches [files]. */
private class Rule(val name: String, val advice: String, val files: Regex, val pattern: Regex)

private const val COMMON = """.+/src/commonMain/.+\.kt"""
private const val APP_CODE = """.+/src/\w*(Main|main)/.+\.kt"""

private val RULES = listOf(
    rule("platform-import", "commonMain also compiles for iOS", COMMON, """^import (java|javax|android)\."""),
    rule("jvm-only-call", "commonMain also compiles for iOS", COMMON, """\bSystem\.(currentTimeMillis|getProperty|out)\b|\bString\.format\(|"\.format\("""),
    rule("print", "log with Kermit or the feature's logger", APP_CODE, """\bprintln\(|\.printStackTrace\(|\bLog\.[vdiwe]\("""),
    rule("ios-io-dispatcher", "use Dispatchers.Default in iosMain", """.+/src/iosMain/.+\.kt""", """\bDispatchers\.IO\b"""),
    rule("graph-in-ui", "get dependencies through a ViewModel", COMMON, """\bLocalAppGraph\.current\b"""),
    rule("feature-database", "tables belong in :data:database", """feature/.+\.kt""", """@Database\("""),
    rule("destructive-migration", "it wipes the user's data; write a migration", APP_CODE, """\bfallbackToDestructiveMigration"""),
    rule("second-datastore", "reuse the DataStore from :data:common", """(?!data/common/).+/src/\w*(Main|main)/.+\.kt""", """\bPreferenceDataStoreFactory\."""),
    rule("hardcoded-currency", "use formatMoney(amount, LocalAppLocale.current)", """(?!data/common/).+/src/commonMain/.+\.kt""", """₹|\.toInr\(|\.asRupee\("""),
    rule("hardcoded-text", "use stringResource(Res.string.…)", COMMON, """\bText\(\s*(text = )?"[^"$]*[A-Za-z]"""),
    rule("collect-without-lifecycle", "use collectAsStateWithLifecycle()", COMMON, """\.collectAsState\("""),
    rule("repository-calls-api", "network traffic belongs in the SyncDelegate", """feature/.+Repository(Impl)?\.kt""", """\bva[lr] \w+: \w+Api\b"""),
    rule("viewmodel-syncs", "emit a SyncEvent instead", """feature/.+ViewModel\.kt""", """[rR]epository\.(sync|fullSync|pull)\w*\("""),
    rule("hardcoded-url", "use ApiUrlBuilder", """feature/.+/src/commonMain/.+Api(Impl)?\.kt""", """"https?://"""),
    rule("feature-depends-on-feature", "depend on its -api module", """feature/[^/]+/build\.gradle\.kts""", """projects\.feature\.\w+(?<!Api)\)"""),
    rule("hardcoded-version", "add it to gradle/libs.versions.toml", """.+/build\.gradle\.kts""", """"[\w.-]+:[\w.-]+:\d"""),
)

private fun rule(name: String, advice: String, files: String, pattern: String) = Rule(name, advice, Regex(files), Regex(pattern))

/** Offending lines per rule and file. */
private fun violations(sources: Map<String, String>): Map<String, Map<String, List<String>>> {
    val code = sources.mapValues { (_, text) -> withoutComments(text).lines() }
    return RULES.associate { rule ->
        rule.name to code.filterKeys(rule.files::matches)
            .mapValues { (_, lines) -> lines.filter(rule.pattern::containsMatchIn).map(String::trim) }
            .filterValues { it.isNotEmpty() }
    }
}

private val COMMENT_OR_STRING = Regex("""/\*[\s\S]*?\*/|//[^\n]*|"(\\.|[^"\\\n])*"""")

private fun withoutComments(text: String) = COMMENT_OR_STRING.replace(text) { if (it.value.startsWith("/")) "" else it.value }

private val SKIPPED_DIRECTORIES = setOf("build", "kotlin-disabled", "node_modules", "Pods")

private fun sourcesOf(root: File): Map<String, String> = root.walkTopDown()
    .onEnter { it == root || !it.name.startsWith(".") && it.name !in SKIPPED_DIRECTORIES }
    .filter { it.extension == "kt" || it.name == "build.gradle.kts" }
    .associate { it.relativeTo(root).invariantSeparatorsPath to it.readText() }

private typealias Known = Map<String, Map<String, Int>>

/** Never above what is known already, except for a rule that is not in the list yet. */
private fun shrink(known: Known, actual: Map<String, Map<String, List<String>>>): Known = actual.mapValues { (rule, files) ->
    val counts = files.mapValues { it.value.size }
    val before = known[rule] ?: return@mapValues counts
    before.mapNotNull { (path, count) -> minOf(count, counts[path] ?: 0).takeIf { it > 0 }?.let { path to it } }.toMap()
}

private fun format(known: Known) = known.entries.joinToString("\n") { (rule, files) ->
    (listOf("[$rule]") + files.toSortedMap().map { (path, count) -> "$count $path" }).joinToString("\n", postfix = "\n")
}

private fun parse(file: File): Known {
    val known = mutableMapOf<String, MutableMap<String, Int>>()
    if (file.exists()) file.readLines().filter { it.isNotBlank() }.forEach { line ->
        if (line.startsWith("[")) known[line.trim('[', ']')] = mutableMapOf()
        else known.values.last()[line.substringAfter(' ')] = line.substringBefore(' ').toInt()
    }
    return known
}
