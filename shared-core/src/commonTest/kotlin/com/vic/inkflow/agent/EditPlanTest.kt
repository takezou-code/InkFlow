package com.vic.inkflow.agent

import com.vic.inkflow.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * EditPlan.decode 的容錯規則：模型多吐一個壞 op，只丟那一個，
 * 不能把整份（十幾輪工具呼叫換來的）合法編輯一起作廢。
 */
class EditPlanTest {

    @Test
    fun decodesValidOps() {
        val plan = EditPlan.decode(
            Json.parse(
                """{"ops":[
                    {"op":"upsert_text","pageIndex":0,"text":"hi","modelX":10.0,"modelY":20.0},
                    {"op":"delete_text","id":"t1"}
                ]}"""
            )!!
        )!!

        assertEquals(2, plan.ops.size)
    }

    @Test
    fun oneBadOpDoesNotKillTheWholePlan() {
        val plan = EditPlan.decode(
            Json.parse(
                """{"ops":[
                    {"op":"upsert_stroke","pageIndex":0},
                    {"op":"upsert_text","pageIndex":1,"text":"keep","modelX":1.0,"modelY":2.0}
                ]}"""
            )!!
        )!!

        assertEquals(1, plan.ops.size)
        val upsert = plan.ops.single() as EditOp.UpsertText
        assertEquals("keep", upsert.text)
        assertEquals(1, upsert.pageIndex)
    }

    @Test
    fun allBadOpsMeansNull() {
        assertNull(
            EditPlan.decode(
                Json.parse("""{"ops":[{"op":"delete_text"},{"op":"upsert_text","text":"no page"}]}""")!!
            )
        )
    }

    @Test
    fun emptyOpsArrayStaysAnEmptyPlan() {
        val plan = EditPlan.decode(Json.parse("""{"ops":[]}""")!!)!!
        assertEquals(0, plan.ops.size)
    }

    @Test
    fun missingOpsArrayMeansNull() {
        assertNull(EditPlan.decode(Json.parse("""{"nope":1}""")!!))
    }
}
