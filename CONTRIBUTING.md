# 参与开发

## 这个项目的代码风格

机枢的注释写得很啰嗦，而且是有意的。每一段反直觉的实现旁边都有一段注释解释
**为什么不能改成看起来更简单的那种写法**——通常是踩过的坑，比如：

```kotlin
// 注意：=~ 返回 Matcher，非空对象在 Groovy 里恒为真，过滤器会失效；
// 这里必须用 ==~（整体匹配）拿到真正的 boolean。
f.isFile() && f.name ==~ /JiShu-v.+\(\d+\)\.apk/
```

提交代码时请保持这个习惯：**改了什么、为什么这么改、换个写法会怎样**。
「修复 bug」这种提交信息在这个项目里等于没写。

## 提交前

```sh
./gradlew testDebugUnitTest    # 35 个测试文件 / 368 条用例，只跑纯逻辑，几十秒
./gradlew assembleDebug        # 确认能出包
```

`assembleDebug` / `assembleRelease` 已经挂上了单测依赖，测试失败会直接中断构建，
所以跑 assemble 也就等于跑了测试。

## 加一个工具

1. 在 `tools/` 下新建 `XxxTool.kt`，实现 `Tool` 接口：
   ```kotlin
   class XxxTool(private val prefs: Prefs) : Tool {
       override val spec = ToolSpec(
           name = "xxx_tool",
           description = """给模型看的一句话说明，说清「什么时候该用」而不只是「是什么」。""",
           schema = objectSchema(
               props = mapOf("arg" to prop("string", "参数含义")),
               required = listOf("arg"),
           ),
           risk = Risk.LOW,
       )
       override suspend fun run(args: JSONObject, rt: ToolRuntime): String { ... }
   }
   ```
2. 在 `ui/AppState.kt` 的工具注册列表里加进去。
3. **风险等级要认真给**：`LOW` 只读，`MEDIUM` 会改本机状态，`HIGH` 不可逆。
   参数不同风险不同的，重写 `riskFor(args)`（参考 `ShellTool` 对破坏性命令的处理）。
4. 如果它会写文件/发消息/改设置，确保 `HIGH` 走审批，不要自己吞掉确认。

## 改提示词

行为问题优先改 `app/src/main/assets/prompts/` 下的 `.md`，不要急着写 Kotlin。
十层按编号拼接，改哪层就动哪个文件。这些文件是用户可以看到并编辑的资产，
所以措辞要克制、说清约束，不要写「你必须表现得非常专业」这类空话。

## 加一个技能

在 `assets/skills/<skill-name>/SKILL.md` 写操作手册，开头用一句话说清适用场景。
技能是给模型读的执行步骤，不是给人看的介绍文——写「先做什么、再做什么、失败了怎么办」。

## 加单测

`app/src/test/` 下只放**不依赖 Android 框架**的纯逻辑测试。需要 `Context` 的逻辑
要么抽成纯函数，要么就别测（这个项目没有 Robolectric，也不打算加）。

## 不要做的事

- 不要提交 `keystore.properties`、`*.jks`、任何 token 文件
- 不要提交 `.bak` 备份文件——git 本身就是备份
- 不要在代码里硬编码本机路径（`/sdcard/projects/...`、`/data/user/0/...`），
  用 `context.filesDir` / `rootProject.file()` 之类
- 不要写「字符串替换批量改源码」的脚本。这类脚本一旦源码结构变了就会静默改错位置或
  改不动，开发期曾有六个这样的补丁脚本全部报废。改代码用编辑器按完整函数体替换。
- 不要把 `docs/changelog-draft.md` 提交进来——它是构建期的一次性输入，出包成功会被删掉

## 提交信息

```
一句话说清这次改了什么

为什么改：遇到的问题/触发条件。
怎么改：关键实现选择，以及被否掉的替代方案和否定理由。
验证：跑了什么、结果如何。
```

## 许可证

贡献的代码按 Apache License 2.0 授权。提交 PR 即表示你同意这一点。
