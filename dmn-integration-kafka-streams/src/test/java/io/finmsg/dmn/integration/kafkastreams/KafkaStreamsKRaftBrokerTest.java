package io.finmsg.dmn.integration.kafkastreams;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.KafkaStreams;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.kstream.Consumed;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Real-broker Apache Kafka 4.x KRaft integration test using Testcontainers
 * ({@code apache/kafka-native:4.1.0}).
 *
 * <p>
 * Automatically skips when no Docker daemon is available; executes live on
 * Docker-enabled local machines and GitHub Actions CI runners to verify real
 * broker partition routing, Kafka headers, tombstone pass-through, and DLQ
 * quarantine end-to-end.
 */
class KafkaStreamsKRaftBrokerTest {

	private static final String KAFKA_IMAGE = "apache/kafka-native:4.1.0";

	@Test
	void enrichesTombstonesAndRoutesDlqAgainstRealKafka4KRaftBroker() throws Exception {
		Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
				"Docker daemon not available; skipping real-broker Kafka 4.x KRaft integration test");

		String dsl = """
				model PaymentRelease
				namespace "urn:finmsg:kraft:test"
				input Amount: number
				input Vip: boolean
				decision ReleaseAction: string
				  requires Amount, Vip
				  = if Vip or Amount <= 5000 then "AUTO_RELEASE" else "MANUAL_REVIEW"
				""";
		DmnCompilationResult compiled = new DmnCompiler()
				.compile(new DmnSource(DmnSourceId.of("memory:/kraft.decision"), dsl.getBytes(StandardCharsets.UTF_8)));
		assertThat(compiled.isSuccess()).isTrue();

		var model = compiled.compiledModel().orElseThrow();
		DmnKafkaStreamsEvaluator evaluator = DmnKafkaStreamsEvaluator.forFunction("ReleaseAction", "sha256:kraft-test",
				"1.6.0", inputs -> model.evaluateDecision("ReleaseAction", inputs));

		String suffix = UUID.randomUUID().toString().substring(0, 8);
		String inTopic = "payments.raw." + suffix;
		String okTopic = "payments.enriched." + suffix;
		String dlqTopic = "payments.dlq." + suffix;

		try (KafkaContainer kafka = new KafkaContainer(KAFKA_IMAGE)) {
			kafka.start();
			String bootstrap = kafka.getBootstrapServers();

			try (AdminClient admin = AdminClient
					.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap))) {
				admin.createTopics(List.of(new NewTopic(inTopic, 3, (short) 1), new NewTopic(okTopic, 3, (short) 1),
						new NewTopic(dlqTopic, 3, (short) 1))).all().get(30, TimeUnit.SECONDS);
			}

			Serde<DmnOutcomeEnvelope> outcomeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();
			StreamsBuilder builder = new StreamsBuilder();
			DmnKafkaStreamsTopology.enrichAndRoute(
					builder.stream(inTopic, Consumed.with(Serdes.String(), Serdes.String())), evaluator,
					DmnLosslessJsonSerde.jsonStringRecordCodec(), DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE, okTopic,
					dlqTopic, Serdes.String(), outcomeSerde);

			Properties streamsProps = new Properties();
			streamsProps.put(StreamsConfig.APPLICATION_ID_CONFIG, "dmn-kraft-it-" + suffix);
			streamsProps.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
			streamsProps.put(StreamsConfig.DEFAULT_KEY_SERDE_CLASS_CONFIG, Serdes.StringSerde.class);
			streamsProps.put(StreamsConfig.DEFAULT_VALUE_SERDE_CLASS_CONFIG, Serdes.StringSerde.class);
			streamsProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");

			CountDownLatch running = new CountDownLatch(1);
			try (KafkaStreams streams = new KafkaStreams(builder.build(), streamsProps)) {
				streams.setStateListener((newState, oldState) -> {
					if (newState == KafkaStreams.State.RUNNING) {
						running.countDown();
					}
				});
				streams.start();
				assertThat(running.await(30, TimeUnit.SECONDS)).as("KafkaStreams reached RUNNING state").isTrue();

				Properties prodProps = new Properties();
				prodProps.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
				prodProps.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
				prodProps.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
				try (KafkaProducer<String, String> producer = new KafkaProducer<>(prodProps)) {
					producer.send(new ProducerRecord<>(inTopic, "tx-ok", "{\"Amount\": 2500.50, \"Vip\": false}"))
							.get(15, TimeUnit.SECONDS);
					producer.send(new ProducerRecord<>(inTopic, "tx-tomb", null)).get(15, TimeUnit.SECONDS);
					producer.send(new ProducerRecord<>(inTopic, "tx-bad", "{not-valid-json")).get(15, TimeUnit.SECONDS);
					producer.flush();
				}

				Properties consProps = new Properties();
				consProps.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
				consProps.put(ConsumerConfig.GROUP_ID_CONFIG, "dmn-kraft-verifier-" + suffix);
				consProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
				consProps.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());

				List<ConsumerRecord<String, DmnOutcomeEnvelope>> okRecords = new ArrayList<>();
				List<ConsumerRecord<String, DmnOutcomeEnvelope>> dlqRecords = new ArrayList<>();
				try (KafkaConsumer<String, DmnOutcomeEnvelope> consumer = new KafkaConsumer<>(consProps,
						new StringDeserializer(), outcomeSerde.deserializer())) {
					consumer.subscribe(List.of(okTopic, dlqTopic));
					long deadline = System.currentTimeMillis() + 30_000L;
					while ((okRecords.size() < 2 || dlqRecords.size() < 1) && System.currentTimeMillis() < deadline) {
						ConsumerRecords<String, DmnOutcomeEnvelope> polled = consumer.poll(Duration.ofMillis(250));
						for (ConsumerRecord<String, DmnOutcomeEnvelope> rec : polled) {
							if (okTopic.equals(rec.topic())) {
								okRecords.add(rec);
							} else if (dlqTopic.equals(rec.topic())) {
								dlqRecords.add(rec);
							}
						}
					}
				}

				assertThat(okRecords).hasSize(2);
				ConsumerRecord<String, DmnOutcomeEnvelope> okRec = okRecords.stream()
						.filter(r -> "tx-ok".equals(r.key())).findFirst().orElseThrow();
				assertThat(okRec.value().isOk()).isTrue();
				assertThat(okRec.value().result()).isEqualTo("AUTO_RELEASE");
				assertThat(DmnOutcomeHeaders.readHeader(okRec.headers(), DmnOutcomeHeaders.CONTRACT_VERSION))
						.isEqualTo("dmn.outcome/1");
				assertThat(DmnOutcomeHeaders.readHeader(okRec.headers(), DmnOutcomeHeaders.OUTCOME_STATUS))
						.isEqualTo("OK");

				ConsumerRecord<String, DmnOutcomeEnvelope> tombRec = okRecords.stream()
						.filter(r -> "tx-tomb".equals(r.key())).findFirst().orElseThrow();
				assertThat(tombRec.value()).isNull();

				assertThat(dlqRecords).hasSize(1);
				ConsumerRecord<String, DmnOutcomeEnvelope> badRec = dlqRecords.getFirst();
				assertThat(badRec.key()).isEqualTo("tx-bad");
				assertThat(badRec.value().status()).isEqualTo(DmnOutcomeStatus.MALFORMED_INPUT);
				assertThat(DmnOutcomeHeaders.readHeader(badRec.headers(), DmnOutcomeHeaders.OUTCOME_STATUS))
						.isEqualTo("MALFORMED_INPUT");
			}
		}
	}
}
