package io.finmsg.dmn.integration.kafkastreams;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.FilesystemDmnModelResolver;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.kstream.Branched;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.Test;

class DmnKafkaStreamsTopologyTest {

	private static final String INPUT_TOPIC = "payments.in";
	private static final String OUT_OK_TOPIC = "payments.decisions.ok";
	private static final String OUT_DLQ_TOPIC = "payments.decisions.dlq";

	private static final String SAMPLE_MODEL_DSL = """
			model "PaymentRouting"
			namespace "urn:finmsg:ks:test"

			input Amount: number
			input Currency: string

			decision Action: string
			  requires Amount, Currency
			  table FIRST {
			    when Amount: number | Currency: string => Action: string
			    | < 1000  | "EUR" => "AUTO_RELEASE"
			    | >= 1000 | "EUR" => "MANUAL_REVIEW"
			    | -       | "USD" => "FX_REVIEW"
			  }
			""";

	private static Properties testStreamsConfig() {
		Properties props = new Properties();
		props.put(StreamsConfig.APPLICATION_ID_CONFIG, "dmn-ks-test");
		props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");
		return props;
	}

	private static DmnKafkaStreamsEvaluator compileSampleEvaluator(boolean traceEnabled) {
		DmnSource source = new DmnSource(DmnSourceId.of("urn:finmsg:test:payment-routing.decision"),
				SAMPLE_MODEL_DSL.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult res = new DmnCompiler().compile(source);
		assertThat(res.isSuccess()).as("Compilation diagnostics: %s", res.diagnostics()).isTrue();
		DmnCompiledModel compiled = res.compiledModel().orElseThrow();
		DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(source);
		String digest = DmnKafkaStreamsEvaluator.canonicalDigestOfDmnIr(verified.artifact().toByteArray());
		return DmnKafkaStreamsEvaluator.forRuntimeModel(compiled.optimizedModel().model(), compiled.inputSlots(),
				compiled.decisionSlots(), "Action", digest, "1.0.0", traceEnabled);
	}

	@Test
	void evaluatesExactDecimalsPropagatesHeadersHandlesTombstonesFeelNullAndPoisonPills() {
		DmnKafkaStreamsEvaluator evaluator = compileSampleEvaluator(true);
		Serde<DmnOutcomeEnvelope> envelopeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();

		StreamsBuilder builder = new StreamsBuilder();
		KStream<String, DmnOutcomeEnvelope> outcomes = builder
				.stream(INPUT_TOPIC, Consumed.with(Serdes.String(), Serdes.String()))
				.processValues(DmnFixedKeyProcessorSupplier.<String>forLosslessJson(evaluator).build());

		outcomes.split()
				.branch((k, v) -> v == null || v.isOk(),
						Branched.withConsumer(ks -> ks.to(OUT_OK_TOPIC, Produced.with(Serdes.String(), envelopeSerde))))
				.defaultBranch(Branched
						.withConsumer(ks -> ks.to(OUT_DLQ_TOPIC, Produced.with(Serdes.String(), envelopeSerde))));

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), testStreamsConfig())) {
			TestInputTopic<String, String> in = driver.createInputTopic(INPUT_TOPIC, Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> okOut = driver.createOutputTopic(OUT_OK_TOPIC,
					Serdes.String().deserializer(), envelopeSerde.deserializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> dlqOut = driver.createOutputTopic(OUT_DLQ_TOPIC,
					Serdes.String().deserializer(), envelopeSerde.deserializer());

			// 1. Valid high-precision decimal input (exact BigDecimal boundary:
			// 999.999999999999999999 < 1000)
			in.pipeInput("p-1", "{\"Amount\":999.999999999999999999,\"Currency\":\"EUR\"}");
			// 2. Tagged $dmnType decimal >= 1000
			in.pipeInput("p-2",
					"{\"Amount\":{\"$dmnType\":\"decimal\",\"value\":\"1000.000000000000000001\"},\"Currency\":\"EUR\"}");
			// 3. FEEL null result (no rule matches Currency="GBP") -> valid OK outcome with
			// result == null, NOT tombstone
			in.pipeInput("p-3", "{\"Amount\":500,\"Currency\":\"GBP\"}");
			// 4. Kafka tombstone (value == null) -> passed through untouched by default
			in.pipeInput("p-tomb", (String) null);
			// 5. Poison-pill malformed JSON -> routed to DLQ as MALFORMED_INPUT without
			// crashing topology
			in.pipeInput("p-bad", "{broken-json");
			// 6. Subsequent valid record proves stream thread survived poison pill cleanly
			in.pipeInput("p-4", "{\"Amount\":5000,\"Currency\":\"USD\"}");

			// Verify OK topic records
			TestRecord<String, DmnOutcomeEnvelope> r1 = okOut.readRecord();
			assertThat(r1.key()).isEqualTo("p-1");
			assertThat(r1.value().isOk()).isTrue();
			assertThat(r1.value().result()).isEqualTo("AUTO_RELEASE");
			assertThat(r1.value().trace()).isNotNull().hasSize(1);
			assertThat(DmnOutcomeHeaders.readHeader(r1.headers(), DmnOutcomeHeaders.CONTRACT_VERSION))
					.isEqualTo("dmn.outcome/1");
			assertThat(DmnOutcomeHeaders.readHeader(r1.headers(), DmnOutcomeHeaders.OUTCOME_STATUS)).isEqualTo("OK");
			assertThat(DmnOutcomeHeaders.readHeader(r1.headers(), DmnOutcomeHeaders.MODEL_DIGEST))
					.isEqualTo(evaluator.modelDigest()).startsWith("sha256:");
			assertThat(DmnOutcomeHeaders.readHeader(r1.headers(), DmnOutcomeHeaders.MODEL_VERSION)).isEqualTo("1.0.0");
			assertThat(DmnOutcomeHeaders.readHeader(r1.headers(), DmnOutcomeHeaders.DECISION_NAME)).isEqualTo("Action");

			TestRecord<String, DmnOutcomeEnvelope> r2 = okOut.readRecord();
			assertThat(r2.key()).isEqualTo("p-2");
			assertThat(r2.value().result()).isEqualTo("MANUAL_REVIEW");

			TestRecord<String, DmnOutcomeEnvelope> r3 = okOut.readRecord();
			assertThat(r3.key()).isEqualTo("p-3");
			assertThat(r3.value()).isNotNull();
			assertThat(r3.value().isOk()).isTrue();
			assertThat(r3.value().result()).isNull();

			TestRecord<String, DmnOutcomeEnvelope> rTomb = okOut.readRecord();
			assertThat(rTomb.key()).isEqualTo("p-tomb");
			assertThat(rTomb.value()).isNull();

			TestRecord<String, DmnOutcomeEnvelope> r4 = okOut.readRecord();
			assertThat(r4.key()).isEqualTo("p-4");
			assertThat(r4.value().result()).isEqualTo("FX_REVIEW");
			assertThat(okOut.isEmpty()).isTrue();

			// Verify DLQ record
			TestRecord<String, DmnOutcomeEnvelope> dlq1 = dlqOut.readRecord();
			assertThat(dlq1.key()).isEqualTo("p-bad");
			assertThat(dlq1.value().status()).isEqualTo(DmnOutcomeStatus.MALFORMED_INPUT);
			assertThat(dlq1.value().error()).isNotNull();
			assertThat(DmnOutcomeHeaders.readHeader(dlq1.headers(), DmnOutcomeHeaders.OUTCOME_STATUS))
					.isEqualTo("MALFORMED_INPUT");
			assertThat(dlqOut.isEmpty()).isTrue();
		}
	}

	@Test
	void supportsDropAndEvaluateAsEmptyTombstonePolicies() {
		DmnKafkaStreamsEvaluator evaluator = compileSampleEvaluator(false);
		Serde<DmnOutcomeEnvelope> envelopeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();

		// DROP_TOMBSTONE
		StreamsBuilder dropBuilder = new StreamsBuilder();
		dropBuilder.stream(INPUT_TOPIC, Consumed.with(Serdes.String(), Serdes.String()))
				.processValues(DmnFixedKeyProcessorSupplier.<String>forLosslessJson(evaluator)
						.tombstonePolicy(DmnTombstonePolicy.DROP_TOMBSTONE).build())
				.to(OUT_OK_TOPIC, Produced.with(Serdes.String(), envelopeSerde));

		try (TopologyTestDriver driver = new TopologyTestDriver(dropBuilder.build(), testStreamsConfig())) {
			TestInputTopic<String, String> in = driver.createInputTopic(INPUT_TOPIC, Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic(OUT_OK_TOPIC,
					Serdes.String().deserializer(), envelopeSerde.deserializer());
			in.pipeInput("k-drop", (String) null);
			assertThat(out.isEmpty()).isTrue();
		}

		// EVALUATE_AS_EMPTY
		StreamsBuilder evalBuilder = new StreamsBuilder();
		evalBuilder.stream(INPUT_TOPIC, Consumed.with(Serdes.String(), Serdes.String()))
				.processValues(DmnFixedKeyProcessorSupplier.<String>forLosslessJson(evaluator)
						.tombstonePolicy(DmnTombstonePolicy.EVALUATE_AS_EMPTY).build())
				.to(OUT_OK_TOPIC, Produced.with(Serdes.String(), envelopeSerde));

		try (TopologyTestDriver driver = new TopologyTestDriver(evalBuilder.build(), testStreamsConfig())) {
			TestInputTopic<String, String> in = driver.createInputTopic(INPUT_TOPIC, Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic(OUT_OK_TOPIC,
					Serdes.String().deserializer(), envelopeSerde.deserializer());
			in.pipeInput("k-empty", (String) null);
			TestRecord<String, DmnOutcomeEnvelope> rec = out.readRecord();
			assertThat(rec.key()).isEqualTo("k-empty");
			assertThat(rec.value()).isNotNull();
			assertThat(rec.value().status()).isEqualTo(DmnOutcomeStatus.OK);
			assertThat(rec.value().result()).isNull();
			assertThat(rec.value().trace()).isNull();
		}
	}

	@Test
	void supportsGeneratedFunctionAdapterTimestampBindingAndEvaluationErrorRouting() {
		DmnKafkaStreamsEvaluator fnEvaluator = DmnKafkaStreamsEvaluator.forFunction("Fee", "sha256:genjava", "1.6.0",
				inputs -> {
					BigDecimal amount = (BigDecimal) inputs.get("Amount");
					BigDecimal ts = (BigDecimal) inputs.get("EventTs");
					if (amount.signum() < 0) {
						throw new IllegalArgumentException("Negative amount not allowed");
					}
					return Map.of("fee", amount.multiply(new BigDecimal("0.01")), "eventTs", ts);
				});
		Serde<DmnOutcomeEnvelope> envelopeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();

		StreamsBuilder builder = new StreamsBuilder();
		builder.stream(INPUT_TOPIC, Consumed.with(Serdes.String(), Serdes.String()))
				.processValues(DmnFixedKeyProcessorSupplier.<String>forLosslessJson(fnEvaluator)
						.recordTimestampInputKey("EventTs").build())
				.to(OUT_OK_TOPIC, Produced.with(Serdes.String(), envelopeSerde));

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), testStreamsConfig())) {
			TestInputTopic<String, String> in = driver.createInputTopic(INPUT_TOPIC, Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic(OUT_OK_TOPIC,
					Serdes.String().deserializer(), envelopeSerde.deserializer());

			in.pipeInput("ok-1", "{\"Amount\":250.50}", 1766150400000L);
			in.pipeInput("err-1", "{\"Amount\":-10}", 1766150401000L);

			TestRecord<String, DmnOutcomeEnvelope> okRec = out.readRecord();
			assertThat(okRec.value().isOk()).isTrue();
			@SuppressWarnings("unchecked")
			Map<String, Object> res = (Map<String, Object>) okRec.value().result();
			assertThat(res.get("fee")).isEqualTo(new BigDecimal("2.5050"));
			assertThat(res.get("eventTs")).isEqualTo(BigDecimal.valueOf(1766150400000L));

			TestRecord<String, DmnOutcomeEnvelope> errRec = out.readRecord();
			assertThat(errRec.value().status()).isEqualTo(DmnOutcomeStatus.EVALUATION_ERROR);
			assertThat(errRec.value().error().message()).contains("Negative amount not allowed");
			assertThat(DmnOutcomeHeaders.readHeader(errRec.headers(), DmnOutcomeHeaders.OUTCOME_STATUS))
					.isEqualTo("EVALUATION_ERROR");
		}
	}

	@Test
	void evaluatesAdoptionWalkthroughPaymentReleaseModelInKafkaStreams() throws Exception {
		Path modelPath = Path.of("..", "examples", "adoption-walkthrough", "payment-release-v1.decision");
		assertThat(modelPath).exists();
		DmnSource source = new DmnSource(DmnSourceId.of(modelPath.toUri().toString()), Files.readAllBytes(modelPath));
		DmnCompilationResult res = new DmnCompiler().compile(source,
				new FilesystemDmnModelResolver(modelPath.toAbsolutePath().getParent()), DmnCompilerOptions.optimized());
		assertThat(res.isSuccess()).as("Compilation diagnostics: %s", res.diagnostics()).isTrue();
		DmnCompiledModel compiled = res.compiledModel().orElseThrow();
		DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(source,
				new FilesystemDmnModelResolver(modelPath.toAbsolutePath().getParent()));
		String digest = DmnKafkaStreamsEvaluator.canonicalDigestOfDmnIr(verified.artifact().toByteArray());

		DmnKafkaStreamsEvaluator evaluator = DmnKafkaStreamsEvaluator.forRuntimeModel(compiled.optimizedModel().model(),
				compiled.inputSlots(), compiled.decisionSlots(), "ReleaseAction", digest, "v1", false);
		Serde<DmnOutcomeEnvelope> envelopeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();

		StreamsBuilder builder = new StreamsBuilder();
		builder.stream(INPUT_TOPIC, Consumed.with(Serdes.String(), Serdes.String()))
				.processValues(DmnFixedKeyProcessorSupplier.<String>forLosslessJson(evaluator).build())
				.to(OUT_OK_TOPIC, Produced.with(Serdes.String(), envelopeSerde));

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), testStreamsConfig())) {
			TestInputTopic<String, String> in = driver.createInputTopic(INPUT_TOPIC, Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic(OUT_OK_TOPIC,
					Serdes.String().deserializer(), envelopeSerde.deserializer());

			in.pipeInput("tx-1",
					"{\"Payment\":{\"Amount\":1000,\"Currency\":\"EUR\",\"Channel\":\"SEPA\",\"CountryRisk\":\"LOW\",\"Sanctioned\":false}}");
			TestRecord<String, DmnOutcomeEnvelope> rec = out.readRecord();
			assertThat(rec.value().isOk()).isTrue();
			assertThat(rec.value().result()).isEqualTo("AUTO_RELEASE");
			assertThat(rec.value().modelDigest()).startsWith("sha256:");
		}
	}
}
