#!/usr/bin/env python3
"""Pinned development sibling linkage/behavior matrix, independent of the public JVM gate."""
import argparse
import gzip
import hashlib
import io
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import zipfile

import check_dialogue_major_candidate as major
from verify_public_artifacts import artifact

ROOT = Path(__file__).resolve().parents[1]
MODULES = ('dialogue-core', 'dialogue-presentation', 'dialogue-minestom')
HELPERS = (
    'gg/grounds/dialogue/core/internal/SerialCommandQueue',
    'gg/grounds/dialogue/core/internal/OwnedScope',
    'gg/grounds/dialogue/core/internal/OwnedScope$Companion',
    'gg/grounds/dialogue/core/internal/PendingOperation',
)
MANIFEST = ROOT / 'compatibility/sibling-development/anchor.json'


def canonical_gzip(payload):
    compressed = bytearray(gzip.compress(payload, compresslevel=9, mtime=0))
    # Python changed the platform header byte; the frozen Linux archive used OS=3.
    compressed[9] = 3
    return bytes(compressed)


def missing_queue_linkage(text):
    return re.search(
        r'(?m)^(?:Exception in thread "[^"]+" |Caused by: )?java\.lang\.NoClassDefFoundError: '
        r'gg/grounds/dialogue/core/internal/SerialCommandQueue\s*$', text) is not None


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def jdk(name):
    home = os.environ.get('JAVA_HOME')
    if not home:
        raise ValueError('JDK_REQUIRED: JAVA_HOME must select the pinned JDK')
    return str(Path(home) / 'bin' / (name + ('.exe' if os.name == 'nt' else '')))


def helper_surface(jar, owner):
    with zipfile.ZipFile(jar) as archive:
        name = owner + '.class'
        if name not in archive.namelist():
            raise ValueError('HELPER_MISSING owner=' + owner + ' jar=' + str(jar))
        metadata = major.class_metadata(archive.read(name))
    members = {key: value['flags'] for key, value in major.member_table(metadata).items()
               if value['flags'] & 5}
    result = subprocess.run([jdk('javap'), '-protected', '-s', '-classpath', str(jar),
                             owner.replace('/', '.')], capture_output=True, text=True, check=True)
    signature = '\n'.join(line for line in result.stdout.splitlines()
                          if not line.startswith('Compiled from '))
    return metadata['flags'], members, signature


def compare_helper_class(old, new, owner):
    if helper_surface(old, owner) != helper_surface(new, owner):
        raise ValueError('HELPER_CONTRACT_CHANGED owner=' + owner +
                         ' old=' + str(old) + ' new=' + str(new))


def reject_shadows(jars):
    seen = {}
    for jar in jars:
        if not Path(jar).is_file() or Path(jar).suffix != '.jar':
            raise ValueError('RUNTIME_JAR_REQUIRED path=' + str(jar))
        with zipfile.ZipFile(jar) as archive:
            for name in archive.namelist():
                if name.startswith('META-INF/versions/') and '/gg/grounds/dialogue/' in name and name.endswith('.class'):
                    raise ValueError('UNREVIEWED_MULTIRELEASE_SDK_OWNER jar=' + str(jar) + ' entry=' + name)
                if not name.startswith('gg/grounds/dialogue/') or not name.endswith('.class'):
                    continue
                if name in seen:
                    raise ValueError('DUPLICATE_RUNTIME_SDK_OWNER owner=' + name +
                                     ' first=' + str(seen[name]) + ' second=' + str(jar))
                seen[name] = jar


def run(command, log, cwd=ROOT, timeout=None):
    with log.open('w') as output:
        output.write('COMMAND ' + repr(list(map(str, command))) + '\n')
        output.flush()
        result = subprocess.run(list(map(str, command)), cwd=cwd, stdout=output,
                                stderr=subprocess.STDOUT, timeout=timeout)
    if result.returncode:
        raise ValueError('COMMAND_FAILED exit=' + str(result.returncode) + ' log=' + str(log))


