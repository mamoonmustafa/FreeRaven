package app.freeraven.inference.speech

/**
 * Settings for [UtteranceSegmenter]. Durations are in milliseconds of audio.
 *
 * Two thresholds give hysteresis: speech starts when a frame reaches [startThreshold]
 * and only counts as silence again below [endThreshold], so a probability hovering
 * around one value does not chop an utterance into pieces.
 */
data class SegmenterConfig(
    val startThreshold: Float = 0.5f,
    val endThreshold: Float = 0.35f,
    /** Silence after speech that ends the utterance. */
    val endSilenceMs: Int = 700,
    /** Utterances with less voiced audio than this (coughs, clicks) are dropped. */
    val minSpeechMs: Int = 250,
    /** Audio kept from before the first voiced frame, so the first syllable is not clipped. */
    val preRollMs: Int = 300,
    /** Trailing silence kept after the last voiced frame. */
    val postRollMs: Int = 300,
    /** An utterance is cut (and a new one started) at this length; whisper's window is 30 s. */
    val maxUtteranceMs: Int = 28_000,
    val sampleRate: Int = SAMPLE_RATE,
) {
    init {
        require(endThreshold <= startThreshold) { "endThreshold must not exceed startThreshold" }
        require(endSilenceMs > 0 && minSpeechMs >= 0 && preRollMs >= 0 && postRollMs >= 0)
        require(maxUtteranceMs > 0 && sampleRate > 0)
    }
}

/** A complete utterance. [startMs]/[endMs] are positions in the frame stream since the last [UtteranceSegmenter.reset]. */
class Utterance(val pcm: FloatArray, val startMs: Long, val endMs: Long, val endReason: EndReason) {
    enum class EndReason { SILENCE, MAX_LENGTH, FLUSH }

    val durationMs: Long get() = endMs - startMs
}

/**
 * Turns a stream of audio frames and their speech probabilities into complete
 * utterances. Pure Kotlin, no threading: feed frames in order with [accept].
 */
class UtteranceSegmenter(private val config: SegmenterConfig = SegmenterConfig()) {
    private class Frame(val pcm: FloatArray, val voiced: Boolean)

    private val preRoll = ArrayDeque<FloatArray>()
    private var preRollSamples = 0
    private val frames = ArrayList<Frame>()
    private var inSpeech = false
    private var utteranceSamples = 0
    private var voicedSamples = 0
    private var silenceSamples = 0
    private var startSample = 0L
    private var position = 0L // samples seen since reset

    private val endSilenceSamples = samples(config.endSilenceMs)
    private val minSpeechSamples = samples(config.minSpeechMs)
    private val preRollMax = samples(config.preRollMs)
    private val postRollMax = samples(config.postRollMs)
    private val maxSamples = samples(config.maxUtteranceMs)

    /** True while an utterance is in progress. */
    val isSpeaking: Boolean get() = inSpeech

    /**
     * Adds one frame and its speech probability. Returns an utterance when this frame
     * completes one (end silence reached or maximum length hit), otherwise null.
     */
    fun accept(frame: FloatArray, probability: Float): Utterance? {
        val frameStart = position
        position += frame.size

        if (!inSpeech) {
            if (probability < config.startThreshold) {
                addPreRoll(frame)
                return null
            }
            inSpeech = true
            startSample = frameStart - preRollSamples
            for (p in preRoll) addFrame(p, voiced = false)
            preRoll.clear()
            preRollSamples = 0
            addFrame(frame, voiced = true)
            return cutIfTooLong()
        }

        val voiced = probability >= config.endThreshold
        addFrame(frame, voiced)
        if (voiced) {
            silenceSamples = 0
        } else {
            silenceSamples += frame.size
            if (silenceSamples >= endSilenceSamples) return finish(Utterance.EndReason.SILENCE, continueSpeech = false)
        }
        return cutIfTooLong()
    }

    /** Ends the stream: returns the utterance in progress if it has enough speech. */
    fun flush(): Utterance? = if (inSpeech) finish(Utterance.EndReason.FLUSH, continueSpeech = false) else null

    /** Drops everything, including the stream position. */
    fun reset() {
        preRoll.clear()
        preRollSamples = 0
        clearUtterance()
        inSpeech = false
        position = 0
    }

    private fun cutIfTooLong(): Utterance? =
        if (utteranceSamples >= maxSamples) finish(Utterance.EndReason.MAX_LENGTH, continueSpeech = true) else null

    private fun addFrame(pcm: FloatArray, voiced: Boolean) {
        frames += Frame(pcm, voiced)
        utteranceSamples += pcm.size
        if (voiced) voicedSamples += pcm.size
    }

    private fun addPreRoll(frame: FloatArray) {
        if (preRollMax == 0) return
        preRoll.addLast(frame)
        preRollSamples += frame.size
        while (preRollSamples - preRoll.first().size >= preRollMax) {
            preRollSamples -= preRoll.removeFirst().size
        }
    }

    /**
     * Closes the current utterance. With [continueSpeech] (max length hit) the speaker is
     * presumably still talking, so the next frame continues a new utterance directly.
     */
    private fun finish(reason: Utterance.EndReason, continueSpeech: Boolean): Utterance? {
        val result = if (voicedSamples >= minSpeechSamples && voicedSamples > 0) build(reason) else null
        val end = startSample + utteranceSamples
        clearUtterance()
        inSpeech = continueSpeech
        if (continueSpeech) startSample = end
        return result
    }

    private fun build(reason: Utterance.EndReason): Utterance {
        // Trim trailing unvoiced frames down to the post-roll.
        var keep = frames.size
        while (keep > 0 && !frames[keep - 1].voiced) keep--
        var tail = 0
        while (keep < frames.size && tail + frames[keep].pcm.size <= postRollMax) {
            tail += frames[keep].pcm.size
            keep++
        }
        val total = frames.subList(0, keep).sumOf { it.pcm.size }
        val pcm = FloatArray(total)
        var offset = 0
        for (i in 0 until keep) {
            frames[i].pcm.copyInto(pcm, offset)
            offset += frames[i].pcm.size
        }
        return Utterance(pcm, ms(startSample), ms(startSample + total), reason)
    }

    private fun clearUtterance() {
        frames.clear()
        utteranceSamples = 0
        voicedSamples = 0
        silenceSamples = 0
    }

    private fun samples(ms: Int): Int = (ms.toLong() * config.sampleRate / 1000).toInt()

    private fun ms(samples: Long): Long = samples * 1000 / config.sampleRate
}
