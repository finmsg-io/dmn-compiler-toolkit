package io.finmsg.dmn.integration.kafkastreams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.ByteString;
import com.google.protobuf.DescriptorProtos;
import com.google.protobuf.Descriptors;
import com.google.protobuf.Duration;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.ListValue;
import com.google.protobuf.NullValue;
import com.google.protobuf.Struct;
import com.google.protobuf.Timestamp;
import com.google.protobuf.Value;
import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.apache.kafka.common.serialization.Deserializer;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.Test;

class DmnProtobufRecordCodecTest {

	private static final String MODEL_DSL = """
			model "ProtoRouting"
			namespace "urn:finmsg:ks:proto:test"

			input Amount: number
			input Currency: string

			decision Route: string
			  requires Amount, Currency
			  table FIRST {
			    when Amount: number | Currency: string => Route: string
			    | >= 10000 | "EUR" => "HIGH_EUR"
			    | < 10000  | "EUR" => "STD_EUR"
			    | -        | -     => "OTHER"
			  }
			""";

	private static Serde<Struct> structSerde() {
		Serializer<Struct> ser = (topic, data) -> data == null ? null : data.toByteArray();
		Deserializer<Struct> deser = (topic, bytes) -> {
			if (bytes == null) {
				return null;
			}
			try {
				return Struct.parseFrom(bytes);
			} catch (InvalidProtocolBufferException ex) {
				throw new IllegalArgumentException(ex);
			}
		};
		return Serdes.serdeFrom(ser, deser);
	}

	@Test
	void decodesProtobufStructWithExactTaggedDecimalsNullsAndTemporals() {
		Struct taggedDecimal = Struct.newBuilder()
				.putFields("$dmnType", Value.newBuilder().setStringValue("decimal").build())
				.putFields("value", Value.newBuilder().setStringValue("9999.999999999999999999").build()).build();
		Struct taggedDate = Struct.newBuilder().putFields("$dmnType", Value.newBuilder().setStringValue("date").build())
				.putFields("value", Value.newBuilder().setStringValue("2026-12-19").build()).build();
		Struct payload = Struct.newBuilder()
				.putFields("Amount", Value.newBuilder().setStructValue(taggedDecimal).build())
				.putFields("ValueDate", Value.newBuilder().setStructValue(taggedDate).build())
				.putFields("Note", Value.newBuilder().setNullValue(NullValue.NULL_VALUE).build())
				.putFields("Tags",
						Value.newBuilder()
								.setListValue(ListValue.newBuilder()
										.addValues(Value.newBuilder().setStringValue("SEPA").build())
										.addValues(Value.newBuilder().setBoolValue(true).build()).build())
								.build())
				.build();

		DmnProtobufRecordCodec<Struct> codec = DmnProtobufRecordCodec.forProtoFieldNames();
		Map<String, Object> decoded = codec.decodeInputs(payload);

		assertThat(decoded.get("Amount")).isEqualTo(new BigDecimal("9999.999999999999999999"));
		assertThat(decoded.get("ValueDate")).isEqualTo(LocalDate.of(2026, 12, 19));
		assertThat(decoded).containsKey("Note");
		assertThat(decoded.get("Note")).isNull();
		assertThat(decoded.get("Tags")).isEqualTo(List.of("SEPA", Boolean.TRUE));
	}

