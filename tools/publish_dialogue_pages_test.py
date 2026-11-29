"""Offline publisher behavior; no release, tag or Pages activation is performed."""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]


def git(folder, *arguments):
    return subprocess.check_output(['git', '-c', 'commit.gpgsign=false', '-c', 'core.hooksPath=/dev/null', '-C', str(folder), *arguments], text=True).strip()


class ImmutableAssetTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.asset = self.root / 'dialogue-cli-2.0.0.zip'
        self.asset.write_bytes(b'published ZIP bytes')
        self.checksum = self.root / (self.asset.name + '.sha256')
        self.checksum.write_bytes((hashlib.sha256(self.asset.read_bytes()).hexdigest() + '  ' + self.asset.name + '\n').encode())
        self.remote = {}
        self.uploads = []

    def transport(self, command, **kwargs):
        import publish_dialogue_pages as tool
        if command[:3] == ['gh', 'release', 'view']:
            output = json.dumps({'assets': [{'name': name} for name in self.remote]})
        elif command[:3] == ['gh', 'release', 'download']:
            name = command[command.index('--pattern') + 1]
            target = Path(command[command.index('--dir') + 1])
            target.mkdir(parents=True, exist_ok=True)
            (target / name).write_bytes(self.remote[name])
            output = ''
        elif command[:3] == ['gh', 'release', 'upload']:
            self.assertNotIn('--clobber', command)
            self.uploads.append(command)
            for filename in command[4:command.index('--repo')]:
                path = Path(filename)
                self.assertNotIn(path.name, self.remote)
                self.remote[path.name] = path.read_bytes()
            output = ''
        else:
            self.fail(str(command))
        return subprocess.CompletedProcess(command, 0, output, '')

    def publish(self):
        import publish_dialogue_pages as tool
        with patch.object(tool, 'run', side_effect=self.transport):
            return tool.publish_cli_assets('2.0.0', 'v2.0.0', self.asset, self.checksum)

    def test_identical_existing_assets_skip_upload_and_preserve_raw_checksum(self):
        self.remote = {p.name: p.read_bytes() for p in (self.asset, self.checksum)}
        before = dict(self.remote)
        self.publish()
        self.assertEqual([], self.uploads)
        self.assertEqual(before, self.remote)

    def test_different_existing_asset_rejects_before_any_upload(self):
        self.remote = {self.asset.name: b'different immutable bytes'}
        with self.assertRaisesRegex(ValueError, 'CLI_ASSET_IMMUTABLE'):
            self.publish()
        self.assertEqual([], self.uploads)

    def test_partial_upload_adds_only_missing_member_after_existing_validation(self):
        self.remote = {self.asset.name: self.asset.read_bytes()}
        self.publish()
        self.assertEqual(1, len(self.uploads))
        self.assertEqual([str(self.checksum)], self.uploads[0][4:self.uploads[0].index('--repo')])
        self.assertEqual(self.checksum.read_bytes(), self.remote[self.checksum.name])

    def test_different_checksum_rejects_even_when_zip_is_missing(self):
        self.remote = {self.checksum.name: b'different checksum'}
        with self.assertRaisesRegex(ValueError, 'CLI_ASSET_IMMUTABLE'):
            self.publish()
        self.assertEqual([], self.uploads)

    def test_absent_assets_upload_without_replacement(self):
        self.publish()
        self.assertEqual(1, len(self.uploads))
        self.assertEqual({self.asset.name, self.checksum.name}, set(self.remote))


class PersistenceTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.remote = self.root / 'remote.git'
        subprocess.run(['git', 'init', '--bare', str(self.remote)], check=True, capture_output=True)
        self.source = self.root / 'source'
        subprocess.run(['git', 'init', str(self.source)], check=True, capture_output=True)
        git(self.source, 'config', 'user.name', 'Publisher test')
        git(self.source, 'config', 'user.email', 'publisher@example.invalid')
        (self.source / 'source-private.txt').write_text('never publish source checkout')
        git(self.source, 'add', '.')
        git(self.source, 'commit', '-m', 'test: create source fixture')
        self.sha = git(self.source, 'rev-parse', 'HEAD')
        self.work = self.root / 'publisher'
        self.calls = []

    def importer(self, command, **kwargs):
        import publish_dialogue_pages as tool
        self.calls.append(command)
        output = Path(command[command.index('--output') + 1])
        output.mkdir(parents=True)
        previous = command[command.index('--previous-commit') + 1] if '--previous-commit' in command else None
        if previous:
            repository = Path(command[command.index('--previous-site') + 1])
            subprocess.run(['git', '-C', str(repository), 'archive', previous], stdout=subprocess.PIPE, check=True)
            for name in git(repository, 'ls-tree', '-r', '--name-only', previous).splitlines():
                target = output / name
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(subprocess.check_output(['git', '-C', str(repository), 'show', previous + ':' + name]))
        (output / '.nojekyll').write_bytes(b'')
        target = output / 'maven/release.txt'
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(b'exact imported release bytes\n')
        evidence = Path(command[command.index('--evidence') + 1])
        from prepare_dialogue_pages import canonical_json, file_record
        inventory = {p.relative_to(output).as_posix(): file_record(p.read_bytes())
                     for p in output.rglob('*') if p.is_file()}
        evidence.write_text(json.dumps({'treeSha256': hashlib.sha256(canonical_json(inventory)).hexdigest(), 'files': inventory}))
        return subprocess.CompletedProcess(command, 0, '', '')

    def publish(self):
        import publish_dialogue_pages as tool
        real_run = tool.run
        def dispatch(command, **kwargs):
            if len(command) > 1 and command[1].endswith('prepare_dialogue_pages.py'):
                return self.importer(command, **kwargs)
            return real_run(command, **kwargs)
        with patch.object(tool, 'run', side_effect=dispatch), patch.object(tool, 'download_cli_assets'):
            return tool.prepare_pages(self.source, '2.0.0', 'v2.0.0', self.sha,
                                      self.work, 'publisher', '123', '1', remote=str(self.remote))

    def test_initial_snapshot_persists_only_validated_public_tree(self):
        receipt = self.publish()
        names = git(self.remote, 'ls-tree', '-r', '--name-only', 'refs/heads/gh-pages').splitlines()
        self.assertEqual(['.nojekyll', 'maven/release.txt'], names)
        self.assertEqual(self.sha, receipt['sourceCommit'])
        self.assertTrue(Path(receipt['sitePath']).joinpath('.nojekyll').exists())
        self.assertIn('--initial-site', self.calls[0])
        self.assertNotIn('source-private.txt', names)
        self.assertEqual('false', git(self.work / 'persistence.git', 'rev-parse', '--is-shallow-repository'))

    def test_retry_uses_latest_retained_docs_and_skips_identical_commit(self):
        first = self.publish()
        clone = self.root / 'docs'
        subprocess.run(['git', 'clone', '--branch', 'gh-pages', str(self.remote), str(clone)], check=True, capture_output=True)
        git(clone, 'config', 'user.name', 'Publisher test')
        git(clone, 'config', 'user.email', 'publisher@example.invalid')
        (clone / 'CNAME').write_bytes(b'docs.example.invalid\n')
        (clone / 'guide.html').write_bytes(b'prior documentation')
        git(clone, 'add', '.')
        git(clone, 'commit', '-m', 'docs: preserve unrelated documentation')
        git(clone, 'push', 'origin', 'gh-pages')
        latest = git(clone, 'rev-parse', 'HEAD')
        self.work = self.root / 'retry'
        second = self.publish()
        self.assertNotEqual(first['persistenceCommit'], latest)
        self.assertEqual(latest, second['persistenceCommit'])
        self.assertEqual(latest, self.calls[-1][self.calls[-1].index('--previous-commit') + 1])
        self.assertEqual(b'docs.example.invalid\n', Path(second['sitePath']).joinpath('CNAME').read_bytes())
        self.assertEqual('1', git(self.remote, 'rev-list', '--count', latest + '^..refs/heads/gh-pages'))

    def test_remote_race_refetches_and_revalidates_instead_of_force_push(self):
        import publish_dialogue_pages as tool
        original_run = tool.run
        raced = []
        def dispatch(command, **kwargs):
            if len(command) > 1 and command[1].endswith('prepare_dialogue_pages.py'):
                return self.importer(command, **kwargs)
            if 'push' in command and not raced:
                raced.append(True)
                clone = self.root / 'racer'
                subprocess.run(['git', 'clone', str(self.remote), str(clone)], check=True, capture_output=True)
                git(clone, 'config', 'user.name', 'Publisher test')
                git(clone, 'config', 'user.email', 'publisher@example.invalid')
                git(clone, 'checkout', '--orphan', 'gh-pages')
                (clone / 'CNAME').write_bytes(b'racing-docs.example.invalid\n')
                git(clone, 'add', '.')
                git(clone, 'commit', '-m', 'docs: racing public append')
                git(clone, 'push', 'origin', 'gh-pages')
            self.assertNotIn('--force', command)
            self.assertNotIn('--force-with-lease', command)
            return original_run(command, **kwargs)
        with patch.object(tool, 'run', side_effect=dispatch), patch.object(tool, 'download_cli_assets'):
            receipt = tool.prepare_pages(self.source, '2.0.0', 'v2.0.0', self.sha,
                                         self.work, 'publisher', '123', '1', remote=str(self.remote))
        self.assertEqual(2, len(self.calls))
        self.assertIn('--initial-site', self.calls[0])
        self.assertIn('--previous-commit', self.calls[1])
        self.assertEqual(b'racing-docs.example.invalid\n', Path(receipt['sitePath']).joinpath('CNAME').read_bytes())
        self.assertEqual('2', git(self.remote, 'rev-list', '--count', 'refs/heads/gh-pages'))


    def test_retained_git_rules_cannot_drop_or_transform_validated_public_bytes(self):
        import publish_dialogue_pages as tool
        original = self.importer
        def with_git_rules(command, **kwargs):
            result = original(command, **kwargs)
            site = Path(command[command.index('--output') + 1])
            (site / '.gitignore').write_bytes(b'maven/\n')
            (site / '.gitattributes').write_bytes(b'* text eol=crlf\n')
            from prepare_dialogue_pages import canonical_json, file_record
            files = {p.relative_to(site).as_posix(): file_record(p.read_bytes())
                     for p in site.rglob('*') if p.is_file()}
            Path(command[command.index('--evidence') + 1]).write_text(json.dumps(
                {'files': files, 'treeSha256': hashlib.sha256(canonical_json(files)).hexdigest()}))
            return result
        with patch.object(self, 'importer', side_effect=with_git_rules):
            self.publish()
        actual = subprocess.check_output(['git', '-C', str(self.remote), 'show',
                                          'refs/heads/gh-pages:maven/release.txt'])
        self.assertEqual(b'exact imported release bytes\n', actual)

    def test_invalid_import_receipt_cannot_persist_a_snapshot(self):
        original = self.importer
        def corrupt(command, **kwargs):
            result = original(command, **kwargs)
            site = Path(command[command.index('--output') + 1])
            (site / 'maven/release.txt').write_bytes(b'changed after import')
            return result
        with patch.object(self, 'importer', side_effect=corrupt):
            with self.assertRaisesRegex(ValueError, 'PUBLISHER_SITE_IDENTITY'):
                self.publish()
        result = subprocess.run(['git', '-C', str(self.remote), 'show-ref',
                                 '--verify', 'refs/heads/gh-pages'], capture_output=True)
        self.assertNotEqual(0, result.returncode)

    def test_identical_retry_rechecks_remote_head_before_deployment(self):
        import publish_dialogue_pages as tool
        first = self.publish()
        self.work = self.root / 'identical-race'
        original_head = tool.remote_head
        calls = []
        def head(repository):
            actual = original_head(repository)
            calls.append(actual)
            # A concurrent docs append arrives during an otherwise identical
            # deployment-only retry. The returned snapshot must contain it.
            if len(calls) == 2:
                clone = self.root / 'identical-racer'
                subprocess.run(['git', 'clone', '--branch', 'gh-pages', str(self.remote), str(clone)], check=True, capture_output=True)
                git(clone, 'config', 'user.name', 'Publisher test')
                git(clone, 'config', 'user.email', 'publisher@example.invalid')
                (clone / 'guide.html').write_bytes(b'latest concurrent documentation')
                git(clone, 'add', '.')
                git(clone, 'commit', '-m', 'docs: append during deployment retry')
                git(clone, 'push', 'origin', 'gh-pages')
                actual = original_head(repository)
            return actual
        with patch.object(tool, 'remote_head', side_effect=head):
            receipt = self.publish()
        self.assertNotEqual(first['persistenceCommit'], receipt['persistenceCommit'])
        self.assertEqual(b'latest concurrent documentation', Path(receipt['sitePath']).joinpath('guide.html').read_bytes())


