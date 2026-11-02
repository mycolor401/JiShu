import io

p = '/sdcard/projects/JiShu/app/src/main/java/dev/jishu/agent/ui/AppState.kt'
s = io.open(p, encoding='utf-8').read()

bad = 'mutableStateOf<String?>()'
good = 'mutableStateOf<String?>()'
print('before:', s.count(bad))
s = s.replace(bad, good)
io.open(p, 'w', encoding='utf-8').write(s)

for line in s.split('\n'):
    if 'draftRequest by' in line:
        print('after :', line)
