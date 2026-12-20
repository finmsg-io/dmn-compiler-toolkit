package io.finmsg.dmn.benchmark;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.benchmark.data.BenchmarkDataGenerator;
import io.finmsg.dmn.benchmark.provider.ReferenceModelRegistry;
import io.finmsg.dmn.benchmark.provider.ReferenceModelRegistry.CompiledModelHolder;
import io.finmsg.dmn.integration.kafkastreams.DmnKafkaStreamsEvaluator;
import io.finmsg.dmn.integration.kafkastreams.DmnKafkaStreamsTopology;
import io.finmsg.dmn.integration.kafkastreams.DmnLosslessJsonCodec;
import io.finmsg.dmn.integration.kafkastreams.DmnLosslessJsonSerde;
import io.finmsg.dmn.integration.kafkastreams.DmnOutcomeEnvelope;
import io.finmsg.dmn.ir.RuntimeModel;
import io.finmsg.dmn.runtime.DmnRuntime;
import java.util.List;
import java.util.Map;
import java.util.Properties;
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

/**
 * Reproducible Apache Kafka Streams 4.x throughput benchmark over
 * {@link DmnKafkaStreamsTopology}, {@link DmnLosslessJsonSerde}, and
 * {@link TopologyTestDriver} (comparing in-process {@code DmnRuntime} vs.
 * zero-reflection Generated Java via
 * {@link DmnKafkaStreamsEvaluator#forFunction}).
 *
 * <p>
 * Run via:
 * {@code mvn -Pbenchmarks -pl dmn-benchmarks -am test -Dtest=KafkaStreamsThroughputBenchmarkTest -Dbenchmarks.skip=false}
 */
class KafkaStreamsThroughputBenchmarkTest {

	private static final int WARMUP_RECORDS = 5_000;
	private static final int MEASURED_RECORDS = 50_000;

	@Test
	void benchmarkTrafficViolationKafkaStreamsThroughput() throws Exception {
		CompiledModelHolder holder = ReferenceModelRegistry.loadFromClasspath("models/traffic-violation.dmn");
		RuntimeModel runtimeModel = holder.compilationResult().optimizedRuntimeModel().orElseThrow().model();
		DmnRuntime runtime = new DmnRuntime();
		BenchmarkDataGenerator generator = new BenchmarkDataGenerator(101L);
		List<Map<String, Object>> payloads = generator.generateTrafficPayloads(1_000);
		List<String> jsonPayloads = payloads.stream().map(DmnLosslessJsonCodec::encode).toList();

		int lastDecisionSlot = runtimeModel.decisions().getLast().resultSlot();
		DmnKafkaStreamsEvaluator interpreterEval = DmnKafkaStreamsEvaluator.forFunction("*",
				"sha256:bench-traffic-interp", "1.6.0",
				inputs -> runtime.evaluate(runtimeModel, ReferenceModelRegistry.buildInterpreterSlotMap(holder, inputs))
						.value(lastDecisionSlot));

		DmnKafkaStreamsEvaluator generatedEval = DmnKafkaStreamsEvaluator.forFunction("*", "sha256:bench-traffic-gen",
				"1.6.0", inputs -> {
					Object[] slots = ReferenceModelRegistry.buildInputSlots(holder, inputs);
					return holder.evaluateDirect(slots);
				});

		double interpRecordsPerSec = runTopologyBenchmark("ks-bench-interp", interpreterEval, jsonPayloads);
		double genRecordsPerSec = runTopologyBenchmark("ks-bench-gen", generatedEval, jsonPayloads);

		System.out.printf("========================================================================%n"
				+ " KAFKA STREAMS 4.x THROUGHPUT (Small: traffic-violation.dmn, %d records, TopologyTestDriver + LosslessJsonSerde)%n"
				+ "   DmnRuntime (Interpreter) : %,10.0f records/s (%.2f us/record)%n"
				+ "   Generated Java (Direct)  : %,10.0f records/s (%.2f us/record)%n"
				+ "========================================================================%n", MEASURED_RECORDS,
				interpRecordsPerSec, 1_000_000.0 / interpRecordsPerSec, genRecordsPerSec,
				1_000_000.0 / genRecordsPerSec);

		assertThat(interpRecordsPerSec).isGreaterThan(1_000.0);
		assertThat(genRecordsPerSec).isGreaterThan(1_000.0);
	}

	private static double runTopologyBenchmark(String appId, DmnKafkaStreamsEvaluator evaluator,
			List<String> jsonPayloads) {
		Serde<DmnOutcomeEnvelope> outcomeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();
		StreamsBuilder builder = new StreamsBuilder();
		DmnKafkaStreamsTopology
				.enrichJson(builder.stream("bench.in", Consumed.with(Serdes.String(), Serdes.String())), evaluator)
				.to("bench.out", Produced.with(Serdes.String(), outcomeSerde));

		Properties props = new Properties();
		props.put(StreamsConfig.APPLICATION_ID_CONFIG, appId);
		props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
			TestInputTopic<String, String> in = driver.createInputTopic("bench.in", Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic("bench.out",
					Serdes.String().deserializer(), outcomeSerde.deserializer());

			int size = jsonPayloads.size();
			for (int i = 0; i < WARMUP_RECORDS; i++) {
				in.pipeInput("w-" + i, jsonPayloads.get(i % size));
				DmnOutcomeEnvelope env = out.readValue();
				if (!env.isOk()) {
					throw new AssertionError("Warmup failed: " + env.error());
				}
			}

			long startNanos = System.nanoTime();
			for (int i = 0; i < MEASURED_RECORDS; i++) {
				in.pipeInput("m-" + i, jsonPayloads.get(i % size));
				DmnOutcomeEnvelope env = out.readValue();
				if (!env.isOk()) {
					throw new AssertionError("Measured record failed: " + env.error());
				}
			}
			long elapsedNanos = System.nanoTime() - startNanos;
			return MEASURED_RECORDS / (elapsedNanos / 1_000_000_000.0);
		}
	}
}
