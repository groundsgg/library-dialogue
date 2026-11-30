import pathlib
import os
import hashlib
import json
import shutil
import subprocess
import sys
import tempfile
import struct
import zipfile
import unittest
import warnings
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]
TOOL = ROOT / 'tools/verify_public_artifacts.py'
REPO = ROOT / '.evidence/maven'

from verify_public_artifacts import artifact, public_api_lines


def copy_current_publications(target):
    # Capture Gradle's real publication, including timestamped Review snapshots.
    # Keep one selected set rather than every historical Review build.
    for directory in (REPO / 'gg/grounds').iterdir():
        source = directory / '0.1.0-SNAPSHOT'
        if not source.is_dir():
            continue
        destination = target / source.relative_to(REPO)
        destination.mkdir(parents=True)
        shutil.copy2(source / 'maven-metadata.xml', destination)
        metadata = ET.parse(source / 'maven-metadata.xml').getroot()
        for entry in metadata.findall('./versioning/snapshotVersions/snapshotVersion'):
            extension = entry.findtext('extension')
            classifier = entry.findtext('classifier', '')
            if extension not in ('pom', 'jar', 'module'):
                continue
            name = directory.name + '-' + entry.findtext('value')
            if classifier:
                name += '-' + classifier
            name += '.' + extension
            shutil.copy2(source / name, destination)

