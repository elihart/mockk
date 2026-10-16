#!/usr/bin/env python3
"""Build isolated upstream sources, then run JMH after Gradle has exited."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time


PACKAGE = Path(__file__).resolve().parent
BUILD = "test-modules/performance-tests/build.gradle.kts"
SOURCES = "test-modules/performance-tests/src/main/java/io/mockk/performance"
PHASES = ("warm", "shared", "cold")
VARIANTS = ("upstream", "snapshot", "airbnb", "upstream-repeat")


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verify_sources():
    provenance = json.loads((PACKAGE / "provenance.json").read_text())
    for variant, recorded in provenance["variants"].items():
        path = PACKAGE / "loaders" / (variant + ".kt")
        if sha256(path) != recorded["sha256"]:
            raise ValueError("Loader differs from the recorded source: " + variant)
    for name, recorded in provenance["fixtureSources"].items():
        if sha256(PACKAGE / "src/io/mockk/performance" / name) != recorded["sha256"]:
            raise ValueError("Fixture differs from the measured source: " + name)
    return provenance


def jmh_arguments(phase, output, smoke, java):
    if phase == "cold":
        pattern = ".*ColdConfigurationBenchmark.*"
        options = []
    elif phase == "shared":
        pattern = ".*ClasspathConfigurationBenchmark.*constructConfiguration"
        options = ["-p", "lookup=sandbox-small,sandbox-missing", "-t", "4", "-prof", "gc"]
    else:
        pattern = ".*ClasspathConfigurationBenchmark.*constructConfiguration"
        options = ["-prof", "gc"]
    options += ["-jvm", str(java), "-foe", "true", "-rf", "json", "-rff", str(output)]
    if smoke:
        options += ["-f", "1", "-wi", "0", "-i", "1", "-r", "100ms"]
    return [pattern] + options


def run_logged(command, cwd, log, records):
    records.append({"command": list(map(str, command)), "directory": str(cwd), "log": str(log)})
    start = time.monotonic()
    with log.open("w") as stream:
        result = subprocess.run(command, cwd=cwd, stdout=stream, stderr=subprocess.STDOUT)
    records[-1].update(exitCode=result.returncode, seconds=time.monotonic() - start)
    if result.returncode:
        raise RuntimeError("Command failed; see " + str(log))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path, help="New or empty directory; never overwrites a run")
    parser.add_argument("--source-repo", type=Path, help="Git clone containing the pinned upstream commit; defaults to this clone")
    parser.add_argument("--smoke", action="store_true", help="One short fork per case; execution check, NOT performance evidence")
    parser.add_argument("--offline", action="store_true", help="Only if Gradle and dependencies are already downloaded")
    parser.add_argument("--variants", nargs="+", choices=VARIANTS, default=list(VARIANTS))
    parser.add_argument("--phases", nargs="+", choices=PHASES, default=list(PHASES))
    args = parser.parse_args()
    provenance = verify_sources()
    for name in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"):
        if os.environ.get(name):
            raise ValueError("Unset " + name + " so injected JVM options do not change the comparison")
    if not os.environ.get("JAVA_HOME"):
        raise ValueError("Set JAVA_HOME to the JDK to measure (17 for the archived results)")
    java = Path(os.environ["JAVA_HOME"]).resolve() / "bin/java"
    if not java.is_file():
        raise ValueError("JAVA_HOME has no bin/java")
    repo = (args.source_repo or PACKAGE).resolve()
    repo = Path(subprocess.check_output(["git", "-C", str(repo), "rev-parse", "--show-toplevel"], text=True).strip())
    base = provenance["baseRevision"]
    subprocess.run(["git", "-C", str(repo), "cat-file", "-e", base + "^{commit}"], check=True)
    output = args.output.resolve()
    if output.exists() and any(output.iterdir()):
        raise ValueError("Output must be empty: " + str(output))
    if len(set(args.variants)) != len(args.variants) or len(set(args.phases)) != len(args.phases):
        raise ValueError("Duplicate variants/phases would overwrite results")
    output.mkdir(parents=True, exist_ok=True)
    records = []
    metadata = {
        "completed": False, "smokeOnly": args.smoke, "sourceBase": base,
        "javaVersion": subprocess.check_output([str(java), "-version"], stderr=subprocess.STDOUT, text=True),
        "platform": sys.platform, "machine": os.uname().machine,
        "variants": args.variants, "phases": args.phases, "commands": records,
    }
    try:
        archive = output / "upstream.tar"
        subprocess.run(["git", "-C", str(repo), "archive", "--format=tar", "--output=" + str(archive), base], check=True)
        for variant in args.variants:
            print("Preparing " + variant, flush=True)
            directory = output / variant
            work = directory / "source"
            work.mkdir(parents=True)
            # The archive is created locally from the pinned commit, never a downloaded tarball.
            subprocess.run(["tar", "-xf", str(archive), "-C", str(work)], check=True)
            implementation = "upstream" if variant == "upstream-repeat" else variant
            loader = work / provenance["loaderPath"]
            shutil.copyfile(PACKAGE / "loaders" / (implementation + ".kt"), loader)
            (work / SOURCES).mkdir(parents=True, exist_ok=True)
            for source in (PACKAGE / "src/io/mockk/performance").glob("*.java"):
                shutil.copyfile(source, work / SOURCES / source.name)
            with (work / BUILD).open("a") as build:
                build.write((PACKAGE / "gradle-additions.gradle.kts").read_text())
            (directory / "source.json").write_text(json.dumps({
                "baseRevision": base, "loaderSha256": sha256(loader),
                "fixtures": {p.name: sha256(p) for p in (work / SOURCES).glob("*.java")},
            }, indent=2) + "\n")
            classpath_file = directory / "runtime-classpath.txt"
            gradle = [str(work / "gradlew"), "--no-daemon", "--max-workers=2", "--no-configuration-cache", "--no-scan",
                      "-Dorg.gradle.jvmargs=-Xmx768m -XX:MaxMetaspaceSize=512m",
                      "-Pkotlin.compiler.execution.strategy=in-process",
                      ":test-modules:performance-tests:configurationValidationClasspath",
                      "-PconfigurationValidationClasspathOutput=" + str(classpath_file)]
            if args.offline:
                gradle.append("--offline")
            run_logged(gradle, work, directory / "build.log", records)
            classpath = classpath_file.read_text().strip()
            if not classpath:
                raise ValueError("Gradle returned an empty runtime classpath")
            for phase in args.phases:
                print("Measuring " + variant + " / " + phase + (" (smoke only)" if args.smoke else ""), flush=True)
                command = [str(java), "-Xms256m", "-Xmx256m", "-cp", classpath, "org.openjdk.jmh.Main"]
                command += jmh_arguments(phase, directory / (phase + ".json"), args.smoke, java)
                run_logged(command, work, directory / (phase + ".log"), records)
                cases = json.loads((directory / (phase + ".json")).read_text())
                expected = {"warm": 5, "shared": 2, "cold": 8}[phase]
                if len(cases) != expected:
                    raise ValueError("Unexpected number of JMH cases in " + variant + "/" + phase)
                if any(not c["primaryMetric"]["rawData"] for c in cases):
                    raise ValueError("Missing fork samples")
        metadata["completed"] = True
    finally:
        (output / "run.json").write_text(json.dumps(metadata, indent=2) + "\n")
    print("Complete. " + ("Smoke results are not performance evidence. " if args.smoke else "") + str(output), flush=True)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, RuntimeError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
