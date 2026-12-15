import gzip, urllib.request
url = "https://huggingface.co/oddadmix/tiny-voca-neural-levantine-code-switching/resolve/main/phonemizer/lexicon.tsv"
src = urllib.request.urlopen(url).read().decode("utf-8").splitlines()
out = gzip.open("app/src/main/assets/en_lex.txt.gz", "wt", encoding="utf-8", compresslevel=9)
n = 0
for line in src:
    line = line.rstrip("\n")
    if not line:
        continue
    w, ph = line.split("\t")
    toks = ph.split()
    merged = []
    i = 0
    while i < len(toks):
        t = toks[i]
        if t == "\u02c8" and i + 1 < len(toks):
            merged.append("'" + toks[i + 1]); i += 2
        elif t.startswith("\u02c8") and len(t) > 1:
            merged.append("'" + t[1:]); i += 1
        else:
            merged.append(t); i += 1
    out.write(w.lower() + "\t" + " ".join(merged) + "\n")
    n += 1
out.close()
print("lexicon words", n)
