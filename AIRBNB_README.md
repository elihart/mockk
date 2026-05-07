# Airbnb fork of MockK

This branch (`airbnb`) is an Airbnb-internal fork of [mockk/mockk](https://github.com/mockk/mockk),
maintained to host correctness fixes and performance optimizations that aren't yet in upstream.
The fork tracks the upstream `1.14.9` release tag and adds a small, well-documented stack of
patches on top.

## Why this fork exists

Airbnb's Android test suite makes heavy use of MockK in Robolectric-sandboxed tests. CI
profiling on the Android `apps` repo identified several hot paths in MockK that, when
optimized, save tens of seconds per CI test fork. The optimizations are upstreamable, but
upstream MockK releases are infrequent and review cycles are slow, so we publish a SNAPSHOT
of this branch to our internal Maven repo and consume it directly while we file the upstream
PRs in parallel.

A second class of patches in this fork are **multi-classloader correctness fixes** (U8, U9)
that are required because Robolectric loads MockK from a sandboxed classloader on top of the
app classloader. These are real bugs in stock MockK, not Airbnb-specific behavior — they're
just much more likely to fire in our test setup than in vanilla JUnit suites.

## How we consume it (publish flow)

The fork uses the standard MockK Gradle multi-module setup with one extra Maven repository
registered: `airbnbArtifactory`. See `buildSrc/src/main/kotlin/buildsrc/convention/mockk-publishing.gradle.kts`.

To cut a new SNAPSHOT for the apps repo to consume:

1. Bump `version` in `gradle.properties` to the next `1.14.9-airbnbN-SNAPSHOT`.
2. Run locally:
   ```
   ./gradlew publishAllPublicationsToAirbnbArtifactoryRepository
   ```
   This publishes the multi-module artifact set (`mockk`, `mockk-android`, `mockk-agent`,
   `mockk-agent-api`, etc.) to `https://artifactory.d.musta.ch/artifactory/maven-airbnb-snapshots`.
3. In the apps repo, bump `mockkVersion` in `android/dependencies.gradle` and update
   `android/airbnb/gradle.lockfile` + `android/airbnb/formattedLockFile.yaml` to the new SNAPSHOT.
4. Push to a PR; CI verifies the apps build resolves the new artifacts.

The published `airbnbN` releases (non-SNAPSHOT) follow the same flow with the version suffix
stripped — those land in `maven-airbnb-releases` and are what apps `master` consumes.

Credentials come from `ARTIFACTORY_USERNAME` / `ARTIFACTORY_PASSWORD` Gradle properties,
typically in `~/.gradle/gradle.properties`.

## What's changed vs upstream `1.14.9`

The patches are tagged `[airbnb] U<N>:` in commit subjects and grouped into three buckets.

### Performance — already drafted as upstream PRs

| ID | Patch | Mechanism |
|---|---|---|
| U1 | Cache `UnifiedPropertiesLoader.loadProperties()` | Result is identity-equal across calls; cache in a `AtomicReference`. Eliminates redundant class-resource reads. |
| U2 | Cache `JvmMockFactoryHelper.isKotlinInline` per `Method` | Reflective `kotlin.Metadata` lookup repeated on every dispatch; cache in a `ConcurrentHashMap` keyed by `Method`. |
| U3 | `StubRepository.allStubs` returns `Iterable<Stub>` instead of `List<Stub>` | Avoids a defensive copy on every call. Internal API, source-compat. |
| U4 | Remove dead `null` literals in `isKotlinInline` catch blocks | Tiny cleanup; makes the cache key invariant clearer. |
| U6 | Fast-path `MockKStub.clear` on already-empty collections | The four `clear*()` calls walk all stubs even when nothing is registered. Skip the walk when the collection is empty. |

### Correctness — multi-classloader (Robolectric) fixes

These are needed for any setup where MockK is loaded from multiple classloaders within the
same JVM (Robolectric Sandbox + AppClassLoader). Drafted as separate upstream PRs.

| ID | Patch | Why it's needed |
|---|---|---|
| U8 | `JvmMockKAgentFactory` state JVM-singleton | Each gateway used to register its own `InliningClassTransformer`. With multiple transformers in the chain, the last `@OnMethodExit` advice overwrites the earlier ones, routing static-mock dispatch through the wrong factory's `staticHandlers` map. Symptom: `MockKException: Missing mocked calls`. Fix: lift transformer + handler-map into a JVM-wide singleton on the parent-loaded `JvmMockKAgentFactory` class. |
| U9 | `JvmStaticMockFactory.staticMockk` re-registers stub + handler unconditionally | When `refCnt[X] > 0` from a prior gateway's call, the install body would `return` early, leaving `staticHandlers[X]` pointing at the prior gateway's handler. Subsequent `every { ... }` calls route to the wrong recorder. Fix: always re-run the install body; spec-map's `sameTransforms == true` skips the actual STW retransform. |

These are not Airbnb-specific. They're latent bugs in stock MockK that fire reliably under
Robolectric multi-classloader workloads.

### Maintenance

- Artifactory publishing repo registered (`buildsrc/convention/mockk-publishing.gradle.kts`).
- `docs/airbnb/r5-upstream-drafts.md` carries draft upstream PR bodies for U1, U2 (with
  U4 folded), U6, and U2-plan+U3 with correctness arguments and test strategy.

## Branches

- **`master`** — clean mirror of upstream `mockk/mockk:master`. Do not commit Airbnb changes
  here. Only fast-forward when pulling new upstream tags.
- **`airbnb`** — production branch consumed by Airbnb apps. New optimizations stack here on
  top of upstream `1.14.9`.

## Contributing

- File the upstream PR in parallel with adding a patch here. The goal is for this fork to
  shrink over time, not grow.
- Each `[airbnb] U<N>: ...` commit must stand alone — assume any one of them can be cherry-
  picked into upstream MockK on its own.
- See `CLAUDE.md` in this branch for operator notes (Claude Code instructions).

## License

MockK is Apache-2.0 licensed; this fork retains the upstream `LICENSE` unchanged.
