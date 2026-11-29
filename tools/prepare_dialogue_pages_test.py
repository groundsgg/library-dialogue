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
            archive.writestr(base + '/' + name, 'OFFLINE SYNTHETIC')
        for module in ('dialogue-core', 'dialogue-json', 'dialogue-cli'):
            archive.writestr(f'{base}/lib/{module}-{version}.jar',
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
                    '--previous-site', str(root / 'prior'), '--output', str(root / 'output'),
                    '--evidence', str(root / 'evidence.json')]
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
            with self.subTest(alias=alias), self.assertRaisesRegex(ValueError, 'RELEASE_ORDER'):
                pages.update_metadata({'2.0.0': offline_release(), alias: offline_release(alias)})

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


if __name__ == '__main__':
    unittest.main()
