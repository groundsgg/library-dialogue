#!/usr/bin/env python3
"""Verify supported signatures and actual Dokka publications independently of the JVM inventory."""
import argparse
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile
from verify_public_artifacts import MODULES, artifact

ROOT = Path(__file__).resolve().parents[1]
HIDDEN = ('OwnedScope', 'PendingOperation', 'SerialCommandQueue')


def documentation(jar, module):
    with zipfile.ZipFile(jar) as archive:
        names = archive.namelist()

        def resolve_page(filename):
            matches = [name for name in names if name.endswith('/' + filename)]
            if len(matches) != 1:
                raise ValueError('DOKKA_SUPPORTED_PAGE_MISSING_OR_AMBIGUOUS page=' + filename)
            return matches[0]
        for name in names:
            if name.endswith('.html') and 'internal' in name.split('/'):
                raise ValueError('DOKKA_IMPLEMENTATION_PAGE module=' + module + ' entry=' + name)
            if name.endswith(('.js', '.json')) and ('index' in name.lower() or 'search' in name.lower()):
                if any(value in archive.read(name).decode('utf-8') for value in HIDDEN):
                    raise ValueError('DOKKA_IMPLEMENTATION_INDEX module=' + module + ' entry=' + name)
        if module == 'dialogue-core':
            required = ['gg/grounds/dialogue/core/InternalDialogueApi.html']
        elif module == 'dialogue-minestom':
            required = ['gg/grounds/dialogue/minestom/MinestomConnectionScope.html',
                        'gg/grounds/dialogue/minestom/input/DialogueInputSource.html',
                        'gg/grounds/dialogue/minestom/input/PrivateInteractionCatcher.html']
            for page, forbidden in [('NpcDialogueSurface.html', 'SpawnOperation'),
                                    ('MinestomDialogueHost.html', 'RendererFactory')]:
                name = resolve_page(page)
                if forbidden in archive.read(name).decode('utf-8'):
                    raise ValueError('DOKKA_INTERNAL_CONSTRUCTOR entry=' + name)
            npc = archive.read('gg/grounds/dialogue/minestom/render/NpcDialogueSurface.html').decode()
            if 'MinestomConnectionScope' not in npc:
                raise ValueError('DOKKA_SUPPORTED_NATIVE_CONSTRUCTOR_MISSING')
            metrics = archive.read(resolve_page('MinecraftFontMetrics.html')).decode()
            if 'lineHeight' not in metrics:
                raise ValueError('DOKKA_PUBLIC_OVERRIDE_MISSING')
        else:
            required = []
        for name in required:
            if name not in names:
                raise ValueError('DOKKA_SUPPORTED_PAGE_MISSING entry=' + name)


def verify(repository, version, evidence, baseline=None, capture=None, protected=()):
    if baseline is not None and capture is not None: raise ValueError('CONTRACT_OPERATION_AMBIGUOUS')
    contract = None
    if baseline is not None:
        contract = baseline / 'supported-source.json' if baseline.is_dir() else baseline
        if not contract.is_file() or contract.is_symlink():
            raise ValueError('CONTRACT_BASELINE_MISSING path=' + str(contract))
        contract = contract.resolve()
    args = []
    inputs = list(protected) + ([contract] if contract is not None else [])
    for module in MODULES:
        directory = repository / 'gg/grounds' / module / version
        jar = artifact(directory, module, version, 'jar')
        args += ['--artifact', module, str(jar.resolve()), '--kotlin-output', module,
                 str(ROOT / module / 'build/classes/kotlin/main')]
        java = ROOT / module / 'build/classes/java/main'
        if java.is_dir():
            args += ['--java-output', module, str(java)]
        javadoc = artifact(directory, module, version, 'jar', 'javadoc')
        inputs += [jar, javadoc]
        documentation(javadoc, module)
    args += ['--audit', 'all', str(evidence.resolve() / 'source-signatures.tsv')]
    if contract is not None:
        args += ['--compare-contract', 'all', str(contract)]
    if capture is not None:
        args += ['--capture-contract', 'all', str(capture)]
        inputs += [capture]
    log = evidence / 'supported-signatures.log'
    from check_dialogue_compatibility import protect_outputs
    protect_outputs([log, evidence / 'source-signatures.tsv'], inputs)
    for output in (log, evidence / 'source-signatures.tsv'):
        for source in inputs:
            if (output.resolve() == source.resolve()
                    or (output.exists() and source.exists() and output.samefile(source))):
                raise ValueError('BOUNDARY_OUTPUT_INPUT_ALIAS output=' + str(output) + ' input=' + str(source))
    evidence.mkdir(parents=True, exist_ok=True)
    command = [str(ROOT / 'gradlew'), '--no-daemon', '--no-parallel', '--max-workers=1',
               ':tools:checkSupportedSignatures', '-PboundaryArguments=' + '\x1f'.join(args)]
    result = subprocess.run(command, cwd=ROOT, capture_output=True, text=True)
    log.write_text('COMMAND ' + repr(command) + '\n' + result.stdout + result.stderr)
    if result.returncode:
        raise ValueError('SUPPORTED_SIGNATURE_CHECK_FAILED log=' + str(log))
    print('DIALOGUE_BOUNDARY_OK modules=6 strictMetadata=true compilerOrigin=true dokkaAligned=true')


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--repository', type=Path, required=True)
    p.add_argument('--version', required=True)
    p.add_argument('--evidence', type=Path, required=True)
    p.add_argument('--baseline', type=Path, help='Explicit compatibility directory or separately trusted accepted release archive')
    a = p.parse_args()
    try:
        from check_dialogue_compatibility import legacy_reference, load_release_reference, protect_outputs
        if legacy_reference(a.baseline):
            verify(a.repository.resolve(), a.version, a.evidence)
        else:
            reference = load_release_reference(a.baseline)
            protect_outputs([a.evidence / 'supported-signatures.log', a.evidence / 'source-signatures.tsv'], reference.protected)
            with tempfile.TemporaryDirectory(prefix='dialogue-release-boundary-') as temporary:
                private = Path(temporary)
                reference.copy_to(private)
                verify(a.repository.resolve(), a.version, a.evidence, private / 'supported-source.json', protected=reference.protected)
    except (ValueError, OSError, zipfile.BadZipFile) as error:
        print('DIALOGUE_BOUNDARY_FAILED: ' + str(error), file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
