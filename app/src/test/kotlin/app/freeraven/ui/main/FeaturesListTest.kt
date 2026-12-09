package app.freeraven.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * Keeps Settings → Features in step with the app: every Settings screen must be reachable from the list.
 * A new screen without a Features row fails this test; add the row in FeaturesScreen.kt.
 */
class FeaturesListTest {
    /** Screens covered by another row, or not features themselves. */
    private val EXEMPT = setOf(
        Routes.FEATURES,     // this screen
        Routes.CRASH,        // part of "Logs and crash reports"
        Routes.ENGINE_TEST,  // developer check of the model engine
    )

    private val settingsRoutes: Set<String> = Routes::class.java.declaredFields
        .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
        .map { it.isAccessible = true; it.get(null) as String }
        .filter { it.startsWith("settings/") }
        .toSet()

    @Test fun everySettingsScreenIsInTheFeaturesList() {
        val linked = FEATURES.flatMap { it.second }.mapNotNull { it.go }.toSet()
        val missing = settingsRoutes - EXEMPT - linked
        assertEquals("Settings screens missing from Settings → Features", emptySet<String>(), missing)
    }

    @Test fun everyRowSaysWhatAndWhere() {
        FEATURES.flatMap { it.second }.forEach { f ->
            assertTrue(f.title, f.what.isNotBlank() && f.where.isNotBlank())
        }
        val titles = FEATURES.flatMap { it.second }.map { it.title }
        assertEquals("duplicate feature titles", titles.size, titles.toSet().size)
    }
}
