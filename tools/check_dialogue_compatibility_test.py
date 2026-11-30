import importlib.util
import contextlib
import io
import shutil
from unittest.mock import patch
import os
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
import zipfile

TOOL = Path(__file__).with_name('check_dialogue_compatibility.py')

class CompatibilityTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def jar(self, name, method, schema=b'{}'):
        folder = self.root / name
        folder.mkdir()
        source = folder / 'Api.java'
        source.write_text('package sample; public class Api { public Api(){} '+method+' public static class Nested { public int count; } }')
        subprocess.run([str(Path(os.environ['JAVA_HOME'])/'bin/javac'), '-d', str(folder), str(source)], check=True, capture_output=True)
        jar = folder / 'sample.jar'
        with zipfile.ZipFile(jar, 'w') as z:
            for p in folder.rglob('*.class'): z.write(p, p.relative_to(folder))
            z.writestr('schemas/v1.json', schema)
        return jar

    def tool(self):
        self.assertTrue(TOOL.exists(), 'compatibility checker missing')
        spec = importlib.util.spec_from_file_location('compat', TOOL)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module

    def test_removedMemberRejectsActualJar(self):
        tool = self.tool()
        before = self.jar('before','public void keep(){}')
        after = self.jar('after','')
        with self.assertRaises(ValueError): tool.compare_api(tool.api_signature(before), tool.api_signature(after))

    def test_changedSchemaRejectsActualJar(self):
        tool = self.tool()
        before = self.jar('before', '', b'{}')
        after = self.jar('after', '', b'{"type":"object"}')
        with self.assertRaises(ValueError): tool.compare_schemas(tool.schemas(before), tool.schemas(after))

    def test_unmodifiedLegacyApiPasses(self):
        tool = self.tool()
        before = self.jar('before','public void keep(){}')
        after = self.jar('after','public void keep(){}')
        tool.compare_api(tool.api_signature(before), tool.api_signature(after))
        self.assertIn('sample.Api$Nested', tool.api_signature(before))

    def test_preserves_legacy_signatures_with_kotlin_additions(self):
        tool = self.tool()
        header = 'public final class sample.Api {\n'
        method = '  public java.lang.String value();\n    descriptor: ()Ljava/lang/String;\n'
        getter = '  public java.lang.String getValue();\n    descriptor: ()Ljava/lang/String;\n'
        before = {'sample.Api': header + method + '}\n'}
        after = {'sample.Api': header + getter + method.replace('public ', 'public final ') + '}\n'}
        tool.compare_api(before, after)
        with self.assertRaisesRegex(ValueError, 'API_COMPATIBILITY_FAILED'):
            tool.compare_api(before, {'sample.Api': header + getter + '}\n'})

    def test_requires_explicit_exception_to_lose_record_kind(self):
        tool = self.tool()
        name = 'sample.Api'
        before = {name: 'public final class sample.Api extends java.lang.Record {\n}\n'}
        after = {name: 'public final class sample.Api {\n}\n'}
        with self.assertRaisesRegex(ValueError, 'API_COMPATIBILITY_FAILED'):
            tool.compare_api(before, after)
        tool.KOTLIN_VALUE_CLASSES.add(name)
        tool.compare_api(before, after)

    def test_foreignBaselineCommitRejected(self):
        tool = self.tool()
        with self.assertRaises(ValueError): tool.validate_baseline({'commit':'wrong'})

class FrozenConsumerInputsTests(unittest.TestCase):
    def test_invalid_frozen_inputs_rejected_before_any_compile(self):
        import check_dialogue_compatibility as tool
        root = TOOL.parent.parent
        snapshot = Path('compatibility/consumers/e299b88-v1')
        cases = ('missing_manifest', 'invalid_manifest', 'wrong_source', 'wrong_target',
                 'wrong_version', 'changed_hash', 'missing_file', 'changed_source',
                 'changed_harness', 'extra_file', 'symlink')
        for case in cases:
            with self.subTest(case=case), tempfile.TemporaryDirectory() as temporary:
                mirror = Path(temporary)
                (mirror / '.evidence/compatibility-baseline-maven').mkdir(parents=True)
                (mirror / 'fixtures').symlink_to(root / 'fixtures', target_is_directory=True)
                frozen = mirror / snapshot
                shutil.copytree(root / snapshot, frozen)
                manifest = frozen / 'manifest.json'
                source = frozen / 'java-consumer/src/main/java/example/Consumer.java'
                data = json.loads(manifest.read_text())
                if case == 'missing_manifest': manifest.unlink()
                elif case == 'invalid_manifest': manifest.write_text('{')
                elif case == 'wrong_source':
                    data['source_commit'] = '0' * 40
                    manifest.write_text(json.dumps(data))
                elif case == 'wrong_target':
                    data['legacy_sdk']['commit'] = '0' * 40
                    manifest.write_text(json.dumps(data))
                elif case == 'wrong_version':
                    data['legacy_sdk']['version'] = '1.8.0'
                    manifest.write_text(json.dumps(data))
                elif case == 'changed_hash':
                    data['files']['java-consumer/src/main/java/example/Consumer.java'] = '0' * 64
                    manifest.write_text(json.dumps(data))
                elif case == 'missing_file': source.unlink()
                elif case == 'changed_source': source.write_text(source.read_text() + '\n// changed\n')
                elif case == 'changed_harness':
                    harness = frozen / 'java-consumer/build.gradle.kts'
                    harness.write_text(harness.read_text() + '\n// changed\n')
                elif case == 'extra_file': (frozen / 'java-consumer/init.gradle').write_text('unexpected')
                elif case == 'symlink':
                    outside = mirror / 'external.java'
                    source.rename(outside)
                    source.symlink_to(outside)
                with patch.object(tool, 'ROOT', mirror), patch.object(
                    tool.subprocess, 'run', side_effect=AssertionError('Gradle ran before validation')
                ):
                    with self.assertRaisesRegex(ValueError, 'FROZEN_CONSUMER_'):
                        tool.binary_consumers(mirror / 'unused-repo', 'candidate')


