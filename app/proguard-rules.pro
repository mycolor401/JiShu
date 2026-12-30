# ---------------------------------------------------------------------------
# 机枢 R8 保留规则
#
# 开 R8 的直接收益：APK 24.4MB -> 10.3MB（dex 14.87MB/10个 -> 1.98MB/1个，
# 降 87%），冷启动 1023ms -> 271ms。收益主要在 dex：它是压缩后体积的 63.9%，
# 而 assets 里三个二进制（rootfs-tools.bin / git-bin.tar / busybox）共 7.8MB
# 是功能性载荷，压不动也不该压。
#
# 下面每条都不是「保险起见全保留」——那样等于白开 R8；
# 只保留真正靠字符串/反射访问、R8 静态分析看不见的东西。
# ---------------------------------------------------------------------------

# ---- 枚举：按名字持久化到 SQLite 和备份 JSON ----
# SessionRepo 写库时用 msg.role.name（Role.USER / Role.ASSISTANT / Role.TOOL），
# 读库时用 Role.valueOf(c.getString(0)) 还原，而且外面套了
# runCatching{}.getOrDefault(Role.USER) —— R8 若把枚举常量名优化成 a/b/c，
# 存量会话的角色会被静默读成 USER，不崩不报错，只是历史消息角色全乱。
# ApprovalDecision 同理，它进备份 JSON。
# R8 一般能自己识别 valueOf/name 的用法，但"一般"不够：这条显式兜住。
-keepclassmembers enum dev.jishu.agent.core.Role {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    <fields>;
}
-keepclassmembers enum dev.jishu.agent.core.ApprovalDecision {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    <fields>;
}
-keepclassmembers enum dev.jishu.agent.core.Risk {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    <fields>;
}

# ---- 角色卡 / 提示词预设：字段名即 JSON key ----
# 这几个类用 org.json 手写读写（JSONObject.put("字段名", ...) / optString("字段名")），
# 字段名是硬编码字符串所以 R8 改不到；真正需要保留的是类本身——
# CharacterCard 只在 ui 层被引用，容易被裁。
# 注意 CharacterCard 在 ui 包而不是 core 包。
-keep class dev.jishu.agent.ui.CharacterCard { *; }
-keep class dev.jishu.agent.core.PromptItem { *; }
-keep class dev.jishu.agent.ui.BundleSkill { *; }

# ---- 无障碍 / 通知 / 调度组件：系统按字符串反射实例化 ----
# AndroidManifest 里注册的组件 R8 会自动保留，但这两个是「先拼 ComponentName
# 字符串再交给系统」的用法（NotifyListener.COMPONENT / A11yBootstrap.SELF），
# 依赖类名与包名保持一致。
-keep class dev.jishu.agent.core.NotifyListener { *; }
-keep class dev.jishu.agent.gui.A11yService { *; }
-keep class dev.jishu.agent.runtime.RunnerService { *; }

# ---- 数据类：SQLite 读取时用 getString/getInt 按下标取值 ----
# 列名不在代码里，是按 CREATE TABLE 的字段顺序取的；保留类本身防止
# R8 把只在 runCatching 里出现的构造路径裁掉。
-keep class dev.jishu.agent.core.ChatMessage { *; }
-keep class dev.jishu.agent.core.TaskStep { *; }

# ---- Kotlin 协程 / 反射元数据 ----
# kotlin-reflect 若被间接引入，KClass.members 之类需要 metadata。
-keep class kotlin.Metadata { *; }
-keepclassmembers class ** {
    @kotlin.Metadata <fields>;
}

# ---- Compose ----
# Compose 的 @Composable 靠编译期生成的 Composer 参数调用，不是反射，
# 但 R8 会误删只被 Compose runtime 用到的 lambda 类。AGP 8.x 已内置
# Compose 的 R8 规则，这里只补一条防止过于激进的类内联。
-keepclassmembers class ** {
    @androidx.compose.runtime.Composable <methods>;
}

# ---- 长按选区反射（SelectionBridge）----
# 复制/全选/引用走反射读 SelectionRegistrar 的 subselections：
# 按方法名/字段名找 getSubselections / getSelectables / getSelectableMap /
# getSelectableId / getOffset / getStart / getEnd / getText / getSelectAllSelection /
# get / set，以及 registrar 的 subselections 字段。R8 会把只被反射引用的成员裁掉或改名，
# 那样 release 包会静默退回「整条复制」（debug 正常，最难查的那种 bug）。
# androidx 官方 keep 规则不覆盖这些 internal 成员，这里显式保留。
-keep class androidx.compose.foundation.text.selection.SelectionRegistrarKt { *; }
-keep class androidx.compose.foundation.text.selection.SelectionRegistrar { *; }
-keep class androidx.compose.foundation.text.selection.SelectionRegistrarImpl { *; }
-keep class androidx.compose.foundation.text.selection.Selection { *; }
-keep class androidx.compose.foundation.text.selection.Selection$AnchorInfo { *; }
-keep class androidx.compose.foundation.text.selection.Selectable { *; }
-keep class androidx.collection.LongObjectMap { *; }
-keep class androidx.collection.MutableLongObjectMap { *; }
-keep class androidx.collection.LongObjectMapKt { *; }

# ---- 保留行号，混淆后的堆栈仍可定位 ----
# 不开这个的话线上/真机报错全是 a.b.c(Native Method)，无法定位。
# 代价只是 dex 里一张行号表，几百 KB 以内。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---- 移除日志调用 ----
# 只打 android.util.Log 的调试级别，保留 W/E 便于排查。
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# ---- 离线语音识别（Vosk + JNA）----
# Vosk 通过 JNA 动态代理接口调用 libvosk.so：接口方法名/类名在运行时按字符串解析，
# R8 改名或裁剪后 release 包会在 LibVosk 初始化时抛 UnsatisfiedLinkError / 找不到符号。
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn com.sun.jna.**
