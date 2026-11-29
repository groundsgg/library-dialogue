# Contributing to Dialogue

## Prerequisites

Use JDK 25 (`JAVA_HOME`), the checked-in Gradle wrapper, Python 3 for verification tools and network access to Maven Central/Gradle distribution and plugin repositories. Production library sources are Kotlin; Java files in fixtures verify interoperability. No Grounds credentials, purchased models or desktop fonts are needed for the normal SDK build. The optional personal-NPC fixture and Grounds fork profile have additional access/runtime requirements.

Start with the [quickstart](docs/quickstart.md) and [architecture](docs/architecture.md). The six existing modules and host ports are the current architecture. This source branch is a local 2.0 candidate, not a published release; see the [candidate migration](docs/migration-2.0-candidate.md).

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
python3 tools/check_dialogue_major_candidate.py --check --repository .evidence/maven --version 0.1.0-SNAPSHOT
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

Local qualification emits `DIALOGUE_LOCAL_CONSUMERS_OK`, not remote publication proof. Remote qualification omits `--allow-local-review`, uses the exact HTTPS registry/release version and downloaded release ZIP, and requires package-read credentials. `DIALOGUE_REMOTE_CONSUMERS_OK` additionally checks all six remote publications and consumer origins; `CLI_DISTRIBUTION_OK` alone proves only standalone launcher checks. There is no MavenLocal/composite fallback. See [CI](.github/workflows/ci.yml) and [release verifier](tools/verify_dialogue_release.py) for the complete gates, including the separate binary-consumer check.

## Planned Pages publication

The fixed destination `https://groundsgg.github.io/library-dialogue/maven/` is
planned and unqualified until a real release, retained tree, deployment and cold
anonymous consumer run have passed together. No local fixture or local review
snapshot qualifies that destination, and this branch is still the local 2.0
candidate.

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

## Boundaries to preserve

Read [host contracts](docs/host-contracts.md) before changing lifecycle, scheduler or effect dispatch. Keep Core free of platform/service dependencies, one session state owner, idempotent cleanup, stale-generation fencing and ownership of late acquisitions. Test actual observable contracts with the existing testkit and consumer seams.

The [original compatibility baseline](compatibility/baseline.json) captures the original four APIs and JSON-v1 schemas from accepted Package C; the [tooling baseline](compatibility/tooling-baseline.json) adds CLI and Testkit, covering all six artifacts. The checker requires baseline types and members, compares type declarations and sealed permitted-subclass lists, and permits additive types and members. It compares schema hashes for exact equality; this is not a general SemVer checker. The local candidate uses the development-major gate shown above: immutable 1.8 reference evidence and original floors remain pinned, reviewed native break events remain explicit, and the evolving candidate inventory is not an accepted release baseline.

Kotlin value types that need defensive copies or normalization use manual classes retaining Java constructors/accessors, with explicit record-header allowances in the checker. They are not Java records; record reflection/pattern users need to account for that distinction. Other value types remain actual `@JvmRecord` records, including `RuntimeOptions` and `RuntimeOptions.Budgets`. Public declarations in `.internal` are implementation details even where JVM visibility permits access; do not add dependencies on them.

Use Conventional Commits. Keep unrelated plans, asset content and deployment changes out of focused contributions. Preserve the provenance and scope of [historical client acceptance](docs/client-acceptance.md), including explicit test waivers. Automated/server checks do not establish a new native-client or multi-proxy product acceptance result.