def archive_prefix(manifest):
    prefix = manifest.get('source', {}).get('gitArchivePrefix')
    if prefix != 'library-dialogue/':
        raise ValueError('ARCHIVE_PREFIX_INVALID expected=library-dialogue/ actual=' + str(prefix))
    return prefix


def verify_pins(manifest):
    archive_prefix(manifest)
    if manifest.get('schemaVersion') != 1 or manifest.get('role') != 'development-pre-boundary-siblings-not-accepted-release':
        raise ValueError('SIBLING_ANCHOR_ROLE_INVALID')
    if set(manifest['modules']) != set(MODULES) or manifest.get('targetMajor') != 2:
        raise ValueError('SIBLING_ANCHOR_MODULES_INVALID')
    runtime = subprocess.run([jdk('java'), '-version'], capture_output=True, text=True, check=True)
    active_runtime = runtime.stdout + runtime.stderr
    if not re.search(r'\bversion\s+"25(?:\.\d+)*(?:\+\d+)?"', active_runtime):
        raise ValueError('SIBLING_JDK_VERSION_INVALID expectedMajor=25 actual=' + active_runtime.strip())
    for name, digest in manifest['probeSources'].items():
        if sha(ROOT / name) != digest:
            raise ValueError('PROBE_SOURCE_PROVENANCE_MISMATCH path=' + name)
    return active_runtime.strip()


def select_anchor(repository, manifest):
    selected = {}
    for module, pin in manifest['modules'].items():
        directory = repository / 'gg/grounds' / module / pin['version']
        jar = artifact(directory, module, pin['version'], 'jar')
        pom = artifact(directory, module, pin['version'], 'pom')
        if sha(jar) != pin['sha256'] or sha(pom) != pin['pomSha256']:
            raise ValueError('SIBLING_ANCHOR_DIGEST_MISMATCH module=' + module + ' jar=' + str(jar) +
                             ' expectedJarSha256=' + pin['sha256'] + ' actualJarSha256=' + sha(jar) +
                             ' expectedPomSha256=' + pin['pomSha256'] + ' actualPomSha256=' + sha(pom))
        selected[module] = jar.resolve()
    return selected


def reproduce_anchor(work, manifest, logs, version=None):
    archive_prefix(manifest)
    source = work / 'old-source'
    pin = manifest['source']
    for name, digest in pin.get('canonicalGitBuildInputs', {}).items():
        original = subprocess.check_output(['git', 'show', pin['commit'] + ':' + name], cwd=ROOT)
        if hashlib.sha256(original).hexdigest() != digest:
            raise ValueError('SIBLING_CANONICAL_GIT_INPUT_MISMATCH path=' + name)
    archive = subprocess.check_output(['git', 'archive', '--format=tar',
                                      '--prefix=' + pin['gitArchivePrefix'], pin['commit']], cwd=ROOT)
    if hashlib.sha256(archive).hexdigest() != pin['gitArchiveTarSha256']:
        raise ValueError('SIBLING_SOURCE_ARCHIVE_DIGEST_MISMATCH')
    compressed = canonical_gzip(archive)
    if hashlib.sha256(compressed).hexdigest() != pin['gzipArchiveSha256']:
        raise ValueError('SIBLING_COMPRESSED_SOURCE_ARCHIVE_DIGEST_MISMATCH')
    (work / 'old-source.tar.gz').write_bytes(compressed)
    with tarfile.open(fileobj=io.BytesIO(archive)) as tar:
        tar.extractall(work / 'archive', filter='data')
    shutil.move(str(work / 'archive' / 'library-dialogue' ), source)
    for name, digest in pin['buildInputs'].items():
        if sha(source / name) != digest:
            raise ValueError('SIBLING_SOURCE_BUILD_INPUT_MISMATCH path=' + name)
    command = [source / 'gradlew', '--no-daemon', '--no-parallel', '--max-workers=1']
    command += [':' + module + ':publishAllPublicationsToReviewRepository' for module in MODULES]
    if version is not None: command += ['-PversionOverride=' + version]
    run(command, logs / 'anchor-reproduction.log', cwd=source)
    return select_anchor(source / '.evidence/maven', manifest)