class BinaryConsumerTests(unittest.TestCase):
    def test_current_candidate_sources_do_not_change_historical_binary_gate(self):
        root = TOOL.parent.parent
        self.assert_current_fixture_independence(root, root / '.evidence/maven')

    def test_current_candidate_sources_work_without_legacy_cache(self):
        root = TOOL.parent.parent
        with tempfile.TemporaryDirectory(dir=root / '.evidence') as temporary:
            cold_root = Path(temporary)
            (cold_root / '.evidence').mkdir()
            (cold_root / 'gradlew').symlink_to(root / 'gradlew')
            (cold_root / '.git').symlink_to(root / '.git')
            (cold_root / 'fixtures').symlink_to(root / 'fixtures', target_is_directory=True)
            snapshot = Path('compatibility/consumers/e299b88-v1')
            shutil.copytree(root / snapshot, cold_root / snapshot)
            # A fresh CI checkout has candidate publications but no legacy Maven cache.
            self.assert_current_fixture_independence(cold_root, root / '.evidence/maven')

    def assert_current_fixture_independence(self, root, repository):
        import check_dialogue_compatibility as tool
        with tempfile.TemporaryDirectory(dir=root / '.evidence') as temporary:
            mirror = Path(temporary)
            (mirror / '.evidence').mkdir()
            legacy_cache = root / '.evidence/compatibility-baseline-maven'
            if legacy_cache.is_dir():
                (mirror / '.evidence/compatibility-baseline-maven').symlink_to(
                    legacy_cache, target_is_directory=True
                )
            (mirror / 'gradlew').symlink_to(root / 'gradlew')
            # git archive must see this mirror as a checkout root on the capture path.
            (mirror / '.git').symlink_to(root / '.git')
            # These current sources cannot compile against the archived SDK. A historical
            # binary check must still execute the separately frozen, qualified consumers.
            for language, extension in (('java', 'java'), ('kotlin', 'kt')):
                current = mirror / 'fixtures' / (language + '-consumer')
                shutil.copytree(root / 'fixtures' / (language + '-consumer'), current,
                                ignore=shutil.ignore_patterns('build', '.gradle', '.kotlin'))
                source = current / 'src/main' / language / 'example' / ('Consumer.' + extension)
                source.write_text('package example; import unavailable.future.sdk.FutureApi;')
            snapshot = Path('compatibility/consumers/e299b88-v1')
            if (root / snapshot).exists(): shutil.copytree(root / snapshot, mirror / snapshot)
            output = io.StringIO()
            with patch.object(tool, 'ROOT', mirror), contextlib.redirect_stdout(output):
                try:
                    tool.binary_consumers(repository, '0.1.0-SNAPSHOT')
                except subprocess.CalledProcessError as failure:
                    self.fail(failure.stdout + failure.stderr)
            self.assertIn('CONSUMER_OK java', output.getvalue())
            self.assertIn('CONSUMER_OK kotlin', output.getvalue())
            self.assertIn('BINARY_COMPATIBILITY_OK', output.getvalue())
    def test_precompiledConsumerRejectsChangedCandidateMethod(self):
        import sys
        sys.path.insert(0,str(TOOL.parent))
        import check_dialogue_compatibility as tool
        self.assertTrue(hasattr(tool,'binary_consumers'),'binary consumer gate missing')
        root=TOOL.parent.parent
        with tempfile.TemporaryDirectory(dir=root/'.evidence') as tmp:
            import shutil
            temp=Path(tmp);repo=temp/'maven';shutil.copytree(root/'.evidence/maven',repo)
            source=temp/'DialogueRuntime.java';source.write_text('package gg.grounds.dialogue.core.runtime; public final class DialogueRuntime {}')
            subprocess.run([tool.jdk('javac'),'-d',str(temp/'classes'),str(source)],check=True,capture_output=True)
            for jar in (repo/'gg/grounds/dialogue-core/0.1.0-SNAPSHOT').glob('*.jar'):
                if jar.name.endswith(('-sources.jar','-javadoc.jar')):continue
                changed=temp/'changed.jar'
                with zipfile.ZipFile(jar) as before,zipfile.ZipFile(changed,'w') as after:
                    for item in before.infolist():
                        after.writestr(item,(temp/'classes/gg/grounds/dialogue/core/runtime/DialogueRuntime.class').read_bytes() if item.filename=='gg/grounds/dialogue/core/runtime/DialogueRuntime.class' else before.read(item))
                shutil.copy2(changed,jar)
                for algorithm in ('sha1','sha256','sha512','md5'):
                    jar.with_name(jar.name+'.'+algorithm).write_text(hashlib.new(algorithm,jar.read_bytes()).hexdigest())
            folder=repo/'gg/grounds/dialogue-core/0.1.0-SNAPSHOT'
            representative=next(p for p in folder.glob('*.jar') if not p.name.endswith(('-sources.jar','-javadoc.jar')))
            for metadata in folder.glob('*.module'):
                data=json.loads(metadata.read_text())
                for variant in data['variants']:
                    for file in variant.get('files',[]):
                        if file['name']=='dialogue-core-0.1.0-SNAPSHOT.jar':
                            file['size']=representative.stat().st_size
                            for algorithm in ('sha1','sha256','sha512','md5'):file[algorithm]=hashlib.new(algorithm,representative.read_bytes()).hexdigest()
                metadata.write_text(json.dumps(data))
                for algorithm in ('sha1','sha256','sha512','md5'):metadata.with_name(metadata.name+'.'+algorithm).write_text(hashlib.new(algorithm,metadata.read_bytes()).hexdigest())
            with self.assertRaises(subprocess.CalledProcessError) as failure:tool.binary_consumers(repo,'0.1.0-SNAPSHOT')
            self.assertIn('NoSuchMethodError',failure.exception.stdout+failure.exception.stderr)

class ToolingBaselineTests(unittest.TestCase):
    def test_toolingApiIsActuallyCompared(self):
        import sys
        sys.path.insert(0,str(TOOL.parent))
        import check_dialogue_compatibility as tool
        with tempfile.TemporaryDirectory() as temporary:
            root=Path(temporary);baseline=root/'baseline';(baseline/'api').mkdir(parents=True);repo=root/'repo';hashes={}
            for module in tool.MODULES+('dialogue-testkit','dialogue-cli'):
                folder=repo/'gg/grounds'/module/'1.0.0';folder.mkdir(parents=True)
                with zipfile.ZipFile(folder/(module+'-1.0.0.jar'),'w') as z:z.writestr('marker','empty controlled JAR')
                api=baseline/'api'/(module+'.txt');api.write_text('{}\n');hashes[module]=hashlib.sha256(api.read_bytes()).hexdigest()
            data={'commit':tool.COMMIT,'java':25,'version':tool.BASE_VERSION,'api':{m:hashes[m] for m in tool.MODULES},'schemas':{}}
            (baseline/'baseline.json').write_text(json.dumps(data))
            altered=baseline/'api/dialogue-testkit.txt';altered.write_text(json.dumps({'sample.Missing':'public class sample.Missing {}'}));hashes['dialogue-testkit']=hashlib.sha256(altered.read_bytes()).hexdigest()
            (baseline/'tooling-baseline.json').write_text(json.dumps({'java':25,'api':{m:hashes[m] for m in ('dialogue-testkit','dialogue-cli')}}))
            with self.assertRaisesRegex(ValueError,'API_COMPATIBILITY_FAILED'):tool.check(repo,'1.0.0',baseline)

