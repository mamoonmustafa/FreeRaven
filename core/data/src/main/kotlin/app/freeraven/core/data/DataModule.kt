package app.freeraven.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import app.freeraven.core.data.db.FreeRavenDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides @Singleton
    fun database(@ApplicationContext context: Context): FreeRavenDatabase =
        Room.databaseBuilder(context, FreeRavenDatabase::class.java, FreeRavenDatabase.NAME).build()

    @Provides fun bots(db: FreeRavenDatabase) = db.bots()
    @Provides fun photos(db: FreeRavenDatabase) = db.photos()
    @Provides fun conversations(db: FreeRavenDatabase) = db.conversations()
    @Provides fun messages(db: FreeRavenDatabase) = db.messages()
    @Provides fun agents(db: FreeRavenDatabase) = db.agents()
    @Provides fun tasks(db: FreeRavenDatabase) = db.tasks()
    @Provides fun memories(db: FreeRavenDatabase) = db.memories()
    @Provides fun capabilities(db: FreeRavenDatabase) = db.capabilities()
    @Provides fun audit(db: FreeRavenDatabase) = db.audit()
    @Provides fun models(db: FreeRavenDatabase) = db.models()
    @Provides fun rules(db: FreeRavenDatabase) = db.rules()
    @Provides fun skills(db: FreeRavenDatabase) = db.skills()
    @Provides fun reports(db: FreeRavenDatabase) = db.reports()

    @Provides @Singleton
    fun settingsStore(@ApplicationContext context: Context): DataStore<Preferences> = context.settingsStore
}
