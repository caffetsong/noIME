"""Tests for scripts/learning_gate.py on a throwaway tree.
Run: python scripts/test_learning_gate.py
No build, device or network access.
"""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('learning_gate', Path(__file__).with_name('learning_gate.py'))
m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)

SHA = 'a' * 64


class LearningGateTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(); self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        (self.root / 'scripts').mkdir()
        patch = self.root / 'app/src/main/jni/cmake/RimeDictionary.patch'
        patch.parent.mkdir(parents=True)
        patch.write_text('rule 1\n', encoding='utf-8')
        self.patch = patch
        self.corpus = self.root / 'corpus.json'
        self.cases = [{'id': f'c{i}', 'text': f'句子{i}'} for i in range(400)]
        self.corpus.write_text(json.dumps({'cases': self.cases}, ensure_ascii=False), encoding='utf-8')

    def replay(self, name, wrong=(), second=()):
        path = self.root / name
        with path.open('w', encoding='utf-8') as out:
            for case in self.cases:
                rank = None if case['id'] in wrong else 2 if case['id'] in second else 1
                out.write(json.dumps({'stage': 'key', 'id': case['id']}) + '\n')
                out.write(json.dumps({'stage': 'clause_settled', 'id': case['id'], 'target_prefix_rank': rank}) + '\n')
        return path

    def seed_replay(self, name, firsts=None):
        """300 syllable ends that want 小; firsts: event number -> the first candidate shown instead."""
        path = self.root / name
        firsts = firsts or {}
        with path.open('w', encoding='utf-8') as out:
            for i in range(300):
                first = firsts.get(i, '小')
                out.write(json.dumps({'stage': 'key_immediate', 'id': f's{i}', 'sent_keys': '94', 'rows': []}) + '\n')
                out.write(json.dumps({'stage': 'key_immediate', 'id': f's{i}', 'sent_keys': '9426',
                                      'syllable_boundary': True, 'expected_prefix': '小',
                                      'target_prefix_rank': 1 if first == '小' else 2,
                                      'rows': [{'text': first}, {'text': '小'}]}, ensure_ascii=False) + '\n')
        return path

    def seeds(self, seeded_firsts=None, fresh_firsts=None):
        dictionary = self.root / 'seed.userdb.txt'
        dictionary.write_text('# Rime user dictionary\n#@/tick\t30000\nzhao\t照\tc=2 d=1.0 t=29504\n'
                              'che\t扯\tc=17 d=1.3 t=29120\nxiao\t肖\tc=1 d=1 t=16650\n', encoding='utf-8')
        fresh = self.seed_replay('seed_fresh.jsonl', fresh_firsts)
        seeded = self.seed_replay('seeded.jsonl', seeded_firsts)
        return {name: (fresh, seeded) for name in m.REQUIRED_LAYOUTS}, dictionary

    def layouts(self, learned_wrong=(), learned_second=()):
        fresh = self.replay('fresh.jsonl', wrong={'c1', 'c2'})
        learned = self.replay('learned.jsonl', wrong=set(learned_wrong), second=set(learned_second))
        return {name: (fresh, learned) for name in m.REQUIRED_LAYOUTS}

    def effect(self, **changes):
        """What learning_effect.py writes; changes: e.g. back30=(max, not back), once=flipped, habit=flipped."""
        def back(picks, flipped=10, most=0, not_back=0):
            return {'readings': 10, 'flipped': flipped, 'notBack': not_back, 'min': min(4, most), 'max': most}
        layout = {'comeback': {'1': back(1, flipped=changes.get('once', 0)), '10': back(10, most=6),
                               '30': back(30, most=changes.get('back30', (11, 0))[0],
                                          not_back=changes.get('back30', (11, 0))[1]),
                               '100': back(100, most=14)},
                  'habit': {'readings': 10, 'flipped': changes.get('habit', 0)}}
        if 'counter' in changes:
            broken, fixed = changes['counter']
            layout['transfer'] = {'k3': {'hold': [46, 273], 'counterBroken': broken, 'counterFixed': fixed,
                                         'guardBroken': 1, 'guardFixed': 1}}
            layout['accept'] = {'sentences': 300, 'broken': 0, 'fixed': 0}
        path = self.root / 'effect.json'
        names = [n for n in m.REQUIRED_LAYOUTS if n not in changes.get('absent', ())]
        path.write_text(json.dumps({'version': 1, 'layouts': {name: layout for name in names}}, ensure_ascii=False),
                        encoding='utf-8')
        return path

    def score(self, seeded_firsts=None, fresh_firsts=None, **kwargs):
        seeds, dictionary = self.seeds(seeded_firsts, fresh_firsts)
        return m.score(self.root, self.corpus, self.layouts(**kwargs), SHA, self.root / m.RECEIPT, seeds, dictionary, self.effect())

    def test_learning_that_keeps_the_first_choices_passes_and_is_checked_against_the_sources(self):
        receipt = self.score(learned_wrong={'c1'})
        self.assertTrue(receipt['passed'])
        self.assertEqual(receipt['layouts']['26键']['won'], ['句子2'])
        self.assertEqual(m.check(self.root)['fingerprint'], m.fingerprint(self.root))
        # CRLF from a Windows checkout is the same source; a changed rule is not.
        self.patch.write_bytes(b'rule 1\r\n')
        m.check(self.root)
        self.patch.write_text('rule 2\n', encoding='utf-8')
        with self.assertRaisesRegex(m.GateError, '重新回放'):
            m.check(self.root)

    def test_learning_that_loses_first_choices_fails(self):
        lost = {f'c{i}' for i in range(10, 10 + m.ALLOWED_LOST + 3)}
        receipt = self.score(learned_wrong={'c1', 'c2'} | lost)
        self.assertFalse(receipt['passed'])
        self.assertEqual(len(receipt['layouts']['14键']['lost']), m.ALLOWED_LOST + 3)
        with self.assertRaisesRegex(m.GateError, '学习把打字带差了'):
            m.check(self.root)

    def test_first_choices_pushed_to_second_place_show_in_the_score(self):
        receipt = self.score(learned_wrong={'c1', 'c2'}, learned_second={'c20', 'c21', 'c22'})
        row = receipt['layouts']['九键']
        self.assertEqual(row['learned']['first'], row['fresh']['first'] - 3)
        self.assertLess(row['learned']['score4'], row['fresh']['score4'])

    def test_a_missing_layout_receipt_or_user_dictionary_is_refused(self):
        with self.assertRaisesRegex(m.GateError, '没有学习回放回执'):
            m.check(self.root)
        layouts = self.layouts()
        del layouts['九键']
        seeds, dictionary = self.seeds()
        with self.assertRaisesRegex(m.GateError, '缺布局'):
            m.score(self.root, self.corpus, layouts, SHA, self.root / m.RECEIPT, seeds, dictionary, self.effect())
        with self.assertRaisesRegex(m.GateError, '缺布局|没过'):
            m.check(self.root)
        with self.assertRaisesRegex(m.GateError, 'sha256'):
            m.score(self.root, self.corpus, self.layouts(), '', self.root / m.RECEIPT, seeds, dictionary, self.effect())

    # 2026-12-15：九键第一版学习补丁，预置词库里选过两次的「照」压过了「小」。
    def test_a_word_picked_a_few_times_that_takes_a_first_choice_fails(self):
        receipt = self.score(learned_wrong={'c1'}, seeded_firsts={5: '照', 6: '照', 7: '扯'})
        self.assertFalse(receipt['passed'])
        seed = receipt['layouts']['九键']['seed']
        self.assertEqual((seed['events'], seed['lost']), (300, 3))
        self.assertEqual(seed['lostToFewPicks'], {'小→照（选过 2 次）': 2})
        with self.assertRaisesRegex(m.GateError, '选过不超过 3 次的词顶掉了新装打对的首选'):
            m.check(self.root)

    def test_a_word_picked_many_times_or_a_sentence_is_counted_and_does_not_fail(self):
        receipt = self.score(learned_wrong={'c1'}, seeded_firsts={7: '扯', 8: '小时候'})
        self.assertTrue(receipt['passed'])
        seed = receipt['layouts']['14键']['seed']
        self.assertEqual(seed['lostTo'], {'小→扯（选过 17 次）': 1, '小→小时候（不是预置词库里的词）': 1})
        self.assertEqual(seed['lostToFewPicks'], {})
        m.check(self.root)

    def test_a_first_choice_a_new_install_gets_wrong_too_is_not_a_loss(self):
        receipt = self.score(learned_wrong={'c1'}, seeded_firsts={5: '照', 9: '小'}, fresh_firsts={5: '找', 9: '找'})
        seed = receipt['layouts']['26键']['seed']
        self.assertEqual((seed['lost'], seed['won']), (0, 1))
        self.assertTrue(receipt['passed'])

    def test_a_missing_or_unfinished_seed_replay_is_refused(self):
        with self.assertRaisesRegex(m.GateError, '预置词库回放'):
            m.score(self.root, self.corpus, self.layouts(), SHA, self.root / m.RECEIPT)
        seeds, dictionary = self.seeds()
        del seeds['14键']
        with self.assertRaisesRegex(m.GateError, '缺布局'):
            m.score(self.root, self.corpus, self.layouts(), SHA, self.root / m.RECEIPT, seeds, dictionary, self.effect())
        seeds, dictionary = self.seeds()
        short = self.root / 'seed_short.jsonl'
        short.write_text(''.join(seeds['九键'][1].read_text(encoding='utf-8').splitlines(keepends=True)[:100]),
                         encoding='utf-8')
        seeds['九键'] = (seeds['九键'][0], short)
        with self.assertRaisesRegex(m.GateError, '没跑完'):
            m.score(self.root, self.corpus, self.layouts(), SHA, self.root / m.RECEIPT, seeds, dictionary, self.effect())
        # An old receipt without the seed replay does not pass the check.
        receipt = self.score(learned_wrong={'c1'})
        for row in receipt['layouts'].values():
            del row['seed']
        (self.root / m.RECEIPT).write_text(json.dumps(receipt, ensure_ascii=False), encoding='utf-8')
        with self.assertRaisesRegex(m.GateError, '缺 .* 的预置词库回放'):
            m.check(self.root)

    # 2026-12-20：只拦「学了变差」不够。九键 9443 学歪的词存了几十次，反选二十多次都回不来，门禁一直是绿的。
    def test_learning_that_does_not_come_back_or_moves_on_one_pick_fails(self):
        seeds, dictionary = self.seeds()
        args = (self.root, self.corpus, self.layouts(), SHA, self.root / m.RECEIPT, seeds, dictionary)
        with self.assertRaisesRegex(m.GateError, '学习效果'):
            m.score(*args)
        for changes, said in (({'back30': (32, 0)}, '回不来'), ({'back30': (9, 1)}, '一直没回来'),
                              ({'once': 3}, '选错一次'), ({'habit': 1}, '常用的词'), ({'counter': (9, 2)}, '对照句')):
            receipt = m.score(*args, self.effect(**changes))
            self.assertFalse(receipt['passed'], changes)
            with self.assertRaisesRegex(m.GateError, said):
                m.check(self.root)
        receipt = m.score(*args, self.effect(counter=(2, 2)))
        self.assertTrue(receipt['passed'])
        self.assertEqual(receipt['layouts']['九键']['effect']['transfer']['k3']['hold'], [46, 273])
        m.check(self.root)
        receipt = m.score(*args, self.effect(absent=('14键',)))
        self.assertFalse(receipt['passed'])
        with self.assertRaisesRegex(m.GateError, '14键 没有学习效果'):
            m.check(self.root)

    def test_an_unfinished_replay_is_not_scored(self):
        layouts = self.layouts()
        short = self.root / 'short.jsonl'
        short.write_text(''.join(layouts['26键'][1].read_text(encoding='utf-8').splitlines(keepends=True)[:100]),
                         encoding='utf-8')
        layouts['26键'] = (layouts['26键'][0], short)
        with self.assertRaisesRegex(m.GateError, '没回放完'):
            m.score(self.root, self.corpus, layouts, SHA, self.root / m.RECEIPT, *self.seeds(), self.effect())


if __name__ == '__main__':
    unittest.main()
