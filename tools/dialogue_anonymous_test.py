"""Offline mechanics tests never qualify hosted release availability."""
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from urllib.request import Request

import verify_dialogue_release as verifier
import verify_consumer_origins as origins

PAGES = 'https://groundsgg.github.io/library-dialogue/maven/'

class AnonymousPolicyTests(unittest.TestCase):
    def test_exact_destination_only(self):
        self.assertEqual('anonymous', verifier.validate_source(PAGES, False))
        for bad in (PAGES[:-1], PAGES.replace('https:', 'http:'), PAGES+'?x', PAGES+'#x',
                    PAGES.replace('.io/', '.io:443/'), PAGES.replace('.io/', '.io.evil/'),
                    PAGES.replace('https://', 'https://user@'), PAGES+'../', PAGES+'%2e%2e/'):
            with self.subTest(url=bad), self.assertRaises(ValueError):
                verifier.validate_source(bad, False)

    def test_redirects_stay_inside_decoded_normalized_prefix(self):
        from dialogue_anonymous import AnonymousRedirectHandler, validate_url
        allowed = PAGES+'gg/grounds/dialogue-core/2.0.0/dialogue-core-2.0.0.jar'
        self.assertEqual(allowed, validate_url(allowed))
        handler = AnonymousRedirectHandler()
        request = Request(allowed)
        for bad in ('https://example.com/a', allowed.replace('https:', 'http:'),
                    PAGES+'%2e%2e/private', PAGES+'%252e%252e/private', PAGES+'gg/../private',
                    PAGES+'gg%2f..%2fprivate', PAGES+'gg\\private', allowed+'?token=x',
                    allowed+'#fragment', allowed.replace('.io/', '.io:443/'),
                    'https://groundsgg.github.io/library-dialogue/other/a', allowed+'\n'):
            with self.subTest(url=bad), self.assertRaises(ValueError):
                handler.redirect_request(request, None, 302, 'Found', {}, bad)
        self.assertEqual(allowed, handler.redirect_request(request, None, 302, 'Found', {}, allowed).full_url)

    def test_http_opener_has_no_ambient_auth_cookies_or_proxy(self):
        from dialogue_anonymous import anonymous_opener
        import urllib.request
        with patch.dict(os.environ, {'HTTPS_PROXY':'http://dummy:dummy@invalid', 'GITHUB_TOKEN':'DUMMY',
                                     'NETRC':'/dummy', 'SSL_CERT_FILE':'/dummy'}):
            opener = anonymous_opener()
        forbidden = (urllib.request.HTTPBasicAuthHandler, urllib.request.HTTPDigestAuthHandler,
                     urllib.request.HTTPCookieProcessor, urllib.request.ProxyBasicAuthHandler)
        self.assertFalse(any(isinstance(handler, forbidden) for handler in opener.handlers))
        self.assertFalse(any(isinstance(handler, urllib.request.ProxyHandler) for handler in opener.handlers))
        self.assertNotIn('Authorization', dict(opener.addheaders))

    def test_child_environment_rejects_injection_and_isolates_java_home(self):
        from dialogue_consumer_environment import child_environment
        with tempfile.TemporaryDirectory() as temporary:
            home=Path(temporary)/'home'
            ambient={'PATH':os.environ['PATH'], 'JAVA_HOME':os.environ.get('JAVA_HOME','/jdk'),
                     'GITHUB_TOKEN':'DUMMY','GITHUB_ACTOR':'dummy','GH_TOKEN':'DUMMY',
                     'ORG_GRADLE_PROJECT_dialogueRepository':'file:/dummy', 'GRADLE_OPTS':'-I /dummy',
                     'JAVA_OPTS':'-javaagent:/dummy','JAVA_TOOL_OPTIONS':'-javaagent:/dummy',
                     '_JAVA_OPTIONS':'-javaagent:/dummy','JDK_JAVA_OPTIONS':'-javaagent:/dummy',
                     'HTTPS_PROXY':'http://dummy:dummy@invalid','CLASSPATH':'/dummy',
                     'HOME':'/real-home', 'GRADLE_USER_HOME':'/real-gradle','PYTHONPATH':'/dummy'}
            env=child_environment(home, ambient)
            for name in ambient.keys()-{'PATH','JAVA_HOME','HOME','JAVA_TOOL_OPTIONS','GRADLE_USER_HOME'}:
                self.assertNotIn(name,env)
            self.assertEqual(str(home/'user'),env['HOME'])
            self.assertEqual(str(home/'gradle'),env['GRADLE_USER_HOME'])
            self.assertEqual('-Duser.home="'+str(home/'user')+'"',env['JAVA_TOOL_OPTIONS'])
            self.assertEqual([],list(Path(env['GRADLE_USER_HOME']).iterdir()))
            with self.assertRaisesRegex(ValueError,'CHILD_HOME_EXISTS'):child_environment(home,ambient)

    def test_copy_excludes_properties_caches_and_rejects_source_substitution(self):
        from dialogue_consumer_environment import copy_fixture, validate_fixture
        with tempfile.TemporaryDirectory() as temporary:
            source=Path(temporary)/'source';source.mkdir()
            for name in ('gradle.properties','init.gradle','secret.local'):(source/name).write_text('DUMMY')
            (source/'build.gradle.kts').write_text('repositories { mavenLocal() }')
            (source/'settings.gradle.kts').write_text('rootProject.name = "dummy"')
            target=Path(temporary)/'target';copy_fixture(source,target)
            for name in ('gradle.properties','init.gradle','secret.local'):self.assertFalse((target/name).exists())
            with self.assertRaisesRegex(ValueError,'CONSUMER_REPOSITORY_POLICY'):validate_fixture(target)
        for relative in ('fixtures/java-consumer','fixtures/kotlin-consumer','fixtures/minestom-consumer','examples/standalone-minestom'):
            validate_fixture(verifier.ROOT/relative)

    def test_merged_execution_preserves_cross_stream_order(self):
        from dialogue_consumer_environment import run_logged
        with tempfile.TemporaryDirectory() as temporary:
            result=run_logged([__import__('sys').executable,'-c',
                "import os; os.write(2,b'closed\\n'); os.write(1,b'stop\\n')"],Path(temporary)/'log',cwd=temporary)
            self.assertEqual('closed\nstop\n',result.stdout)

