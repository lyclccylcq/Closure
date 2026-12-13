#!/usr/bin/env python3
"""Import pinned personal-use UI icons only. No plugin, font or audio files are read."""
from hashlib import sha1, sha256
import argparse
import json
from pathlib import Path
import os
import tempfile
import uuid

ROOT = Path(__file__).resolve().parents[1]
ROLES = {
    'new-session': ('dsh-closure-skin', 'src/icons/plus.png'),
    'folder-open': ('dsh-closure-skin', 'src/icons/folder-open-light-glow.png'),
    'folder-closed': ('dsh-closure-skin', 'src/icons/folder-closed-light-glow.png'),
    'brand': ('dsh-closure-skin', 'src/icons/logo-glow.png'),
    'refresh': ('dsh-closure-skin', 'src/icons/refresh-trim.png'),
    'more': ('dsh-closure-skin', 'src/icons/more-trim.png'),
    'settings-bat': ('dsh-closure-skin', 'src/icons/perm-full.png'),
}

ACCENTS = {
    'memory': ('dsh-closure-skin', 'src/icons/plugin-cat.png'),
    'reset-watch': ('dsh-closure-skin', 'src/icons/bot-trim.png'),
    'add-project': ('dsh-closure-skin', 'src/icons/add-workspace-dark-trim.png'),
    'read-only': ('dsh-closure-skin', 'src/icons/perm-lock.png'),
}

def git_blob(data):
    return sha1(b'blob ' + str(len(data)).encode() + b'\0' + data).hexdigest()

def verified_file(root, relative, expected):
    root = Path(root).resolve(strict=True)
    path = (root / relative).resolve(strict=True)
    if not path.is_relative_to(root) or path.stat().st_size > 1024 * 1024:
        raise ValueError('Asset escapes its source or exceeds size limit')
    data = path.read_bytes()
    if git_blob(data) != expected:
        raise ValueError('Asset differs from pinned public Git blob: ' + relative)
    if relative.endswith('.png') and not data.startswith(b'\x89PNG\r\n\x1a\n'):
        raise ValueError('Expected a PNG icon')
    return path, data

def import_assets(skin, output, pins=None, *, accents=False):
    pins = pins or json.loads((ROOT / 'docs/art/workbench-assets.json').read_text())
    roots = {'dsh-closure-skin': skin}
    output = Path(output).resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.theme-import-', dir=output.parent) as temporary:
        bundle = Path(temporary) / 'theme'; bundle.mkdir()
        records = ['version=2', 'skin.commit=' + pins['dsh-closure-skin']['commit']]
        for role, (repo, relative) in (ACCENTS if accents else ROLES).items():
            entry = next(value for value in pins[repo]['files'] if value['path'] == relative)
            source, data = verified_file(roots[repo], relative, entry['sha'])
            target = bundle / (role + '.png')
            target.write_bytes(data)
            records += ['asset.' + role + '.file=' + target.name,
                        'asset.' + role + '.sha256=' + sha256(target.read_bytes()).hexdigest(),
                        'source.' + role + '.git_blob=' + entry['sha'],
                        'source.' + role + '.sha256=' + sha256(data).hexdigest()]
        (bundle / 'theme.properties').write_text('\n'.join(records) + '\n', encoding='ascii')
        (bundle / 'NOTICE.txt').write_text('Personal local use only. Game artwork are not covered by MIT.\n'
             'Source: fengshiyangrouguan/dsh-closure-skin.\n'
             'See their LICENSE/NOTICE.md and Closure docs/art/README.md.\n', encoding='ascii')
        backup = None
        if output.exists():
            backup = output.with_name(output.name + '.previous-' + uuid.uuid4().hex[:8])
            os.replace(output, backup)
        try:
            os.replace(bundle, output)
        except BaseException:
            if backup is not None: os.replace(backup, output)
            raise
    return output

def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--skin', required=True, type=Path)
    parser.add_argument('--pet', type=Path, help='Legacy argument; ignored by the icons-only importer')
    parser.add_argument('--accents', action='store_true', help='Import only the four optional workbench icons')
    parser.add_argument('--output', type=Path)
    args = parser.parse_args(argv)
    output = args.output or Path.home() / '.closure/assets/workbench' / ('accents' if args.accents else 'theme')
    print('Imported curated local UI icons to', import_assets(args.skin, output, accents=args.accents))
    return 0

if __name__ == '__main__':
    raise SystemExit(main())
