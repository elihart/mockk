# Configuration-cache microbenchmark results

Recorded on 2026-10-14: macOS arm64, Corretto 17.0.20.1, JMH 1.37, Robolectric 4.16.1.
Three independent JVM forks per warm/shared case; eight fresh JVMs per first-call case.
These are configuration-construction measurements, not complete mock creation or test-suite timings.

The two upstream columns are separate runs before and after the cache experiments, not a confidence interval.
The snapshot column is the proposed cache; Airbnb returns one shared mutable result.

## Repeated construction: nanoseconds per operation

| Fixture | Upstream first | Upstream repeat | Proposed cache | Airbnb shared result |
|---|---:|---:|---:|---:|
| jar-missing | 6,683.5 | 7,431.6 | 51.7 | 44.8 |
| jar-small | 6,895.4 | 7,031.0 | 93.1 | 45.6 |
| sandbox-missing | 14,658.2 | 13,298.4 | 50.9 | 42.2 |
| sandbox-small | 10,802.3 | 10,133.5 | 78.0 | 49.5 |
| sandbox-large | 33,933.3 | 32,781.1 | 3,163.7 | 52.1 |

## Repeated construction: allocated bytes per operation

| Fixture | Upstream first | Upstream repeat | Proposed cache | Airbnb shared result |
|---|---:|---:|---:|---:|
| jar-missing | 9,072 | 9,107 | 632 | 424 |
| jar-small | 18,723 | 18,694 | 744 | 424 |
| sandbox-missing | 17,406 | 17,408 | 624 | 424 |
| sandbox-small | 22,715 | 22,680 | 744 | 424 |
| sandbox-large | 63,286 | 63,278 | 13,272 | 424 |

## Four threads sharing one loader: nanoseconds per operation

| Fixture | Upstream first | Upstream repeat | Proposed cache | Airbnb shared result |
|---|---:|---:|---:|---:|
| sandbox-small | 22,077.3 | 21,182.7 | 584.2 | 66.2 |
| sandbox-missing | 20,488.8 | 19,942.7 | 505.8 | 54.0 |

## Four threads sharing one loader: allocated bytes per operation

| Fixture | Upstream first | Upstream repeat | Proposed cache | Airbnb shared result |
|---|---:|---:|---:|---:|
| sandbox-small | 22,707 | 22,696 | 744 | 448 |
| sandbox-missing | 17,371 | 17,352 | 632 | 424 |

## First-call distributions

Median milliseconds [minimum, maximum], eight samples per cell.

| Fixture | Upstream first | Upstream repeat | Proposed cache | Airbnb shared result |
|---|---:|---:|---:|---:|
| firstConfiguration / jar-missing | 11.737 [11.645, 11.960] | 11.525 [11.242, 12.269] | 11.336 [11.173, 11.740] | 12.221 [11.557, 19.405] |
| firstConfiguration / jar-small | 12.230 [11.923, 12.412] | 12.496 [11.872, 13.671] | 11.895 [11.723, 12.325] | 13.471 [12.413, 23.059] |
| firstConfiguration / sandbox-missing | 13.226 [12.991, 13.383] | 13.145 [13.021, 13.313] | 12.736 [12.449, 12.940] | 14.201 [13.509, 18.440] |
| firstConfiguration / sandbox-small | 13.652 [13.386, 13.881] | 13.338 [13.112, 13.697] | 13.049 [12.934, 13.293] | 14.635 [13.191, 14.953] |
| firstUse / jar-missing | 13.836 [13.646, 13.932] | 13.573 [13.382, 13.922] | 14.618 [14.248, 15.366] | 16.662 [15.503, 22.480] |
| firstUse / jar-small | 14.159 [14.058, 14.601] | 14.922 [13.781, 21.001] | 15.349 [14.916, 16.242] | 17.105 [16.229, 34.089] |
| firstUse / sandbox-missing | 19.355 [19.100, 19.641] | 19.483 [18.718, 20.737] | 20.030 [19.277, 20.945] | 22.914 [20.637, 24.720] |
| firstUse / sandbox-small | 19.093 [18.917, 20.049] | 19.118 [18.690, 19.915] | 20.589 [20.094, 21.811] | 24.146 [23.250, 26.258] |

## Reading these results

- Repeated construction avoids resource lookup and parsing after the first successful read. The larger file still needs a larger copy.
- For two file entries in the sandbox fixture, independent results add about 29 ns and 320 B versus Airbnb sharing. With 202 entries (200 synthetic), they add about 3.11 microseconds and 12,848 B.
- Four shared threads increase the small-file copying overhead to about 518 ns versus Airbnb. Properties.clone is synchronized on the shared source; this is a plausible cause, not a measured breakdown.
- There is no demonstrated first-call improvement. For sandbox-small firstUse, proposed-cache median was 20.589 ms versus 19.093/19.118 ms upstream. These broad first-operation diagnostics do not isolate parsing/copying and are not total JVM startup.
- Allocations cover configuration construction, not just the loader. They are not retained or peak memory.
- Files remain fixed after the first successful lookup, including absence. These gains do not preserve runtime file reloading.
- See [method and reproduction instructions](README.md) and [raw results](results/jdk17). The figures here are historical JDK 17 results, not fresh measurements from the portable driver.
