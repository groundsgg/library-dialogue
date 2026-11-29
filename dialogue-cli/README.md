# Dialogue validation CLI

This guide targets 2.0; [Releases](https://github.com/groundsgg/library-dialogue/releases) lists published versions. With JDK25, unpack the matching versioned release ZIP and run `bin/dialogue validate --root <project> --format json` (Windows: `bin\dialogue.bat`). It needs no server or Gradle. `--help` and `--version` are standalone commands.

The project uses `dialogues/**/*.json`, flat canonical language files `texts/en.json`, `texts/de.json`, and `context/host-catalog.json`. All definitions are checked, including unused ones. The CLI reads files only; it does not repair, activate or publish content. The existing shared catalogue loader is the validator. Start with `examples/headless-dialogue/src/main/resources` in this repository.

Exit0 means valid (warnings allowed), 1 invalid content, 2 usage/input/execution error. JSON report v1 is UTF-8, stable for the same snapshot/tool version, and contains the existing catalogue contentPin only on success. Problems retain common validator codes and relative file/JSON path/nodeId fields; optional fields are null. Human and AI authors can correct those problems in their files and validate again. Supply real host speakers/actions/conditions/capabilities, stable choice IDs, all translations and at least one unconditional answer. The CLI invents no providers.

Limits: 1MiB/definition, 4MiB/language, 1024 definitions,64 languages,16MiB overall,10,000 discovered entries and depth32. It rejects symlinks, special files and recognized concurrent file changes. Its bounded snapshot is not an atomic map-publication proof on a hostile filesystem.

For maintainers, `tools/check_cli_distribution.py --zip <zip> --version <version> --author-root examples/headless-dialogue/src/main/resources` extracts and launches the actual Unix/Windows distribution in a temporary directory. It checks version, valid/invalid process exits and JAR CodeSource origins. Add `--work-dir <empty-directory>` to retain the extracted evidence for subsequent origin hashing.

## Planned anonymous release download

The [public site](https://groundsgg.github.io/library-dialogue/) is the destination for retained CLI releases under the fixed Maven repository `https://groundsgg.github.io/library-dialogue/maven/`. After publication, downloads require no credentials. Select an actually published version matching the released source; this documentation and local CLI checks do not establish remote availability. Existing release ZIPs and their original checksums remain immutable.

After publication, the matching release provides these paths relative to the public site:

```text
maven/gg/grounds/dialogue-cli/<version>/dialogue-cli-<version>.zip
maven/gg/grounds/dialogue-cli/<version>/dialogue-cli-<version>.zip.sha256
```

The checksum retains its filename-bearing `sha256sum` bytes. Download both files
into one directory and run `sha256sum -c dialogue-cli-<version>.zip.sha256` before
unpacking. The ZIP's Core, JSON and CLI JARs must match the same-version Maven
publication. The [complete anonymous verifier](../CONTRIBUTING.md#planned-pages-publication)
fetches both from the fixed Pages destination and checks exact source/tag/version
identity, all six Maven modules, cold consumers and the actual launchers. A local
CLI smoke marker alone does not qualify public release availability. JDK 25
remains required to run the unpacked CLI.
