package app.jubudu.di

import android.content.Context
import androidx.work.WorkManager
import app.jubudu.diagnostics.Diag
import app.jubudu.domain.categorizer.ContactLookup
import app.jubudu.mms.CarrierMmsLimits
import app.jubudu.mms.FrameworkCarrierMmsLimits
import app.jubudu.mms.FrameworkMmsGateway
import app.jubudu.mms.MmsDownloader
import app.jubudu.mms.MmsGateway
import app.jubudu.mms.SystemMmsDownloader
import app.jubudu.shortcuts.AndroidShortcutSystem
import app.jubudu.shortcuts.ConversationShortcutPublisher
import app.jubudu.shortcuts.ConversationShortcutRegistry
import app.jubudu.shortcuts.ShortcutSystem
import app.jubudu.sms.ContactLookupImpl
import app.jubudu.sms.DeviceSubscriptionSource
import app.jubudu.sms.FrameworkSmsGateway
import app.jubudu.sms.ProviderThreadLookup
import app.jubudu.sms.SmsGateway
import app.jubudu.sms.SubscriptionSource
import app.jubudu.sms.SystemProviderThreadLookup
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

/**
 * Application-lifetime coroutine scope for work started from broadcast
 * receivers and services (paired with `goAsync()` so ingestion survives the
 * receiver's return).
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

/** Hilt wiring for the platform layer (receivers, notifications, SMS I/O). */
@Module
@InstallIn(SingletonComponent::class)
object PlatformModule {
    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ): CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher + ingestionExceptionHandler())

    /**
     * Last-line exception handler for the application scope. A SupervisorJob
     * only stops failures from cancelling sibling jobs - it does NOT swallow
     * an exception thrown by a root `launch`; without a handler it would
     * reach the thread's default handler and crash the process. Work in this
     * scope is triggered by incoming broadcasts (attacker-influenced data),
     * so an unexpected failure must degrade into a logged, dropped unit of
     * work - never a crash of the user's default SMS app.
     */
    private fun ingestionExceptionHandler(): CoroutineExceptionHandler =
        CoroutineExceptionHandler { _, throwable ->
            Diag.e("AppScope", "uncaught exception in application scope", throwable)
        }

    @Provides
    @Singleton
    fun provideWorkManager(
        @ApplicationContext context: Context,
    ): WorkManager = WorkManager.getInstance(context)
}

/** Fulfils the data layer's optional [ContactLookup] binding. */
@Module
@InstallIn(SingletonComponent::class)
internal interface PlatformBindings {
    @Binds
    fun contactLookup(impl: ContactLookupImpl): ContactLookup

    /** Framework-backed SIM subscription access for the dual-SIM send UI. */
    @Binds
    fun subscriptionSource(impl: DeviceSubscriptionSource): SubscriptionSource

    /** The platform's conversation id for a composer recipient (issue #119). */
    @Binds
    fun providerThreadLookup(impl: SystemProviderThreadLookup): ProviderThreadLookup

    /** Framework-backed radio access for [app.jubudu.sms.SmsSender]. */
    @Binds
    fun smsGateway(impl: FrameworkSmsGateway): SmsGateway

    /** Platform MMS retrieval for [app.jubudu.mms.MmsInbound]. */
    @Binds
    fun mmsDownloader(impl: SystemMmsDownloader): MmsDownloader

    /** MMS submission goes through the framework SmsManager seam. */
    @Binds
    fun mmsGateway(impl: FrameworkMmsGateway): MmsGateway

    /** The carrier's MMS size limit, read from the chosen SIM's carrier config. */
    @Binds
    fun carrierMmsLimits(impl: FrameworkCarrierMmsLimits): CarrierMmsLimits

    /**
     * The notifier's view of which conversation shortcuts exist, served by
     * the publisher's own in-memory record of the last accepted publish.
     */
    @Binds
    fun conversationShortcutRegistry(impl: ConversationShortcutPublisher): ConversationShortcutRegistry

    /** The system's shortcut store, behind the seam the publisher's tests fake. */
    @Binds
    fun shortcutSystem(impl: AndroidShortcutSystem): ShortcutSystem
}
