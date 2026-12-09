package app.freeraven.web

import app.freeraven.web.search.BraveSearchProvider
import app.freeraven.web.search.BuiltinSearchProvider
import app.freeraven.web.search.SearxngSearchProvider
import app.freeraven.web.search.TavilySearchProvider
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class WebModule {
    @Binds @Singleton
    abstract fun webSearch(impl: WebSearchChain): WebSearch

    @Binds @Singleton
    abstract fun pageReader(impl: ReadablePageReader): PageReader

    @Binds @Singleton
    abstract fun pageScreenshotter(impl: WebViewScreenshotter): PageScreenshotter

    companion object {
        /** The chain itself is also injectable, e.g. for a settings screen that lists [WebSearchChain.providers]. */
        @Provides @Singleton
        fun webSearchChain(
            builtin: BuiltinSearchProvider,
            searxng: SearxngSearchProvider,
            brave: BraveSearchProvider,
            tavily: TavilySearchProvider,
            settings: WebSearchSettings,
        ): WebSearchChain = WebSearchChain(listOf(builtin, searxng, brave, tavily), settings)
    }
}
