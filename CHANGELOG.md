# Changelog

## [2.2.0](https://github.com/groundsgg/library-dialogue/compare/v2.1.0...v2.2.0) (2026-12-04)


### Features

* add recorded speech playback and message reveal timing ([#58](https://github.com/groundsgg/library-dialogue/issues/58)) ([97258b9](https://github.com/groundsgg/library-dialogue/commit/97258b95b5ac7e40ef8a746b98ce7d3e5d9fd3b0))

## [2.1.0](https://github.com/groundsgg/library-dialogue/compare/v2.0.0...v2.1.0) (2026-11-30)

### Features

- **minestom:** expose message-scoped presentation effects ([#56](https://github.com/groundsgg/library-dialogue/issues/56)) ([fa1a66d](https://github.com/groundsgg/library-dialogue/commit/fa1a66d4f52311b9c8cd9e960b5be2e88a961f4b))

## [2.0.0](https://github.com/groundsgg/library-dialogue/compare/v1.8.0...v2.0.0) (2026-11-30)

### ⚠ BREAKING CHANGES

- **api:** Kotlin consumers must use the documented 2.0 value-property and SDK API migration. Java interop and reviewed constructor compatibility remain covered by frozen consumers.
- **api:** expose idiomatic Kotlin value properties ([#50](https://github.com/groundsgg/library-dialogue/issues/50))
- Kotlin callers must use properties for immutable author and runtime stored values and adapt Kotlin reflection or callable references. Existing Java accessor names and JVM descriptors remain unchanged.
- **sdk:** native pipeline construction requires a scoped connection; Kotlin preferences and native requests expose properties.
- **minestom:** replace native ConnectionGuard signatures and redundant player/generation arguments with MinestomConnectionScope, move DialogueInputSource to the public input package, and change catcher static/companion acquisition to open(scope). Recompile custom native pipelines using the documented scoped constructor overloads. Exact reviewed JVM changes are listed in the major-candidate manifest.
- **minestom:** Kotlin source callers must use MinestomDialogueRequest properties instead of accessor functions. Java source and the existing JVM accessor and constructor descriptors remain compatible.
- **core:** Kotlin source must replace PresentationPreferences surfaceKey(), graphemeDelay(), reducedMotion() and effects() calls with properties of the same names. Java calls and existing JVM descriptors remain compatible. This is an unpublished 2.0 candidate API change; review coordinates and legacy compatibility baselines remain unchanged.

### Features

- accept qualified dialogue 2.0 API reference ([5e2a743](https://github.com/groundsgg/library-dialogue/commit/5e2a74388139ac98551b4f86b58f74e80046ef60))
- add explicit major candidate compatibility gate ([5331a3d](https://github.com/groundsgg/library-dialogue/commit/5331a3de875544d306cfc4d5f0ce1f8e4163f531))
- **api:** enforce implementation boundaries and sibling compatibility ([#44](https://github.com/groundsgg/library-dialogue/issues/44)) ([eb64bae](https://github.com/groundsgg/library-dialogue/commit/eb64baea3f4daa80422bd10ac0eccc9a4daf09c6))
- **api:** finalize the Dialogue 2.0 SDK contracts ([#55](https://github.com/groundsgg/library-dialogue/issues/55)) ([ff79a7d](https://github.com/groundsgg/library-dialogue/commit/ff79a7d7a3990375527f9678b69eec8b7bcb8d5c))
- **compatibility:** add trusted release API references ([05dbe43](https://github.com/groundsgg/library-dialogue/commit/05dbe4394223d25f556483a0f5bceafb93cc96b0))
- **distribution:** prepare immutable append-only Pages releases ([7652856](https://github.com/groundsgg/library-dialogue/commit/765285623193a2bed05de870497bdc25e5b34ea2))
- **distribution:** publish retained anonymous SDK releases ([095549e](https://github.com/groundsgg/library-dialogue/commit/095549e5504c928f179b81e7515bccebafd97992))
- **distribution:** publish retained anonymous SDK releases ([#54](https://github.com/groundsgg/library-dialogue/issues/54)) ([095549e](https://github.com/groundsgg/library-dialogue/commit/095549e5504c928f179b81e7515bccebafd97992))
- **distribution:** verify anonymous SDK release consumers ([eb808e9](https://github.com/groundsgg/library-dialogue/commit/eb808e9f39a032dbfb91bc3b9ddd2cb8ef76c92b))
- **distribution:** verify complete publication artifact contract ([00abea3](https://github.com/groundsgg/library-dialogue/commit/00abea3b2a8cd632723574ac5e7b09582f74fccd))
- enforce internal API boundary and sibling compatibility ([467159f](https://github.com/groundsgg/library-dialogue/commit/467159f2a79d5b407704e938e442ac72748335b0))
- **minestom:** add typed native preference groups ([#52](https://github.com/groundsgg/library-dialogue/issues/52)) ([ca0e838](https://github.com/groundsgg/library-dialogue/commit/ca0e838c274d12f409532b9d4504dde4645f7ec1))
- **minestom:** add typed native preference options ([e28971b](https://github.com/groundsgg/library-dialogue/commit/e28971b722f1727986ae83f87baba12e2293912b))
- **minestom:** expose session connection scope and input SPI ([e927802](https://github.com/groundsgg/library-dialogue/commit/e92780235f37fc911febc1397b11c06ef147de55))
- **minestom:** preserve native scene nameplate lifecycle ([39214a3](https://github.com/groundsgg/library-dialogue/commit/39214a39d5db3ff8ef58ab34f35f596fe9864fac))
- publish retained Dialogue releases through Pages ([6766f1a](https://github.com/groundsgg/library-dialogue/commit/6766f1a28884ea7b62cfafff2ca88d68ab5c65e9))
- **tools:** capture supported Kotlin source contracts ([a468a7d](https://github.com/groundsgg/library-dialogue/commit/a468a7d7e8046cb3c79fa3cff2b674c7d42cab7f))

### Bug Fixes

- acknowledge locale corrections and reject malformed input ([bfc02ca](https://github.com/groundsgg/library-dialogue/commit/bfc02ca3054a086a809b916618089de0167f00cc))
- acknowledge locale corrections and reject malformed input ([#48](https://github.com/groundsgg/library-dialogue/issues/48)) ([12592fd](https://github.com/groundsgg/library-dialogue/commit/12592fd8f255e380f5aa0d83234fe5f624fb4664))
- **compatibility:** bind release references to qualified inputs ([8a170d6](https://github.com/groundsgg/library-dialogue/commit/8a170d65f924c44961f5c7c0b54e1d83f445047b))
- **compatibility:** prioritize source inputs over caches ([c1365b2](https://github.com/groundsgg/library-dialogue/commit/c1365b27e64a267e184054466e21a2dbf78ad82d))
- **compatibility:** reject ignored Gradle build inputs ([3803ef2](https://github.com/groundsgg/library-dialogue/commit/3803ef2622ad376404f39a0323e7c691baf4239e))
- **distribution:** align effective dependency version pins ([f747e7c](https://github.com/groundsgg/library-dialogue/commit/f747e7c53edc70a3ba4d2a377517d8313c121e05))
- **distribution:** bind Pages preparation to committed state ([00317de](https://github.com/groundsgg/library-dialogue/commit/00317deedd99508ea7fb7d40ddfe2bf705a43e98))
- **distribution:** complete independent Pages product rollbacks ([876ef13](https://github.com/groundsgg/library-dialogue/commit/876ef138206faf88a35f52a6a447d698169a0876))
- **distribution:** isolate SDK resolver provenance ([bf99a24](https://github.com/groundsgg/library-dialogue/commit/bf99a24bc3d98db9c5db690ace609a461a106c2f))
- **distribution:** quarantine rollback before deleting products ([dc7e507](https://github.com/groundsgg/library-dialogue/commit/dc7e507fb90c0f31194300d22f36d871ad574555))
- **distribution:** reject incomplete history and raced outputs ([66be3b2](https://github.com/groundsgg/library-dialogue/commit/66be3b202fd434b0ba4e6af69ffeeac0bc53e000))
- **distribution:** validate variant and archive integrity ([80a974a](https://github.com/groundsgg/library-dialogue/commit/80a974acef31d29f20c34c74ec20bd3159f11ff9))
- freeze legacy binary consumer inputs ([e2e3c8d](https://github.com/groundsgg/library-dialogue/commit/e2e3c8dd00f0d37b8131873866080819d2660a02))
- guard retained Pages deployment and evidence boundaries ([13a66a4](https://github.com/groundsgg/library-dialogue/commit/13a66a4f1390d928009a0bb157e4896365355f0b))
- honor Gradle user home in major gate tests ([e8c6b1a](https://github.com/groundsgg/library-dialogue/commit/e8c6b1a10573c0bb00755ee5fa87c1de5624c4f7))
- **minestom:** guard nameplate motion and retirement geometry ([100fa9c](https://github.com/groundsgg/library-dialogue/commit/100fa9ca301291243aa733c46ae8ecbe093e7120))
- **minestom:** keep browse staging failures local ([42a3ee2](https://github.com/groundsgg/library-dialogue/commit/42a3ee2e74c3e5701239619ba0a3227819a03f95))
- **minestom:** preserve confirmed cleanup admission ([22b49d2](https://github.com/groundsgg/library-dialogue/commit/22b49d2fd548b1f873b245c034fcb0892be00f23))
- **minestom:** preserve enclosing write and page intent boundaries ([3de7d3b](https://github.com/groundsgg/library-dialogue/commit/3de7d3b6871842b59b9b067fa367ddf18d760447))
- **minestom:** retain pack fallback and resumable follow ([7ff8d9f](https://github.com/groundsgg/library-dialogue/commit/7ff8d9f17b2d425fb541ec1346156aadaa50e455))
- **minestom:** separate start failure from cleanup failure ([c423cb9](https://github.com/groundsgg/library-dialogue/commit/c423cb9a68299cc16c937496f7ffdedc0b211e12))
- **presentation:** preserve acknowledged output on frame rejection ([aad0d83](https://github.com/groundsgg/library-dialogue/commit/aad0d83d67be7907f203d981c31b020f25799c43))
- preserve exact JVM identities in major candidate gate ([57498fd](https://github.com/groundsgg/library-dialogue/commit/57498fded7f2766e371a8100af359a7d781ae101))
- retry Pages preparation without republishing release ([92fd792](https://github.com/groundsgg/library-dialogue/commit/92fd7923f65698235f03eadc3ec86b6caf1e7708))
- standardize serial Gradle execution ([4aef4d4](https://github.com/groundsgg/library-dialogue/commit/4aef4d45468dade10f5a7d1406118c20f696f09e))
- **tooling:** align artifact API implementation boundary ([a02ca0d](https://github.com/groundsgg/library-dialogue/commit/a02ca0d13807b3bf9153bc32ec05472ebaee76f4))
- **tools:** harden source contract capture and comparison ([89078e5](https://github.com/groundsgg/library-dialogue/commit/89078e50692cc235d1da48d40d39fa5b65f6704b))
- **tools:** integrate reviewed artifact boundary alignment ([30625ec](https://github.com/groundsgg/library-dialogue/commit/30625ecc5a5243b1e1dd564d593aecf204d232bd))

### Code Refactoring

- **api:** expose idiomatic Kotlin value properties ([#50](https://github.com/groundsgg/library-dialogue/issues/50)) ([f3369c9](https://github.com/groundsgg/library-dialogue/commit/f3369c914dd3bb9c0239d4735aa693cdfc43b913))
- **core:** expose Kotlin presentation preference properties ([d3caa8a](https://github.com/groundsgg/library-dialogue/commit/d3caa8a0a0e59eb8c5c74a924a202e4f52fd01cb))
- expose Kotlin dialogue value properties ([e5316f8](https://github.com/groundsgg/library-dialogue/commit/e5316f8dc4d52ff937f08d198f07fbb0becac8d2))
- **minestom:** expose immutable dialogue request properties ([0020e68](https://github.com/groundsgg/library-dialogue/commit/0020e68912263f2f7c7e57088a85761f000ca0d8))
- **sdk:** integrate Dialogue 2.0 development candidate ([#43](https://github.com/groundsgg/library-dialogue/issues/43)) ([28a76c3](https://github.com/groundsgg/library-dialogue/commit/28a76c3adc82083a4faefedb70724549533ee62e))

## [1.8.0](https://github.com/groundsgg/library-dialogue/compare/v1.7.0...v1.8.0) (2026-11-24)

### Features

- expose authoritative typing timing for speech ([#32](https://github.com/groundsgg/library-dialogue/issues/32)) ([1ba016c](https://github.com/groundsgg/library-dialogue/commit/1ba016c4633100467d186845a44d4d8e9f6c164e))

## [1.7.0](https://github.com/groundsgg/library-dialogue/compare/v1.6.0...v1.7.0) (2026-11-23)

### Features

- **dialogue-minestom:** expose speech lifecycle hooks ([#30](https://github.com/groundsgg/library-dialogue/issues/30)) ([bd116ae](https://github.com/groundsgg/library-dialogue/commit/bd116aec85bb5dd4ddb87910d9d5b2a9ac0bc07a))

## [1.6.0](https://github.com/groundsgg/library-dialogue/compare/v1.5.0...v1.6.0) (2026-11-23)

### Features

- **minestom:** add optional dialogue choice sounds ([#28](https://github.com/groundsgg/library-dialogue/issues/28)) ([736940e](https://github.com/groundsgg/library-dialogue/commit/736940e7a7470e6c3c335df1b67b7451c02b3738))

## [1.5.0](https://github.com/groundsgg/library-dialogue/compare/v1.4.1...v1.5.0) (2026-11-23)

### Features

- **minestom:** add opt-in private dialogue typing sound ([#26](https://github.com/groundsgg/library-dialogue/issues/26)) ([6d50319](https://github.com/groundsgg/library-dialogue/commit/6d5031989962ebcba7e810812e288ad989eaf818))

## [1.4.1](https://github.com/groundsgg/library-dialogue/compare/v1.4.0...v1.4.1) (2026-11-23)

### Bug Fixes

- keep NPC backdrop faces on the same plane ([#24](https://github.com/groundsgg/library-dialogue/issues/24)) ([8da6146](https://github.com/groundsgg/library-dialogue/commit/8da61465132e971b4238854964ce234096b2eb15))

## [1.4.0](https://github.com/groundsgg/library-dialogue/compare/v1.3.1...v1.4.0) (2026-11-22)

### Features

- **presentation:** show icons in Minecraft input hints ([#22](https://github.com/groundsgg/library-dialogue/issues/22)) ([762e6ef](https://github.com/groundsgg/library-dialogue/commit/762e6efadcbf15fea819b02a0e8b14c446b6ee48))

## [1.3.1](https://github.com/groundsgg/library-dialogue/compare/v1.3.0...v1.3.1) (2026-11-22)

### Bug Fixes

- **minestom:** render NPC backdrop from both sides ([#20](https://github.com/groundsgg/library-dialogue/issues/20)) ([954e816](https://github.com/groundsgg/library-dialogue/commit/954e81687b8759d6bb08a145763fb2f9a3bdb31e))

## [1.3.0](https://github.com/groundsgg/library-dialogue/compare/v1.2.1...v1.3.0) (2026-11-22)

### Features

- **minestom:** animate NPC vignette in client shaders ([#18](https://github.com/groundsgg/library-dialogue/issues/18)) ([a660389](https://github.com/groundsgg/library-dialogue/commit/a66038944f7091cd5f8d1f7cbd6e525516deeb2d))

## [1.2.1](https://github.com/groundsgg/library-dialogue/compare/v1.2.0...v1.2.1) (2026-11-21)

### Bug Fixes

- **minestom:** show NPC backdrop immediately with dialogue panels ([5cac726](https://github.com/groundsgg/library-dialogue/commit/5cac7266cf4c16e264d404af78976a2c4d19d225))

## [1.2.0](https://github.com/groundsgg/library-dialogue/compare/v1.1.2...v1.2.0) (2026-11-21)

### Features

- **minestom:** fade NPC vignette and backdrop effects ([1fa19a5](https://github.com/groundsgg/library-dialogue/commit/1fa19a552e062bd2d75fc549e32f6f54b972d9e0))

## [1.1.2](https://github.com/groundsgg/library-dialogue/compare/v1.1.1...v1.1.2) (2026-11-20)

### Bug Fixes

- **assets:** prevent bitmap glyphs from bleeding into adjacent tiles ([#12](https://github.com/groundsgg/library-dialogue/issues/12)) ([f9fb73d](https://github.com/groundsgg/library-dialogue/commit/f9fb73ddc36025c70196b0b75dc342795397d198))

## [1.1.1](https://github.com/groundsgg/library-dialogue/compare/v1.1.0...v1.1.1) (2026-11-20)

### Bug Fixes

- **minestom:** allow NPC panels to clear taller actors ([#10](https://github.com/groundsgg/library-dialogue/issues/10)) ([c2ba928](https://github.com/groundsgg/library-dialogue/commit/c2ba928cade2e206bf0fe335d43ea337172319da))

## [1.1.0](https://github.com/groundsgg/library-dialogue/compare/v1.0.0...v1.1.0) (2026-11-20)

### Features

- **minestom:** support confirmed proxy packs and NPC themes ([#8](https://github.com/groundsgg/library-dialogue/issues/8)) ([cfdc340](https://github.com/groundsgg/library-dialogue/commit/cfdc3402296d37c7824d05f8e4cff7070c9903ff))

## [1.0.0](https://github.com/groundsgg/library-dialogue/compare/v0.1.0...v1.0.0) (2026-11-20)

### ⚠ BREAKING CHANGES

- value types that defensively copy or normalize constructor inputs no longer expose JVM record metadata.

### Code Refactoring

- migrate dialogue library to Kotlin ([#6](https://github.com/groundsgg/library-dialogue/issues/6)) ([04c380e](https://github.com/groundsgg/library-dialogue/commit/04c380e98a10e021b78f3be7eea265ea6dcc339e))

## 0.1.0 (2026-11-18)

### Features

- add connection scoped Minestom dialogue adapter ([#3](https://github.com/groundsgg/library-dialogue/issues/3)) ([e299b88](https://github.com/groundsgg/library-dialogue/commit/e299b88d56df3e745ac45b319bdc88199d1ddaee))
- add dialogue core and shared presentation ([a428e15](https://github.com/groundsgg/library-dialogue/commit/a428e15ad178d05ae9c3b101cf60cd1a4e818453))
- distribute dialogue CLI and public testkit ([#5](https://github.com/groundsgg/library-dialogue/issues/5)) ([2b62ce8](https://github.com/groundsgg/library-dialogue/commit/2b62ce812dedb54ad66f3acca21cfe631ec0eba6))

## Changelog

Release Please maintains this file. The first release contains the headless core, JSON authoring and shared presentation contracts. Actual Minestom surfaces follow separately.