class AnonymousReleaseBindingTests(unittest.TestCase):
    def run_download(self, files, source='a'*40, foreign_final=False):
        import dialogue_anonymous as anonymous
        class Response(io.BytesIO):
            def geturl(self):return 'https://example.com/foreign' if foreign_final else self.url
        class Transport:
            def open(self, request, timeout):
                self_headers = dict(request.header_items())
                if any(key.lower() in ('authorization','cookie','proxy-authorization') for key in self_headers):
                    raise AssertionError('Credential attached')
                response=Response(files['maven/'+request.full_url.removeprefix(PAGES)])
                response.url=request.full_url
                return response
        with tempfile.TemporaryDirectory() as temporary,patch.object(anonymous,'anonymous_opener',return_value=Transport()):
            return anonymous.download_release('2.0.0',source,Path(temporary)/'maven')

    def test_exact_immutable_importer_manifest_and_raw_cli_checksum(self):
        from prepare_dialogue_pages_test import offline_release
        import prepare_dialogue_pages as pages
        release=offline_release();files=pages.immutable_files(release)
        manifest,cli,receipts=self.run_download(files)
        self.assertEqual(31,len(manifest['files']))
        self.assertEqual(96,len(receipts))
        self.assertTrue(all(row['requestedUrl']==row['finalUrl'] for row in receipts))
        self.assertEqual(pages.file_record(release['cliChecksum']),
                         {key:value for key,value in manifest['cliChecksum'].items() if key!='path'})
        with self.assertRaisesRegex(ValueError,'ANONYMOUS_MANIFEST_IDENTITY'):self.run_download(files,'b'*40)
        with self.assertRaisesRegex(ValueError,'ANONYMOUS_URL_POLICY'):self.run_download(files,foreign_final=True)
        primary='maven/gg/grounds/dialogue-core/2.0.0/dialogue-core-2.0.0.jar'
        with self.assertRaisesRegex(ValueError,'ANONYMOUS_PRIMARY_IDENTITY'):self.run_download({**files,primary:b'foreign'})
        cli_checksum=pages.cli_path('2.0.0')+'.sha256'
        with self.assertRaisesRegex(ValueError,'ANONYMOUS_CLI_CHECKSUM_IDENTITY'):
            self.run_download({**files,cli_checksum:files[cli_checksum].replace(b'  ',b' *')})
        for mutation,reason in (('path','ANONYMOUS_MANIFEST_IDENTITY'),('tag','RELEASE_TAG'),('inventory','ANONYMOUS_MANIFEST_IDENTITY'),('record','ANONYMOUS_MANIFEST_RECORD')):
            broken=dict(files);relative='maven/_releases/2.0.0/manifest.json';value=json.loads(files[relative])
            if mutation=='path':value['cliChecksum']['path']='maven/../../secret'
            if mutation=='tag':value['tag']='v9.0.0'
            if mutation=='inventory':value['files'].pop(primary)
            if mutation=='record':value['files'][primary]['size']=True
            broken[relative]=pages.canonical_json(value)
            with self.subTest(mutation=mutation),self.assertRaisesRegex(ValueError,reason):self.run_download(broken)

    def test_marker_requires_explicit_anonymous_mode(self):
        self.assertEqual('DIALOGUE_ANONYMOUS_REMOTE_CONSUMERS_OK',verifier.success_marker('anonymous'))
        self.assertEqual('DIALOGUE_LOCAL_CONSUMERS_OK',verifier.success_marker(False))
        with tempfile.TemporaryDirectory() as temporary:
            with self.assertRaisesRegex(ValueError,'ANONYMOUS_SOURCE_COMMIT_REQUIRED'):
                verifier.verify(PAGES,'2.0.0',None,Path(temporary)/'work',fetch_cli=True)

