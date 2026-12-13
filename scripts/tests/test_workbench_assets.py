"""Synthetic icons only: the importer must never read audio, fonts or plugin code."""
from pathlib import Path
import importlib.util
import json
import tempfile
import unittest

MODULE=Path(__file__).resolve().parents[1]/'import_workbench_assets.py'
spec=importlib.util.spec_from_file_location('workbench_assets',MODULE)
assets=importlib.util.module_from_spec(spec);spec.loader.exec_module(assets)

class WorkbenchAssetsTests(unittest.TestCase):
    def test_curated_icons_include_the_pinned_bat_and_exclude_audio(self):
        self.assertEqual(set(assets.ROLES),{'new-session','folder-open','folder-closed','brand','refresh','more','settings-bat'})
        pins=json.loads((assets.ROOT/'docs/art/workbench-assets.json').read_text())
        for repo,path in assets.ROLES.values():
            self.assertEqual(repo,'dsh-closure-skin');self.assertTrue(path.startswith('src/icons/'));self.assertTrue(path.endswith('.png'))
            self.assertTrue(any(row['path']==path and len(row['sha'])==40 for row in pins[repo]['files']))
        bat=next(row for row in pins['dsh-closure-skin']['files'] if row['path']=='src/icons/perm-full.png')
        self.assertEqual(bat['sha'],'fe9a2ec4de6db450a95e35f905dc31d0d6672272')

    def test_import_checks_hashes_keeps_prior_assets_and_imports_no_sounds(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);skin=root/'skin';pins={'dsh-closure-skin':{'commit':'0'*40,'files':[]}}
            for key,(repo,relative) in assets.ROLES.items():
                data=b'\x89PNG\r\n\x1a\n-synthetic-'+key.encode();file=skin/relative;file.parent.mkdir(parents=True,exist_ok=True);file.write_bytes(data)
                pins[repo]['files'].append({'path':relative,'sha':assets.git_blob(data)})
            output=root/'installed/theme';output.mkdir(parents=True);(output/'click.wav').write_bytes(b'old-synthetic-sound')
            (output.parent/'idle.properties').write_text('preserved')
            assets.import_assets(skin,output,pins)
            self.assertEqual((output.parent/'idle.properties').read_text(),'preserved');self.assertEqual(len(list(output.glob('*.png'))),7)
            self.assertFalse(list(output.glob('*.wav')));self.assertFalse(list(output.glob('*.ogg')))
            self.assertEqual(len(list(output.parent.glob('theme.previous-*'))),1)
            before=(output/'theme.properties').read_bytes();(skin/'src/icons/plus.png').write_bytes(b'damaged')
            with self.assertRaises(ValueError):assets.import_assets(skin,output,pins)
            self.assertEqual(before,(output/'theme.properties').read_bytes())

    def test_optional_icons_are_pinned_and_separate_from_the_seven_icon_theme(self):
        self.assertEqual(set(assets.ACCENTS), {'memory', 'reset-watch', 'add-project', 'read-only'})
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            pins = json.loads((assets.ROOT / 'docs/art/workbench-assets.json').read_text())
            for name, (repo, relative) in assets.ACCENTS.items():
                pin = next(row for row in pins[repo]['files'] if row['path'] == relative)
                self.assertRegex(pin['sha'], '^[0-9a-f]{40}_is_rejected_before_reading_unapproved_files(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);source=root/'source';source.mkdir();(root/'outside.png').write_bytes(b'synthetic')
            with self.assertRaises(ValueError):assets.verified_file(source,'../outside.png','0'*40)

if __name__=='__main__':unittest.main()
)
                data = b'\x89PNG\r\n\x1a\n' + name.encode()
                file = root / relative
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(data)
                pin['sha'] = assets.git_blob(data)
            theme = root / 'theme'
            theme.mkdir()
            (theme / 'custom').write_text('keep')
            output = assets.import_assets(root, root / 'accents', pins, accents=True)
            self.assertEqual({path.stem for path in output.glob('*.png')}, set(assets.ACCENTS))
            self.assertEqual((theme / 'custom').read_text(), 'keep')
            self.assertIn('asset.memory.sha256=', (output / 'theme.properties').read_text())

    def test_source_escape_is_rejected_before_reading_unapproved_files(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);source=root/'source';source.mkdir();(root/'outside.png').write_bytes(b'synthetic')
            with self.assertRaises(ValueError):assets.verified_file(source,'../outside.png','0'*40)

if __name__=='__main__':unittest.main()
