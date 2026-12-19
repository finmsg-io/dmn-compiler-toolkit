package io.finmsg.dmn.integration.kafkastreams;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.FilesystemDmnModelResolver;
import io.finmsg.dmn.generator.java.DmnJavaGenerator;
import io.finmsg.dmn.generator.java.DmnJavaGeneratorOptions;
import io.finmsg.dmn.generator.java.GeneratedDecisionEngine;
import java.math.BigDecimal;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Produced;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DmnKafkaStreamsConcurrencyAndParityTest {

	@Test
	void evaluatorIsThreadSafeAcross16ConcurrentThreads() throws Exception {
		Path modelPath = Path.of("..", "examples", "kafka-streams-enrichment", "payment-enrichment-v1.decision");
		DmnSource source = new DmnSource(DmnSourceId.of(modelPath.toUri().toString()), Files.readAllBytes(modelPath));
		FilesystemDmnModelResolver resolver = new FilesystemDmnModelResolver(modelPath.toAbsolutePath().getParent());
		DmnCompilationResult res = new DmnCompiler().compile(source, resolver, DmnCompilerOptions.optimized());
		assertThat(res.isSuccess()).isTrue();
		DmnCompiledModel compiled = res.compiledModel().orElseThrow();

		DmnKafkaStreamsEvaluator evaluator = DmnKafkaStreamsEvaluator.forRuntimeModel(compiled.optimizedModel().model(),
				compiled.inputSlots(), compiled.decisionSlots(), "ReleaseAction", "sha256:concurrency-test", "v1",
				false);

		int threads = 16;
		int iterationsPerThread = 200;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Callable<Void>> tasks = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				final int tid = t;
				tasks.add(() -> {
					for (int i = 0; i < iterationsPerThread; i++) {
						int mod = (tid + i) % 3;
						Map<String, Object> inputs;
						String expected;
						if (mod == 0) {
							inputs = Map.of("Amount", new BigDecimal("2500.05"), "Currency", "EUR", "Channel", "SEPA");
							expected = "AUTO_RELEASE";
						} else if (mod == 1) {
							inputs = Map.of("Amount", new BigDecimal("75000"), "Currency", "USD", "Channel", "WIRE");
							expected = "MANUAL_REVIEW";
						} else {
							inputs = Map.of("Amount", new BigDecimal("-5"), "Currency", "EUR", "Channel", "SEPA");
							expected = "QUARANTINE";
						}
						DmnOutcomeEnvelope env = evaluator.evaluate(inputs);
						assertThat(env.isOk()).isTrue();
						assertThat(env.result()).isEqualTo(expected);
					}
					return null;
				});
			}
			List<Future<Void>> futures = pool.invokeAll(tasks);
			for (Future<Void> f : futures) {
				f.get();
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void interpreterAndGeneratedJavaProduceIdenticalKafkaStreamsOutcomes(@TempDir Path tempDir) throws Exception {
		Path modelPath = Path.of("..", "examples", "kafka-streams-enrichment", "payment-enrichment-v1.decision");
		DmnSource source = new DmnSource(DmnSourceId.of(modelPath.toUri().toString()), Files.readAllBytes(modelPath));
		FilesystemDmnModelResolver resolver = new FilesystemDmnModelResolver(modelPath.toAbsolutePath().getParent());
		DmnCompilationResult res = new DmnCompiler().compile(source, resolver, DmnCompilerOptions.optimized());
		assertThat(res.isSuccess()).isTrue();
		DmnCompiledModel compiled = res.compiledModel().orElseThrow();

		// 1. Interpreter-backed evaluator
		DmnKafkaStreamsEvaluator interpreterEval = DmnKafkaStreamsEvaluator.forRuntimeModel(
				compiled.optimizedModel().model(), compiled.inputSlots(), compiled.decisionSlots(), "ReleaseAction",
				"sha256:parity", "v1", false);

		// 2. Generated Java evaluator compiled in-memory via DmnJavaGenerator
		var generated = new DmnJavaGenerator().generate(compiled.optimizedModel(),
				DmnJavaGeneratorOptions.of("io.finmsg.ks.gen", "PaymentEnrichmentGen"));
		Path pkgDir = tempDir.resolve("io/finmsg/ks/gen");
		Files.createDirectories(pkgDir);
		Path srcFile = pkgDir.resolve("PaymentEnrichmentGen.java");
		Files.writeString(srcFile, generated.mainSource());

		JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
		assertThat(javac).isNotNull();
		int rc = javac.run(null, null, null, "-d", tempDir.toString(), "-cp", System.getProperty("java.class.path"),
				srcFile.toString());
		assertThat(rc).isZero();

		try (URLClassLoader cl = new URLClassLoader(new URL[]{tempDir.toUri().toURL()}, getClass().getClassLoader())) {
			Class<?> genClass = cl.loadClass("io.finmsg.ks.gen.PaymentEnrichmentGen");
			GeneratedDecisionEngine engine = (GeneratedDecisionEngine) genClass.getDeclaredConstructor().newInstance();
			int slotCount = compiled.optimizedModel().model().valueSlotCount();
			int releaseSlot = compiled.decisionSlots().get("ReleaseAction");

			DmnKafkaStreamsEvaluator genEval = DmnKafkaStreamsEvaluator.forFunction("ReleaseAction", "sha256:parity",
					"v1", inputs -> {
						Object[] slots = new Object[slotCount];
						for (var entry : compiled.inputSlots().entrySet()) {
							slots[entry.getValue()] = inputs.get(entry.getKey());
						}
						return engine.evaluate(slots)[releaseSlot];
					});

			List<String> payloads = List.of("{\"Amount\":2500.05,\"Currency\":\"EUR\",\"Channel\":\"SEPA\"}",
					"{\"Amount\":10000,\"Currency\":\"EUR\",\"Channel\":\"INSTANT\"}",
					"{\"Amount\":75000,\"Currency\":\"USD\",\"Channel\":\"WIRE\"}",
					"{\"Amount\":-10,\"Currency\":\"EUR\",\"Channel\":\"SEPA\"}",
					"{\"Amount\":null,\"Currency\":\"EUR\",\"Channel\":\"SEPA\"}");

			List<DmnOutcomeEnvelope> interpOut = runTopology(interpreterEval, payloads);
			List<DmnOutcomeEnvelope> genOut = runTopology(genEval, payloads);
			assertThat(genOut).isEqualTo(interpOut);
		}
	}

	private static List<DmnOutcomeEnvelope> runTopology(DmnKafkaStreamsEvaluator evaluator, List<String> payloads) {
		Serde<DmnOutcomeEnvelope> outcomeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();
		StreamsBuilder builder = new StreamsBuilder();
		DmnKafkaStreamsTopology
				.enrichJson(builder.stream("in", Consumed.with(Serdes.String(), Serdes.String())), evaluator)
				.to("out", Produced.with(Serdes.String(), outcomeSerde));

		Properties props = new Properties();
		props.put(StreamsConfig.APPLICATION_ID_CONFIG, "dmn-ks-parity");
		props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
			TestInputTopic<String, String> in = driver.createInputTopic("in", Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic("out",
					Serdes.String().deserializer(), outcomeSerde.deserializer());
			for (int i = 0; i < payloads.size(); i++) {
				in.pipeInput("k-" + i, payloads.get(i));
			}
			List<DmnOutcomeEnvelope> results = new ArrayList<>();
			while (!out.isEmpty()) {
				results.add(out.readValue());
			}
			return results;
		}
	}
}
