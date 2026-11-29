package app.jubudu.data.iranrules

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.backup.IranOverlayBackup
import app.jubudu.data.backup.RoomIranOverlayBackupStore
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.rules.RulesRevision
import app.jubudu.domain.iranrules.IranPackAsset
import app.jubudu.domain.iranrules.IranPackTestSupport
import app.jubudu.domain.iranrules.OverlayRow
import app.jubudu.domain.iranrules.PackOutcome
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The overlay repository, the loader's revision handling and the backup section on an in-memory database. */
@RunWith(RobolectricTestRunner::class)
class IranOverlayRepositoryTest {
    private lateinit var db: JubuduDatabase
    private val revision = RulesRevision()
    private lateinit var repo: IranOverlayRepository
    private val assetText = IranPackTestSupport.repoFile("app/src/main/assets/rules/iran/pack.json").readText()

    private class MemoryFingerprints(
        var value: String? = null,
    ) : PackFingerprintStore {
        override suspend fun get() = value

        override suspend fun set(fingerprint: String) {
            value = fingerprint
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, JubuduDatabase::class.java).allowMainThreadQueries().build()
        repo = IranOverlayRepository(db, revision, clock = { 42L })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun loader(
        fingerprints: PackFingerprintStore? = null,
        text: String = assetText,
    ) = IranPackLoader(readAsset = { text }, overlay = repo, rulesRevision = revision, fingerprints = fingerprints)

    private fun run(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    @Test
    fun editsAreAppliedAndEveryWriteRebuildsTheSnapshot() =
        run {
            val loader = loader()
            val p0 = loader.get()
            assertThat(loader.get()).isSameInstanceAs(p0)
            val first = p0.family("marketing")!!.phrases[0]
            repo.disablePhrase("marketing", first.id, first.text)
            val p1 = loader.get()
            assertThat(p1).isNotSameInstanceAs(p0)
            assertThat(p1.family("marketing")!!.phrases.map { it.id }).doesNotContain(first.id)
            val id = repo.addPhrase("marketing", "Brand New Offer", PackOutcome.PROMO)!!
            assertThat(repo.addPhrase("marketing", "brand new offer")).isEqualTo(id)
            assertThat(repo.addPhrase("marketing", "   ")).isNull()
            repo.setFamilySwitch("political", false, PackOutcome.PROMO)
            val p2 = loader.get()
            assertThat(p2.family("marketing")!!.phrases.count { it.userAdded }).isEqualTo(1)
            assertThat(p2.family("political")!!.enabled).isFalse()
            repo.restorePhrase("marketing", first.id)
            repo.resetFamily("political")
            val p3 = loader.get()
            assertThat(p3.family("marketing")!!.phrases.map { it.id }).contains(first.id)
            assertThat(p3.family("political")!!.enabled).isTrue()
            assertThat(db.iranOverlayDao().allRows()).hasSize(1)
        }

    @Test
    fun aPackUpdateKeepsEditsDropsVanishedTargetsAndReportsThem() =
        run {
            val asset = IranPackAsset.parse(assetText)
            val marketing = asset.families.first { it.name == "marketing" }
            val keep = marketing.phrases[0]
            val vanish = marketing.phrases[1]
            repo.disablePhrase("marketing", keep.id, keep.text)
            repo.disablePhrase("marketing", vanish.id, vanish.text)
            repo.setFamilySwitch("vas", false)
            repo.setFamilySwitch("old-family", false)
            // The new pack removes one phrase and one family switch target, and bumps the revision.
            val updated =
                asset.copy(
                    fingerprint = "e".repeat(64),
                    families =
                        asset.families.map { f ->
                            if (f.name ==
                                "marketing"
                            ) {
                                f.copy(phrases = f.phrases.filter { it.id != vanish.id })
                            } else {
                                f
                            }
                        },
                )
            val text = Json.encodeToString(IranPackAsset.serializer(), updated)
            val pack = loader(text = text).get()
            assertThat(pack.overlayReport.dropped.map { it.phraseId }).containsExactly(vanish.id)
            assertThat(pack.overlayReport.droppedSwitches).containsExactly("old-family")
            assertThat(pack.family("marketing")!!.phrases.map { it.id }).doesNotContain(keep.id)
            assertThat(pack.family("vas")!!.enabled).isFalse()
            // The dropped rows are gone from the tables after the load.
            assertThat(db.iranOverlayDao().allRows().map { it.phraseId }).containsExactly(keep.id)
            assertThat(db.iranOverlayDao().allSwitches().map { it.family }).containsExactly("vas")
        }

    @Test
    fun theRevisionFlagIsRaisedByANewPackFingerprintOnly() =
        run {
            val store = MemoryFingerprints()
            val first = loader(store)
            first.get()
            assertThat(first.resortNeeded.value).isFalse()
            assertThat(store.value).isEqualTo(IranPackAsset.parse(assetText).fingerprint)
            val sameAgain = loader(store)
            sameAgain.get()
            assertThat(sameAgain.resortNeeded.value).isFalse()
            val newer =
                loader(
                    store,
                    Json.encodeToString(IranPackAsset.serializer(), IranPackAsset.parse(assetText).copy(fingerprint = "a".repeat(64))),
                )
            newer.get()
            assertThat(newer.resortNeeded.value).isTrue()
            newer.markResorted()
            assertThat(newer.resortNeeded.value).isFalse()
            assertThat(store.value).isEqualTo("a".repeat(64))
        }

    @Test
    fun theAssetIsParsedOnceAndBrandIdsUseTheNormalizer() =
        run {
            var reads = 0
            val loader =
                IranPackLoader(readAsset = {
                    reads++
                    assetText
                }, overlay = repo, rulesRevision = revision)
            loader.get()
            repo.setFamilySwitch("vas", false)
            loader.get()
            revision.bump()
            loader.get()
            assertThat(reads).isEqualTo(1)
            assertThat(loader.get().brandForSenderId(SenderNormalizer.normalize("bank shahr", null))).isNotNull()
        }

    @Test
    fun backupRoundTripCarriesRowsAndSwitches() =
        run {
            repo.disablePhrase("marketing", "marketing:11111111", "shipped text")
            repo.addPhrase("marketing", "user phrase", PackOutcome.SPAM)
            repo.setPhraseOutcome("vas", "vas:22222222", "vas text", PackOutcome.OK)
            repo.setFamilySwitch("political", false, PackOutcome.PROMO)
            val store = RoomIranOverlayBackupStore(repo)
            val json = Json { ignoreUnknownKeys = true }
            val text = json.encodeToString(IranOverlayBackup.serializer(), store.export())
            val before = repo.load()
            // Wipe, then restore from the text.
            db.iranOverlayDao().deleteRowsOfFamily("marketing")
            db.iranOverlayDao().deleteRowsOfFamily("vas")
            db.iranOverlayDao().deleteSwitch("political")
            assertThat(repo.load().rows).isEmpty()
            val restored = store.restore(json.decodeFromString(IranOverlayBackup.serializer(), text))
            assertThat(restored).isEqualTo(4)
            val after = repo.load()
            assertThat(after).isEqualTo(before)
            assertThat(
                after.rows.map { it.action },
            ).containsExactly(OverlayRow.ACTION_ADD, OverlayRow.ACTION_DISABLE, OverlayRow.ACTION_OUTCOME)
            // A second restore changes nothing (idempotent) and a row of an unknown action is ignored.
            store.restore(json.decodeFromString(IranOverlayBackup.serializer(), text))
            assertThat(repo.load()).isEqualTo(before)
            assertThat(IranOverlayBackup(listOf(IranOverlayBackup.Row("a", "b", "c", "FROBNICATE"))).toOverlay().rows).isEmpty()
        }
}
