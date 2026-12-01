package app.jubudu.di

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import app.jubudu.BuildConfig
import app.jubudu.data.backup.BackupManager
import app.jubudu.data.backup.RoomIranOverlayBackupStore
import app.jubudu.data.backup.RoomUserRuleStore
import app.jubudu.data.backup.SettingsBackupManager
import app.jubudu.data.backup.VerdictBackupStore
import app.jubudu.data.backup.VerdictRecord
import app.jubudu.data.db.AccountDao
import app.jubudu.data.db.AttachmentDao
import app.jubudu.data.db.BackfillMessageDirections
import app.jubudu.data.db.CallRecordDao
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageDao
import app.jubudu.data.db.ProviderMmsTombstoneDao
import app.jubudu.data.db.ProviderTombstoneDao
import app.jubudu.data.db.RekeyThreads
import app.jubudu.data.db.ReminderDao
import app.jubudu.data.db.RuleDao
import app.jubudu.data.db.TransactionDao
import app.jubudu.data.iranrules.IranOverlayRepository
import app.jubudu.data.iranrules.IranPackLoader
import app.jubudu.data.iranrules.IranPackProvider
import app.jubudu.data.prefs.DeviceCurrency
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.data.prefs.SettingsRepositoryImpl
import app.jubudu.data.repository.FinanceCorrections
import app.jubudu.data.repository.FinanceRepository
import app.jubudu.data.repository.FinanceRepositoryImpl
import app.jubudu.data.repository.MessageRepository
import app.jubudu.data.repository.MessageRepositoryImpl
import app.jubudu.data.repository.RuleRepository
import app.jubudu.data.repository.RuleRepositoryImpl
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.repository.UndoManager
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.BundledRuleScope
import app.jubudu.data.rules.RuleEngine
import app.jubudu.data.rules.RuleExporter
import app.jubudu.data.rules.RuleImporter
import app.jubudu.data.rules.RulesRevision
import app.jubudu.data.senderid.NoSenderDirectory
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.calendar.CalendarStyleProvider
import app.jubudu.domain.categorizer.ContactLookup
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.CategoryBehaviours
import app.jubudu.domain.model.CodeArrivalMode
import app.jubudu.domain.model.OtpDisplaySize
import app.jubudu.domain.parser.CurrencyContext
import app.jubudu.domain.parser.TransactionParser
import app.jubudu.mms.AttachmentStore
import app.jubudu.notification.AndroidDeviceState
import app.jubudu.notification.CategoryBehaviourSource
import app.jubudu.notification.CodeDeliverySettings
import app.jubudu.notification.CodeEffects
import app.jubudu.notification.CodeSettingsSource
import app.jubudu.notification.ContactStatusChecker
import app.jubudu.notification.DefaultCodeEffects
import app.jubudu.notification.DeviceState
import app.jubudu.notification.MessageNotifier
import app.jubudu.notification.NeverRetrieveSource
import app.jubudu.notification.NotificationDismisser
import app.jubudu.notification.OtpNotifier
import app.jubudu.notification.ProviderContactStatusChecker
import app.jubudu.notification.WallClock
import app.jubudu.receiver.DefaultSendReportSideEffects
import app.jubudu.receiver.SendReportSideEffects
import app.jubudu.sms.ContactsSource
import app.jubudu.sms.ProviderDeleteGuard
import app.jubudu.sms.ProviderSentTimeSource
import app.jubudu.sms.ProviderSimSource
import app.jubudu.sms.SenderRegion
import app.jubudu.sms.SystemProviderSentTimeSource
import app.jubudu.sms.SystemProviderSimSource
import app.jubudu.sms.SystemProviderThreadSource
import app.jubudu.sms.SystemSentSmsSource
import app.jubudu.sms.TelephonyWriter
import app.jubudu.work.BackupDocumentStore
import app.jubudu.work.SafBackupDocumentStore
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.util.Optional
import javax.inject.Qualifier
import javax.inject.Singleton

/** Qualifier for the IO dispatcher used by data-layer work. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

/**
 * Qualifier for the UI-preferences DataStore ("ui_settings") as opposed to
 * the core settings DataStore. Injected so tests can substitute an isolated
 * store - binding the process-wide delegate inside UiPrefs made Robolectric
 * test classes poison each other through the cached static singleton.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class UiSettingsDataStore

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")
private val Context.uiPrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "ui_settings")

/**
 * Optional bindings satisfied by other layers.
 *
 * [ContactLookup] is implemented by the platform layer (contacts provider);
 * until that binding exists the categorizer treats every sender as a
 * non-contact.
 */
