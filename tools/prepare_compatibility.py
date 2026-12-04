"""Fetch exact Minecraft 1.21.11 Fabric QA mods, then verify pinned SHA-512.
Only writes verification/compat-mods; never touches the user's Minecraft.
"""
import hashlib
import json
from pathlib import Path
import tempfile
import urllib.request
import urllib.parse

ROOT = Path(__file__).resolve().parents[1]
DEST = ROOT / 'verification/compat-mods'
LOCK = ROOT / 'verification/compatibility-mods.lock.json'
PROJECTS = ['sodium', 'immediatelyfast', 'entityculling', 'iris', 'modmenu']
CHUNK_SIZE = 1024 * 1024

def fetch(url):
    req = urllib.request.Request(url, headers={'User-Agent': 'ExpertPvP-Local-QA/0.1.0'})
    with urllib.request.urlopen(req, timeout=60) as response:
        return response.read()

def sha512_file(path):
    digest = hashlib.sha512()
    with path.open('rb') as source:
        while chunk := source.read(CHUNK_SIZE):
            digest.update(chunk)
    return digest.hexdigest()

def locked_output(version, filenames):
    filename = version.get('filename')
    checksum = version.get('sha512')
    if (not isinstance(filename, str) or not filename.endswith('.jar') or
            filename in ('.', '..') or any(char in filename for char in ('/', '\\', ':', '\0'))):
        raise ValueError('Invalid compatibility filename: '+repr(filename))
    if filename in filenames:
        raise ValueError('Duplicate compatibility filename: '+filename)
    if (not isinstance(checksum, str) or len(checksum) != 128 or
            any(char not in '0123456789abcdef' for char in checksum)):
        raise ValueError('Invalid SHA-512 for: '+version.get('project', filename))
    filenames.add(filename)
    return DEST/filename

def download_verified(version, output):
    temporary = None
    digest = hashlib.sha512()
    try:
        with tempfile.NamedTemporaryFile(mode='wb', dir=DEST, prefix='.'+output.name+'.',
                                         suffix='.tmp', delete=False) as staged:
            temporary = Path(staged.name)
            req = urllib.request.Request(version['url'], headers={'User-Agent': 'ExpertPvP-Local-QA/0.1.0'})
            with urllib.request.urlopen(req, timeout=60) as response:
                while chunk := response.read(CHUNK_SIZE):
                    staged.write(chunk)
                    digest.update(chunk)
        if digest.hexdigest() != version['sha512']:
            raise ValueError('Checksum mismatch: '+version['project'])
        temporary.replace(output)
        temporary = None
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)

def main():
    DEST.mkdir(parents=True, exist_ok=True)
    if LOCK.exists():
        versions = json.loads(LOCK.read_text(encoding='utf-8'))
    else:
        versions = []
        for project in PROJECTS:
            params = urllib.parse.urlencode({'loaders':json.dumps(['fabric']), 'game_versions':json.dumps(['1.21.11'])})
            releases = json.loads(fetch('https://api.modrinth.com/v2/project/'+project+'/version?'+params))
            stable = [v for v in releases if v['version_type']=='release']
            version = (stable or releases)[0]
            file = next((f for f in version['files'] if f['primary']),version['files'][0])
            versions.append({'project':project,'version':version['version_number'],'version_id':version['id'],
                             'url':file['url'],'filename':file['filename'],'sha512':file['hashes']['sha512'],
                             'dependencies':version['dependencies']})
        LOCK.write_text(json.dumps(versions,indent=2)+'\n',encoding='utf-8')
    filenames = set()
    for v in versions:
        output = locked_output(v, filenames)
        if output.exists() or output.is_symlink():
            if output.is_symlink() or not output.is_file():
                if output.is_symlink():
                    output.unlink()
                raise ValueError('Compatibility JAR is not a regular file: '+v['project'])
            if sha512_file(output) != v['sha512']:
                output.unlink()
                raise ValueError('Checksum mismatch: '+v['project'])
        else:
            download_verified(v, output)
        print(v['project']+': '+v['version']+' (SHA-512 verified)')

if __name__=='__main__':
    main()
