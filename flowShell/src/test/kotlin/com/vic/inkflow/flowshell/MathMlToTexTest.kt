package com.vic.inkflow.flowshell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MathMlToTexTest {
    @Test
    fun `MathML 轉 LaTeX`() {
        assertEquals("\$x^{2}\$", MathMlToTex.convert("<math><msup><mi>x</mi><mn>2</mn></msup></math>"))
        assertEquals("\\frac{a}{b}", MathMlToTex.convert("<mfrac><mi>a</mi><mi>b</mi></mfrac>"))
        assertEquals("\\sqrt{x}", MathMlToTex.convert("<msqrt><mi>x</mi></msqrt>"))
        assertTrue(MathMlToTex.convert("<math><annotation encoding=\"application/x-tex\">\\alpha</annotation></math>").contains("\\alpha"))
    }
}
