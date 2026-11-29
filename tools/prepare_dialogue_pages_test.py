"""Offline synthetic importer tests; these fixtures prove no public release availability."""
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

import prepare_dialogue_pages as pages


# Deliberately synthetic bytes, never a relabelled SDK Review publication.
def offline_release(version='2.0.0', source_time=1700000000):
    publications = {}
    for module in pages.MODULES:
        for suffix in pages.PRIMARY_SUFFIXES:
            name = f'gg/grounds/{module}/{version}/{module}-{version}{suffix}'
            publications[name] = f'OFFLINE SYNTHETIC {module} {version} {suffix}\n'.encode()
    payload = io.BytesIO()
    with zipfile.ZipFile(payload, 'w') as archive:
        base = f'dialogue-cli-{version}'
        for name in ('bin/dialogue', 'bin/dialogue.bat', 'LICENSE', 'NOTICE',
                     'licenses/Apache-2.0.txt', 'licenses/DEPENDENCIES.txt'):
            archive.writestr(zipfile.ZipInfo(base + '/' + name, (2000, 1, 1, 0, 0, 0)), 'OFFLINE SYNTHETIC')
        for module in ('dialogue-core', 'dialogue-json', 'dialogue-cli'):
            archive.writestr(zipfile.ZipInfo(f'{base}/lib/{module}-{version}.jar', (2000, 1, 1, 0, 0, 0)),
                             publications[f'gg/grounds/{module}/{version}/{module}-{version}.jar'])
    return pages.assemble_release(version, 'v' + version, 'a' * 40, source_time,
                                  publications, payload.getvalue())


def tree(path):
    return {p.relative_to(path).as_posix(): p.read_bytes()
            for p in path.rglob('*') if p.is_file()}


class OfflinePagesMergerTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='offline-dialogue-pages-')
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.prior = self.root / 'prior'
        self.prior.mkdir()
        (self.prior / 'CNAME').write_bytes(b'docs.example.invalid\n')
        (self.prior / 'docs').mkdir()
        (self.prior / 'docs/index.html').write_bytes(b'\x00 public documentation \xff')
        self.release = offline_release()

    def merge(self, prior=None, release=None, name='out', **kwargs):
        output = self.root / name
        evidence = pages.merge_site(prior or self.prior, release or self.release, output,
                                    history_bytes=1000, **kwargs)
        return output, evidence

    def test_append_two_releases_preserves_old_immutable_files_and_unrelated_docs(self):
        first, _ = self.merge()
        before = tree(first)
        second, evidence = self.merge(first, offline_release('2.1.0', 1700000100), 'second')
        after = tree(second)
        for name, payload in before.items():
            if 'maven-metadata.xml' not in name:
                self.assertEqual(payload, after[name], name)
        self.assertEqual(b'docs.example.invalid\n', after['CNAME'])
        self.assertEqual(before['docs/index.html'], after['docs/index.html'])
        self.assertEqual(['2.0.0'], evidence['preservedVersions'])
        self.assertTrue(evidence['previousImmutableBytesUnchanged'])
        self.assertEqual(sum(map(len, after.values())), evidence['siteBytes'])
        self.assertEqual(len(after), len(evidence['files']))
        self.assertNotIn(str(self.root), json.dumps(evidence))
        expected_hash = hashlib.sha256(pages.canonical_json(evidence['files'])).hexdigest()
        self.assertEqual(expected_hash, evidence['treeSha256'])

    def test_identical_retry_has_exact_same_tree_and_immutable_manifest(self):
        first, _ = self.merge()
        second, evidence = self.merge(first, name='retry')
        self.assertEqual(tree(first), tree(second))
        self.assertTrue(evidence['identicalRetry'])
        manifest = json.loads((second / 'maven/_releases/2.0.0/manifest.json').read_bytes())
        self.assertEqual('v2.0.0', manifest['tag'])
        self.assertEqual('a' * 40, manifest['sourceCommit'])
        self.assertEqual(31, len(manifest['files']))
        self.assertNotIn(str(self.root), json.dumps(manifest))

    def test_partial_changed_missing_extra_and_mixed_cohort_fail_without_writing(self):
        first, _ = self.merge()
        original = tree(first)
        primary = 'maven/gg/grounds/dialogue-core/2.0.0/dialogue-core-2.0.0.jar'
        changes = {
            'changed': lambda: (first / primary).write_bytes(b'changed'),
            'missing': lambda: (first / (primary + '.sha256')).unlink(),
            'extra': lambda: (first / (primary + '.unexpected')).write_bytes(b'extra'),
            'mixed': lambda: (first / primary).rename(first / primary.replace('core-2.0.0.jar', 'core-9.9.9.jar')),
            'partial': lambda: (first / 'maven/_releases/2.0.0/manifest.json').unlink(),
        }
        for name, change in changes.items():
            with self.subTest(name=name):
                for path in first.rglob('*'):
                    if path.is_file():
                        path.unlink()
                for relative, payload in original.items():
                    path = first / relative
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(payload)
                change()
                corrupt = tree(first)
                with self.assertRaises(ValueError):
                    self.merge(first, name='reject-' + name)
                self.assertEqual(corrupt, tree(first))
                self.assertFalse((self.root / ('reject-' + name)).exists())

    def test_forbidden_extra_release_payload_cannot_hide_behind_exclusion_rules(self):
        first, _ = self.merge()
        for name in ('.env', 'extra.log', '__pycache__/extra.pyc'):
            with self.subTest(name=name):
                extra = first / 'maven/gg/grounds/dialogue-core/2.0.0' / name
                extra.parent.mkdir(exist_ok=True)
                extra.write_bytes(b'unexpected immutable payload')
                with self.assertRaisesRegex(ValueError, 'RELEASE_PAYLOAD'):
                    self.merge(first, name='excluded-extra-' + name.replace('/', '-'))
                extra.unlink()
                if extra.parent.name == '__pycache__':
                    extra.parent.rmdir()

    def test_new_changed_cohort_or_provenance_cannot_replace_existing_version(self):
        first, _ = self.merge()
        changed = offline_release(source_time=1700000001)
        with self.assertRaisesRegex(ValueError, 'IMMUTABLE'):
            self.merge(first, changed, 'changed-release')
        altered = dict(self.release)
        altered['version'] = '2.1.0'
        with self.assertRaises(ValueError):
            self.merge(first, altered, 'mixed-release')

    def test_authoritative_cli_checksum_bytes_are_preserved_and_bound_on_retry(self):
        release = dict(self.release)
        original = release['cliChecksum']
        release['cliChecksum'] = original.rstrip(b'\n').replace(b'  dialogue', b' *dialogue')
        first, _ = self.merge(release=release)
        path = first / (pages.cli_path('2.0.0') + '.sha256')
        self.assertEqual(release['cliChecksum'], path.read_bytes())
        manifest = json.loads((first / 'maven/_releases/2.0.0/manifest.json').read_bytes())
        self.assertEqual(pages.file_record(release['cliChecksum'])['sha256'], manifest['cliChecksum']['sha256'])
        with self.assertRaisesRegex(ValueError, 'IMMUTABLE'):
            self.merge(first, self.release, 'checksum-byte-change')

    def test_out_of_order_import_keeps_latest_release_and_deterministic_timestamp(self):
        first, _ = self.merge(release=offline_release('2.10.0', 1700000200))
        second, _ = self.merge(first, offline_release('2.2.0', 1700000000), 'second')
        for module in pages.MODULES:
            path = second / f'maven/gg/grounds/{module}/maven-metadata.xml'
            metadata = ET.fromstring(path.read_bytes())
            self.assertEqual(['2.2.0', '2.10.0'],
                             [v.text for v in metadata.findall('./versioning/versions/version')])
            self.assertEqual('2.10.0', metadata.findtext('./versioning/latest'))
            self.assertEqual('2.10.0', metadata.findtext('./versioning/release'))
            self.assertEqual('20231114221640', metadata.findtext('./versioning/lastUpdated'))
            for algorithm in pages.DIGESTS:
                self.assertEqual(hashlib.new(algorithm, path.read_bytes()).hexdigest() + '\n',
                                 Path(str(path) + '.' + algorithm).read_text())
        alternate, _ = self.merge(release=offline_release('2.2.0', 1700000000), name='alternate')
        union, _ = self.merge(alternate, offline_release('2.10.0', 1700000200), 'union')
        self.assertEqual(tree(second), tree(union))

    def test_every_primary_manifest_and_metadata_has_all_digest_sidecars(self):
        output, _ = self.merge()
        files = tree(output)
        for relative, payload in files.items():
            if relative.startswith('maven/') and not relative.endswith(tuple('.' + d for d in pages.DIGESTS)):
                for algorithm in pages.DIGESTS:
                    if relative.endswith('.zip') and algorithm == 'sha256':
                        pages.validate_cli_checksum(payload, files[relative + '.sha256'], '2.0.0')
                    else:
                        self.assertEqual((hashlib.new(algorithm, payload).hexdigest() + '\n').encode(),
                                         files[relative + '.' + algorithm])

    def test_excluded_checkout_caches_environment_and_private_inputs_are_not_copied(self):
        for directory in ('.git', '__pycache__', '.gradle', 'private-stories', 'voice-bank', 'paid-inputs'):
            (self.prior / directory).mkdir()
            (self.prior / directory / 'secret').write_bytes(b'not public')
        (self.prior / '.env').write_bytes(b'not public')
        output, _ = self.merge()
        self.assertFalse(any(b'not public' in payload for payload in tree(output).values()))

    def test_source_checkout_cannot_be_used_as_previous_public_site(self):
        (self.prior / 'settings.gradle.kts').write_bytes(b'OFFLINE source checkout marker')
        with self.assertRaisesRegex(ValueError, 'SITE_SOURCE_CHECKOUT'):
            self.merge()
        self.assertFalse((self.root / 'out').exists())

    def test_symlink_special_file_and_nonportable_path_fail_closed(self):
        link = self.prior / 'linked'
        link.symlink_to(self.prior / 'CNAME')
        with self.assertRaisesRegex(ValueError, 'SITE_FILE_TYPE'):
            self.merge()
        link.unlink()
        if hasattr(os, 'mkfifo'):
            os.mkfifo(link)
            with self.assertRaisesRegex(ValueError, 'SITE_FILE_TYPE'):
                self.merge()
            link.unlink()
        (self.prior / 'bad\\path').write_bytes(b'x')
        with self.assertRaisesRegex(ValueError, 'SITE_PATH'):
            self.merge()
        self.assertFalse((self.root / 'out').exists())

    def test_site_capacity_and_history_growth_reject_before_output_and_preserve_prior(self):
        prior = tree(self.prior)
        with patch.object(pages, 'CAP_BYTES', 10):
            with self.assertRaisesRegex(ValueError, 'SITE_CAPACITY'):
                self.merge()
        self.assertFalse((self.root / 'out').exists())
        with patch.object(pages, 'CAP_BYTES', 1001):
            # The separate history gate includes every newly persisted blob.
            with self.assertRaisesRegex(ValueError, 'HISTORY_CAPACITY|SITE_CAPACITY'):
                self.merge()
        self.assertEqual(prior, tree(self.prior))

    def test_history_projection_accounts_for_git_object_and_tree_overhead(self):
        _, evidence = self.merge()
        self.assertGreater(evidence['historyAddedBytesUpperBound'], evidence['siteBytes'])
        self.assertEqual(1000 + evidence['historyAddedBytesUpperBound'], evidence['projectedHistoryBytes'])
        self.assertGreater(evidence['historyObjectOverheadBytes'], 0)

    def test_history_limit_is_independent_of_small_current_tree(self):
        with self.assertRaisesRegex(ValueError, 'HISTORY_CAPACITY'):
            pages.merge_site(self.prior, self.release, self.root / 'out', history_bytes=pages.CAP_BYTES)
        self.assertFalse((self.root / 'out').exists())

    def test_output_must_be_separate_absent_and_not_contain_input(self):
        for output in (self.prior, self.prior / 'nested', self.root):
            with self.subTest(output=output), self.assertRaisesRegex(ValueError, 'OUTPUT'):
                pages.merge_site(self.prior, self.release, output, history_bytes=0)

    def test_unexpected_maven_payload_and_noncanonical_manifest_fail(self):
        (self.prior / 'maven').mkdir()
        (self.prior / 'maven/unexpected.jar').write_bytes(b'not reviewed')
        with self.assertRaisesRegex(ValueError, 'RELEASE_PAYLOAD'):
            self.merge()
        (self.prior / 'maven/unexpected.jar').unlink()
        first, _ = self.merge()
        manifest = first / 'maven/_releases/2.0.0/manifest.json'
        manifest.write_text(json.dumps(json.loads(manifest.read_text()), indent=3))
        with self.assertRaisesRegex(ValueError, 'IMMUTABLE'):
            self.merge(first, name='noncanonical')


