# Standalone Kotlin dialogue examples

Start with the complete [minimal application](src/main/kotlin/example/MinimalDialogueDemo.kt).
It creates a neutral world, validates one English message, opens it with the public
SDK and owns its start ticket through completion or cancellation. It uses clickable
semantic chat, without an NPC, pack server, Grounds service or token. `/dialogue`
starts the message; click Continue to finish, or use `/cancel`.

This independent build resolves Core, Presentation and Minestom from the selected
Maven repository as JARs. It uses neither SDK source directories nor a composite
build. Public Minestom `2026.10.07-26.2` is declared explicitly because Minestom is
compile-only in the adapter. The minimal entry loads the shipped public profile
configuration through `AssetBundle.loadDefault`, but never creates, sends or
simulates acceptance of a resource pack. Graphics and pack readiness belong to the
optional showcase below.

## Run the minimal application

From the repository root, using JDK 25, publish the local review artifacts first:

```sh
./gradlew --no-parallel --max-workers=1 publishAllPublicationsToReviewRepository
./gradlew --no-parallel --max-workers=1 -p examples/standalone-minestom runMinimal \
  "-PdialogueRepository=file:$PWD/.evidence/maven" \
  -PdialogueVersion=0.1.0-SNAPSHOT
```

Connect to `localhost:25578` and use `/dialogue`. The server is offline and binds
only to loopback. Override the game port with `-PdialoguePort=25580`; the minimal
entry has no HTTP port. Use different game ports when running both entries.
Shutdown closes the dialogue host before stopping Minestom.

Add `--args=--help` (or `--args=-h`) to print usage without initializing the
engine. Unknown flags fail before initialization. Add `--args=--smoke` to bind an
ephemeral game port, open and complete the same real dialogue with a headless
player, check chat output and clean up. Its success marker is
`DIALOGUE_MINIMAL_SMOKE_OK`; this is a server-side check, not client acceptance.

When this entry is published, select an actual version matching this checkout
and its repository explicitly:

```sh
SDK_REPOSITORY=https://maven.pkg.github.com/groundsgg/library-dialogue
: "${SDK_VERSION:?Set an actual published version matching this checkout}"
./gradlew --no-parallel --max-workers=1 -p examples/standalone-minestom runMinimal \
  "-PdialogueRepository=$SDK_REPOSITORY" "-PdialogueVersion=$SDK_VERSION"
```

This entry is being qualified from the local candidate; the commands above do not
claim that a release containing it already exists. A local review
publication does not establish remote availability or anonymous access. The exact
GitHub Packages repository uses `GITHUB_ACTOR` / `GITHUB_TOKEN`; remote access and
release qualification remain separate from the credential-free local run.

### Planned anonymous repository