@Module
@InstallIn(SingletonComponent::class)
internal interface DataOptionalBindings {
    @BindsOptionalOf
    fun contactLookup(): ContactLookup
}

/** Interface bindings for the data layer. */
@Module
@InstallIn(SingletonComponent::class)
internal interface DataBindings {
    /** SAF-backed document access for the periodic backup worker. */
    @Binds
    fun backupDocumentStoreFactory(impl: SafBackupDocumentStore.Factory): BackupDocumentStore.Factory

    /** Provider mirroring + failure notification for outgoing send reports. */
    @Binds
    fun sendReportSideEffects(impl: DefaultSendReportSideEffects): SendReportSideEffects

    /** `content://sms` rows for the one-time SIM backfill. */
    @Binds
    fun providerSimSource(impl: SystemProviderSimSource): ProviderSimSource

    /** `content://sms` inbox rows for the one-time sent-time backfill. */
    @Binds
    fun providerSentTimeSource(impl: SystemProviderSentTimeSource): ProviderSentTimeSource
}

/** Hilt wiring for the data and domain layers. */
@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides
    @IoDispatcher
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    fun provideJson(): Json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context,
    ): JubuduDatabase {
        // The v6→v7 direction backfill reads the system SMS provider's sent
        // box; hand it the source before the database can open and migrate.
        BackfillMessageDirections.sentSmsSource = SystemSentSmsSource(context)
        // The v21→v22 thread re-key reads the provider's thread ids and
        // keys senders under the SIM's region: both installed before the
        // database opens so the migration and every later insert agree.
        RekeyThreads.providerThreadSource = SystemProviderThreadSource(context)
        SenderRegion.install(context)
        return Room
            .databaseBuilder(context, JubuduDatabase::class.java, JubuduDatabase.NAME)
            .build()
    }

    @Provides
    fun provideMessageDao(db: JubuduDatabase): MessageDao = db.messageDao()

    @Provides
    fun provideAccountDao(db: JubuduDatabase): AccountDao = db.accountDao()

    @Provides
    fun provideTransactionDao(db: JubuduDatabase): TransactionDao = db.transactionDao()

    @Provides
    fun provideRuleDao(db: JubuduDatabase): RuleDao = db.ruleDao()

    @Provides
    fun provideReminderDao(db: JubuduDatabase): ReminderDao = db.reminderDao()

    @Provides
    fun provideCallRecordDao(db: JubuduDatabase): CallRecordDao = db.callRecordDao()

    @Provides
    fun provideAttachmentDao(db: JubuduDatabase): AttachmentDao = db.attachmentDao()

    @Provides
    fun provideProviderTombstoneDao(db: JubuduDatabase): ProviderTombstoneDao = db.providerTombstoneDao()

    @Provides
    fun provideProviderMmsTombstoneDao(db: JubuduDatabase): ProviderMmsTombstoneDao = db.providerMmsTombstoneDao()

    @Provides
    @Singleton
    fun provideSettingsDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> = context.settingsDataStore

    @Provides
    @Singleton
    @UiSettingsDataStore
    fun provideUiSettingsDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> = context.uiPrefsDataStore

    /**
     * No sender directory: the upstream one is Indian and is not packaged
     * (see [NoSenderDirectory]). Consumers depend only on [SenderIdLookup].
     */
    @Provides
    @Singleton
    fun provideSenderIdLookup(): SenderIdLookup = NoSenderDirectory

    /**
     * The ONE transaction parser, wired with the currency context (issue
     * #65): the SIM/locale currency read once at startup as the fallback,
     * and the Settings override as a hot state - the parser is synchronous
     * and runs on every incoming SMS, so it reads a warm cache instead of
     * suspending on the DataStore (same reasoning as [hotGate]).
     */
    @Provides
    @Singleton
    fun provideTransactionParser(
        @ApplicationContext context: Context,
        @ApplicationScope appScope: CoroutineScope,
        settingsRepository: SettingsRepository,
    ): TransactionParser {
        val deviceCurrency = DeviceCurrency.detect(context)
        val override = settingsRepository.financeCurrency.stateIn(appScope, SharingStarted.Eagerly, null)
        return TransactionParser { CurrencyContext(deviceCurrency = deviceCurrency, override = override.value) }
    }

    /** Warm-cache calendar choice for notification text (F13): never a DataStore read per message. */
    @Provides
    @Singleton
    fun provideCalendarStyleProvider(
        @ApplicationScope appScope: CoroutineScope,
        settingsRepository: SettingsRepository,
    ): CalendarStyleProvider {
        val gate = hotGate(appScope, settingsRepository.calendarStyle, CalendarStyle())
        return CalendarStyleProvider { gate() }
    }

    @Provides
    @Singleton
    fun provideRuleEngine(transactionParser: TransactionParser): RuleEngine =
        RuleEngine(
            log = { Log.w("RuleEngine", it) },
            // Amount extracts are typed under the body's currency, exactly
            // like the parser's own amounts - one convention per message.
            currencyOf = transactionParser::currencyOf,
        )

    /**
     * ONE rules-changed signal for the process: every writer of the rules
     * table and the classifier's snapshot cache must share it, or a saved
     * rule would not reach the next message (see [RulesRevision]).
     */
    @Provides
    @Singleton
    fun provideRulesRevision(): RulesRevision = RulesRevision()

    @Provides
    @Singleton
    fun provideBundledRuleLoader(
        @ApplicationContext context: Context,
        ruleDao: RuleDao,
        json: Json,
        dataStore: DataStore<Preferences>,
        @UiSettingsDataStore uiDataStore: DataStore<Preferences>,
        rulesRevision: RulesRevision,
    ): BundledRuleLoader =
        BundledRuleLoader(
            context,
            ruleDao,
            json,
            dataStore,
            uiDataStore,
            rulesRevision,
            keep = BundledRuleScope::keeps,
            filterVersion = BundledRuleScope.VERSION,
        )

    @Provides
    @Singleton
    fun provideMessageCategorizer(
        ruleEngine: RuleEngine,
        senderIdLookup: SenderIdLookup,
        contactLookup: Optional<ContactLookup>,
        transactionParser: TransactionParser,
    ): MessageCategorizer =
        MessageCategorizer(
            ruleEngine = ruleEngine,
            senderIdLookup = senderIdLookup,
            transactionParser = transactionParser,
            contactLookup = ContactLookup { address -> contactLookup.map { it.isContact(address) }.orElse(false) },
        )

    /** The delete guard's warm cache (see [ProviderDeleteGuard]). */
    @Provides
    @Singleton
    fun provideProviderDeleteGuard(
        @ApplicationScope appScope: CoroutineScope,
        settingsRepository: SettingsRepository,
    ): ProviderDeleteGuard = ProviderDeleteGuard.warm(appScope, settingsRepository.keepProviderMessages)

    @Provides
    @Singleton
    fun provideMessageRepositoryImpl(
        @ApplicationScope appScope: CoroutineScope,
        database: JubuduDatabase,
        categorizer: MessageCategorizer,
        bundledRuleLoader: BundledRuleLoader,
        json: Json,
        telephonyWriter: TelephonyWriter,
        notificationDismisser: NotificationDismisser,
        settingsRepository: SettingsRepository,
        attachmentStore: AttachmentStore,
        transactionParser: TransactionParser,
        iranPack: app.jubudu.data.iranrules.IranPackProvider,
        iranSettings: app.jubudu.data.iranrules.IranSettingsStore,
    ): MessageRepositoryImpl =
        MessageRepositoryImpl(
            database = database,
            iranPack = iranPack,
            categorizer = categorizer,
            bundledRuleLoader = bundledRuleLoader,
            json = json,
            transactionParser = transactionParser,
            systemSmsDeleter = telephonyWriter,
            systemSmsReadWriter = telephonyWriter,
            systemSmsReinserter = telephonyWriter,
            readNotificationCanceler = notificationDismisser,
            // HOT caches, one collector each attached for the app's lifetime.
            // A cold `.first()` per incoming message races concurrent
            // DataStore writes (upstream b/431787506: a NEW collector during
            // updateData may never emit) - an SMS arriving while the user
            // toggled any of these settings would suspend in ingest forever
            // and silently drop the message (found live: unblock + arrival).
            blockedKeywords = hotGate(appScope, settingsRepository.blockedKeywords, emptySet()),
            blockedSenders = hotGate(appScope, settingsRepository.blockedSenders, emptySet()),
            recycleBinEnabled = hotGate(appScope, settingsRepository.recycleBinEnabled, true),
            attachmentFileCleaner = attachmentStore::deleteFor,
            categoryBehaviours = hotGate(appScope, settingsRepository.categoryBehaviours, CategoryBehaviours.DEFAULTS),
            iranSettingOverrides = { iranSettings.overrides.first() },
        ).also { impl ->
            // A change of the pack settings re-decides the messages (full chunked re-sort); the first value is the start state.
            appScope.launch {
                iranSettings.overrides
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { runCatching { impl.recategorizeAll() } }
            }
        }

    @Provides
    @Singleton
    fun provideMessageRepository(impl: MessageRepositoryImpl): MessageRepository = impl

    @Provides
    @Singleton
    fun provideUndoManager(
        repository: MessageRepository,
        settings: SettingsRepository,
        @ApplicationScope scope: CoroutineScope,
    ): UndoManager =
        UndoManager(
            repository = repository,
            scope = scope,
            recycleBinEnabled = { settings.recycleBinEnabled.first() },
            binRetention = { settings.binRetention.first() },
        )

    @Provides
    @Singleton
    fun provideFinanceRepository(
        transactionDao: TransactionDao,
        accountDao: AccountDao,
        reminderDao: ReminderDao,
        database: JubuduDatabase,
        json: Json,
        packProvider: IranPackProvider,
    ): FinanceRepository =
        FinanceRepositoryImpl(
            transactionDao,
            accountDao,
            reminderDao,
            FinanceCorrections(database, json) { merchant ->
                val extractor = packProvider.getOrNull()?.financeExtractor
                extractor?.pack?.merchantCategory(merchant)
            },
        )

    @Provides
    @Singleton
    fun provideRuleRepository(
        ruleDao: RuleDao,
        bundledRuleLoader: BundledRuleLoader,
        json: Json,
    ): RuleRepository = RuleRepositoryImpl(ruleDao, bundledRuleLoader, RuleImporter(json), RuleExporter(json), json)

    @Provides
    @Singleton
    fun provideSettingsRepository(dataStore: DataStore<Preferences>): SettingsRepository = SettingsRepositoryImpl(dataStore)

    @Provides
    @Singleton
    fun provideBackupManager(
        database: JubuduDatabase,
        json: Json,
        rulesRevision: RulesRevision,
    ): BackupManager = BackupManager(database, json, rulesRevision)

    @Provides
    @Singleton
    fun provideSettingsBackupManager(
        dataStore: DataStore<Preferences>,
        json: Json,
        database: JubuduDatabase,
        rulesRevision: RulesRevision,
        iranOverlay: IranOverlayRepository,
        iranPackLoader: dagger.Lazy<IranPackLoader>,
        messageRepository: MessageRepository,
        impl: MessageRepositoryImpl,
        iranSettings: app.jubudu.data.iranrules.IranSettingsStore,
    ): SettingsBackupManager =
        SettingsBackupManager(
            dataStore,
            json,
            BuildConfig.VERSION_NAME,
            RoomUserRuleStore(database, rulesRevision),
            RuleImporter(json),
            verdicts =
                object : VerdictBackupStore {
                    override suspend fun records() = messageRepository.verdictRecords()

                    override suspend fun attach(records: List<VerdictRecord>) = messageRepository.attachVerdicts(records)
                },
            iranOverlay = RoomIranOverlayBackupStore(iranOverlay),
            iranSettings =
                object : app.jubudu.data.backup.IranSettingsBackupStore {
                    override suspend fun export() = iranSettings.overrides.first()

                    override suspend fun restore(values: Map<String, String>) {
                        values.forEach { (key, value) -> iranSettings.set(key, value) }
                    }
                },
            conversationSettings =
                object : app.jubudu.data.backup.ConversationSettingsBackupStore {
                    override suspend fun export() =
                        impl.conversationSettingsRows().map {
                            app.jubudu.data.backup.ConversationSettingsRow(
                                senderKey = it.senderKey,
                                neverSpam = it.neverSpam,
                                alwaysSpam = it.alwaysSpam,
                                neverCode = it.neverCode,
                                usesCompany = it.usesCompany,
                                strictness = it.strictness,
                            )
                        }

                    override suspend fun restore(rows: List<app.jubudu.data.backup.ConversationSettingsRow>) =
                        impl.restoreConversationSettings(
                            rows.map {
                                app.jubudu.data.db.ConversationSettingsEntity(
                                    senderKey = it.senderKey,
                                    neverSpam = it.neverSpam,
                                    alwaysSpam = it.alwaysSpam && !it.neverSpam,
                                    neverCode = it.neverCode,
                                    usesCompany = it.usesCompany,
                                    strictness = it.strictness,
                                    updatedAt = System.currentTimeMillis(),
                                )
                            },
                        )
                },
        )

    /**
     * Code-delivery settings on the receive path: ONE warm cache per setting
     * ([hotGate]), never a DataStore read per incoming message.
     */
    @Provides
    @Singleton
    fun provideCodeSettingsSource(
        @ApplicationScope appScope: CoroutineScope,
        settingsRepository: SettingsRepository,
    ): CodeSettingsSource {
        // ONE combined warm source with ONE short bounded wait; if it is not warm in time the receive path
        // uses the safe defaults (copy and notify, never from contacts on, mark read off) instead of blocking.
        val combined =
            combine(
                settingsRepository.codeArrivalMode,
                settingsRepository.neverCodesFromContacts,
                settingsRepository.markCodeMessagesRead,
                settingsRepository.otpDisplaySize,
                settingsRepository.notificationActions,
            ) { mode, never, markRead, size, actions -> CodeDeliverySettings(mode, never, markRead, size, actions) }
        val gate = hotGate(appScope, combined, CodeDeliverySettings(), CODE_SETTINGS_WAIT_MS)
        return CodeSettingsSource { gate() }
    }

    @Provides
    @Singleton
    fun provideCategoryBehaviourSource(
        @ApplicationScope appScope: CoroutineScope,
        settingsRepository: SettingsRepository,
    ): CategoryBehaviourSource {
        val gate = hotGate(appScope, settingsRepository.categoryBehaviours, CategoryBehaviours.DEFAULTS)
        return CategoryBehaviourSource { gate() }
    }

    @Provides
    @Singleton
    fun provideNeverRetrieveSource(database: JubuduDatabase): NeverRetrieveSource =
        NeverRetrieveSource { sender ->
            val key = SenderNormalizer.normalize(sender)
            database
                .conversationSettingsDao()
                .get(key)
                ?.neverCode == true
        }

    @Provides
    @Singleton
    fun provideWallClock(): WallClock = WallClock { System.currentTimeMillis() }

    @Provides
    @Singleton
    fun provideContactStatusChecker(
        @ApplicationContext context: Context,
        contacts: ContactsSource,
    ): ContactStatusChecker = ProviderContactStatusChecker(context, contacts)

    @Provides
    @Singleton
    fun provideDeviceState(
        @ApplicationContext context: Context,
    ): DeviceState = AndroidDeviceState(context)

    @Provides
    @Singleton
    fun provideCodeEffects(
        @ApplicationContext context: Context,
        otpNotifier: OtpNotifier,
        messageNotifier: MessageNotifier,
        @ApplicationScope appScope: CoroutineScope,
        messageRepository: dagger.Lazy<MessageRepository>,
    ): CodeEffects = DefaultCodeEffects(context, otpNotifier, messageNotifier, appScope) { messageRepository.get().markRead(it) }

    /** The receive path never waits longer than this for the code settings; then it uses the defaults. */
    private const val CODE_SETTINGS_WAIT_MS = 500L

    /** Test seam for [hotGate] - the contract is pinned by HotGateTest. */
    @androidx.annotation.VisibleForTesting
    fun <T> hotGateForTest(
        scope: CoroutineScope,
        source: Flow<T>,
        initial: T,
        waitMs: Long = 2_000,
    ): suspend () -> T = hotGate(scope, source, initial, waitMs)

    /**
     * Bridges a DataStore-backed settings flow to a suspend getter that can
     * never hang ingest: ONE shared collector starts eagerly at app start and
     * lives forever, so per-message reads consult a warm cache instead of
     * opening a fresh cold collector. Cold per-read collectors race concurrent
     * DataStore writes (upstream b/431787506 - a collector attaching during
     * updateData may never emit), which suspended ingest forever and silently
     * dropped the message. Reads await the first real emission briefly (the
     * eager collect at quiet app start makes this near-instant), then fall
     * back to [initial] rather than ever blocking a message.
     */
    private fun <T> hotGate(
        scope: CoroutineScope,
        source: Flow<T>,
        initial: T,
        waitMs: Long = 2_000,
    ): suspend () -> T {
        val ready = CompletableDeferred<Unit>()
        val state =
            source
                .onEach { if (!ready.isCompleted) ready.complete(Unit) }
                .stateIn(scope, SharingStarted.Eagerly, initial)
        return {
            withTimeoutOrNull(waitMs) { ready.await() }
            state.value
        }
    }
}