class OfflineReleaseCollectionTest(unittest.TestCase):
    def test_rejects_snapshots_traversal_invalid_tag_commit_and_timestamp(self):
        for version in ('0.1.0-SNAPSHOT', '2.0.0-snapshot', '../2.0.0', '2.0', '2.0.0/a', '2.0.0..a'):
            with self.subTest(version=version), self.assertRaises(ValueError):
                pages.validate_identity(version, 'v' + version, 'a' * 40, 1700000000)
        for tag, source, timestamp in (('other', 'a' * 40, 1700000000),
                                       ('v2.0.0', 'not-sha', 1700000000),
                                       ('v2.0.0', 'a' * 40, True),
                                       ('v2.0.0', 'a' * 40, -1)):
            with self.assertRaises(ValueError):
                pages.validate_identity('2.0.0', tag, source, timestamp)

    def test_missing_extra_mixed_module_files_and_bundled_cli_mismatch_are_rejected(self):
        release = offline_release()
        publications = {p.removeprefix('maven/'): b for p, b in release['primaryFiles'].items()
                        if not p.endswith('.zip')}
        cli = next(b for p, b in release['primaryFiles'].items() if p.endswith('.zip'))
        mutations = [dict(list(publications.items())[1:]), dict(publications, unexpected=b'x')]
        changed = dict(publications)
        path = next(p for p in changed if p.endswith('dialogue-core-2.0.0.jar'))
        changed[path] = b'different cohort'
        mutations.append(changed)
        for files in mutations:
            with self.assertRaises(ValueError):
                pages.assemble_release('2.0.0', 'v2.0.0', 'a' * 40, 1700000000, files, cli)

    def test_cli_archive_traversal_duplicate_and_special_files_reject(self):
        release = offline_release()
        publications = {p.removeprefix('maven/'): b for p, b in release['primaryFiles'].items()
                        if not p.endswith('.zip')}
        for name, mode in (('../escape', 0o100644), ('dialogue-cli-2.0.0/pipe', 0o010644)):
            with self.subTest(name=name):
                buffer = io.BytesIO()
                with zipfile.ZipFile(buffer, 'w') as archive:
                    entry = zipfile.ZipInfo(name)
                    entry.external_attr = mode << 16
                    archive.writestr(entry, b'bad')
                with self.assertRaises(ValueError):
                    pages.assemble_release('2.0.0', 'v2.0.0', 'a' * 40, 1700000000,
                                           publications, buffer.getvalue())

    def test_unexpected_cli_payload_cannot_smuggle_private_inputs(self):
        release = offline_release()
        publications = {p.removeprefix('maven/'): b for p, b in release['primaryFiles'].items()
                        if not p.endswith('.zip')}
        cli = next(b for p, b in release['primaryFiles'].items() if p.endswith('.zip'))
        for extra in ('private-stories/private.json', 'lib/unreviewed-1.0.jar', 'bin/extra', '.env'):
            buffer = io.BytesIO(cli)
            with zipfile.ZipFile(buffer, 'a') as archive:
                archive.writestr('dialogue-cli-2.0.0/' + extra, 'OFFLINE private input')
            with self.subTest(extra=extra), self.assertRaisesRegex(ValueError, 'CLI_ARCHIVE_PATH'):
                pages.assemble_release('2.0.0', 'v2.0.0', 'a' * 40, 1700000000,
                                       publications, buffer.getvalue())

    def test_cli_checksum_requires_exact_asset_name_and_digest(self):
        payload = b'OFFLINE SYNTHETIC ZIP'
        digest = hashlib.sha256(payload).hexdigest()
        pages.validate_cli_checksum(payload, (digest + '  dialogue-cli-2.0.0.zip\n').encode(), '2.0.0')
        for checksum in (digest, digest + '  ../dialogue-cli-2.0.0.zip\n',
                         '0' * 64 + '  dialogue-cli-2.0.0.zip\n',
                         digest + '  dialogue-cli-2.0.0.zip\nextra'):
            with self.assertRaisesRegex(ValueError, 'CLI_CHECKSUM'):
                pages.validate_cli_checksum(payload, checksum.encode(), '2.0.0')

    def test_collect_reuses_downloader_and_gate_checks_inventory_and_tag_after_gate(self):
        # Mock only the unavailable GitHub/authenticated gate boundary. No network or credentials.
        release = offline_release()
        with tempfile.TemporaryDirectory(prefix='offline-collection-') as temporary:
            root = Path(temporary)
            cli = root / 'dialogue-cli-2.0.0.zip'
            cli.write_bytes(next(b for p, b in release['primaryFiles'].items() if p.endswith('.zip')))
            checksum = Path(str(cli) + '.sha256')
            checksum.write_text(hashlib.sha256(cli.read_bytes()).hexdigest() + '  ' + cli.name + '\n')
            calls = []
            def download(version, repository):
                calls.append('download')
                for relative, payload in release['primaryFiles'].items():
                    if relative.endswith('.zip'):
                        continue
                    path = repository / relative.removeprefix('maven/')
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(payload)
            def gate(repository, version):
                calls.append('gate')
                return {'version': version, 'files': {p.removeprefix('maven/'): pages.file_record(b)
                        for p, b in release['primaryFiles'].items() if not p.endswith('.zip')}}
            def tag(*args):
                calls.append('tag')
                return 1700000000
            with patch.object(pages, 'download_artifacts', side_effect=download), \
                    patch.object(pages, 'validate_publications', side_effect=gate), \
                    patch.object(pages, 'verify_tag', side_effect=tag):
                collected = pages.collect_release('2.0.0', 'v2.0.0', 'a' * 40, root,
                                                  cli, checksum, root / 'download')
            self.assertEqual(release, collected)
            self.assertEqual(['tag', 'download', 'gate', 'tag'], calls)
            with patch.object(pages, 'download_artifacts', side_effect=download), \
                    patch.object(pages, 'validate_publications', side_effect=gate), \
                    patch.object(pages, 'verify_tag', side_effect=[1700000000, ValueError('TAG_MOVED')]):
                with self.assertRaisesRegex(ValueError, 'TAG_MOVED'):
                    pages.collect_release('2.0.0', 'v2.0.0', 'a' * 40, root,
                                           cli, checksum, root / 'download-again')

    def test_collection_rejects_unexpected_download_and_wrong_gate_inventory(self):
        release = offline_release()
        for mutation in ('extra-download', 'missing-inventory', 'changed-inventory'):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                cli = root / 'dialogue-cli-2.0.0.zip'
                cli.write_bytes(next(b for p, b in release['primaryFiles'].items() if p.endswith('.zip')))
                checksum = Path(str(cli) + '.sha256')
                checksum.write_bytes(release['cliChecksum'])
                def download(version, repository):
                    for relative, payload in release['primaryFiles'].items():
                        if not relative.endswith('.zip'):
                            path = repository / relative.removeprefix('maven/')
                            path.parent.mkdir(parents=True, exist_ok=True)
                            path.write_bytes(payload)
                    if mutation == 'extra-download':
                        (repository / 'extra.jar').write_bytes(b'OFFLINE unexpected')
                inventory = {p.removeprefix('maven/'): pages.file_record(b)
                             for p, b in release['primaryFiles'].items() if not p.endswith('.zip')}
                if mutation == 'missing-inventory':
                    inventory.pop(next(iter(inventory)))
                if mutation == 'changed-inventory':
                    inventory[next(iter(inventory))]['sha512'] = '0' * 128
                with patch.object(pages, 'download_artifacts', side_effect=download), \
                        patch.object(pages, 'validate_publications', return_value={'version': '2.0.0', 'files': inventory}), \
                        patch.object(pages, 'verify_tag', return_value=1700000000):
                    with self.assertRaisesRegex(ValueError, 'RELEASE_PAYLOAD|PUBLIC_ARTIFACT_INVENTORY'):
                        pages.collect_release('2.0.0', 'v2.0.0', 'a' * 40, root, cli, checksum, root / 'download')

    def test_snapshot_process_fails_before_any_git_or_network_request(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            args = ['--version', '0.1.0-SNAPSHOT', '--tag', 'v0.1.0-SNAPSHOT',
                    '--source-commit', 'a' * 40, '--source-repository', str(root),
                    '--cli-zip', str(root / 'unused.zip'), '--cli-checksum', str(root / 'unused.sha256'),
                    '--output', str(root / 'output'),
                    '--evidence', str(root / 'evidence.json'), '--initial-site',
                    '--publisher', 'offline-fixture', '--run-id', '123', '--run-attempt', '1']
            result = subprocess.run([sys.executable, str(Path(pages.__file__)), *args],
                                    capture_output=True, text=True, timeout=10)
            self.assertEqual(1, result.returncode)
            self.assertIn('RELEASE_VERSION_REQUIRED', result.stderr)
            self.assertNotIn('Traceback', result.stderr)
            self.assertFalse((root / 'output').exists())
            self.assertFalse((root / 'evidence.json').exists())

    def test_tag_recheck_failure_prevents_persistence(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'prior').mkdir()
            with patch.object(pages, 'verify_tag', side_effect=ValueError('TAG_MOVED')):
                with self.assertRaisesRegex(ValueError, 'TAG_MOVED'):
                    pages.merge_site(root / 'prior', offline_release(), root / 'out',
                                     history_bytes=0, source_repository=root)
            self.assertFalse((root / 'out').exists())

    def test_release_order_uses_maven_qualifiers_and_numeric_segments(self):
        versions = ['2.0.0-sp1', '2.0.0', '2.0.0-rc10', '2.0.0-alpha1',
                    '2.0.0-beta2', '2.0.0-rc2', '2.0.0-milestone1', '2.0.0-2',
                    '2.0.0-foo1', '2.0.0-foo2']
        self.assertEqual(['2.0.0-alpha1', '2.0.0-beta2', '2.0.0-milestone1',
                          '2.0.0-rc2', '2.0.0-rc10', '2.0.0', '2.0.0-sp1',
                          '2.0.0-foo1', '2.0.0-foo2', '2.0.0-2'],
                         sorted(versions, key=pages.version_key))
        for alias in ('2.0.0-final', '2.0.0-GA', '2.0.0-release'):
            with self.subTest(alias=alias):
                metadata = pages.update_metadata({'2.0.0': offline_release(), alias: offline_release(alias)})
                index = ET.fromstring(metadata['maven/gg/grounds/dialogue-core/maven-metadata.xml'])
                self.assertEqual({'2.0.0', alias}, {e.text for e in index.findall('./versioning/versions/version')})

    def test_remote_tag_is_rechecked_with_peeled_commit_without_configurable_destination(self):
        for remote in ('a' * 40 + '\trefs/tags/v2.0.0',
                       'b' * 40 + '\trefs/tags/v2.0.0\n' + 'a' * 40 + '\trefs/tags/v2.0.0^{}'):
            with patch.object(pages, 'git', side_effect=['a' * 40, '1700000000', remote]) as command:
                self.assertEqual(1700000000, pages.verify_tag(Path('/offline'), '2.0.0', 'v2.0.0', 'a' * 40))
            self.assertEqual(('ls-remote', '--tags', 'https://github.com/groundsgg/library-dialogue.git',
                              'refs/tags/v2.0.0', 'refs/tags/v2.0.0^{}'), command.call_args.args[1:])
        with patch.object(pages, 'git', side_effect=['a' * 40, '1700000000', 'b' * 40 + '\trefs/tags/v2.0.0']):
            with self.assertRaisesRegex(ValueError, 'TAG_MOVED'):
                pages.verify_tag(Path('/offline'), '2.0.0', 'v2.0.0', 'a' * 40)

    def test_history_check_rejects_shallow_and_partial_clones(self):
        with patch.object(pages, 'git', return_value='true'):
            with self.assertRaisesRegex(ValueError, 'HISTORY_INCOMPLETE'):
                pages.repository_history(Path('/offline'))
        partial = subprocess.CompletedProcess([], 0, 'remote.origin.promisor true\n', '')
        with patch.object(pages, 'git', return_value='false'), patch.object(pages.subprocess, 'run', return_value=partial):
            with self.assertRaisesRegex(ValueError, 'HISTORY_INCOMPLETE'):
                pages.repository_history(Path('/offline'))

    def test_help_and_malformed_args_are_useful_without_network_or_public_success(self):
        tool = Path(pages.__file__)
        for args, expected in ((['--help'], 0), ([], 2), (['--registry', 'https://invalid'], 2),
                               (['--token', 'never-a-real-token'], 2)):
            result = subprocess.run([sys.executable, str(tool), *args], capture_output=True, text=True)
            self.assertEqual(expected, result.returncode)
            self.assertNotIn('DIALOGUE_REMOTE_CONSUMERS_OK', result.stdout + result.stderr)
            self.assertNotIn('Traceback', result.stderr)
            self.assertIn('usage:', result.stdout + result.stderr)


class ReviewedProductionBoundaryTest(unittest.TestCase):
    """Offline committed Git fixtures, never SDK release/publication proof."""
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='offline-pages-review-')
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.source = self.root / 'source'
        self.source_commit = self.commit(self.source, {'OFFLINE-SOURCE.txt': b'OFFLINE synthetic source\n'})
        self.previous = self.root / 'previous'
        self.previous_commit = self.commit(self.previous, {
            'CNAME': b'committed.invalid\n', 'docs/public-build.log': b'OFFLINE public transcript\n'})
        self.release = offline_release()
        self.release['sourceCommit'] = self.source_commit

    def git(self, repository, *args):
        return subprocess.check_output(['git', '-c', 'commit.gpgsign=false', '-C', str(repository), *args], text=True).strip()

    def commit(self, repository, files):
        repository.mkdir(parents=True, exist_ok=True)
        if not (repository / '.git').exists():
            self.git(repository, 'init', '-q')
        for name, payload in files.items():
            path = repository / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(payload)
        self.git(repository, 'add', '--all')
        self.git(repository, '-c', 'user.name=Offline Fixture', '-c', 'user.email=offline@example.invalid',
                 'commit', '-qm', 'test: offline synthetic committed site')
        return self.git(repository, 'rev-parse', 'HEAD')

    def arguments(self, output=None, evidence=None, initial=False, attempt='1'):
        args = ['prepare_dialogue_pages.py', '--version', '2.0.0', '--tag', 'v2.0.0',
                '--source-commit', self.source_commit, '--source-repository', str(self.source),
                '--cli-zip', str(self.root / 'unused.zip'), '--cli-checksum', str(self.root / 'unused.sha256'),
                '--output', str(output or self.root / 'out'), '--evidence', str(evidence or self.root / 'receipt.json'),
                '--publisher', 'offline-fixture', '--run-id', '123', '--run-attempt', attempt]
        if initial:
            return args + ['--initial-site']
        return args + ['--previous-site', str(self.previous), '--previous-commit', self.previous_commit]

    def run_command(self, args):
        import contextlib
        output, error = io.StringIO(), io.StringIO()
        with patch.object(pages, 'collect_release', return_value=self.release) as collect, \
                patch.object(pages, 'verify_tag', return_value=1700000000), \
                patch.object(sys, 'argv', args), contextlib.redirect_stdout(output), contextlib.redirect_stderr(error):
            result = pages.main()
        return result, output.getvalue(), error.getvalue(), collect.call_count

    def test_production_reads_identified_committed_blobs_not_worktree_index_or_untracked(self):
        (self.previous / 'CNAME').write_bytes(b'OFFLINE dirty CNAME\n')
        (self.previous / 'docs/public-build.log').unlink()
        (self.previous / 'staged.txt').write_bytes(b'OFFLINE staged, never committed\n')
        self.git(self.previous, 'add', '--all')
        (self.previous / 'untracked.txt').write_bytes(b'OFFLINE untracked\n')
        (self.previous / '.env').write_bytes(b'OFFLINE untracked private input\n')
        before = tree(self.previous)
        result, output, error, _ = self.run_command(self.arguments())
        self.assertEqual(0, result, error)
        final = tree(self.root / 'out')
        self.assertEqual(b'committed.invalid\n', final['CNAME'])
        self.assertEqual(b'OFFLINE public transcript\n', final['docs/public-build.log'])
        self.assertNotIn('staged.txt', final)
        self.assertNotIn('untracked.txt', final)
        self.assertNotIn('.env', final)
        self.assertEqual(before, tree(self.previous))
        receipt = json.loads((self.root / 'receipt.json').read_bytes())
        self.assertEqual(self.previous_commit, receipt['previousSite']['commit'])
        self.assertFalse(receipt['previousSite']['initial'])
        self.assertNotIn('DIALOGUE_REMOTE_CONSUMERS_OK', output)

    def test_forbidden_committed_payload_fails_explicitly_before_collection_or_staging(self):
        for name in ('.env', 'private-stories/private.json', '__pycache__/cache.pyc', 'voice-bank/paid.bin'):
            with self.subTest(name=name):
                commit = self.commit(self.previous, {name: b'OFFLINE forbidden tracked payload'})
                args = self.arguments()
                args[args.index('--previous-commit') + 1] = commit
                result, _, error, calls = self.run_command(args)
                self.assertEqual(1, result)
                self.assertIn(name, error)
                self.assertIn('SITE_FORBIDDEN_PAYLOAD', error)
                self.assertEqual(0, calls)
                self.assertFalse((self.root / 'out').exists())
                self.assertFalse((self.root / 'receipt.json').exists())
                self.git(self.previous, 'reset', '--hard', self.previous_commit)

    def test_committed_symlink_is_rejected_even_if_worktree_file_is_regular(self):
        link = self.previous / 'link'
        link.symlink_to('CNAME')
        self.git(self.previous, 'add', 'link')
        self.git(self.previous, '-c', 'user.name=Offline Fixture', '-c', 'user.email=offline@example.invalid',
                 'commit', '-qm', 'test: offline symlink fixture')
        commit = self.git(self.previous, 'rev-parse', 'HEAD')
        link.unlink()
        link.write_bytes(b'OFFLINE regular replacement')
        with self.assertRaisesRegex(ValueError, 'SITE_FILE_TYPE.*link'):
            pages.read_committed_site(self.previous, commit)

    def test_initial_empty_site_is_explicit_and_not_guessed_from_directory_contents(self):
        import contextlib
        args = self.arguments()
        offset = args.index('--previous-commit')
        del args[offset:offset + 2]
        with patch.object(sys, 'argv', args), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as caught:
                pages.main()
        self.assertEqual(2, caught.exception.code)
        result, _, error, _ = self.run_command(self.arguments(initial=True))
        self.assertEqual(0, result, error)
        receipt = json.loads((self.root / 'receipt.json').read_bytes())
        self.assertEqual({'initial': True, 'commit': None}, receipt['previousSite'])

    def test_separate_object_stores_are_measured_and_bind_both_selected_histories(self):
        history = pages.repository_history(self.source, self.source_commit,
                                           self.previous, self.previous_commit)
        self.assertEqual(2, len(history['stores']))
        self.assertGreater(history['bytes'], 0)
        self.assertEqual(sum(s['bytes'] for s in history['stores']), history['bytes'])
        checked = {commit for store in history['stores'] for commit in store['checkedCommits']}
        self.assertEqual({self.source_commit, self.previous_commit}, checked)
        self.assertTrue(all(store['complete'] and store['reachableObjectCount'] > 0 for store in history['stores']))
        with self.assertRaisesRegex(ValueError, 'HISTORY_COMMIT'):
            pages.repository_history(self.source, self.previous_commit)

    def test_shared_object_store_roles_are_checked_once(self):
        history = pages.repository_history(self.source, self.source_commit, self.source, self.source_commit)
        self.assertEqual(1, len(history['stores']))
        self.assertEqual(['source', 'persistence'], history['stores'][0]['roles'])

    def test_shared_clone_alternates_and_environment_alternates_are_rejected(self):
        shared = self.root / 'shared'
        subprocess.run(['git', 'clone', '--shared', '--quiet', str(self.source), str(shared)], check=True)
        with self.assertRaisesRegex(ValueError, 'HISTORY_ALTERNATES'):
            pages.repository_history(shared, self.source_commit)
        with self.assertRaisesRegex(ValueError, 'HISTORY_ALTERNATES'):
            pages.repository_history(self.source, self.source_commit, shared, self.source_commit)
        with patch.dict(os.environ, {'GIT_ALTERNATE_OBJECT_DIRECTORIES': str(self.source / '.git/objects')}):
            with self.assertRaisesRegex(ValueError, 'HISTORY_ALTERNATES'):
                pages.repository_history(self.previous, self.previous_commit)

    def test_missing_history_object_fails_before_prepared_products(self):
        commit = self.previous_commit
        (self.previous / '.git/objects' / commit[:2] / commit[2:]).unlink()
        result, _, error, _ = self.run_command(self.arguments())
        self.assertEqual(1, result)
        self.assertNotIn('Traceback', error)
        self.assertFalse((self.root / 'out').exists())
        self.assertFalse((self.root / 'receipt.json').exists())

    def test_evidence_parent_failure_leaves_no_output_and_same_request_can_retry(self):
        blocker = self.root / 'receipt-parent'
        blocker.write_bytes(b'OFFLINE file, not directory')
        evidence = blocker / 'receipt.json'
        args = self.arguments(evidence=evidence)
        result, _, _, calls = self.run_command(args)
        self.assertEqual(1, result)
        self.assertEqual(0, calls)
        self.assertFalse((self.root / 'out').exists())
        blocker.unlink()
        result, _, error, _ = self.run_command(args)
        self.assertEqual(0, result, error)
        self.assertTrue(evidence.is_file())
        self.assertTrue((self.root / 'out').is_dir())

    def test_late_receipt_finalization_failure_rolls_back_only_owned_products_then_retries(self):
        args = self.arguments()
        prior = tree(self.previous)
        with patch('os.link', side_effect=OSError('OFFLINE injected evidence finalization failure')):
            result, _, _, _ = self.run_command(args)
        self.assertEqual(1, result)
        self.assertFalse((self.root / 'out').exists())
        self.assertFalse((self.root / 'receipt.json').exists())
        self.assertEqual(prior, tree(self.previous))
        result, _, error, _ = self.run_command(args)
        self.assertEqual(0, result, error)

    def test_staged_receipt_cleanup_failure_also_rolls_back_final_products(self):
        args = self.arguments()
        original = Path.unlink
        failed = False
        def unlink(path, *arguments, **kwargs):
            nonlocal failed
            if path.parent.name.startswith('.dialogue-pages-evidence-') and path.name == 'receipt.json' and not failed:
                failed = True
                raise OSError('OFFLINE injected staged receipt cleanup failure')
            return original(path, *arguments, **kwargs)
        with patch.object(Path, 'unlink', unlink):
            result, _, _, _ = self.run_command(args)
        self.assertEqual(1, result)
        self.assertFalse((self.root / 'out').exists())
        self.assertFalse((self.root / 'receipt.json').exists())
        result, _, error, _ = self.run_command(args)
        self.assertEqual(0, result, error)

    def test_receipts_bind_distinct_attempts_without_changing_any_site_bytes(self):
        for attempt in ('1', '2'):
            result, _, error, _ = self.run_command(self.arguments(
                output=self.root / ('out-' + attempt), evidence=self.root / ('receipt-' + attempt + '.json'),
                attempt=attempt))
            self.assertEqual(0, result, error)
        self.assertEqual(tree(self.root / 'out-1'), tree(self.root / 'out-2'))
        receipts = [json.loads((self.root / ('receipt-' + a + '.json')).read_bytes()) for a in ('1', '2')]
        self.assertEqual(['1', '2'], [r['publisher']['runAttempt'] for r in receipts])
        self.assertEqual('offline-fixture', receipts[0]['publisher']['actor'])
        self.assertEqual('123', receipts[0]['publisher']['runId'])
        self.assertEqual('groundsgg/library-dialogue', receipts[0]['publisher']['repository'])
        self.assertEqual(receipts[0]['treeSha256'], receipts[1]['treeSha256'])
        self.assertNotEqual(pages.canonical_json(receipts[0]), pages.canonical_json(receipts[1]))
        manifest = json.loads((self.root / 'out-1/maven/_releases/2.0.0/manifest.json').read_bytes())
        self.assertNotIn('publisher', manifest)
        self.assertNotIn('runId', manifest)

    def test_publisher_identity_accepts_the_workflow_bot_actor_form(self):
        args = self.arguments()
        args[args.index('--publisher') + 1] = 'github-actions[bot]'
        result, _, error, _ = self.run_command(args)
        self.assertEqual(0, result, error)
        receipt = json.loads((self.root / 'receipt.json').read_bytes())
        self.assertEqual('github-actions[bot]', receipt['publisher']['actor'])

    def test_destination_overlap_or_input_path_fails_without_changing_prior(self):
        before = tree(self.previous)
        for evidence in (self.root / 'out/receipt.json', self.previous / 'receipt.json', self.source / 'receipt.json'):
            result, _, _, _ = self.run_command(self.arguments(evidence=evidence))
            self.assertEqual(1, result)
            self.assertFalse((self.root / 'out').exists())
        self.assertEqual(before, tree(self.previous))


    def test_commit_graph_cannot_hide_a_missing_reachable_parent_object(self):
        parent = self.previous_commit
        tip = self.commit(self.previous, {'docs/second.txt': b'OFFLINE second commit\n'})
        self.git(self.previous, 'commit-graph', 'write', '--reachable')
        (self.previous / '.git/objects' / parent[:2] / parent[2:]).unlink()
        direct = subprocess.run(['git', '-C', str(self.previous), 'cat-file', '-s', parent],
                                capture_output=True, text=True)
        self.assertEqual(128, direct.returncode)
        with self.assertRaisesRegex(ValueError, 'HISTORY_INCOMPLETE|HISTORY_COMMIT'):
            pages.repository_history(self.source, self.source_commit, self.previous, tip)

    def test_git_routing_environment_cannot_substitute_a_different_explicit_store(self):
        # Clone all source objects into an independent store, then grow only its history.
        other = self.root / 'independent'
        subprocess.run(['git', 'clone', '--no-local', '--quiet', str(self.source), str(other)], check=True)
        tip = self.commit(other, {'other.txt': b'OFFLINE independent persistence history\n'})
        baseline = pages.repository_history(self.source, self.source_commit, other, self.source_commit)
        self.assertEqual(2, len(baseline['stores']))
        self.assertGreater(baseline['bytes'], baseline['stores'][0]['bytes'])
        for variable, value in (('GIT_DIR', str(self.source / '.git')),
                                ('GIT_COMMON_DIR', str(self.source / '.git')),
                                ('GIT_WORK_TREE', str(self.source))):
            with self.subTest(variable=variable), patch.dict(os.environ, {variable: value}):
                with self.assertRaisesRegex(ValueError, 'GIT_ROUTING_OVERRIDE'):
                    pages.repository_history(self.source, self.source_commit, other, self.source_commit)
                with self.assertRaisesRegex(ValueError, 'GIT_ROUTING_OVERRIDE'):
                    pages.git_bytes(other, 'cat-file', 'blob', tip + ':other.txt')

    def test_competing_empty_output_directory_and_receipt_are_preserved(self):
        output, evidence = self.root / 'out', self.root / 'receipt.json'
        exists = Path.exists
        calls, injected, identity = 0, False, None
        def interleave(path):
            nonlocal calls, injected, identity
            result = exists(path)
            if path == evidence:
                calls += 1
                if calls == 2 and not result and not injected:
                    output.mkdir()
                    identity = (output.stat().st_dev, output.stat().st_ino)
                    evidence.write_bytes(b'OFFLINE competing receipt\n')
                    injected = True
            return result
        with patch.object(Path, 'exists', interleave):
            result, _, _, _ = self.run_command(self.arguments())
        self.assertTrue(injected, 'the interleaving must occur after the last absence check')
        self.assertEqual(1, result)
        self.assertTrue(output.is_dir())
        self.assertEqual(identity, (output.stat().st_dev, output.stat().st_ino))
        self.assertEqual([], list(output.iterdir()))
        self.assertEqual(b'OFFLINE competing receipt\n', evidence.read_bytes())

    def test_rollback_does_not_remove_a_replacement_directory_owned_by_another_writer(self):
        output, evidence = self.root / 'out', self.root / 'receipt.json'
        identity = None
        def replace_then_fail(*args, **kwargs):
            nonlocal identity
            output.rename(self.root / 'moved-original-site')
            output.mkdir()
            identity = (output.stat().st_dev, output.stat().st_ino)
            evidence.write_bytes(b'OFFLINE replacement receipt\n')
            raise FileExistsError('OFFLINE competing writer replaced final path')
        with patch('os.link', side_effect=replace_then_fail):
            result, _, _, _ = self.run_command(self.arguments())
        self.assertEqual(1, result)
        self.assertTrue(output.is_dir())
        self.assertEqual(identity, (output.stat().st_dev, output.stat().st_ino))
        self.assertEqual(b'OFFLINE replacement receipt\n', evidence.read_bytes())

    @unittest.skipUnless(Path('/dev/full').exists(), 'requires the local full device')
    def test_real_process_status_failure_exits_zero_after_product_commit(self):
        tool_directory = str(Path(pages.__file__).parent)
        code = ('import sys\n'
                + 'sys.path.insert(0, ' + repr(tool_directory) + ')\n'
                + 'import prepare_dialogue_pages as pages\n'
                + 'from prepare_dialogue_pages_test import offline_release\n'
                + 'release = offline_release()\n'
                + 'release["sourceCommit"] = ' + repr(self.source_commit) + '\n'
                + 'pages.collect_release = lambda *args: release\n'
                + 'pages.verify_tag = lambda *args: 1700000000\n'
                + 'sys.argv = ' + repr(self.arguments()) + '\n'
                + 'sys.exit(pages.main())\n')
        with Path('/dev/full').open('wb', buffering=0) as sink:
            result = subprocess.run([sys.executable, '-c', code], stdout=sink, stderr=subprocess.PIPE,
                                    text=True, timeout=30)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn('Traceback', result.stderr)
        self.assertNotIn('Exception ignored', result.stderr)
        self.assertTrue((self.root / 'out').is_dir())
        self.assertTrue((self.root / 'receipt.json').is_file())

    @unittest.skipUnless(Path('/dev/full').exists(), 'requires the local full device')
    def test_status_write_failure_keeps_successful_commit_and_returns_success(self):
        import contextlib
        with (Path('/dev/full')).open('w', buffering=1) as failed_stdout:
            with patch.object(pages, 'collect_release', return_value=self.release), \
                    patch.object(pages, 'verify_tag', return_value=1700000000), \
                    patch.object(sys, 'argv', self.arguments()), contextlib.redirect_stdout(failed_stdout):
                result = pages.main()
        self.assertEqual(0, result)
        self.assertTrue((self.root / 'out').is_dir())
        self.assertTrue((self.root / 'receipt.json').is_file())


    def test_directory_rollback_never_destructively_resolves_the_public_name(self):
        target = self.root / 'rollback-site'
        target.mkdir()
        (target / 'owned.txt').write_bytes(b'OFFLINE owned site')
        expected = pages.product_identity(target)
        original = pages.shutil.rmtree
        public_deletes = []
        def swap_at_destructive_use(path, *args, **kwargs):
            if Path(path) == target:
                public_deletes.append(str(path))
                target.rename(self.root / 'moved-owned-site')
                target.mkdir()
                (target / 'foreign.txt').write_bytes(b'OFFLINE unrelated site')
            return original(path, *args, **kwargs)
        with patch.object(pages.shutil, 'rmtree', side_effect=swap_at_destructive_use):
            pages.discard_owned_product(target, expected, directory=True)
        self.assertEqual([], public_deletes, 'rollback must delete only an atomically claimed private entry')
        self.assertFalse(target.exists())

    def test_receipt_rollback_never_destructively_resolves_the_public_name(self):
        target = self.root / 'rollback-receipt.json'
        target.write_bytes(b'OFFLINE owned receipt')
        expected = pages.product_identity(target)
        original = Path.unlink
        public_deletes = []
        def swap_at_destructive_use(path, *args, **kwargs):
            if path == target:
                public_deletes.append(str(path))
                target.rename(self.root / 'moved-owned-receipt')
                target.write_bytes(b'OFFLINE unrelated receipt')
            return original(path, *args, **kwargs)
        with patch.object(Path, 'unlink', swap_at_destructive_use):
            pages.discard_owned_product(target, expected)
        self.assertEqual([], public_deletes, 'rollback must never unlink a publicly replaceable receipt')
        self.assertFalse(target.exists())

    def test_enclosing_cleanup_uses_private_claims_for_both_final_products(self):
        original_cleanup = tempfile.TemporaryDirectory.cleanup
        original_rmtree, original_unlink = pages.shutil.rmtree, Path.unlink
        failed, public_deletes = False, []
        output, evidence = self.root / 'out', self.root / 'receipt.json'
        def fail_outer_cleanup(directory):
            nonlocal failed
            if Path(directory.name).name.startswith('.dialogue-pages-prepare-') and not failed:
                failed = True
                raise OSError('OFFLINE injected enclosing temporary cleanup failure')
            return original_cleanup(directory)
        def rmtree(path, *args, **kwargs):
            if Path(path) == output:
                public_deletes.append('site')
                output.rename(self.root / 'outer-moved-site')
                output.mkdir()
                (output / 'foreign.txt').write_bytes(b'OFFLINE foreign site')
            return original_rmtree(path, *args, **kwargs)
        def unlink(path, *args, **kwargs):
            if path == evidence:
                public_deletes.append('receipt')
                evidence.rename(self.root / 'outer-moved-receipt')
                evidence.write_bytes(b'OFFLINE foreign receipt')
            return original_unlink(path, *args, **kwargs)
        with patch.object(tempfile.TemporaryDirectory, 'cleanup', fail_outer_cleanup), \
                patch.object(pages.shutil, 'rmtree', side_effect=rmtree), patch.object(Path, 'unlink', unlink):
            result, _, _, _ = self.run_command(self.arguments())
        self.assertTrue(failed)
        self.assertEqual(1, result)
        self.assertEqual([], public_deletes)
        self.assertFalse(output.exists())
        self.assertFalse(evidence.exists())
        result, _, error, _ = self.run_command(self.arguments())
        self.assertEqual(0, result, error)

    def test_retained_receipt_does_not_skip_site_rollback(self):
        original_cleanup = tempfile.TemporaryDirectory.cleanup
        original_rename = pages.commit_site_no_replace
        for cleanup, retain_site in (('evidence', False), ('prepare', False), ('prepare', True)):
            with self.subTest(cleanup=cleanup, retain_site=retain_site):
                product_root = self.root / f'{cleanup}-{retain_site}'
                output, evidence = product_root / 'out', product_root / 'receipt.json'
                args = self.arguments(output, evidence)
                receipt_bytes = b'OFFLINE foreign receipt'
                site_bytes = b'OFFLINE foreign site'
                injected = False

                def replace_products_and_fail_cleanup(directory):
                    nonlocal injected
                    if not injected and Path(directory.name).name.startswith(f'.dialogue-pages-{cleanup}-'):
                        self.assertTrue(output.is_dir())
                        self.assertTrue(evidence.is_file())
                        evidence.rename(product_root / 'original-receipt')
                        evidence.write_bytes(receipt_bytes)
                        if retain_site:
                            output.rename(product_root / 'original-site')
                            output.mkdir()
                            (output / 'foreign.txt').write_bytes(site_bytes)
                        original_cleanup(directory)
                        injected = True
                        raise OSError('OFFLINE injected temporary cleanup failure')
                    return original_cleanup(directory)

                def fail_restoration(source, destination):
                    if source.name == 'claimed' and destination in (evidence, output):
                        raise OSError('OFFLINE injected restoration failure')
                    return original_rename(source, destination)

                with patch.object(tempfile.TemporaryDirectory, 'cleanup', replace_products_and_fail_cleanup), \
                        patch.object(pages, 'commit_site_no_replace', side_effect=fail_restoration):
                    result, _, error, _ = self.run_command(args)

                self.assertTrue(injected)
                self.assertEqual(1, result)
                self.assertFalse(evidence.exists())
                site_removed = not output.exists()
                retained = list(product_root.glob('.dialogue-pages-rollback-*/claimed'))
                self.assertEqual(2 if retain_site else 1, len(retained), (retained, error))
                self.assertEqual(len(retained), error.count('ROLLBACK_RETAINED:'), error)
                for claim in retained:
                    self.assertIn(f'ROLLBACK_RETAINED: {claim}', error)
                    if claim.is_dir():
                        self.assertEqual(site_bytes, (claim / 'foreign.txt').read_bytes())
                    else:
                        self.assertEqual(receipt_bytes, claim.read_bytes())

                retry_result, _, retry_error, _ = self.run_command(args)
                self.assertEqual((True, 0), (site_removed, retry_result), retry_error)
                self.assertTrue(output.is_dir())
                self.assertTrue(evidence.is_file())

    def test_foreign_claim_is_restored_without_replacing_a_new_public_occupant(self):
        for directory in (False, True):
            with self.subTest(directory=directory):
                name = 'foreign-site' if directory else 'foreign-receipt'
                target = self.root / name
                if directory:
                    target.mkdir()
                    (target / 'foreign.txt').write_bytes(b'OFFLINE claimed foreign data')
                else:
                    target.write_bytes(b'OFFLINE claimed foreign data')
                expected = (0, 0, 0)  # Explicitly not this product's identity.
                original = pages.commit_site_no_replace
                restore_attempted = False
                def occupy_during_restore(source, destination):
                    nonlocal restore_attempted
                    if Path(destination) == target:
                        restore_attempted = True
                        if directory:
                            target.mkdir()
                            (target / 'new.txt').write_bytes(b'OFFLINE new public data')
                        else:
                            target.write_bytes(b'OFFLINE new public data')
                    return original(source, destination)
                with patch.object(pages, 'commit_site_no_replace', side_effect=occupy_during_restore):
                    with self.assertRaisesRegex(ValueError, 'ROLLBACK_RETAINED') as caught:
                        pages.discard_owned_product(target, expected, directory=directory)
                self.assertTrue(restore_attempted)
                retained = Path(str(caught.exception).split('ROLLBACK_RETAINED: ', 1)[1])
                self.assertTrue(retained.exists())
                self.assertEqual(b'OFFLINE claimed foreign data',
                                 (retained / 'foreign.txt').read_bytes() if directory else retained.read_bytes())
                self.assertEqual(b'OFFLINE new public data',
                                 (target / 'new.txt').read_bytes() if directory else target.read_bytes())

    def test_writer_arriving_after_private_claim_survives_owned_cleanup(self):
        for directory in (False, True):
            with self.subTest(directory=directory):
                target = self.root / ('late-site' if directory else 'late-receipt')
                if directory:
                    target.mkdir()
                    (target / 'owned.txt').write_bytes(b'OFFLINE owned site')
                else:
                    target.write_bytes(b'OFFLINE owned receipt')
                original = pages.product_identity
                expected = original(target)
                arrived = False
                def create_new_public_occupant(path):
                    nonlocal arrived
                    result = original(path)
                    if path.name == 'claimed' and not arrived:
                        self.assertFalse(target.exists())
                        if directory:
                            target.mkdir()
                            (target / 'foreign.txt').write_bytes(b'OFFLINE late foreign site')
                        else:
                            target.write_bytes(b'OFFLINE late foreign receipt')
                        arrived = True
                    return result
                with patch.object(pages, 'product_identity', side_effect=create_new_public_occupant):
                    pages.discard_owned_product(target, expected, directory=directory)
                self.assertTrue(arrived)
                self.assertEqual(b'OFFLINE late foreign site' if directory else b'OFFLINE late foreign receipt',
                                 (target / 'foreign.txt').read_bytes() if directory else target.read_bytes())

    def test_failed_restore_keeps_foreign_data_in_retained_private_quarantine(self):
        target = self.root / 'restore-io-failure'
        target.write_bytes(b'OFFLINE retained foreign receipt')
        original = pages.commit_site_no_replace
        def fail_restore(source, destination):
            if Path(destination) == target:
                raise OSError('OFFLINE injected restoration failure')
            return original(source, destination)
        with patch.object(pages, 'commit_site_no_replace', side_effect=fail_restore):
            with self.assertRaisesRegex(ValueError, 'ROLLBACK_RETAINED') as caught:
                pages.discard_owned_product(target, (0, 0, 0))
        retained = Path(str(caught.exception).split('ROLLBACK_RETAINED: ', 1)[1])
        self.assertEqual(b'OFFLINE retained foreign receipt', retained.read_bytes())
        self.assertFalse(target.exists())

    def test_failed_private_identity_check_restores_unclassified_data(self):
        target = self.root / 'unclassified-receipt'
        target.write_bytes(b'OFFLINE unclassified data')
        identity = pages.product_identity
        def fail_claimed_identity(path):
            if path.name == 'claimed':
                raise OSError('OFFLINE cannot classify claimed entry')
            return identity(path)
        with patch.object(pages, 'product_identity', side_effect=fail_claimed_identity):
            with self.assertRaises(OSError):
                pages.discard_owned_product(target, (0, 0, 0))
        self.assertEqual(b'OFFLINE unclassified data', target.read_bytes())