class PropagationTests(unittest.TestCase):
    def test_only_propagation_http_codes_retry_with_separate_attempt_paths(self):
        import publish_dialogue_pages as tool
        from urllib.error import HTTPError
        calls = []
        def fetch(version, source, target):
            calls.append(target)
            if len(calls) < 3:
                raise HTTPError(tool.PAGES, 404, 'not propagated', {}, None)
            return 'verified transport'
        with tempfile.TemporaryDirectory() as temporary, \
             patch('dialogue_anonymous.download_release', side_effect=fetch), \
             patch.object(tool.time, 'sleep'):
            work = Path(temporary) / 'propagation'
            self.assertEqual('verified transport', tool.await_pages('2.0.0', 'a' * 40, work))
            self.assertEqual(3, len(set(calls)))
            self.assertEqual([404, 404], [json.loads(p.read_text())['status']
                                         for p in sorted(work.glob('propagation-*.json'))])

    def test_authentication_or_manifest_failure_never_retries(self):
        import publish_dialogue_pages as tool
        from urllib.error import HTTPError
        for error in (HTTPError(tool.PAGES, 401, 'unauthorized', {}, None),
                      ValueError('ANONYMOUS_MANIFEST_IDENTITY')):
            with self.subTest(error=type(error).__name__), tempfile.TemporaryDirectory() as temporary, \
                 patch('dialogue_anonymous.download_release', side_effect=error), \
                 patch.object(tool.time, 'sleep') as delay:
                with self.assertRaises(type(error)):
                    tool.await_pages('2.0.0', 'a' * 40, Path(temporary) / 'propagation')
                delay.assert_not_called()


