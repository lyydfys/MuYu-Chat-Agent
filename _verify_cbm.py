import re, io
zh = r"E:\MAC\feature\chat\src\main\res\values\strings_chat_chat_bubble_message_blocks.xml"
en = r"E:\MAC\feature\chat\src\main\res\values-en\strings_chat_chat_bubble_message_blocks.xml"
def parse(p):
    s = io.open(p, encoding="utf-8").read()
    body = s.split("<resources>")[1]
    items = re.findall(r'<string name="([^"]+)">(.*?)</string>', body, re.S)
    return items
z = parse(zh); e = parse(en)
print("zhCount =", len(z))
print("enCount =", len(e))
zn = [n for n, _ in z]; en_ = [n for n, _ in e]
print("namesMatch =", zn == en_)
only_zh = set(zn) - set(en_); only_en = set(en_) - set(zn)
print("only_zh =", only_zh, " only_en =", only_en)
ph = lambda v: sorted(re.findall(r'%\d+\$[sd]|%[sd]', v))
print("placeholder mismatch =", [(n, ph(a), ph(b)) for (n, a), (_, b) in zip(z, e) if ph(a) != ph(b)])
cjk = re.compile(r"[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]")
bad = [(n, v) for n, v in e if cjk.search(v)]
print("en with CJK =", bad)
same = [(n, v) for (n, a), (_, v) in zip(z, e) if a.strip() == v.strip()]
print("identical zh/en =", same)
for n, v in e: print("  ", n, "=>", v)
