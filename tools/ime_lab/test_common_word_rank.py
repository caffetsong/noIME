"""common_word_rank.py：选词和判定规则（不需要引擎）。"""

import json
from pathlib import Path
import tempfile
import unittest

import common_word_rank as rank

HERE = Path(__file__).resolve().parent


class MakeCasesTest(unittest.TestCase):
    def test_keeps_most_common_word_per_code(self):
        rows = [("可比", "ke bi", 46103), ("可爱", "ke ai", 1418109), ("可哀", "ke ai", 802), ("我们", "wo men", 3500174)]
        cases = rank.make_cases(rows, 10)
        # 5324 = ke+ai = ke+bi：只留最常用的「可爱」，按权重排在「我们」后面。
        self.assertEqual(cases, [("96636", "我们", "wo men"), ("5324", "可爱", "ke ai")])

    def test_dictionary_rows_skip_header_and_other_lengths(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "base.dict.yaml"
            path.write_text("---\nname: base\n...\n# 注释\n可爱\tke ai\t1418109\n爱\tai\t2\n"
                            "可爱的\tke ai de\t9\n可爱\tke ai\n", encoding="utf-8")
            self.assertEqual(list(rank.dictionary_rows(path)), [("可爱", "ke ai", 1418109)])


class EvaluateTest(unittest.TestCase):
    def results(self, **ranks):
        return {f"{code}\t{text}": dict(code=code, text=text, rank=value, top="")
                for (code, text), value in ((key.split("_"), value) for key, value in ranks.items())}

    def test_missing_common_word_fails(self):
        # 12-21：屏蔽名单里的「可爱」整页都没有，探针记 -1。
        problems, _ = rank.evaluate(self.results(**{"5324_可爱": -1, "96636_我们": 1}), {"known": {}})
        self.assertEqual(len(problems), 1)
        self.assertIn("5324 可爱", problems[0])

    def test_rank_limit(self):
        problems, _ = rank.evaluate(self.results(**{"5324_可爱": 3, "96636_我们": 4}), {"known": {}})
        self.assertEqual(len(problems), 1)
        self.assertIn("96636 我们", problems[0])

    def test_known_may_improve_but_not_worsen(self):
        edition = {"known": {"9426\t西安": 25, "9468\t子女": 8}}
        problems, improved = rank.evaluate(self.results(**{"9426_西安": 30, "9468_子女": 2}), edition)
        self.assertEqual(len(problems), 1)
        self.assertIn("西安", problems[0])
        self.assertEqual(len(improved), 1)
        self.assertIn("子女", improved[0])

    def test_known_case_must_be_typed(self):
        problems, _ = rank.evaluate(self.results(**{"96636_我们": 1}), {"known": {"9426\t西安": 25}})
        self.assertEqual(len(problems), 1)


class FixtureTest(unittest.TestCase):
    def test_baseline_matches_fixture(self):
        baseline = json.loads((HERE / "fixtures/common_two_char_words_20261221.baseline.json").read_text(encoding="utf-8"))
        cases = set()
        for line in (HERE.parents[1] / baseline["cases"]).read_text(encoding="utf-8").splitlines():
            if line and not line.startswith("#"):
                code, text, pinyin = line.split("\t")
                self.assertEqual(rank.digits(pinyin), code)
                cases.add(code + "\t" + text)
        self.assertEqual(len(cases), 3003)  # 生成的 3000 个，加手工的 3 个（荒唐、风筝、风向）
        self.assertIn("5324\t可爱", cases)
        for edition in baseline["editions"].values():
            self.assertLessEqual(set(edition["known"]), cases)
            self.assertNotIn("5324\t可爱", edition["known"])


if __name__ == "__main__":
    unittest.main()
