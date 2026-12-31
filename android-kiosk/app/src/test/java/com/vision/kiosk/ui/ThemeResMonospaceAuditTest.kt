package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Statik kaynak kodu denetimi:
 * `applyMonospaceRecursive` yardımcısının yalnızca `ThemeRes` içinde tanımlı olduğunu,
 * tema kontrolünün görünüm ağacı başına bir kez `applyMonospaceIfNeeded` içinde yapıldığını
 * ve arayüz sınıflarının bu ortak yardımcıyı kullandığını doğrular.
 */
class ThemeResMonospaceAuditTest {

    private fun javaSrcDir(): File {
        val candidates = listOf(
            File("src/main/java"),
            File("app/src/main/java")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Android java source directory not found from ${File(".").absolutePath}")
    }

    @Test
    fun applyMonospaceRecursiveIsDeclaredOnlyInThemeRes() {
        val declarationRegex = Regex("""\bfun\s+applyMonospaceRecursive\s*\(""")
        val matchingFiles = javaSrcDir()
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { declarationRegex.containsMatchIn(it.readText()) }
            .map { it.relativeTo(javaSrcDir()).path.replace('\\', '/') }
            .sorted()
            .toList()

        assertEquals(
            "applyMonospaceRecursive should only be declared in ThemeRes.kt",
            listOf("com/vision/kiosk/ui/ThemeRes.kt"),
            matchingFiles
        )
    }

    @Test
    fun themeResChecksVisionIsMonospaceOnceBeforeRecursing() {
        val themeResFile = File(javaSrcDir(), "com/vision/kiosk/ui/ThemeRes.kt")
        val source = themeResFile.readText()

        assertTrue(
            "ThemeRes should define applyMonospaceIfNeeded(context: Context, view: View)",
            Regex("""fun\s+applyMonospaceIfNeeded\s*\(\s*context:\s*Context\s*,\s*view:\s*View\s*\)""").containsMatchIn(source)
        )
        assertTrue(
            "ThemeRes should define applyMonospaceRecursive(view: View)",
            Regex("""fun\s+applyMonospaceRecursive\s*\(\s*view:\s*View\s*\)""").containsMatchIn(source)
        )

        val recursiveStart = source.indexOf("fun applyMonospaceRecursive")
        assertTrue("applyMonospaceRecursive body not found", recursiveStart >= 0)
        val recursiveBody = source.substring(recursiveStart)
        assertFalse(
            "applyMonospaceRecursive must not re-resolve visionIsMonospace on every recursive step",
            recursiveBody.contains("visionIsMonospace")
        )
    }

    @Test
    fun uiCallersDelegateToApplyMonospaceIfNeeded() {
        val callers = listOf(
            "com/vision/kiosk/MainActivity.kt",
            "com/vision/kiosk/SettingsActivity.kt",
            "com/vision/kiosk/ui/controllers/AiTabController.kt"
        )
        for (relativePath in callers) {
            val content = File(javaSrcDir(), relativePath).readText()
            assertTrue(
                "$relativePath should call applyMonospaceIfNeeded",
                content.contains("applyMonospaceIfNeeded(")
            )
            assertFalse(
                "$relativePath should not declare or call applyMonospaceRecursive directly",
                content.contains("applyMonospaceRecursive(")
            )
        }
    }
}