class WorkflowContractTests(unittest.TestCase):
    def test_release_graph_retains_authenticated_gate_and_adds_pages_chain(self):
        import publish_dialogue_pages as tool
        tool.check_workflow(ROOT / '.github/workflows/publish.yml')

    def test_concurrency_contract_rejects_per_tag_group_or_cancellation(self):
        import publish_dialogue_pages as tool
        text = (ROOT / '.github/workflows/publish.yml').read_text()
        for before, after in [('dialogue-public-release-pipeline', 'dialogue-${{ github.ref }}'),
                              ('queue: max', 'queue: single'),
                              ('cancel-in-progress: false', 'cancel-in-progress: true')]:
            with self.subTest(after=after), tempfile.TemporaryDirectory() as temporary:
                changed = Path(temporary) / 'publish.yml'
                changed.write_text(text.replace(before, after))
                with self.assertRaises(ValueError):
                    tool.check_workflow(changed)


    def test_permission_and_dependency_mutations_fail_contract(self):
        import publish_dialogue_pages as tool
        text = (ROOT / '.github/workflows/publish.yml').read_text()
        mutations = [
            ('  prepare-pages:\n    needs: [publish, cli-assets]',
             '  prepare-pages:\n    needs: cli-assets'),
            ('  prepare-pages:\n', '  prepare-pages:\n    concurrency: partial-lock\n'),
            ('      contents: write\n      packages: read',
             '      contents: write\n      packages: write'),
            ('  deploy-pages:\n    needs: prepare-pages',
             '  deploy-pages:\n    needs: publish'),
            ('      pages: write\n      id-token: write',
             '      pages: write\n      id-token: write\n      packages: read'),
            ('    needs: [prepare-pages, deploy-pages]', '    needs: prepare-pages'),
            ('      contents: read\n    steps:\n      - uses: actions/checkout@v7\n        with:\n          ref:',
             '      contents: read\n      packages: read\n    steps:\n      - uses: actions/checkout@v7\n        with:\n          ref:'),
        ]
        for before, after in mutations:
            with self.subTest(after=after), tempfile.TemporaryDirectory() as temporary:
                self.assertIn(before, text)
                path = Path(temporary) / 'publish.yml'
                path.write_text(text.replace(before, after, 1))
                with self.assertRaises(ValueError):
                    tool.check_workflow(path)

    def test_fork_publication_requires_explicit_repository_guards(self):
        import publish_dialogue_pages as tool
        text = (ROOT / '.github/workflows/publish.yml').read_text()
        guard = "    if: github.repository == 'groundsgg/library-dialogue'\n"
        self.assertEqual(2, text.count(guard))
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / 'publish.yml'
            path.write_text(text.replace(guard, '', 1))
            with self.assertRaises(ValueError):
                tool.check_workflow(path)


if __name__ == '__main__':
    unittest.main()
