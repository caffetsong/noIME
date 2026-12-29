"""Offline tests for the packager core: python -B scripts/packager/test_packager.py"""
from pathlib import Path
from hashlib import sha256
from io import BytesIO
import json
import sys
import tempfile
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import cyime_packager as cp  # noqa: E402

GRADLE = '''android {
    defaultConfig {
        // versionCode = 1 comment
        versionCode = 20261136
        versionName = "1.12.13"
    }
}
'''


class VersionTest(unittest.TestCase):
    def test_bump(self):
        self.assertEqual(cp.bumped("1.12.13", 20261136, "patch"), ("1.12.14", 20261137))
        self.assertEqual(cp.bumped("1.12.13", 20261136, "minor"), ("1.13.0", 20261137))

    def test_write_version_only_touches_literals(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            (root / "app").mkdir()
            (root / "app/build.gradle.kts").write_text(GRADLE, encoding="utf-8")
            cp.write_version(root, "1.12.14", 20261137)
            text = (root / "app/build.gradle.kts").read_text(encoding="utf-8")
            self.assertIn('versionName = "1.12.14"', text)
            self.assertIn("versionCode = 20261137", text)
            self.assertIn("// versionCode = 1 comment", text)

    def test_needs_bump_reads_both_tools(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            (root / "app").mkdir()
            (root / "app/build.gradle.kts").write_text(GRADLE, encoding="utf-8")
            self.assertFalse(cp.needs_bump(root))
            cp.ad.write_json(root / ".gradle/auto-deliver/state.json", {"deliveredVersions": {"20261136": "1.12.13"}})
            self.assertTrue(cp.needs_bump(root))
            cp.write_version(root, "1.12.14", 20261137)
            self.assertFalse(cp.needs_bump(root))

    def test_built_but_not_installed_package_uses_up_the_version(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            (root / "app").mkdir()
            (root / "app/build.gradle.kts").write_text(GRADLE, encoding="utf-8")
            cp.ad.write_json(root / ".gradle/packager/state.json", {"outputs": {"20261136": {"share": "aa"}}})
            self.assertFalse(cp.needs_bump(root, "share"))   # same options again: keep the version
            self.assertTrue(cp.needs_bump(root, "mine"))     # different content: new version


class PackagedInputDataTest(unittest.TestCase):
    def inspect(self, extra=None):
        base = b"shared association table"
        entries = {
            "assets/association/lccc-base-v1.bin": base,
            "assets/association/lccc-base-v1.manifest.json":
                json.dumps({"sha256": sha256(base).hexdigest(), "source": ["fixture corpus"]}),
            "assets/cell_dictionaries/cell_builtin_test.dict.yaml": b"words",
        }
        entries.update(extra or {})
        data = BytesIO()
        with ZipFile(data, "w") as archive:
            for name, value in entries.items():
                archive.writestr(name, value)
        with ZipFile(data) as archive:
            return cp.inspect_input_data(archive)

    def test_light_and_private_presets_must_match_actual_files(self):
        light = self.inspect()
        model, gloss = b"model", b"gloss"
        hashes = (sha256(model).hexdigest(), sha256(gloss).hexdigest())
        private = self.inspect({"assets/rime_chinese/t9_ngram.lm": model, "assets/gloss/cyime_gloss-private.tsv": gloss})
        cp.check_input_data(light, None, None)
        cp.check_input_data(private, *hashes)
        self.assertEqual(private["associationSources"], ["fixture corpus"])
        self.assertEqual(private["builtinCellDictionaries"], ["cell_builtin_test.dict.yaml"])
        for actual, expected in ((light, hashes), (private, (None, None)), (private, (hashes[0], "wrong"))):
            with self.assertRaises(cp.DeliveryError):
                cp.check_input_data(actual, *expected)

    def test_wrong_public_table_and_bundled_device_learning_are_rejected(self):
        for entry in ("assets/association/lccc-base-v1.bin", "assets/user_ngram_cache.json",
                      "assets/example.learning.json", "assets/learning-profiles/active.json"):
            with self.subTest(entry=entry), self.assertRaises(cp.DeliveryError):
                cp.check_input_data(self.inspect({entry: b"unexpected"}), None, None)

    def test_cylm_is_checked_even_when_private_gloss_is_permitted(self):
        data = self.inspect({"assets/rime_chinese/cylm_model": b"private"})
        cp.check_input_data(data, None, None, {"cylm_model": sha256(b"private").hexdigest()})
        with self.assertRaises(cp.DeliveryError):
            cp.check_input_data(data, None, None)


class StagingTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name)
        (self.root / "app/src/main/assets/rime_chinese").mkdir(parents=True)
        self.model = self.root / "model.lm"
        self.model.write_bytes(b"model-a")
        self.target = self.root / cp.T9_TARGET
        self.work = self.root / ".gradle/packager"

    def tearDown(self):
        self.dir.cleanup()

    def test_stages_and_removes(self):
        with cp.Staging(self.root, self.model, self.work):
            self.assertEqual(self.target.read_bytes(), b"model-a")
        self.assertFalse(self.target.exists())
        self.assertTrue(self.model.is_file())

    def test_removes_on_error(self):
        with self.assertRaises(RuntimeError):
            with cp.Staging(self.root, self.model, self.work):
                raise RuntimeError("build failed")
        self.assertFalse(self.target.exists())

    def test_keeps_someone_elses_identical_model(self):
        self.target.write_bytes(b"model-a")
        with cp.Staging(self.root, self.model, self.work):
            pass
        self.assertTrue(self.target.exists())

    def test_refuses_foreign_model(self):
        self.target.write_bytes(b"other")
        with self.assertRaises(cp.DeliveryError):
            with cp.Staging(self.root, self.model, self.work):
                pass
        self.assertEqual(self.target.read_bytes(), b"other")
        with self.assertRaises(cp.DeliveryError):
            with cp.Staging(self.root, None, self.work):
                pass

    def test_cleans_interrupted_run(self):
        staging = cp.Staging(self.root, self.model, self.work)
        staging.__enter__()  # simulate a killed process: no __exit__
        self.assertTrue(self.target.exists())
        with cp.Staging(self.root, None, self.work):
            self.assertFalse(self.target.exists())

    def test_rerank_stages_and_verifies_both_files(self):
        onnx = self.root / "t9_rerank.onnx"
        vocab = self.root / "t9_rerank.vocab"
        onnx.write_bytes(b"onnx-int8")
        vocab.write_bytes(b"vocab-8000")
        with cp.RerankStaging(self.root, (onnx, vocab), self.work) as rs:
            self.assertEqual((self.root / cp.RERANK_ONNX_TARGET).read_bytes(), b"onnx-int8")
            self.assertEqual((self.root / cp.RERANK_VOCAB_TARGET).read_bytes(), b"vocab-8000")
            data = PackagedInputDataTest().inspect({
                "assets/rime_chinese/t9_rerank.onnx": b"onnx-int8",
                "assets/rime_chinese/t9_rerank.vocab": b"vocab-8000",
            })
            cp.check_input_data(data, None, None, None, rs.sha256)
            with self.assertRaises(cp.DeliveryError):
                cp.check_input_data(data, None, None)
        self.assertFalse((self.root / cp.RERANK_ONNX_TARGET).exists())
        self.assertFalse((self.root / cp.RERANK_VOCAB_TARGET).exists())


class BanksTest(unittest.TestCase):
    """Handwriting banks are pushed after install; problems never fail the install."""
    def fake(self, directory, fail=False):
        calls = []
        def run(args, **_):
            calls.append(args)
            if fail:
                raise cp.DeliveryError("adb: device offline")
            return ""
        me = type("P", (), {})()
        me.config = {"handwritingBanks": {"dir": str(directory), "deviceDir": "/sdcard/x"}}
        me.r = type("R", (), {"run": staticmethod(run)})()
        me.adb, me.serial, me.stage = "adb", "S1", lambda name: None
        return me, calls

    def test_missing_folder_is_reported(self):
        me, calls = self.fake(Path(tempfile.gettempdir()) / "no-such-banks-dir")
        self.assertIn("未放置", cp.Packager.push_banks(me))
        self.assertEqual(calls, [])

    def test_push_and_failure(self):
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "english.tsv").write_text("a")
            me, calls = self.fake(d)
            self.assertIn("已放到设备", cp.Packager.push_banks(me))
            self.assertEqual(calls[1][-1], "/sdcard/x/english.tsv")
            me, _ = self.fake(d, fail=True)
            self.assertIn("推送失败", cp.Packager.push_banks(me))


class UploadTest(unittest.TestCase):
    def test_rejects_private_and_bad_names(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            private = root / ".codex-artifacts/chat.txt"
            private.parent.mkdir()
            private.write_text("x")
            with self.assertRaises(cp.DeliveryError):
                cp.ResourceUploader(root, "models", [private], [], False, False, True)
            ok = root / "a.lm"
            ok.write_text("x")
            with self.assertRaises(cp.DeliveryError):
                cp.ResourceUploader(root, "models", [ok], ["九键.lm"], False, False, True)
            cp.ResourceUploader(root, "models", [ok], ["t9-a.lm"], False, False, True)


class ArgsTest(unittest.TestCase):
    def test_preset_then_overrides(self):
        config = {"presets": {"p": {"build_type": "release", "t9_model": "m.lm", "exclude_dicts": ["x"], "install": True}}}
        parser_args = dict(preset="p", build_type="debug", offline_models=None, t9_model="none", exclude_dicts=[],
                           no_install=True, serial=None, rebuild=None, bump=None, publish=None, latest=None,
                           not_latest=False, prerelease=None, notes=None, yes=None, dry_run=True, check=None)
        opts = cp.build_options_from_args(type("A", (), parser_args)(), config)
        self.assertEqual(opts.build_type, "debug")
        self.assertEqual(opts.t9_model, "none")
        self.assertEqual(opts.exclude_dicts, ("x",))
        self.assertFalse(opts.install)

    def test_self_use_and_public_release_output_directories_never_collide(self):
        config = cp.load_config(cp.ROOT)
        lite = cp.BuildOptions(**cp.apply_preset("轻量发布包", config))
        full = cp.BuildOptions(**cp.apply_preset("完整发布包", config))
        device = cp.BuildOptions(**cp.apply_preset("装到我的设备", config))
        elder = cp.BuildOptions(**cp.apply_preset("老人包", config))
        friend = cp.BuildOptions(**cp.apply_preset("朋友包", config))

        self.assertTrue(cp.is_public_release_options(lite))
        self.assertTrue(cp.is_public_release_options(full))
        self.assertFalse(cp.is_public_release_options(device))
        self.assertFalse(cp.is_public_release_options(elder))
        self.assertFalse(cp.is_public_release_options(friend))

        self.assertEqual(cp.output_subdir("1.16.14", "release", lite), "editions/1.16.14/standard/release")
        self.assertEqual(cp.output_subdir("1.16.14", "release", full), "editions/1.16.14/full/release")
        self.assertEqual(cp.output_subdir("1.16.14", "release", device), "personal/1.16.14/device/release")
        self.assertEqual(cp.output_subdir("1.16.14", "release", elder), "personal/1.16.14/elder/release")
        self.assertEqual(cp.output_subdir("1.16.14", "release", friend), "personal/1.16.14/friend/release")

        # Even without dev_tools, staging a T9 model into a non-offline build routes to personal/ so standard/ stays clean.
        custom_t9 = cp.BuildOptions(build_type="release", offline_models=False, t9_model="@best_public")
        self.assertFalse(cp.is_public_release_options(custom_t9))
        self.assertEqual(cp.output_subdir("1.16.14", "release", custom_t9), "personal/1.16.14/device/release")

        # Overriding full release preset with @best_private or non-@best_public T9/rerank must never classify as public.
        private_full = cp.BuildOptions(**(cp.apply_preset("完整发布包", config) | {"t9_model": "@best_private"}))
        self.assertFalse(cp.is_public_release_options(private_full))
        self.assertEqual(cp.output_subdir("1.16.14", "release", private_full), "personal/1.16.14/full/release")
        with self.assertRaises(cp.DeliveryError):
            cp.Packager(cp.ROOT, cp.BuildOptions(**(cp.apply_preset("完整发布包", config) | {"t9_model": "@best_private", "publish": True})), config=config)


class P0GateTest(unittest.TestCase):
    def test_parse_dexdump_registers_blocks_257_param_method_and_ignores_zero_arg(self):
        sample = """
  Class descriptor  : 'Lcom/kingzcheung/xime/ui/keyboard/KeyboardCallbacks;'
    #0              : (in Lcom/kingzcheung/xime/ui/keyboard/KeyboardCallbacks;)
      name          : '<clinit>'
      registers     : 310
      ins           : 0
    #1              : (in Lcom/kingzcheung/xime/ui/keyboard/KeyboardCallbacks;)
      name          : 'invoke'
      registers     : 253
      ins           : 4
"""
        max_reg, fatals, warns = cp.parse_dexdump_registers(sample)
        self.assertEqual(max_reg, 253)
        self.assertEqual(fatals, [])
        self.assertEqual(len(warns), 1)

        bad = sample + """
  Class descriptor  : 'Lcom/kingzcheung/xime/ui/keyboard/BrokenLambda;'
    #0              : (in Lcom/kingzcheung/xime/ui/keyboard/BrokenLambda;)
      name          : 'invoke'
      registers     : 257
      ins           : 2
"""
        max_reg2, fatals2, _ = cp.parse_dexdump_registers(bad)
        self.assertEqual(max_reg2, 257)
        self.assertEqual(len(fatals2), 1)
        self.assertIn("BrokenLambda;.invoke (registers=257, ins=2)", fatals2[0])

    def test_check_apk_r8_registers_extracts_dex_and_raises_on_overflow(self):
        with tempfile.TemporaryDirectory() as d:
            apk = Path(d) / "CyIME-test-arm64-v8a.apk"
            with ZipFile(apk, "w") as zf:
                zf.writestr("classes.dex", b"fake-dex-1")
                zf.writestr("classes2.dex", b"fake-dex-2")
            outputs = [
                "Class descriptor : 'LA;'\n  name : 'ok'\n  registers : 240\n  ins : 3\n",
                "Class descriptor : 'LB;'\n  name : 'boom'\n  registers : 258\n  ins : 1\n",
            ]
            idx = 0
            def fake_run(cmd, **_):
                nonlocal idx
                out = outputs[idx]
                idx += 1
                return out
            runner = type("R", (), {"run": staticmethod(fake_run)})()
            with self.assertRaises(cp.DeliveryError):
                cp.check_apk_r8_registers(Path("dexdump"), apk, runner)

    def test_p0_safety_gate_records_commit_receipt_and_reuses_same_commit(self):
        with tempfile.TemporaryDirectory() as d:
            work = Path(d) / ".gradle/packager"
            calls = []
            def fake_run(cmd, **_):
                calls.append(cmd)
                return "BUILD SUCCESSFUL"
            me = type("P", (), {
                "work": work,
                "root": Path(d),
                "commit": "abcdef1234567890",
                "version": "1.16.11",
                "r": type("R", (), {"run": staticmethod(fake_run)})(),
            })()
            cp.Packager.p0_safety_gate(me)
            self.assertEqual(len(calls), 1)
            cp.Packager.p0_safety_gate(me)
            self.assertEqual(len(calls), 1)  # reused for identical commit
            me.commit = "1111111122222222"
            cp.Packager.p0_safety_gate(me)
            self.assertEqual(len(calls), 2)  # re-runs when commit changes

    def test_release_suite_picks_up_every_gate_test_by_name(self):
        with tempfile.TemporaryDirectory() as d:
            base = Path(d) / "app/src/test/java/com/x"
            base.mkdir(parents=True)
            for name in ("NewThingGateTest", "FooGuardTest", "BarMatrixTest", "BazCoverageTest", "PlainTest"):
                (base / f"{name}.kt").write_text(f"package com.x\n\nclass {name}\n", encoding="utf-8")
            suite = cp.release_test_suite(Path(d), "p1")
            for name in ("NewThingGateTest", "FooGuardTest", "BarMatrixTest", "BazCoverageTest"):
                self.assertIn(f"com.x.{name}", suite)
            self.assertNotIn("com.x.PlainTest", suite)
            for listed in cp.P0_SAFETY_TEST_CLASSES + cp.P1_REGRESSION_TEST_CLASSES:
                self.assertIn(listed, suite)
            self.assertEqual(len(suite), len(set(suite)))

    def test_p0_safety_gate_reruns_when_a_gate_test_is_added(self):
        with tempfile.TemporaryDirectory() as d:
            calls = []
            me = type("P", (), {
                "work": Path(d) / ".gradle/packager", "root": Path(d), "commit": "abcdef1234567890", "version": "1.16.12",
                "r": type("R", (), {"run": staticmethod(lambda cmd, **_: calls.append(cmd) or "OK")})(),
            })()
            cp.Packager.p0_safety_gate(me)
            base = Path(d) / "app/src/test/java/com/x"
            base.mkdir(parents=True)
            (base / "LateGateTest.kt").write_text("package com.x\nclass LateGateTest\n", encoding="utf-8")
            cp.Packager.p0_safety_gate(me)
            self.assertEqual(len(calls), 2)
            self.assertIn("com.x.LateGateTest", calls[1])

    def test_classify_release_blast_radius_tiers_low_medium_high(self):
        low = cp.classify_release_blast_radius([
            "app/src/main/java/com/kingzcheung/xime/ui/keyboard/FloatingKeyboardContainer.kt",
            "app/src/test/java/com/kingzcheung/xime/ui/render/ExtremeGeometryFuzzTest.kt",
        ])
        self.assertEqual(low["tier"], "LOW")
        self.assertEqual(low["coreFiles"], 1)
        self.assertEqual(low["arteries"], ["keyboard_ui"])

        med = cp.classify_release_blast_radius([
            "app/src/main/java/com/kingzcheung/xime/ui/keyboard/KeyButton.kt",
            "app/src/main/java/com/kingzcheung/xime/service/XimeInputMethodService.kt",
        ])
        self.assertEqual(med["tier"], "MEDIUM")

        high = cp.classify_release_blast_radius(
            [f"app/src/main/java/com/kingzcheung/xime/ui/keyboard/F{i}.kt" for i in range(15)]
            + [f"app/src/main/java/com/kingzcheung/xime/service/S{i}.kt" for i in range(10)]
        )
        self.assertEqual(high["tier"], "HIGH")
        self.assertEqual(high["coreFiles"], 25)


if __name__ == "__main__":
    unittest.main()
