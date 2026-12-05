package io.finmsg.dmn.benchmarks.crossprovider;

import io.finmsg.dmn.benchmark.parity.CrossProviderWorkload;
import io.finmsg.dmn.benchmark.parity.DmnBenchmarkEngine;
import io.finmsg.dmn.benchmark.parity.ToolkitBenchmarkEngines;
import io.finmsg.dmn.benchmark.provider.ReferenceModelRegistry;
import io.finmsg.dmn.benchmark.provider.ReferenceModelRegistry.CompiledModelHolder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

/**
 * True forked JMH runner (zero JaCoCo agent, full HotSpot C2 Tier-4 warmup) for
 * the R14-02 cross-provider comparative DMN benchmark study.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 2, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(1)
@State(Scope.Thread)
public class CrossProviderJmhBenchmark {

	private static final long SEED = 20261205L;
	private static final int POOL_SIZE = 1024;

	@Param({"small"})
	public String tier;

	@Param({"toolkit-generated-java-slots"})
	public String engine;

	private List<Map<String, Object>> mapPool;
	private Object[][] slotPool;
	private CompiledModelHolder directHolder;
	private int directTargetSlot;
	private DmnBenchmarkEngine.PreparedWorkload prepared;
	private int cursor;

	@Setup(Level.Trial)
	public void setup() throws Exception {
		CrossProviderWorkload workload = switch (tier) {
			case "small" -> CrossProviderWorkload.SMALL_TRAFFIC_VIOLATION;
			case "medium" -> CrossProviderWorkload.MEDIUM_ABIGONE;
			case "big" -> CrossProviderWorkload.BIG_CH11_LOAN_ORIGINATION;
			default -> throw new IllegalArgumentException("Unknown tier: " + tier);
		};
		this.mapPool = workload.generatePayloads(SEED, POOL_SIZE);
		this.cursor = 0;

		if ("toolkit-generated-java-slots".equals(engine) || "toolkit-generated-java-demand".equals(engine)) {
			this.directHolder = ReferenceModelRegistry.loadFromClasspath(workload.resourcePath());
			this.directTargetSlot = directHolder.decisionSlotMapping().get(workload.targetDecision());
			this.slotPool = new Object[POOL_SIZE][];
			for (int i = 0; i < POOL_SIZE; i++) {
				this.slotPool[i] = ReferenceModelRegistry.buildInputSlots(directHolder, mapPool.get(i));
			}
			return;
		}

		DmnBenchmarkEngine impl = switch (engine) {
			case "toolkit-generated-java-map" -> ToolkitBenchmarkEngines.generatedJava();
			case "toolkit-interpreter" -> ToolkitBenchmarkEngines.interpreter();
			case "goldmansachs-jdmn-aot-10.2.0" -> new JdmnAotEngineAdapter();
			case "apache-kie-10.2.0" -> new KieDmnEngineAdapter();
			case "goldmansachs-jdmn-10.2.0" -> new JdmnEngineAdapter();
			case "finos-fluxnova-3.1.1" -> new FluxnovaDmnEngineAdapter();
			default -> throw new IllegalArgumentException("Unknown engine: " + engine);
		};
		this.prepared = impl.prepare(workload);
	}

	@Benchmark
	public Object evaluate() throws Exception {
		int idx = (cursor++) & (POOL_SIZE - 1);
		if (directHolder != null) {
			if ("toolkit-generated-java-demand".equals(engine)) {
				return directHolder.generatedEngine().evaluateDecision(directTargetSlot, slotPool[idx]);
			}
			return directHolder.evaluateDirect(slotPool[idx])[directTargetSlot];
		}
		return prepared.evaluateTarget(mapPool.get(idx));
	}

	public static void main(String[] args) throws Exception {
		record Pair(String tier, String engine) {
		}
		List<Pair> pairs = List.of(new Pair("small", "toolkit-generated-java-slots"),
				new Pair("small", "toolkit-generated-java-map"), new Pair("small", "goldmansachs-jdmn-aot-10.2.0"),
				new Pair("small", "toolkit-interpreter"), new Pair("small", "apache-kie-10.2.0"),
				new Pair("small", "goldmansachs-jdmn-10.2.0"), new Pair("small", "finos-fluxnova-3.1.1"),
				new Pair("medium", "toolkit-generated-java-slots"), new Pair("medium", "toolkit-generated-java-map"),
				new Pair("medium", "goldmansachs-jdmn-aot-10.2.0"), new Pair("medium", "toolkit-interpreter"),
				new Pair("medium", "apache-kie-10.2.0"), new Pair("big", "toolkit-generated-java-slots"),
				new Pair("big", "toolkit-generated-java-map"), new Pair("big", "toolkit-interpreter"),
				new Pair("big", "apache-kie-10.2.0"));

		List<String> rows = new ArrayList<>();
		for (Pair pair : pairs) {
			Options opt = new OptionsBuilder().include(CrossProviderJmhBenchmark.class.getSimpleName())
					.param("tier", pair.tier()).param("engine", pair.engine()).shouldFailOnError(true).build();
			Collection<RunResult> results = new Runner(opt).run();
			for (RunResult r : results) {
				double ops = r.getPrimaryResult().getScore();
				double us = 1_000_000.0 / ops;
				rows.add(String.format(Locale.ROOT, "| %-6s | %-30s | %,14.0f | %8.2f |", pair.tier(), pair.engine(),
						ops, us));
			}
		}

		System.out.println("\n=== R14-02 Forked JMH Cross-Provider Report (JDK " + System.getProperty("java.version")
				+ ", 0 JaCoCo, 2x1s warmup + 3x1s meas, 1 fork) ===");
		System.out.println("| Tier | Engine | Throughput (ops/s) | Mean Latency (us/op) |");
		System.out.println("| --- | --- | ---: | ---: |");
		rows.forEach(System.out::println);
		System.out.println("=== END JMH REPORT ===\n");
	}
}
