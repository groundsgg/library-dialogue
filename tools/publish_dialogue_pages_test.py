"""Offline publisher behavior; no release, tag or Pages activation is performed."""
import glob
import hashlib
import os
import re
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

    def test_quoted_public_filenames_match_persisted_git_inventory_byte_for_byte(self):
        from prepare_dialogue_pages import canonical_json, file_record
        original = self.importer
        def quoted(command, **kwargs):
            result = original(command, **kwargs)
            site = Path(command[command.index('--output') + 1])
            (site / '"guide.html"').write_bytes(b'quoted public filename\n')
            files = {p.relative_to(site).as_posix(): file_record(p.read_bytes())
                     for p in site.rglob('*') if p.is_file()}
            Path(command[command.index('--evidence') + 1]).write_text(json.dumps(
                {'files': files, 'treeSha256': hashlib.sha256(canonical_json(files)).hexdigest()}))
            return result
        with patch.object(self, 'importer', side_effect=quoted):
            receipt = self.publish()
        site = Path(receipt['sitePath'])
        expected = {p.relative_to(site).as_posix(): p.read_bytes()
                    for p in site.rglob('*') if p.is_file()}
        names = subprocess.check_output(['git', '-C', str(self.remote), 'ls-tree',
                                         '-r', '-z', '--name-only', receipt['persistenceCommit']])
        persisted = {name.decode(): subprocess.check_output(
                     ['git', '-C', str(self.remote), 'show', receipt['persistenceCommit'] + ':' + name.decode()])
                     for name in names.split(b'\0') if name}
        self.assertEqual(expected, persisted)
        self.assertIn('"guide.html"', persisted)

    def test_failed_A_then_deployed_B_recovers_only_preparation_and_its_dependents(self):
        import publish_dialogue_pages as tool
        prepared_a = self.publish()
        # A's deployment failed. B appends and is successfully selected for deploy.
        clone = self.root / 'release-B'
        subprocess.run(['git', 'clone', '--branch', 'gh-pages', str(self.remote), str(clone)], check=True, capture_output=True)
        git(clone, 'config', 'user.name', 'Publisher test')
        git(clone, 'config', 'user.email', 'publisher@example.invalid')
        (clone / 'release-B.html').write_bytes(b'B is already live')
        git(clone, 'add', '.')
        git(clone, 'commit', '-m', 'test: append release B before retry A')
        git(clone, 'push', 'origin', 'gh-pages')
        commit_b = git(clone, 'rev-parse', 'HEAD')
        tool.check_deployment(commit_b, 'dialogue-pages-124-1', '501', '124', '1', remote=str(self.remote))
        # Rerunning only A's deploy must reject its cached artifact explicitly.
        with self.assertRaisesRegex(ValueError, 'rerun the successful prepare-pages job and its dependent jobs') as stale:
            tool.check_deployment(prepared_a['persistenceCommit'],
                                  prepared_a['artifactName'], '500', '123', '1', remote=str(self.remote))
        self.assertEqual(commit_b, git(self.remote, 'rev-parse', 'refs/heads/gh-pages'))
        # The error selects a job, and GitHub's job-rerun endpoint reruns only
        # that job and descendants. Evaluate that selection against this graph:
        # successful upstream immutable Maven/CLI publication must be reused.
        recovery = re.search(r'rerun the successful ([a-z-]+) job and its dependent jobs', str(stale.exception))
        self.assertIsNotNone(recovery)
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        parts = re.split(r'^  ([a-z][a-z-]+):\n', workflow.split('jobs:\n', 1)[1], flags=re.M)
        jobs = dict(zip(parts[1::2], parts[2::2]))
        dependencies = {}
        for name, block in jobs.items():
            match = re.search(r'^    needs: (.+)$', block, re.M)
            dependencies[name] = set(match[1].strip('[]').replace(',', ' ').split()) if match else set()
        selected = {recovery[1]}
        while True:
            expanded = selected | {name for name, needs in dependencies.items() if needs & selected}
            if expanded == selected:
                break
            selected = expanded
        self.assertEqual({'prepare-pages', 'deploy-pages', 'verify-anonymous-consumers'}, selected)
        self.assertTrue({'publish', 'cli-assets', 'verify-published-consumers'}.isdisjoint(selected))
        self.assertNotIn('rerun all jobs', str(stale.exception))
        # Rerun A's successful preparation and dependent jobs: current
        # persistence plus B is prepared under a new
        # attempt artifact name, without rolling the public tree back.
        self.work = self.root / 'prepare-and-dependents-retry-A'
        original_run = tool.run
        def dispatch(command, **kwargs):
            if len(command) > 1 and command[1].endswith('prepare_dialogue_pages.py'):
                return self.importer(command, **kwargs)
            return original_run(command, **kwargs)
        with patch.object(tool, 'run', side_effect=dispatch), patch.object(tool, 'download_cli_assets'):
            retried_a = tool.prepare_pages(self.source, '2.0.0', 'v2.0.0', self.sha,
                                           self.work, 'publisher', '123', '2', remote=str(self.remote))
        self.assertEqual(commit_b, retried_a['persistenceCommit'])
        self.assertEqual(b'B is already live', Path(retried_a['sitePath']).joinpath('release-B.html').read_bytes())
        self.assertEqual('dialogue-pages-123-2', retried_a['artifactName'])
        self.assertNotEqual(prepared_a['artifactName'], retried_a['artifactName'])
        tool.check_deployment(retried_a['persistenceCommit'], retried_a['artifactName'],
                              '502', '123', '2', remote=str(self.remote))
        with self.assertRaisesRegex(ValueError, 'DEPLOYMENT_ARTIFACT_IDENTITY'):
            tool.check_deployment(retried_a['persistenceCommit'], prepared_a['artifactName'],
                                  '502', '123', '2', remote=str(self.remote))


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


