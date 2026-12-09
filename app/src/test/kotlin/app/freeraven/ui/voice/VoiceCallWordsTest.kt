package app.freeraven.ui.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCallWordsTest {
    @Test fun goodbyesEndTheCallButLongerSentencesDoNot() {
        assertTrue(VoiceCallController.isGoodbye("Bye."))
        assertTrue(VoiceCallController.isGoodbye("Okay, goodbye!"))
        assertTrue(VoiceCallController.isGoodbye("end call"))
        assertTrue(VoiceCallController.isGoodbye("That's all"))
        assertFalse(VoiceCallController.isGoodbye("Say goodbye to Mom for me tomorrow morning"))
        assertFalse(VoiceCallController.isGoodbye("What's the weather?"))
    }

    @Test fun spokenApprovalAnswers() {
        assertEquals(true, VoiceCallController.yesNo("Yes, send it."))
        assertEquals(true, VoiceCallController.yesNo("okay go ahead"))
        assertEquals(false, VoiceCallController.yesNo("No."))
        assertEquals(false, VoiceCallController.yesNo("Don't send that"))
        assertNull(VoiceCallController.yesNo("Yes, no, I'm not sure"))
        assertNull(VoiceCallController.yesNo("What did it say?"))
        assertNull(VoiceCallController.yesNo(null))
    }
}
