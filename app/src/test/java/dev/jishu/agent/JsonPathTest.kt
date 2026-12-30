package dev.jishu.agent

import dev.jishu.agent.core.jsonPathValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 自定义额度接口的取值路径解析单测。
 * 用户手填路径，解析对错必须钉住：取错字段=显示错的余额，比不显示更糟。
 */
class JsonPathTest {

    @Test
    fun `顶层标量_字符串数字布尔`() {
        assertEquals("88.88", jsonPathValue("""{"total":"88.88"}""", "total"))
        assertEquals("42", jsonPathValue("""{"n":42}""", "n"))
        assertEquals("true", jsonPathValue("""{"ok":true}""", "ok"))
        assertEquals("1.5", jsonPathValue("""{"v": 1.5 }""", "v"))
    }

    @Test
    fun `嵌套对象路径`() {
        val raw = """{"code":20000,"data":{"balance":"0.88","totalBalance":"88.88","status":"normal"}}"""
        assertEquals("88.88", jsonPathValue(raw, "data.totalBalance"))
        assertEquals("normal", jsonPathValue(raw, "data.status"))
        assertEquals("20000", jsonPathValue(raw, "code"))
    }

    @Test
    fun `数组下标`() {
        val raw = """{"is_available":true,"balance_infos":[{"currency":"USD","total_balance":"5.00"},{"currency":"CNY","total_balance":"110.00"}]}"""
        assertEquals("110.00", jsonPathValue(raw, "balance_infos.1.total_balance"))
        assertEquals("USD", jsonPathValue(raw, "balance_infos.0.currency"))
        assertNull(jsonPathValue(raw, "balance_infos.2.total_balance"))
        assertNull(jsonPathValue(raw, "balance_infos.-1"))
    }

    @Test
    fun `转义与unicode`() {
        assertEquals("a\"b", jsonPathValue("""{"k":"a\"b"}""", "k"))
        assertEquals("中文", jsonPathValue("""{"k":"\u4e2d\u6587"}""", "k"))
        assertEquals("line\nbreak", jsonPathValue("""{"k":"line\nbreak"}""", "k"))
    }

    @Test
    fun `字符串里的括号不干扰嵌套计数`() {
        val raw = """{"data":{"note":"含{括号}和[方括号]与\"引号\"","quota":63322},"x":1}"""
        assertEquals("63322", jsonPathValue(raw, "data.quota"))
        assertEquals("1", jsonPathValue(raw, "x"))
    }

    @Test
    fun `取不到一律null_不猜不兜底`() {
        assertNull(jsonPathValue("""{"a":1}""", "b"))
        assertNull(jsonPathValue("""{"a":{"b":1}}""", "a.c"))
        assertNull(jsonPathValue("""{"a":1}""", "a.b"))       // 标量不能再往下走
        assertNull(jsonPathValue("""{"a":null}""", "a"))       // null 不是值
        assertNull(jsonPathValue("""{"a":{"b":1}}""", "a"))    // 对象不是标量
        assertNull(jsonPathValue("""{"a":[1]}""", "a"))        // 数组不是标量
        assertNull(jsonPathValue("not json", "a"))
        assertNull(jsonPathValue("""{"a":1}""", ""))
        assertNull(jsonPathValue("", "a"))
    }

    @Test
    fun `键名含点路径按段匹配_空白容忍`() {
        assertEquals("7", jsonPathValue("""{ "data" : { "n" : 7 } }""", " data . n "))
    }
}