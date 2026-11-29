#!/usr/bin/env python3
"""Prepare the append-only Dialogue Pages tree; never publish or deploy it.

Only collect_release downloads real GitHub publications and invokes the existing
30-file artifact gate. assemble_release/merge_site also accept synthetic offline
fixtures; their output is preparation evidence, never public-availability proof.
"""
import argparse
import ctypes
from datetime import datetime, timezone
import hashlib
import io
import json
from functools import cmp_to_key
from itertools import zip_longest
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
import zlib

from verify_dialogue_release import download_artifacts
from verify_public_artifacts import MODULES, require

ROOT = Path(__file__).resolve().parents[1]
GROUP = 'gg.grounds'
CAP_BYTES = 900_000_000
PRIMARY_SUFFIXES = ('.pom', '.jar', '-sources.jar', '-javadoc.jar', '.module')
DIGESTS = ('sha256', 'sha512', 'sha1', 'md5')
EXCLUDED = {'.git', '.github', '.gradle', '.kotlin', '__pycache__', 'node_modules',
            '.aws', '.ssh', '.codex', '.agents', '.evidence', 'evidence',
            'private-stories', 'private_stories', 'voice-bank', 'voice_bank',
            'paid-inputs', 'licensed-inputs', 'credentials', 'secrets'}


def canonical_json(value):
    return (json.dumps(value, sort_keys=True, ensure_ascii=True, separators=(',', ':')) + '\n').encode()


def file_record(payload):
    return {'size': len(payload), 'sha256': hashlib.sha256(payload).hexdigest(),
            'sha512': hashlib.sha512(payload).hexdigest()}


def validate_identity(version, tag, source_commit, source_time):
    require(isinstance(version, str) and re.fullmatch(
        r'[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?', version)
        and not version.upper().endswith('-SNAPSHOT'), 'RELEASE_VERSION_REQUIRED', str(version))
    require(tag == 'v' + version, 'RELEASE_TAG', str(tag))
    require(isinstance(source_commit, str) and re.fullmatch(r'[0-9a-f]{40}', source_commit),
            'SOURCE_COMMIT', str(source_commit))
    require(type(source_time) is int and 0 <= source_time <= 253402300799,
            'SOURCE_TIMESTAMP', str(source_time))


def publication_paths(version):
    return {f'gg/grounds/{module}/{version}/{module}-{version}{suffix}'
            for module in MODULES for suffix in PRIMARY_SUFFIXES}


def cli_path(version):
    return f'maven/gg/grounds/dialogue-cli/{version}/dialogue-cli-{version}.zip'


def validate_cli_checksum(payload, checksum, version):
    try:
        text = checksum.decode('ascii')
    except UnicodeError as error:
        raise ValueError('CLI_CHECKSUM: non-ASCII checksum') from error
    match = re.fullmatch(r'([0-9a-f]{64}) [ *](dialogue-cli-' + re.escape(version) + r'\.zip)\n?', text)
    require(match is not None and match[1] == hashlib.sha256(payload).hexdigest(),
            'CLI_CHECKSUM', f'dialogue-cli-{version}.zip')


def check_cli_payload(payload, version, publications):
    base = 'dialogue-cli-' + version
    try:
        with zipfile.ZipFile(io.BytesIO(payload)) as archive:
            infos = archive.infolist()
            names = [entry.filename for entry in infos]
            require(len(names) <= 512 and len(names) == len(set(names))
                    and sum(entry.file_size for entry in infos) <= 128 * 1024 * 1024,
                    'CLI_ARCHIVE_LIMIT', base)
            for entry in infos:
                name = entry.filename
                parts = PurePosixPath(name).parts
                mode = stat.S_IFMT(entry.external_attr >> 16)
                require(parts and parts[0] == base and not name.startswith('/')
                        and all(part not in ('.', '..') for part in name.rstrip('/').split('/'))
                        and '\\' not in name and ':' not in name
                        and mode in (0, stat.S_IFREG, stat.S_IFDIR)
                        and (mode != stat.S_IFDIR or entry.is_dir()), 'CLI_ARCHIVE_PATH', name)
            required = {base + '/' + name for name in (
                'bin/dialogue', 'bin/dialogue.bat', 'LICENSE', 'NOTICE',
                'licenses/Apache-2.0.txt', 'licenses/DEPENDENCIES.txt')}
            required.update(f'{base}/lib/{module}-{version}.jar'
                            for module in ('dialogue-core', 'dialogue-json', 'dialogue-cli'))
            require(required <= set(names) and archive.testzip() is None,
                    'CLI_DISTRIBUTION_INCOMPLETE', base)
            directories = {base + suffix for suffix in ('/', '/bin/', '/lib/', '/licenses/')}
            third_party = re.compile(re.escape(base) +
                                     r'/lib/(?:kotlin-stdlib|gson|error_prone_annotations|annotations)-[A-Za-z0-9][A-Za-z0-9._-]*\.jar')
            for name in names:
                require(name in required or name in directories or third_party.fullmatch(name),
                        'CLI_ARCHIVE_PATH', name)
            for module in ('dialogue-core', 'dialogue-json', 'dialogue-cli'):
                name = f'{module}-{version}.jar'
                require(archive.read(base + '/lib/' + name)
                        == publications[f'gg/grounds/{module}/{version}/{name}'], 'CLI_COHORT', module)
    except (zipfile.BadZipFile, RuntimeError, EOFError, zlib.error) as error:
        raise ValueError('CLI_ARCHIVE_INVALID: ' + base) from error