def dependencies(work, logs, project_source=None):
    project = work / 'third-party-project'
    shutil.copytree(project_source or ROOT / 'fixtures/sibling-linkage', project,
                    ignore=shutil.ignore_patterns('build', '.gradle', 'src'))
    output = work / 'third-party-classpath.txt'
    run([ROOT / 'gradlew', '--no-daemon', '--no-parallel', '--max-workers=1', '-p', project,
         'writeProbeDependencies', '-PprobeClasspath=' + str(output)],
        logs / 'third-party-dependencies.log')
    jars = [Path(line).resolve() for line in output.read_text().splitlines() if line]
    reject_shadows(jars)
    return jars


def class_hashes(classes):
    return {file.relative_to(classes).as_posix(): sha(file)
            for file in sorted(classes.rglob('*.class'))}


def verify_probe(jar, manifest):
    with zipfile.ZipFile(jar) as archive:
        classes = {name: hashlib.sha256(archive.read(name)).hexdigest()
                   for name in archive.namelist() if name.endswith('.class')}
    if classes != manifest['probeClasses'] or sha(jar) != manifest['probeJarSha256']:
        raise ValueError('FROZEN_PROBE_CLASS_PROVENANCE_MISMATCH path=' + str(jar))


def compile_probe(work, old, third, manifest, logs, reuse=None, project=None, freeze=False):
    jar = work / 'frozen-probe.jar'
    if reuse is not None:
        verify_probe(reuse, manifest)
        shutil.copyfile(reuse, jar)
        return jar
    classes = work / 'probe-classes'
    classes.mkdir()
    sources = sorted(((project or ROOT / 'fixtures/sibling-linkage') / 'src/main/java').rglob('*.java'))
    run([jdk('javac'), '--release', '25', '-classpath',
         os.pathsep.join(map(str, [old[m] for m in MODULES] + third)),
         '-d', classes, *sources], logs / 'probe-compile-old-only.log')
    actual_classes = class_hashes(classes)
    if freeze: manifest['probeClasses'] = actual_classes
    if actual_classes != manifest['probeClasses']:
        mismatch = {name: {'expected': manifest['probeClasses'].get(name), 'actual': actual_classes.get(name)}
                    for name in sorted(set(manifest['probeClasses']) | set(actual_classes))
                    if manifest['probeClasses'].get(name) != actual_classes.get(name)}
        evidence = work / 'probe-compile-mismatch.json'
        evidence.write_text(json.dumps(mismatch, indent=2) + '\n')
        raise ValueError('FROZEN_PROBE_COMPILE_PROVENANCE_MISMATCH evidence=' + str(evidence))
    with zipfile.ZipFile(jar, 'w', compression=zipfile.ZIP_DEFLATED) as archive:
        archive.writestr(zipfile.ZipInfo('META-INF/MANIFEST.MF'),
                         'Manifest-Version: 1.0\nPremain-Class: example.SiblingLinkageProbe$Agent\n\n')
        for file in sorted(classes.rglob('*.class')):
            archive.writestr(zipfile.ZipInfo(file.relative_to(classes).as_posix()), file.read_bytes())
    if freeze: manifest['probeJarSha256'] = sha(jar)
    verify_probe(jar, manifest)
    return jar


def runtime_command(probe, sdk, third, origins):
    command = [jdk('java'), '-Xmx768m', '-Dminestom.inside-test=true',
               '-Djava.net.preferIPv4Stack=true', '-Ddialogue.sibling.originReport=' + str(origins),
               '-javaagent:' + str(probe), '-classpath',
               os.pathsep.join(map(str, [probe] + [sdk[m] for m in MODULES] + third)),
               'example.SiblingLinkageProbe']
    for module in MODULES:
        command += [str(sdk[module]), sha(sdk[module])]
    return command


