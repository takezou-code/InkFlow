package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 計算機的「輸入狀態機」。
 *
 * CalcEngineTest 釘的是算式本身；這裡釘的是按鍵怎麼把字串接起來——
 * 小數點、EXP、百分比、2nd/hyp、歷史回填這些「看起來很簡單」的規則，
 * 壞掉時不會拋例外，只會讓使用者打到一半發現數字不見了。
 */
class CalcSessionTest {

    private fun session(): CalcSession = CalcSession()

    /** 把一串按鍵當成使用者依序按下，回傳最終算式。 */
    private fun CalcSession.type(vararg keys: String) {
        keys.forEach { insert(it) }
    }

    @Test
    fun percentKeyOnlyAppendsAfterAValue() {
        val s = session()
        s.insertPercent()
        assertEquals("", s.expression)

        s.type("1", "+")
        s.insertPercent()
        assertEquals("1+", s.expression)

        s.type("2")
        s.insertPercent()
        assertEquals("1+2%", s.expression)
    }

    @Test
    fun exponentKeyStartsWithOneWhenNeeded() {
        val s = session()
        s.insertExponent()
        assertEquals("1*10^", s.expression)

        s.insert("3")
        s.evaluateNow()
        assertEquals("1000", s.expression)
        assertTrue(s.justEvaluated)
    }

    @Test
    fun decimalPointCannotFollowExponent() {
        val s = session()
        s.type("1")
        s.insertExponent()
        s.insert("3")
        val before = s.expression
        s.insert(".")
        assertEquals(before, s.expression)
    }

    @Test
    fun secondReleasesAfterOneKeyAndHypChangesTheKey() {
        val s = session()
        s.toggleSecond()
        assertTrue(s.second)
        s.insert("asin(")
        assertFalse(s.second)

        s.toggleHyp()
        assertTrue(s.hyp)
    }

    @Test
    fun repeatedEqualsDoesNotDuplicateHistory() {
        val s = session()
        s.type("2", "+", "3")
        s.evaluateNow()
        s.evaluateNow()
        assertEquals(1, s.history.size)
        assertEquals("5", s.history.first().result)
    }

    @Test
    fun recallRestoresExpressionAndClosesHistory() {
        val s = session()
        s.type("2", "+", "3")
        s.evaluateNow()
        val entry = s.history.first()

        s.toggleHistory()
        assertTrue(s.showHistory)
        s.recall(entry)
        assertEquals("2+3", s.expression)
        assertFalse(s.showHistory)
    }

    @Test
    fun percentAfterResultBecomesANewResult() {
        val s = session()
        s.type("1", "5")
        s.evaluateNow()
        assertTrue(s.justEvaluated)

        s.insertPercent()
        assertEquals("0.15", s.expression)
        assertTrue(s.justEvaluated)

        // 下一個數字要從頭開始，而不是接成 15%2 的隱含乘法
        s.insert("2")
        assertEquals("2", s.expression)
    }

    @Test
    fun blankEqualsDoesNotRaiseAnError() {
        val s = session()
        s.evaluateNow()
        assertEquals(null, s.error)
        assertTrue(s.history.isEmpty())
    }
}
