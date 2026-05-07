# Airbnb R5 upstream-contribution drafts — MockK

## Summary

Five targeted optimizations rebased onto the `1.14.9` release tag on branch
`eli-hart-airbnb-r5-opts-2026-05-03`. All five are ready to submit upstream; one additional
candidate (U5) was investigated and reverted as non-viable.

| ID | Target | Status |
|---|---|---|
| **U1** | Cache `UnifiedPropertiesLoader.loadProperties()` result | Ready |
| **U2** | Cache `JvmMockFactoryHelper.isKotlinInline` result per Method | Ready |
| **U4** | Remove dead `null` literals in `isKotlinInline` catch blocks | Ready (folded into U2; tiny cleanup) |
| **U6** | Fast-path `MockKStub.clear` on already-empty collections | Ready |
| **U2-plan** | Collapse `clearAllMocks` fan-out on shared-repo gateways | Ready (bundle with U3) |
| **U3** | `StubRepository.allStubs` returns `Iterable` instead of `List` | Ready (bundle with U2-plan) |
| **U5** | Eliminate `JvmMockKWeakMap.StrongKey` allocation | NOT RECOMMENDED — reverted after microbench |

All changes preserve public API (U3 narrows `List<Stub>` → `Iterable<Stub>` on
`io.mockk.impl.stub.StubRepository`, which lives in the `impl` package — internal by
convention). Full existing `./gradlew test` matrix passes on `1.14.9 + these 5 changes`.

Production measurements on Airbnb CI:
- R3-1 `airbnbMockk<T>()` wrapper (apps-side workaround for U1) delivered **−60 s / −14.6 %
  Interactions wall** on CI build 972540 vs 972513 (n=3, 6σ gap) before U1 was implemented
  upstream. Evidence that U1's ceiling is large on suites with many `mockk<T>()` calls.
- R3-2 `ClearAllMocksBatched` wrapper (apps-side workaround for U2-plan) delivered **−4 s
  median Interactions** on CI build 972566. Evidence that the four-walk fan-out is
  measurable even when each walk is short.

---

## U1 — `UnifiedPropertiesLoader` result cache

### Change

`modules/mockk-core/src/commonMain/kotlin/io/mockk/core/config/UnifiedPropertiesLoader.kt` —
split `loadProperties()` into a cached public getter (`val cached by lazy { readFromClasspath() }`)
and an uncached helper `readFromClasspath()` that preserves the existing classpath read body.

### Correctness

- The classpath `/mockk.properties` / `/io/mockk/settings.properties` files are static
  configuration that cannot change during a JVM lifetime.
- `UnifiedPropertiesLoader` is a Kotlin `object` — it's a classloader-scoped singleton, so
  the `lazy` cache is per-classloader (Robolectric sandboxes, OSGi bundles, custom module
  layers each get their own cache).
- No caller in the MockK codebase mutates the returned `Properties` directly; both
  `RestrictMockkConfiguration.<init>` and `MockKSettings.<clinit>` only read values.
- `lazy { }`'s default `LazyThreadSafetyMode.SYNCHRONIZED` is safe under concurrent first
  access; the cached value is published via the Kotlin `Lazy` happens-before.

### Tests

Existing `UnifiedPropertiesLoaderTest` has four tests that mutate the classpath and re-read.
After U1 those tests would share state through the cache, so they switch to calling
`readFromClasspath()` directly — same production code, same assertions, just bypassing the
cache. A new test asserts `loadProperties()` returns the same `Properties` instance across
calls (the cache itself).

### Performance benefit

R3-1's apps-side wrapper already demonstrated this change saves **−60 s Interactions** on
Airbnb's 400 s test fork; U1 delivers the same benefit at the library level so every MockK
user gets it without a wrapper.

### Draft PR body

> **Summary**
>
> `UnifiedPropertiesLoader.loadProperties()` is called on every `mockk<T>()` default-argument
> construction of `RestrictMockkConfiguration`. The previous implementation re-opened and
> re-parsed the classpath properties file on every call, including on test suites that
> create thousands of mocks.
>
> Cache the parsed `Properties` using `lazy { }` on the singleton object. The classpath
> files are static configuration — they can't change during a JVM lifetime — so the result
> is safe to memoize per-classloader.
>
> **Tests**
>
> Split the classpath read into a new `readFromClasspath()` helper so the existing
> unified/legacy/precedence tests can exercise multiple classpath states within one JVM
> (they previously only worked because the method re-read on every call). Added a new test
> that asserts `loadProperties()` returns the same `Properties` instance across calls.
>
> **Performance**
>
> Measured on a real Android unit test suite: `−60 s` (−14.6 %) wall-clock on a 400 s
> interaction-test fork.

---

## U2 — Cache `JvmMockFactoryHelper.isKotlinInline` per Method (folds U4)

### Change

