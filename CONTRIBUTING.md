# Contributing to Dialogue

## Prerequisites

Use JDK 25 (`JAVA_HOME`), the checked-in Gradle wrapper, Python 3 for verification tools and network access to Maven Central/Gradle distribution and plugin repositories. Production library sources are Kotlin; Java files in fixtures verify interoperability. No Grounds credentials, purchased models or desktop fonts are needed for the normal SDK build. The optional personal-NPC fixture and Grounds fork profile have additional access/runtime requirements.

Start with the [quickstart](docs/quickstart.md) and [architecture](docs/architecture.md). The six existing modules and host ports are the current architecture. This documentation targets 2.0; [Releases](https://github.com/groundsgg/library-dialogue/releases) lists published versions. See the [2.0 migration](docs/migration-2.0-candidate.md). Local qualification does not establish remote publication.

## Build, test and format

From the repository root:

```sh
./gradlew --no-parallel --max-workers=1 test
./gradlew --no-parallel --max-workers=1 spotlessApply
./gradlew --no-parallel --max-workers=1 build
./gradlew --no-parallel --max-workers=1 spotlessCheck
```

`spotlessApply` formats Kotlin, Gradle Kotlin DSL and configured Java fixtures. Run Prettier on changed Markdown when available; use `prettier --write PATH` and `prettier --check PATH`. Keep tables aligned using the formatter. Do not edit generated assets or dependency locks to hide a failing check. Normal builds use frozen font metrics. Code changes require the test, format and build sequence; docs-only changes need relevant command/link/format checks rather than an unrelated full runtime suite.

## Review Maven artifacts and consumers

```sh
./gradlew --no-parallel --max-workers=1 check publishAllPublicationsToReviewRepository :dialogue-cli:distZip
python3 tools/verify_public_artifacts.py
python3 -m unittest discover -s tools -p '*_test.py'
python3 tools/check_dialogue_compatibility.py --check --baseline compatibility/releases/2.0.0 --repository .evidence/maven --version 0.1.0-SNAPSHOT
./gradlew --no-parallel --max-workers=1 -p fixtures/java-consumer test run "-PdialogueRepository=file:$PWD/.evidence/maven"
./gradlew --no-parallel --max-workers=1 -p fixtures/kotlin-consumer test run "-PdialogueRepository=file:$PWD/.evidence/maven"
```

Expected outputs include `PUBLIC_ARTIFACTS_OK`, `CONSUMER_OK java` and `CONSUMER_OK kotlin`. The consumer tests exercise the real runtime with virtual time, locale changes, stale input, delayed actions and cleanup; testkit must not leak into application runtime classpaths. Review publication defaults to `0.1.0-SNAPSHOT`, independently of [version.txt](version.txt). Release Please supplies actual release versions to publication via `versionOverride`.

For fresh Maven consumers and the actual standalone CLI ZIP, select an **empty/nonexistent** work directory:

```sh
python3 tools/verify_dialogue_release.py \
  --repository "file:$PWD/.evidence/maven" --version 0.1.0-SNAPSHOT \
  --cli-zip dialogue-cli/build/distributions/dialogue-cli-0.1.0-SNAPSHOT.zip \
  --work-dir .evidence/fresh-local-review --allow-local-review
```

Local qualification emits `DIALOGUE_LOCAL_CONSUMERS_OK`, not remote publication proof. The legacy authenticated publisher qualification omits `--allow-local-review`, uses the exact GitHub Packages registry/release version and downloaded release ZIP, and requires package-read credentials. Public anonymous qualification uses the fixed Pages repository and the separate command below, without credentials. `DIALOGUE_REMOTE_CONSUMERS_OK` additionally checks all six remote publications and consumer origins; `CLI_DISTRIBUTION_OK` alone proves only standalone launcher checks. There is no MavenLocal/composite fallback. See [CI](.github/workflows/ci.yml) and [release verifier](tools/verify_dialogue_release.py) for the complete gates, including the separate binary-consumer check.

## Planned Pages publication

The [public site](https://groundsgg.github.io/library-dialogue/) is the destination for retained release documentation and artifacts. The fixed Maven repository is `https://groundsgg.github.io/library-dialogue/maven/`; all six public SDK modules require no credentials there after publication. Select published versions from [Releases](https://github.com/groundsgg/library-dialogue/releases). A real release, retained tree, deployment and cold anonymous consumer run must pass together before remote availability is qualified. No local fixture or local review snapshot establishes that result.

The tag-only [publisher](.github/workflows/publish.yml) preserves Release Please,
GitHub Packages publication and authenticated remote verification. It imports the
exact published Maven and CLI bytes, appends the latest complete `gh-pages`
history without force, retains prior documentation and releases, and deploys the
complete validated snapshot including valid hidden files. Public-site and full
Git-history capacity are independent gates. A differing existing CLI release
asset fails; identical bytes skip upload, and partial uploads add only validated
missing members. A deployment retry may reuse its prepared artifact only while that exact
persistence commit is still the current upstream `gh-pages` head. The workflow
checks immediately before deployment and selects the preparation's unique
run/attempt artifact name. If a later tag has appended, a deploy-only retry fails
with an explicit instruction to **rerun the successful `prepare-pages` job and
its dependent jobs**. This prepares the latest retained tree and repeats
`deploy-pages` and `verify-anonymous-consumers`, while reusing the existing
successful `publish` and `cli-assets` inputs. An older cached artifact is never
silently redeployed.

Use the affected workflow run's successful `prepare-pages` job `databaseId`
from the JSON listing, rather than a displayed browser job number. GitHub's
[job rerun endpoint](https://docs.github.com/en/rest/actions/workflow-runs#re-run-a-job-from-a-workflow-run)
reruns that job and its dependent jobs:

```sh
: "${RUN_ID:?Select the affected release workflow run}"
gh run view "$RUN_ID" --repo groundsgg/library-dialogue --json jobs \
  --jq '.jobs[] | select(.name == "prepare-pages") | {databaseId, conclusion}'
: "${PREPARE_JOB_ID:?Set databaseId of the successful prepare-pages job}"
gh api --method POST \
  "repos/groundsgg/library-dialogue/actions/jobs/$PREPARE_JOB_ID/rerun"
```

Select the successful preparation job, so this recovery keeps upstream immutable
publication jobs outside the rerun scope.

One fixed workflow concurrency group covers all tags, preparation, persistence,
deployment and anonymous verification. `queue: max` and
`cancel-in-progress: false` retain up to 100 pending runs. Overflow, canceled or
failed tags require an explicit rerun; queue arrival order does not choose Maven
version order. Local Actionlint v1.7.12 does not recognize `queue`; the helper's
specific workflow contract checks the exact group/queue/cancellation block before
creating a compatibility copy with only that key removed. Strict yamllint checks
the original YAML, and all other Actionlint checks remain enabled. This is a
narrow documented schema compatibility exception, not a general lint waiver.

Initial Pages administrative enablement and a `github-pages` environment policy
that permits the intended tags are separate activation actions. The configure
step explicitly leaves enablement false. Workflow evidence records the exact
source, persistence commit, full-tree inventory/hash, Pages artifact ID,
workflow run/attempt/job and successful deployment step/page URL. The selected
deploy action exposes no deployment-ID output; actual platform deployment ID
must be correlated to that exact run/source/environment during activation.

Once an actual release is activated, use its matching source checkout and an
empty/nonexistent work directory to run the exact anonymous verifier:

```sh
: "${SDK_VERSION:?Select an activated release matching this checkout}"
: "${SDK_SOURCE_COMMIT:?Set the verified release tag source commit}"
python3 tools/verify_dialogue_release.py \
  --repository https://groundsgg.github.io/library-dialogue/maven/ \
  --version "$SDK_VERSION" --fetch-cli \
  --source-commit "$SDK_SOURCE_COMMIT" \
  --work-dir .evidence/fresh-anonymous-release
```

The separate hosted job uses JDK 25, no Packages credential environment, no
persisted checkout credentials or restored Gradle/Maven cache, and cold distinct
consumer homes. The anonymous process boundary explicitly clears the runner's
`GITHUB_ACTOR`, `GITHUB_TOKEN` and `GH_TOKEN` before both transport preflight and
the exact verifier CLI. Evidence selects owned root receipts/logs, HTTP/protocol
outputs and explicit Java/Kotlin test-origin logs; consumer caches/homes and
retained public documentation are excluded. Only bounded anonymous HTTP
propagation failures are retried;
authentication, alternate repositories and rebuilding are never retry routes.
Success requires `DIALOGUE_ANONYMOUS_REMOTE_CONSUMERS_OK` together with final HTTP
URLs/hashes, actual resolver downloads, loaded-JAR origins and CLI/protocol/
lifecycle evidence. The existing authenticated marker remains distinct. PRs and
forks run checks; they do not publish or change Pages settings.

## Release API reference selection

The compatibility, boundary and sibling tools support explicit `--baseline` selection. Their omitted defaults remain the historical/development checks; `--baseline compatibility` selects each tool's existing default. The development-major inventory and frozen 1.x evidence do not establish a trusted 2.x reference or released artifact access.

This checkout contains the accepted [2.0.0 API reference](compatibility/releases/2.0.0/manifest.json), qualified from local final source commit `4aef4d45468dade10f5a7d1406118c20f696f09e` and pinned by its manifest and source identity. Its origin remains `isolated-final-source-qualification-not-downloaded-release`: API-reference acceptance does not publish artifacts or establish downloaded-release or anonymous remote availability. Normal CI explicitly selects this archive for all four accepted checks, independently of the candidate publication version:

```sh
python3 tools/check_dialogue_compatibility.py --check \
  --baseline compatibility/releases/2.0.0 \
  --repository .evidence/maven --version 0.1.0-SNAPSHOT
python3 tools/check_dialogue_boundary.py \
  --baseline compatibility/releases/2.0.0 \
  --repository .evidence/maven --version 0.1.0-SNAPSHOT \
  --evidence .evidence/accepted-boundary
python3 tools/check_dialogue_compatibility.py --binary-consumers \
  --baseline compatibility/releases/2.0.0 \
  --repository .evidence/maven --version 0.1.0-SNAPSHOT
python3 tools/check_dialogue_siblings.py \
  --baseline compatibility/releases/2.0.0 \
  --repository .evidence/maven --version 0.1.0-SNAPSHOT \
  --work-dir .evidence/accepted-siblings
```

Every nondefault baseline must pass the trusted archive loader. A loose inventory, raw source-contract file or review capture cannot bypass acceptance. The accepted route checks six modules without the development gate's breaking-event waivers; its frozen consumers and sibling probes are distinct from current source consumers.

### Review-only archive collection

Maintainers can collect a review reference from an immutable clean source commit after isolated final-source qualification:

```sh
: "${SDK_SOURCE_COMMIT:?Set the exact clean committed qualification source SHA}"
: "${SDK_REPOSITORY:?Set the isolated qualified Maven repository directory}"
: "${QUALIFICATION_RECEIPT:?Set the reviewed qualification JSON receipt}"
: "${REVIEW_OUTPUT:?Set an empty nonoverlapping review staging directory}"
python3 tools/check_dialogue_compatibility.py \
  --capture-release-reference "$SDK_SOURCE_COMMIT" \
  --repository "$SDK_REPOSITORY" --version 2.0.0 \
  --qualification "$QUALIFICATION_RECEIPT" --output "$REVIEW_OUTPUT"
```

The matching CLI ZIP must already exist at `dialogue-cli/build/distributions/dialogue-cli-2.0.0.zip`. The qualification receipt uses role `isolated-final-source-qualification-not-downloaded-release`; its closed fields are `format`, `role`, `sourceCommit`, `version`, `checks`, `artifacts`. It binds successful `tests`, `format`, `build`, `artifacts`, `boundary`, `source-consumers`, `major`, `binary-consumers`, `siblings` and `cli` evidence by file/hash. Its artifact cohort binds all six modules' JAR, POM, Gradle module metadata, sources JAR and documentation JAR bytes (30 files), plus the CLI ZIP. The collector checks those exact bytes before collection work, freezes consumers and sibling probes, and records its actual review runs.

Output has role `release-api-reference-review-only` and reports `trusted=false`. Collection cannot promote a role, add a trust pin or select CI. The committed 2.0.0 reference has separately passed archive review, role promotion and exact manifest/source pinning, and normal CI selects it explicitly. Later publication and downloaded-release qualification remain separate gates; their receipts must preserve this archive and its local-source origin. This local-source receipt does not prove anonymous remote access.

## Boundaries to preserve

Read [host contracts](docs/host-contracts.md) before changing lifecycle, scheduler or effect dispatch. Keep Core free of platform/service dependencies, one session state owner, idempotent cleanup, stale-generation fencing and ownership of late acquisitions. Test actual observable contracts with the existing testkit and consumer seams.

The [original compatibility baseline](compatibility/baseline.json) captures the original four APIs and JSON-v1 schemas from accepted Package C; the [tooling baseline](compatibility/tooling-baseline.json) adds CLI and Testkit, covering all six artifacts. The checker requires baseline types and members, compares type declarations and sealed permitted-subclass lists, and permits additive types and members. It compares schema hashes for exact equality; this is not a general SemVer checker. The development-major gate retains immutable 1.8 reference evidence and original floors, with reviewed native break events explicit. Its inventory remains a development reference; normal additive 2.x CI uses the accepted archive above. Historical/development reproduction remains separately runnable against matching qualified artifacts, without refreshing `candidate.json` for genuine additive 2.x changes:

```sh
python3 tools/check_dialogue_major_candidate.py --check \
  --repository .evidence/maven --version 0.1.0-SNAPSHOT
python3 tools/check_dialogue_compatibility.py --binary-consumers \
  --baseline compatibility \
  --repository .evidence/maven --version 0.1.0-SNAPSHOT
python3 tools/check_dialogue_siblings.py --baseline compatibility \
  --repository .evidence/maven --version 0.1.0-SNAPSHOT \
  --work-dir .evidence/development-siblings
```

Kotlin value types that need defensive copies or normalization use manual classes retaining Java constructors/accessors, with explicit record-header allowances in the checker. They are not Java records; record reflection/pattern users need to account for that distinction. Other value types remain actual `@JvmRecord` records, including `RuntimeOptions` and `RuntimeOptions.Budgets`. Public declarations in `.internal` are implementation details even where JVM visibility permits access; do not add dependencies on them.

Use Conventional Commits. Keep unrelated plans, asset content and deployment changes out of focused contributions. Preserve the provenance and scope of [historical client acceptance](docs/client-acceptance.md), including explicit test waivers. Automated/server checks do not establish a new native-client or multi-proxy product acceptance result.
