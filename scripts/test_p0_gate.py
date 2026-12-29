"""Tests for scripts/p0_gate.py with a fake adb/gradle and a throwaway git repo.
Run: python scripts/test_p0_gate.py
No build, device or network access.
"""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest import mock

spec = importlib.util.spec_from_file_location('p0_gate', Path(__file__).with_name('p0_gate.py'))
m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)

EDIT = ('<node index="0" text="{text}" class="android.widget.EditText" package="com.cyletix.cyime" '
        'bounds="[100,200][900,280]" />')


class FakeRunner:
    def __init__(self, root, typed='你好', shown=True, crash='', unit_ok=True, slow='', measured=None, qemu='1', raw_first=0):
        self.root, self.typed, self.shown, self.crash, self.unit_ok = root, typed, shown, crash, unit_ok
        self.slow, self.measured = slow, measured
        self.qemu, self.raw_first = qemu, raw_first  # raw_first：词库还没编完，前几次只出字母
        self.calls = []
        self.dumps = 0
        self.default_ime = 'other.ime/.Service'

    def run(self, args, timeout=600, check=True, cwd=None):
        args = [str(a) for a in args]
        self.calls.append(args)
        out = ''
        if args[0] == 'git':
            out = subprocess.run(args, cwd=self.root, capture_output=True, text=True, check=True).stdout
        elif args[0] == 'adb' and args[1] == 'devices':
            out = 'List of devices attached\nTABLET\tdevice\nemulator-5554\tdevice\n'
        elif args[0] == 'adb' and 'shell' in args:
            cmd = args[args.index('shell') + 1:]
            if cmd[:2] == ['settings', 'get']:
                out = self.default_ime + '\n'
            elif cmd[:2] == ['ime', 'set']:
                self.default_ime = cmd[2]
            elif cmd[:2] == ['am', 'force-stop']:
                # 三星系统：默认输入法被强行停止后，默认自动切回系统自带的。
                self.default_ime = 'other.ime/.Service'
            elif cmd[:2] == ['ime', 'list']:
                out = 'other.ime/.Service\ncom.cyletix.cyime/com.kingzcheung.xime.service.XimeInputMethodService\n'
            elif cmd[0] == 'cat':
                self.dumps += 1
                text = '' if self.dumps <= 1 else 'nihao ' if self.dumps <= 1 + self.raw_first else self.typed
                out = '<hierarchy>' + EDIT.format(text=text) + '</hierarchy>'
            elif cmd[:2] == ['dumpsys', 'input_method']:
                # 点了输入框才弹；装包测延迟之前键盘得是收着的。
                tapped = any('tap' in c for c in self.calls)
                out = 'mInputShown=true' if self.shown and tapped else 'mInputShown=false'
            elif cmd[0] == 'getprop':
                out = self.qemu + '\n'
            elif cmd[0] == 'pidof':
                out = '1234\n'
            elif cmd[0] == 'logcat':
                out = self.crash
        elif any(a.endswith('driver.py') for a in args):
            out_dir = Path(args[args.index('--out-dir') + 1])
            sha = self.measured or m.digest(self.root / 'out/app-release.apk')
            for short in m.LATENCY_RUNS.values():
                (out_dir / f'latency-{short}.log').write_text('x', encoding='utf-8')
                (out_dir / f'meta-{short}.json').write_text(json.dumps({'apk_sha256': sha}), encoding='utf-8')
        elif any(a.endswith('latency_gate.py') for a in args) and '--out' in args:
            stats = {'keys': 200, 'median_ms': 21.0, 'p90_ms': 30.0}
            Path(args[args.index('--out') + 1]).write_text(json.dumps({
                'passed': not self.slow, 'failures': [self.slow] if self.slow else [],
                'runs': {n: {'all': stats} for n in m.LATENCY_RUNS}}), encoding='utf-8')
            return subprocess.CompletedProcess(args, 1 if self.slow else 0, '', '')
        elif any('testDebugUnitTest' in a for a in args) and not self.unit_ok:
            raise m.GateError('2 tests failed')
        return subprocess.CompletedProcess(args, 0, out, '')


class GateTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(); self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        (self.root / 'scripts').mkdir()
        (self.root / 'scripts/p0_tests.txt').write_text('# x\ncom.example.ZeroWidthTest\n', encoding='utf-8')
        (self.root / '.gitignore').write_text('/app/build/\n/out/\n')
        for args in (['init', '-q'], ['config', 'user.email', 't@example.invalid'], ['config', 'user.name', 't'],
                     ['add', '.'], ['commit', '-qm', 'fixture']):
            subprocess.run(['git', *args], cwd=self.root, check=True, capture_output=True)
        self.apk = self.root / 'out/app-release.apk'
        self.apk.parent.mkdir()
        self.apk.write_bytes(b'APK')
        self.driver = self.root / 'out/driver.py'
        self.driver.write_text('', encoding='utf-8')
        self.commit = subprocess.run(['git', 'rev-parse', 'HEAD'], cwd=self.root, capture_output=True,
                                     text=True, check=True).stdout.strip()

    def gate(self, runner, serial='TABLET'):
        return m.Gate(self.root, serial, [self.apk], runner=runner, log=lambda *_: None, latency_driver=self.driver)

    def run_gate(self, runner, serial='TABLET'):
        with mock.patch.object(m.time, 'sleep', lambda *_: None):
            return self.gate(runner, serial).run()

    def test_everything_passes_and_the_receipt_lets_this_apk_publish(self):
        runner = FakeRunner(self.root)
        receipt = self.run_gate(runner)
        self.assertTrue(receipt['passed'], receipt['steps'])
        artifact = dict(path=str(self.apk), sha256=m.digest(self.apk))
        m.check_receipt(self.root, self.commit, [artifact])
        with self.assertRaisesRegex(m.GateError, '冒烟'):
            m.check_receipt(self.root, self.commit, [dict(path='other.apk', sha256='0' * 64)])
        # Another commit has no receipt; a receipt edited to claim this commit for another is refused.
        with self.assertRaisesRegex(m.GateError, '没有 P0 门禁回执'):
            m.check_receipt(self.root, 'f' * 40, [artifact])
        receipt_file = m.receipt_path(self.root, self.commit)
        receipt_file.write_text(receipt_file.read_text(encoding='utf-8').replace(self.commit, 'f' * 40), encoding='utf-8')
        with self.assertRaisesRegex(m.GateError, '不是这个提交'):
            m.check_receipt(self.root, self.commit, [artifact])
        # The original input method is put back.
        self.assertIn(['adb', '-s', 'TABLET', 'shell', 'ime', 'set', 'other.ime/.Service'], runner.calls)
        # Never uninstalls, clears data, rotates or downgrades.
        flat = [' '.join(c) for c in runner.calls]
        for forbidden in ('uninstall', 'pm clear', 'user_rotation', 'monkey', 'install -r -d'):
            self.assertFalse(any(forbidden in c for c in flat), forbidden)

    def test_raw_letters_in_the_field_are_not_typing(self):
        receipt = self.run_gate(FakeRunner(self.root, typed='nihao '))
        self.assertFalse(receipt['passed'])
        self.assertEqual(receipt['steps']['smoke']['status'], 'failed')
        self.assertEqual(receipt['apks'], {})
        with self.assertRaisesRegex(m.GateError, 'P0 门禁没过：smoke'):
            m.check_receipt(self.root, self.commit, [dict(path=str(self.apk), sha256=m.digest(self.apk))])

    def test_keyboard_not_shown_or_crash_fails(self):
        self.assertFalse(self.run_gate(FakeRunner(self.root, shown=False))['passed'])
        crash = 'E AndroidRuntime: Process: com.cyletix.cyime, PID: 1234\n'
        self.assertFalse(self.run_gate(FakeRunner(self.root, crash=crash))['passed'])

    def test_slow_wrong_or_unmeasured_latency_blocks(self):
        artifact = dict(path=str(self.apk), sha256=m.digest(self.apk))
        receipt = self.run_gate(FakeRunner(self.root, slow='14键 全部键: 中位 37.0 ms > 上限 33'))
        self.assertFalse(receipt['passed'])
        self.assertIn('37.0', receipt['steps']['latency']['detail'])
        self.assertEqual(receipt['steps']['smoke']['status'], 'passed')
        self.assertFalse(self.run_gate(FakeRunner(self.root, measured='0' * 64))['passed'])
        self.assertTrue(self.run_gate(FakeRunner(self.root))['passed'])
        # p0 回执说过了、延迟回执没了或被换成别的包：照样不发。
        path = m.latency_receipt_path(self.root, self.commit)
        good = path.read_text(encoding='utf-8')
        path.write_text(good.replace(artifact['sha256'], '0' * 64), encoding='utf-8')
        with self.assertRaisesRegex(m.GateError, '不是要发的安装包'):
            m.check_receipt(self.root, self.commit, [artifact])
        path.unlink()
        with self.assertRaisesRegex(m.GateError, '延迟没测过'):
            m.check_receipt(self.root, self.commit, [artifact])
        self.driver.unlink()
        self.assertIn('驱动', self.run_gate(FakeRunner(self.root))['steps']['latency']['detail'])

    def test_latency_is_compared_with_the_last_release_not_the_last_build(self):
        def commit(tag=None):
            subprocess.run(['git', 'commit', '-q', '--allow-empty', '-m', 'x'], cwd=self.root, check=True)
            if tag:
                subprocess.run(['git', 'tag', tag], cwd=self.root, check=True)
            sha = subprocess.run(['git', 'rev-parse', 'HEAD'], cwd=self.root, capture_output=True, text=True, check=True).stdout.strip()
            path = m.latency_receipt_path(self.root, sha)
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps({'passed': True, 'runs': {}}), encoding='utf-8')
            return sha
        gate = self.gate(FakeRunner(self.root))
        self.assertIsNone(gate.latency_baseline(self.commit))
        nearest = commit()
        head = commit()
        self.assertEqual(nearest, gate.latency_baseline(head).stem)
        released = commit('1.0.0')
        commit()
        self.assertEqual(released, gate.latency_baseline(commit()).stem)

    def test_failed_unit_tests_fail_the_gate(self):
        receipt = self.run_gate(FakeRunner(self.root, unit_ok=False))
        self.assertFalse(receipt['passed'])
        self.assertEqual(receipt['steps']['unit']['status'], 'failed')

    def test_forbidden_device_is_never_touched(self):
        runner = FakeRunner(self.root)
        with mock.patch.dict(os.environ, {'CYIME_P0_FORBIDDEN_SERIALS': 'PHONE'}):
            receipt = self.run_gate(runner, serial='PHONE')
        self.assertFalse(receipt['passed'])
        self.assertFalse(any(c[:3] == ['adb', '-s', 'PHONE'] for c in runner.calls))

    def test_uncommitted_changes_get_no_receipt(self):
        (self.root / 'scripts/p0_tests.txt').write_text('changed\n', encoding='utf-8')
        with self.assertRaisesRegex(m.GateError, '没提交'):
            self.run_gate(FakeRunner(self.root))
        self.assertFalse(m.receipt_path(self.root, self.commit).exists())


    def run_substitute(self, runner, serial='emulator-5554'):
        gate = m.EmulatorGate(self.root, serial, [self.apk], runner=runner, log=lambda *_: None)
        with mock.patch.object(m.time, 'sleep', lambda *_: None):
            return gate.run()

    def test_emulator_substitute_never_lets_anything_publish(self):
        result = self.run_substitute(FakeRunner(self.root, raw_first=2))
        self.assertTrue(result['substitutePassed'], result['steps'])
        self.assertEqual(result['kind'], m.SUBSTITUTE_KIND)
        self.assertEqual(result['steps']['latency']['status'], 'not-run')
        self.assertNotIn('passed', result)
        artifact = dict(path=str(self.apk), sha256=m.digest(self.apk))
        with self.assertRaisesRegex(m.GateError, '没有 P0 门禁回执'):
            m.check_receipt(self.root, self.commit, [artifact])
        # 挪到正式回执的位置、补上正式回执的字段，照样不认。
        path = m.receipt_path(self.root, self.commit)
        path.parent.mkdir(parents=True, exist_ok=True)
        forged = dict(result, passed=True, gateVersion=m.GATE_VERSION, apks={artifact['sha256']: {'smoke': 'passed'}})
        path.write_text(json.dumps(forged), encoding='utf-8')
        with self.assertRaisesRegex(m.GateError, '不是测试设备上的'):
            m.check_receipt(self.root, self.commit, [artifact])

    def test_emulator_substitute_fails_like_the_gate(self):
        for runner in (FakeRunner(self.root, shown=False), FakeRunner(self.root, unit_ok=False),
                       FakeRunner(self.root, crash='E AndroidRuntime: Process: com.cyletix.cyime, PID: 1234\n')):
            self.assertFalse(self.run_substitute(runner)['substitutePassed'])
        with mock.patch.object(m, 'FIRST_START_SECONDS', -1):  # 一直只出字母
            self.assertFalse(self.run_substitute(FakeRunner(self.root, typed='nihao '))['substitutePassed'])

    def test_emulator_substitute_wants_the_whole_word_twice(self):
        """词库刚编好的那一刻正打到一半，出来的是「哦」（2026-12-22）：要等到「你好」，再打一遍还得是「你好」。"""
        for outputs, passed in ((['哦', '你好', '你好'], True), (['你好', '哦'], False)):
            texts = iter(outputs)
            with mock.patch.object(m.Gate, 'type_nihao', lambda _gate: next(texts)):
                self.assertEqual(self.run_substitute(FakeRunner(self.root))['substitutePassed'], passed, outputs)
        with mock.patch.object(m, 'FIRST_START_SECONDS', -1), mock.patch.object(m.Gate, 'type_nihao', lambda _gate: '哦'):
            self.assertFalse(self.run_substitute(FakeRunner(self.root))['substitutePassed'])

    def test_emulator_substitute_touches_only_emulators(self):
        for runner, serial in ((FakeRunner(self.root), 'TABLET'), (FakeRunner(self.root, qemu='0'), 'emulator-5554')):
            result = self.run_substitute(runner, serial)
            self.assertFalse(result['substitutePassed'])
            self.assertFalse(any('install' in c for c in runner.calls))


if __name__ == '__main__':
    unittest.main()
