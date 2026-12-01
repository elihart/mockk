# Claude operator notes — Airbnb MockK fork

This file is for Claude Code sessions working in this fork. The user-facing description of
the fork lives in `AIRBNB_README.md`. Read that first for context on what this fork is and
why it exists.

## Repository layout (only the parts you'll touch)

- `modules/mockk/` — pure Kotlin MockK runtime. Gateway, stub repository, instantiation,
  static-mock factory.
- `modules/mockk-agent/` — JVM agent (`JvmMockKAgentFactory`, ByteBuddy `InliningClassTransformer`,
  retransform machinery).
- `modules/mockk-agent-api/` — common interfaces for agent factories. Where any new
  public surface added on top of upstream lives.
- `modules/mockk-agent-android/` — Android-side agent. Mirrors JVM changes for Robolectric.
- `buildSrc/src/main/kotlin/buildsrc/convention/mockk-publishing.gradle.kts` — registers the
  `airbnbArtifactory` publishing repo.
- `docs/airbnb/` — Airbnb-specific docs, e.g. upstream-PR drafts.
- `AIRBNB_README.md` — fork description.
- `CLAUDE.md` — this file.

## Branch hygiene

- **Never commit to `master`.** It mirrors upstream and must stay fast-forwardable from
  `mockk/mockk:master`. If the user asks for a "rebase on upstream," they mean rebase
  `airbnb` onto `master` after fast-forwarding `master` from upstream.
- All Airbnb work lands on `airbnb`. Subject prefix `[airbnb]` is required so commits are
  visually separable from upstream history in `git log --oneline`.
- Each `[airbnb] U<N>: ...` commit must be cherry-pickable in isolation onto upstream
  master. If a change has multiple concerns, split it into multiple `U<N>` commits.

## Remotes (in `/Users/elihart/repos/mockk`)

- `origin` → `https://github.com/mockk/mockk.git` (upstream, read-only — push goes there
  ONLY for upstream PRs from `airbnb-fork` style topic branches, which is rare)
- `airbnb-fork` → `git@github.com:elihart/mockk.git` (the personal-namespace fork that hosts
  this `airbnb` branch right now)

When the user asks to "push," they mean to `airbnb-fork`. Local `airbnb` is set up to track
`airbnb-fork/airbnb`.

## How to publish a SNAPSHOT (manual; CI does NOT publish for us)

Apps CI consumes `1.14.13-airbnb<N>-SNAPSHOT` from the airbnb internal Maven repo, which is
populated **only by manual local Gradle invocation**. Steps:

1. Bump `version` in `gradle.properties` to the next `1.14.13-airbnb<N>-SNAPSHOT`.
2. From the fork root:
   ```
   ANDROID_HOME=/Users/elihart/Library/Android/sdk \
     ./gradlew publishAllPublicationsToAirbnbArtifactoryRepository
   ```
3. Verify the artifact lands at:
   `https://artifactory.d.musta.ch/artifactory/maven-airbnb-snapshots/io/mockk/mockk/1.14.13-airbnb<N>-SNAPSHOT/`
4. In the apps repo, bump `mockkVersion` in `android/dependencies.gradle` and update both
   lockfiles (`android/airbnb/gradle.lockfile`, `android/airbnb/formattedLockFile.yaml`).

If CI fails to resolve the artifact at `:buildSrc` time, the SNAPSHOT didn't actually land
— re-run `publishAllPublicationsToAirbnbArtifactoryRepository`. Apps CI does NOT trigger
fork CI; the publish step is on the human (or Claude).

## What you'll typically be asked to do