def assemble_release(version, tag, source_commit, source_time, publications, cli_payload,
                     cli_checksum=None):
    """Assemble immutable bytes after collection's artifact gate (offline fixtures allowed)."""
    validate_identity(version, tag, source_commit, source_time)
    require(set(publications) == publication_paths(version), 'RELEASE_COHORT', version)
    require(all(isinstance(payload, bytes) for payload in publications.values()), 'RELEASE_PAYLOAD', version)
    check_cli_payload(cli_payload, version, publications)
    if cli_checksum is None:
        cli_checksum = (hashlib.sha256(cli_payload).hexdigest()
                        + f'  dialogue-cli-{version}.zip\n').encode()
    validate_cli_checksum(cli_payload, cli_checksum, version)
    files = {'maven/' + path: payload for path, payload in publications.items()}
    files[cli_path(version)] = cli_payload
    return {'version': version, 'tag': tag, 'sourceCommit': source_commit,
            'sourceTime': source_time, 'primaryFiles': files, 'cliChecksum': cli_checksum}


def git_environment():
    require(not os.environ.get('GIT_ALTERNATE_OBJECT_DIRECTORIES')
            and not os.environ.get('GIT_OBJECT_DIRECTORY'), 'HISTORY_ALTERNATES', 'environment object stores')
    for name in ('GIT_DIR', 'GIT_COMMON_DIR', 'GIT_WORK_TREE', 'GIT_INDEX_FILE',
                 'GIT_NAMESPACE', 'GIT_SHALLOW_FILE', 'GIT_REPLACE_REF_BASE',
                 'GIT_CEILING_DIRECTORIES', 'GIT_DISCOVERY_ACROSS_FILESYSTEM'):
        require(not os.environ.get(name), 'GIT_ROUTING_OVERRIDE', name)
    env = os.environ.copy()
    env['GIT_NO_REPLACE_OBJECTS'] = '1'
    env['GIT_NO_LAZY_FETCH'] = '1'
    return env


def git_bytes(repository, *arguments):
    return subprocess.check_output(['git', '-C', str(repository), *arguments],
                                   env=git_environment(), timeout=60)


def git(repository, *arguments):
    result = subprocess.run(['git', '-C', str(repository), *arguments], env=git_environment(),
                            capture_output=True, text=True, check=True, timeout=60)
    return result.stdout.strip()

def verify_tag(repository, version, tag, source_commit):
    # Validate before interpolating into revision syntax; exact refs avoid DWIM.
    validate_identity(version, tag, source_commit, 0)
    actual = git(repository, 'rev-parse', '--verify', 'refs/tags/' + tag + '^{commit}')
    require(actual == source_commit, 'TAG_MOVED', tag)
    source_time = int(git(repository, 'show', '-s', '--format=%ct', source_commit))
    ref = 'refs/tags/' + tag
    lines = git(repository, 'ls-remote', '--tags', 'https://github.com/groundsgg/library-dialogue.git',
                ref, ref + '^{}').splitlines()
    refs = dict(line.split('\t', 1)[::-1] for line in lines)
    require(ref in refs and set(refs) <= {ref, ref + '^{}'}
            and refs.get(ref + '^{}', refs.get(ref)) == source_commit, 'TAG_MOVED', tag)
    return source_time


def validate_publications(repository, version):
    # Reuse the real artifact/API verifier, including its portable 30-file inventory.
    result = subprocess.run([sys.executable, str(ROOT / 'tools/verify_public_artifacts.py'),
                             '--repository', str(repository), '--version', version],
                            cwd=ROOT, capture_output=True, text=True)
    require(result.returncode == 0, 'PUBLIC_ARTIFACT_GATE',
            result.stderr.strip() or 'artifact contract failed')
    return json.loads((repository.parent / 'public-artifacts.json').read_bytes())