def verify(repository, version, work, anchor_repository=None, probe_jar=None, baseline=None):
    from check_dialogue_compatibility import legacy_reference, load_release_reference, protect_outputs
    if not legacy_reference(baseline):
        reference = load_release_reference(baseline)
        protect_outputs([work], reference.protected)
        import tempfile
        with tempfile.TemporaryDirectory(prefix='dialogue-release-siblings-') as temporary:
            private = Path(temporary)
            reference.copy_to(private)
            return _verify(repository, version, work, anchor_repository, probe_jar, reference, private)
    return _verify(repository, version, work, anchor_repository, probe_jar)


def _verify(repository, version, work, anchor_repository=None, probe_jar=None, reference=None, private=None, anchor_storage=None):
    manifest = major.load(private / reference.manifest['siblings']['anchor']) if reference else major.load(MANIFEST)
    archive_prefix(manifest)
    if work.is_symlink() or (work.exists() and not work.is_dir()):
        raise ValueError('WORK_DIR_INVALID path=' + str(work))
    if work.exists() and any(work.iterdir()):
        raise ValueError('WORK_DIR_NOT_EMPTY path=' + str(work))
    work.mkdir(parents=True, exist_ok=True)
    work = work.resolve()
    logs = work / 'logs'
    logs.mkdir()
    if reference:
        runtime = subprocess.run([jdk('java'), '-version'], capture_output=True, text=True, check=True)
        active_runtime = (runtime.stdout + runtime.stderr).strip()
        if not re.search(r'\bversion\s+"25(?:\.\d+)*(?:\+\d+)?"', active_runtime): raise ValueError('SIBLING_JDK_VERSION_INVALID')
    else:
        active_runtime = verify_pins(manifest)
    old = select_anchor(anchor_repository.resolve(), manifest) if anchor_repository else reproduce_anchor(work, manifest, logs, '2.0.0' if reference else None)
    if reference:
        frozen = anchor_storage or private / '.accepted-anchor'; frozen.mkdir()
        pinned = {}
        for module, path in old.items():
            payload = path.read_bytes()
            expected = manifest['modules'][module]['sha256']
            if hashlib.sha256(payload).hexdigest() != expected: raise ValueError('SIBLING_ANCHOR_DIGEST_MISMATCH module=' + module)
            target = frozen / (module + '.jar'); target.write_bytes(payload)
            if sha(target) != expected: raise ValueError('SIBLING_ANCHOR_DIGEST_MISMATCH module=' + module)
            pinned[module] = target
        old = pinned
    new = {module: artifact(repository / 'gg/grounds' / module / version, module, version, 'jar').resolve()
           for module in MODULES}
    for owner in HELPERS:
        compare_helper_class(old['dialogue-core'], new['dialogue-core'], owner)
    (logs / 'helper-contracts.log').write_text('HELPER_CONTRACTS_OK owners=4 exactFlagsDescriptorsGenerics=true\n' +
                                               '\n'.join(HELPERS) + '\n')
    third = dependencies(work, logs, private / reference.manifest['siblings']['project'] if reference else None)
    if reference and probe_jar is None: probe_jar = private / reference.manifest['siblings']['probe']
    probe = compile_probe(work, old, third, manifest, logs, probe_jar)
    receipt = {'role': manifest['role'], 'source': manifest['source'], 'activeJdkRuntime': active_runtime,
               'probeJar': {'path': str(probe), 'sha256': sha(probe)},
               'probeClasses': manifest['probeClasses'],
               'thirdPartyJars': {str(path): sha(path) for path in third}, 'runs': {}}
    combinations = (
        ('old-only', old),
        ('old-presentation-new-core', dict(old, **{'dialogue-core': new['dialogue-core']})),
        ('old-minestom-new-presentation-core', dict(old, **{
            'dialogue-core': new['dialogue-core'], 'dialogue-presentation': new['dialogue-presentation']})),
    )
    required = ('OLD_PRESENTER_QUEUE_ACK_OK', 'OLD_PRESENTER_LATE_ACQUISITION_OK',
                'OLD_PRESENTER_CLEANUP_FENCE_OK uncertain=false',
                'OLD_PRESENTER_CLEANUP_FENCE_OK uncertain=true', 'OLD_NATIVE_PIPELINE_HANDOFF_OK',
                'RUNTIME_SDK_ORIGINS_OK', 'FROZEN_SIBLING_PROBE_OK')
    for name, sdk in combinations:
        verify_probe(probe, manifest)
        reject_shadows([probe] + [sdk[m] for m in MODULES] + third)
        origins = work / (name + '-origins.tsv')
        log = logs / (name + '.log')
        run(runtime_command(probe, sdk, third, origins), log, timeout=120)
        text = log.read_text()
        if not all(marker in text for marker in required) or not origins.is_file():
            raise ValueError('SIBLING_PROBE_RESULT_INCOMPLETE run=' + name)
        verify_probe(probe, manifest)
        receipt['runs'][name] = {'sdk': {module: {'path': str(path), 'sha256': sha(path)}
                                        for module, path in sdk.items()},
                                 'origins': str(origins), 'probeClassesUnchanged': True}
        print('SIBLING_RUN_OK combination=' + name, flush=True)
    # A broken helper that the old Presenter actually uses must fail independently.
    broken = work / 'missing-queue-core.jar'
    with zipfile.ZipFile(new['dialogue-core']) as source, zipfile.ZipFile(broken, 'w') as target:
        for entry in source.infolist():
            if entry.filename != HELPERS[0] + '.class':
                target.writestr(entry, source.read(entry.filename))
    try:
        compare_helper_class(old['dialogue-core'], broken, HELPERS[0])
    except ValueError as error:
        if 'HELPER_MISSING' not in str(error):
            raise
    else:
        raise ValueError('MISSING_HELPER_NEGATIVE_CONTROL_PASSED')
    selected = dict(old, **{'dialogue-core': broken})
    command = runtime_command(probe, selected, third, work / 'negative-origins.tsv')
    with (logs / 'missing-helper-negative.log').open('w') as output:
        output.write('COMMAND ' + repr(command) + '\n')
        output.flush()
        result = subprocess.run(command, stdout=output, stderr=subprocess.STDOUT, timeout=120)
    text = (logs / 'missing-helper-negative.log').read_text()
    if result.returncode == 0 or not missing_queue_linkage(text):
        raise ValueError('MISSING_HELPER_LINKAGE_NEGATIVE_CONTROL_INVALID')
    verify_probe(probe, manifest)
    receipt['negativeControl'] = {'helperComparisonRejected': True, 'runtimeLinkageRejected': True,
                                   'missingOwner': HELPERS[0], 'mutantJarSha256': sha(broken)}
    (work / 'verification.json').write_text(json.dumps(receipt, indent=2, sort_keys=True) + '\n')
    marker = ('REVIEW_SIBLING_MATRIX_OK' if reference.manifest['role'] == 'release-api-reference-review-only' else 'RELEASE_SIBLING_MATRIX_OK') if reference else 'DEVELOPMENT_SIBLING_MATRIX_OK'
    print(marker + ' combinations=3 frozenDriverClasses=' + str(len(manifest['probeClasses'])) +
          ' negativeHelperLinkage=true substitution=explicit-jars-not-resolution-proof')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--repository', type=Path, required=True)
    parser.add_argument('--version', required=True)
    parser.add_argument('--work-dir', type=Path, required=True)
    parser.add_argument('--anchor-repository', type=Path)
    parser.add_argument('--probe-jar', type=Path)
    parser.add_argument('--baseline', type=Path)
    args = parser.parse_args()
    try:
        verify(args.repository.resolve(), args.version, args.work_dir,
               args.anchor_repository, args.probe_jar, args.baseline)
    except (ValueError, OSError, subprocess.SubprocessError, zipfile.BadZipFile) as error:
        print('SIBLING_MATRIX_FAILED: ' + str(error), file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
