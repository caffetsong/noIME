#!/usr/bin/env python3
"""英文补全、拼错改正的补充词 app/src/main/assets/english_completion_words.txt（#774）。

english.txt 只有九千多个网页常用词，prioritize、voucher、embarrassed、guessed 都没有：补全不出，还被当成拼错。
滑行的补充词表 english_glide_words.txt 正好是它没有的六千多个日常词，这里去掉两种：脏话（english.txt 本来就去掉了，
滑行另说），和语料里别人拼错的写法、残缺的词（用 hunspell en_US 挑出 162 个，人工看过，英式拼法和口语照留）。

用法：python3 tools/glide_lab/build_completion_words.py（重新生成 english_glide_words.txt 以后跑一次）
"""
import pathlib

ASSETS = pathlib.Path(__file__).resolve().parents[2] / "app/src/main/assets"
RUDE = """shit shitty bullshit fuck fucked fucker fuckers fucking motherfucker goddamn damnit bitch bitches crap crappy piss
pissed ass asshole assholes arse dick cock cum slut whore bastard bastards boobs porn pornography pussy penis penises vagina
horny rape raped wtf lmao""".split()
MISSPELLED = """accomodate accomodations avaliable barbeque bertuccis blet bletted caf cappucino carmel coffe conlang expresso
fianc franca frappucino jalape jalepenos kung nobu olds pepporoni reciept recieve recipt resturant sinograms thankyou theather
tommorow trenta vente wil wokeism""".split()

if __name__ == "__main__":
    drop = set(RUDE + MISSPELLED)
    rows = [line for line in (ASSETS / "english_glide_words.txt").read_text(encoding="utf-8").splitlines()
            if line and not line.startswith("#") and line.split()[0] not in drop]
    head = ["# 英文补全的补充词，tools/glide_lab/build_completion_words.py 从 english_glide_words.txt 去掉脏话和拼错的写法得来，不要手改。",
            "# 词 插入排名（按 english.txt 的行号算）。"]
    (ASSETS / "english_completion_words.txt").write_text("\n".join(head + rows) + "\n", encoding="utf-8", newline="\n")
    print(len(rows), "个词")
