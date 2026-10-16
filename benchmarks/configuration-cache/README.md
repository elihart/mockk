# MockK configuration-cache benchmark

This measures the cost of constructing `RestrictMockkConfiguration` with three
implementations of the default file loader:

- **Upstream:** find and parse the file on every call.
- **Proposed cache:** read once, then return an independent mutable copy.
- **Airbnb control:** read once and return the same mutable result. This is a
  comparison point, not a recommended ownership model.

The proposed cache keeps the first successful lookup, including finding no file.
It intentionally stops observing later file changes. The benchmark does not
resolve whether that behavior is appropriate for upstream MockK.

[Results](RESULTS.md) include time, allocations, shared-thread cases and first-use
distributions. The large repeated-call gains are **not** whole-suite speedups.

## Run it

Requirements: macOS or Linux, a full Git clone of MockK containing the pinned upstream commit,
Python 3.9+, JDK 17 or newer, and access to the public repositories used by MockK's Gradle
build. Use JDK 17 to match the archived results. No Android SDK or emulator is
required for these JVM benchmarks. The wrapper downloads Gradle and build
dependencies if needed; `--offline` is optional only after those downloads.

This directory is intended for `benchmarks/configuration-cache/` on a separate
benchmark branch in the fork, not for the upstream production PR's diff.
From the root of that clone:

```sh
# Set JAVA_HOME to your JDK installation before running these commands.
python3 benchmarks/configuration-cache/test_runner.py
python3 benchmarks/configuration-cache/summarize.py --check

# Check that all cases build and execute. These short runs are NOT performance results.
python3 benchmarks/configuration-cache/run.py --smoke --output ../mockk-benchmark-smoke

# Run the measured protocol. Use a new output directory for every run.
python3 benchmarks/configuration-cache/run.py --output ../mockk-benchmark-results
```

If using a copy of this directory outside that clone, add `--source-repo /path/to/mockk`
to `run.py`. The driver never switches branches, edits your checkout, publishes
artifacts, or uploads build scans. It creates a fresh source tree for each arm
from Git's pinned archive, overlays the loader/fixture files, and runs Gradle and
measurement processes sequentially. Build tasks may reuse Gradle's dependency and
build caches; measurement JVMs are always fresh. Source trees remain under the
output directory for inspection. An existing nonempty output directory is refused.

The default order is upstream, proposed cache, Airbnb control, then unchanged
upstream again. A full run starts 4 × (15 warm + 6 shared + 64 first-call) measurement
JVMs. Timed warmup/measurement alone takes about 11 minutes; builds and JVM starts
add more time. Leave the machine otherwise idle. To run a subset:

```sh
python3 benchmarks/configuration-cache/run.py --variants upstream snapshot \
    --phases warm --output ../mockk-benchmark-warm
```

Each arm records build/measurement logs, raw JMH JSON, runtime classpath, source
hashes and command metadata. `run.json` says whether it was a smoke run and whether
it completed. A failed build or fork stops the driver. New output can contain local
paths; review it before sharing. The portable runner's new measurements are not
mixed into the historical tables automatically.

## What is timed

The timed method is deliberately small:

```java
@Benchmark
public RestrictMockkConfiguration constructConfiguration() {
    return new RestrictMockkConfiguration(fixture.propertiesLoader());
}
```

See the exact [benchmark](src/io/mockk/performance/ClasspathConfigurationBenchmark.java),
[resource fixture](src/io/mockk/performance/ConfigurationClasspathFixture.java),
and [first-call benchmark](src/io/mockk/performance/ColdConfigurationBenchmark.java).
JMH consumes the returned object. The code invokes MockK's actual compiled classes,
not a separately reimplemented parser or configuration class.

Before timing, the fixture creates 24 marker-only JARs, a configuration JAR, and a
loader containing MockK's built core JAR. The small file has two entries; the larger
file adds 200 entries (roughly 6 KiB total). The missing case contains no MockK
configuration file. A guard rejects parent-visible settings that could shadow the
fixture. The marker JARs are tiny fixtures, not a model of Airbnb dependencies.

There are ordinary URLClassLoader cases and genuine Robolectric 4.16.1
SandboxClassLoader cases. The latter search the benchmark runtime classpath before
the fixture provider. The historical runtime had 36 classpath entries; compiling
only this published subset may change class directories, but retains the same
dependencies. This is **not** a Robolectric Android test runner or a complete
mock-creation benchmark.

- **Warm:** load settings in setup; measure repeated configuration construction.
  Three JVM forks per case, three one-second warmups and five one-second measurements.
- **Shared:** the same protocol with four threads sharing one loader. Scores are
  time per operation, not a sum across threads.
- **First call:** eight fresh JVMs per case, no warmup and one timed invocation.
  `firstConfiguration` binds the loader object before timing; `firstUse` also times
  loading/binding that object. Both include first resource access and configuration
  initialization. They exclude fixture creation and process launch. Filesystem
  caches are not cleared. Do not subtract these independent distributions to infer
  an isolated initialization cost.

All forks use a fixed 256 MiB heap. Warm/shared phases use JMH's GC profiler;
allocated bytes cover the whole measured construction, not just the loader.
First-call allocations are not measured.

## Source and result provenance

The benchmark archives upstream commit
`ae6acb84c5adbc5e02200e6dcd59ec07f660bcf9`, the base used for the recorded results.
Only the loader differs between arms. Exact fixture/loader revisions and SHA-256
hashes are in [provenance.json](provenance.json); the driver checks them before
building. Source snapshots are provided so the experiment does not depend on
unpublished research branches.

The proposed loader's hash is
`a124e36e4faca15c16bcb92499e3cfa6db58ee314885b21e5a7bbbd4f2820100`.
It differs from the PR candidate only in comments. The candidate is based on
newer upstream `c6e1c7bee6e15637e35bc7c7565607eddc719292` and preserves its existing
comments; this snapshot preserves the exact measured source. The historical
measurements were not rerun on that newer base. These results used Corretto
17.0.20.1 on macOS arm64, not the JDK 25 used for the separate Airbnb test-suite comparison.

The Java fixture files are unchanged from the recorded experiment. The portable
driver replaces the original local runner with JMH CLI calls using the same
measurement options. It builds only the classpath/first-call fixture subset and
does not run the separate changing-in-memory-stream experiment or rereading
prototype. That is a reproduction aid, not a claim of a byte-identical historical
build or identical future timing.

[Archived JMH JSON](results/jdk17) retains all classpath warm/shared and first-call
cases, fork samples, reported uncertainty and allocation data. Warm results omit
the separate changing-in-memory-stream experiment. The only per-case metadata edit
replaces the local Java executable path with `<JAVA_HOME>/bin/java`; numerical
fields are unchanged. The provenance file records hashes of the original files
and published copies. `summarize.py` verifies the published hashes and regenerates
the tables from those copies.

These local results show repeated configuration work becoming cheaper, not a
portable startup improvement, a universal copying cost, or a whole-suite allocation
reduction. In particular, larger settings and shared-thread contention increase
the copying cost. See the full results rather than only the smallest warm case.
