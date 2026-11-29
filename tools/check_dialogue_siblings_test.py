"""Behavioral tests for the independent sibling helper and runtime-origin guard."""
from pathlib import Path
import importlib.util
import gzip
import hashlib
import io
import tarfile
import os
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[1]
OWNER = 'gg/grounds/dialogue/core/internal/SerialCommandQueue'


class SiblingGuardTests(unittest.TestCase):
    def tool(self):
        path = ROOT / 'tools/check_dialogue_siblings.py'
        self.assertTrue(path.is_file(), 'Sibling helper and origin verifier is missing')
        spec = importlib.util.spec_from_file_location('sibling_guard', path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module

    def jar(self, folder, method):
        source = folder / 'SerialCommandQueue.java'
        source.write_text('package gg.grounds.dialogue.core.internal;\n'
                          'public class SerialCommandQueue { ' + method + ' }\n')
        classes = folder / 'classes'
        classes.mkdir()
        subprocess.run([str(Path(os.environ['JAVA_HOME']) / 'bin/javac'),
                        '-d', str(classes), str(source)], check=True, capture_output=True)
        jar = folder / 'helper.jar'
        with zipfile.ZipFile(jar, 'w') as archive:
            for file in classes.rglob('*.class'):
                archive.write(file, file.relative_to(classes).as_posix())
        return jar

    def test_generic_shape_change_is_rejected_despite_identical_erasure(self):
        tool = self.tool()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            old = root / 'old'
            new = root / 'new'
            old.mkdir()
            new.mkdir()
            before = self.jar(old, 'public java.util.List<String> values() { return null; }')
            after = self.jar(new, 'public java.util.List<Integer> values() { return null; }')
            with self.assertRaisesRegex(ValueError, 'HELPER_CONTRACT_CHANGED.*SerialCommandQueue'):
                tool.compare_helper_class(before, after, OWNER)

    def test_static_linkage_change_is_rejected(self):
        tool = self.tool()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            old = root / 'old'
            new = root / 'new'
            old.mkdir()
            new.mkdir()
            before = self.jar(old, 'public static void execute(Runnable command) {}')
            after = self.jar(new, 'public void execute(Runnable command) {}')
            with self.assertRaisesRegex(ValueError, 'HELPER_CONTRACT_CHANGED.*SerialCommandQueue'):
                tool.compare_helper_class(before, after, OWNER)

    def test_unchanged_helper_passes_and_duplicate_runtime_owner_fails(self):
        tool = self.tool()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            old = root / 'old'
            new = root / 'new'
            old.mkdir()
            new.mkdir()
            before = self.jar(old, 'public void execute(Runnable command) {}')
            after = self.jar(new, 'public void execute(Runnable command) {}')
            tool.compare_helper_class(before, after, OWNER)
            with self.assertRaisesRegex(ValueError, 'DUPLICATE_RUNTIME_SDK_OWNER.*SerialCommandQueue'):
                tool.reject_shadows([before, after])

    def test_invalid_archive_prefix_fails_before_process_move_or_workspace_mutation(self):
        tool = self.tool()
        for prefix in ('/tmp/outside-sibling-work/', '../outside/', 'different-prefix/'):
            with self.subTest(prefix=prefix), tempfile.TemporaryDirectory() as directory:
                manifest = tool.major.load(tool.MANIFEST)
                manifest['source']['gitArchivePrefix'] = prefix
                work = Path(directory) / 'work'
                with patch.object(tool.major, 'load', return_value=manifest), \
                        patch.object(tool.subprocess, 'check_output', side_effect=AssertionError('git reached')), \
                        patch.object(tool.subprocess, 'run', side_effect=AssertionError('process reached')), \
                        patch.object(tool.shutil, 'move', side_effect=AssertionError('move reached')):
                    with self.assertRaisesRegex(ValueError, 'ARCHIVE_PREFIX_INVALID'):
                        tool.verify(Path(directory), '0.1.0-SNAPSHOT', work)
                    self.assertFalse(work.exists())
                    with self.assertRaisesRegex(ValueError, 'ARCHIVE_PREFIX_INVALID'):
                        tool.reproduce_anchor(work, manifest, Path(directory))

    def test_gzip_os255_is_normalized_without_changing_payload_or_pins(self):
        tool = self.tool()
        payload = b'reviewed source archive'
        generated = bytearray(gzip.compress(payload, compresslevel=9, mtime=0))
        generated[9] = 255
        with patch.object(tool.gzip, 'compress', return_value=bytes(generated)):
            canonical = tool.canonical_gzip(payload)
        self.assertEqual(bytes.fromhex('1f8b0800000000000203'), canonical[:10])
        self.assertEqual(bytes(generated[10:]), canonical[10:])
        self.assertEqual(payload, gzip.decompress(canonical))

    def test_missing_helper_predicate_requires_the_exact_exception_line(self):
        tool = self.tool()
        self.assertFalse(tool.missing_queue_linkage(
            'java.lang.NoClassDefFoundError: unrelated/Type\nSerialCommandQueue'))
        self.assertTrue(tool.missing_queue_linkage(
            'Exception in thread "main" java.lang.NoClassDefFoundError: '
            'gg/grounds/dialogue/core/internal/SerialCommandQueue\n'))

    def test_canonical_git_and_archive_export_encodings_are_both_required(self):
        tool = self.tool()
        canonical = b'@echo off\nrem exact reviewed wrapper\n'
        exported = canonical.replace(b'\n', b'\r\n')
        for git_bytes, export_bytes, expected in (
                (canonical, exported, None),
                (exported, exported, 'SIBLING_CANONICAL_GIT_INPUT_MISMATCH'),
                (canonical, canonical, 'SIBLING_SOURCE_BUILD_INPUT_MISMATCH')):
            with self.subTest(expected=expected), tempfile.TemporaryDirectory() as directory:
                work = Path(directory)
                content = io.BytesIO()
                with tarfile.open(fileobj=content, mode='w') as archive:
                    entry = tarfile.TarInfo('library-dialogue/gradlew.bat')
                    entry.size = len(export_bytes)
                    archive.addfile(entry, io.BytesIO(export_bytes))
                data = content.getvalue()
                manifest = {'source': {
                    'commit': 'reviewed', 'gitArchivePrefix': 'library-dialogue/',
                    'gitArchiveTarSha256': hashlib.sha256(data).hexdigest(),
                    'gzipArchiveSha256': hashlib.sha256(tool.canonical_gzip(data)).hexdigest(),
                    'canonicalGitBuildInputs': {'gradlew.bat': hashlib.sha256(canonical).hexdigest()},
                    'buildInputs': {'gradlew.bat': hashlib.sha256(exported).hexdigest()}}}
                def git(command, **kwargs):
                    return git_bytes if command[1] == 'show' else data
                with patch.object(tool.subprocess, 'check_output', side_effect=git), \
                        patch.object(tool, 'run') as build, \
                        patch.object(tool, 'select_anchor', return_value='exact-old-set'):
                    if expected:
                        with self.assertRaisesRegex(ValueError, expected):
                            tool.reproduce_anchor(work, manifest, work)
                        build.assert_not_called()
                    else:
                        self.assertEqual('exact-old-set', tool.reproduce_anchor(work, manifest, work))
                        self.assertEqual(exported, (work / 'old-source/gradlew.bat').read_bytes())
                        build.assert_called_once()


class AcceptedSiblingSelectionTests(unittest.TestCase):
    def test_untrusted_baseline_is_rejected_before_work_or_java(self):
        import check_dialogue_siblings as tool
        import inspect
        self.assertIn('baseline', inspect.signature(tool.verify).parameters)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); baseline = root / 'baseline'; baseline.mkdir()
            (baseline / 'manifest.json').write_text('{}')
            work = root / 'work'
            with patch.object(tool.subprocess, 'run', side_effect=AssertionError('Java reached')):
                with self.assertRaisesRegex(ValueError, 'UNTRUSTED'):
                    tool.verify(root, 'candidate', work, baseline=baseline)
            self.assertFalse(work.exists())

    def test_explicit_compatibility_keeps_development_dispatch(self):
        import check_dialogue_siblings as tool
        with patch.object(tool, '_verify', return_value='development') as run:
            self.assertEqual('development', tool.verify(Path('/tmp/repo'), 'candidate', Path('/tmp/work'), baseline=tool.ROOT/'compatibility'))
            run.assert_called_once_with(Path('/tmp/repo'), 'candidate', Path('/tmp/work'), None, None)