	@Test
	void decodesDynamicProtobufMessageWithPrimitivesTimestampDurationAndRepeatedFields() throws Exception {
		DescriptorProtos.FileDescriptorProto fileProto = DescriptorProtos.FileDescriptorProto.newBuilder()
				.setName("payment_event.proto").setPackage("finmsg.test").setSyntax("proto3")
				.addDependency(Timestamp.getDescriptor().getFile().getName())
				.addDependency(Duration.getDescriptor().getFile().getName())
				.addMessageType(DescriptorProtos.DescriptorProto.newBuilder().setName("PaymentEvent")
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("amount_cents")
								.setNumber(1).setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_INT64))
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("seq").setNumber(2)
								.setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_UINT64))
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("active").setNumber(3)
								.setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_BOOL))
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("raw_ref").setNumber(4)
								.setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_BYTES))
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("tags").setNumber(5)
								.setLabel(DescriptorProtos.FieldDescriptorProto.Label.LABEL_REPEATED)
								.setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_STRING))
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("created_at").setNumber(6)
								.setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_MESSAGE)
								.setTypeName("." + Timestamp.getDescriptor().getFullName()))
						.addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("sla").setNumber(7)
								.setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_MESSAGE)
								.setTypeName("." + Duration.getDescriptor().getFullName())))
				.build();

		Descriptors.FileDescriptor fileDesc = Descriptors.FileDescriptor.buildFrom(fileProto,
				new Descriptors.FileDescriptor[]{Timestamp.getDescriptor().getFile(),
						Duration.getDescriptor().getFile()});
		Descriptors.Descriptor msgDesc = fileDesc.findMessageTypeByName("PaymentEvent");

		DynamicMessage event = DynamicMessage.newBuilder(msgDesc)
				.setField(msgDesc.findFieldByName("amount_cents"), 250005L)
				.setField(msgDesc.findFieldByName("seq"), -1L) // max uint64
				.setField(msgDesc.findFieldByName("active"), true)
				.setField(msgDesc.findFieldByName("raw_ref"), ByteString.copyFromUtf8("ABC"))
				.addRepeatedField(msgDesc.findFieldByName("tags"), "SEPA")
				.addRepeatedField(msgDesc.findFieldByName("tags"), "INSTANT")
				.setField(msgDesc.findFieldByName("created_at"),
						Timestamp.newBuilder().setSeconds(1766150400L).setNanos(0).build())
				.setField(msgDesc.findFieldByName("sla"), Duration.newBuilder().setSeconds(90L).setNanos(0).build())
				.build();

		Map<String, Object> decoded = DmnProtobufRecordCodec.<DynamicMessage>forJsonFieldNames().decodeInputs(event);
		assertThat(decoded.get("amountCents")).isEqualTo(new BigDecimal("250005"));
		assertThat(decoded.get("seq")).isEqualTo(new BigDecimal("18446744073709551615"));
		assertThat(decoded.get("active")).isEqualTo(Boolean.TRUE);
		assertThat(decoded.get("rawRef")).isEqualTo("QUJD");
		assertThat(decoded.get("tags")).isEqualTo(List.of("SEPA", "INSTANT"));
		assertThat(decoded.get("createdAt")).isEqualTo(Instant.ofEpochSecond(1766150400L).atOffset(ZoneOffset.UTC));
		assertThat(decoded.get("sla")).isEqualTo(java.time.Duration.ofSeconds(90));
	}

	@Test
	void rejectsNonFiniteStructNumbersWithFieldPath() {
		Struct bad = Struct.newBuilder().putFields("Amount", Value.newBuilder().setNumberValue(Double.NaN).build())
				.build();
		DmnProtobufRecordCodec<Struct> codec = DmnProtobufRecordCodec.forProtoFieldNames();
		assertThatThrownBy(() -> codec.decodeInputs(bad)).isInstanceOf(DmnRecordCodecException.class)
				.satisfies(ex -> assertThat(((DmnRecordCodecException) ex).fieldPath()).isEqualTo("Amount"));
	}

	@Test
	void enrichesAndRoutesProtobufStructRecordsViaTopologyHelper() {
		DmnSource source = new DmnSource(DmnSourceId.of("urn:finmsg:ks:proto:test.decision"),
				MODEL_DSL.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult res = new DmnCompiler().compile(source);
		assertThat(res.isSuccess()).isTrue();
		DmnCompiledModel compiled = res.compiledModel().orElseThrow();

		DmnKafkaStreamsEvaluator evaluator = DmnKafkaStreamsEvaluator.forRuntimeModel(compiled.optimizedModel().model(),
				compiled.inputSlots(), compiled.decisionSlots(), "Route", "sha256:proto-test", "1.0.0", false);

		Serde<Struct> structSerde = structSerde();
		Serde<DmnOutcomeEnvelope> outcomeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();

		StreamsBuilder builder = new StreamsBuilder();
		DmnKafkaStreamsTopology.enrichAndRoute(builder.stream("proto.in", Consumed.with(Serdes.String(), structSerde)),
				evaluator, DmnProtobufRecordCodec.forProtoFieldNames(), DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE,
				"proto.ok", "proto.dlq", Serdes.String(), outcomeSerde);

		Properties props = new Properties();
		props.put(StreamsConfig.APPLICATION_ID_CONFIG, "dmn-ks-proto-test");
		props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
			TestInputTopic<String, Struct> in = driver.createInputTopic("proto.in", Serdes.String().serializer(),
					structSerde.serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> ok = driver.createOutputTopic("proto.ok",
					Serdes.String().deserializer(), outcomeSerde.deserializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> dlq = driver.createOutputTopic("proto.dlq",
					Serdes.String().deserializer(), outcomeSerde.deserializer());

			in.pipeInput("k1", Struct.newBuilder().putFields("Amount", Value.newBuilder().setNumberValue(15000).build())
					.putFields("Currency", Value.newBuilder().setStringValue("EUR").build()).build());
			in.pipeInput("k-tomb", (Struct) null);
			in.pipeInput("k-nan",
					Struct.newBuilder()
							.putFields("Amount", Value.newBuilder().setNumberValue(Double.POSITIVE_INFINITY).build())
							.putFields("Currency", Value.newBuilder().setStringValue("EUR").build()).build());

			TestRecord<String, DmnOutcomeEnvelope> r1 = ok.readRecord();
			assertThat(r1.key()).isEqualTo("k1");
			assertThat(r1.value().isOk()).isTrue();
			assertThat(r1.value().result()).isEqualTo("HIGH_EUR");

			TestRecord<String, DmnOutcomeEnvelope> tomb = ok.readRecord();
			assertThat(tomb.key()).isEqualTo("k-tomb");
			assertThat(tomb.value()).isNull();
			assertThat(ok.isEmpty()).isTrue();

			TestRecord<String, DmnOutcomeEnvelope> bad = dlq.readRecord();
			assertThat(bad.key()).isEqualTo("k-nan");
			assertThat(bad.value().status()).isEqualTo(DmnOutcomeStatus.MALFORMED_INPUT);
			assertThat(bad.value().error().fieldPath()).isEqualTo("Amount");
			assertThat(dlq.isEmpty()).isTrue();
		}
	}
}
