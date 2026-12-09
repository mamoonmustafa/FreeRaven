package app.freeraven.freebird

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class FreeBirdModule {
    @Binds abstract fun connectionStore(impl: SecureConnectionStore): ConnectionStore
}
