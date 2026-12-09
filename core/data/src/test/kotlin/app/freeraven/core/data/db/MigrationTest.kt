package app.freeraven.core.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** An installed 0.3.0 (schema v1) must upgrade without losing data. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class MigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation,
        instrumentation.targetContext.getDatabasePath("migration-test.db"),
        AndroidSQLiteDriver(),
        FreeRavenDatabase::class,
    )

    @Test fun v1ToV2KeepsDataAndAddsPhotos() {
        helper.createDatabase(1).apply {
            execSQL("INSERT INTO rules (id, kind, text, scope, enabled, enforcedJson, createdAt, updatedAt) " +
                "VALUES ('r1', 'GUARDRAIL', 'Never call anyone after 10 pm', 'all', 1, NULL, 1, 1)")
            close()
        }
        val db = helper.runMigrationsAndValidate(2)
        db.prepare("SELECT text FROM rules WHERE id = 'r1'").use {
            it.step()
            assertEquals("Never call anyone after 10 pm", it.getText(0))
        }
        db.prepare("SELECT COUNT(*) FROM photos").use {
            it.step()
            assertEquals(0L, it.getLong(0))
        }
        db.close()
    }
}