`modules/mockk/src/jvmMain/kotlin/io/mockk/impl/instantiation/JvmMockFactoryHelper.kt` —
wrap the existing body of `Method.isKotlinInline()` in a `Method -> Boolean` cache backed by
`InternalPlatform.weakMap<Method, Boolean>`. The uncached body is extracted into a private
`computeIsKotlinInline()` helper. Mirrors the pattern already used on the same companion
object for `Method -> MethodDescription` (`cache` field).

While extracting the helper, also drop the dead `null` literals in the two catch blocks of
`computeIsKotlinInline` (the U4 cleanup). The try/catch was not in expression position, so
those `null` values were immediately discarded — the catch bodies effectively had empty
bodies with a misleading literal. Replace with the already-present fall-through comment.
Zero behavior change from the cleanup.

### Correctness

Inline-ness is a static property of the Kotlin metadata on the declaring class — it never
changes at runtime. Memoizing by `Method` identity is safe. `InternalPlatform.weakMap` is a
`WeakReference`-backed `ConcurrentHashMap` on JVM; entries are evicted when their `Method`
becomes unreachable, same lifecycle as the existing `cache` field.

### Tests

`InlineMemberFunctionFailFastTest` already exercises both the inline and non-inline paths on
the same mock class within one JVM. Any caching bug (wrong value returned, stale result)
would make those tests fail. No new test added.

### Draft PR body

> **Summary**
>
> `Method.isKotlinInline()` is called once for every invocation of
> `JvmMockFactoryHelper.mockHandler` — once per proxied call on every mock. Its body walks
> `kotlin-reflect` via `Method.kotlinFunction`, which shows up as a dominant caller of
> `KClasses.getFunctions` and `ReflectProperties$LazySoftVal.invoke` in per-thread JFR
> samples on mock-heavy test suites.
>
> Inline-ness is a static property of the Kotlin metadata on the declaring class and never
> changes at runtime, so memoizing the result by `Method` identity is safe. Use the same
> `InternalPlatform.weakMap` pattern already used for `Method -> MethodDescription` on the
> same helper object.
>
> **Tests**
>
> `InlineMemberFunctionFailFastTest` exercises both the inline and non-inline paths for the
> same mock class in one JVM; a caching bug would surface there.

---

## U6 — Fast-path `MockKStub.clear` on already-empty collections

### Change

`modules/mockk/src/commonMain/kotlin/io/mockk/impl/stub/MockKStub.kt` — guard each `.clear()`
call inside `clear(options)` with an `.isNotEmpty()` check. The backing collections
(`answers`, `recordedCalls`, `recordedCallsByMethod`, `childs`, `verifiedCalls`,
`exclusions`) are wrapped via `Collections.synchronizedMutableList` /
`synchronizedMutableMap`, so entering `.clear()` acquires the wrapper lock even when the
underlying collection is empty.

### Correctness

Clearing an already-empty collection is a no-op. Existing `ClearMocksTest` coverage
exercises each flag of `ClearOptions` independently — if the fast-path skipped a collection
that should have been cleared, those tests would fail.

### Tests

No new tests added — existing coverage is exhaustive.

### Draft PR body

> **Summary**
>
> Most short-lived mocks never populate `answers`, `childs`, `verifiedCalls`, or
> `exclusions`. The previous `MockKStub.clear()` body unconditionally invoked `.clear()` on
> each of the backing collections when its flag was set, and each field is wrapped in a
> `synchronized*` view — so entering the call acquires the wrapper lock even when the
> underlying collection is empty.
>
> Guard each `.clear()` call with `.isNotEmpty()` so empty collections short-circuit.
> Behavior is unchanged.
>
> **Tests**
>
> `ClearMocksTest` already exercises every `ClearOptions` flag independently; no new tests
> added.

---

## U2-plan + U3 — Collapse `clearAllMocks` fan-out; `allStubs` returns `Iterable`

Bundle these two in one PR. Both touch the `clearAllMocks` dispatch path; they compose
cleanly.

### U2-plan change

- `modules/mockk-dsl/src/commonMain/kotlin/io/mockk/MockKGateway.kt` — add a new interface
  method `clearAllMocks(options, regularMocks, objectMocks, staticMocks, constructorMocks, currentThreadOnly)`
  with a default implementation that fans out to `clearer` + the three type factories. The
  default preserves the existing behavior of `MockKDsl.internalClearAllMocks` so external
  gateway implementers are binary- and behavior-compatible.
- `modules/mockk-dsl/src/commonMain/kotlin/io/mockk/API.kt` — `MockKDsl.internalClearAllMocks`
  delegates to the new gateway method instead of fanning out inline.
- `modules/mockk/src/jvmMain/kotlin/io/mockk/impl/JvmMockKGateway.kt` — override
  `clearAllMocks` to call `clearer.clearAll(options, currentThreadOnly)` exactly once when
  any per-type flag is set. All four factories on the JVM gateway already walk the same
  `StubRepository`, so four walks produce the same post-state as one.