def collect_release(version, tag, source_commit, source_repository, cli_zip, cli_checksum, work_dir):
    source_time = verify_tag(source_repository, version, tag, source_commit)
    validate_identity(version, tag, source_commit, source_time)
    cli_zip, cli_checksum, work_dir = Path(cli_zip), Path(cli_checksum), Path(work_dir)
    require(cli_zip.name == f'dialogue-cli-{version}.zip'
            and cli_checksum.name == cli_zip.name + '.sha256', 'CLI_ASSET_NAME', version)
    require(cli_zip.is_file() and not cli_zip.is_symlink()
            and cli_checksum.is_file() and not cli_checksum.is_symlink(), 'CLI_ASSET_FILE', version)
    payload, checksum = cli_zip.read_bytes(), cli_checksum.read_bytes()
    validate_cli_checksum(payload, checksum, version)
    require(not work_dir.exists(), 'WORK_DIR_EXISTS', str(work_dir))
    work_dir.mkdir(parents=True)
    repository = work_dir / 'maven'
    download_artifacts(version, repository)  # Fixed GitHub SDK registry; no alternate URL/token argument.
    manifest = validate_publications(repository, version)
    require(manifest.get('version') == version and set(manifest.get('files', {})) == publication_paths(version),
            'PUBLIC_ARTIFACT_INVENTORY', version)
    actual = read_tree(repository, exclude=False)
    require(set(actual) == publication_paths(version), 'RELEASE_PAYLOAD', version)
    require(all(file_record(payload) == manifest['files'][path] for path, payload in actual.items()),
            'PUBLIC_ARTIFACT_INVENTORY', version)
    release = assemble_release(version, tag, source_commit, source_time, actual, payload, checksum)
    require(verify_tag(source_repository, version, tag, source_commit) == source_time,
            'SOURCE_TIMESTAMP', tag)
    return release


def write_checksums(files):
    result = dict(files)
    for path, payload in files.items():
        for algorithm in DIGESTS:
            result[path + '.' + algorithm] = (hashlib.new(algorithm, payload).hexdigest() + '\n').encode()
    return result


def immutable_files(release):
    version = release['version']
    expected_paths = {'maven/' + p for p in publication_paths(version)} | {cli_path(version)}
    require(set(release['primaryFiles']) == expected_paths, 'RELEASE_COHORT', version)
    validated = assemble_release(version, release['tag'], release['sourceCommit'], release['sourceTime'],
                                 {p.removeprefix('maven/'): b for p, b in release['primaryFiles'].items()
                                  if p != cli_path(version)},
                                 release['primaryFiles'][cli_path(version)], release['cliChecksum'])
    require(validated == release, 'RELEASE_COHORT', version)
    files = write_checksums(release['primaryFiles'])
    # Preserve the authoritative filename-bearing GitHub checksum byte for byte.
    checksum_path = cli_path(version) + '.sha256'
    files[checksum_path] = release['cliChecksum']
    manifest = {'schemaVersion': 1, 'group': GROUP, 'version': version, 'tag': release['tag'],
                'sourceCommit': release['sourceCommit'], 'sourceTime': release['sourceTime'],
                'files': {p: file_record(b) for p, b in sorted(release['primaryFiles'].items())},
                'cliChecksum': {'path': checksum_path, **file_record(release['cliChecksum'])}}
    files.update(write_checksums({f'maven/_releases/{version}/manifest.json': canonical_json(manifest)}))
    return files


def safe_path(relative):
    require(isinstance(relative, str) and relative and not relative.startswith('/')
            and all(part not in ('', '.', '..') for part in relative.split('/'))
            and '\\' not in relative and ':' not in relative
            and not any(ord(char) < 32 or ord(char) == 127 for char in relative), 'SITE_PATH', repr(relative))


def read_tree(root, exclude=True):
    root = Path(root)
    require(root.is_dir() and not root.is_symlink(), 'SITE_FILE_TYPE', str(root))
    require(not any((root / name).exists() for name in ('settings.gradle.kts', 'gradlew', '.release-please-manifest.json')),
            'SITE_SOURCE_CHECKOUT', str(root))
    result = {}
    total = 0
    def visit(directory):
        nonlocal total
        for path in sorted(directory.iterdir()):
            relative = path.relative_to(root).as_posix()
            safe_path(relative)
            mode = path.lstat().st_mode
            require(stat.S_ISREG(mode) or stat.S_ISDIR(mode), 'SITE_FILE_TYPE', relative)
            lower = path.name.lower()
            if exclude and not relative.startswith('maven/') and (lower in EXCLUDED or lower.startswith('.env')
                            or lower.endswith(('.pyc', '.pyo'))):
                continue
            if stat.S_ISDIR(mode):
                visit(path)
            else:
                total += path.stat().st_size
                require(total <= CAP_BYTES, 'SITE_CAPACITY', str(total))
                result[relative] = path.read_bytes()
    visit(root)
    return result


