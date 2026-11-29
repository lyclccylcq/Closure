"""Synthetic-only import checks; no game artwork or voice audio is required by CI."""
from pathlib import Path
import importlib.util
import hashlib
import json
import tempfile
import unittest
import wave

MODULE = Path(__file__).resolve().parents[1] / 'import_workbench_assets.py'
spec = importlib.util.spec_from_file_location('workbench_assets', MODULE)
assets = importlib.util.module_from_spec(spec); spec.loader.exec_module(assets)

class WorkbenchAssetsTests(unittest.TestCase):
    def test_pinned_subset_excludes_fonts_plugin_code_and_voice_samples(self):
        self.assertEqual(set(assets.ROLES), {'new-session','folder-open','folder-closed','brand','refresh','more','click','coin'})
        for repo, path in assets.ROLES.values():
            self.assertTrue(path.startswith(('src/icons/', 'assets/audio/')))
            self.assertNotIn('/voice/', path)
        pins = json.loads((assets.ROOT/'docs/art/workbench-assets.json').read_text())
        for repo, path in assets.ROLES.values():
            self.assertTrue(any(row['path'] == path and len(row['sha']) == 40 for row in pins[repo]['files']))

    def test_import_verifies_every_blob_converts_effects_and_does_not_replace_other_assets(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); roots = {name:root/name for name in ['dsh-closure-skin','dsh-closure-pet']}
            pins = {name:{'commit':'0'*40,'files':[]} for name in roots}
            for key, (repo, relative) in assets.ROLES.items():
                data = (b'OggS-synthetic-ui-effect' if relative.endswith('.ogg') else b'\x89PNG\r\n\x1a\n-synthetic-icon') + key.encode()
                file = roots[repo]/relative; file.parent.mkdir(parents=True,exist_ok=True); file.write_bytes(data)
                pins[repo]['files'].append({'path':relative,'sha':assets.git_blob(data)})
            output = root/'installed/theme'; output.parent.mkdir(); (output.parent/'idle.properties').write_text('preserved')
            converted=[]
            def convert(source,target):
                converted.append(source.name)
                with wave.open(str(target),'wb') as audio:
                    audio.setparams((1,2,44100,0,'NONE','not compressed'));audio.writeframes(b'\0\0'*441)
            assets.import_assets(roots['dsh-closure-skin'],roots['dsh-closure-pet'],output,pins,convert)
            self.assertEqual(set(converted), {'click.ogg','coin.ogg'})
            self.assertEqual((output.parent/'idle.properties').read_text(),'preserved')
            self.assertIn('asset.coin.sha256=',(output/'theme.properties').read_text())
            self.assertEqual(len(list(output.glob('*.png'))),6)
            self.assertEqual(len(list(output.glob('*.wav'))),2)
            damaged=roots['dsh-closure-skin']/'src/icons/plus.png'; damaged.write_bytes(b'not pinned')
            before=(output/'theme.properties').read_bytes()
            with self.assertRaises(ValueError):assets.import_assets(roots['dsh-closure-skin'],roots['dsh-closure-pet'],output,pins,convert)
            self.assertEqual((output/'theme.properties').read_bytes(),before)

    def test_source_escape_is_rejected_before_reading_an_unapproved_file(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);source=root/'source';source.mkdir();(root/'outside.png').write_bytes(b'synthetic')
            with self.assertRaises(ValueError):assets.verified_file(source,'../outside.png','0'*40)

if __name__ == '__main__':unittest.main()
