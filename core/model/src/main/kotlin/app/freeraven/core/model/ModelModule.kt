package app.freeraven.core.model

import android.content.Context
import app.freeraven.core.model.catalog.ModelCatalog
import app.freeraven.core.model.download.FileDownloader
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ModelModule {
    @Provides @Singleton
    fun catalog(@ApplicationContext context: Context): ModelCatalog =
        context.assets.open("model_catalog.json").bufferedReader().use { ModelCatalog.parse(it.readText()) }

    @Provides @Singleton
    fun storage(@ApplicationContext context: Context) = ModelStorage(context)

    /** Shared HTTP client (downloads, cloud providers). */
    @Provides @Singleton
    fun okHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @Provides @Singleton
    fun downloader(http: OkHttpClient) = FileDownloader(http)
}
