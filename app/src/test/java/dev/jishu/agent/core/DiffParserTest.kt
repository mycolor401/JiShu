package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffParserTest {

    @Test
    fun empty_input_returns_empty_list() {
        assertTrue(DiffParser.parse("").isEmpty())
        assertTrue(DiffParser.parse("   \n").isEmpty())
    }

    @Test
    fun parses_single_file_hunk_and_counts() {
        val diff = """
            diff --git a/src/Main.kt b/src/Main.kt
            index 1111111..2222222 100644
            --- a/src/Main.kt
            +++ b/src/Main.kt
            @@ -1,4 +1,5 @@
             fun main() {
            -    println("old")
            +    println("new")
            +    println("more")
                 return
             }
        """.trimIndent()
        val files = DiffParser.parse(diff)
        assertEquals(1, files.size)
        val f = files[0]
        assertEquals("src/Main.kt", f.path)
        assertEquals(1, f.hunks.size)
        assertEquals(2, f.added)
        assertEquals(1, f.removed)
        val h = f.hunks[0]
        assertEquals(1, h.oldStart)
        assertEquals(4, h.oldCount)
        assertEquals(1, h.newStart)
        assertEquals(5, h.newCount)
        val adds = h.lines.filter { it.type == DiffLineType.ADD }
        // 第 1 行是上下文，两条新增分别是新文件的第 2、3 行
        assertEquals(listOf(2, 3), adds.map { it.newNo })
        val del = h.lines.first { it.type == DiffLineType.DEL }
        assertEquals(2, del.oldNo)
        assertEquals("    println(\"old\")", del.text)
        val ctx = h.lines.first { it.type == DiffLineType.CTX }
        assertEquals(1, ctx.oldNo)
        assertEquals(1, ctx.newNo)
    }

    @Test
    fun parses_multiple_files_and_hunks() {
        val diff = """
            diff --git a/a.txt b/a.txt
            --- a/a.txt
            +++ b/a.txt
            @@ -1,2 +1,2 @@
            -old a
            +new a
             same
            @@ -10,1 +10,2 @@
             line10
            +added
            diff --git a/b.txt b/b.txt
            --- a/b.txt
            +++ b/b.txt
            @@ -1 +1 @@
            -first
            +second
        """.trimIndent()
        val files = DiffParser.parse(diff)
        assertEquals(2, files.size)
        assertEquals("a.txt", files[0].path)
        assertEquals(2, files[0].hunks.size)
        assertEquals(1, files[0].hunks[1].lines.count { it.type == DiffLineType.ADD })
        assertEquals(10, files[0].hunks[1].oldStart)
        assertEquals(1, files[0].hunks[1].oldCount)
        assertEquals(2, files[0].hunks[1].newCount)
        assertEquals("b.txt", files[1].path)
        assertEquals(1, files[1].added)
        assertEquals(1, files[1].removed)
    }

    @Test
    fun handles_no_newline_marker_as_meta() {
        val diff = """
            --- a/x.txt
            +++ b/x.txt
            @@ -1,1 +1,1 @@
            -old
            \ No newline at end of file
            +new
            \ No newline at end of file
        """.trimIndent()
        val files = DiffParser.parse(diff)
        assertEquals(1, files.size)
        val h = files[0].hunks[0]
        assertEquals(2, h.lines.count { it.type == DiffLineType.META })
        assertEquals(1, files[0].added)
        assertEquals(1, files[0].removed)
        assertEquals("No newline at end of file", h.lines.first { it.type == DiffLineType.META }.text)
    }

    @Test
    fun detects_binary_and_rename() {
        val diff = """
            diff --git a/img.png b/img.png
            new file mode 100644
            index 0000000..1111111
            Binary files /dev/null and b/img.png differ
            diff --git a/old.kt b/new.kt
            similarity index 100%
            rename from old.kt
            rename to new.kt
        """.trimIndent()
        val files = DiffParser.parse(diff)
        assertEquals(2, files.size)
        assertTrue(files[0].isBinary)
        assertEquals("img.png", files[0].path)
        assertTrue(files[1].isRename)
        assertEquals("old.kt", files[1].oldPath)
        assertEquals("new.kt", files[1].newPath)
        assertEquals("new.kt", files[1].path)
    }

    @Test
    fun removed_line_starting_with_dashes_not_taken_as_header() {
        val diff = """
            --- a/q.sql
            +++ b/q.sql
            @@ -1,1 +1,1 @@
            --- comment in sql
            ++ plus line
        """.trimIndent()
        val files = DiffParser.parse(diff)
        assertEquals(1, files.size)
        val h = files[0].hunks[0]
        assertEquals(1, h.lines.count { it.type == DiffLineType.DEL })
        assertEquals(1, h.lines.count { it.type == DiffLineType.ADD })
        assertEquals("-- comment in sql", h.lines.first { it.type == DiffLineType.DEL }.text)
        assertEquals("+ plus line", h.lines.first { it.type == DiffLineType.ADD }.text)
    }

    @Test
    fun new_file_with_zero_old_count() {
        val diff = """
            --- /dev/null
            +++ b/new.txt
            @@ -0,0 +1,2 @@
            +one
            +two
        """.trimIndent()
        val files = DiffParser.parse(diff)
        assertEquals(1, files.size)
        assertEquals("new.txt", files[0].path)
        assertEquals("", files[0].oldPath)
        assertEquals(2, files[0].added)
        assertFalse(files[0].isBinary)
    }

    @Test
    fun fallback_parses_loose_preview_format() {
        val text = "共 2 行新增、1 行删除\n  header() {\n- old line\n+ new one\n+ second\n  }"
        val files = DiffParser.parse(text)
        assertEquals(1, files.size)
        val f = files[0]
        assertEquals(1, f.hunks.size)
        val h = f.hunks[0]
        assertTrue(h.synthetic)
        assertEquals(2, f.added)
        assertEquals(1, f.removed)
        assertEquals("共 2 行新增、1 行删除", h.lines.first { it.type == DiffLineType.META }.text)
        val adds = h.lines.filter { it.type == DiffLineType.ADD }
        assertEquals(listOf("new one", "second"), adds.map { it.text })
        assertEquals(listOf(2, 3), adds.map { it.newNo })
        val del = h.lines.first { it.type == DiffLineType.DEL }
        assertEquals("old line", del.text)
        assertEquals(2, del.oldNo)
        val ctx = h.lines.first { it.type == DiffLineType.CTX }
        assertEquals("header() {", ctx.text)
        assertEquals(1, ctx.oldNo)
    }

    @Test
    fun fallback_returns_empty_when_no_preview_lines() {
        assertTrue(DiffParser.parse("共 0 行新增、0 行删除").isEmpty())
        assertTrue(DiffParser.parse("没有可显示的差异").isEmpty())
    }

    @Test
    fun parses_quoted_paths_in_git_header() {
        val diff = """
            diff --git "a/dir/my file.kt" "b/dir/my file.kt"
            --- "a/dir/my file.kt"
            +++ "b/dir/my file.kt"
            @@ -1,1 +1,1 @@
            -old
            +new
        """.trimIndent()
        val files = DiffParser.parse(diff)
        assertEquals(1, files.size)
        assertEquals("dir/my file.kt", files[0].path)
        assertEquals("dir/my file.kt", files[0].oldPath)
    }
}