def retained_releases(files):
    """Reconstruct every prior cohort and require its entire immutable set and bytes."""
    versions = {}
    immutable = {}
    for path, payload in sorted(files.items()):
        if not path.startswith('maven/_releases/') or not path.endswith('/manifest.json'):
            continue
        parts = path.split('/')
        require(len(parts) == 4, 'RELEASE_PAYLOAD', path)
        try:
            manifest = json.loads(payload)
            version = parts[2]
            primary_paths = {'maven/' + p for p in publication_paths(version)} | {cli_path(version)}
            require(set(manifest['files']) == primary_paths and manifest['version'] == version
                    and manifest['group'] == GROUP and manifest['schemaVersion'] == 1,
                    'IMMUTABLE_MANIFEST', version)
            primary = {p: files[p] for p in primary_paths}
            checksum = files[cli_path(version) + '.sha256']
            release = assemble_release(version, manifest['tag'], manifest['sourceCommit'], manifest['sourceTime'],
                                       {p.removeprefix('maven/'): b for p, b in primary.items()
                                        if p != cli_path(version)}, primary[cli_path(version)], checksum)
            expected = immutable_files(release)
            require(all(files.get(p) == b for p, b in expected.items()), 'IMMUTABLE_MISMATCH', version)
        except (KeyError, TypeError, json.JSONDecodeError) as error:
            raise ValueError('IMMUTABLE_MANIFEST: ' + path) from error
        versions[version] = release
        immutable.update(expected)
    metadata_paths = {f'maven/gg/grounds/{module}/maven-metadata.xml' + suffix
                      for module in MODULES for suffix in ('', *('.' + d for d in DIGESTS))}
    require({p for p in files if p.startswith('maven/')} <= set(immutable) | metadata_paths,
            'RELEASE_PAYLOAD', 'unexpected or partial Maven release files')
    if versions:
        expected_metadata = update_metadata(versions)
        require(all(files.get(p) == b for p, b in expected_metadata.items()),
                'RELEASE_METADATA', 'retained index or checksums differ')
    else:
        require(not any(p in files for p in metadata_paths), 'RELEASE_PAYLOAD', 'orphan metadata')
    return versions, immutable


def maven_items(version):
    """Parse the admitted SDK coordinates using Maven's numeric/string/list rules.

    Hyphens and digit/letter transitions introduce nested lists. Bare a/b/m
    remain unknown qualifiers; those shorthands expand only before a digit.
    """
    root = []
    current = root
    stack = [root]
    start, digit = 0, False
    version = version.lower()
    def descend():
        nonlocal current
        nested = []
        current.append(nested)
        current = nested
        stack.append(nested)
    def item(text, numeric=False, followed_by_digit=False):
        if numeric:
            return int(text)
        if followed_by_digit:
            text = {'a': 'alpha', 'b': 'beta', 'm': 'milestone'}.get(text, text)
        return {'ga': '', 'final': '', 'release': '', 'cr': 'rc'}.get(text, text)
    for offset, char in enumerate(version):
        if char in '.-':
            current.append(0 if offset == start else item(version[start:offset], digit))
            start = offset + 1
            if char == '-':
                descend()
        elif char.isdigit():
            if not digit and offset > start:
                if current:
                    descend()
                current.append(item(version[start:offset], followed_by_digit=True))
                start = offset
                descend()
            digit = True
        else:
            if digit and offset > start:
                current.append(item(version[start:offset], numeric=True))
                start = offset
                descend()
            digit = False
    if start < len(version):
        if not digit and current:
            descend()
        current.append(item(version[start:], digit))
    for entries in reversed(stack):
        for offset in range(len(entries) - 1, -1, -1):
            entry = entries[offset]
            if entry in (0, '', []):
                del entries[offset]
            elif not isinstance(entry, list):
                break
    return root


def compare_maven_items(left, right):
    def sign(a, b):
        return (a > b) - (a < b)
    def qualifier(value):
        known = ('alpha', 'beta', 'milestone', 'rc', 'snapshot', '', 'sp')
        return (known.index(value), '') if value in known else (len(known), value)
    if left is None:
        return 0 if right is None else -compare_maven_items(right, None)
    if isinstance(left, int):
        return sign(left, 0) if right is None else (sign(left, right) if isinstance(right, int) else 1)
    if isinstance(left, str):
        if right is None:
            return sign(qualifier(left), qualifier(''))
        return sign(qualifier(left), qualifier(right)) if isinstance(right, str) else -1
    if right is None:
        for entry in left:
            result = compare_maven_items(entry, None)
            if result:
                return result
        return 0
    if not isinstance(right, list):
        return 1 if isinstance(right, str) else -1
    for a, b in zip_longest(left, right):
        result = compare_maven_items(a, b)
        if result:
            return result
    return 0


def version_key(version):
    return cmp_to_key(compare_maven_items)(maven_items(version))


def update_metadata(releases):
    # Distinct literal GAVs remain distinct even when Maven compares them equal.
    # The literal tie-break gives one deterministic union index in either order.
    versions = sorted(releases, key=lambda version: (version_key(version), version))
    timestamp = datetime.fromtimestamp(max(r['sourceTime'] for r in releases.values()), timezone.utc).strftime('%Y%m%d%H%M%S')
    files = {}
    for module in MODULES:
        root = ET.Element('metadata')
        ET.SubElement(root, 'groupId').text = GROUP
        ET.SubElement(root, 'artifactId').text = module
        versioning = ET.SubElement(root, 'versioning')
        for name in ('latest', 'release'):
            ET.SubElement(versioning, name).text = versions[-1]
        entries = ET.SubElement(versioning, 'versions')
        for version in versions:
            ET.SubElement(entries, 'version').text = version
        ET.SubElement(versioning, 'lastUpdated').text = timestamp
        files[f'maven/gg/grounds/{module}/maven-metadata.xml'] = ET.tostring(root, encoding='utf-8', xml_declaration=True) + b'\n'
    return write_checksums(files)


