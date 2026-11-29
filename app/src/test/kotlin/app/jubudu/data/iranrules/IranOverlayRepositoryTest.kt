package app.jubudu.data.iranrules

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.backup.IranOverlayBackup
import app.jubudu.data.backup.IranOverlayRestore
import app.jubudu.data.backup.RoomIranOverlayBackupStore
import app.jubudu.data.db.FamilySwitchEntity
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.RuleOverlayEntity
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.rules.RulesRevision
import app.jubudu.domain.iranrules.DroppedOverlay
import app.jubudu.domain.iranrules.IranPackAsset
import app.jubudu.domain.iranrules.IranPackTestSupport
import app.jubudu.domain.iranrules.OverlayRow
import app.jubudu.domain.iranrules.PackOutcome
import app.jubudu.domain.iranrules.PhraseError
import app.jubudu.domain.iranrules.Rejection
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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

    private suspend fun fam(
        name: String,
        loader: IranPackLoader = loader(),
    ) = loader.get().family(name)!!

    @Test
    fun editsAreAppliedAndEveryWriteRebuildsTheSnapshot() =
        run {
            val loader = loader()
            val p0 = loader.get()
            assertThat(loader.get()).isSameInstanceAs(p0)
            val marketing = p0.family("marketing")!!
            val first = marketing.phrases[0]
            repo.disablePhrase(marketing, first.id, first.text)
            val p1 = loader.get()
            assertThat(p1).isNotSameInstanceAs(p0)
            assertThat(p1.family("marketing")!!.phrases.map { it.id }).doesNotContain(first.id)
            val id = repo.addPhrase(marketing, "Brand New Offer", PackOutcome.PROMO)
            assertThat(repo.addPhrase(marketing, "brand new offer")).isEqualTo(id)
            val political = p0.family("political")!!
            repo.setFamilySwitch(political, false, PackOutcome.PROMO)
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
    fun theRepositoryRejectsWhatSpec51Forbids() =
        run {
            val pack = loader().get()
            val bank = pack.family("bank")!!
            val code = pack.family("code")!!
            val marketing = pack.family("marketing")!!
            val vas = pack.family("vas")!!
            val p = bank.phrases[0]

            fun rejection(block: suspend () -> Unit): Rejection? =
                runCatching { runBlocking { block() } }.exceptionOrNull().let { (it as? IranOverlayRejected)?.rejection }
            assertThat(rejection { repo.disablePhrase(bank, p.id, p.text) }).isEqualTo(Rejection.PROTECT_CLASS)
            assertThat(rejection { repo.setPhraseOutcome(bank, p.id, p.text, PackOutcome.SPAM) }).isEqualTo(Rejection.PROTECT_CLASS)
            assertThat(rejection { repo.setFamilySwitch(bank, false) }).isEqualTo(Rejection.PROTECT_CLASS)
            assertThat(rejection { repo.setFamilySwitch(code, false) }).isEqualTo(Rejection.PROTECT_CLASS)
            assertThat(rejection { repo.addPhrase(code, "some code word") }).isEqualTo(Rejection.NO_PHRASE_LIST)
            assertThat(rejection { repo.setFamilySwitch(vas, true, PackOutcome.OK) }).isEqualTo(Rejection.OUTCOME_NOT_ALLOWED)
            assertThat(
                rejection { repo.setPhraseOutcome(vas, vas.phrases[0].id, "t", PackOutcome.OK) },
            ).isEqualTo(Rejection.OUTCOME_NOT_ALLOWED)
            assertThat(rejection { repo.addPhrase(marketing, "x{gap}{gap}y") }).isEqualTo(Rejection.INVALID_PHRASE)
            val e = runCatching { runBlocking { repo.addPhrase(marketing, "a") } }.exceptionOrNull() as IranOverlayRejected
            assertThat(e.phraseError).isEqualTo(PhraseError.TOO_SHORT_LITERAL)
            // Added phrases are allowed on a protect class that has a phrase list.
            assertThat(rejection { repo.addPhrase(bank, "my bank words") }).isNull()
            assertThat(db.iranOverlayDao().allRows()).hasSize(1)
            assertThat(db.iranOverlayDao().allSwitches()).isEmpty()
        }

    @Test
    fun aPackUpdateDropsVanishedEditsOutsideGetAndKeepsTheUsersOwnPhrases() =
        run {
            val asset = IranPackAsset.parse(assetText)
            val marketing = asset.families.first { it.name == "marketing" }
            val keep = marketing.phrases[0]
            val vanish = marketing.phrases[1]
            val dao = db.iranOverlayDao()
            dao.upsertRows(
                listOf(
                    RuleOverlayEntity("marketing", keep.id, keep.text, OverlayRow.ACTION_DISABLE, 1L),
                    RuleOverlayEntity("marketing", vanish.id, vanish.text, OverlayRow.ACTION_DISABLE, 1L),
                    RuleOverlayEntity("old-family", "add:11111111", "my phrase", OverlayRow.ACTION_ADD, 1L),
                    RuleOverlayEntity("marketing", "add:22222222", "a", OverlayRow.ACTION_ADD, 1L),
                ),
            )
            dao.upsertSwitches(listOf(FamilySwitchEntity("vas", false), FamilySwitchEntity("old-family", false)))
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
            val loader = loader(text = Json.encodeToString(IranPackAsset.serializer(), updated))
            val pack = loader.get()
            // get() wrote nothing (no scope given): the report is complete and the table is untouched.
            assertThat(dao.allRows()).hasSize(4)
            assertThat(pack.overlayReport.deletable.map { it.phraseId }).containsExactly(vanish.id)
            assertThat(pack.overlayReport.problems.map { it.reason })
                .containsExactly(DroppedOverlay.Reason.FAMILY_GONE, DroppedOverlay.Reason.INVALID)
            assertThat(pack.overlayReport.droppedSwitches).containsExactly("old-family")
            loader.reconcile()
            // The vanished edit and the dead switch are deleted; the user's own phrases stay, and are still reported.
            assertThat(dao.allRows().map { it.phraseId }).containsExactly(keep.id, "add:11111111", "add:22222222")
            assertThat(dao.allSwitches().map { it.family }).containsExactly("vas")
            revision.bump()
            assertThat(loader.get().overlayReport.problems).hasSize(2)
        }

    @Test
    fun theRevisionFlagIsRaisedByANewOrMissingFingerprintAndClearedByMarkResorted() =
        run {
            val store = MemoryFingerprints()
            val first = loader(store)
            first.get()
            assertThat(first.resortNeeded.value).isTrue()
            assertThat(store.value).isNull()
            first.markResorted()
            assertThat(first.resortNeeded.value).isFalse()
            assertThat(store.value).isEqualTo(IranPackAsset.parse(assetText).fingerprint)
            val sameAgain = loader(store)
            sameAgain.get()
            assertThat(sameAgain.resortNeeded.value).isFalse()
            val newText = Json.encodeToString(IranPackAsset.serializer(), IranPackAsset.parse(assetText).copy(fingerprint = "a".repeat(64)))
            val newer = loader(store, newText)
            newer.get()
            assertThat(newer.resortNeeded.value).isTrue()
            newer.markResorted()
            assertThat(newer.resortNeeded.value).isFalse()
            assertThat(store.value).isEqualTo("a".repeat(64))
        }

    @Test
    fun aFailingFingerprintStoreDoesNotFailTheLoad() =
        run {
            val broken =
                object : PackFingerprintStore {
                    override suspend fun get(): String? = error("datastore io")

                    override suspend fun set(fingerprint: String) = error("datastore io")
                }
            val loader = loader(broken)
            assertThat(loader.getOrNull()).isNotNull()
            loader.markResorted()
        }

    @Test
    fun aMissingAssetIsRememberedAndReadOnce() =
        run {
            var reads = 0
            val loader =
                IranPackLoader(readAsset = {
                    reads++
                    error("missing")
                }, overlay = repo, rulesRevision = revision)
            assertThat(loader.getOrNull()).isNull()
            revision.bump()
            assertThat(loader.getOrNull()).isNull()
            assertThat(loader.warm()).isEqualTo(0)
            assertThat(reads).isEqualTo(1)
            assertThat(runCatching { loader.get() }.exceptionOrNull()).isInstanceOf(IranPackUnavailableException::class.java)
        }

    @Test
    fun aMalformedAssetIsRememberedAndReadOnce() =
        run {
            var reads = 0
            val loader =
                IranPackLoader(readAsset = {
                    reads++
                    assetText.take(assetText.length / 2)
                }, overlay = repo, rulesRevision = revision)
            assertThat(loader.getOrNull()).isNull()
            assertThat(loader.getOrNull()).isNull()
            val garbage = IranPackLoader(readAsset = { "not json" }, overlay = repo, rulesRevision = revision)
            assertThat(garbage.getOrNull()).isNull()
            assertThat(reads).isEqualTo(1)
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
            repo.setFamilySwitch(fam("vas", loader), false)
            loader.get()
            revision.bump()
            loader.get()
            assertThat(reads).isEqualTo(1)
            assertThat(loader.get().brandForSenderId(SenderNormalizer.normalize("bank shahr", null))).isNotNull()
        }

    @Test
    fun backupRoundTripCarriesRowsAndSwitches() =
        run {
            val pack = loader().get()
            val vas = pack.family("vas")!!
            repo.disablePhrase(pack.family("marketing")!!, "marketing:11111111", "shipped text")
            repo.addPhrase(pack.family("marketing")!!, "user phrase", PackOutcome.SPAM)
            repo.setPhraseOutcome(vas, "vas:22222222", "vas text", PackOutcome.PROMO)
            repo.setFamilySwitch(pack.family("political")!!, false, PackOutcome.PROMO)
            val store = RoomIranOverlayBackupStore(repo) { pack }
            val json = Json { ignoreUnknownKeys = true }
            val text = json.encodeToString(IranOverlayBackup.serializer(), store.export())
            val before = repo.load()
            db.iranOverlayDao().deleteRowsOfFamily("marketing")
            db.iranOverlayDao().deleteRowsOfFamily("vas")
            db.iranOverlayDao().deleteSwitch("political")
            assertThat(repo.load().rows).isEmpty()
            val restored = store.restore(json.decodeFromString(IranOverlayBackup.serializer(), text))
            assertThat(restored).isEqualTo(IranOverlayRestore(4, 0))
            assertThat(repo.load()).isEqualTo(before)
            assertThat(store.restore(json.decodeFromString(IranOverlayBackup.serializer(), text)).applied).isEqualTo(4)
            assertThat(repo.load()).isEqualTo(before)
        }

    @Test
    fun backupRestoreIgnoresForbiddenEditsAndRekeysAddedPhrases() =
        run {
            val pack = loader().get()
            val store = RoomIranOverlayBackupStore(repo) { pack }
            val bank = pack.family("bank")!!.phrases[0]
            val backup =
                IranOverlayBackup(
                    rows =
                        listOf(
                            IranOverlayBackup.Row("bank", bank.id, bank.text, "DISABLE"),
                            IranOverlayBackup.Row("bank", bank.id, bank.text, "OUTCOME", outcome = "SPAM"),
                            IranOverlayBackup.Row("marketing", "wrong-id", "Keep Me", "ADD"),
                            IranOverlayBackup.Row("marketing", "add:bad", "x{n}{n}", "ADD"),
                            IranOverlayBackup.Row("marketing", "future:1", "t", "FROBNICATE"),
                        ),
                    switches = listOf(IranOverlayBackup.Switch("code", false), IranOverlayBackup.Switch("political", false)),
                )
            val r = store.restore(backup)
            assertThat(r).isEqualTo(IranOverlayRestore(3, 4))
            val rows = repo.load().rows
            assertThat(rows.map { it.phraseId }).contains(
                "add:" +
                    app.jubudu.domain.iranrules.OverlayPhrases
                        .hash8("keep me"),
            )
            assertThat(rows.none { it.family == "bank" }).isTrue()
            assertThat(repo.load().switches.map { it.family }).containsExactly("political")
        }

    @Test
    fun theSectionIsParsedRowByRowAndOnlyANonObjectFails() {
        val json = Json { ignoreUnknownKeys = true }
        val element =
            json.parseToJsonElement(
                """{"rows":[{"family":"a","phraseId":"b","text":"c","action":"ADD"},{"nonsense":1},"x"],"switches":[{"family":"v","enabled":false},{"family":"w"}]}""",
            )
        val parsed = IranOverlayBackup.parse(json, element)
        assertThat(parsed.backup.rows).hasSize(1)
        assertThat(parsed.backup.switches).hasSize(1)
        assertThat(parsed.skipped).isEqualTo(3)
        assertThat(
            runCatching {
                IranOverlayBackup.parse(json, JsonArray(emptyList()))
            }.exceptionOrNull(),
        ).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(JsonObject(emptyMap()).size).isEqualTo(0)
    }
}