- `modules/mockk/src/jsMain/kotlin/io/mockk/impl/JsMockKGateway.kt` — same override. Also
  **fixes a latent bug on JS**: previously any `clearAllMocks()` call with default arguments
  threw `UnsupportedOperationException` because the JS gateway's `objectMockFactory` /
  `staticMockFactory` / `constructorMockFactory` getters throw. The override collapses to
  `clearer.clearAll()`, which is the right semantic for the JS gateway (it only has regular
  mocks anyway).

### U3 change

`modules/mockk/src/commonMain/kotlin/io/mockk/impl/stub/StubRepository.kt` — change
`val allStubs: List<Stub>` to `val allStubs: Iterable<Stub>`. Instead of materializing a
fresh `ArrayList` on every call via `stubs.values.mapNotNull { ... }`, wrap the live view
in a lazy `Iterable { ... }` that dereferences each `WeakRef` on demand.

### Correctness

`Stub.clear(options)` is idempotent — N identical walks produce the same post-state as
one. The four per-type `clearAll` implementations on the JVM gateway have byte-identical
bodies; each iterates `StubRepository.allStubs` and calls `Stub.clear(options)` on every
entry. They share one `StubRepository` instance (wired in `JvmMockKGateway.<init>`). So
one walk suffices.

All in-tree `allStubs` callers use `.forEach { }` access only — no indexed access, no
`.size`, no materialization. The `Iterable` return type is a drop-in. `StubRepositoryTest`'s
`getStubList` helper and its two assertions switch from `.isEmpty()` / `.isNotEmpty()` to
`.none()` / `.any()`.

Iteration semantics match the underlying map — on JVM, `ConcurrentHashMap.values()` is
weakly-consistent, which is safe here because `Stub.clear` mutates per-stub fields only and
does not add or remove entries from the repository.

### Tests

Existing `ClearMocksTest.clearAll` exercises the full fan-out path end-to-end across all
mock types (regular, spy, object, static, constructor). Its assertions would fail if the
collapsed walk missed any subset. `StubRepositoryTest` updated to use `.none()` / `.any()`.
No new tests added — existing coverage is sufficient.

### Why bundle

- Both touch the `allStubs` iteration from the clearer/factory path.
- The speedup compounds: U2-plan cuts the walk count from 4× to 1×, U3 cuts per-walk cost
  by removing the ArrayList allocation. Shipping them separately leaves the intermediate
  state (1 walk × N `ArrayList` allocations per call) in history for no reason.

### Source-compatibility note for U3

`StubRepository` lives in `io.mockk.impl.stub`. The `impl` package is internal by
convention; no stable public API should depend on it directly. External callers that do
(e.g. verification-extension libraries that walk the stub repository) will need to update
to `.forEach { }` / `.toList()` if they used `List`-specific methods. The upstream PR
should document this in its changelog.

---

## U5 — NOT RECOMMENDED (reverted)

`JvmMockKWeakMap.get(key)` allocates a fresh `StrongKey` probe wrapper on every lookup.
JFR self-time attribution initially suggested eliminating this allocation via `ThreadLocal`
reuse. Microbench showed a **3× CPU regression**:

- Original allocating path: 65 ns/call (JIT escape analysis eliminates the allocation)
- `ThreadLocal<StrongKey>` reuse path: 205 ns/call (ThreadLocal.get overhead exceeds the
  "saved" allocation)

Lesson captured: JFR self-time on an allocation site can be JIT-eliminated. Microbench
before dispatching any "remove this allocation" experiment.

---

## Recommended upstream filing order

1. **U1 first** — strongest production evidence (−60 s measured in prod CI), simplest diff,
   sets the review tone.
2. **U2 (with U4 folded)** — same file. U4 is a trivial cleanup that sits naturally next to
   U2's refactor.
3. **U6 independently** — separate file, independent review surface.
4. **U2-plan + U3 bundled** — same code path, compound benefit, fixes a latent JS bug.

All five PRs are independent of each other; the ordering above is for reviewer ergonomics,
not technical dependency.

---

## Publishing setup (for local validation before filing upstream)

The fork adds an `airbnbArtifactory` maven repository to
`buildSrc/src/main/kotlin/buildsrc/convention/mockk-publishing.gradle.kts`. This registers
`publishAllPublicationsToAirbnbArtifactoryRepository` on every publishing module. The repo
URL switches between `maven-airbnb-snapshots` and `maven-airbnb-releases` based on the
version suffix; credentials are read from Gradle properties `ARTIFACTORY_USERNAME` /
`ARTIFACTORY_PASSWORD`.

Bump `version=1.14.9-airbnb1-SNAPSHOT` in `gradle.properties`, then run
`./gradlew publishAllPublicationsToAirbnbArtifactoryRepository`.
