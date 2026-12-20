package io.finmsg.dmn.integration.kafkastreams;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.Struct;
import com.google.protobuf.Value;
import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.InMemoryDmnModelResolver;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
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
 * Benchmarks Apache Kafka Streams 4.x DMN evaluation across layers
 * ({@code SQL-OPT-03}) to isolate {@code TopologyTestDriver} + JSON framing
 * overhead from binary Protobuf decoding and raw in-process DMN evaluation.
 */
class KafkaStreamsThroughputBenchmarkTest {

	private static final String TRAFFIC_DSL = """
			model "TrafficViolationBench"
			namespace "urn:finmsg:ks:bench"

			input DriverSpeed: number
			input SpeedLimit: number

			decision ViolationPoints: number
			  requires DriverSpeed, SpeedLimit
			  table UNIQUE {
			    when DriverSpeed - SpeedLimit: number => ViolationPoints: number
			    | <= 0      => 0
			    | (0..10]   => 1
			    | (10..20]  => 3
			    | (20..30]  => 5
			    | > 30      => 7
			  }

			decision EnforcementAction: string
			  requires ViolationPoints
			  table UNIQUE {
			    when ViolationPoints: number => EnforcementAction: string
			    | 0       => "NONE"
			    | [1..3]  => "FINE"
			    | 5       => "COURT"
			    | >= 7    => "SUSPEND"
			  }
			""";

