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