def validate_public_paths(files):
    """A committed public file is either retained exactly or rejected explicitly."""
    for relative, payload in files.items():
        safe_path(relative)
        require(isinstance(payload, bytes), 'SITE_FILE_TYPE', relative)
        parts = relative.split('/')
        forbidden = any(part.lower() in EXCLUDED or part.lower().startswith('.env')
                        or part.lower().endswith(('.pyc', '.pyo')) for part in parts)
        require(not forbidden, 'SITE_FORBIDDEN_PAYLOAD', relative)
        require(parts[0] not in ('settings.gradle.kts', 'gradlew', '.release-please-manifest.json'),
                'SITE_SOURCE_CHECKOUT', relative)


def read_committed_site(repository, commit):
    require(isinstance(commit, str) and re.fullmatch('[0-9a-f]{40}', commit), 'PERSISTENCE_COMMIT', str(commit))
    require(git(repository, 'rev-parse', '--verify', commit + '^{commit}') == commit,
            'PERSISTENCE_COMMIT', commit)
    entries = git_bytes(repository, 'ls-tree', '-r', '-z', '--full-tree', commit).split(b'\0')
    files = {}
    total = 0
    for entry in entries:
        if not entry:
            continue
        header, raw_path = entry.split(b'\t', 1)
        try:
            relative = raw_path.decode('utf-8')
        except UnicodeError as error:
            raise ValueError('SITE_PATH: non-UTF-8 committed path') from error
        safe_path(relative)
        mode, kind, object_id = header.decode('ascii').split()
        require(mode in ('100644', '100755') and kind == 'blob', 'SITE_FILE_TYPE', relative)
        # Check forbidden tracked paths before reading their potentially private bytes.
        validate_public_paths({relative: b''})
        size = int(git(repository, 'cat-file', '-s', object_id))
        total += size
        require(total <= CAP_BYTES, 'SITE_CAPACITY', str(total))
        files[relative] = git_bytes(repository, 'cat-file', 'blob', object_id)
    return files


def repository_history(repository, source_commit=None, previous_repository=None, previous_commit=None):
    """Measure every relevant complete local object store; alternates fail closed."""
    require(not os.environ.get('GIT_ALTERNATE_OBJECT_DIRECTORIES')
            and not os.environ.get('GIT_OBJECT_DIRECTORY'), 'HISTORY_ALTERNATES', 'environment object stores')
    requested = [('source', Path(repository), source_commit)]
    if previous_repository is not None or previous_commit is not None:
        require(previous_repository is not None and previous_commit is not None,
                'HISTORY_COMMIT', 'persistence repository and commit are both required')
        requested.append(('persistence', Path(previous_repository), previous_commit))
    stores = {}
    for role, repo, commit in requested:
        require(git(repo, 'rev-parse', '--is-shallow-repository') == 'false',
                'HISTORY_INCOMPLETE', 'full Git history is required')
        promisor = subprocess.run(['git', '-C', str(repo), 'config', '--get-regexp',
                                  r'(remote\..*\.(promisor|partialclonefilter)|extensions\.partialclone)'],
                                 capture_output=True, text=True, env=git_environment(), timeout=60)
        require(promisor.returncode == 1, 'HISTORY_INCOMPLETE', 'partial clones are unsupported')
        objects = Path(git(repo, 'rev-parse', '--path-format=absolute', '--git-path', 'objects')).resolve()
        grafts = Path(git(repo, 'rev-parse', '--path-format=absolute', '--git-path', 'info/grafts'))
        require(not (objects / 'info/alternates').exists(), 'HISTORY_ALTERNATES', role)
        require(not grafts.exists(), 'HISTORY_INCOMPLETE', 'grafted history is unsupported')
        require(isinstance(commit, str) and re.fullmatch('[0-9a-f]{40}', commit), 'HISTORY_COMMIT', role)
        try:
            require(git(repo, 'cat-file', '-t', commit) == 'commit', 'HISTORY_COMMIT', role)
            reachable = git(repo, 'rev-list', '--objects', '--missing=print', commit).splitlines()
        except subprocess.CalledProcessError as error:
            raise ValueError('HISTORY_COMMIT: missing ' + role + ' commit/history') from error
        require(reachable and not any(line.startswith('?') for line in reachable),
                'HISTORY_INCOMPLETE', role + ' objects are missing')
        object_ids = [line.split(' ', 1)[0] for line in reachable]
        require(all(re.fullmatch('[0-9a-f]{40}', object_id) for object_id in object_ids),
                'HISTORY_INCOMPLETE', role + ' invalid reachable object ID')
        # Commit-graph traversal can enumerate an absent parent without a '?' marker.
        # Query every physical object directly, with replacement/lazy fetching disabled.
        lookup = subprocess.run(['git', '-C', str(repo), 'cat-file', '--batch-check'],
                                input='\n'.join(object_ids) + '\n', env=git_environment(),
                                capture_output=True, text=True, check=True, timeout=60)
        records = [line.split() for line in lookup.stdout.splitlines()]
        require(len(records) == len(object_ids)
                and all(len(record) == 3 and record[0] == object_id
                        and record[1] in ('commit', 'tree', 'blob', 'tag') and record[2].isdigit()
                        for object_id, record in zip(object_ids, records)),
                'HISTORY_INCOMPLETE', role + ' reachable object is absent')
        if objects not in stores:
            counts = dict(line.split(': ', 1) for line in git(repo, 'count-objects', '-v').splitlines())
            require('alternate' not in counts, 'HISTORY_ALTERNATES', role)
            counted = sum(int(counts.get(key, 0)) for key in ('size', 'size-pack', 'size-garbage')) * 1024
            # Include object DB support/index files and allocated filesystem blocks,
            # not only count-objects' compressed object lengths.
            allocated = 0
            for path in objects.rglob('*'):
                status = path.lstat()
                require(stat.S_ISREG(status.st_mode) or stat.S_ISDIR(status.st_mode),
                        'HISTORY_FILE_TYPE', role)
                allocated += max(status.st_size, getattr(status, 'st_blocks', 0) * 512)
            stores[objects] = {'roles': [], 'bytes': max(counted, allocated), 'checkedCommits': [],
                               'reachableObjectCount': 0, 'complete': True}
        store = stores[objects]
        store['roles'].append(role)
        if commit not in store['checkedCommits']:
            store['checkedCommits'].append(commit)
            store['reachableObjectCount'] += len(reachable)
    return {'bytes': sum(store['bytes'] for store in stores.values()), 'stores': list(stores.values()),
            'sourceCommit': source_commit, 'persistenceCommit': previous_commit, 'alternatesAccepted': False}