class ReviewedCompatibilityRegressions(unittest.TestCase):
    def test_removedSealedContractRejectsActualJar(self):
        import check_dialogue_compatibility as tool
        with tempfile.TemporaryDirectory() as temporary:
            root=Path(temporary);signatures=[]
            for name,sealed in [('sealed',True),('open',False)]:
                folder=root/name;folder.mkdir();source=folder/'Api.java'
                source.write_text('package sample; public '+('sealed ' if sealed else '')+'interface Api '+('permits Impl ' if sealed else '')+'{} final class Impl implements Api {}')
                subprocess.run([tool.jdk('javac'),'-d',str(folder),str(source)],check=True,capture_output=True)
                jar=folder/'api.jar'
                with zipfile.ZipFile(jar,'w') as z:
                    for cls in folder.rglob('*.class'):z.write(cls,cls.relative_to(folder))
                signatures.append(tool.api_signature(jar))
            with self.assertRaisesRegex(ValueError,'API_COMPATIBILITY_FAILED'):tool.compare_api(*signatures)
    def test_missingToolingManifestCannotDisableGate(self):
        import check_dialogue_compatibility as tool
        import shutil
        root=TOOL.parent.parent
        with tempfile.TemporaryDirectory() as temporary:
            baseline=Path(temporary)/'baseline';shutil.copytree(root/'compatibility',baseline);(baseline/'tooling-baseline.json').unlink()
            with self.assertRaisesRegex(ValueError,'TOOLING_BASELINE_MISSING'):tool.check(root/'.evidence/maven','0.1.0-SNAPSHOT',baseline)


class CommittedReleaseReferenceTests(unittest.TestCase):
    def test_accepted_archive_uses_the_reviewed_source_and_complete_payload(self):
        import check_dialogue_compatibility as tool
        archive = tool.ROOT / 'compatibility/releases/2.0.0'
        digest = '81c795f84798bb2ea299793b279203f7c542620324a50dd5ab261651af3e6e84'
        source = {'commit': '4aef4d45468dade10f5a7d1406118c20f696f09e',
                  'tree': '25a725ecb34001acfd5580b0801b795466293c69',
                  'archiveSha256': '3645ad3c863a896fc979783262c1d2c50be0c8e0fed6a9601a66a1e5199ff3d9'}
        self.assertEqual(source, tool.TRUSTED_RELEASE_REFERENCES.get(digest))
        reference = tool.load_release_reference(archive)
        self.assertEqual(digest, hashlib.sha256((archive / 'manifest.json').read_bytes()).hexdigest())
        self.assertEqual(source, reference.manifest['source'])
        self.assertEqual('accepted-release-api-baseline', reference.manifest['role'])
        self.assertEqual('isolated-final-source-qualification-not-downloaded-release', reference.manifest['origin'])
        self.assertEqual(85, len(reference.manifest['files']))
        self.assertEqual(reference.manifest['files'], {
            name: hashlib.sha256(data).hexdigest() for name, data in reference.contents.items()
            if name != 'manifest.json'})

    def test_review_or_edited_committed_manifest_cannot_self_promote(self):
        import check_dialogue_compatibility as tool
        manifest = json.loads((tool.ROOT / 'compatibility/releases/2.0.0/manifest.json').read_text())
        for field, value in [('role', tool.REVIEW_ROLE), ('origin', 'downloaded-release')]:
            with self.subTest(field=field), tempfile.TemporaryDirectory() as directory:
                edited = dict(manifest, **{field: value})
                (Path(directory) / 'manifest.json').write_text(json.dumps(edited, sort_keys=True, indent=2) + '\n')
                with patch.object(tool.subprocess, 'run', side_effect=AssertionError('candidate reached')):
                    with self.assertRaisesRegex(ValueError, 'RELEASE_REFERENCE_UNTRUSTED'):
                        tool.load_release_reference(Path(directory))

    def test_normal_ci_explicitly_selects_all_four_accepted_routes(self):
        import re
        import shlex
        import check_dialogue_compatibility as tool
        workflow = (tool.ROOT / '.github/workflows/ci.yml').read_text()
        public = workflow.split('  public-consumers:', 1)[1].split('  personal-npc-consumer:', 1)[0]
        commands = [shlex.split(' '.join(match.split())) for match in
                    re.findall(r'run: >-\n((?:          .*\n)+)', public)]
        routes = [('check_dialogue_compatibility.py', '--check'),
                  ('check_dialogue_boundary.py', None),
                  ('check_dialogue_compatibility.py', '--binary-consumers'),
                  ('check_dialogue_siblings.py', None)]
        for script, operation in routes:
            selected = [args for args in commands if 'tools/' + script in args
                        and (operation is None or operation in args)]
            self.assertEqual(1, len(selected), (script, operation))
            args = selected[0]
            self.assertIn('--baseline', args, script)
            self.assertEqual('compatibility/releases/2.0.0', args[args.index('--baseline') + 1])
        self.assertNotIn('tools/check_dialogue_major_candidate.py', public)


