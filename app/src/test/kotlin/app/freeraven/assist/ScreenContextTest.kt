package app.freeraven.assist

import app.freeraven.ui.voice.VoiceCallController
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenContextTest {
    @Test fun recognisesQuestionsAboutTheScreen() {
        listOf("What's on my screen?", "what’s on my screen", "Explain this", "translate this for me", "What am I looking at",
            VoiceCallController.SCREEN_QUESTION).forEach { assertTrue(it, ScreenContext.isAboutScreen(it)) }
    }

    @Test fun ignoresOtherQuestions() {
        listOf("Set an alarm for 7", "What's the weather", "Call Mom", "Turn screen brightness down").forEach { assertFalse(it, ScreenContext.isAboutScreen(it)) }
    }

    @Test fun takeWithoutSnapshotIsNull() {
        ScreenContext.clear()
        assertTrue(ScreenContext.take() == null)
    }
}
