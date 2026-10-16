package io.mockk.performance;

import io.mockk.impl.restrict.RestrictMockkConfiguration;
import org.openjdk.jmh.annotations.*;

import java.util.concurrent.TimeUnit;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = {"-Xms256m", "-Xmx256m"})
public class ClasspathConfigurationBenchmark {
    @Param({"jar-missing", "jar-small", "sandbox-missing", "sandbox-small", "sandbox-large"})
    public String lookup;
    private ConfigurationClasspathFixture fixture;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        fixture = new ConfigurationClasspathFixture(lookup, true);
        fixture.propertiesLoader().loadProperties();
    }

    @TearDown(Level.Trial)
    public void cleanup() throws Exception {
        fixture.close();
    }

    @Benchmark
    public RestrictMockkConfiguration constructConfiguration() {
        return new RestrictMockkConfiguration(fixture.propertiesLoader());
    }
}
