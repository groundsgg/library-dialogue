import hashlib
import pathlib
import tempfile
import unittest
import verify_consumer_origins as origins

class ConsumerOriginTest(unittest.TestCase):
    def test_actual_loaded_jar_is_hashed_against_current_publish(self):
        with tempfile.TemporaryDirectory() as directory:
            path=pathlib.Path(directory)/'core.jar';path.write_bytes(b'current')
            manifest={'dialogue-core':{'sha256':hashlib.sha256(b'current').hexdigest()}}
            log='MAVEN_ORIGIN gg.grounds.dialogue.core.runtime.DialogueRuntime '+path.as_uri()
            self.assertEqual({'dialogue-core'},origins.verify_log(log,manifest))
            path.write_bytes(b'stale')
            with self.assertRaises(ValueError):origins.verify_log(log,manifest)
    def test_native_consumer_hashes_are_not_silently_skipped(self):
        expected='a'*64
        self.assertEqual({'dialogue-minestom'},origins.verify_log('CONSUMER_JAR dialogue-minestom sha256='+expected,{'dialogue-minestom':{'sha256':expected}}))
        with self.assertRaises(ValueError):origins.verify_log('CONSUMER_JAR dialogue-minestom sha256='+'b'*64,{'dialogue-minestom':{'sha256':expected}})
        with self.assertRaises(ValueError):origins.verify_log('CONSUMER_OK but no origins',{})

class CompleteConsumerOriginsTest(unittest.TestCase):
    def test_absentRequiredModuleRejectsEvenIfOtherHashesMatch(self):
        modules={'dialogue-core':{'sha256':'a'*64},'dialogue-testkit':{'sha256':'b'*64}}
        log='CONSUMER_JAR dialogue-core sha256='+'a'*64
        with self.assertRaises(ValueError):origins.verify_logs([log],modules,{'dialogue-testkit'})
    def test_aggregateRequiresEveryRequestedModule(self):
        modules={name:{'sha256':'a'*64} for name in ('dialogue-core','dialogue-testkit','dialogue-cli')}
        logs=['CONSUMER_JAR '+name+' sha256='+'a'*64 for name in modules]
        self.assertEqual(set(modules),origins.verify_logs(logs,modules,set(modules)))
    def test_sourceDirectoryRejects(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(ValueError):origins.verify_logs(['MAVEN_ORIGIN gg.grounds.dialogue.core.runtime.DialogueRuntime '+pathlib.Path(directory).as_uri()],{'dialogue-core':{'sha256':'a'*64}},{'dialogue-core'})

PAGES = 'https://groundsgg.github.io/library-dialogue/maven/'

class DownloadOriginsTests(unittest.TestCase):
    def test_only_actual_cold_exact_downloads_count(self):
        path='gg/grounds/dialogue-core/2.0.0/dialogue-core-2.0.0.jar'
        files={'maven/'+path:{'sha256':'a'*64}}
        log='Downloading '+PAGES+path+' to /cold/cache.jar\n'
        self.assertEqual({'dialogue-core'},origins.verify_download_origins(log,'2.0.0',files,{'dialogue-core'}))
        for bad in ('CONSUMER_DOWNLOAD '+PAGES+path, 'DIALOGUE_DOWNLOAD_OK '+PAGES+path,
                    log.replace('groundsgg.github.io','example.com'),log.replace('2.0.0','1.9.0'),
                    log.replace('/dialogue-core/','/dialogue-json/'),log.replace('https:','http:'),
                    'Cached resource '+PAGES+path, ''):
            with self.subTest(log=bad),self.assertRaises(ValueError):
                origins.verify_download_origins(bad,'2.0.0',files,{'dialogue-core'})

    def test_foreign_sdk_record_rejects_even_alongside_good_record(self):
        path='gg/grounds/dialogue-core/2.0.0/dialogue-core-2.0.0.jar'
        files={'maven/'+path:{'sha256':'a'*64}}
        log='Downloading '+PAGES+path+' to /cold/cache.jar\n'
        with self.assertRaises(ValueError):origins.verify_download_origins(log+log.replace(PAGES,'https://example.com/'),'2.0.0',files,{'dialogue-core'})

class MixedSchemeDownloadOriginsTest(unittest.TestCase):
    def test_mixed_valid_pages_and_non_pages_sdk_records_always_reject(self):
        path='gg/grounds/dialogue-core/2.0.0/dialogue-core-2.0.0.jar'
        files={'maven/'+path:{'sha256':'a'*64}}
        good='Downloading '+PAGES+path+' to /cold/gradle_download1bin\n'
        sources=('file:/tmp/repo/'+path, 'file:///tmp/repo/'+path,
                 'jar:file:/tmp/dialogue-core-2.0.0.jar!/', 's3://bucket/'+path,
                 '/tmp/repo/'+path, 'C:\\repo\\dialogue-core-2.0.0.jar',
                 'https://foreign.invalid/'+path, 'http://groundsgg.github.io/library-dialogue/maven/'+path,
                 'file:/tmp/repo/gg/grounds/%64ialogue-core/2.0.0/dialogue-core-2.0.0.jar')
        for source in sources:
            bad='Downloading '+source+' to /cold/gradle_download2bin\n'
            with self.subTest(source=source), self.assertRaisesRegex(ValueError,'ANONYMOUS_URL_POLICY'):
                origins.verify_download_origins(good+bad,'2.0.0',files,{'dialogue-core'})

    def test_unrelated_file_and_other_scheme_dependencies_do_not_fill_or_break_sdk_gate(self):
        path='gg/grounds/dialogue-core/2.0.0/dialogue-core-2.0.0.jar'
        files={'maven/'+path:{'sha256':'a'*64}}
        good='Downloading '+PAGES+path+' to /cold/gradle_download1bin\n'
        unrelated='Downloading file:/tmp/dependencies/annotations-13.0.jar to /cold/file.jar\nDownloading s3://cache/org/example/library.jar to /cold/other.jar\n'
        self.assertEqual({'dialogue-core'},origins.verify_download_origins(good+unrelated,'2.0.0',files,{'dialogue-core'}))
        with self.assertRaisesRegex(ValueError,'MISSING_COLD_DOWNLOAD_ORIGINS'):
            origins.verify_download_origins(unrelated,'2.0.0',files,{'dialogue-core'})