class ChildHomeOptionTest(unittest.TestCase):
    def test_jvm_home_is_one_quoted_option_when_work_path_contains_spaces(self):
        from dialogue_consumer_environment import child_environment
        with tempfile.TemporaryDirectory() as temporary:
            root=Path(temporary)/'anonymous home Grüße'
            env=child_environment(root, {'PATH':'/toolchain'})
            import shlex
            self.assertEqual(['-Duser.home='+str(root/'user')], shlex.split(env['JAVA_TOOL_OPTIONS']))
            if os.name!='nt':self.assertEqual('C.UTF-8',env['LC_ALL'])
            with self.assertRaisesRegex(ValueError,'CHILD_HOME_PATH'):
                child_environment(Path(temporary)/'injected" -javaagent:dummy', {'PATH':'/toolchain'})

class CanonicalManifestTypeTest(unittest.TestCase):
    def test_schema_version_requires_json_integer_one(self):
        from dialogue_anonymous import read_manifest
        from prepare_dialogue_pages import canonical_json, immutable_files
        from prepare_dialogue_pages_test import offline_release
        manifest=json.loads(immutable_files(offline_release())['maven/_releases/2.0.0/manifest.json'])
        self.assertEqual(1,read_manifest(canonical_json(manifest),'2.0.0','a'*40)['schemaVersion'])
        for invalid in (True,False,1.0,'1',None,2):
            changed={**manifest,'schemaVersion':invalid}
            with self.subTest(schemaVersion=invalid,type=type(invalid).__name__),self.assertRaisesRegex(ValueError,'ANONYMOUS_MANIFEST_IDENTITY'):
                read_manifest(canonical_json(changed),'2.0.0','a'*40)
