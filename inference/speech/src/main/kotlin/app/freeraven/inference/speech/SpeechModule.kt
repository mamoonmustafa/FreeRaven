package app.freeraven.inference.speech

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Binds the speech contracts to their on-device implementations, one instance each. */
@Module
@InstallIn(SingletonComponent::class)
abstract class SpeechModule {
    @Binds @Singleton
    abstract fun speechToText(impl: WhisperSpeechToText): SpeechToText

    @Binds @Singleton
    abstract fun voiceActivityDetector(impl: SileroVad): VoiceActivityDetector

    @Binds @Singleton
    abstract fun audioCapture(impl: AndroidAudioCapture): AudioCapture

    @Binds @Singleton
    abstract fun textToSpeech(impl: AndroidTts): TextToSpeech
}
