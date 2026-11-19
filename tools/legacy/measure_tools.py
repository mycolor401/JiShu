#!/usr/bin/env python3
# 统计每个工具 ToolSpec 的 description / schema 字符数（静态近似）
import re, os, sys, glob

ROOT = "/sdcard/projects/JiShu/app/src/main/java/dev/jishu/agent/tools"

def strip_code_fence(s):
    return s

def parse_file(path):
    src = open(path, encoding="utf-8").read()
    items = []
    # 找 ToolSpec( 的位置
    for m in re.finditer(r'ToolSpec\s*\(', src):
        start = m.end()
        depth = 1
        i = start
        in_str = False
        triple = False
        while i < len(src) and depth > 0:
            if not in_str:
                if src.startswith('"""', i):
                    in_str, triple = True, True
                    i += 3
                    continue
                ch = src[i]
                if ch == '"':
                    in_str, triple = True, False
                    i += 1
                    continue
                if ch == '(':
                    depth += 1
                elif ch == ')':
                    depth -= 1
                i += 1
            else:
                if triple:
                    if src.startswith('"""', i):
                        in_str, triple = False, False
                        i += 3
                        continue
                    i += 1
                else:
                    if src[i] == '\\':
                        i += 2
                        continue
                    if src[i] == '"':
                        in_str = False
                    i += 1
        block = src[start:i-1] if depth == 0 else src[start:]
        # 提取 name
        nm = re.search(r'name\s*=\s*"([^"]+)"', block)
        name = nm.group(1) if nm else "?"
        # 提取 description 内容长度
        dlen = 0
        d1 = None
        ds = re.search(r'description\s*=\s*"""(.*?)"""', block, re.S)
        if ds:
            dlen = len(ds.group(1))
        else:
            d1 = re.search(r'description\s*=\s*"((?:[^"\\]|\\.)*)"', block, re.S)
            if d1:
                dlen = len(d1.group(1))
        # schema 区域长度：description 结束到 risk =
        slen = 0
        if ds:
            after = block[ds.end():]
        elif d1:
            after = block[d1.end():]
        else:
            after = block
        rk = after.find('risk')
        schema_txt = after[:rk] if rk > 0 else after
        # 只统计 schema 里所有字符串字面量的字符数（近似实际 JSON 体积）
        strs = re.findall(r'"((?:[^"\\]|\\.)*)"', schema_txt)
        slen = sum(len(s) for s in strs)
        items.append((name, dlen, slen, os.path.basename(path)))
    return items

all_items = []
for f in sorted(glob.glob(os.path.join(ROOT, "*.kt"))):
    all_items += parse_file(f)

all_items.sort(key=lambda x: -(x[1] + x[2]))
print(f"{'tool':22s} {'desc':>6s} {'schema_str':>10s} {'sum':>7s}  file")
td = ts = 0
for name, d, s, f in all_items:
    td += d; ts += s
    print(f"{name:22s} {d:6d} {s:10d} {d+s:7d}  {f}")
print("-" * 60)
print(f"count={len(all_items)}  desc总={td}  schema字符串总={ts}  合计={td+ts}")
