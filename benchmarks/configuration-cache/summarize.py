#!/usr/bin/env python3
"""Generate the historical tables from JMH samples, without selecting a baseline."""

import argparse
import hashlib
import json
from pathlib import Path
import statistics


PACKAGE = Path(__file__).resolve().parent
VARIANTS = ("upstream", "upstream-repeat", "snapshot", "airbnb")
LOOKUPS = ("jar-missing", "jar-small", "sandbox-missing", "sandbox-small", "sandbox-large")


def verify_archived_results(root, provenance):
    for variant, phases in provenance["historicalResults"].items():
        for phase, recorded in phases.items():
            path = root / variant / (phase + ".json")
            if hashlib.sha256(path.read_bytes()).hexdigest() != recorded["publicSha256"]:
                raise ValueError("Archived result hash differs: " + variant + "/" + phase)


def load_results(root, variant, phase):
    rows = json.loads((root / variant / (phase + ".json")).read_text())
    return {(r["benchmark"].rsplit(".", 1)[-1], r["params"]["lookup"]): r for r in rows}


def report(root):
    results = {(v, p): load_results(root, v, p) for v in VARIANTS for p in ("warm", "shared", "cold")}
    lines = ["# Configuration-cache microbenchmark results", "",
             "Recorded on 2026-10-14: macOS arm64, Corretto 17.0.20.1, JMH 1.37, Robolectric 4.16.1.",
             "Three independent JVM forks per warm/shared case; eight fresh JVMs per first-call case.",
             "These are configuration-construction measurements, not complete mock creation or test-suite timings.", "",
             "The two upstream columns are separate runs before and after the cache experiments, not a confidence interval.",
             "The snapshot column is the proposed cache; Airbnb returns one shared mutable result.", ""]
    headers = ["| Fixture | Upstream first | Upstream repeat | Proposed cache | Airbnb shared result |",
               "|---|---:|---:|---:|---:|"]
    for title, phase, metric in [("Repeated construction: nanoseconds per operation", "warm", "time"),
                                 ("Repeated construction: allocated bytes per operation", "warm", "allocation"),
                                 ("Four threads sharing one loader: nanoseconds per operation", "shared", "time"),
                                 ("Four threads sharing one loader: allocated bytes per operation", "shared", "allocation")]:
        lines += ["## " + title, ""] + headers
        lookups = LOOKUPS if phase == "warm" else ("sandbox-small", "sandbox-missing")
        for lookup in lookups:
            cells = []
            for variant in VARIANTS:
                row = results[variant, phase]["constructConfiguration", lookup]
                score = row["primaryMetric"]["score"] if metric == "time" else row["secondaryMetrics"]["gc.alloc.rate.norm"]["score"]
                cells.append(f"{score:,.1f}" if metric == "time" else f"{score:,.0f}")
            lines.append("| " + lookup + " | " + " | ".join(cells) + " |")
        lines.append("")
    lines += ["## First-call distributions", "", "Median milliseconds [minimum, maximum], eight samples per cell.", ""] + headers
    for operation in ("firstConfiguration", "firstUse"):
        for lookup in LOOKUPS[:-1]:
            cells = []
            for variant in VARIANTS:
                row = results[variant, "cold"][operation, lookup]
                values = [x / 1_000_000 for fork in row["primaryMetric"]["rawData"] for x in fork]
                if len(values) != 8:
                    raise ValueError("Expected eight independent first-call samples")
                cells.append(f"{statistics.median(values):.3f} [{min(values):.3f}, {max(values):.3f}]")
            lines.append("| " + operation + " / " + lookup + " | " + " | ".join(cells) + " |")
    lines += ["", "## Reading these results", "",
              "- Repeated construction avoids resource lookup and parsing after the first successful read. The larger file still needs a larger copy.",
              "- For two file entries in the sandbox fixture, independent results add about 29 ns and 320 B versus Airbnb sharing. With 202 entries (200 synthetic), they add about 3.11 microseconds and 12,848 B.",
              "- Four shared threads increase the small-file copying overhead to about 518 ns versus Airbnb. Properties.clone is synchronized on the shared source; this is a plausible cause, not a measured breakdown.",
              "- There is no demonstrated first-call improvement. For sandbox-small firstUse, proposed-cache median was 20.589 ms versus 19.093/19.118 ms upstream. These broad first-operation diagnostics do not isolate parsing/copying and are not total JVM startup.",
              "- Allocations cover configuration construction, not just the loader. They are not retained or peak memory.",
              "- Files remain fixed after the first successful lookup, including absence. These gains do not preserve runtime file reloading.",
              "- See [method and reproduction instructions](README.md) and [raw results](results/jdk17). The figures here are historical JDK 17 results, not fresh measurements from the portable driver.", ""]
    return "\n".join(lines)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Fail if RESULTS.md differs from the archived data")
    args = parser.parse_args()
    verify_archived_results(PACKAGE / "results/jdk17", json.loads((PACKAGE / "provenance.json").read_text()))
    text = report(PACKAGE / "results/jdk17")
    output = PACKAGE / "RESULTS.md"
    if args.check:
        if output.read_text() != text:
            raise SystemExit("RESULTS.md differs from archived JMH data")
        print("RESULTS.md matches archived JMH data")
    else:
        output.write_text(text)
