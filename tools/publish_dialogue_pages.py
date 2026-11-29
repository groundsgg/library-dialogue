#!/usr/bin/env python3
"""Release orchestration around the accepted importer; never enable Pages settings.

The workflow is the publication authorization boundary. Offline tests use local
Git remotes and fake release transport; they do not qualify public availability.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError

from prepare_dialogue_pages import (canonical_json, file_record, read_tree,
                                    validate_public_paths, validate_cli_checksum,
                                    validate_identity)

ROOT = Path(__file__).resolve().parents[1]
REPOSITORY = 'groundsgg/library-dialogue'
REMOTE = 'https://github.com/' + REPOSITORY + '.git'
PAGES = 'https://groundsgg.github.io/library-dialogue/maven/'


def run(command, *, check=True, **kwargs):
    return subprocess.run(command, capture_output=True, text=True, check=check,
                          timeout=180, **kwargs)


def git(repository, *arguments, check=True, input=None, network=False):
    command = ['git', '-c', 'commit.gpgsign=false', '-c', 'core.hooksPath=/dev/null']
    if network:
        # Normal job token through gh; never persist checkout credentials or put
        # a token in an argument, remote URL, log, public tree or Git config.
        command += ['-c', 'credential.helper=', '-c',
                    'credential.helper=!gh auth git-credential']
    command += ['-C', str(repository), *arguments]
    return run(command, check=check, input=input)


def assets(version, folder):
    folder = Path(folder)
    name = 'dialogue-cli-' + version + '.zip'
    return folder / name, folder / (name + '.sha256')


def download_cli_assets(version, tag, folder):
    folder = Path(folder)
    folder.mkdir(parents=True)
    paths = assets(version, folder)
    for path in paths:
        run(['gh', 'release', 'download', tag, '--repo', REPOSITORY,
             '--pattern', path.name, '--dir', str(folder)])
    validate_cli_checksum(paths[0].read_bytes(), paths[1].read_bytes(), version)
    return paths


def publish_cli_assets(version, tag, cli_zip, checksum):
    validate_identity(version, tag, '0' * 40, 0)
    paths = (Path(cli_zip), Path(checksum))
    if tuple(path.name for path in paths) != tuple(path.name for path in assets(version, '.')):
        raise ValueError('CLI_ASSET_NAME')
    expected = {path.name: path.read_bytes() for path in paths}
    validate_cli_checksum(expected[paths[0].name], expected[paths[1].name], version)
    listing = json.loads(run(['gh', 'release', 'view', tag, '--repo', REPOSITORY,
                              '--json', 'assets']).stdout)
    names = [item['name'] for item in listing['assets']]
    if len(names) != len(set(names)):
        raise ValueError('CLI_ASSET_DUPLICATE')
    missing = []
    with tempfile.TemporaryDirectory(prefix='dialogue-assets-') as temporary:
        for path in paths:
            if path.name not in names:
                missing.append(path)
                continue
            run(['gh', 'release', 'download', tag, '--repo', REPOSITORY,
                 '--pattern', path.name, '--dir', temporary])
            if (Path(temporary) / path.name).read_bytes() != expected[path.name]:
                raise ValueError('CLI_ASSET_IMMUTABLE: ' + path.name)
    # Validate every existing member before adding any missing member. gh upload
    # has no --clobber: a concurrent conflicting upload fails closed.
    if missing:
        run(['gh', 'release', 'upload', tag, *map(str, missing), '--repo', REPOSITORY])
    return {'version': version, 'tag': tag, 'uploaded': [path.name for path in missing],
            'files': {name: hashlib.sha256(payload).hexdigest() for name, payload in expected.items()}}


def remote_head(repository):
    result = git(repository, 'ls-remote', '--exit-code', '--heads', 'origin',
                 'refs/heads/gh-pages', check=False, network=True)
    if result.returncode == 2:
        return None
    if result.returncode:
        raise subprocess.CalledProcessError(result.returncode, result.args,
                                            result.stdout, result.stderr)
    lines = result.stdout.strip().splitlines()
    if len(lines) != 1 or not re.fullmatch('[0-9a-f]{40}\trefs/heads/gh-pages', lines[0]):
        raise ValueError('PERSISTENCE_REMOTE_HEAD')
    return lines[0].split('\t')[0]


def prepare_pages(source, version, tag, source_commit, work, publisher, run_id,
                  run_attempt, *, remote=REMOTE):
    validate_identity(version, tag, source_commit, 0)
    source, work = Path(source).resolve(), Path(work).resolve()
    if work.exists() or work.is_relative_to(source) or source.is_relative_to(work):
        raise ValueError('PUBLISHER_WORK_DIR')
    work.mkdir(parents=True)
    download_cli_assets(version, tag, work / 'release-assets')
    cli_zip, checksum = assets(version, work / 'release-assets')
    persistence = work / 'persistence.git'
    run(['git', 'init', '--bare', str(persistence)])
    git(persistence, 'remote', 'add', 'origin', remote)
    git(persistence, 'config', 'user.name', 'github-actions[bot]')
    git(persistence, 'config', 'user.email', '41898282+github-actions[bot]@users.noreply.github.com')
    for attempt in range(1, 4):
        previous = remote_head(persistence)
        if previous is not None:
            # No depth/filter/alternate. Fetch the full branch history now,
            # inside the workflow-wide critical section, rather than a stale
            # checkout or an artifact from an earlier job/run.
            git(persistence, 'fetch', '--no-tags', 'origin',
                '+refs/heads/gh-pages:refs/heads/gh-pages', network=True)
            previous = git(persistence, 'rev-parse', 'refs/heads/gh-pages').stdout.strip()
        attempt_dir = work / ('attempt-' + str(attempt))
        attempt_dir.mkdir()
        site, evidence = attempt_dir / 'site', attempt_dir / 'full-tree.json'
        command = [sys.executable, str(ROOT / 'tools/prepare_dialogue_pages.py'),
                   '--version', version, '--tag', tag, '--source-commit', source_commit,
                   '--source-repository', str(source), '--cli-zip', str(cli_zip),
                   '--cli-checksum', str(checksum), '--publisher', publisher,
                   '--run-id', run_id, '--run-attempt', run_attempt,
                   '--output', str(site), '--evidence', str(evidence)]
        command += (['--initial-site'] if previous is None else
                    ['--previous-site', str(persistence), '--previous-commit', previous])
        prepared = run(command, check=False)
        (attempt_dir / 'importer.log').write_text(prepared.stdout + prepared.stderr)
        if prepared.returncode:
            raise ValueError('PAGES_IMPORT_FAILED: attempt=' + str(attempt))
        full_tree = json.loads(evidence.read_text())
        # Only the importer-produced directory is staged. The isolated bare
        # store/index is never part of the uploaded public tree.
        files = read_tree(site, exclude=False)
        validate_public_paths(files)
        inventory = {name: file_record(payload) for name, payload in sorted(files.items())}
        if (inventory != full_tree['files'] or hashlib.sha256(canonical_json(inventory)).hexdigest()
                != full_tree['treeSha256']):
            raise ValueError('PUBLISHER_SITE_IDENTITY')
        git(persistence, 'read-tree', '--empty')
        index_entries = []
        for name, payload in sorted(files.items()):
            # hash-object without --path bypasses attributes, filters, line-end
            # conversion and ignore files. The persisted blobs are exact bytes.
            blob = subprocess.check_output(
                ['git', '-C', str(persistence), 'hash-object', '-w', '--stdin'],
                input=payload, timeout=60).decode().strip()
            index_entries.append('100644 ' + blob + '\t' + name + '\0')
        git(persistence, 'update-index', '-z', '--index-info', input=''.join(index_entries))
        tree = git(persistence, 'write-tree').stdout.strip()
        if previous and tree == git(persistence, 'rev-parse', previous + '^{tree}').stdout.strip():
            commit = previous  # Deployment-only retry: identical persisted bytes.
        else:
            arguments = ['commit-tree', tree]
            if previous:
                arguments += ['-p', previous]
            commit = git(persistence, *arguments,
                         input='chore: retain Dialogue ' + version + ' public release\n').stdout.strip()
            pushed = git(persistence, 'push', 'origin', commit + ':refs/heads/gh-pages',
                         check=False, network=True)
            (attempt_dir / 'push.log').write_text(pushed.stdout + pushed.stderr)
            if pushed.returncode:
                # Retry only an observed remote race; auth/network/policy errors
                # are not permission to overwrite a persistence branch.
                if remote_head(persistence) != previous and attempt < 3:
                    continue
                raise ValueError('PERSISTENCE_PUSH_FAILED: attempt=' + str(attempt))
        if remote_head(persistence) != commit:
            if attempt < 3:
                continue
            raise ValueError('PERSISTENCE_RACE_LIMIT')
        receipt = {'version': version, 'tag': tag, 'sourceCommit': source_commit,
                   'persistenceCommit': commit, 'previousCommit': previous,
                   'artifactName': 'dialogue-pages-' + run_id + '-' + run_attempt,
                   'treeSha256': full_tree['treeSha256'], 'gitTree': tree,
                   'sitePath': str(site), 'fullTreeEvidence': str(evidence),
                   'publisher': {'actor': publisher, 'runId': run_id,
                                 'runAttempt': run_attempt, 'job': 'prepare-pages'}}
        (work / 'publisher.json').write_text(json.dumps(receipt, indent=2) + '\n')
        return receipt
    raise ValueError('PERSISTENCE_RACE_LIMIT')


def check_deployment(persistence_commit, artifact_name, artifact_id, run_id,
                     prepared_attempt, *, remote=REMOTE):
    """Refuse cached artifacts whose prepared tree is no longer current.

    Run immediately before deploy-pages under the same workflow lock. A stale
    deploy-only rerun must rerun the successful preparation job and its
    dependent jobs, reusing the existing immutable Maven and CLI publications.
    The prepared artifact name, rather than the deploy rerun's attempt number,
    selects exactly the artifact produced by that successful preparation.
    """
    identifiers = (artifact_id, run_id, prepared_attempt)
    if (not all(isinstance(value, str) and re.fullmatch('[1-9][0-9]*', value)
                for value in identifiers)
            or artifact_name != 'dialogue-pages-' + run_id + '-' + prepared_attempt
            or not isinstance(persistence_commit, str)
            or not re.fullmatch('[0-9a-f]{40}', persistence_commit)):
        raise ValueError('DEPLOYMENT_ARTIFACT_IDENTITY')
    result = run(['git', 'ls-remote', '--exit-code', '--heads', remote,
                  'refs/heads/gh-pages'])
    lines = result.stdout.strip().splitlines()
    if len(lines) != 1 or not re.fullmatch('[0-9a-f]{40}\trefs/heads/gh-pages', lines[0]):
        raise ValueError('DEPLOYMENT_PERSISTENCE_HEAD')
    current = lines[0].split('\t')[0]
    if current != persistence_commit:
        raise ValueError('DEPLOYMENT_STALE_PREPARATION: rerun the successful '
                         'prepare-pages job and its dependent jobs to reprepare '
                         'from existing Maven/CLI inputs; expected=' + persistence_commit
                         + ', current=' + current)
    return {'persistenceCommit': current, 'artifactName': artifact_name,
            'artifactId': artifact_id, 'runId': run_id,
            'preparedAttempt': prepared_attempt}


def await_pages(version, source_commit, work):
    """Bounded propagation retries precede the exact accepted verifier CLI."""
    from dialogue_anonymous import download_release
    work = Path(work)
    if work.exists():
        raise ValueError('ANONYMOUS_WORK_DIR_EXISTS')
    work.mkdir(parents=True)
    for attempt in range(1, 4):
        try:
            return download_release(version, source_commit,
                                    work / ('attempt-' + str(attempt)) / 'maven')
        except HTTPError as error:
            if error.code not in (404, 502, 503, 504) or attempt == 3:
                raise
            (work / ('propagation-' + str(attempt) + '.json')).write_text(
                json.dumps({'attempt': attempt, 'status': error.code,
                            'reason': 'Pages propagation pending'}) + '\n')
            time.sleep(20)


def check_workflow(path):
    """Narrow queue compatibility gate, plus publisher-specific wiring checks.

    yamllint validates the original YAML. Actionlint checks all remaining
    semantics after removing only the separately checked queue=max key.
    """
    text = Path(path).read_text()
    block = ('concurrency:\n  group: dialogue-public-release-pipeline\n'
             '  cancel-in-progress: false\n  queue: max\n')
    if text.count(block) != 1 or len(re.findall(r'^concurrency:', text, re.M)) != 1:
        raise ValueError('WORKFLOW_GLOBAL_QUEUE')
    if len(re.findall(r'^ +concurrency:', text, re.M)):
        raise ValueError('WORKFLOW_PARTIAL_LOCK')
    if not re.search(r'^on:\n  push:\n    tags: \[[\'\"]v\*[\'\"]\]\n', text, re.M):
        raise ValueError('WORKFLOW_TAGS_ONLY')
    parts = re.split(r'^  ([a-z][a-z-]+):\n', text.split('jobs:\n', 1)[1], flags=re.M)
    jobs = dict(zip(parts[1::2], parts[2::2]))
    if set(jobs) != {'publish', 'cli-assets', 'verify-published-consumers',
                     'prepare-pages', 'deploy-pages', 'verify-anonymous-consumers'}:
        raise ValueError('WORKFLOW_JOBS')
    for name in ('publish', 'cli-assets'):
        if re.findall(r'^    if: (.+)$', jobs[name], re.M) != [
                "github.repository == 'groundsgg/library-dialogue'"]:
            raise ValueError('WORKFLOW_FORK_PUBLICATION')
    # Specific to this workflow, not a replacement YAML parser. Strict yamllint
    # and Actionlint validate syntax and expression contexts independently.
    for name, needs, permissions in (
        ('prepare-pages', '[publish, cli-assets]', {'contents': 'write', 'packages': 'read'}),
        ('deploy-pages', 'prepare-pages', {'contents': 'read', 'pages': 'write', 'id-token': 'write'}),
        ('verify-anonymous-consumers', '[prepare-pages, deploy-pages]', {'contents': 'read'}),
    ):
        job = jobs[name]
        dependency = re.findall(r'^    needs: (.+)$', job, re.M)
        permission_block = re.findall(r'^    permissions:\n((?:      [a-z-]+: [a-z]+\n)+)', job, re.M)
        entries = re.findall(r'^      ([a-z-]+): ([a-z]+)$', permission_block[0], re.M) if len(permission_block) == 1 else []
        if dependency != [needs] or dict(entries) != permissions or len(entries) != len(permissions):
            raise ValueError('WORKFLOW_JOB_BOUNDARY: ' + name)
    for expected in (
        'https://maven.pkg.github.com/groundsgg/library-dialogue',
        'GITHUB_TOKEN: ${{ github.token }}', '--cli-zip',
    ):
        if expected not in jobs['verify-published-consumers']:
            raise ValueError('WORKFLOW_AUTHENTICATED_GATE')
    prepare, deploy, anonymous = (jobs[name] for name in
                                 ('prepare-pages', 'deploy-pages', 'verify-anonymous-consumers'))
    for expected in ('fetch-depth: 0', 'persist-credentials: false',
                     'include-hidden-files: true',
                     'name: ${{ steps.persistence.outputs.artifact-name }}',
                     'actions/upload-pages-artifact@fc324d3547104276b827a68afc52ff2a11cc49c9'):
        if expected not in prepare:
            raise ValueError('WORKFLOW_PREPARATION')
    for expected in ('name: github-pages', 'enablement: false',
                     'actions/configure-pages@45bfe0192ca1faeb007ade9deae92b16b8254a0d',
                     'actions/deploy-pages@368f82528645a54fb793d4d04e342629a3f51346'):
        if expected not in deploy:
            raise ValueError('WORKFLOW_DEPLOYMENT')
    deploy_steps = re.split(r'^      - ', deploy, flags=re.M)[1:]
    deployment = next((index for index, step in enumerate(deploy_steps)
                       if 'actions/deploy-pages@' in step), 0)
    if (not deployment or 'tools/publish_dialogue_pages.py check-deployment'
            not in deploy_steps[deployment - 1]
            or 'artifact_name: ${{ needs.prepare-pages.outputs.artifact-name }}'
            not in deploy_steps[deployment]):
        raise ValueError('WORKFLOW_DEPLOYMENT_FRESHNESS')
    if '--clobber' in text:
        raise ValueError('WORKFLOW_ASSET_REPLACEMENT')
    if (any(word in anonymous for word in ('packages:', 'GITHUB_TOKEN:', 'GH_TOKEN:',
                                          'GITHUB_ACTOR:', 'setup-gradle', 'cache:'))
            or 'persist-credentials: false' not in anonymous):
        raise ValueError('WORKFLOW_ANONYMOUS_CREDENTIALS')
    for expected in ('unset GITHUB_ACTOR GITHUB_TOKEN GH_TOKEN',
                     'tools/verify_dialogue_release.py', '--fetch-cli',
                     '--source-commit "$SOURCE_COMMIT"', '--version "${GITHUB_REF_NAME#v}"',
                     '--repository https://groundsgg.github.io/library-dialogue/maven/',
                     'ref: ${{ needs.prepare-pages.outputs.source-commit }}',
                     ):
        if expected not in anonymous:
            raise ValueError('WORKFLOW_ANONYMOUS_IDENTITY')
    if not re.search(r'java-version: [\'\"]25[\'\"]', anonymous):
        raise ValueError('WORKFLOW_ANONYMOUS_JDK')
    return text.replace('  queue: max\n', '', 1)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=('cli-assets', 'prepare', 'check-deployment', 'await-pages', 'check-workflow'))
    parser.add_argument('--version')
    parser.add_argument('--tag')
    parser.add_argument('--source-commit')
    parser.add_argument('--source-repository', type=Path, default=ROOT)
    parser.add_argument('--cli-zip', type=Path)
    parser.add_argument('--cli-checksum', type=Path)
    parser.add_argument('--work-dir', type=Path)
    parser.add_argument('--persistence-commit')
    parser.add_argument('--artifact-name')
    parser.add_argument('--artifact-id')
    parser.add_argument('--publisher')
    parser.add_argument('--run-id')
    parser.add_argument('--run-attempt')
    parser.add_argument('--workflow', type=Path)
    parser.add_argument('--actionlint-copy', type=Path)
    args = parser.parse_args()
    try:
        if args.operation == 'cli-assets':
            publish_cli_assets(args.version, args.tag, args.cli_zip, args.cli_checksum)
        elif args.operation == 'prepare':
            receipt = prepare_pages(args.source_repository, args.version, args.tag,
                                    args.source_commit, args.work_dir, args.publisher,
                                    args.run_id, args.run_attempt)
            if os.environ.get('GITHUB_OUTPUT'):
                with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
                    for name, key in [('site-path', 'sitePath'), ('persistence-commit', 'persistenceCommit'),
                                      ('tree-sha256', 'treeSha256'), ('source-commit', 'sourceCommit'),
                                      ('artifact-name', 'artifactName')]:
                        output.write(name + '=' + receipt[key] + '\n')
                    output.write('prepared-attempt=' + receipt['publisher']['runAttempt'] + '\n')
        elif args.operation == 'check-deployment':
            check_deployment(args.persistence_commit, args.artifact_name, args.artifact_id,
                             args.run_id, args.run_attempt)
        elif args.operation == 'await-pages':
            await_pages(args.version, args.source_commit, args.work_dir)
        else:
            compatible = check_workflow(args.workflow)
            if args.actionlint_copy:
                args.actionlint_copy.write_text(compatible)
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        print('Publisher operation failed (operation=' + args.operation + ', reason='
              + (str(error) if isinstance(error, ValueError) else type(error).__name__) + ')', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
