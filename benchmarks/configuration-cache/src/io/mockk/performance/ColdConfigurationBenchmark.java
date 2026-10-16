package io.mockk.performance;

import io.mockk.impl.restrict.RestrictMockkConfiguration;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.BenchmarkParams;

import java.util.concurrent.TimeUnit;

/** One invocation per fresh JVM; file creation and classpath construction are untimed. */
@State(Scope.Thread)
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 0)
@Measurement(iterations = 1, batchSize = 1)
@Fork(value = 8, jvmArgsAppend = {"-Xms256m", "-Xmx256m"})
public class ColdConfigurationBenchmark {
    @Param({"jar-missing", "jar-small", "sandbox-missing", "sandbox-small"})
    public String lookup;
    private ConfigurationClasspathFixture fixture;

    @Setup(Level.Trial)
    public void setup(BenchmarkParams parameters) throws Exception {
        fixture = new ConfigurationClasspathFixture(lookup, !parameters.getBenchmark().endsWith("firstUse"));
    }

    @TearDown(Level.Trial)
    public void cleanup() throws Exception {
        fixture.close();
    }

    @Benchmark
    public RestrictMockkConfiguration firstConfiguration() {
        return new RestrictMockkConfiguration(fixture.propertiesLoader());
    }

    @Benchmark
    public RestrictMockkConfiguration firstUse() throws Exception {
        return new RestrictMockkConfiguration(fixture.bindLoader());
    }
}