### Add a new optimization
1. Identify the hot path from a CI JFR profile (the apps repo carries the canonical
   tooling — don't try to profile from this fork).
2. Add a `[airbnb] U<N>: <one-line summary>` commit to `airbnb`. Keep it small; one
   mechanism per commit.
3. Update `docs/airbnb/r<round>-upstream-drafts.md` with a draft upstream PR body for the
   change (correctness argument + test strategy + microbench if applicable).
4. Bump `gradle.properties` version to a new `airbnb<N+1>-SNAPSHOT` and publish (above).
5. The apps-side wiring is a separate worktree on `airbnb/apps`; don't try to build apps
   from here.

### Add a correctness fix (multi-classloader)
Same shape as an optimization, but spend extra effort writing the rationale comment in the
modified file itself — the existing U8/U9 comments in `JvmMockKAgentFactory.init` and
`JvmStaticMockFactory.staticMockk` are the model. Future readers (including future Claude
sessions and upstream reviewers) need to be able to reconstruct the failure mode without
reading the apps repo.

### Pull in upstream changes
1. `git fetch origin master`
2. Fast-forward `master`: `git checkout master && git merge --ff-only origin/master`
3. Rebase `airbnb` onto the new master: `git checkout airbnb && git rebase master`
4. Resolve any conflicts manually. The Airbnb commits should mostly stack cleanly on top
   of new upstream changes; if conflicts touch our patched files, take care to preserve
   both upstream's intent and the airbnb correctness invariants.
5. Force-push to `airbnb-fork`: `git push --force-with-lease airbnb-fork airbnb`
6. Cut a new SNAPSHOT and update apps.

## Build / test commands

- **Build verification**: `ANDROID_HOME=/Users/elihart/Library/Android/sdk ./gradlew assemble`
  (the Android agent module needs `ANDROID_HOME` even on macOS).
- **Run all tests**: `./gradlew test` — expect this to take a few minutes. The U8/U9
  multi-classloader fixes don't have unit-test coverage in this repo (the failure mode
  requires a Robolectric Sandbox); their validation is the apps-side CI green build.
- **Microbench gate** for new optimizations: write a `@Disabled` JUnit class with a `main`
  entry that drives the hot path through ByteBuddy-generated synthetic classes, so
  spec-map fast paths and JIT escape analysis can't mask the delta. Microbench before
  filing any "remove this allocation" / "avoid this STW" experiment — JFR self-time on
  an allocation site can be JIT-eliminated, and a microbench is the only way to tell.

## Hard-won lessons from the optimization rounds

These are not in the apps-side memory because they're MockK-internal.

1. **`mockkStatic + retransform` only adds work if the spec changes.**
   `ClassTransformationSpecMap.applyTransformation` checks `sameTransforms`; when only the
   counter ticks (e.g. the second `mockkStatic(X)` call from a different gateway), it skips
   the actual `Instrumentation.retransformClasses(...)`. So "always re-run the install body"
   (U9) is cheap — the STW pause is gated separately.

2. **`SpyKStub.defaultAnswer` falls through to the real method.** This is the foundation for
   the apps-side R7-A3 optimization (drop `unmockkAll()` at @AfterClass). A stub-less proxy
   is observationally equivalent to no proxy modulo one method-handle hop. If you find
   yourself reasoning about whether to leave a JVMTI proxy installed across test class
   boundaries, default to "leave it" and let the stub-clear handle correctness.

3. **`unmockkAll()` is the dominant retransform driver in lifecycle hooks.** Every static
   mock the test class registered triggers an `Instrumentation.retransformClasses` STW
   pause when its cancellation lambda runs. If you see a hot `RedefineClasses` count and the
   stack trace ends in `unmockkAll()`, the lever is "stop calling it" before it's "batch the
   retransforms."

4. **`MockKAgentFactory` is loaded from the parent classloader under Robolectric.** This is
   why JVM-wide singletons on `JvmMockKAgentFactory` (U8) work despite the gateway being
   loaded from N classloaders. Adding `doNotAcquirePackage("io.mockk.proxy.")` is what
   Robolectric's `AndroidConfigurer.configure` sets by default — the apps repo would need
   to actively break this for the assumption to fail.

5. **Comments-only commits matter for upstream PRs.** Once an Airbnb patch is filed
   upstream, the comment block IS the PR review surface. Spend disproportionate effort on
   the why/how-to-apply structure (see U8/U9 for the model). Future readers in 5 years
   will reconstruct the failure mode entirely from those comments.

6. **The fork is a temporary stop, not a permanent home.** Every `[airbnb] U<N>:` commit
   should have a corresponding upstream PR planned or filed. Track upstream PR status in
   `docs/airbnb/r<round>-upstream-drafts.md` and remove the local patch once it lands.

## When in doubt

- If a change is purely about the apps repo's MockK *consumption*, do NOT modify this
  fork — modify the apps repo's wiring instead.
- If a change requires a fork patch AND apps-side wiring, do them as parallel commits
  on the two repos with cross-references in the commit messages.
- If you're not sure whether a behavior is upstream MockK or an Airbnb patch, run
  `git log --grep='\[airbnb\]' --oneline` to inventory our changes; anything else is
  upstream and should be filed against `mockk/mockk` directly.
