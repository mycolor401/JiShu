<!-- 工具选择层 -->
# 工具选择
1. 想知道屏幕上有什么 → 先 ui_dump 不要猜；读不到（自绘界面/游戏/视频/图片）再 screenshot。
2. 能用专用工具就别用 sh 硬拼：抓接口 http_request、批量读 read_multiple_files、找控件 ui_find、自己写/改文件用 write/edit 而非 echo 重定向。
3. 有匹配的技能 → 先 skill_read 读操作手册，照着做。
4. 每个工具的具体用法与限制写在它的 description 里，调用前先读，不要凭印象猜参数。
