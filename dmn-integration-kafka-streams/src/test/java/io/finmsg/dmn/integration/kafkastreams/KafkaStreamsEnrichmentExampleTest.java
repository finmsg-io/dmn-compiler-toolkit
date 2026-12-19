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

/**
 * CI-verified end-to-end test for {@code examples/kafka-streams-enrichment/}.
 */
class KafkaStreamsEnrichmentExampleTest {

	private static final String IN_TOPIC = "payments.raw";
	private static final String ENRICHED_TOPIC = "payments.enriched";
	private static final String DLQ_TOPIC = "payments.dlq";

	@Test
	@SuppressWarnings("unchecked")
	void enrichesValidNullMalformedAndTombstonePaymentsInKafkaStreams4() throws Exception {
		Path modelPath = Path.of("..", "examples", "kafka-streams-enrichment", "payment-enrichment-v1.decision");
		assertThat(modelPath).exists();

		DmnSource source = new DmnSource(DmnSourceId.of(modelPath.toUri().toString()), Files.readAllBytes(modelPath));
		FilesystemDmnModelResolver resolver = new FilesystemDmnModelResolver(modelPath.toAbsolutePath().getParent());
		DmnCompilationResult compilation = new DmnCompiler().compile(source, resolver, DmnCompilerOptions.optimized());
		assertThat(compilation.isSuccess()).as("Compilation diagnostics: %s", compilation.diagnostics()).isTrue();
		DmnCompiledModel compiled = compilation.compiledModel().orElseThrow();
		DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(source, resolver);
		String modelDigest = DmnKafkaStreamsEvaluator.canonicalDigestOfDmnIr(verified.artifact().toByteArray());

		// Evaluate all decisions ("*") with canonical DMNIR digest and model version
		// "v1"
		DmnKafkaStreamsEvaluator evaluator = DmnKafkaStreamsEvaluator.forRuntimeModel(compiled.optimizedModel().model(),
				compiled.inputSlots(), compiled.decisionSlots(), "*", modelDigest, "v1", false);
		Serde<DmnOutcomeEnvelope> envelopeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();

		StreamsBuilder builder = new StreamsBuilder();
		KStream<String, DmnOutcomeEnvelope> outcomes = builder
				.stream(IN_TOPIC, Consumed.with(Serdes.String(), Serdes.String()))
				.processValues(DmnFixedKeyProcessorSupplier.<String>forLosslessJson(evaluator).build());

		outcomes.split()
				.branch((k, v) -> v == null || v.isOk(),
						Branched.withConsumer(
								ks -> ks.to(ENRICHED_TOPIC, Produced.with(Serdes.String(), envelopeSerde))))
				.defaultBranch(
						Branched.withConsumer(ks -> ks.to(DLQ_TOPIC, Produced.with(Serdes.String(), envelopeSerde))));

		Properties props = new Properties();
		props.put(StreamsConfig.APPLICATION_ID_CONFIG, "payment-enrichment-example");
		props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
			TestInputTopic<String, String> in = driver.createInputTopic(IN_TOPIC, Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> enriched = driver.createOutputTopic(ENRICHED_TOPIC,
					Serdes.String().deserializer(), envelopeSerde.deserializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> dlq = driver.createOutputTopic(DLQ_TOPIC,
					Serdes.String().deserializer(), envelopeSerde.deserializer());

			// 1. Valid small SEPA payment -> AUTO_RELEASE
			in.pipeInput("tx-01", "{\"Amount\":2500.05,\"Currency\":\"EUR\",\"Channel\":\"SEPA\"}");
			// 2. High-precision decimal just below 10,000 on INSTANT -> LOW / AUTO_RELEASE
			in.pipeInput("tx-02",
					"{\"Amount\":{\"$dmnType\":\"decimal\",\"value\":\"9999.999999999999999999\"},\"Currency\":\"EUR\",\"Channel\":\"INSTANT\"}");
			// 3. Domain-malformed negative amount -> VALID outcome envelope with
			// ReleaseAction=QUARANTINE
			in.pipeInput("tx-03", "{\"Amount\":-100,\"Currency\":\"EUR\",\"Channel\":\"SEPA\"}");
			// 4. Explicit null Amount -> VALID outcome envelope with
			// InputStatus=MISSING_AMOUNT, ReleaseAction=QUARANTINE
			in.pipeInput("tx-04", "{\"Amount\":null,\"Currency\":\"EUR\",\"Channel\":\"SEPA\"}");
			// 5. Kafka tombstone -> passed through untouched
			in.pipeInput("tx-tomb", (String) null);
			// 6. Corrupt JSON poison pill -> routed to DLQ as MALFORMED_INPUT
			in.pipeInput("tx-corrupt", "{\"Amount\":");

			TestRecord<String, DmnOutcomeEnvelope> r1 = enriched.readRecord();
			assertThat(r1.key()).isEqualTo("tx-01");
			assertThat((Map<String, Object>) r1.value().result()).containsEntry("InputStatus", "VALID")
					.containsEntry("RiskTier", "LOW").containsEntry("ReleaseAction", "AUTO_RELEASE");
			assertThat(DmnOutcomeHeaders.readHeader(r1.headers(), DmnOutcomeHeaders.MODEL_DIGEST))
					.isEqualTo(modelDigest);
			assertThat(DmnOutcomeHeaders.readHeader(r1.headers(), DmnOutcomeHeaders.MODEL_VERSION)).isEqualTo("v1");
			assertThat(DmnOutcomeHeaders.readHeader(r1.headers(), DmnOutcomeHeaders.DECISION_NAME)).isEqualTo("*");

			TestRecord<String, DmnOutcomeEnvelope> r2 = enriched.readRecord();
			assertThat((Map<String, Object>) r2.value().result()).containsEntry("RiskTier", "LOW")
					.containsEntry("ReleaseAction", "AUTO_RELEASE");

			TestRecord<String, DmnOutcomeEnvelope> r3 = enriched.readRecord();
			assertThat((Map<String, Object>) r3.value().result()).containsEntry("InputStatus", "MALFORMED_AMOUNT")
					.containsEntry("ReleaseAction", "QUARANTINE");

			TestRecord<String, DmnOutcomeEnvelope> r4 = enriched.readRecord();
			assertThat((Map<String, Object>) r4.value().result()).containsEntry("InputStatus", "MISSING_AMOUNT")
					.containsEntry("ReleaseAction", "QUARANTINE");

			TestRecord<String, DmnOutcomeEnvelope> rTomb = enriched.readRecord();
			assertThat(rTomb.key()).isEqualTo("tx-tomb");
			assertThat(rTomb.value()).isNull();
			assertThat(enriched.isEmpty()).isTrue();

			TestRecord<String, DmnOutcomeEnvelope> dlqRec = dlq.readRecord();
			assertThat(dlqRec.key()).isEqualTo("tx-corrupt");
			assertThat(dlqRec.value().status()).isEqualTo(DmnOutcomeStatus.MALFORMED_INPUT);
			assertThat(DmnOutcomeHeaders.readHeader(dlqRec.headers(), DmnOutcomeHeaders.OUTCOME_STATUS))
					.isEqualTo("MALFORMED_INPUT");
			assertThat(dlq.isEmpty()).isTrue();
		}
	}
}
