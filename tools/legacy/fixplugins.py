p = 'app/src/main/java/dev/jishu/agent/ui/ToolsScreen.kt'
lines = open(p, encoding='utf-8').read().split('\n')
s = next(i for i, l in enumerate(lines) if '插件套件（模块三）' in l)
e = next(i for i in range(s + 1, len(lines)) if '群聊（模块五）' in lines[i])
del lines[s:e]
open(p, 'w', encoding='utf-8').write('\n'.join(lines))
print(f'撤卡: 删 {s + 1}-{e} 行')
