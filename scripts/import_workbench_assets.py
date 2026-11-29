#!/usr/bin/env python3
"""Import a pinned, personal-use icon/SFX subset. No plugin code, fonts or voices are read."""
from hashlib import sha1, sha256
import argparse
import json
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import uuid
import wave

ROOT = Path(__file__).resolve().parents[1]
ROLES = {
    'new-session': ('dsh-closure-skin', 'src/icons/plus.png'),
    'folder-open': ('dsh-closure-skin', 'src/icons/folder-open-light-glow.png'),
    'folder-closed': ('dsh-closure-skin', 'src/icons/folder-closed-light-glow.png'),
    'brand': ('dsh-closure-skin', 'src/icons/logo-glow.png'),
    'refresh': ('dsh-closure-skin', 'src/icons/refresh-trim.png'),
    'more': ('dsh-closure-skin', 'src/icons/more-trim.png'),
    'click': ('dsh-closure-pet', 'assets/audio/click.ogg'),
    'coin': ('dsh-closure-pet', 'assets/audio/coin.ogg'),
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
    if relative.endswith('.ogg') and not data.startswith(b'OggS'):
        raise ValueError('Expected an Ogg UI effect')
    return path, data

def convert_audio(source, target):
    program = shutil.which('ffmpeg')
    if not program:
        raise ValueError('ffmpeg is required for the Opus-to-PCM UI effects conversion')
    subprocess.run([program, '-nostdin', '-hide_banner', '-loglevel', 'error', '-i', str(source),
                    '-vn', '-ac', '1', '-ar', '44100', '-c:a', 'pcm_s16le', str(target)], check=True, timeout=30)

def import_assets(skin, pet, output, pins=None, converter=convert_audio):
    pins = pins or json.loads((ROOT / 'docs/art/workbench-assets.json').read_text())
    roots = {'dsh-closure-skin': skin, 'dsh-closure-pet': pet}
    output = Path(output).resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.theme-import-', dir=output.parent) as temporary:
        bundle = Path(temporary) / 'theme'; bundle.mkdir()
        records = ['version=1', 'skin.commit=' + pins['dsh-closure-skin']['commit'],
                   'pet.commit=' + pins['dsh-closure-pet']['commit']]
        for role, (repo, relative) in ROLES.items():
            entry = next(value for value in pins[repo]['files'] if value['path'] == relative)
            source, data = verified_file(roots[repo], relative, entry['sha'])
            target = bundle / (role + ('.wav' if relative.endswith('.ogg') else '.png'))
            if relative.endswith('.ogg'):
                converter(source, target)
                with wave.open(str(target), 'rb') as audio:
                    if audio.getsampwidth() != 2 or audio.getnchannels() != 1 or audio.getnframes() / audio.getframerate() > 3:
                        raise ValueError('UI effect must be short mono PCM')
            else:
                target.write_bytes(data)
            records += ['asset.' + role + '.file=' + target.name,
                        'asset.' + role + '.sha256=' + sha256(target.read_bytes()).hexdigest(),
                        'source.' + role + '.git_blob=' + entry['sha'],
                        'source.' + role + '.sha256=' + sha256(data).hexdigest()]
        (bundle / 'theme.properties').write_text('\n'.join(records) + '\n', encoding='ascii')
        (bundle / 'NOTICE.txt').write_text('Personal local use only. Game artwork/SFX are not covered by MIT.\n'
             'Sources: fengshiyangrouguan/dsh-closure-skin and dsh-closure-pet.\n'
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
    parser.add_argument('--pet', required=True, type=Path)
    parser.add_argument('--output', type=Path, default=Path.home() / '.closure/assets/workbench/theme')
    args = parser.parse_args(argv)
    print('Imported curated local UI icons/effects to', import_assets(args.skin, args.pet, args.output))
    return 0

if __name__ == '__main__':
    raise SystemExit(main())
