package dev.jishu.agent.gui

/**
 * 虚拟屏的 dumpsys 解析工具（只做文本解析，不持有状态）。
 *
 * 实机验证结论（OPPO PGEM10 / Android 15，2026-11-30 复核）：
 *  - 现在用的是 PUBLIC VirtualDisplay（由 root 常驻进程 VdDaemon 持有），
 *    不再是 `settings put global overlay_display_devices`。
 *  - **控件树能读**：dumpsys accessibility 实测 "2 valid displays: 0, 69"，
 *    ui_dump display_id=69 能拿到完整节点树，click_text 也能直接点。
 *    旧注释里"虚拟屏读不到控件树"只对 TYPE_OVERLAY 成立
 *    （AccessibilityManagerService.isValidDisplay 对 overlay 硬编码 false），
 *    这条结论已作废，别照着它去设计"只能坐标点"的方案。
 *  - displayId 不固定（实测 69/70/71/72/73/74/76 都出现过），
 *    每次都要从 dumpsys display 动态解析，绝不能写死。
 *  - screencap 的 -d 参数吃的是 **SurfaceFlinger display token**（19~20 位长整数），
 *    不是 Android displayId；传 displayId 会得到 Status -2。
 *    这也是早期"虚拟屏不能截图"误判的根因。
 *  - input -d <displayId> tap/swipe 有效，且主屏焦点不受影响。
 *
 * 本对象只保留仍在用的两个解析函数（displayId→名字、SF token 列表）。
 * 早期为 overlay 方案写的 parseViewports / merge 已删除：
 * overlay 不再使用，留着只会误导后来的人以为还有两条实现路径。
 */
object VirtualDisplay {

    /** dumpsys display 里 DisplayInfo{"名字", displayId N, ...} → displayId 到显示名。 */
    fun parseNames(dumpsysDisplay: String): Map<Int, String> {
        val m = HashMap<Int, String>()
        val re = Regex("""DisplayInfo\{"([^"]*)", displayId (\d+)""")
        for (x in re.findAll(dumpsysDisplay)) {
            m[x.groupValues[2].toIntOrNull() ?: continue] = x.groupValues[1]
        }
        return m
    }

    /**
     * dumpsys SurfaceFlinger 里的虚拟屏 token 列表，形如：
     *   Display 11529215048292137429 (virtual, "jishu-vd")
     * 返回 (token, 名字)。
     *
     * 只在 screencap 兜底路径上用（daemon 取不到帧时）。
     * 注意名字必须与 VdDaemon 里的 NAME 常量一致，否则配不上 token。
     */
    fun parseSfVirtualTokens(dumpsysSurfaceFlinger: String): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        val re = Regex("""Display (\d{10,}) \((?:virtual), "([^"]*)"\)""")
        for (x in re.findAll(dumpsysSurfaceFlinger)) {
            val t = x.groupValues[1].toLongOrNull() ?: continue
            out.add(t to x.groupValues[2])
        }
        return out
    }
}