class SyntheticSigningRegressionTest(unittest.TestCase):
    @unittest.skipIf(os.name == 'nt', 'the signing canary uses a local executable shebang')
    def test_synthetic_fixture_never_launches_a_global_signing_program(self):
        with tempfile.TemporaryDirectory(prefix='offline-signing-') as temporary:
            root = Path(temporary)
            marker = root / 'signing-invoked'
            program = root / 'offline-signing-canary'
            program.write_text('#!' + sys.executable + '\nfrom pathlib import Path\nPath('
                               + repr(str(marker)) + ').write_text("invoked")\nraise SystemExit(1)\n')
            program.chmod(0o755)
            config = root / 'gitconfig'
            config.write_text('[commit]\n gpgsign = true\n[gpg]\n program = ' + str(program)
                              + '\n[user]\n signingkey = offline-fixture\n')
            fixture = ReviewedProductionBoundaryTest('test_shared_object_store_roles_are_checked_once')
            with patch.dict(os.environ, {'GIT_CONFIG_GLOBAL': str(config), 'GIT_CONFIG_NOSYSTEM': '1'}):
                try:
                    fixture.setUp()
                finally:
                    fixture.doCleanups()
            self.assertFalse(marker.exists())


class MavenAndFixtureRegressionTest(unittest.TestCase):
    def test_bare_digit_followed_aliases_separators_and_equivalence_match_maven_3_9_16(self):
        # Derived once from cached Maven ComparableVersion 3.9.16, no JVM/network in these tests.
        cases = [('a', '', 1), ('b', '', 1), ('m', '', 1), ('a1', 'alpha1', 0),
                 ('b2', 'beta2', 0), ('m3', 'milestone3', 0), ('a.1', 'alpha1', 1),
                 ('a-1', 'alpha1', 1), ('rc1', 'rc-1', 0), ('rc.1', 'rc-1', 1),
                 ('alpha1', 'alpha.1', -1), ('foo1', 'foo-1', 0), ('foo.1', 'foo1', 1),
                 ('1-1', '1.1', -1), ('a0', 'alpha', 0), ('GA', '', 0), ('0', '', 0)]
        for left, right, expected in cases:
            a = '2.0.0' + ('-' + left if left else '')
            b = '2.0.0' + ('-' + right if right else '')
            with self.subTest(left=a, right=b):
                ka, kb = pages.version_key(a), pages.version_key(b)
                self.assertEqual(expected, int(ka > kb) - int(ka < kb))
        metadata = pages.update_metadata({v: offline_release(v) for v in ('2.0.0-alpha', '2.0.0-a', '2.0.0')})
        index = ET.fromstring(metadata['maven/gg/grounds/dialogue-core/maven-metadata.xml'])
        self.assertEqual('2.0.0-a', index.findtext('./versioning/latest'))

    def test_comparator_equivalent_literal_versions_preserve_distinct_paths_in_both_orders(self):
        for a, b in (('2.0.0', '2.0.0-final'), ('2.0.0-a1', '2.0.0-alpha1'), ('02.0.0', '2.0.0')):
            with self.subTest(a=a, b=b), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                prior = root / 'prior'
                prior.mkdir()
                release_a, release_b = offline_release(a), offline_release(b)
                pages.merge_site(prior, release_a, root / 'first', history_bytes=0)
                before = tree(root / 'first')
                pages.merge_site(root / 'first', release_b, root / 'ab', history_bytes=0)
                for name, payload in before.items():
                    if 'maven-metadata.xml' not in name:
                        self.assertEqual(payload, (root / 'ab' / name).read_bytes())
                for version in (a, b):
                    self.assertTrue((root / f'ab/maven/_releases/{version}/manifest.json').is_file())
                    self.assertTrue((root / f'ab/maven/gg/grounds/dialogue-core/{version}/dialogue-core-{version}.jar').is_file())
                pages.merge_site(prior, release_b, root / 'reverse-first', history_bytes=0)
                pages.merge_site(root / 'reverse-first', release_a, root / 'ba', history_bytes=0)
                self.assertEqual(tree(root / 'ab'), tree(root / 'ba'))
                metadata = ET.fromstring((root / 'ab/maven/gg/grounds/dialogue-core/maven-metadata.xml').read_bytes())
                latest = metadata.findtext('./versioning/latest')
                self.assertEqual(0, int(pages.version_key(latest) > pages.version_key(a))
                                 - int(pages.version_key(latest) < pages.version_key(a)))

    def test_release_schema_retains_existing_numeric_and_qualifier_forms(self):
        for version in ('02.0.0', '2.0.0-alpha-', '2.0.0-.alpha', '2.0.0-foo--1'):
            with self.subTest(version=version):
                pages.validate_identity(version, 'v' + version, 'a' * 40, 1700000000)

    def test_synthetic_zip_bytes_are_independent_of_wallclock_dos_timestamp(self):
        with patch('zipfile.time.localtime', return_value=(2023, 11, 14, 22, 13, 20, 1, 318, 0)):
            a = offline_release()
        with patch('zipfile.time.localtime', return_value=(2023, 11, 14, 22, 13, 22, 1, 318, 0)):
            b = offline_release()
        self.assertEqual(a, b)


if __name__ == '__main__':
    unittest.main()