`https://groundsgg.github.io/library-dialogue/maven/` is planned and unqualified
until a real release and Pages deployment pass the
[cold anonymous gate](../../CONTRIBUTING.md#planned-pages-publication).
After that activation, set `SDK_REPOSITORY` to that exact URL and select an
actually verified `SDK_VERSION` matching this source checkout; no credentials
block is needed for that destination. The authenticated GitHub Packages setup
above and the explicit local review flow retain their own qualification markers.
This source branch does not establish an available 2.0 release. JDK 25 and the
explicitly matched public Minestom runtime remain required for both entries.

## Optional graphical and lifecycle showcase

The original `run` entry remains available. Its small
[facade](src/main/kotlin/example/DialogueDemo.kt) preserves Java entry points; the
[application owner](src/main/kotlin/example/DialogueShowcase.kt) composes the host,
world, pack and shutdown, and each
[player session](src/main/kotlin/example/ShowcaseSession.kt) owns preferences,
preparation tickets and lifecycle probes. The armor stand is a borrowed body
anchor, without an animation implementation.

After the local publication above:

```sh
./gradlew --no-parallel --max-workers=1 -p examples/standalone-minestom test run \
  "-PdialogueRepository=file:$PWD/.evidence/maven" \
  -PdialogueVersion=0.1.0-SNAPSHOT
```

For a published version from its matching checkout, use the same explicit
repository/version pair as for the minimal entry:

```sh
./gradlew --no-parallel --max-workers=1 -p examples/standalone-minestom run \
  "-PdialogueRepository=$SDK_REPOSITORY" "-PdialogueVersion=$SDK_VERSION"
```

Connect to `localhost:25578`, accept the original demo pack hosted on loopback
`25579`, then use `/dialogue`. The pack is sent once on first spawn, never on
opening a dialogue. Rejected/failed packs use semantic chat fallback. `/renderer
hud|npc|chat` changes the current presentation, `/lang en|de` changes the current
language, and `/cancel` closes it. Seven choices use the shared three-answer viewport.
`/hudchoices below|left|right` controls answer placement; `/hudstyle shared|split|cards`
selects one modal, separate speech/list backgrounds, or individual answer cards.
Both preferences can change during a dialogue. More than three answers show a
proportional scrollbar; cards keep left-aligned, vertically centered text.
The card viewport reserves three slots and its scrollbar gutter; unused cards
remain transparent so the speech and footer do not move between pages.
For NPC panels, `/npcangle 0..35` sets the inward column angle (default 12) and
`/npcgap 0..64` sets the minimum visible gap after hover growth (default 12 GUI
pixels). Both apply live. More than three NPC answers show a private scrollbar
as an indicator, with small drawn arrows centered above/below the options and
larger invisible hit areas. Aim at an arrow and use the configured confirm input to
page by three answers without changing or executing the selected answer. Its
highlight can scroll out of view and returns when you browse back. The wheel
still changes the selection and reveals its page. A hidden selection cannot be
confirmed until visible or replaced by a new hover choice. Stationary hover does
not undo manual navigation; deliberately move your gaze to resume hover.
The task choice waits two seconds as a local example action, without a quest service.

`/confirm use|attack|swap` selects the next dialogue's confirm profile. Defaults
accept Use and Swap hands, with Use in the hint. Actual physical keys depend on the
client's bindings. `/hidehud`, `/vignette` and `/npcbackdrop` independently toggle
optional preferences. Public 26.2 has no injected native vignette transport.
`/personalwave` needs the separate NPC consumer.

Use `run --args=--smoke` for the real server with application-owned headless
players, renderer/language changes and cleanup. A protocol status/ping/pack smoke
is supplied by `tools/minestom_smoke.py` after artifact verification and
`installDist`; neither proves visual acceptance. Grounds 26.3 is an explicit
compatibility profile, documented in `docs/minestom-integration.md` after the
profile gate is in place. The existing 25570 prototype is not touched.

Use `-PdialoguePort=25580` and `-PdialoguePackPort=25581` to override the showcase's
loopback game/HTTP ports. `/instance away|home` tests actual world changes;
`/preparetest cancel|disconnect|instance|status` tests late preparation with the
personal-NPC consumer. `/testitems main|offhand|shield|restore` and `/checkitems`
check inventory preservation. `/packtest remove|fail|restore|status` exercises
real pack removal, HTTP failure and restoration; `/targettest` adds unavailable
choices and fixed occlusion pillars.

For the public protocol/status/ping checks, build `installDist` against the same
selected artifacts, then run from the repository root:

```sh
python3 tools/verify_public_artifacts.py
python3 tools/minestom_smoke.py --profile public-26.2
python3 tools/minestom_smoke.py --profile public-26.2 --active-shutdown
python3 tools/minestom_smoke.py --profile public-26.2 --entry minimal
```

The default remains the showcase, including its real HTTP pack ZIP check. The
minimal entry verifies status/ping and ordered shutdown without a pack endpoint;
it supports only public/basic, without the active-showcase shutdown probe. These
checks do not establish client visual or audio acceptance.
