"""升级检查的比对部分：漏报就等于没查，这里逐项给它看丢了东西的样子。"""
import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import upgrade_check as m


class UpgradeCheckTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def prefs(self, name, body):
        folder = self.dir / name
        folder.mkdir()
        (folder / 'kime_settings.xml').write_text(f"<?xml version='1.0' encoding='utf-8'?><map>{body}</map>", encoding='utf-8')
        return m.read_prefs(folder)

    def test_a_changed_or_missing_setting_is_reported_and_a_new_one_is_not(self):
        old = self.prefs('old', '<boolean name="a" value="true" /><string name="b">乙</string><set name="c"><string>2</string><string>1</string></set>')
        same = self.prefs('same', '<string name="b">乙</string><boolean name="a" value="true" /><boolean name="new" value="true" />'
                                  '<set name="c"><string>1</string><string>2</string></set>')
        self.assertEqual(m.compare_prefs(old, same), [])
        changed = self.prefs('changed', '<boolean name="a" value="false" /><string name="b">乙</string>')
        self.assertEqual(len(m.compare_prefs(old, changed)), 2)
        self.assertEqual(len(m.compare_prefs(old, {})), 3)

    def test_control_characters_android_writes_are_read(self):
        old = self.prefs('ctl', '<string name="order">a&#31;b&#10;c</string><int name="n" value="3" />')
        self.assertEqual(set(old['kime_settings']), {'order', 'n'})
        other = self.prefs('ctl2', '<string name="order">a&#30;b&#10;c</string><int name="n" value="3" />')
        self.assertEqual(len(m.compare_prefs(old, other)), 1)

    def test_learning_may_grow_but_not_shrink_or_disappear(self):
        old = {'ni hao \t你好'.encode(): b'c=5 d=2 t=9', b'a \tb': b'c=1 d=1 t=1'}
        grown = {'ni hao \t你好'.encode(): b'c=6 d=2.5 t=10 l=1 r=2', b'a \tb': b'c=1 d=1 t=1', b'x \ty': b'c=1 d=1 t=1'}
        self.assertEqual(m.compare_userdb(old, grown), [])
        self.assertEqual(len(m.compare_userdb(old, {'ni hao \t你好'.encode(): b'c=1 d=2 t=9'})), 2)

    def test_clipboard_rows_are_read_with_their_flags(self):
        db = sqlite3.connect(self.dir / 'clipboard_history.db')
        db.execute('CREATE TABLE clipboard_entries (id INTEGER PRIMARY KEY, text TEXT, code TEXT, timestamp INTEGER, isPinned INTEGER, '
                   'isQuickSend INTEGER, consumed INTEGER, searchKey TEXT, fromDevice INTEGER, sensitive INTEGER, grouped INTEGER)')
        db.execute("INSERT INTO clipboard_entries VALUES (7,'文','k',1,1,0,0,'',0,0,1)")
        db.commit()
        db.close()
        self.assertEqual(m.read_clipboard(self.dir), {7: ('文', 'k', 1, 1, 0, 0, 0, 1)})
        self.assertEqual(m.read_clipboard(self.dir / 'none'), {})

    def test_a_half_lost_clipboard_must_keep_some_records_unchanged(self):
        whole = {1: ("一",), 2: ("二",), 3: ("三",)}
        self.assertIsNone(m.clipboard_salvage_problem(whole, {1: ("一",), 9: ("新",)}))
        self.assertIn("一条也没留下", m.clipboard_salvage_problem(whole, {}))
        self.assertIn("一条也没留下", m.clipboard_salvage_problem(whole, {9: ("新",)}))
        self.assertIn("编号 2", m.clipboard_salvage_problem(whole, {1: ("一",), 2: ("坏",)}))
        self.assertIsNone(m.clipboard_salvage_problem({}, {}))

    def test_which_files_are_the_users(self):
        for path in ('rime/custom_phrase.txt', 'rime/custom_phrase_t9.txt', 'rime/wubi86.custom.yaml', 'rime/user_mine.dict.yaml',
                     'rime/themes/a.json', 'cell-dictionaries/cell_abc.dict.yaml', 'custom-keyboard-layouts.json'):
            self.assertTrue(m.personal(path), path)
        for path in ('rime/build/rime_ice.table.bin', 'rime/rime_ice.dict.yaml', 'rime/rime_ice.userdb/000005.ldb',
                     'rime/user_cyime_cells_1.dict.yaml', 'cell-dictionaries/cell_builtin_x.dict.yaml', 'logs/a.txt'):
            self.assertFalse(m.personal(path), path)

    def test_every_switch_is_flipped_away_from_its_default(self):
        source = '''const val KEY_A = "a_key"
            getBoolean(KEY_A, true) getBoolean("b_key", false) getBoolean(KEY_A, default) getBoolean(UNKNOWN, true)'''
        self.assertEqual(m.flipped_switches(source), {'a_key': False, 'b_key': True})
        xml = ("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
               '    <boolean name="b_key" value="false" />\n    <string name="s">x&#31;y</string>\n</map>\n')
        (self.dir / 'f').mkdir()
        (self.dir / 'f/k.xml').write_text(m.flip(xml, {'a_key': False, 'b_key': True}), encoding='utf-8')
        self.assertEqual(m.read_prefs(self.dir / 'f')['k'],
                         {'s': ('string', 'x[31]y'), 'a_key': ('boolean', 'false'), 'b_key': ('boolean', 'true')})
        self.assertIn('x&#31;y', (self.dir / 'f/k.xml').read_text(encoding='utf-8'))


if __name__ == '__main__':
    unittest.main()


def test_incognito_turns_off_only_with_a_new_version():
    """无痕每次换版本都从关闭开始：版本号变了才允许升级后变成关的。"""
    old = {"kime_settings": {"incognito_mode": ("boolean", "true"),
                             "incognito_initialized_install": ("string", "1/20261638")}}
    upgraded = {"kime_settings": {"incognito_initialized_install": ("string", "1/20261644")}}
    assert m.compare_prefs(old, upgraded) == []
    same = {"kime_settings": {"incognito_initialized_install": ("string", "1/20261638")}}
    assert m.compare_prefs(old, same) != []
