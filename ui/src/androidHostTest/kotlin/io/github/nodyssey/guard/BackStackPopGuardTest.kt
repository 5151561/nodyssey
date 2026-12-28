package io.github.nodyssey.guard

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Every exit callback in `*Entries.kt` goes through `StackEntryScope.pop(key)` rather than mutating
 * `backStack` directly.
 *
 * Raw `backStack.removeLastOrNull()` cannot tell whether the screen whose callback fired is still
 * active or whether the root entry is all that remains, which caused issue #163 (`NavDisplay entries
 * cannot be empty` on a double tap of the back arrow).
 */
class BackStackPopGuardTest {
    @Test
    fun `no entry file mutates backStack removal directly`() {
        val root = repositoryRoot()
        val entryFiles =
            productionSources(File(root, "ui"))
                .filter { it.name.endsWith("Entries.kt") }
        assertTrue("expected at least 7 *Entries.kt files, found ${entryFiles.size}", entryFiles.size >= 7)

        val pattern = Regex("""backStack\.(removeLastOrNull|removeLast|removeAt|clear)\s*\(""")
        val offenders = mutableListOf<String>()

        for (file in entryFiles) {
            val source = codeOnly(file.readText())
            val path = file.relativeTo(root).invariantSeparatorsPath
            for (match in pattern.findAll(source)) {
                val line = source.take(match.range.first).count { it == '\n' } + 1
                offenders += "$path:$line  ${match.value.trimEnd('(')}"
            }
        }

        if (offenders.isNotEmpty()) {
            fail(
                buildString {
                    appendLine("These *Entries.kt files pop from backStack directly instead of calling pop(key):")
                    appendLine()
                    offenders.sorted().forEach { appendLine("  $it") }
                },
            )
        }
    }
}
