#!/usr/bin/env python3
"""Prepare the append-only Dialogue Pages tree; never publish or deploy it.

Only collect_release downloads real GitHub publications and invokes the existing
30-file artifact gate. assemble_release/merge_site also accept synthetic offline
fixtures; their output is preparation evidence, never public-availability proof.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import io
import json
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
        r'(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)(?:-[A-Za-z0-9]+(?:[.-][A-Za-z0-9]+)*)?', version)
        and 'snapshot' not in version.lower(), 'RELEASE_VERSION_REQUIRED', str(version))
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


def git(repository, *arguments):
    result = subprocess.run(['git', '-C', str(repository), *arguments],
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
                            or lower.endswith(('.pyc', '.pyo', '.log'))):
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


def version_key(version):
    """Maven qualifier order for the validated three-number release coordinates.

    Maven aliases alpha/a, beta/b, milestone/m, rc/cr, final/ga/release and
    numeric qualifier segments are normalized; aliases with equal ordering are
    rejected by update_metadata instead of choosing a retry-dependent winner.
    """
    core, _, qualifier = version.partition('-')
    aliases = {'a': 'alpha', 'b': 'beta', 'm': 'milestone', 'cr': 'rc',
               'ga': '', 'final': '', 'release': ''}
    ranks = {'alpha': 0, 'beta': 1, 'milestone': 2, 'rc': 3, '': 5, 'sp': 6}
    tokens = re.findall(r'[a-z]+|[0-9]+', qualifier.lower())
    while tokens and tokens[-1].isdigit() and int(tokens[-1]) == 0:
        tokens.pop()
    first = aliases.get(tokens[0], tokens[0]) if tokens else ''
    rank = 8 if first.isdigit() else ranks.get(first, 7)
    tail = tokens[1:] if tokens and not tokens[0].isdigit() else tokens
    return (tuple(map(int, core.split('.'))), rank, first if rank == 7 else '',
            tuple((1, int(t)) if t.isdigit() else (0, t) for t in tail))


def update_metadata(releases):
    versions = sorted(releases, key=version_key)
    require(len({version_key(v) for v in versions}) == len(versions),
            'RELEASE_ORDER', 'ambiguous Maven version aliases')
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


def repository_history(repository):
    require(git(repository, 'rev-parse', '--is-shallow-repository') == 'false',
            'HISTORY_INCOMPLETE', 'full Git history is required')
    promisor = subprocess.run(['git', '-C', str(repository), 'config', '--get-regexp', r'(remote\..*\.(promisor|partialclonefilter)|extensions\.partialclone)'],
                              capture_output=True, text=True)
    require(promisor.returncode == 1, 'HISTORY_INCOMPLETE', 'partial clones are unsupported')
    # count-objects includes reachable/unreachable loose storage and all local packs.
    counts = dict(line.split(': ', 1) for line in git(repository, 'count-objects', '-v').splitlines())
    return (int(counts['size']) + int(counts['size-pack'])) * 1024


def merge_site(previous_site, release, output, *, history_bytes, source_repository=None):
    previous_site, output = Path(previous_site), Path(output)
    prior, target = previous_site.resolve(), output.resolve()
    require(not output.exists() and not output.is_symlink()
            and not target.is_relative_to(prior) and not prior.is_relative_to(target),
            'OUTPUT_NOT_SEPARATE', str(output))
    require(type(history_bytes) is int and history_bytes >= 0, 'HISTORY_SIZE', str(history_bytes))
    previous = read_tree(previous_site)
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
                'identicalRetry': retry, 'preservedVersions': sorted(set(versions) - {version}, key=version_key),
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
        staging.rename(output)
    finally:
        if staging.exists():
            shutil.rmtree(staging)
    return evidence


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--version', required=True)
    parser.add_argument('--tag', required=True)
    parser.add_argument('--source-commit', required=True)
    parser.add_argument('--source-repository', required=True, type=Path)
    parser.add_argument('--cli-zip', required=True, type=Path)
    parser.add_argument('--cli-checksum', required=True, type=Path)
    parser.add_argument('--previous-site', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--evidence', required=True, type=Path)
    args = parser.parse_args()
    try:
        for root in (args.previous_site, args.output):
            require(not args.evidence.resolve().is_relative_to(root.resolve()), 'EVIDENCE_INSIDE_SITE', str(root))
        require(not args.evidence.exists(), 'EVIDENCE_EXISTS', str(args.evidence))
        with tempfile.TemporaryDirectory(prefix='dialogue-pages-collection-') as temporary:
            release = collect_release(args.version, args.tag, args.source_commit, args.source_repository,
                                      args.cli_zip, args.cli_checksum, Path(temporary) / 'collection')
            evidence = merge_site(args.previous_site, release, args.output, history_bytes=repository_history(args.source_repository),
                                  source_repository=args.source_repository)
        args.evidence.parent.mkdir(parents=True, exist_ok=True)
        args.evidence.write_bytes(canonical_json(evidence))
        print(f'Prepared Pages tree successfully (version={args.version}, files={len(evidence["files"])}, sizeBytes={evidence["siteBytes"]})')
    except (ValueError, OSError, subprocess.SubprocessError, zipfile.BadZipFile, ET.ParseError) as error:
        print('Pages preparation failed (reason=' + (str(error) if isinstance(error, ValueError)
                                                   else type(error).__name__) + ')', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
