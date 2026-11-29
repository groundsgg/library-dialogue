"""Check actual documentation archives rather than configuration alone."""
from pathlib import Path
import tempfile
import unittest
import zipfile
import check_dialogue_boundary as boundary


class BoundaryDocumentationTests(unittest.TestCase):
    def check(self, entries, module='dialogue-core'):
        with tempfile.TemporaryDirectory() as directory:
            jar = Path(directory) / 'javadoc.jar'
            with zipfile.ZipFile(jar, 'w') as archive:
                for name, content in entries.items():
                    archive.writestr(name, content)
            boundary.documentation(jar, module)

    def test_public_marker_is_required_and_implementation_pages_and_indexes_are_rejected(self):
        marker = {'gg/grounds/dialogue/core/InternalDialogueApi.html': 'public annotation'}
        self.check(marker)
        for extra in ({'gg/grounds/dialogue/core/internal/OwnedScope.html': 'hidden'},
                      {'index-files/index-1.html': 'empty', 'search-index.js': 'SerialCommandQueue'}):
            with self.assertRaisesRegex(ValueError, 'DOKKA_IMPLEMENTATION_'):
                self.check(marker | extra)
        with self.assertRaisesRegex(ValueError, 'DOKKA_SUPPORTED_PAGE_MISSING'):
            self.check({})

    def test_native_supported_constructor_override_and_spi_remain_visible(self):
        prefix = 'gg/grounds/dialogue/minestom/'
        pages = {prefix + 'MinestomConnectionScope.html': 'public',
                 prefix + 'input/DialogueInputSource.html': 'public',
                 prefix + 'input/PrivateInteractionCatcher.html': 'public',
                 prefix + 'render/NpcDialogueSurface.html': 'MinestomConnectionScope',
                 prefix + 'MinestomDialogueHost.html': 'public',
                 prefix + 'asset/MinecraftFontMetrics.html': 'lineHeight'}
        self.check(pages, 'dialogue-minestom')
        with self.assertRaisesRegex(ValueError, 'DOKKA_INTERNAL_CONSTRUCTOR'):
            self.check(pages | {prefix + 'render/NpcDialogueSurface.html':
                               'MinestomConnectionScope SpawnOperation'}, 'dialogue-minestom')
        with self.assertRaisesRegex(ValueError, 'DOKKA_PUBLIC_OVERRIDE_MISSING'):
            self.check(pages | {prefix + 'asset/MinecraftFontMetrics.html': ''}, 'dialogue-minestom')


class BoundaryContractDispatchTests(unittest.TestCase):
    def test_explicit_contract_and_directory_baselines_reach_the_checker_and_default_stays_unchanged(self):
        import json
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            repository = root / 'repository'
            version = '2.0.0'
            for module in boundary.MODULES:
                folder = repository / 'gg/grounds' / module / version
                folder.mkdir(parents=True)
                (folder / f'{module}-{version}.jar').write_bytes(b'route-only fixture')
                with zipfile.ZipFile(folder / f'{module}-{version}-javadoc.jar', 'w') as archive:
                    if module == 'dialogue-core':
                        archive.writestr('gg/grounds/dialogue/core/InternalDialogueApi.html', 'public')
                    if module == 'dialogue-minestom':
                        for page, text in {
                            'MinestomConnectionScope.html': 'public',
                            'input/DialogueInputSource.html': 'public',
                            'input/PrivateInteractionCatcher.html': 'public',
                            'render/NpcDialogueSurface.html': 'MinestomConnectionScope',
                            'MinestomDialogueHost.html': 'public',
                            'asset/MinecraftFontMetrics.html': 'lineHeight',
                        }.items():
                            archive.writestr('gg/grounds/dialogue/minestom/' + page, text)
            gradle = root / 'gradlew'
            gradle.write_text('#!/usr/bin/env python3\nimport json,sys\nfrom pathlib import Path\n'
                              'Path("arguments.json").write_text(json.dumps(sys.argv))\n')
            gradle.chmod(0o755)
            baseline = root / 'baseline'
            baseline.mkdir()
            contract = baseline / 'supported-source.json'
            contract.write_text('{}')
            with patch.object(boundary, 'ROOT', root):
                for explicit in (None, contract, baseline):
                    boundary.verify(repository, version, root / 'evidence', baseline=explicit)
                    command = json.loads((root / 'arguments.json').read_text())
                    arguments = command[-1].split('\x1f')
                    if explicit is None:
                        self.assertNotIn('--compare-contract', arguments)
                    else:
                        at = arguments.index('--compare-contract')
                        self.assertEqual(['--compare-contract', 'all', str(contract)], arguments[at:at + 3])
                    self.assertIn('--audit', arguments)
                with self.assertRaisesRegex(ValueError, 'CONTRACT_BASELINE_MISSING'):
                    boundary.verify(repository, version, root / 'evidence', baseline=root / 'missing.json')
