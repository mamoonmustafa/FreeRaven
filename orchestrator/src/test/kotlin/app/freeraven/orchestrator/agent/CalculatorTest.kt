package app.freeraven.orchestrator.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalculatorTest {
    private fun calc(e: String) = Calculator.format(Calculator.eval(e))

    @Test fun precedenceAndParentheses() {
        assertEquals("14", calc("2 + 3 * 4"))
        assertEquals("20", calc("(2 + 3) * 4"))
        assertEquals("1024", calc("2^10"))
        assertEquals("-8", calc("-2^3"))
        assertEquals("0.5", calc("2^-1"))
    }

    @Test fun decimalsArePreciseAndPercentWorks() {
        assertEquals("0.3", calc("0.1 + 0.2"))
        assertEquals("138", calc("120 + 120 * 15%"))
        assertEquals("1234567.5", calc("1,234,567 + 0.5"))
        assertEquals("0.333333333333333", calc("1/3"))
        assertEquals("6", calc("12 ÷ 2"))
    }

    @Test fun badInputIsRejected() {
        for (bad in listOf("1/0", "2 +", "abc", "(1+2", "2^0.5", "1 2")) {
            assertTrue(bad, runCatching { Calculator.eval(bad) }.isFailure)
        }
    }
}