def merge_site(previous_site, release, output, *, history_bytes, source_repository=None):
    output = Path(output)
    require(not output.exists() and not output.is_symlink(), 'OUTPUT_NOT_SEPARATE', str(output))
    if isinstance(previous_site, dict):
        previous = dict(previous_site)
        validate_public_paths(previous)
    else:
        prior, target = Path(previous_site).resolve(), output.resolve()
        require(not target.is_relative_to(prior) and not prior.is_relative_to(target),
                'OUTPUT_NOT_SEPARATE', str(output))
        previous = read_tree(previous_site)  # Explicit offline-fixture helper seam.
    require(type(history_bytes) is int and history_bytes >= 0, 'HISTORY_SIZE', str(history_bytes))
    versions, previous_immutable = retained_releases(previous)
    incoming = immutable_files(release)
    version = release['version']
    retry = version in versions
    if retry:
        require(incoming == immutable_files(versions[version]), 'IMMUTABLE_MISMATCH', version)
    versions[version] = release
    combined = dict(previous)
    combined.update(incoming)
    combined.update(update_metadata(versions))
    require(all(combined.get(p) == b for p, b in previous_immutable.items()),
            'IMMUTABLE_MISMATCH', 'previous release changed')
    size = sum(map(len, combined.values()))
    require(size <= CAP_BYTES, 'SITE_CAPACITY', str(size))
    # Conservative growth: every changed file may become a new Git object, with
    # no assumed compression/deduplication savings. Current site and history are
    # separate gates; retaining versions cannot be traded for lower history size.
    changed = {p: b for p, b in combined.items() if previous.get(p) != b}
    added_payload = sum(map(len, changed.values()))
    directories = {parent.as_posix() for p in combined for parent in PurePosixPath(p).parents}
    # Include an allowance for zlib headers, object headers and block allocation
    # per blob/tree/commit, plus uncompressed tree entries. This intentionally
    # overestimates a small append rather than relying on Git pack savings.
    tree_entries = sum(len(p.encode()) + 64 for p in combined)
    overhead = (4096 * (len(changed) + len(directories) + 2) + tree_entries
                + (added_payload + 99) // 100) if changed else 0
    added_bytes = added_payload + overhead
    projected_history = history_bytes + added_bytes
    require(projected_history <= CAP_BYTES, 'HISTORY_CAPACITY', str(projected_history))
    inventory = {p: file_record(b) for p, b in sorted(combined.items())}
    evidence = {'version': version, 'tag': release['tag'], 'sourceCommit': release['sourceCommit'],
                'identicalRetry': retry, 'preservedVersions': sorted(set(versions) - {version}, key=lambda v: (version_key(v), v)),
                'previousImmutableBytesUnchanged': True, 'siteBytes': size, 'capBytes': CAP_BYTES,
                'historyBytes': history_bytes, 'historyObjectOverheadBytes': overhead,
                'historyAddedBytesUpperBound': added_bytes,
                'projectedHistoryBytes': projected_history, 'files': inventory,
                'treeSha256': hashlib.sha256(canonical_json(inventory)).hexdigest()}
    output.parent.mkdir(parents=True, exist_ok=True)
    staging = Path(tempfile.mkdtemp(prefix='.dialogue-pages-', dir=output.parent))
    try:
        for relative, payload in sorted(combined.items()):
            path = staging / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(payload)
        if source_repository is not None:
            require(verify_tag(source_repository, version, release['tag'], release['sourceCommit']) == release['sourceTime'],
                    'SOURCE_TIMESTAMP', version)
        require(not output.exists() and not output.is_symlink(), 'OUTPUT_EXISTS', str(output))
        commit_site_no_replace(staging, output)
    finally:
        if staging.exists():
            shutil.rmtree(staging)
    return evidence


def validate_product_paths(output, evidence, inputs):
    output, evidence = Path(output).absolute(), Path(evidence).absolute()
    require(not output.exists() and not output.is_symlink(), 'OUTPUT_EXISTS', str(output))
    require(not evidence.exists() and not evidence.is_symlink(), 'EVIDENCE_EXISTS', str(evidence))
    resolved_output, resolved_evidence = output.resolve(), evidence.resolve()
    require(not resolved_output.is_relative_to(resolved_evidence)
            and not resolved_evidence.is_relative_to(resolved_output), 'OUTPUT_EVIDENCE_OVERLAP', str(evidence))
    for product in (output, evidence):
        for parent in product.parents:
            require(not parent.is_symlink() and (not parent.exists() or parent.is_dir()),
                    'PRODUCT_PARENT', str(parent))
        for source in inputs:
            resolved_source = Path(source).resolve()
            require(not product.resolve().is_relative_to(resolved_source)
                    and not resolved_source.is_relative_to(product.resolve()), 'OUTPUT_INPUT_OVERLAP', str(product))
    return output, evidence


def commit_site_no_replace(staged_site, output):
    """Atomically retain an existing destination, including an empty directory."""
    if os.name == 'nt':
        os.rename(staged_site, output)  # Windows rename rejects every existing destination.
        return
    require(sys.platform.startswith('linux'), 'ATOMIC_NO_REPLACE_UNAVAILABLE', sys.platform)
    library = ctypes.CDLL(None, use_errno=True)
    rename = getattr(library, 'renameat2', None)
    require(rename is not None, 'ATOMIC_NO_REPLACE_UNAVAILABLE', 'renameat2')
    rename.argtypes = (ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint)
    rename.restype = ctypes.c_int
    if rename(-100, os.fsencode(staged_site), -100, os.fsencode(output), 1):  # RENAME_NOREPLACE
        code = ctypes.get_errno()
        raise OSError(code, os.strerror(code), str(output))


def product_identity(path):
    status = path.lstat()
    return status.st_dev, status.st_ino, stat.S_IFMT(status.st_mode)


def discard_owned_product(path, identity, directory=False):
    # Public names are replaceable. Claim first, then inspect/delete exclusively
    # inside this private directory; never check a public name and then delete it.
    quarantine = Path(tempfile.mkdtemp(prefix='.dialogue-pages-rollback-', dir=path.parent))
    claimed = quarantine / 'claimed'
    def restore_or_retain():
        try:
            commit_site_no_replace(claimed, path)
        except BaseException as error:
            # This directory must survive enclosing cleanup: it can hold another
            # writer's data when that writer has already occupied the public name.
            raise ValueError('ROLLBACK_RETAINED: ' + str(claimed)) from error
    try:
        try:
            commit_site_no_replace(path, claimed)
        except FileNotFoundError:
            return
        try:
            owned = product_identity(claimed) == identity
        except BaseException:
            restore_or_retain()
            raise
        if not owned:
            restore_or_retain()
            return
        if directory:
            shutil.rmtree(claimed)
        else:
            claimed.unlink()
    finally:
        # Empty-only removal cannot erase retained/unclassified data. Never use
        # recursive automatic cleanup for a quarantine containing a claimed entry.
        try:
            quarantine.rmdir()
        except OSError:
            pass


def rollback_products(output, site_identity, evidence, evidence_identity):
    failures = []
    for path, identity, directory in ((evidence, evidence_identity, False), (output, site_identity, True)):
        if identity is None:
            continue
        try:
            discard_owned_product(path, identity, directory=directory)
        except BaseException as error:
            failures.append((path, error))

    if len(failures) == 1:
        raise failures[0][1]
    if failures:
        reasons = ' | '.join(str(error) if isinstance(error, ValueError) else f'{type(error).__name__}: {path}'
                             for path, error in failures)
        raise ValueError('ROLLBACK_FAILED: ' + reasons) from failures[0][1]


def finalize_products(staged_site, output, evidence, receipt, before_persist):
    """Finalize without replacement; cleanup touches private claimed entries only."""
    site_identity = product_identity(staged_site)
    evidence_identity = None
    site_owned = evidence_owned = False
    try:
        # Unlike final public paths, this unpredictable mode-0700 namespace is
        # exclusively controlled by the importer throughout evidence staging.
        with tempfile.TemporaryDirectory(prefix='.dialogue-pages-evidence-', dir=evidence.parent) as private:
            evidence_stage = Path(private) / 'receipt.json'
            with evidence_stage.open('xb') as stream:
                stream.write(canonical_json(receipt))
                stream.flush()
                os.fsync(stream.fileno())
            evidence_identity = product_identity(evidence_stage)
            before_persist()
            require(not output.exists() and not output.is_symlink(), 'OUTPUT_EXISTS', str(output))
            require(not evidence.exists() and not evidence.is_symlink(), 'EVIDENCE_EXISTS', str(evidence))
            commit_site_no_replace(staged_site, output)
            site_owned = True
            os.link(evidence_stage, evidence)
            evidence_owned = True
            evidence_stage.unlink()  # Private namespace, never the public receipt.
        return site_identity, evidence_identity
    except BaseException:
        rollback_products(output, site_identity if site_owned else None,
                          evidence, evidence_identity if evidence_owned else None)
        raise

def report_prepared(receipt, version):
    # Product commit success does not depend on the caller's diagnostic sink.
    # The direct write avoids leaving an errored TextIO buffer to fail again at exit.
    message = f'Prepared Pages tree successfully (version={version}, files={len(receipt["files"])}, sizeBytes={receipt["siteBytes"]})\n'
    try:
        descriptor = sys.stdout.fileno()
    except (AttributeError, OSError, ValueError):
        try:
            sys.stdout.write(message)
            sys.stdout.flush()
        except (OSError, ValueError):
            pass
    else:
        try:
            os.write(descriptor, message.encode('utf-8'))
        except OSError:
            pass

def prepare_site(args):
    validate_identity(args.version, args.tag, args.source_commit, 0)
    require(bool(args.initial_site) != bool(args.previous_commit), 'PREVIOUS_SITE_MODE', 'select initial or committed site')
    require((args.initial_site and args.previous_site is None)
            or (not args.initial_site and args.previous_site is not None),
            'PREVIOUS_SITE_MODE', 'persistence repository is required only for a committed previous site')
    require(len(args.publisher) <= 100 and re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._-]*(?:\[bot\])?', args.publisher)
            and re.fullmatch('[1-9][0-9]*', args.run_id)
            and re.fullmatch('[1-9][0-9]*', args.run_attempt), 'PUBLISHER_IDENTITY', 'invalid actor/run/attempt')
    inputs = [args.source_repository] + ([args.previous_site] if args.previous_site is not None else [])
    output, evidence_path = validate_product_paths(args.output, args.evidence, inputs)
    history = repository_history(args.source_repository, args.source_commit, args.previous_site, args.previous_commit)
    previous = {} if args.initial_site else read_committed_site(args.previous_site, args.previous_commit)
    publisher = {'actor': args.publisher, 'repository': 'groundsgg/library-dialogue',
                 'runId': args.run_id, 'runAttempt': args.run_attempt}
    finalized = None
    try:
        output.parent.mkdir(parents=True, exist_ok=True)
        evidence_path.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='.dialogue-pages-prepare-', dir=output.parent) as temporary:
            temporary = Path(temporary)
            release = collect_release(args.version, args.tag, args.source_commit, args.source_repository,
                                      args.cli_zip, args.cli_checksum, temporary / 'collection')
            receipt = merge_site(previous, release, temporary / 'site', history_bytes=history['bytes'])
            receipt.update({'publisher': publisher, 'history': history,
                            'previousSite': {'initial': args.initial_site, 'commit': args.previous_commit}})
            def before_persist():
                require(verify_tag(args.source_repository, args.version, args.tag, args.source_commit) == release['sourceTime'],
                        'SOURCE_TIMESTAMP', args.version)
            finalized = finalize_products(temporary / 'site', output, evidence_path, receipt, before_persist)
        return receipt
    except BaseException:
        if finalized:
            site_identity, evidence_identity = finalized
            rollback_products(output, site_identity, evidence_path, evidence_identity)
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--version', required=True)
    parser.add_argument('--tag', required=True)
    parser.add_argument('--source-commit', required=True)
    parser.add_argument('--source-repository', required=True, type=Path)
    parser.add_argument('--cli-zip', required=True, type=Path)
    parser.add_argument('--cli-checksum', required=True, type=Path)
    parser.add_argument('--previous-site', type=Path, help='Git repository containing the selected persistence commit')
    previous = parser.add_mutually_exclusive_group(required=True)
    previous.add_argument('--previous-commit', help='Exact committed persistence tree; working directory/index files are ignored')
    previous.add_argument('--initial-site', action='store_true', help='Explicit first publication with no prior site')
    parser.add_argument('--publisher', required=True, help='Publisher actor supplied by the calling workflow')
    parser.add_argument('--run-id', required=True, help='Publisher workflow run ID, stored only in external evidence')
    parser.add_argument('--run-attempt', required=True)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--evidence', required=True, type=Path)
    args = parser.parse_args()
    try:
        receipt = prepare_site(args)
        report_prepared(receipt, args.version)
    except (ValueError, OSError, subprocess.SubprocessError, zipfile.BadZipFile, ET.ParseError) as error:
        print('Pages preparation failed (reason=' + (str(error) if isinstance(error, ValueError)
                                                   else type(error).__name__) + ')', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
