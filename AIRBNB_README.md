# Airbnb fork of MockK

This branch (`airbnb`) is an Airbnb-internal fork of [mockk/mockk](https://github.com/mockk/mockk),
maintained to host correctness fixes that aren't yet in upstream.
The fork tracks the upstream `1.14.13` release tag and adds a small, well-documented stack of
patches on top.

## Why this fork exists

Airbnb's Android test suite uses MockK heavily in Robolectric-sandboxed tests. Robolectric loads
MockK from a sandboxed classloader on top of the app classloader, which triggers two
**multi-classloader correctness bugs** in stock MockK (U8, U9 below). We publish this branch to
our internal Maven repo and consume it directly until those are fixed upstream.

History: the fork started on upstream `1.14.9` with five performance patches and the two
correctness patches. Upstream has since taken the performance work (U1 in mockk/mockk#1570,
U2 in 1.14.13) and solved the `clearAllMocks` fan-out its own way (#1548, in 1.14.13), and
1.14.13 also contains the fix for the MockK mock-retention leak (mockk/mockk#1616). Those
patches were dropped when the fork moved to `1.14.13`.

## How we consume it (publish flow)

The fork uses the standard MockK Gradle multi-module setup with one extra Maven repository
registered: `airbnbArtifactory`. See `buildSrc/src/main/kotlin/buildsrc/convention/mockk-publishing.gradle.kts`.

To cut a new SNAPSHOT for the apps repo to consume:

1. Bump `version` in `gradle.properties` to the next `1.14.13-airbnbN-SNAPSHOT`.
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

## What's changed vs upstream `1.14.13`

The patches are tagged `[airbnb] U<N>:` in commit subjects. Numbering is kept from the
`1.14.9` stack so older notes still match.

### Correctness: multi-classloader (Robolectric) fixes

| ID | Patch | Why it's needed |
|---|---|---|
| U8 | `JvmMockKAgentFactory` state JVM-singleton | Each gateway used to register its own `InliningClassTransformer`. With multiple transformers in the chain, the last `@OnMethodExit` advice overwrites the earlier ones, routing static-mock dispatch through the wrong factory's `staticHandlers` map. Symptom: `MockKException: Missing mocked calls`. Fix: lift transformer + handler-map into a JVM-wide singleton on the parent-loaded `JvmMockKAgentFactory` class. |
| U9 | `JvmStaticMockFactory.staticMockk` re-registers stub + handler unconditionally | When `refCnt[X] > 0` from a prior gateway's call, the install body would `return` early, leaving `staticHandlers[X]` pointing at the prior gateway's handler. Subsequent `every { ... }` calls route to the wrong recorder. Fix: always re-run the install body; spec-map's `sameTransforms == true` skips the actual STW retransform. |

### Correctness: regressions in upstream `1.14.13`

| ID | Patch | Why it's needed |
|---|---|---|
| U10 | Subclass proxies record calls through a supertype signature against the covariant override | Upstream #1093 keys subclass-proxy method graphs by return type, so a covariant override (`RequestV2.withListener(): RequestV2` over `Request.withListener(): Request`) no longer shares a node with the supertype signature. The generated proxy overrides both, and a call through a `Request` reference is recorded against `Request.withListener`, missing `every { mock.withListener(...) }`. Symptom: stubs and verifications on `mockk<AbstractClass>()` silently don't apply to production code that calls through the supertype. Fix: `SubclassProxyBridgeResolver` maps such calls to the most specific override: the method a bridge in the proxy's superclasses or interfaces forwards to, or, when the compiler emitted no interface bridge, the subtype method with the same parameters and a narrower return type. This is the same rule upstream's inline advice uses for bridges. It also covers interface mocks such as Niobe sub-interfaces that narrow a fragment property. Regression tests in `BridgeMethodTest`. Should be filed upstream. |
| U11 | Construction-window state is not a `ThreadLocal` | Upstream #1288 (1.14.13) made `BaseAdvice.isMock` and `constructingHandlerFor` read a `ThreadLocal`. Recording a call that returns `Thread` builds a temporary `Thread` mock and instruments `java.lang.Thread`; on JDK 25, `ThreadLocal.get` goes through the now-advised `Thread.threadLocals()`, so the advice recursed until every thread in the JVM overflowed its stack and the test task hung. Fix: keep open windows in a volatile array matched by identity against `Thread.currentThread()`. Regression tests in `ThreadReturnTypeTest` (only fail on a JDK whose `ThreadLocal` calls `Thread.threadLocals()`). Should be filed upstream. |

U8 and U9 are latent bugs in stock MockK that fire reliably under Robolectric multi-classloader
workloads. Neither has been submitted upstream yet; both lack a regression test.

### Dropped when moving from `1.14.9` to `1.14.13`

| ID | Why dropped |
|---|---|
| U1 (cache properties) | Upstream merged its own version (mockk/mockk#1570). |
| U2 (cache `isKotlinInline`) | Upstream has an equivalent cache. |
| U2-plan (collapse `clearAllMocks` fan-out) | Upstream solved it in #1548. |
| U3 (`allStubs` returns `Iterable`) | Savings are small once `clearAllMocks` is a single pass; not ported. |
| U6 (skip `.clear()` on empty collections) | Marginal; conflicts with upstream's reworked `MockKStub.clear`; not ported. |

### Maintenance

- Artifactory publishing repo registered (`buildsrc/convention/mockk-publishing.gradle.kts`).

## Branches

- **`master`** — clean mirror of upstream `mockk/mockk:master`. Do not commit Airbnb changes
  here. Only fast-forward when pulling new upstream tags.
- **`airbnb`** — production branch consumed by Airbnb apps. New optimizations stack here on
  top of upstream `1.14.13`.

## Contributing

- File the upstream PR in parallel with adding a patch here. The goal is for this fork to
  shrink over time, not grow.
- Each `[airbnb] U<N>: ...` commit must stand alone — assume any one of them can be cherry-
  picked into upstream MockK on its own.
- See `CLAUDE.md` in this branch for operator notes (Claude Code instructions).

## License

MockK is Apache-2.0 licensed; this fork retains the upstream `LICENSE` unchanged.