class WorkflowBoundaryFixTests(unittest.TestCase):
    def artifact_paths(self, name, temporary):
        text = (ROOT / '.github/workflows/publish.yml').read_text()
        section = text.split('name: ' + name + '\n', 1)[1]
        block = section.split('          path: |\n', 1)[1]
        lines = []
        for line in block.splitlines():
            if not line.startswith('            '):
                break
            lines.append(line.strip().replace('${{ runner.temp }}', str(temporary)).replace('${{runner.temp}}', str(temporary)))
        return {str(Path(path).relative_to(temporary))
                for pattern in lines for path in glob.glob(pattern, recursive=True)
                if Path(path).is_file()}

    def test_evidence_paths_include_owned_receipts_but_exclude_caches_and_retained_docs(self):
        included = [
            'dialogue-publisher/publisher.json',
            'dialogue-publisher/attempt-1/full-tree.json',
            'dialogue-publisher/attempt-1/importer.log',
            'dialogue-publisher/attempt-1/push.log',
            'dialogue-anonymous/verification.json',
            'dialogue-anonymous/java-resolver.log',
            'dialogue-anonymous/artifacts/http-receipts.json',
            'dialogue-anonymous/protocol/smoke-public-26.2.json',
            'dialogue-anonymous/protocol/smoke-public-26.2.log',
            'dialogue-anonymous/consumers/java/build/test-origins/java.log',
            'dialogue-anonymous/consumers/kotlin/build/test-origins/kotlin.log',
            'dialogue-propagation/propagation-1.json',
            'dialogue-propagation/attempt-2/http-receipts.json',
            'anonymous-deployment-inputs.json',
        ]
        excluded = [
            'dialogue-publisher/attempt-1/site/guide.json',
            'dialogue-publisher/attempt-1/site/guide.log',
            'dialogue-anonymous/homes/java/gradle/daemon/daemon-123.out.log',
            'dialogue-anonymous/homes/kotlin/gradle/caches/sentinel.json',
            'dialogue-anonymous/consumers/java/build/other/sentinel.json',
            'dialogue-propagation/attempt-2/maven/_releases/2.0.0/manifest.json',
        ]
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for name in included + excluded:
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b'offline sentinel')
            selected = self.artifact_paths('dialogue-publisher-evidence', root)
            selected |= self.artifact_paths('dialogue-anonymous-consumer-evidence', root)
            self.assertEqual(set(included), selected)
            self.assertTrue(set(excluded).isdisjoint(selected))

    def test_actual_anonymous_shell_strips_default_runner_actor_and_token_environment(self):
        text = (ROOT / '.github/workflows/publish.yml').read_text()
        step = text.split('      - name: Verify the deployment through credential-absent cold consumers\n', 1)[1]
        block = step.split('        run: |\n', 1)[1]
        lines = []
        for line in block.splitlines():
            if line and not line.startswith('          '):
                break
            lines.append(line[10:] if line else '')
        script = '\n'.join(lines) + '\n'
        with tempfile.TemporaryDirectory() as temporary:
            work = Path(temporary)
            recorder = work / 'record.py'
            recorder.write_text("import json,os,sys\nfrom pathlib import Path\n"
                                "with Path(os.environ['BOUNDARY_LOG']).open('a') as out:\n"
                                " out.write(json.dumps({'args':sys.argv[1:],'present':"
                                "[n for n in ('GITHUB_ACTOR','GITHUB_TOKEN','GH_TOKEN') if n in os.environ]})+'\\n')\n")
            fake = work / 'bin/python3'
            fake.parent.mkdir()
            fake.write_text('#!/bin/sh\nexec /usr/bin/python3 "' + str(recorder) + '" "$@"\n')
            fake.chmod(0o755)
            environment = os.environ.copy()
            environment.update(PATH=str(fake.parent) + os.pathsep + environment['PATH'],
                               BOUNDARY_LOG=str(work / 'boundary.jsonl'),
                               RUNNER_TEMP=str(work), GITHUB_REF_NAME='v2.0.0',
                               SOURCE_COMMIT='a' * 40, GITHUB_ACTOR='synthetic-runner',
                               GITHUB_TOKEN='DUMMY-test-token', GH_TOKEN='DUMMY-test-token')
            subprocess.run(['bash', '-e', '-c', script], cwd=ROOT, env=environment, check=True)
            records = [json.loads(line) for line in (work / 'boundary.jsonl').read_text().splitlines()]
            entries = [entry for entry in records if entry['args'] and entry['args'][0] in
                       ('tools/publish_dialogue_pages.py', 'tools/verify_dialogue_release.py')]
            self.assertEqual(2, len(entries))
            for entry in entries:
                self.assertEqual([], entry['present'], entry['args'])

    def test_deployment_step_checks_freshness_immediately_before_bound_artifact(self):
        text = (ROOT / '.github/workflows/publish.yml').read_text()
        deploy = text.split('  deploy-pages:\n', 1)[1].split('  verify-anonymous-consumers:\n', 1)[0]
        steps = re.split(r'^      - ', deploy, flags=re.M)[1:]
        action = next(index for index, step in enumerate(steps)
                      if 'actions/deploy-pages@' in step)
        self.assertIn('tools/publish_dialogue_pages.py check-deployment', steps[action - 1])
        self.assertIn('--artifact-name "$PAGES_ARTIFACT_NAME"', steps[action - 1])
        self.assertIn('artifact_name: ${{ needs.prepare-pages.outputs.artifact-name }}', steps[action])


if __name__ == '__main__':
    unittest.main()
