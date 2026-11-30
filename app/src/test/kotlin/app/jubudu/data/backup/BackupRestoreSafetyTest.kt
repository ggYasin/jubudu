package app.jubudu.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.RuleEntity
import app.jubudu.data.rules.RuleSources
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream

/** The old full-JSON export. Its replace-everything restore was removed (restore only adds); see XmlBackupRestorerTest. */
@RunWith(RobolectricTestRunner::class)
class BackupRestoreSafetyTest {
    private lateinit var db: JubuduDatabase
    private lateinit var manager: BackupManager
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        manager = BackupManager(db, json)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun builtinRule(id: String = "generic-otp") =
        RuleEntity(
            id = id,
            name = "Builtin",
            priority = 100,
            matchJson = "{}",
            actionJson = "{}",
            isUserDefined = false,
            source = RuleSources.BUILTIN,
            createdAt = 0L,
        )

    @Test
    fun `export contains only user rules`() =
        runBlocking {
            db.ruleDao().insert(builtinRule())
            db.ruleDao().insert(
                builtinRule("mine").copy(source = RuleSources.USER, isUserDefined = true, name = "Mine"),
            )

            val out = ByteArrayOutputStream()
            manager.exportTo(out)
            val text = out.toString()

            assertThat(text).contains("Mine")
            assertThat(text).doesNotContain("generic-otp")
        }
}
