package app.jubudu.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.jubudu.data.db.IranOverlayDao
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.iranrules.DataStorePackFingerprintStore
import app.jubudu.data.iranrules.IranOverlayRepository
import app.jubudu.data.iranrules.IranPackLoader
import app.jubudu.data.iranrules.IranPackProvider
import app.jubudu.data.iranrules.PackFingerprintStore
import app.jubudu.data.rules.RulesRevision
import app.jubudu.work.LoaderPackResortGate
import app.jubudu.work.PackResortGate
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Singleton

/** Wiring of the Iranian rule pack (rules-port-spec 3.1): the overlay repository and the loader that later work orders inject. */
@Module
@InstallIn(SingletonComponent::class)
object IranRulesModule {
    @Provides
    fun provideIranOverlayDao(db: JubuduDatabase): IranOverlayDao = db.iranOverlayDao()

    @Provides
    @Singleton
    fun provideIranOverlayRepository(
        db: JubuduDatabase,
        rulesRevision: RulesRevision,
    ): IranOverlayRepository = IranOverlayRepository(db, rulesRevision)

    @Provides
    @Singleton
    fun providePackFingerprintStore(dataStore: DataStore<Preferences>): PackFingerprintStore = DataStorePackFingerprintStore(dataStore)

    @Provides
    @Singleton
    fun provideIranPackLoader(
        @ApplicationContext context: Context,
        overlay: IranOverlayRepository,
        rulesRevision: RulesRevision,
        fingerprints: PackFingerprintStore,
        @ApplicationScope scope: CoroutineScope,
    ): IranPackLoader = IranPackLoader(context, overlay, rulesRevision, fingerprints, scope)

    @Provides
    @Singleton
    fun provideIranPackProvider(loader: IranPackLoader): IranPackProvider = loader

    @Provides
    @Singleton
    fun providePackResortGate(loader: IranPackLoader): PackResortGate = LoaderPackResortGate(loader)
}
