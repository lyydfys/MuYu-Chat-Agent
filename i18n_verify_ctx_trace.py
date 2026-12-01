# -*- coding: utf-8 -*-
import re, sys, io
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

zh_p = r'E:\MAC\feature\chat\src\main\res\values\strings_chat_chat_context_trace_screens.xml'
en_p = r'E:\MAC\feature\chat\src\main\res\values-en\strings_chat_chat_context_trace_screens.xml'
kt_p = r'E:\MAC\feature\chat\src\main\java\com\muyuchat\feature\chat\ChatContextTraceScreens.kt'

ENTRY = re.compile(r'<string\s+name="([^"]+)"[^>]*>(.*?)</string>', re.S)

def load(p):
    txt = open(p, encoding='utf-8').read()
    d = {}
    for name, body in ENTRY.findall(txt):
        d[name] = body
    return txt, d

zh_txt, zh = load(zh_p)
en_txt, en = load(en_p)
kt = open(kt_p, encoding='utf-8').read()

print('zh count:', len(zh), ' en count:', len(en))
print('names identical set:', set(zh) == set(en))
print('zh-only:', sorted(set(zh) - set(en)))
print('en-only:', sorted(set(en) - set(zh)))

PH = re.compile(r'%(\d+)\$[sd]')
ph_ok = True
for n in sorted(zh):
    a = PH.findall(zh[n]); b = PH.findall(en.get(n, ''))
    if a != b:
        ph_ok = False
        print('PLACEHOLDER MISMATCH', n, a, b)
print('placeholders match all:', ph_ok)

NON_ASCII = re.compile(r'[\u4e00-\u9fff\u3400-\u4dbf\uf900-\ufaff\u3000-\u303f\uff00-\uffef]')
bad = [(n, en[n]) for n in en if NON_ASCII.search(en[n])]
print('en with CJK chars:', bad if bad else 'NONE')

same = [n for n in en if en[n].strip() == zh.get(n, '').strip()]
print('identical zh==en:', same if same else 'NONE')

# R.string references in kotlin vs resources
refs = set(re.findall(r'R\.string\.([A-Za-z0-9_]+)', kt))
print('kt refs:', len(refs))
print('refs missing in zh:', sorted(refs - set(zh)))
print('zh entries unused in kt:', sorted(set(zh) - refs))
print('all prefixed:', all(n.startswith('chat_context_trace_screens_') for n in zh))

# remaining CJK string literals in kotlin (outside comments)
lines = kt.split('\n')
cjk_lit = []
for i, ln in enumerate(lines, 1):
    code = ln
    # strip line comments crudely (only for reporting)
    if '//' in code:
        code = code.split('//')[0]
    if re.search(r'"[^"]*[\u4e00-\u9fff][^"]*"', code):
        cjk_lit.append((i, ln.strip()))
print('--- lines with CJK inside double quotes (code part) ---')
for i, l in cjk_lit:
    print(i, ':', l)

print('--- i18n-exempt comments ---')
for i, ln in enumerate(lines, 1):
    if 'i18n-exempt' in ln:
        print(i, ':', ln.strip())

print('--- KDoc */ check ---')
print('contains */ :', '*/' in kt)
