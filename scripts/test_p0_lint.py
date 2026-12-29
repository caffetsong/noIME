"""Tests for scripts/p0_lint.py on a throwaway source tree.
Run: python scripts/test_p0_lint.py
No build, device or network access.
"""
import importlib.util
import io
import json
from contextlib import redirect_stdout, redirect_stderr
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('p0_lint', Path(__file__).with_name('p0_lint.py'))
m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)

# 1.16.10 首帧宽 0 闪退的那一行，和 1.16.11 点手写闪退的那一行。
ZERO_WIDTH = 'val w = width.coerceIn(1.dp, maxWidth)\n'
HANDWRITING = 'val ok = fullScreen && rememberKeyboardInputPreferences(context)\n'


class Tree:
    def __init__(self, tmp):
        self.root = Path(tmp)
        self.src = self.root / 'app/src/main/java/x'
        self.src.mkdir(parents=True)
        (self.root / 'scripts').mkdir()

    def write(self, name, text):
        (self.src / name).write_text(text, encoding='utf-8')

    def run(self, *args):
        m.ROOT = self.root
        m.BASELINE = self.root / 'scripts/p0_lint_baseline.json'
        original = m.scan
        m.scan = lambda root=self.root: original(root)
        out, err = io.StringIO(), io.StringIO()
        try:
            with redirect_stdout(out), redirect_stderr(err):
                code = m.main(list(args))
        finally:
            m.scan = original
        return code, out.getvalue() + err.getvalue()


class P0LintTest(unittest.TestCase):
    def test_rules_catch_the_two_real_crashes_and_the_usual_suspects(self):
        with tempfile.TemporaryDirectory() as tmp:
            t = Tree(tmp)
            t.write('A.kt', ZERO_WIDTH + HANDWRITING +
                    'val i = index.coerceIn(0, items.lastIndex)\n'
                    'val k = key!!\n'
                    'val f = list.first()\n'
                    'val per = total / items.size\n'
                    'val s = local ?: remember { State() }\n'
                    'val safe = x.coerceIn(0, 10)\n'
                    'val fine = index.coerceIn(0, items.lastIndex) // p0-ok: items 是写死的 5 项\n'
                    '// val commented = a!!\n')
            found = m.scan_file(t.src / 'A.kt')
            self.assertEqual([n for n, _ in found['var-range']], [1])
            self.assertEqual([n for n, _ in found['remember-cond']], [2])
            self.assertEqual([n for n, _ in found['empty-range']], [3])
            self.assertEqual([n for n, _ in found['not-null']], [4])
            self.assertEqual([n for n, _ in found['throwing']], [5])
            self.assertEqual([n for n, _ in found['div-size']], [6])
            self.assertEqual([n for n, _ in found['remember-elvis']], [7])

    def test_multi_line_and_qualified_remember_is_caught_like_the_real_1_16_11_crash(self):
        with tempfile.TemporaryDirectory() as tmp:
            t = Tree(tmp)
            t.write('A.kt', 'if (!floating && !expanded &&\n'
                            '    com.example.ui.rememberKeyboardInputPreferences(isDark).fillBlankAreas &&\n'
                            '    !sideControls) {}\n'
                            'val filled = !expanded &&\n'
                            '    (com.example.ui.rememberKeyboardInputPreferences(isDark).fillBlankAreas ||\n'
                            '        sideControls)\n'
                            'if (!isT9 && state.remembersEnglishOnEnter(input)) {}\n'
                            'val a = x ?: InputModes.rememberedModes(service)\n')
            found = m.scan_file(t.src / 'A.kt')
            self.assertEqual([n for n, _ in found['remember-cond']], [2, 5])
            self.assertNotIn('remember-elvis', found)

    def test_ratchet_blocks_a_new_hit_and_passes_when_counts_shrink(self):
        with tempfile.TemporaryDirectory() as tmp:
            t = Tree(tmp)
            t.write('A.kt', 'val k = key!!\nval j = other!!\n')
            self.assertEqual(t.run()[0], 2)  # no baseline yet
            self.assertEqual(t.run('--update')[0], 0)
            self.assertEqual(t.run()[0], 0)
            t.write('B.kt', ZERO_WIDTH)
            code, text = t.run()
            self.assertEqual(code, 1)
            self.assertIn('B.kt', text)
            self.assertIn('coerceIn(1.dp, maxWidth)', text)
            t.write('B.kt', '')
            t.write('A.kt', 'val k = key!!\n')
            code, text = t.run()
            self.assertEqual(code, 0)
            self.assertIn('少 1 处', text)

    def test_remember_after_short_circuit_can_never_enter_the_baseline(self):
        with tempfile.TemporaryDirectory() as tmp:
            t = Tree(tmp)
            t.write('A.kt', HANDWRITING)
            code, text = t.run('--update')
            self.assertEqual(code, 1)
            self.assertFalse((t.root / 'scripts/p0_lint_baseline.json').exists())
            # A hand-edited baseline that lists it does not help either.
            (t.root / 'scripts/p0_lint_baseline.json').write_text(
                json.dumps({'remember-cond': {'app/src/main/java/x/A.kt': 1}}), encoding='utf-8')
            self.assertEqual(t.run()[0], 1)

    def test_tests_are_not_scanned(self):
        with tempfile.TemporaryDirectory() as tmp:
            t = Tree(tmp)
            test_dir = t.root / 'app/src/test/java/x'
            test_dir.mkdir(parents=True)
            (test_dir / 'T.kt').write_text('val k = key!!\n', encoding='utf-8')
            self.assertEqual(m.scan(t.root), {})

    def test_jni_call_before_engine_setup_is_caught(self):
        # 12-14 模拟器：引擎没 setup 时读方案列表，librime 空指针，整个进程闪退。
        with tempfile.TemporaryDirectory() as tmp:
            t = Tree(tmp)
            jni = t.root / 'app/src/main/jni/librime_jni/rime_jni.cc'
            jni.parent.mkdir(parents=True)
            jni.write_text('void startup() {\n'
                           '    if (!rime) {  // p0-ok: startup 本身负责 setup\n'
                           '}\n'
                           'void getAvailableSchemas() {\n'
                           '    if (!rime) return;\n'
                           '    if (!rime || !text) return false;\n'
                           '    if (!rime || !initialized_) return;\n'
                           '    if (!rime || !session_id_) return "";\n'
                           '    if (!rime->select_schema(id, s)) return {};\n'
                           '    if (!rime::GetStore()->Set(x)) return false;\n'
                           '}\n', encoding='utf-8')
            found = m.scan(t.root)
            self.assertEqual([n for n, _ in found['jni-unready'][
                'app/src/main/jni/librime_jni/rime_jni.cc']], [5, 6])
            self.assertEqual(t.run('--update')[0], 1, '不许进基线')

    def test_real_rime_jni_has_no_unready_call(self):
        root = Path(__file__).resolve().parent.parent
        self.assertNotIn('jni-unready', m.scan(root))


if __name__ == '__main__':
    unittest.main()
