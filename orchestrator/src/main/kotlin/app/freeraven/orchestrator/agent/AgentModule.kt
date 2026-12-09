package app.freeraven.orchestrator.agent

import app.freeraven.web.PageReader
import app.freeraven.web.WebSearch
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * Registers the built-in tools. Phone capabilities (Phase 3) add theirs to the same set.
 * Web search and the page reader are optional until the :web module provides them.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AgentModule {
    @BindsOptionalOf abstract fun webSearch(): WebSearch
    @BindsOptionalOf abstract fun pageReader(): PageReader
    @BindsOptionalOf abstract fun screenshotter(): app.freeraven.web.PageScreenshotter

    @Binds @IntoSet abstract fun time(t: TimeNowTool): AgentTool
    @Binds @IntoSet abstract fun calculator(t: CalculatorTool): AgentTool
    @Binds @IntoSet abstract fun webSearchTool(t: WebSearchTool): AgentTool
    @Binds @IntoSet abstract fun webReadTool(t: WebReadTool): AgentTool
    @Binds @IntoSet abstract fun webScreenshotTool(t: WebScreenshotTool): AgentTool
    @Binds @IntoSet abstract fun imageGenerate(t: ImageGenerateTool): AgentTool
    @Binds @IntoSet abstract fun memorySave(t: MemorySaveTool): AgentTool
    @Binds @IntoSet abstract fun memorySearch(t: MemorySearchTool): AgentTool
    @Binds @IntoSet abstract fun delegate(t: DelegateTool): AgentTool
    @Binds @IntoSet abstract fun askBot(t: AskBotTool): AgentTool
}
