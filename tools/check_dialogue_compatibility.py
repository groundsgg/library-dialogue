#!/usr/bin/env python3
"""Check published JVM API and schemas against immutable archived sources."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile
from verify_public_artifacts import artifact

ROOT = Path(__file__).resolve().parents[1]
COMMIT = 'e299b88d56df3e745ac45b319bdc88199d1ddaee'
BASE_VERSION = '0.0.0-compat-e299b88-SNAPSHOT'
FROZEN_CONSUMERS = Path('compatibility/consumers/e299b88-v1')
FROZEN_SOURCE_COMMIT = 'f6772e81efd070cf8ca52a770061da5a90b67bf5'
FROZEN_MANIFEST_SHA256 = '8fe1774803de03d9710dc8f6377eb4f932c759d2841d2860b8cb6f2028e5252a'
GRADLE_FLAGS = ('--no-daemon', '--no-parallel', '--max-workers=1', '--refresh-dependencies')
MODULES = ('dialogue-core', 'dialogue-json', 'dialogue-presentation', 'dialogue-minestom')

def jdk(name):
    return str(Path(os.environ['JAVA_HOME']) / 'bin' / name) if os.environ.get('JAVA_HOME') else shutil.which(name)

def api_signature(jar):
    with zipfile.ZipFile(jar) as archive:
        classes = sorted(n[:-6].replace('/', '.') for n in archive.namelist()
                         if n.endswith('.class') and '/internal/' not in n and n != 'module-info.class')
    result = {}
    # javap's class header establishes visibility (including nested types).
    for cls in classes:
        out = subprocess.run([jdk('javap'), '-protected', '-s', '-classpath', str(jar), cls], capture_output=True, text=True, check=True).stdout
        lines = [s for s in out.splitlines() if not s.startswith('Compiled from')]
        if lines and re.match(r'^(public|protected) ', lines[0]):
            result[cls] = '\n'.join(lines) + '\n'
    if classes:
        details=subprocess.run([jdk('javap'),'-v','-classpath',str(jar),*classes],capture_output=True,text=True,check=True).stdout
        for block in details.split('Classfile '):
            owner=re.search(r'^\s*this_class:\s*#\d+\s*//\s*(\S+)',block,re.M)
            permitted=re.search(r'^PermittedSubclasses:\r?\n((?:  \S+\r?\n)+)',block,re.M)
            if owner and permitted:
                name=owner.group(1).replace('/','.')
                if name in result:
                    children=sorted(line.strip().replace('/','.') for line in permitted.group(1).splitlines())
                    result[name]+='PermittedSubclasses:\n'+''.join('  '+child+'\n' for child in children)
    return result

def schemas(jar):
    with zipfile.ZipFile(jar) as archive:
        return {n: hashlib.sha256(archive.read(n)).hexdigest() for n in sorted(archive.namelist()) if n.startswith('schemas/') and n.endswith('.json')}

# These types copy collections or normalize values before exposing them. Kotlin JVM
# records cannot replace primary constructor properties in an init block.
KOTLIN_VALUE_CLASSES = {
    'gg.grounds.dialogue.core.definition.ArgumentValue$Number',
    'gg.grounds.dialogue.core.definition.DialogueDefinition',
    'gg.grounds.dialogue.core.definition.DialogueDefinition$Action',
    'gg.grounds.dialogue.core.definition.DialogueDefinition$Branch',
    'gg.grounds.dialogue.core.definition.DialogueDefinition$Capabilities',
    'gg.grounds.dialogue.core.definition.DialogueDefinition$Condition',
    'gg.grounds.dialogue.core.definition.DialogueDefinition$LocaleSpec',
    'gg.grounds.dialogue.core.definition.DialogueDefinition$Message',
    'gg.grounds.dialogue.core.definition.DialogueDefinition$Presentation',
    'gg.grounds.dialogue.core.port.ActionHandler$ActionRequest',
    'gg.grounds.dialogue.core.port.ActorPort$ActorRequest',
    'gg.grounds.dialogue.core.port.ConditionProvider$ConditionRequest',
    'gg.grounds.dialogue.core.port.HostBindings',
    'gg.grounds.dialogue.core.runtime.DialogueEnd',
    'gg.grounds.dialogue.core.runtime.DialogueStart',
    'gg.grounds.dialogue.core.runtime.DialogueStartResult$Rejected',
    'gg.grounds.dialogue.core.runtime.DialogueView',
    'gg.grounds.dialogue.core.runtime.PresentationPreferences',
    'gg.grounds.dialogue.core.text.LocaleContext',
    'gg.grounds.dialogue.core.text.TextResolver$TextRequest',
    'gg.grounds.dialogue.core.validation.HostCatalog',
    'gg.grounds.dialogue.core.validation.HostCatalog$ProviderSpec',
    'gg.grounds.dialogue.core.validation.ValidationReport',
    'gg.grounds.dialogue.json.DialogueCatalogLoader$ContentSources',
    'gg.grounds.dialogue.json.DialogueCatalogLoader$ValidatedCatalogue',
    'gg.grounds.dialogue.json.DialogueCatalogLoader$ReloadResult',
    'gg.grounds.dialogue.json.DialogueJsonCodec$DecodeResult',
    'gg.grounds.dialogue.json.DialogueJsonCodec$ContextResult',
    'gg.grounds.dialogue.presentation.ChoiceViewport$ChoiceWindow',
    'gg.grounds.dialogue.presentation.DialogueTheme',
    'gg.grounds.dialogue.presentation.TextLayout$Line',
    'gg.grounds.dialogue.presentation.TextLayout$TextLayoutResult',
    'gg.grounds.dialogue.presentation.UiLabelSource$LabelRequest',
    'gg.grounds.dialogue.presentation.UiLabelSource$UiLabels',
    'gg.grounds.dialogue.presentation.WidgetFrame',
    'gg.grounds.dialogue.presentation.WidgetFrame$Scrollbar',
    'gg.grounds.dialogue.minestom.DialogueServices',
    'gg.grounds.dialogue.minestom.MinestomDialogueRequest',
    'gg.grounds.dialogue.minestom.input.InputProfile',
    'gg.grounds.dialogue.minestom.input.TargetSnapshot',
    'gg.grounds.dialogue.minestom.render.EncodedFrame',
    'gg.grounds.dialogue.minestom.render.NpcDialogueSurface$Geometry',
    'gg.grounds.dialogue.testkit.RecordingDialogueRenderer$PresentationSnapshot',
    'gg.grounds.dialogue.testkit.RecordingDialogueSurface$SurfaceSnapshot',
}

def member_signatures(text, owner_is_final):
    lines = text.splitlines()
    signatures = set()
    for index, line in enumerate(lines[:-1]):
        if not lines[index + 1].startswith('    descriptor: '):
            continue
        declaration = line.strip()
        # A method on a final class cannot be overridden regardless of its own final flag.
        if owner_is_final and '(' in declaration:
            declaration = re.sub(r'^((?:public|protected)(?: static)?) final ', r'\1 ', declaration)
        signatures.add((declaration, lines[index + 1].strip()))
    return signatures

def compare_api(before, after):
    for name, original in before.items():
        candidate = after.get(name)
        if candidate is None:
            raise ValueError(f'API_COMPATIBILITY_FAILED: missing type {name}')
        old_header, *_ = original.splitlines()
        new_header, *_ = candidate.splitlines()
        expected_header = old_header
        if name in KOTLIN_VALUE_CLASSES:
            expected_header = old_header.replace(' extends java.lang.Record', '', 1)
        if new_header not in (old_header, expected_header):
            raise ValueError(f'API_COMPATIBILITY_FAILED: declaration changed for {name}')
        old_permitted = original.partition('PermittedSubclasses:\n')[2]
        new_permitted = candidate.partition('PermittedSubclasses:\n')[2]
        if old_permitted != new_permitted:
            raise ValueError(f'API_COMPATIBILITY_FAILED: permitted subclasses changed for {name}')
        owner_is_final = bool(re.match(r'^(public|protected) final class ', old_header))
        missing = member_signatures(original, owner_is_final) - member_signatures(candidate, owner_is_final)
        if missing:
            raise ValueError(f'API_COMPATIBILITY_FAILED: {name}: {sorted(missing)}')

def compare_schemas(before, after):
    if before != after: raise ValueError('SCHEMA_COMPATIBILITY_FAILED')

def validate_baseline(value):
    if value.get('commit') != COMMIT or value.get('java') != 25 or value.get('version') != BASE_VERSION:
        raise ValueError('BASELINE_PROVENANCE_FAILED')

def capture(commit, output):
    actual = subprocess.check_output(['git', 'rev-parse', commit], cwd=ROOT, text=True).strip()
    if actual != COMMIT: raise ValueError('BASELINE_PROVENANCE_FAILED')
    output.mkdir(parents=True, exist_ok=True)
    scratch = ROOT / '.evidence/compatibility-capture'
    scratch.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=scratch) as temp:
        source = Path(temp)
        tar = source / 'source.tar'
        with tar.open('wb') as handle: subprocess.run(['git', 'archive', COMMIT], cwd=ROOT, stdout=handle, check=True)
        subprocess.run(['tar', '-xf', str(tar), '-C', str(source)], check=True)
        tasks = [f':{m}:publishAllPublicationsToReviewRepository' for m in MODULES]
        subprocess.run([str(source/'gradlew'), *GRADLE_FLAGS, *tasks, '-PversionOverride='+BASE_VERSION], cwd=source, check=True)
        repository = source / '.evidence/maven'
        api = {}
        for module in MODULES:
            jar = artifact(repository/'gg/grounds'/module/BASE_VERSION, module, BASE_VERSION, 'jar')
            sig = api_signature(jar)
            (output/'api').mkdir(exist_ok=True)
            target = output/'api'/f'{module}.txt'
            target.write_text(json.dumps(sig, indent=2, sort_keys=True)+'\n')
            api[module] = hashlib.sha256(target.read_bytes()).hexdigest()
        sj = artifact(repository/'gg/grounds/dialogue-json'/BASE_VERSION, 'dialogue-json', BASE_VERSION, 'jar')
        value = {'commit':COMMIT, 'java':25, 'version':BASE_VERSION, 'source':'git archive; isolated Gradle publication', 'api':api, 'schemas':schemas(sj)}
        (output/'baseline.json').write_text(json.dumps(value, indent=2, sort_keys=True)+'\n')
        # Kept only as ignored binary-consumer input, never part of the committed baseline.
        shutil.copytree(repository, ROOT/'.evidence/compatibility-baseline-maven', dirs_exist_ok=True)

def check(repository, version, baseline):
    value = json.loads((baseline/'baseline.json').read_text()); validate_baseline(value)
    if not (baseline/'tooling-baseline.json').is_file():raise ValueError('TOOLING_BASELINE_MISSING')
    for module in MODULES:
        sig_file = baseline/'api'/f'{module}.txt'
        if hashlib.sha256(sig_file.read_bytes()).hexdigest() != value['api'][module]: raise ValueError('BASELINE_HASH_FAILED')
        jar = artifact(repository/'gg/grounds'/module/version, module, version, 'jar')
        compare_api(json.loads(sig_file.read_text()), api_signature(jar))
        if module == 'dialogue-json': compare_schemas(value['schemas'], schemas(jar))
    tooling=baseline/'tooling-baseline.json'
    if tooling.exists():
        added=json.loads(tooling.read_text())
        if added.get('java')!=25 or set(added.get('api',{}))!={'dialogue-cli','dialogue-testkit'}:raise ValueError('TOOLING_BASELINE_INVALID')
        for module,digest in added['api'].items():
            signature=baseline/'api'/f'{module}.txt'
            if hashlib.sha256(signature.read_bytes()).hexdigest()!=digest:raise ValueError('BASELINE_HASH_FAILED')
            jar=artifact(repository/'gg/grounds'/module/version,module,version,'jar')
            compare_api(json.loads(signature.read_text()),api_signature(jar))
    print('API_COMPATIBILITY_OK'); print('SCHEMA_COMPATIBILITY_OK')

def validate_frozen_consumers():
    """Reject altered historical source, harness or provenance before any Gradle call."""
    snapshot = ROOT / FROZEN_CONSUMERS
    try:
        manifest_bytes = (snapshot / 'manifest.json').read_bytes()
        manifest = json.loads(manifest_bytes)
    except (OSError, ValueError) as error:
        raise ValueError('FROZEN_CONSUMER_MANIFEST_INVALID') from error
    if (not isinstance(manifest, dict) or manifest.get('format') != 1
            or manifest.get('source_commit') != FROZEN_SOURCE_COMMIT
            or manifest.get('source_path') != 'fixtures'
            or manifest.get('legacy_sdk') != {'commit': COMMIT, 'version': BASE_VERSION, 'java': 25}):
        raise ValueError('FROZEN_CONSUMER_PROVENANCE_FAILED')
    # Pin the manifest itself as well as its file hashes: removing an input or
    # changing both a source and its digest must not silently redefine history.
    if hashlib.sha256(manifest_bytes).hexdigest() != FROZEN_MANIFEST_SHA256:
        raise ValueError('FROZEN_CONSUMER_MANIFEST_HASH_FAILED')
    entries = list(snapshot.rglob('*'))
    if snapshot.is_symlink() or any(entry.is_symlink() for entry in entries):
        raise ValueError('FROZEN_CONSUMER_SYMLINK_REJECTED')
    files = {str(entry.relative_to(snapshot)) for entry in entries if entry.is_file()}
    if files != set(manifest['files']) | {'manifest.json'}:
        raise ValueError('FROZEN_CONSUMER_FILES_CHANGED')
    for name, digest in manifest['files'].items():
        if hashlib.sha256((snapshot / name).read_bytes()).hexdigest() != digest:
            raise ValueError('FROZEN_CONSUMER_HASH_FAILED: ' + name)
    return snapshot


def binary_consumers(repository, version):
    snapshot = validate_frozen_consumers()
    baseline=ROOT/'.evidence/compatibility-baseline-maven'
    if not baseline.exists():
        with tempfile.TemporaryDirectory(dir=ROOT/'.evidence') as temporary:
            capture(COMMIT,Path(temporary)/'baseline')
    for language in ('java','kotlin'):
        with tempfile.TemporaryDirectory(dir=ROOT/'.evidence',prefix='binary-'+language+'-') as temporary:
            folder=Path(temporary)/'consumer'
            shutil.copytree(snapshot/f'{language}-consumer',folder)
            subprocess.run([str(ROOT/'gradlew'),*GRADLE_FLAGS,'-p',str(folder),'classes','-PdialogueRepository='+baseline.as_uri(),'-PdialogueVersion='+BASE_VERSION],capture_output=True,text=True,check=True)
            original=folder/'build/classes'/language/'main'
            frozen=Path(temporary)/'frozen';shutil.copytree(original,frozen)
            def hashes():return {str(p.relative_to(frozen)):hashlib.sha256(p.read_bytes()).hexdigest() for p in frozen.rglob('*.class')}
            before=hashes()
            if not before:raise ValueError('BINARY_CLASSES_MISSING')
            shutil.rmtree(folder/'src/main');shutil.rmtree(folder/'build/classes')
            result=subprocess.run([str(ROOT/'gradlew'),*GRADLE_FLAGS,'-p',str(folder),'runBinaryCompatibility','-PbinaryClassesDir='+str(frozen),'-PdialogueRepository='+Path(repository).resolve().as_uri(),'-PdialogueVersion='+version],capture_output=True,text=True,check=True)
            if re.search(r'^> Task :compile',result.stdout,re.M) or before!=hashes():raise ValueError('BINARY_CLASSES_RECOMPILED')
            from verify_consumer_origins import verify_logs
            candidate={module:{'sha256':hashlib.sha256(artifact(Path(repository)/'gg/grounds'/module/version,module,version,'jar').read_bytes()).hexdigest()} for module in MODULES}
            verify_logs([result.stdout],candidate,{'dialogue-core','dialogue-json','dialogue-presentation'})
            print(result.stdout,end='')
    print('BINARY_COMPATIBILITY_OK')

# Accepted release references are deliberately independent of all historical pins.
# Root adds a manifest digest/source identity only after final archive review.
TRUSTED_RELEASE_REFERENCES = {
    '81c795f84798bb2ea299793b279203f7c542620324a50dd5ab261651af3e6e84': {
        'commit': '4aef4d45468dade10f5a7d1406118c20f696f09e',
        'tree': '25a725ecb34001acfd5580b0801b795466293c69',
        'archiveSha256': '3645ad3c863a896fc979783262c1d2c50be0c8e0fed6a9601a66a1e5199ff3d9',
    },
}
RELEASE_ROLE = 'accepted-release-api-baseline'
REVIEW_ROLE = 'release-api-reference-review-only'
RELEASE_CHECKS = {'tests', 'format', 'build', 'artifacts', 'boundary', 'source-consumers',
                  'major', 'binary-consumers', 'siblings', 'cli'}


# This released fixture policy is independent of caller-controlled archive records.
RELEASE_CONSUMER_INPUTS = {
    'java': {'build.gradle.kts', 'settings.gradle.kts', 'src/main/java/example/Consumer.java',
             'src/test/java/example/PublicTestkitTest.java'},
    'kotlin': {'build.gradle.kts', 'settings.gradle.kts', 'src/main/kotlin/example/Consumer.kt',
               'src/test/kotlin/example/PublicTestkitTest.kt'},
    'native': {'build.gradle.kts', 'settings.gradle.kts', 'frozen.gradle', 'src/main/java/example/Consumer.java',
               'src/test/java/example/ConsumerTest.java', 'src/test/java/example/LegacyRequestConsumer.java',
               'src/test/java/example/NativeOptionsConsumerTest.java', 'src/test/java/example/NativePipeline.java',
               'src/test/java/example/NativePipelineConsumerTest.java', 'src/test/kotlin/example/KotlinNativeOptionsConsumerTest.kt',
               'src/test/kotlin/example/NativePipelineConsumerTest.kt', 'src/test/kotlin/example/RequestPropertiesConsumerTest.kt'},
}
RELEASE_CONSUMER_ORIGINS = {'java': {'dialogue-core', 'dialogue-json', 'dialogue-presentation'},
                            'kotlin': {'dialogue-core', 'dialogue-json', 'dialogue-presentation'},
                            'native': {'dialogue-core', 'dialogue-presentation', 'dialogue-minestom'}}
RELEASE_SIBLING_INPUTS = {'build.gradle.kts', 'settings.gradle.kts', 'gradle.lockfile',
                          'src/main/java/example/SiblingLinkageProbe.java', 'src/main/java/example/SiblingNativePipeline.java'}
RELEASE_PUBLICATION_SUFFIXES = {'jar': '.jar', 'pom': '.pom', 'module': '.module', 'sources': '-sources.jar', 'javadoc': '-javadoc.jar'}
SIBLING_COMBINATIONS = {'old-only', 'old-presentation-new-core', 'old-minestom-new-presentation-core'}


def validate_qualification_cohort(cohort):
    import check_dialogue_major_candidate as major
    major.keys(cohort, ('modules', 'cli'), 'QUALIFICATION_COHORT')
    major.keys(cohort['modules'], major.MODULES, 'QUALIFICATION_COHORT_MODULES')
    for module, publications in cohort['modules'].items():
        major.keys(publications, RELEASE_PUBLICATION_SUFFIXES, 'QUALIFICATION_COHORT_PUBLICATIONS')
        for kind, record in publications.items():
            major.keys(record, ('file', 'sha256'), 'QUALIFICATION_COHORT_FILE')
            if record['file'] != module + '-2.0.0' + RELEASE_PUBLICATION_SUFFIXES[kind]: raise ValueError('QUALIFICATION_COHORT_NAME_INVALID')
            hash_value(record['sha256'])
    major.keys(cohort['cli'], ('file', 'sha256'), 'QUALIFICATION_COHORT_CLI')
    if cohort['cli']['file'] != 'dialogue-cli-2.0.0.zip': raise ValueError('QUALIFICATION_COHORT_CLI_INVALID')
    hash_value(cohort['cli']['sha256'])


def immutable_capture_source(commit):
    if subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip() != commit:
        return False
    if subprocess.check_output(['git', 'status', '--porcelain', '--untracked-files=all'], cwd=ROOT):
        return False
    # Ignore output trees, not filename extensions: alternate DSL scripts, properties,
    # plugin libraries and automatic buildSrc inputs all participate in the build.
    from pathlib import PurePosixPath
    tracked = set(subprocess.check_output(['git', 'ls-files', '-z'], cwd=ROOT).decode().split('\0'))
    projects = {()}
    for name in tracked:
        if name.endswith(('.gradle', '.gradle.kts')) or PurePosixPath(name).name == 'gradle.properties':
            projects.add(PurePosixPath(name).parent.parts)
        if '/src/' in name:
            projects.add(PurePosixPath(name.split('/src/', 1)[0]).parts)
    projects.update(project + ('buildSrc',) for project in list(projects))
    source_roots = {project + ('src',) for project in projects}
    ignored = subprocess.check_output(['git', 'ls-files', '--others', '--ignored', '--exclude-standard', '-z'], cwd=ROOT)
    for name in filter(None, ignored.decode().split('\0')):
        parts = PurePosixPath(name).parts
        # Source/resource trees win over every cache/output-name exception.
        if any(parts[:len(root)] == root for root in source_roots): return False
        # The deepest project wins, so a participating project inside an output
        # namespace cannot hide an alternate script behind its ancestor's cache.
        project = max((root for root in projects if parts[:len(root)] == root), key=len)
        relative = parts[len(project):]
        if '__pycache__' in relative[:-1] and PurePosixPath(name).suffix == '.pyc': continue
        if len(relative) > 1 and relative[0] in ('build', '.gradle', '.kotlin'): continue
        if not project and len(relative) > 1 and relative[0] in ('.evidence', '.superpowers', '.idea'): continue
        return False
    return True


def snapshot_qualified_cohort(repository, cli, version, expected):
    validate_qualification_cohort(expected)
    files = {}
    actual = {'modules': {}, 'cli': None}
    for module, publications in expected['modules'].items():
        actual['modules'][module] = {}
        for kind in publications:
            extension, classifier = ('jar', kind) if kind in ('sources', 'javadoc') else (kind, '')
            path = real_path(artifact(repository / 'gg/grounds' / module / version, module, version, extension, classifier))
            if not path.is_file(): raise ValueError('QUALIFICATION_COHORT_FILE_INVALID')
            files[path] = path.read_bytes()
            actual['modules'][module][kind] = {'file': path.name, 'sha256': sha256_bytes(files[path])}
    cli = real_path(cli)
    if not cli.is_file(): raise ValueError('RELEASE_CLI_QUALIFICATION_MISSING')
    files[cli] = cli.read_bytes()
    actual['cli'] = {'file': cli.name, 'sha256': sha256_bytes(files[cli])}
    if actual != expected: raise ValueError('QUALIFICATION_COHORT_MISMATCH')
    return actual, files


def archive_sibling_origins(work, stage, receipt):
    import check_dialogue_major_candidate as major
    major.keys(receipt['runs'], SIBLING_COMBINATIONS, 'RELEASE_SIBLING_RUNS')
    for name, run in receipt['runs'].items():
        source = real_path(Path(run['origins']))
        if source != real_path(work / (name + '-origins.tsv')) or not source.is_file(): raise ValueError('SIBLING_ORIGIN_PATH_INVALID')
        relative = 'evidence/sibling-origins/' + name + '.tsv'
        payload = source.read_bytes()
        target = stage / relative; target.parent.mkdir(parents=True, exist_ok=True); target.write_bytes(payload)
        run['origins'] = {'file': relative, 'sha256': sha256_bytes(payload)}


def validate_sibling_origins(receipt, contents):
    import check_dialogue_major_candidate as major
    major.keys(receipt['runs'], SIBLING_COMBINATIONS, 'RELEASE_SIBLING_RUNS')
    for name, run in receipt['runs'].items():
        record = run['origins']
        major.keys(record, ('file', 'sha256'), 'SIBLING_ORIGIN')
        if (record['file'] != 'evidence/sibling-origins/' + name + '.tsv'
                or record['file'] not in contents or not contents[record['file']]
                or sha256_bytes(contents[record['file']]) != record['sha256']):
            raise ValueError('SIBLING_ORIGIN_HASH_INVALID')


def legacy_reference(path):
    return path is None or os.path.abspath(path) == os.path.abspath(ROOT / 'compatibility')


def protect_outputs(outputs, inputs):
    for output in map(Path, outputs):
        for source in map(Path, inputs):
            if ((source.is_dir() and source.resolve() in output.resolve().parents)
                    or output.resolve() == source.resolve()
                    or (output.exists() and source.exists() and output.samefile(source))):
                raise ValueError('OUTPUT_INPUT_ALIAS output=' + str(output) + ' input=' + str(source))


def real_path(path):
    path = Path(os.path.abspath(path))
    if any(part.is_symlink() for part in (path, *path.parents)):
        raise ValueError('RELEASE_REFERENCE_SYMLINK path=' + str(path))
    return path


def relative_name(name):
    from pathlib import PurePosixPath
    if (not isinstance(name, str) or not name or '\\' in name or ':' in name
            or name.startswith('/') or any(p in ('', '.', '..') for p in name.split('/'))
            or str(PurePosixPath(name)) != name):
        raise ValueError('RELEASE_REFERENCE_PATH_INVALID')
    return name


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def hash_value(value):
    if not isinstance(value, str) or not re.fullmatch('[a-f0-9]{64}', value):
        raise ValueError('RELEASE_REFERENCE_HASH_INVALID')
    return value


def release_inventory(jar, module):
    import check_dialogue_major_candidate as major
    value = major.snapshot(jar, module)
    value['ownerAccess'] = {owner: [metadata.inner_access if metadata.inner_access is not None else metadata['flags'], metadata.inner_access is not None]
                            for owner, metadata in value['classes'].items()}
    value['members'] = [dict(module=m, owner=o, kind=k, name=n, descriptor=d,
                             flags=v['flags'], offset=v['offset'], pair=list(v['pair']))
                        for (m, o, k, n, d), v in sorted(value['api'].member_index.items())]
    return value


def release_surface(value, module):
    """Restore v2 exact identities without expanding the hash-pinned v1 JSON reader."""
    import check_dialogue_major_candidate as major
    major.keys(value, ('raw', 'classes', 'api', 'members', 'ownerAccess'), 'RELEASE_INVENTORY')
    major.validate_api(value['raw']); major.validate_api(value['api'])
    if not value['raw'] or not value['api']: raise ValueError('RELEASE_INVENTORY_TRUNCATED')
    if not isinstance(value['classes'], dict) or not value['classes'] or not isinstance(value['members'], list):
        raise ValueError('RELEASE_INVENTORY_TRUNCATED')
    classes = {}
    for owner, data in value['classes'].items():
        major.keys(data, ('flags', 'members'), 'RELEASE_CLASS')
        if type(data['flags']) is not int or not isinstance(data['members'], dict):
            raise ValueError('RELEASE_CLASS_INVALID')
        classes[owner] = major.ClassMetadata(data)
        classes[owner].member_table = {}
    major.keys(value['ownerAccess'], classes, 'RELEASE_OWNER_ACCESS')
    expected_owners = set()
    for owner, access in value['ownerAccess'].items():
        if (not isinstance(access, list) or len(access) != 2 or type(access[0]) is not int
                or type(access[1]) is not bool or access[0] < 0 or access[0] > 0xffff
                or (not access[1] and access[0] != classes[owner]['flags'])):
            raise ValueError('RELEASE_OWNER_ACCESS_INVALID')
        if access[0] & 5 and 'internal' not in owner.split('.')[:-1]: expected_owners.add(owner)
    if set(value['raw']) != expected_owners: raise ValueError('RELEASE_OWNER_COVERAGE_INVALID')
    identities = set()
    for row in value['members']:
        major.keys(row, ('module', 'owner', 'kind', 'name', 'descriptor', 'flags', 'offset', 'pair'), 'RELEASE_MEMBER')
        if (row['module'] != module or row['owner'] not in value['raw']
                or row['owner'] not in classes or row['kind'] not in ('field', 'method')
                or not all(isinstance(row[k], str) and row[k] for k in ('name', 'descriptor'))
                or type(row['flags']) is not int or not row['flags'] & 5
                or type(row['offset']) is not int or row['offset'] < 0
                or not isinstance(row['pair'], list) or len(row['pair']) != 2
                or not all(isinstance(v, str) for v in row['pair'])):
            raise ValueError('RELEASE_MEMBER_INVALID')
        identity = (row['owner'], row['kind'], row['name'], row['descriptor'])
        if identity in identities: raise ValueError('RELEASE_MEMBER_DUPLICATE')
        identities.add(identity)
        evidence = row['kind'] + ':' + row['name'] + ':' + row['descriptor']
        metadata = {'flags': row['flags'], 'offset': row['offset']}
        if classes[row['owner']]['members'].get(evidence) != metadata:
            raise ValueError('RELEASE_MEMBER_METADATA_MISMATCH')
        classes[row['owner']].member_table[identity[1:]] = metadata
    # Nonvisible members are not indexed; retain and validate their evidence separately.
    for owner, data in classes.items():
        offsets = set()
        for evidence, metadata in data['members'].items():
            major.keys(metadata, ('flags', 'offset'), 'RELEASE_MEMBER_METADATA')
            if (type(metadata['flags']) is not int or type(metadata['offset']) is not int
                    or metadata['offset'] < 0 or metadata['offset'] in offsets):
                raise ValueError('RELEASE_MEMBER_METADATA_INVALID')
            offsets.add(metadata['offset'])
            if owner in value['raw'] and not data['flags'] & 0x1000 and metadata['flags'] & 5:
                if evidence not in {k + ':' + n + ':' + d for k, n, d in data.member_table}:
                    raise ValueError('RELEASE_INVENTORY_TRUNCATED')
    restored = major.indexed_surface(module, value['raw'], classes)
    if restored != value['api'] or set(value['raw']) - set(classes):
        raise ValueError('RELEASE_INVENTORY_POLICY_MISMATCH')
    for row in value['members']:
        key = (module, row['owner'], row['kind'], row['name'], row['descriptor'])
        if restored.member_index[key]['pair'] != tuple(row['pair']):
            raise ValueError('RELEASE_MEMBER_DISPLAY_MISMATCH')
    return restored


class ReleaseReference:
    def __init__(self, root, manifest, contents, surfaces):
        self.root, self.manifest, self.contents, self.surfaces = root, manifest, contents, surfaces

    @property
    def protected(self):
        return [self.root, *[self.root / name for name in self.contents]]

    def copy_to(self, destination):
        for name, data in self.contents.items():
            target = destination / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)


def load_release_reference(path):
    root = real_path(path)
    manifest_path = real_path(root / 'manifest.json')
    if not root.is_dir() or not manifest_path.is_file(): raise ValueError('RELEASE_MANIFEST_FILE_INVALID')
    data = manifest_path.read_bytes()
    pin = TRUSTED_RELEASE_REFERENCES.get(sha256_bytes(data))
    if pin is None: raise ValueError('RELEASE_REFERENCE_UNTRUSTED path=' + str(root))
    try:
        return _read_release_reference(root, data, RELEASE_ROLE, pin)
    except (KeyError, TypeError, IndexError, UnicodeError) as error:
        raise ValueError('RELEASE_REFERENCE_STRUCTURE_INVALID') from error


def _read_release_reference(root, data, role, pin):
    import check_dialogue_major_candidate as major
    # Parse exactly the bytes whose digest was selected, not a second read of the manifest.
    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result: raise ValueError('DUPLICATE_JSON_KEY: ' + key)
            result[key] = value
        return result
    def decode(raw):
        return json.loads(raw.decode('utf-8'), object_pairs_hook=unique)
    value = decode(data)
    major.keys(value, ('format', 'role', 'targetMajor', 'version', 'policy', 'source', 'tools',
                        'reference', 'schemas', 'modules', 'files', 'consumers', 'siblings', 'qualification', 'cli', 'origin'), 'RELEASE_REFERENCE')
    if (type(value['format']) is not int or value['format'] != 1 or value['role'] != role
            or type(value['targetMajor']) is not int or value['targetMajor'] != 2
            or value['version'] != '2.0.0' or value['policy'] != major.CANDIDATE_POLICY
            or value['origin'] != 'isolated-final-source-qualification-not-downloaded-release'):
        raise ValueError('RELEASE_REFERENCE_PROVENANCE_INVALID')
    major.keys(value['source'], ('commit', 'tree', 'archiveSha256'), 'RELEASE_SOURCE')
    if value['source'] != pin or not all(re.fullmatch('[a-f0-9]{40}', value['source'][k]) for k in ('commit', 'tree')):
        raise ValueError('RELEASE_SOURCE_INVALID')
    hash_value(value['source']['archiveSha256'])
    major.keys(value['tools'], ('java', 'kotlin', 'gradle'), 'RELEASE_TOOLS')
    if type(value['tools']['java']) is not int or value['tools']['java'] != 25 or not all(
            isinstance(value['tools'][k], str) and value['tools'][k].strip() for k in ('kotlin', 'gradle')):
        raise ValueError('RELEASE_TOOLS_INVALID')
    major.keys(value['reference'], ('manifestSha256', 'breaksSha256'), 'RELEASE_HISTORY')
    if (value['reference']['manifestSha256'] != major.REFERENCE_SHA256
            or value['reference']['breaksSha256'] != sha256_bytes((ROOT / 'compatibility/major-candidate/breaks.json').read_bytes())):
        raise ValueError('RELEASE_HISTORY_INVALID')
    compare_schemas(major.load(ROOT / 'compatibility/baseline.json')['schemas'], value['schemas'])
    if not isinstance(value['files'], dict) or not value['files']:
        raise ValueError('RELEASE_FILES_INVALID')
    contents = {'manifest.json': data}
    for name, expected in value['files'].items():
        relative_name(name); hash_value(expected)
        if name == 'manifest.json': raise ValueError('RELEASE_MANIFEST_RECURSION')
        target = real_path(root / name)
        if not target.is_file(): raise ValueError('RELEASE_FILE_MISSING: ' + name)
        payload = target.read_bytes()
        if sha256_bytes(payload) != expected: raise ValueError('RELEASE_FILE_HASH_FAILED: ' + name)
        contents[name] = payload
    actual = set()
    for entry in root.rglob('*'):
        real_path(entry)
        if entry.is_file(): actual.add(entry.relative_to(root).as_posix())
        elif not entry.is_dir(): raise ValueError('RELEASE_FILE_TYPE_INVALID')
    if actual != set(contents): raise ValueError('RELEASE_FILES_CHANGED')
    def required(name):
        relative_name(name)
        if name not in contents: raise ValueError('RELEASE_REQUIRED_FILE_MISSING: ' + name)
        return contents[name]
    major.keys(value['cli'], ('file', 'sha256'), 'RELEASE_CLI')
    relative_name(value['cli']['file']); hash_value(value['cli']['sha256'])
    if '/' in value['cli']['file'] or value['cli']['file'] != 'dialogue-cli-2.0.0.zip': raise ValueError('RELEASE_CLI_INVALID')
    major.keys(value['modules'], major.MODULES, 'RELEASE_MODULES')
    surfaces = {}
    for module, entry in value['modules'].items():
        major.keys(entry, ('coordinate', 'inventory', 'publications'), 'RELEASE_MODULE')
        if entry['coordinate'] != 'gg.grounds:' + module + ':2.0.0': raise ValueError('RELEASE_COORDINATE_INVALID')
        major.keys(entry['publications'], ('jar', 'pom', 'module', 'sources', 'javadoc'), 'RELEASE_PUBLICATIONS')
        if entry['inventory'] != 'jvm/' + module + '.json': raise ValueError('RELEASE_INVENTORY_PATH_INVALID')
        suffixes = {'jar': '.jar', 'pom': '.pom', 'module': '.module', 'sources': '-sources.jar', 'javadoc': '-javadoc.jar'}
        for kind, publication in entry['publications'].items():
            major.keys(publication, ('file', 'sha256'), 'RELEASE_PUBLICATION')
            relative_name(publication['file']); hash_value(publication['sha256'])
            if publication['file'] != module + '-2.0.0' + suffixes[kind]: raise ValueError('RELEASE_PUBLICATION_NAME_INVALID')
        surfaces[module] = release_surface(decode(required(entry['inventory'])), module)
    # Bind A's opaque, already reviewed semantic document to this exact artifact cohort.
    contract = decode(required('supported-source.json'))
    major.keys(contract, ('format', 'policy', 'provenance', 'declarations'), 'RELEASE_SOURCE_CONTRACT')
    major.keys(contract['provenance'], ('compilerVersion', 'metadataReaderVersion', 'metadataVersions', 'javaVersion', 'artifacts'), 'RELEASE_CONTRACT_PROVENANCE')
    if type(contract['format']) is not int or contract['format'] != 1 or contract['policy'] != 'supported-kotlin-source-v1':
        raise ValueError('RELEASE_SOURCE_CONTRACT_INVALID')
    if contract['provenance']['compilerVersion'] != value['tools']['kotlin']:
        raise ValueError('RELEASE_COMPILER_PROVENANCE_MISMATCH')
    java_version = contract['provenance']['javaVersion']
    if not isinstance(java_version, str) or not re.match(r'^25(?:[.\-+]|$)', java_version):
        raise ValueError('RELEASE_JDK_PROVENANCE_MISMATCH')
    origins = contract['provenance']['artifacts']
    if not isinstance(origins, list) or len(origins) != len(major.MODULES): raise ValueError('RELEASE_CONTRACT_ORIGINS_INVALID')
    expected_origins = {m: e['publications']['jar'] for m, e in value['modules'].items()}
    seen = set()
    for origin in origins:
        major.keys(origin, ('module', 'file', 'sha256'), 'RELEASE_CONTRACT_ARTIFACT')
        if origin['module'] in seen or origin['module'] not in expected_origins or {
                'file': origin['file'], 'sha256': origin['sha256']} != expected_origins[origin['module']]:
            raise ValueError('RELEASE_CONTRACT_ORIGIN_MISMATCH')
        seen.add(origin['module'])
    major.keys(value['consumers'], ('java', 'kotlin', 'native'), 'RELEASE_CONSUMERS')
    for language, consumer in value['consumers'].items():
        major.keys(consumer, ('project', 'classes', 'classHashes', 'sourceFiles', 'requiredModules', 'task'), 'RELEASE_CONSUMER')
        for key in ('project', 'classes'):
            if consumer[key] != ('consumers/' if key == 'project' else 'classes/') + language: raise ValueError('RELEASE_CONSUMER_PATH_INVALID')
        if consumer['task'] != ('runFrozenNativeCompatibility' if language == 'native' else 'runBinaryCompatibility'):
            raise ValueError('RELEASE_CONSUMER_TASK_INVALID')
        if (not isinstance(consumer['requiredModules'], list) or not consumer['requiredModules']
                or len(set(consumer['requiredModules'])) != len(consumer['requiredModules'])
                or not set(consumer['requiredModules']) <= set(major.MODULES)
                or not isinstance(consumer['sourceFiles'], list) or not consumer['sourceFiles']
                or not isinstance(consumer['classHashes'], dict) or not consumer['classHashes']):
            raise ValueError('RELEASE_CONSUMER_INCOMPLETE')
        actual_sources = {name for name in contents if name.startswith(consumer['project'] + '/')}
        required_sources = {consumer['project'] + '/' + name for name in RELEASE_CONSUMER_INPUTS[language]}
        if not required_sources <= actual_sources: raise ValueError('RELEASE_CONSUMER_REQUIRED_INPUT_MISSING')
        if actual_sources != required_sources: raise ValueError('RELEASE_CONSUMER_RESERVED_INPUT_INVALID')
        if set(consumer['requiredModules']) != RELEASE_CONSUMER_ORIGINS[language]: raise ValueError('RELEASE_CONSUMER_ORIGIN_POLICY_INVALID')
        if len(set(consumer['sourceFiles'])) != len(consumer['sourceFiles']) or set(consumer['sourceFiles']) != actual_sources:
            raise ValueError('RELEASE_CONSUMER_SOURCES_CHANGED')
        for name in consumer['sourceFiles']:
            if not name.startswith(consumer['project'] + '/'): raise ValueError('RELEASE_CONSUMER_SOURCE_INVALID')
            required(name)
        for name, digest in consumer['classHashes'].items():
            relative_name(name); hash_value(digest)
            if not name.endswith('.class') or sha256_bytes(required(consumer['classes'] + '/' + name)) != digest:
                raise ValueError('RELEASE_CONSUMER_CLASS_HASH_FAILED')
        required(consumer['project'] + '/build.gradle.kts'); required(consumer['project'] + '/settings.gradle.kts')
        if language == 'native': required(consumer['project'] + '/frozen.gradle')
        actual_classes = {name.removeprefix(consumer['classes'] + '/') for name in contents if name.startswith(consumer['classes'] + '/')}
        if actual_classes != set(consumer['classHashes']): raise ValueError('RELEASE_CONSUMER_CLASSES_CHANGED')
    major.keys(value['siblings'], ('anchor', 'probe', 'project'), 'RELEASE_SIBLINGS')
    if value['siblings'] != {'anchor': 'siblings/anchor.json', 'probe': 'siblings/probe.jar', 'project': 'siblings/project'}: raise ValueError('RELEASE_SIBLING_PATH_INVALID')
    anchor = decode(required(value['siblings']['anchor']))
    _release_sibling_anchor(anchor, value, required(value['siblings']['probe']), contents)
    relative_name(value['siblings']['project'])
    if not all(name.startswith(value['siblings']['project'] + '/') for name in anchor['probeSources']): raise ValueError('RELEASE_SIBLING_PROJECT_INVALID')
    if value['qualification'] != 'qualification.json': raise ValueError('RELEASE_QUALIFICATION_PATH_INVALID')
    receipt = decode(required(value['qualification']))
    major.keys(receipt, ('format', 'role', 'sourceCommit', 'version', 'checks', 'artifacts'), 'RELEASE_QUALIFICATION')
    if (type(receipt['format']) is not int or receipt['format'] != 1 or receipt['role'] != 'isolated-final-source-qualification-not-downloaded-release'
            or receipt['sourceCommit'] != value['source']['commit'] or receipt['version'] != value['version']):
        raise ValueError('RELEASE_QUALIFICATION_INVALID')
    validate_qualification_cohort(receipt['artifacts'])
    if receipt['artifacts'] != {'modules': {m: entry['publications'] for m, entry in value['modules'].items()}, 'cli': value['cli']}:
        raise ValueError('QUALIFICATION_COHORT_MISMATCH')
    major.keys(receipt['checks'], RELEASE_CHECKS, 'RELEASE_QUALIFICATION_CHECKS')
    for evidence in receipt['checks'].values():
        major.keys(evidence, ('file', 'sha256'), 'RELEASE_QUALIFICATION_CHECK')
        if sha256_bytes(required(evidence['file'])) != evidence['sha256']: raise ValueError('RELEASE_RECEIPT_HASH_FAILED')
    sibling_sources = {name for name in contents if name.startswith(value['siblings']['project'] + '/')}
    if (set(anchor['probeSources']) != sibling_sources
            or not {value['siblings']['project'] + '/' + name for name in RELEASE_SIBLING_INPUTS} <= sibling_sources):
        raise ValueError('RELEASE_SIBLING_PROJECT_INVENTORY_INVALID')
    reserved = {'manifest.json', 'supported-source.json', 'qualification.json', 'siblings/anchor.json', 'siblings/probe.jar'}
    reserved.update('jvm/' + module + '.json' for module in major.MODULES)
    reserved.update(sibling_sources)
    for consumer in value['consumers'].values():
        reserved.update(consumer['sourceFiles'])
        reserved.update(consumer['classes'] + '/' + name for name in consumer['classHashes'])
    if any(name not in reserved and not name.startswith(('evidence/', 'qualification-inputs/')) for name in contents):
        raise ValueError('RELEASE_RESERVED_FILES_INVALID')
    if role == RELEASE_ROLE or 'evidence/siblings.json' in contents:
        if receipt['checks']['siblings']['file'] != 'evidence/siblings.json': raise ValueError('SIBLING_ORIGIN_RECEIPT_INVALID')
        validate_sibling_origins(decode(required('evidence/siblings.json')), contents)
    return ReleaseReference(root, value, contents, surfaces)


def _release_sibling_anchor(anchor, manifest, probe, contents):
    import check_dialogue_major_candidate as major
    import check_dialogue_siblings as siblings
    major.keys(anchor, ('schemaVersion', 'role', 'targetMajor', 'source', 'modules', 'probeSources', 'probeClasses', 'probeJarSha256'), 'RELEASE_SIBLING_ANCHOR')
    if (type(anchor['schemaVersion']) is not int or anchor['schemaVersion'] != 1
            or type(anchor['targetMajor']) is not int or anchor['targetMajor'] != 2 or anchor['role'] != 'release-api-sibling-reference'
            or anchor['source'].get('commit') != manifest['source']['commit']):
        raise ValueError('RELEASE_SIBLING_PROVENANCE_INVALID')
    major.keys(anchor['source'], ('commit', 'tree', 'archiveSha256', 'gitArchivePrefix', 'gitArchiveTarSha256', 'gzipArchiveSha256', 'buildInputs', 'canonicalGitBuildInputs'), 'RELEASE_SIBLING_SOURCE')
    if any(anchor['source'][k] != manifest['source'][k] for k in ('commit', 'tree', 'archiveSha256')): raise ValueError('RELEASE_SIBLING_SOURCE_MISMATCH')
    siblings.archive_prefix(anchor)
    for key in ('gitArchiveTarSha256', 'gzipArchiveSha256'): hash_value(anchor['source'][key])
    for key in ('buildInputs', 'canonicalGitBuildInputs'):
        if not isinstance(anchor['source'][key], dict): raise ValueError('RELEASE_SIBLING_BUILD_INPUTS_INVALID')
        for name, digest in anchor['source'][key].items(): relative_name(name); hash_value(digest)
    major.keys(anchor['modules'], siblings.MODULES, 'RELEASE_SIBLING_MODULES')
    for module, entry in anchor['modules'].items():
        major.keys(entry, ('coordinate', 'version', 'sha256', 'pomSha256'), 'RELEASE_SIBLING_MODULE')
        expected = manifest['modules'][module]
        if (entry != {'coordinate': expected['coordinate'], 'version': '2.0.0',
                      'sha256': expected['publications']['jar']['sha256'], 'pomSha256': expected['publications']['pom']['sha256']}):
            raise ValueError('RELEASE_SIBLING_ARTIFACT_MISMATCH')
    if not anchor['probeSources'] or not anchor['probeClasses'] or sha256_bytes(probe) != anchor['probeJarSha256']:
        raise ValueError('RELEASE_SIBLING_PROBE_INVALID')
    for name, digest in anchor['probeSources'].items():
        relative_name(name)
        if name not in contents or sha256_bytes(contents[name]) != digest: raise ValueError('RELEASE_SIBLING_SOURCE_INVALID')
    import io
    with zipfile.ZipFile(io.BytesIO(probe)) as jar:
        names = jar.namelist()
        if len(names) != len(set(names)): raise ValueError('RELEASE_SIBLING_PROBE_DUPLICATE')
        actual = {n: sha256_bytes(jar.read(n)) for n in names if n.endswith('.class')}
        if actual != anchor['probeClasses']: raise ValueError('RELEASE_SIBLING_CLASS_HASH_FAILED')


def check_release(repository, version, baseline):
    import check_dialogue_major_candidate as major
    reference = load_release_reference(baseline)
    for module in major.MODULES:
        jar = artifact(repository / 'gg/grounds' / module / version, module, version, 'jar')
        current = major.snapshot(jar, module)['api']
        changes = major.differences(module, reference.surfaces[module], current, strict_headers=True)
        if changes: raise ValueError('RELEASE_API_COMPATIBILITY_FAILED: ' + json.dumps(changes, sort_keys=True))
        if module == 'dialogue-json': compare_schemas(reference.manifest['schemas'], schemas(jar))
    print('RELEASE_API_COMPATIBILITY_OK (modules=6, targetMajor=2)')


def class_hashes(folder):
    return {p.relative_to(folder).as_posix(): sha256_bytes(p.read_bytes())
            for p in sorted(folder.rglob('*.class'))}


def run_release_consumers(reference, repository, version, evidence=None, languages=('java', 'kotlin', 'native')):
    """Run archived class bytes. Source compilation belongs only to review collection."""
    from verify_consumer_origins import verify_logs
    import check_dialogue_major_candidate as major
    candidate = {m: {'sha256': sha256_bytes(artifact(Path(repository) / 'gg/grounds' / m / version, m, version, 'jar').read_bytes())}
                 for m in major.MODULES}
    if evidence is not None:
        evidence = real_path(evidence)
        protect_outputs([evidence, *[evidence / (language + '.log') for language in languages]], reference.protected)
        if evidence.exists() and any(evidence.iterdir()): raise ValueError('RELEASE_EVIDENCE_NOT_EMPTY')
        evidence.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='dialogue-release-binaries-') as temporary:
        private = Path(temporary)
        reference.copy_to(private)
        for language in languages:
            spec = reference.manifest['consumers'][language]
            project = private / spec['project']; frozen = private / spec['classes']
            if class_hashes(frozen) != spec['classHashes']: raise ValueError('RELEASE_BINARY_CLASS_HASH_FAILED')
            if (project / 'src').exists(): shutil.rmtree(project / 'src')
            if (project / 'build').exists(): shutil.rmtree(project / 'build')
            command = [str(ROOT / 'gradlew'), *GRADLE_FLAGS, '-p', str(project), spec['task'],
                       '-PbinaryClassesDir=' + str(frozen), '-PdialogueRepository=' + Path(repository).resolve().as_uri(),
                       '-PdialogueVersion=' + version]
            if language == 'native': command += ['--init-script', str(project / 'frozen.gradle')]
            result = subprocess.run(command, cwd=ROOT, capture_output=True, text=True)
            if evidence is not None:
                (evidence / (language + '.log')).write_text('COMMAND ' + repr(command) + '\n' + result.stdout + result.stderr)
            if re.search(r'^> Task .*:compile', result.stdout, re.M) or class_hashes(frozen) != spec['classHashes']:
                raise ValueError('RELEASE_BINARY_CLASSES_RECOMPILED')
            if result.returncode:
                raise subprocess.CalledProcessError(result.returncode, command, result.stdout, result.stderr)
            verify_logs(['\n'.join(line.lstrip() for line in result.stdout.splitlines())], candidate, spec['requiredModules'])
            print('RELEASE_BINARY_CONSUMER_OK (language=' + language + ', classes=' + str(len(spec['classHashes'])) + ')')


NATIVE_FROZEN_INIT = '''allprojects {
    plugins.withId('java') {
        tasks.register('runFrozenNativeCompatibility', Test) {
            def frozen = file(providers.gradleProperty('binaryClassesDir').get())
            testClassesDirs = files(frozen)
            classpath = files(frozen) + configurations.testRuntimeClasspath
            useJUnitPlatform()
            systemProperty 'minestom.inside-test', 'true'
            testLogging.showStandardStreams = true
        }
    }
}
'''


def copy_release_project(source, destination):
    source = real_path(source)
    tracked = subprocess.check_output(['git', 'ls-files', '-z', '--', source.relative_to(ROOT).as_posix()], cwd=ROOT)
    for name in tracked.decode().split('\0'):
        if not name: continue
        original = real_path(ROOT / name)
        target = destination / original.relative_to(source)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(original.read_bytes())
    if not (destination / 'build.gradle.kts').is_file() or not (destination / 'settings.gradle.kts').is_file():
        raise ValueError('RELEASE_PROJECT_INCOMPLETE')


def freeze_release_consumers(repository, version, destination, logs):
    """Compile versioned review sources once; retain both sources and compiled hashes."""
    consumers = {}
    for language, fixture, task in (('java', 'java-consumer', 'classes'), ('kotlin', 'kotlin-consumer', 'classes'),
                                     ('native', 'minestom-consumer', 'testClasses')):
        project = destination / 'consumers' / language
        copy_release_project(ROOT / 'fixtures' / fixture, project)
        initial = {p.relative_to(project).as_posix(): p.read_bytes() for p in project.rglob('*') if p.is_file()}
        command = [str(ROOT / 'gradlew'), *GRADLE_FLAGS, '-p', str(project), task,
                   '-PdialogueRepository=' + Path(repository).resolve().as_uri(), '-PdialogueVersion=' + version]
        result = subprocess.run(command, cwd=ROOT, capture_output=True, text=True)
        logs.mkdir(parents=True, exist_ok=True)
        (logs / ('freeze-' + language + '.log')).write_text('COMMAND ' + repr(command) + '\n' + result.stdout + result.stderr)
        if result.returncode: raise subprocess.CalledProcessError(result.returncode, command, result.stdout, result.stderr)
        frozen = destination / 'classes' / language; frozen.mkdir(parents=True)
        for output in sorted((project / 'build/classes').glob('*/*')):
            if language != 'native' and output.name != 'main': continue
            for compiled in output.rglob('*.class'):
                target = frozen / compiled.relative_to(output)
                if target.exists(): raise ValueError('RELEASE_BINARY_DUPLICATE_CLASS: ' + str(target))
                target.parent.mkdir(parents=True, exist_ok=True); target.write_bytes(compiled.read_bytes())
        shutil.rmtree(project)
        for name, payload in initial.items():
            target = project / name; target.parent.mkdir(parents=True, exist_ok=True); target.write_bytes(payload)
        if language == 'native': (project / 'frozen.gradle').write_text(NATIVE_FROZEN_INIT)
        hashes = class_hashes(frozen)
        if not hashes: raise ValueError('RELEASE_BINARY_CLASSES_MISSING')
        consumers[language] = {'project': project.relative_to(destination).as_posix(),
                               'classes': frozen.relative_to(destination).as_posix(), 'classHashes': hashes,
                               'sourceFiles': sorted(p.relative_to(destination).as_posix() for p in project.rglob('*') if p.is_file()),
                               'requiredModules': ['dialogue-core', 'dialogue-presentation', 'dialogue-minestom'] if language == 'native'
                                                  else ['dialogue-core', 'dialogue-json', 'dialogue-presentation'],
                               'task': 'runFrozenNativeCompatibility' if language == 'native' else 'runBinaryCompatibility'}
    return consumers


def capture_release_reference(commit, output, repository, version, qualification):
    """Collect review bytes only. This operation has no path that changes trusted pins."""
    import io
    import tarfile
    import check_dialogue_major_candidate as major
    import check_dialogue_boundary as boundary
    import check_dialogue_siblings as siblings
    output = real_path(output)
    if output.exists() and (not output.is_dir() or any(output.iterdir())):
        raise ValueError('RELEASE_OUTPUT_NOT_EMPTY')
    repository = real_path(repository); qualification = real_path(qualification)
    # Reject containment as well as ordinary file aliases before creating staging outputs.
    inputs = [ROOT, repository, qualification]
    if any(output == p or output in p.parents or p in output.parents for p in inputs):
        raise ValueError('RELEASE_OUTPUT_INPUT_OVERLAP')
    if version != '2.0.0' or not re.fullmatch('[a-f0-9]{40}', commit): raise ValueError('RELEASE_CAPTURE_SOURCE_INVALID')
    if not immutable_capture_source(commit):
        raise ValueError('RELEASE_CAPTURE_SOURCE_NOT_IMMUTABLE')
    receipt = major.load(qualification)
    major.keys(receipt, ('format', 'role', 'sourceCommit', 'version', 'checks', 'artifacts'), 'RELEASE_QUALIFICATION')
    if (type(receipt['format']) is not int or receipt['format'] != 1 or receipt['role'] != 'isolated-final-source-qualification-not-downloaded-release'
            or receipt['sourceCommit'] != commit or receipt['version'] != version):
        raise ValueError('RELEASE_QUALIFICATION_INVALID')
    major.keys(receipt['checks'], RELEASE_CHECKS, 'RELEASE_QUALIFICATION_CHECKS')
    cli = ROOT / 'dialogue-cli/build/distributions/dialogue-cli-2.0.0.zip'
    cohort, publication_bytes = snapshot_qualified_cohort(repository, cli, version, receipt['artifacts'])
    source_archive = subprocess.check_output(['git', 'archive', commit], cwd=ROOT)
    source = {'commit': commit, 'tree': subprocess.check_output(['git', 'rev-parse', 'HEAD^{tree}'], cwd=ROOT, text=True).strip(),
              'archiveSha256': sha256_bytes(source_archive)}
    # Read the complete receipt graph once before compilation or any archive write.
    evidence = {}
    for record in receipt['checks'].values():
        major.keys(record, ('file', 'sha256'), 'RELEASE_QUALIFICATION_CHECK')
        relative_name(record['file']); hash_value(record['sha256'])
        path = real_path(qualification.parent / record['file'])
        protect_outputs([output], [path])
        evidence[record['file']] = path.read_bytes()
        if sha256_bytes(evidence[record['file']]) != record['sha256']: raise ValueError('RELEASE_RECEIPT_HASH_FAILED')
    with tempfile.TemporaryDirectory(prefix='dialogue-release-review-') as temporary:
        work = Path(temporary); stage = work / 'reference'; stage.mkdir(); logs = stage / 'evidence'
        modules = {}
        qualified_repository = repository
        repository = work / 'maven'
        for module in major.MODULES:
            original = qualified_repository / 'gg/grounds' / module / version
            destination = repository / 'gg/grounds' / module / version
            destination.mkdir(parents=True)
            for extension, classifier in (('jar', ''), ('pom', ''), ('module', ''), ('jar', 'sources'), ('jar', 'javadoc')):
                path = artifact(original, module, version, extension, classifier)
                payload = publication_bytes[real_path(path)]
                (destination / path.name).write_bytes(payload)
        for module in major.MODULES:
            directory = repository / 'gg/grounds' / module / version
            publications = {}
            for kind, extension, classifier in (('jar', 'jar', ''), ('pom', 'pom', ''), ('module', 'module', ''),
                                                ('sources', 'jar', 'sources'), ('javadoc', 'jar', 'javadoc')):
                path = artifact(directory, module, version, extension, classifier)
                publications[kind] = {'file': path.name, 'sha256': sha256_bytes(path.read_bytes())}
            inventory = 'jvm/' + module + '.json'
            major.emit(stage / inventory, release_inventory(artifact(directory, module, version, 'jar'), module))
            modules[module] = {'coordinate': 'gg.grounds:' + module + ':' + version, 'inventory': inventory, 'publications': publications}
        cli = ROOT / 'dialogue-cli/build/distributions' / ('dialogue-cli-' + version + '.zip')
        if not cli.is_file(): raise ValueError('RELEASE_CLI_QUALIFICATION_MISSING')
        # A exports from the same checked actual artifacts and compiler outputs; TSV stays diagnostic.
        boundary.verify(repository, version, logs / 'boundary', capture=stage / 'supported-source.json')
        contract = major.load(stage / 'supported-source.json')
        consumers = freeze_release_consumers(repository, version, stage, logs)
        project = stage / 'siblings/project'
        copy_release_project(ROOT / 'fixtures/sibling-linkage', project)
        prefix_archive = subprocess.check_output(['git', 'archive', '--format=tar', '--prefix=library-dialogue/', commit], cwd=ROOT)
        with tarfile.open(fileobj=io.BytesIO(prefix_archive)) as tar:
            build_names = [n for n in tar.getnames() if n.endswith(('build.gradle.kts', 'settings.gradle.kts', 'gradle.lockfile'))
                           or n in ('library-dialogue/gradlew', 'library-dialogue/gradlew.bat',
                                    'library-dialogue/gradle/wrapper/gradle-wrapper.jar', 'library-dialogue/gradle/wrapper/gradle-wrapper.properties')]
            build_inputs = {name.removeprefix('library-dialogue/'): sha256_bytes(tar.extractfile(name).read()) for name in build_names}
        anchor = {'schemaVersion': 1, 'role': 'release-api-sibling-reference', 'targetMajor': 2,
                  'source': dict(source, gitArchivePrefix='library-dialogue/', gitArchiveTarSha256=sha256_bytes(prefix_archive),
                                 gzipArchiveSha256=sha256_bytes(siblings.canonical_gzip(prefix_archive)), buildInputs=build_inputs,
                                 canonicalGitBuildInputs={'gradlew.bat': sha256_bytes(subprocess.check_output(['git', 'show', commit + ':gradlew.bat'], cwd=ROOT))}),
                  'modules': {m: {'coordinate': modules[m]['coordinate'], 'version': version,
                                  'sha256': modules[m]['publications']['jar']['sha256'], 'pomSha256': modules[m]['publications']['pom']['sha256']}
                              for m in siblings.MODULES},
                  'probeSources': {p.relative_to(stage).as_posix(): sha256_bytes(p.read_bytes()) for p in project.rglob('*') if p.is_file()}}
        sibling_work = work / 'sibling-freeze'; sibling_work.mkdir()
        third = siblings.dependencies(sibling_work, logs, project)
        old = siblings.select_anchor(repository, anchor)
        probe = siblings.compile_probe(sibling_work, old, third, anchor, logs, project=project, freeze=True)
        shutil.copyfile(probe, stage / 'siblings/probe.jar')
        major.emit(stage / 'siblings/anchor.json', anchor)
        for name, payload in evidence.items():
            path = stage / 'qualification-inputs' / name; path.parent.mkdir(parents=True, exist_ok=True); path.write_bytes(payload)
        for entry in receipt['checks'].values(): entry['file'] = 'qualification-inputs/' + entry['file']
        major.emit(stage / 'qualification.json', receipt)
        manifest = {'format': 1, 'role': REVIEW_ROLE, 'origin': 'isolated-final-source-qualification-not-downloaded-release', 'targetMajor': 2, 'version': version, 'policy': major.CANDIDATE_POLICY,
                    'source': source, 'tools': {'java': 25, 'kotlin': contract['provenance']['compilerVersion'],
                                               'gradle': re.search(r'gradle-([0-9.]+)-', (ROOT / 'gradle/wrapper/gradle-wrapper.properties').read_text()).group(1)},
                    'reference': {'manifestSha256': major.REFERENCE_SHA256, 'breaksSha256': major.digest(ROOT / 'compatibility/major-candidate/breaks.json')},
                    'schemas': schemas(artifact(repository / 'gg/grounds/dialogue-json' / version, 'dialogue-json', version, 'jar')),
                    'modules': modules, 'consumers': consumers,
                    'siblings': {'anchor': 'siblings/anchor.json', 'probe': 'siblings/probe.jar', 'project': 'siblings/project'},
                    'qualification': 'qualification.json', 'cli': cohort['cli'],
                    'files': {p.relative_to(stage).as_posix(): sha256_bytes(p.read_bytes()) for p in stage.rglob('*') if p.is_file()}}
        major.emit(stage / 'manifest.json', manifest)
        reference = _read_release_reference(stage, (stage / 'manifest.json').read_bytes(), REVIEW_ROLE, source)
        # Review capture qualifies its freshly frozen bytes without creating a public trust bypass.
        runtime_logs = work / 'frozen-runtime'
        run_release_consumers(reference, repository, version, runtime_logs)
        shutil.copytree(runtime_logs, stage / 'evidence/frozen-runtime')
        runtime_receipt = {'role': REVIEW_ROLE, 'version': version, 'sourceCommit': commit,
                           'logs': {p.name: sha256_bytes(p.read_bytes()) for p in runtime_logs.iterdir()}}
        major.emit(stage / 'evidence/frozen-runtime.json', runtime_receipt)
        siblings._verify(repository, version, work / 'sibling-matrix', repository, None, reference, stage, work / 'private-sibling-anchor')
        shutil.copytree(work / 'sibling-matrix/logs', stage / 'evidence/siblings')
        sibling_receipt = major.load(work / 'sibling-matrix/verification.json')
        archive_sibling_origins(work / 'sibling-matrix', stage, sibling_receipt)
        major.emit(stage / 'evidence/siblings.json', sibling_receipt)
        for check, filename in (('binary-consumers', 'evidence/frozen-runtime.json'), ('siblings', 'evidence/siblings.json')):
            receipt['checks'][check] = {'file': filename, 'sha256': major.digest(stage / filename)}
        major.emit(stage / 'qualification.json', receipt)
        manifest['files'] = {p.relative_to(stage).as_posix(): sha256_bytes(p.read_bytes()) for p in stage.rglob('*') if p.is_file() and p != stage / 'manifest.json'}
        major.emit(stage / 'manifest.json', manifest)
        _read_release_reference(stage, (stage / 'manifest.json').read_bytes(), REVIEW_ROLE, source)
        if any(path.read_bytes() != payload for path, payload in publication_bytes.items()):
            raise ValueError('RELEASE_QUALIFICATION_ARTIFACT_CHANGED')
        # Recheck caller inputs before publishing review staging, never a trusted role.
        if not immutable_capture_source(commit) or major.digest(cli) != manifest['cli']['sha256']:
            raise ValueError('RELEASE_CAPTURE_SOURCE_CHANGED')
        real_path(output)
        if output.exists(): output.rmdir()
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copytree(stage, output)
    print('RELEASE_REFERENCE_REVIEW_CAPTURED (version=2.0.0, manifestSha256=' + sha256_bytes((output / 'manifest.json').read_bytes()) + ', trusted=false)')


def main():
    p = argparse.ArgumentParser()
    operation = p.add_mutually_exclusive_group(required=True)
    operation.add_argument('--binary-consumers', action='store_true')
    operation.add_argument('--capture')
    operation.add_argument('--capture-release-reference')
    operation.add_argument('--check', action='store_true')
    p.add_argument('--output', type=Path)
    p.add_argument('--repository', type=Path)
    p.add_argument('--version')
    p.add_argument('--qualification', type=Path)
    p.add_argument('--baseline', type=Path)
    a = p.parse_args()
    if a.capture and a.output:
        if not legacy_reference(a.baseline): p.error('historical capture cannot select a release reference')
        capture(a.capture, a.output)
    elif a.capture_release_reference and a.output and a.repository and a.version and a.qualification:
        if a.baseline is not None: p.error('review capture cannot select or accept a baseline')
        capture_release_reference(a.capture_release_reference, a.output, a.repository, a.version, a.qualification)
    elif a.binary_consumers and a.repository and a.version:
        if legacy_reference(a.baseline): binary_consumers(a.repository, a.version)
        else: run_release_consumers(load_release_reference(a.baseline), a.repository, a.version)
    elif a.check and a.repository and a.version:
        if legacy_reference(a.baseline): check(a.repository, a.version, ROOT / 'compatibility')
        else: check_release(a.repository, a.version, a.baseline)
    else:
        p.error('provide repository/version for checks, output for capture, and qualification for review capture')


if __name__ == '__main__': main()