class AcceptedReleaseReferenceTests(unittest.TestCase):
    """Synthetic review archives exercise actual classfiles; none is an official API baseline."""

    def tool(self):
        import check_dialogue_compatibility as tool
        self.assertTrue(hasattr(tool, 'load_release_reference'), 'strict accepted loader is missing')
        return tool

    def test_untrusted_archive_is_rejected_before_any_process(self):
        tool = self.tool()
        with tempfile.TemporaryDirectory() as directory, patch.object(
                tool.subprocess, 'run', side_effect=AssertionError('compiler reached')):
            root = Path(directory)
            (root / 'manifest.json').write_text('{}')
            with self.assertRaisesRegex(ValueError, 'RELEASE_REFERENCE_UNTRUSTED'):
                tool.load_release_reference(root)

    def test_nonregular_manifest_is_rejected_before_read(self):
        tool = self.tool()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'manifest.json').mkdir()
            with patch.object(Path, 'read_bytes', side_effect=AssertionError('nonregular manifest read')):
                with self.assertRaisesRegex(ValueError, 'MANIFEST_FILE_INVALID'):
                    tool.load_release_reference(root)

    def test_explicit_compatibility_is_the_only_legacy_selector(self):
        tool = self.tool()
        self.assertTrue(tool.legacy_reference(None))
        self.assertTrue(tool.legacy_reference(tool.ROOT / 'compatibility'))
        self.assertFalse(tool.legacy_reference(tool.ROOT / 'missing'))
        self.assertFalse(tool.legacy_reference(tool.ROOT / 'supported-source.json'))

    def test_release_difference_policy_keeps_legacy_record_normalization_separate(self):
        import check_dialogue_major_candidate as major
        owner = 'gg.grounds.dialogue.core.runtime.DialogueStart'
        before = major.Surface({owner: 'public final class ' + owner + ' extends java.lang.Record {\n}\n'}, {})
        after = major.Surface({owner: 'public final class ' + owner + ' {\n}\n'}, {})
        self.assertEqual([], major.differences('dialogue-core', before, after))
        self.assertTrue('strict_headers' in __import__('inspect').signature(major.differences).parameters,
                        'accepted strict-header policy is missing')
        self.assertEqual('header', major.differences('dialogue-core', before, after, strict_headers=True)[0]['kind'])

    def test_v2_inventory_roundtrip_preserves_exact_punctuation_identity(self):
        tool = self.tool()
        import check_dialogue_major_candidate as major
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / 'Api.java'
            source.write_text('package sample; public class Api { public void alpha_foo() {} }')
            subprocess.run([tool.jdk('javac'), '-d', str(root), str(source)], check=True, capture_output=True)
            jar = root / 'api.jar'
            with zipfile.ZipFile(jar, 'w') as archive:
                archive.writestr('sample/Api.class', (root / 'sample/Api.class').read_bytes().replace(b'alpha_foo', b'alpha:foo'))
            value = tool.release_inventory(jar, 'dialogue-core')
            restored = tool.release_surface(json.loads(json.dumps(value)), 'dialogue-core')
            self.assertIn(('dialogue-core', 'sample.Api', 'method', 'alpha:foo', '()V'), restored.member_index)
            self.assertEqual([], major.differences('dialogue-core', restored, major.snapshot(jar)['api'], strict_headers=True))
            value['members'].pop()
            with self.assertRaises(ValueError): tool.release_surface(value, 'dialogue-core')

    def test_output_aliases_cannot_overwrite_protected_archive_files(self):
        tool = self.tool()
        for kind in ('direct', 'hardlink', 'symlink'):
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as directory:
                root = Path(directory); original = root / 'manifest.json'; original.write_bytes(b'protected')
                output = original if kind == 'direct' else root / 'result'
                if kind == 'hardlink': output.hardlink_to(original)
                if kind == 'symlink': output.symlink_to(original)
                with self.assertRaisesRegex(ValueError, 'OUTPUT_INPUT_ALIAS'):
                    tool.protect_outputs([output], [original])
                self.assertEqual(b'protected', original.read_bytes())

    def test_capture_rejects_nonempty_or_aliased_destination_without_accepting_itself(self):
        tool = self.tool()
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'review'; output.mkdir(); (output / 'keep').write_text('keep')
            before = dict(tool.TRUSTED_RELEASE_REFERENCES)
            with patch.object(tool.subprocess, 'run', side_effect=AssertionError('Gradle reached')):
                with self.assertRaisesRegex(ValueError, 'RELEASE_OUTPUT'):
                    tool.capture_release_reference('0' * 40, output, Path(directory), '2.0.0', Path(directory) / 'receipt.json')
            self.assertEqual('keep', (output / 'keep').read_text())
            self.assertEqual(before, tool.TRUSTED_RELEASE_REFERENCES)


class AcceptedArchiveTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        import check_dialogue_compatibility as tool
        cls.temporary = tempfile.TemporaryDirectory()
        cls.root = Path(cls.temporary.name)
        cls.jars = {}
        bodies = {
            'before': 'public class Api<T> implements Comparable<Api<T>> { public Api() {} public Api(int n) {} public void keep() {} public java.util.List<String> values(){ return null; } public int compareTo(Api<T> x){return 0;} }',
            'additive': 'public class Api<T> implements Comparable<Api<T>> { public Api() {} public Api(int n) {} public void keep() {} public void extra() {} public java.util.List<String> values(){ return null; } public int compareTo(Api<T> x){return 0;} }',
            'generic': 'public class Api<T> implements Comparable<Api<T>> { public Api() {} public Api(int n) {} public void keep() {} public java.util.List<Integer> values(){ return null; } public int compareTo(Api<T> x){return 0;} }',
            'removed': 'public class Api<T> {}',
            'header': 'public class Api<T extends Number> implements Comparable<Api<T>> { public Api() {} public Api(int n) {} public void keep() {} public java.util.List<String> values(){ return null; } public int compareTo(Api<T> x){return 0;} }',
        }
        for name, body in bodies.items():
            folder = cls.root / name; folder.mkdir()
            source = folder / 'Api.java'; body = body.replace('{', '{ public static class PublicNested {} protected static class ProtectedNested {} private static class PrivateNested {} ', 1)
            source.write_text('package sample; ' + body)
            second = folder / 'Second.java'; second.write_text('package sample; public class Second { public void other() {} }')
            subprocess.run([tool.jdk('javac'), '-d', str(folder), str(source), str(second)], check=True, capture_output=True)
            jar = folder / 'api.jar'
            with zipfile.ZipFile(jar, 'w') as out:
                for compiled in (folder/'sample').glob('*.class'): out.write(compiled, compiled.relative_to(folder))
                for schema in json.loads((tool.ROOT / 'compatibility/baseline.json').read_text())['schemas']:
                    with zipfile.ZipFile(tool.artifact(tool.ROOT / '.evidence/maven/gg/grounds/dialogue-json/0.1.0-SNAPSHOT', 'dialogue-json', '0.1.0-SNAPSHOT', 'jar')) as actual:
                        out.writestr(schema, actual.read(schema))
            cls.jars[name] = jar
        import check_dialogue_major_candidate as major
        cls.inventories = {module: tool.release_inventory(cls.jars['before'], module) for module in major.MODULES}

    @classmethod
    def tearDownClass(cls): cls.temporary.cleanup()

    def fixture(self, folder):
        import check_dialogue_compatibility as tool
        import check_dialogue_major_candidate as major
        archive = folder / 'reference'; archive.mkdir()
        repo = folder / 'maven'; version = '2.0.0'
        def write(name, value):
            p = archive / name; p.parent.mkdir(parents=True, exist_ok=True)
            if isinstance(value, bytes): p.write_bytes(value)
            else: p.write_text(json.dumps(value, sort_keys=True))
        source = {'commit': '1' * 40, 'tree': '2' * 40, 'archiveSha256': '3' * 64}
        modules = {}
        for module in major.MODULES:
            path = repo / 'gg/grounds' / module / version; path.mkdir(parents=True)
            jar = path / (module + '-2.0.0.jar'); shutil.copyfile(self.jars['before'], jar)
            inventory = 'jvm/' + module + '.json'; write(inventory, self.inventories[module])
            modules[module] = {'coordinate': 'gg.grounds:' + module + ':2.0.0', 'inventory': inventory,
                               'publications': {kind: {'file': module + '-2.0.0' + suffix,
                                                      'sha256': hashlib.sha256(jar.read_bytes()).hexdigest()}
                                                for kind, suffix in {'jar': '.jar', 'pom': '.pom', 'module': '.module',
                                                                     'sources': '-sources.jar', 'javadoc': '-javadoc.jar'}.items()}}
        write('supported-source.json', {'format': 1, 'policy': 'supported-kotlin-source-v1',
              'provenance': {'compilerVersion': '2.4.0', 'metadataReaderVersion': '2.4.10', 'metadataVersions': ['2.4.0'],
                             'javaVersion': '25', 'artifacts': [dict(module=m, **e['publications']['jar']) for m,e in modules.items()]},
              'declarations': [{'synthetic-review-fixture': True}]})
        classes = (self.root / 'before/sample/Api.class').read_bytes()
        consumers = {}
        for language in ('java', 'kotlin', 'native'):
            project = 'consumers/' + language
            names = sorted(project + '/' + name for name in tool.RELEASE_CONSUMER_INPUTS[language])
            for name in names: write(name, b'synthetic review source')

            write('classes/' + language + '/sample/Api.class', classes)
            consumers[language] = {'project': project, 'classes': 'classes/' + language,
                                  'classHashes': {'sample/Api.class': hashlib.sha256(classes).hexdigest()},
                                  'sourceFiles': names, 'requiredModules': sorted(tool.RELEASE_CONSUMER_ORIGINS[language]),
                                  'task': 'runFrozenNativeCompatibility' if language == 'native' else 'runBinaryCompatibility'}
        import io
        jar = io.BytesIO()
        with zipfile.ZipFile(jar, 'w') as out: out.writestr('sample/Api.class', classes)
        write('siblings/probe.jar', jar.getvalue())
        for name in tool.RELEASE_SIBLING_INPUTS: write('siblings/project/' + name, b'synthetic review probe')
        anchor = {'schemaVersion': 1, 'role': 'release-api-sibling-reference', 'targetMajor': 2,
                  'source': dict(source, gitArchivePrefix='library-dialogue/', gitArchiveTarSha256=source['archiveSha256'],
                                 gzipArchiveSha256='4'*64, buildInputs={}, canonicalGitBuildInputs={}),
                  'modules': {m: {'coordinate': modules[m]['coordinate'], 'version': '2.0.0',
                                  'sha256': modules[m]['publications']['jar']['sha256'],
                                  'pomSha256': modules[m]['publications']['pom']['sha256']}
                              for m in ('dialogue-core', 'dialogue-presentation', 'dialogue-minestom')},
                  'probeSources': {'siblings/project/' + name: hashlib.sha256(b'synthetic review probe').hexdigest() for name in tool.RELEASE_SIBLING_INPUTS},
                  'probeClasses': {'sample/Api.class': hashlib.sha256(classes).hexdigest()},
                  'probeJarSha256': hashlib.sha256(jar.getvalue()).hexdigest()}
        write('siblings/anchor.json', anchor)
        write('evidence/pass.log', b'synthetic review receipt; not final source qualification')
        runs = {}
        for name in tool.SIBLING_COMBINATIONS:
            report = 'evidence/sibling-origins/' + name + '.tsv'; write(report, b'synthetic review origins')
            runs[name] = {'origins': {'file': report, 'sha256': hashlib.sha256(b'synthetic review origins').hexdigest()}}
        write('evidence/siblings.json', {'runs': runs})
        write('qualification.json', {'format': 1, 'role': 'isolated-final-source-qualification-not-downloaded-release',
              'sourceCommit': source['commit'], 'version': '2.0.0', 'artifacts': {'modules': {m:entry['publications'] for m,entry in modules.items()}, 'cli': {'file':'dialogue-cli-2.0.0.zip','sha256':'9'*64}}, 'checks': {k: {'file': 'evidence/pass.log',
              'sha256': hashlib.sha256(b'synthetic review receipt; not final source qualification').hexdigest()} for k in tool.RELEASE_CHECKS}})
        receipt = json.loads((archive/'qualification.json').read_text())
        receipt['checks']['siblings'] = {'file': 'evidence/siblings.json', 'sha256': hashlib.sha256((archive/'evidence/siblings.json').read_bytes()).hexdigest()}
        write('qualification.json', receipt)
        manifest = {'format': 1, 'role': tool.RELEASE_ROLE, 'origin': 'isolated-final-source-qualification-not-downloaded-release', 'targetMajor': 2, 'version': '2.0.0',
                    'policy': major.CANDIDATE_POLICY, 'source': source, 'tools': {'java': 25, 'kotlin': '2.4.0', 'gradle': '9.5.1'},
                    'reference': {'manifestSha256': major.REFERENCE_SHA256,
                                  'breaksSha256': hashlib.sha256((tool.ROOT / 'compatibility/major-candidate/breaks.json').read_bytes()).hexdigest()},
                    'schemas': major.load(tool.ROOT / 'compatibility/baseline.json')['schemas'], 'modules': modules,
                    'files': {p.relative_to(archive).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest() for p in archive.rglob('*') if p.is_file()},
                    'consumers': consumers, 'siblings': {'anchor': 'siblings/anchor.json', 'probe': 'siblings/probe.jar', 'project': 'siblings/project'},
                    'qualification': 'qualification.json', 'cli': {'file': 'dialogue-cli-2.0.0.zip', 'sha256': '9'*64}}
        write('manifest.json', manifest)
        return archive, repo, manifest

    def trusted(self, archive, manifest):
        import check_dialogue_compatibility as tool
        (archive / 'manifest.json').write_text(json.dumps(manifest, sort_keys=True))
        return patch.dict(tool.TRUSTED_RELEASE_REFERENCES, {hashlib.sha256((archive/'manifest.json').read_bytes()).hexdigest(): manifest['source']})

    def test_actual_six_module_additions_pass_and_breaks_fail(self):
        import check_dialogue_compatibility as tool
        with tempfile.TemporaryDirectory() as directory:
            archive, repo, manifest = self.fixture(Path(directory))
            with self.trusted(archive, manifest):
                tool.check_release(repo, '2.0.0', archive)
                for module in manifest['modules']:
                    target = repo / 'gg/grounds' / module / '2.0.0' / (module + '-2.0.0.jar')
                    shutil.copyfile(self.jars['additive'], target)
                tool.check_release(repo, '2.0.0', archive)
                for mutation in ('generic', 'header'):
                    target = repo / 'gg/grounds/dialogue-cli/2.0.0/dialogue-cli-2.0.0.jar'
                    shutil.copyfile(self.jars[mutation], target)
                    with self.assertRaisesRegex(ValueError, 'RELEASE_API_COMPATIBILITY_FAILED'):
                        tool.check_release(repo, '2.0.0', archive)

    def test_strict_malformed_archive_cases_fail_before_candidate_work(self):
        import check_dialogue_compatibility as tool
        cases = ('role', 'extra_field', 'module', 'extra_file', 'truncated', 'class_hash', 'source_hash',
                 'contract_origin', 'schema', 'traversal', 'symlink', 'unknown_nested', 'receipt', 'duplicate',
                 'receipt_type', 'anchor_type', 'contract_type', 'compiler_mismatch')
        for case in cases:
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                archive, repo, manifest = self.fixture(Path(directory))
                if case == 'role': manifest['role'] = tool.REVIEW_ROLE
                elif case == 'extra_field': manifest['extra'] = True
                elif case == 'module': del manifest['modules']['dialogue-cli']
                elif case == 'extra_file': (archive/'extra').write_text('extra')
                elif case == 'schema': manifest['schemas'] = {}
                elif case == 'traversal': manifest['files']['../escape'] = '0'*64
                elif case == 'unknown_nested': manifest['tools']['skip'] = True
                elif case == 'compiler_mismatch': manifest['tools']['kotlin'] = '2.5.0'
                elif case == 'class_hash': manifest['consumers']['java']['classHashes']['sample/Api.class'] = '0'*64
                elif case == 'source_hash': (archive/'consumers/java/src/main/Consumer.java').write_text('changed')
                elif case == 'symlink':
                    original = archive/'classes/java/sample/Api.class'; original.rename(Path(directory)/'outside.class'); original.symlink_to(Path(directory)/'outside.class')
                else:
                    name = {'truncated': 'jvm/dialogue-cli.json', 'contract_origin': 'supported-source.json',
                            'receipt': 'qualification.json', 'duplicate': 'jvm/dialogue-cli.json',
                            'receipt_type': 'qualification.json', 'anchor_type': 'siblings/anchor.json',
                            'contract_type': 'supported-source.json'}[case]
                    p = archive/name; value = json.loads(p.read_text())
                    if case == 'truncated': value['members'].pop()
                    elif case == 'contract_origin': value['provenance']['artifacts'][0]['sha256'] = '0'*64
                    elif case == 'receipt': value['checks'] = {}
                    elif case in ('receipt_type', 'contract_type'): value['format'] = True
                    elif case == 'anchor_type': value['schemaVersion'] = True; value['targetMajor'] = 2.0
                    if case == 'duplicate': p.write_text('{"raw":{},"raw":{}}')
                    else: p.write_text(json.dumps(value))
                    manifest['files'][name] = hashlib.sha256(p.read_bytes()).hexdigest()
                with self.trusted(archive, manifest), patch.object(tool.subprocess, 'run', side_effect=AssertionError('candidate/compiler reached')):
                    with self.assertRaises(ValueError): tool.load_release_reference(archive)

    def test_archive_snapshot_remains_bound_after_input_changes(self):
        import check_dialogue_compatibility as tool
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); archive, repo, manifest = self.fixture(root)
            with self.trusted(archive, manifest): reference = tool.load_release_reference(archive)
            old = (archive/'supported-source.json').read_bytes()
            (archive/'supported-source.json').write_bytes(b'changed after validation')
            reference.copy_to(root/'private')
            self.assertEqual(old, (root/'private/supported-source.json').read_bytes())

    def test_frozen_runtime_runs_real_old_classes_and_rejects_recompilation_and_method_mutant(self):
        import check_dialogue_compatibility as tool
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); archive, repo, manifest = self.fixture(root)
            source = root / 'Consumer.java'
            source.write_text("""package example;
                public class Consumer {
                  public static void main(String[] args) throws Exception {
                    new sample.Api<>().keep();
                    var path=java.nio.file.Path.of(sample.Api.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                    var sha=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(path)));
                    System.out.println("CONSUMER_JAR dialogue-core sha256="+sha);
                    System.out.println("CONSUMER_JAR dialogue-json sha256="+sha);
                    System.out.println("CONSUMER_JAR dialogue-presentation sha256="+sha);
                  }
                }""")
            classes = root / 'compiled'
            subprocess.run([tool.jdk('javac'), '-classpath', str(self.jars['before']), '-d', str(classes), str(source)], check=True, capture_output=True)
            frozen = archive / 'classes/java'; shutil.rmtree(frozen); shutil.copytree(classes, frozen)
            spec = manifest['consumers']['java']; spec['classHashes'] = tool.class_hashes(frozen)
            project = archive / spec['project']
            build = """import java.nio.file.Path
                import java.net.URI
                plugins { application }
                repositories { }
                val repository = Path.of(URI(providers.gradleProperty("dialogueRepository").get()))
                val version = providers.gradleProperty("dialogueVersion").get()
                dependencies { implementation(files(repository.resolve("gg/grounds/dialogue-core/$version/dialogue-core-$version.jar"))) }
                tasks.register<JavaExec>("runBinaryCompatibility") {
                    mainClass.set("example.Consumer")
                    classpath = files(providers.gradleProperty("binaryClassesDir")) + configurations.runtimeClasspath.get()
                }
                """
            (project/'build.gradle.kts').write_text(build)
            (project/'settings.gradle.kts').write_text('rootProject.name="synthetic-frozen-review"')
            def reload():
                manifest['files'] = {p.relative_to(archive).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest() for p in archive.rglob('*') if p.is_file() and p.name != 'manifest.json'}
                with self.trusted(archive, manifest): return tool.load_release_reference(archive)
            reference = reload()
            try:
                tool.run_release_consumers(reference, repo, '2.0.0', languages=('java',))
            except subprocess.CalledProcessError as failure:
                self.fail(failure.stdout + failure.stderr)
            (project/'build.gradle.kts').write_text(build + '\ntasks.named("runBinaryCompatibility") { dependsOn("compileJava") }')
            recompiling = reload()
            with self.assertRaisesRegex(ValueError, 'RECOMPILED'):
                tool.run_release_consumers(recompiling, repo, '2.0.0', languages=('java',))
            target = repo/'gg/grounds/dialogue-core/2.0.0/dialogue-core-2.0.0.jar'
            shutil.copyfile(self.jars['removed'], target)
            with self.assertRaises(subprocess.CalledProcessError) as failure:
                tool.run_release_consumers(reference, repo, '2.0.0', languages=('java',))
            self.assertIn('NoSuchMethodError', failure.exception.stdout + failure.exception.stderr)

    def rehash(self, archive, manifest):
        manifest['files'] = {p.relative_to(archive).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest() for p in archive.rglob('*') if p.is_file() and p.name != 'manifest.json'}

    def test_review_missing_application_and_native_origin_policy_are_independently_rejected(self):
        import check_dialogue_compatibility as tool
        for case in ('source', 'origin'):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                archive, repo, manifest = self.fixture(Path(directory))
                if case == 'source':
                    project = manifest['consumers']['java']['project']
                    application = next(name for name in manifest['consumers']['java']['sourceFiles'] if '/src/' in name)
                    (archive/application).unlink(); manifest['consumers']['java']['sourceFiles'].remove(application)
                    code = 'CONSUMER_REQUIRED_INPUT'
                else:
                    manifest['consumers']['native']['requiredModules'] = ['dialogue-core']; code = 'CONSUMER_ORIGIN_POLICY'
                self.rehash(archive, manifest)
                with self.trusted(archive, manifest), self.assertRaisesRegex(ValueError, code): tool.load_release_reference(archive)

    def test_review_reserved_inventory_and_complete_sibling_project_are_closed(self):
        import check_dialogue_compatibility as tool
        for case in ('seventh', 'script'):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                archive, repo, manifest = self.fixture(Path(directory))
                if case == 'seventh':
                    (archive/'jvm/seventh.json').write_bytes((archive/'jvm/dialogue-core.json').read_bytes()); code = 'RESERVED_FILES'
                else:
                    build = archive/'siblings/project/build.gradle.kts'; build.write_text('plugins { java }')
                    anchor = json.loads((archive/'siblings/anchor.json').read_text())
                    anchor['probeSources'].pop('siblings/project/build.gradle.kts', None)
                    (archive/'siblings/anchor.json').write_text(json.dumps(anchor)); code = 'SIBLING_PROJECT_INVENTORY'
                self.rehash(archive, manifest)
                with self.trusted(archive, manifest), self.assertRaisesRegex(ValueError, code): tool.load_release_reference(archive)

    def test_review_whole_public_owner_truncation_is_rejected(self):
        import check_dialogue_compatibility as tool
        value = json.loads(json.dumps(tool.release_inventory(self.jars['before'], 'dialogue-core')))
        self.assertIn('sample.Second', value['classes'])
        del value['raw']['sample.Second']; del value['api']['sample.Second']
        value['members'] = [row for row in value['members'] if row['owner'] != 'sample.Second']
        with self.assertRaisesRegex(ValueError, 'OWNER_COVERAGE'): tool.release_surface(value, 'dialogue-core')

    def test_review_nested_visibility_keeps_the_existing_public_surface(self):
        import check_dialogue_compatibility as tool
        value = tool.release_inventory(self.jars['before'], 'dialogue-core')
        surface = tool.release_surface(json.loads(json.dumps(value)), 'dialogue-core')
        self.assertIn('sample.Api$PublicNested', surface)
        self.assertIn('sample.Api$ProtectedNested', surface)
        self.assertNotIn('sample.Api$PrivateNested', surface)

    def test_review_qualified_cohort_accepts_exact_publications_and_cli(self):
        import check_dialogue_compatibility as tool
        with tempfile.TemporaryDirectory() as directory:
            source, repo, cli, commit, receipt = self.capture_fixture(Path(directory))
            expected = json.loads(receipt.read_text())['artifacts']
            actual, contents = tool.snapshot_qualified_cohort(repo, cli, '2.0.0', expected)
            self.assertEqual(expected, actual); self.assertEqual(31, len(contents))
            with patch.object(tool, 'ROOT', source): self.assertTrue(tool.immutable_capture_source(commit))

    def test_review_contract_java_major_must_match_java25_manifest(self):
        import check_dialogue_compatibility as tool
        with tempfile.TemporaryDirectory() as directory:
            archive, repo, manifest = self.fixture(Path(directory))
            path = archive/'supported-source.json'; value=json.loads(path.read_text()); value['provenance']['javaVersion']='21.0.7'
            path.write_text(json.dumps(value)); self.rehash(archive, manifest)
            with self.trusted(archive, manifest), self.assertRaisesRegex(ValueError, 'JDK_PROVENANCE'): tool.load_release_reference(archive)

    def capture_fixture(self, folder):
        import check_dialogue_compatibility as tool
        archive, repo, manifest = self.fixture(folder)
        source = folder/'source'; source.mkdir()
        (source/'.gitignore').write_text('build/\n')
        (source/'marker').write_text('committed source')
        (source/'settings.gradle.kts').write_text('include("tools")')
        (source/'build.gradle.kts').write_text('// committed root build')
        (source/'tools').mkdir()
        (source/'tools/build.gradle.kts').write_text('// committed checker build')
        (source/'dialogue-cli').mkdir()
        (source/'dialogue-cli/build.gradle.kts').write_text('// committed CLI build')
        for command in (['git','init','-q'],['git','add','.'],['git','-c','user.name=Fixture','-c','user.email=fixture@example.invalid','commit','-qm','test: synthetic source']):
            subprocess.run(command,cwd=source,check=True,capture_output=True)
        commit=subprocess.check_output(['git','rev-parse','HEAD'],cwd=source,text=True).strip()
        cli=source/'dialogue-cli/build/distributions/dialogue-cli-2.0.0.zip';cli.parent.mkdir(parents=True)
        with zipfile.ZipFile(cli,'w') as out:out.writestr('version.txt','synthetic 2.0.0 review CLI')
        for module,entry in manifest['modules'].items():
            binary=repo/'gg/grounds'/module/'2.0.0'/(module+'-2.0.0.jar')
            for publication in entry['publications'].values():
                if publication['file']!=binary.name:shutil.copyfile(binary,binary.parent/publication['file'])
        receipt=json.loads((archive/'qualification.json').read_text());receipt['sourceCommit']=commit
        for record in receipt['checks'].values():
            record['file']='evidence/pass.log'; record['sha256']=hashlib.sha256((archive/'evidence/pass.log').read_bytes()).hexdigest()
        receipt['artifacts']={'modules':{m:entry['publications'] for m,entry in manifest['modules'].items()},
                              'cli':{'file':cli.name,'sha256':hashlib.sha256(cli.read_bytes()).hexdigest()}}
        q=archive/'qualification.json';q.write_text(json.dumps(receipt))
        return source,repo,cli,commit,q

    def test_review_qualified_sources_jar_or_cli_replacement_fails_before_work(self):
        import check_dialogue_compatibility as tool
        for case in ('sources','cli'):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                root=Path(directory);source,repo,cli,commit,receipt=self.capture_fixture(root)
                target=cli if case=='cli' else repo/'gg/grounds/dialogue-core/2.0.0/dialogue-core-2.0.0-sources.jar'
                with zipfile.ZipFile(target,'a') as out:out.writestr('changed-after-qualification','mutant')
                real_run=tool.subprocess.run
                def guard(command,*args,**kwargs):
                    if command[0]=='git':return real_run(command,*args,**kwargs)
                    raise AssertionError('collection child ran')
                with patch.object(tool,'ROOT',source), patch.object(tool.subprocess,'run',side_effect=guard):
                    with self.assertRaisesRegex(ValueError,'QUALIFICATION_COHORT_MISMATCH'):
                        tool.capture_release_reference(commit,root/'output',repo,'2.0.0',receipt)

    def test_review_untracked_checker_source_stops_before_child(self):
        import check_dialogue_compatibility as tool
        cases = [('tools/src/main/kotlin/Injected.kt', False),
                 ('tools/src/main/kotlin/Injected.kt', True),
                 ('tools/build.gradle', True), ('tools/settings.gradle', True),
                 ('build.gradle', True), ('settings.gradle', True),
                 ('buildSrc/build.gradle', True), ('buildSrc/settings.gradle', True),
                 ('buildSrc/libs/injected.jar', True),
                 ('tools/configuration.local', True),
                 ('tools/src/main/kotlin/__pycache__/Extra.kt', True),
                 ('tools/src/main/java/__pycache__/Extra.java', True),
                 ('tools/src/main/resources/__pycache__/manifest.json', True),
                 ('tools/src/main/resources/__pycache__/cache.pyc', True),
                 ('buildSrc/src/main/kotlin/__pycache__/Plugin.kt', True),
                 ('buildSrc/src/main/groovy/__pycache__/Plugin.groovy', True),
                 ('buildSrc/src/main/resources/__pycache__/services.txt', True),
                 ('tools/__pycache__/build.gradle', True)]
        for name, ignored in cases:
            with self.subTest(name=name,ignored=ignored), tempfile.TemporaryDirectory() as directory:
                root=Path(directory);source,repo,cli,commit,receipt=self.capture_fixture(root)
                injected=source/name;injected.parent.mkdir(parents=True,exist_ok=True);injected.write_text('uncommitted build input')
                if ignored: (source/'.git/info/exclude').write_text(name+'\n')
                real_run=tool.subprocess.run
                def guard(command,*args,**kwargs):
                    if command[0]=='git':return real_run(command,*args,**kwargs)
                    raise AssertionError('uncommitted build input reached collection child')
                with patch.object(tool,'ROOT',source),patch.object(tool.subprocess,'run',side_effect=guard):
                    with self.assertRaisesRegex(ValueError,'SOURCE_NOT_IMMUTABLE'):
                        tool.capture_release_reference(commit,root/'output',repo,'2.0.0',receipt)
                self.assertFalse((root/'output').exists())

    def test_capture_guard_preserves_generated_outputs_and_rechecks_late_build_inputs(self):
        import check_dialogue_compatibility as tool
        with tempfile.TemporaryDirectory() as directory:
            source,repo,cli,commit,receipt=self.capture_fixture(Path(directory))
            outputs=['build/classes/Generated.class', 'tools/build/generated/source/Generated.kt',
                     'tools/.gradle/state.bin', 'buildSrc/build/classes/Plugin.class',
                     'buildSrc/.gradle/state.bin', '.evidence/old-source/build.gradle',
                     '.kotlin/session.bin', 'tools/__pycache__/helper.pyc']
            (source/'.git/info/exclude').write_text('**/build/\n**/.gradle/\n.evidence/\n.kotlin/\n**/__pycache__/\n')
            for name in outputs:
                output=source/name;output.parent.mkdir(parents=True,exist_ok=True);output.write_bytes(b'generated output')
            with patch.object(tool,'ROOT',source):
                self.assertTrue(tool.immutable_capture_source(commit))
                for name in ('tools/build.gradle', 'tools/src/main/kotlin/__pycache__/Late.kt',
                             'buildSrc/src/main/resources/__pycache__/late.properties'):
                    with self.subTest(late=name):
                        override=source/name;override.parent.mkdir(parents=True,exist_ok=True);override.write_text('uncommitted late input')
                        with (source/'.git/info/exclude').open('a') as exclude:exclude.write(name+'\n')
                        self.assertFalse(tool.immutable_capture_source(commit))
                        override.unlink()
                        self.assertTrue(tool.immutable_capture_source(commit))

    def test_review_archived_origin_reports_survive_matrix_directory_deletion(self):
        import check_dialogue_compatibility as tool
        self.assertTrue(hasattr(tool,'archive_sibling_origins'),'durable sibling origin archiving is missing')
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);work=root/'matrix';work.mkdir();stage=root/'archive';stage.mkdir()
            runs={}
            for name in ('old-only','old-presentation-new-core','old-minestom-new-presentation-core'):
                path=work/(name+'-origins.tsv');path.write_text(name+'\tactual class origin\n');runs[name]={'origins':str(path)}
            receipt={'runs':runs};tool.archive_sibling_origins(work,stage,receipt)
            shutil.rmtree(work)
            contents={p.relative_to(stage).as_posix():p.read_bytes() for p in stage.rglob('*') if p.is_file()}
            tool.validate_sibling_origins(receipt,contents)
            for run in receipt['runs'].values():
                self.assertFalse(Path(run['origins']['file']).is_absolute())
                self.assertEqual(run['origins']['sha256'],hashlib.sha256(contents[run['origins']['file']]).hexdigest())
            contents[next(iter(contents))]=b'truncated'
            with self.assertRaisesRegex(ValueError,'SIBLING_ORIGIN'):tool.validate_sibling_origins(receipt,contents)


class AcceptedRuntimeDispatchTests(unittest.TestCase):
    def test_compiled_release_consumers_have_a_separate_runtime_dispatch(self):
        import check_dialogue_compatibility as tool
        self.assertTrue(hasattr(tool, 'run_release_consumers'), 'accepted frozen runtime dispatch is missing')

    def test_capture_is_a_distinct_cli_mode_and_legacy_capture_is_unchanged(self):
        import check_dialogue_compatibility as tool
        from unittest.mock import patch
        args = ['compat', '--capture-release-reference', '1'*40, '--output', '/tmp/review',
                '--repository', '/tmp/repo', '--version', '2.0.0', '--qualification', '/tmp/receipt.json']
        with patch('sys.argv', args), patch.object(tool, 'capture_release_reference') as capture:
            try: tool.main()
            except SystemExit: self.fail('review collector CLI is missing')
            capture.assert_called_once()