class PublicationGateTest(unittest.TestCase):
    def test_real_public_artifacts_pass(self):
        result = subprocess.run([sys.executable, str(TOOL)], cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('PUBLIC_ARTIFACTS_OK', result.stdout)

    def test_forbidden_dependency_in_an_actual_pom_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            target = pathlib.Path(directory) / 'maven'
            copy_current_publications(target)
            for pom in (target / 'gg/grounds/dialogue-core/0.1.0-SNAPSHOT').glob('*.pom'):
                tree = ET.parse(pom)
                ns = '{http://maven.apache.org/POM/4.0.0}'
                deps = ET.SubElement(tree.getroot(), ns + 'dependencies')
                dep = ET.SubElement(deps, ns + 'dependency')
                ET.SubElement(dep, ns + 'groupId').text = 'net.minestom'
                ET.SubElement(dep, ns + 'artifactId').text = 'minestom'
                ET.SubElement(dep, ns + 'version').text = 'forbidden'
                tree.write(pom)
            result = subprocess.run([sys.executable, str(TOOL), '--repository', str(target)], cwd=ROOT, capture_output=True, text=True)
            self.assertNotEqual(0, result.returncode)
            self.assertIn('POM_DEPENDENCIES', result.stdout + result.stderr)

    def test_adapter_artifact_is_checked(self):
        result = subprocess.run([sys.executable, str(TOOL)], cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('PUBLIC_ARTIFACT dialogue-minestom ', result.stdout)

    def test_adapter_cannot_publish_scene_npc_grounds_or_file_dependencies(self):
        for group, module in [('gg.grounds','scene-minestom'),('gg.grounds','npc-minestom'),('gg.grounds','grounds-runtime'),('local','system-path')]:
            with self.subTest(module=module), tempfile.TemporaryDirectory() as directory:
                target = pathlib.Path(directory) / 'maven'
                copy_current_publications(target)
                for pom in (target / 'gg/grounds/dialogue-minestom/0.1.0-SNAPSHOT').glob('*.pom'):
                    tree = ET.parse(pom)
                    ns = '{http://maven.apache.org/POM/4.0.0}'
                    deps = tree.getroot().find(ns+'dependencies')
                    if module == 'system-path':
                        dep = deps.find(ns+'dependency')
                        ET.SubElement(dep, ns+'systemPath').text='file:/private/not-portable.jar'
                    else:
                        dep = ET.SubElement(deps, ns+'dependency')
                        ET.SubElement(dep, ns+'groupId').text=group
                        ET.SubElement(dep, ns+'artifactId').text=module
                        ET.SubElement(dep, ns+'version').text='forbidden'
                    tree.write(pom)
                result = subprocess.run([sys.executable, str(TOOL), '--repository', str(target)], cwd=ROOT, capture_output=True, text=True)
                self.assertNotEqual(0, result.returncode, 'Adapter publication was ignored: '+module)
                self.assertRegex(result.stdout+result.stderr, 'POM_DEPENDENCIES|NONPORTABLE_PUBLICATION')

class ToolingPublicationGateTest(unittest.TestCase):
    def test_allSixPublicationsAreChecked(self):
        result=subprocess.run([sys.executable,str(TOOL)],cwd=ROOT,capture_output=True,text=True)
        self.assertEqual(0,result.returncode,result.stdout+result.stderr)
        self.assertIn('PUBLIC_ARTIFACT dialogue-testkit ',result.stdout)
        self.assertIn('PUBLIC_ARTIFACT dialogue-cli ',result.stdout)
    def test_forbiddenPlatformDependencyRejectsNewModules(self):
        for module in ('dialogue-testkit','dialogue-cli'):
            with self.subTest(module=module),tempfile.TemporaryDirectory() as directory:
                target=pathlib.Path(directory)/'maven';copy_current_publications(target)
                for pom in (target/'gg/grounds'/module/'0.1.0-SNAPSHOT').glob('*.pom'):
                    tree=ET.parse(pom);ns='{http://maven.apache.org/POM/4.0.0}'
                    dep=ET.SubElement(tree.getroot().find(ns+'dependencies'),ns+'dependency')
                    for key,text in [('groupId','net.minestom'),('artifactId','minestom'),('version','forbidden')]:ET.SubElement(dep,ns+key).text=text
                    tree.write(pom)
                result=subprocess.run([sys.executable,str(TOOL),'--repository',str(target)],cwd=ROOT,capture_output=True,text=True)
                self.assertNotEqual(0,result.returncode)
                self.assertIn('POM_DEPENDENCIES',result.stdout+result.stderr)
    def test_missingToolingSourcesOrJavadocsRejects(self):
        for module,classifier in [('dialogue-cli','sources'),('dialogue-testkit','javadoc')]:
            with self.subTest(module=module),tempfile.TemporaryDirectory() as directory:
                target=pathlib.Path(directory)/'maven';copy_current_publications(target)
                for jar in (target/'gg/grounds'/module/'0.1.0-SNAPSHOT').glob('*-'+classifier+'.jar'):jar.unlink()
                result=subprocess.run([sys.executable,str(TOOL),'--repository',str(target)],cwd=ROOT,capture_output=True,text=True)
                self.assertNotEqual(0,result.returncode)
                self.assertIn('ARTIFACT_MISSING',result.stdout+result.stderr)


class CompletePublicationContractTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.repository = pathlib.Path(self.temporary.name) / 'maven'
        copy_current_publications(self.repository)

    def selected(self, module, suffix):
        candidates = (self.repository / 'gg/grounds' / module / '0.1.0-SNAPSHOT').glob('*' + suffix)
        return next(p for p in candidates if suffix != '.jar'
                    or not p.name.endswith(('-sources.jar', '-javadoc.jar')))

    def run_gate(self):
        return subprocess.run([sys.executable, str(TOOL), '--repository', str(self.repository)],
                              cwd=ROOT, capture_output=True, text=True)

    def reject(self, code):
        result = self.run_gate()
        self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn(code, result.stdout + result.stderr)
        self.assertNotIn('Traceback', result.stderr)

    def mutate_metadata(self, change, module='dialogue-core'):
        path = self.selected(module, '.module')
        metadata = json.loads(path.read_text())
        change(metadata)
        path.write_text(json.dumps(metadata))

    def test_manifest_hashes_all_thirty_primary_files_with_portable_paths(self):
        result = self.run_gate()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        manifest = json.loads((self.repository.parent / 'public-artifacts.json').read_text())
        self.assertEqual(30, len(manifest['files']))
        for relative, record in manifest['files'].items():
            self.assertFalse(pathlib.PurePosixPath(relative).is_absolute())
            self.assertNotIn('..', pathlib.PurePosixPath(relative).parts)
            payload = (self.repository / relative).read_bytes()
            self.assertEqual(len(payload), record['size'])
            self.assertEqual(hashlib.sha256(payload).hexdigest(), record['sha256'])
            self.assertEqual(hashlib.sha512(payload).hexdigest(), record['sha512'])
        for module, record in manifest['modules'].items():
            self.assertEqual(record['sha256'], manifest['files'][record['jar']]['sha256'])
        self.assertNotIn(str(self.repository), json.dumps(manifest))

    def test_every_primary_file_is_required_for_each_module(self):
        for module in ('dialogue-core', 'dialogue-json', 'dialogue-presentation',
                       'dialogue-minestom', 'dialogue-testkit', 'dialogue-cli'):
            for suffix in ('.pom', '.jar', '-sources.jar', '-javadoc.jar', '.module'):
                with self.subTest(module=module, suffix=suffix):
                    path = self.selected(module, suffix)
                    original = path.read_bytes()
                    path.unlink()
                    try:
                        self.reject('ARTIFACT_MISSING')
                    finally:
                        path.write_bytes(original)

    def test_pom_coordinates_and_internal_versions_must_match(self):
        path = self.selected('dialogue-json', '.pom')
        original = path.read_bytes()
        ns = '{http://maven.apache.org/POM/4.0.0}'
        for xpath, value, code in ((ns+'groupId', 'foreign.group', 'POM_COORDINATES'),
                                   (ns+'artifactId', 'dialogue-core', 'POM_COORDINATES'),
                                   (ns+'version', '9.9.9', 'POM_VERSION'),
                                   (ns+'dependencies/'+ns+'dependency/'+ns+'version', '9.9.9', 'DEPENDENCY_VERSION')):
            with self.subTest(xpath=xpath):
                tree = ET.fromstring(original)
                if 'dependencies' in xpath:
                    dependency = next(d for d in tree.findall(ns+'dependencies/'+ns+'dependency')
                                      if d.findtext(ns+'groupId') == 'gg.grounds')
                    dependency.find(ns+'version').text = value
                else:
                    tree.find(xpath).text = value
                path.write_bytes(ET.tostring(tree))
                self.reject(code)
        path.write_bytes(original)

    def test_metadata_component_must_match_pom(self):
        for key, value in (('group', 'foreign.group'), ('module', 'dialogue-json'), ('version', '9.9.9')):
            with self.subTest(key=key):
                self.mutate_metadata(lambda m: m['component'].__setitem__(key, value))
                self.reject('MODULE_COORDINATES')
                self.mutate_metadata(lambda m: m['component'].__setitem__(key, {'group':'gg.grounds', 'module':'dialogue-core', 'version':'0.1.0-SNAPSHOT'}[key]))

    def test_metadata_internal_dependency_version_must_match(self):
        def change(metadata):
            dependency = next(d for d in metadata['variants'][0]['dependencies'] if d['group'] == 'gg.grounds')
            dependency['version']['requires'] = '9.9.9'
        self.mutate_metadata(change, 'dialogue-json')
        self.reject('DEPENDENCY_VERSION')

    def test_jar_modified_after_metadata_generation_is_rejected(self):
        jar = next(p for p in self.selected('dialogue-core', '.module').parent.glob('*.jar')
                   if not p.name.endswith(('-sources.jar', '-javadoc.jar')))
        payload = bytearray(jar.read_bytes()); payload[-1] ^= 1; jar.write_bytes(payload)
        self.reject('MODULE_FILE_HASH')

    def test_metadata_rejects_nonportable_references(self):
        for reference in ('https://foreign.invalid/a.jar', '/tmp/a.jar', '../a.jar',
                          'nested/../../a.jar', 'file:a.jar', 'C:\\a.jar',
                          '%2e%2e/a.jar', 'a.jar?download=1', 'a.jar#part', '//foreign/a.jar',
                          './a.jar', 'a\\b.jar', 'a\x00.jar'):
            with self.subTest(reference=repr(reference)):
                self.mutate_metadata(lambda m: m['variants'][0]['files'][0].__setitem__('url', reference))
                self.reject('MODULE_FILE_PATH')

    def test_metadata_requires_all_variants_and_their_files(self):
        original = self.selected('dialogue-core', '.module').read_bytes()
        mutations = (lambda m: m.__setitem__('variants', []),
                     lambda m: m['variants'].pop(),
                     lambda m: m['variants'][0].__setitem__('files', []),
                     lambda m: m['variants'][0].__setitem__('available-at', {'url': 'https://foreign.invalid/m.module'}))
        for change in mutations:
            self.selected('dialogue-core', '.module').write_bytes(original)
            self.mutate_metadata(change)
            self.reject('MODULE_VARIANTS')

    def test_metadata_sizes_and_each_recorded_hash_are_checked(self):
        original = self.selected('dialogue-core', '.module').read_bytes()
        for key, value, code in (('size', -1, 'MODULE_FILE_SIZE'), ('size', True, 'MODULE_FILE_SIZE'),
                                 ('sha256', '0'*64, 'MODULE_FILE_HASH'), ('sha512', '0'*128, 'MODULE_FILE_HASH'),
                                 ('sha1', '0'*40, 'MODULE_FILE_HASH'), ('md5', '0'*32, 'MODULE_FILE_HASH')):
            with self.subTest(key=key, value=value):
                self.selected('dialogue-core', '.module').write_bytes(original)
                self.mutate_metadata(lambda m: m['variants'][0]['files'][0].__setitem__(key, value))
                self.reject(code)

    def test_malformed_metadata_is_a_clean_gate_failure(self):
        path = self.selected('dialogue-core', '.module')
        for payload in ('{', '[]', '{"formatVersion":"1.1","component":null}', '{"formatVersion":"1.1","component":{}}'):
            with self.subTest(payload=payload):
                path.write_text(payload)
                result = self.run_gate()
                self.assertNotEqual(0, result.returncode)
                self.assertNotIn('Traceback', result.stderr)

    def test_all_three_jar_kinds_check_archive_integrity_beyond_metadata_hashes(self):
        for suffix in ('.jar', '-sources.jar', '-javadoc.jar'):
            path = self.selected('dialogue-core', suffix)
            original = path.read_bytes()
            original_metadata = self.selected('dialogue-core', '.module').read_bytes()
            # Keep ZIP structure and the publication hashes valid, but invalidate
            # one member's CRC in the central directory of the real archive.
            damaged = bytearray(original)
            offset = damaged.index(b'PK\x01\x02')
            damaged[offset + 16] ^= 1
            deflate_damaged = bytearray(original)
            with zipfile.ZipFile(path) as archive:
                member = next(info for info in archive.infolist() if info.compress_type == zipfile.ZIP_DEFLATED and info.file_size > 0)
                name_length, extra_length = struct.unpack_from('<HH', original, member.header_offset + 26)
                data_start = member.header_offset + 30 + name_length + extra_length
                deflate_damaged[data_start] = 7  # Reserved DEFLATE block type.
            for payload in (b'not a zip archive', bytes(damaged), bytes(deflate_damaged)):
                with self.subTest(suffix=suffix, valid_zip_header=payload.startswith(b'PK')):
                    path.write_bytes(payload)
                    def change(metadata):
                        for variant in metadata['variants']:
                            file = variant['files'][0]
                            if file['name'] != 'dialogue-core-0.1.0-SNAPSHOT' + suffix:
                                continue
                            file['size'] = len(payload)
                            for algorithm in ('md5', 'sha1', 'sha256', 'sha512'):
                                file[algorithm] = hashlib.new(algorithm, payload).hexdigest()
                    self.mutate_metadata(change)
                    self.reject('ARCHIVE_INVALID')
            path.write_bytes(original)
            self.selected('dialogue-core', '.module').write_bytes(original_metadata)


    def refresh_archive_metadata(self, path, suffix):
        payload = path.read_bytes()
        def change(metadata):
            for variant in metadata['variants']:
                record = variant['files'][0]
                if record['name'] != 'dialogue-core-0.1.0-SNAPSHOT' + suffix:
                    continue
                record['size'] = len(payload)
                for algorithm in ('md5', 'sha1', 'sha256', 'sha512'):
                    record[algorithm] = hashlib.new(algorithm, payload).hexdigest()
        self.mutate_metadata(change)

    def test_variant_attributes_must_describe_resolvable_variant_kinds(self):
        path = self.selected('dialogue-core', '.module')
        original = path.read_bytes()
        mutations = (
            lambda m: m['variants'][0].__setitem__('attributes', []),
            lambda m: m['variants'][0].pop('attributes'),
            lambda m: m['variants'][0]['attributes'].__setitem__('org.gradle.usage', 'java-runtime'),
            lambda m: m['variants'][1]['attributes'].__setitem__('org.gradle.usage', 'java-api'),
            lambda m: m['variants'][2]['attributes'].__setitem__('org.gradle.docstype', 'javadoc'),
            lambda m: m['variants'][3]['attributes'].__setitem__('org.gradle.docstype', 'sources'),
            lambda m: m['variants'][0]['attributes'].__setitem__('org.gradle.category', 'documentation'),
            lambda m: m['variants'][0]['attributes'].__setitem__('org.gradle.libraryelements', 'classes'),
            lambda m: m['variants'][0]['attributes'].__setitem__('org.gradle.jvm.version', 17),
            lambda m: m['variants'][0]['attributes'].__setitem__('org.jetbrains.kotlin.platform.type', 'js'),
        )
        for index, change in enumerate(mutations):
            with self.subTest(mutation=index):
                path.write_bytes(original)
                self.mutate_metadata(change)
                self.reject('MODULE_VARIANT_ATTRIBUTES')

    def test_api_variant_requires_compile_scoped_pom_edges(self):
        def change(metadata):
            dependencies = metadata['variants'][0]['dependencies']
            dependencies[:] = [d for d in dependencies if d['module'] != 'dialogue-core']
        self.mutate_metadata(change, 'dialogue-json')
        self.reject('MODULE_DEPENDENCIES')

    def test_constraint_requires_its_own_version_even_when_dependency_is_pinned(self):
        def change(metadata):
            variant = metadata['variants'][0]
            kotlin = next(d for d in variant['dependencies'] if d['module'] == 'kotlin-stdlib')
            self.assertNotIn('version', kotlin)  # Genuine Gradle output is versionless here.
            constraint = next(d for d in variant['dependencyConstraints'] if d['module'] == 'kotlin-stdlib')
            kotlin['version'] = constraint.pop('version')
        self.mutate_metadata(change)
        self.reject('DEPENDENCY_VERSION')

    def test_duplicate_members_cannot_hide_bad_crc_in_any_jar_kind(self):
        for suffix in ('.jar', '-sources.jar', '-javadoc.jar'):
            with self.subTest(suffix=suffix):
                path = self.selected('dialogue-core', suffix)
                original = path.read_bytes()
                metadata = self.selected('dialogue-core', '.module')
                original_metadata = metadata.read_bytes()
                with zipfile.ZipFile(path) as archive:
                    manifest = archive.read('META-INF/MANIFEST.MF')
                with warnings.catch_warnings():
                    warnings.simplefilter('ignore', UserWarning)
                    with zipfile.ZipFile(path, 'a') as archive:
                        archive.writestr('META-INF/MANIFEST.MF', manifest)
                payload = bytearray(path.read_bytes())
                offset = 0
                while True:
                    offset = payload.index(b'PK\x01\x02', offset)
                    name_length = struct.unpack_from('<H', payload, offset + 28)[0]
                    if payload[offset + 46:offset + 46 + name_length] == b'META-INF/MANIFEST.MF':
                        payload[offset + 16] ^= 1
                        break
                    offset += 4
                path.write_bytes(payload)
                # Prove the known Python testzip-by-name trap independently.
                with zipfile.ZipFile(path) as archive:
                    self.assertIsNone(archive.testzip())
                    first = next(info for info in archive.infolist() if info.filename == 'META-INF/MANIFEST.MF')
                    with self.assertRaises(zipfile.BadZipFile):
                        archive.read(first)
                self.refresh_archive_metadata(path, suffix)
                self.reject('ARCHIVE_INVALID')
                path.write_bytes(original)
                metadata.write_bytes(original_metadata)

    def test_binary_license_crc_is_checked_even_with_matching_metadata_hashes(self):
        path = self.selected('dialogue-core', '.jar')
        payload = bytearray(path.read_bytes())
        offset = 0
        while True:
            offset = payload.index(b'PK\x01\x02', offset)
            name_length = struct.unpack_from('<H', payload, offset + 28)[0]
            if payload[offset + 46:offset + 46 + name_length] == b'META-INF/LICENSE':
                payload[offset + 16] ^= 1
                break
            offset += 4
        path.write_bytes(payload)
        self.refresh_archive_metadata(path, '.jar')
        self.reject('ARCHIVE_INVALID')


    def set_core_kotlin_pom_versions(self, direct, managed=None):
        path = self.selected('dialogue-core', '.pom')
        tree = ET.parse(path)
        ns = '{http://maven.apache.org/POM/4.0.0}'
        dependency = tree.getroot().find(ns+'dependencies/'+ns+'dependency')
        self.assertEqual('kotlin-stdlib', dependency.findtext(ns+'artifactId'))
        version = dependency.find(ns+'version')
        if version is None:
            version = ET.SubElement(dependency, ns+'version')
        version.text = direct
        if managed is not None:
            constraint = tree.getroot().find(ns+'dependencyManagement/'+ns+'dependencies/'+ns+'dependency')
            self.assertEqual('kotlin-stdlib', constraint.findtext(ns+'artifactId'))
            constraint.find(ns+'version').text = managed
        tree.write(path)

    def test_direct_pom_override_must_match_versionless_gradle_constraint(self):
        metadata = json.loads(self.selected('dialogue-core', '.module').read_text())
        kotlin = next(d for d in metadata['variants'][0]['dependencies'] if d['module'] == 'kotlin-stdlib')
        self.assertNotIn('version', kotlin)
        self.set_core_kotlin_pom_versions('9.9.9')
        self.reject('DEPENDENCY_VERSION')

    def test_explicit_gradle_dependency_cannot_disagree_with_managed_constraint(self):
        pom = self.selected('dialogue-core', '.pom')
        module = self.selected('dialogue-core', '.module')
        original_pom, original_module = pom.read_bytes(), module.read_bytes()
        for direct, managed in (('9.9.9', '2.4.0'), ('2.4.0', '9.9.9')):
            with self.subTest(direct=direct, managed=managed):
                pom.write_bytes(original_pom); module.write_bytes(original_module)
                self.set_core_kotlin_pom_versions(direct, managed)
                def change(metadata):
                    for variant in metadata['variants']:
                        for dependency in variant.get('dependencies', []):
                            if dependency['module'] == 'kotlin-stdlib':
                                dependency['version'] = {'requires': direct}
                        for constraint in variant.get('dependencyConstraints', []):
                            if constraint['module'] == 'kotlin-stdlib':
                                constraint['version'] = {'requires': managed}
                self.mutate_metadata(change)
                self.reject('DEPENDENCY_VERSION')

    def test_versionless_gradle_dependency_accepts_matching_direct_and_managed_pom_versions(self):
        ns = '{http://maven.apache.org/POM/4.0.0}'
        pom = ET.parse(self.selected('dialogue-core', '.pom')).getroot()
        pin = pom.find(ns+'dependencyManagement/'+ns+'dependencies/'+ns+'dependency').findtext(ns+'version')
        self.set_core_kotlin_pom_versions(pin)
        metadata = json.loads(self.selected('dialogue-core', '.module').read_text())
        kotlin = next(d for d in metadata['variants'][0]['dependencies'] if d['module'] == 'kotlin-stdlib')
        self.assertNotIn('version', kotlin)
        result = self.run_gate()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('PUBLIC_ARTIFACTS_OK', result.stdout)


class CompiledExposureBoundaryTest(unittest.TestCase):
    INTERNAL = ('gg.grounds.dialogue.json.internal.Reader',
                'gg.grounds.dialogue.json.internal.nested.Reader')
    PUBLIC = ('gg.grounds.dialogue.json.api.Reader',
              'gg.grounds.dialogue.json.internals.Reader',
              'gg.grounds.dialogue.json.internalized.Reader',
              'gg.grounds.dialogue.json.api.internalReader',
              'gg.grounds.dialogue.json.api.internal')

    @classmethod
    def setUpClass(cls):
        temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temporary.cleanup)
        directory = pathlib.Path(temporary.name)
        cls.classes = directory / 'classes'
        cls.classes.mkdir()
        cls.jdk = pathlib.Path(os.environ['JAVA_HOME']) / 'bin'
        sources = []
        for owner in ('com.google.gson.JsonElement', *cls.INTERNAL, *cls.PUBLIC):
            package, name = owner.rsplit('.', 1)
            source = directory / 'sources' / (owner.replace('.', '/') + '.java')
            source.parent.mkdir(parents=True, exist_ok=True)
            body = '' if owner == 'com.google.gson.JsonElement' else (
                'public com.google.gson.JsonElement internalValue() { return null; }')
            source.write_text('package ' + package + '; public class ' + name +
                              ' { ' + body + ' }')
            sources.append(str(source))
        result = subprocess.run([str(cls.jdk / 'javac'), '--release', '25', '-d',
                                 str(cls.classes), *sources], capture_output=True, text=True)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def inspect(self, owner):
        result = subprocess.run([str(self.jdk / 'javap'), '-protected', '-v',
                                 '-classpath', str(self.classes), owner],
                                capture_output=True, text=True)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('public com.google.gson.JsonElement internalValue();', result.stdout)
        return list(public_api_lines(result.stdout))

    def test_exact_internal_package_segments_are_not_public_exposure(self):
        for owner in self.INTERNAL:
            with self.subTest(owner=owner):
                self.assertEqual([], self.inspect(owner))

    def test_public_and_near_name_owners_keep_their_gson_signatures(self):
        for owner in self.PUBLIC:
            with self.subTest(owner=owner):
                self.assertIn('public com.google.gson.JsonElement internalValue();',
                              '\n'.join(self.inspect(owner)))

    def test_compiled_public_and_near_name_gson_leaks_are_rejected(self):
        for owner in self.PUBLIC:
            with self.subTest(owner=owner), tempfile.TemporaryDirectory() as temporary:
                repository = pathlib.Path(temporary) / 'maven'
                copy_current_publications(repository)
                directory = repository / 'gg/grounds/dialogue-json/0.1.0-SNAPSHOT'
                jar = artifact(directory, 'dialogue-json', '0.1.0-SNAPSHOT', 'jar')
                member = owner.replace('.', '/') + '.class'
                with zipfile.ZipFile(jar, 'a') as archive:
                    archive.write(self.classes / member, member)
                payload = jar.read_bytes()
                path = artifact(directory, 'dialogue-json', '0.1.0-SNAPSHOT', 'module')
                metadata = json.loads(path.read_text())
                for variant in metadata['variants']:
                    if variant['name'] in ('apiElements', 'runtimeElements'):
                        record = variant['files'][0]
                        record['size'] = len(payload)
                        for algorithm in ('md5', 'sha1', 'sha256', 'sha512'):
                            record[algorithm] = hashlib.new(algorithm, payload).hexdigest()
                path.write_text(json.dumps(metadata))
                result = subprocess.run([sys.executable, str(TOOL), '--repository',
                                         str(repository)], cwd=ROOT,
                                        capture_output=True, text=True)
                self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
                self.assertIn('EXPOSED_PUBLIC_TYPE: dialogue-json: com.google.gson',
                              result.stdout + result.stderr)
                self.assertNotIn('Traceback', result.stderr)


if __name__ == '__main__':
    unittest.main()