	@Test
	void measuresKafkaStreamsJsonHarnessVsBinaryProtobufAndRawEvaluator() {
		int records = Integer.getInteger("kafka.bench.records", 50_000);
		int warmup = Integer.getInteger("kafka.bench.warmup", 5_000);

		DmnCompiler compiler = new DmnCompiler();
		DmnCompilationResult comp = compiler.compile(
				new DmnSource(DmnSourceId.of("urn:finmsg:ks:bench"), TRAFFIC_DSL.getBytes(StandardCharsets.UTF_8)),
				new InMemoryDmnModelResolver(List.of()), DmnCompilerOptions.optimized());
		assertThat(comp.isSuccess()).isTrue();
		DmnCompiledModel compiled = comp.compiledModel().orElseThrow();

		DmnKafkaStreamsEvaluator runtimeEval = DmnKafkaStreamsEvaluator.forRuntimeModel(
				comp.optimizedRuntimeModel().orElseThrow().model(), compiled.inputSlots(), compiled.decisionSlots(),
				"EnforcementAction", "sha256:bench", "1.7.0", false);

		// Equivalent compiled Java evaluator (matches Generated Java hot path)
		DmnKafkaStreamsEvaluator compiledJavaEval = DmnKafkaStreamsEvaluator.forFunction("EnforcementAction",
				"sha256:bench", "1.7.0", inputs -> {
					BigDecimal speed = (BigDecimal) inputs.get("DriverSpeed");
					BigDecimal limit = (BigDecimal) inputs.get("SpeedLimit");
					int excess = speed.subtract(limit).intValue();
					int pts = excess <= 0 ? 0 : excess <= 10 ? 1 : excess <= 20 ? 3 : excess <= 30 ? 5 : 7;
					return pts == 0 ? "NONE" : pts <= 3 ? "FINE" : pts == 5 ? "COURT" : "SUSPEND";
				});

		String[] jsonPayloads = new String[64];
		Struct[] protoPayloads = new Struct[64];
		@SuppressWarnings("unchecked")
		Map<String, Object>[] mapPayloads = new Map[64];
		for (int i = 0; i < 64; i++) {
			int limit = 30 + (i % 6) * 10;
			int speed = limit + ((i * 7) % 45) - 5;
			jsonPayloads[i] = "{\"DriverSpeed\":" + speed + ",\"SpeedLimit\":" + limit + "}";
			protoPayloads[i] = Struct.newBuilder()
					.putFields("DriverSpeed", Value.newBuilder().setNumberValue(speed).build())
					.putFields("SpeedLimit", Value.newBuilder().setNumberValue(limit).build()).build();
			mapPayloads[i] = Map.of("DriverSpeed", BigDecimal.valueOf(speed), "SpeedLimit", BigDecimal.valueOf(limit));
		}

		DmnProtobufRecordCodec<Struct> protoCodec = DmnProtobufRecordCodec.forProtoFieldNames();

		// 1. Raw Compiled Java evaluator (no JSON, no TopologyTestDriver)
		for (int i = 0; i < warmup; i++) {
			compiledJavaEval.evaluate(mapPayloads[i & 63]);
		}
		long rawJavaStart = System.nanoTime();
		for (int i = 0; i < records; i++) {
			assertThat(compiledJavaEval.evaluate(mapPayloads[i & 63]).status()).isEqualTo(DmnOutcomeStatus.OK);
		}
		long rawJavaNs = System.nanoTime() - rawJavaStart;

		// 2. Binary Protobuf codec + Compiled Java evaluator
		for (int i = 0; i < warmup; i++) {
			compiledJavaEval.evaluate(protoCodec.decodeInputs(protoPayloads[i & 63]));
		}
		long protoJavaStart = System.nanoTime();
		for (int i = 0; i < records; i++) {
			assertThat(compiledJavaEval.evaluate(protoCodec.decodeInputs(protoPayloads[i & 63])).status())
					.isEqualTo(DmnOutcomeStatus.OK);
		}
		long protoJavaNs = System.nanoTime() - protoJavaStart;

		// 3. Binary Protobuf codec + DmnRuntime interpreter evaluator
		for (int i = 0; i < warmup; i++) {
			runtimeEval.evaluate(protoCodec.decodeInputs(protoPayloads[i & 63]));
		}
		long protoRtStart = System.nanoTime();
		for (int i = 0; i < records; i++) {
			assertThat(runtimeEval.evaluate(protoCodec.decodeInputs(protoPayloads[i & 63])).status())
					.isEqualTo(DmnOutcomeStatus.OK);
		}
		long protoRtNs = System.nanoTime() - protoRtStart;

		// 4. End-to-end TopologyTestDriver + Lossless JSON + dmn.outcome/1 + 5 headers
		StreamsBuilder builder = new StreamsBuilder();
		DmnKafkaStreamsTopology
				.enrichJson(builder.stream("in-topic", Consumed.with(Serdes.String(), Serdes.String())),
						compiledJavaEval)
				.to("out-topic", Produced.with(Serdes.String(), DmnLosslessJsonSerde.outcomeEnvelopeSerde()));
		Properties props = new Properties();
		props.put(StreamsConfig.APPLICATION_ID_CONFIG, "ks-bench-app");
		props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");

		int ttdRecords = Math.min(records, 20_000);
		long ttdNs;
		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
			TestInputTopic<String, String> inTopic = driver.createInputTopic("in-topic", Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> outTopic = driver.createOutputTopic("out-topic",
					Serdes.String().deserializer(), DmnLosslessJsonSerde.outcomeEnvelopeSerde().deserializer());
			for (int i = 0; i < Math.min(warmup, 2_000); i++) {
				inTopic.pipeInput("k" + i, jsonPayloads[i & 63]);
				outTopic.readValue();
			}
			long ttdStart = System.nanoTime();
			for (int i = 0; i < ttdRecords; i++) {
				inTopic.pipeInput("k" + i, jsonPayloads[i & 63]);
				assertThat(outTopic.readValue().status()).isEqualTo(DmnOutcomeStatus.OK);
			}
			ttdNs = System.nanoTime() - ttdStart;
		}

		System.out.println("=== SQL-OPT-03 Kafka Streams 4.1.0 Throughput Breakdown (1 Thread) ===");
		System.out.printf(Locale.ROOT, "| Mode | Records | Throughput | Cost/Record |%n");
		System.out.printf(Locale.ROOT, "| --- | ---: | ---: | ---: |%n");
		System.out.printf(Locale.ROOT,
				"| Raw Compiled Java (`DmnKafkaStreamsEvaluator`) | %,d | %,10.0f rec/s | %.2f us |%n", records,
				records / (rawJavaNs / 1e9), (rawJavaNs / 1e3) / records);
		System.out.printf(Locale.ROOT,
				"| Binary Protobuf (`DmnProtobufRecordCodec` + Compiled Java) | %,d | %,10.0f rec/s | %.2f us |%n",
				records, records / (protoJavaNs / 1e9), (protoJavaNs / 1e3) / records);
		System.out.printf(Locale.ROOT,
				"| Binary Protobuf (`DmnProtobufRecordCodec` + `DmnRuntime`) | %,d | %,10.0f rec/s | %.2f us |%n",
				records, records / (protoRtNs / 1e9), (protoRtNs / 1e3) / records);
		System.out.printf(Locale.ROOT,
				"| End-to-End `TopologyTestDriver` + Lossless JSON + Envelope | %,d | %,10.0f rec/s | %.2f us |%n",
				ttdRecords, ttdRecords / (ttdNs / 1e9), (ttdNs / 1e3) / ttdRecords);
		System.out.println("=== END KAFKA STREAMS BREAKDOWN ===");
	}
}
