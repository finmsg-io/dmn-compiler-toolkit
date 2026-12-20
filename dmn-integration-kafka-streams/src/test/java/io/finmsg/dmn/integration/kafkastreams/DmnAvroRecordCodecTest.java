package io.finmsg.dmn.integration.kafkastreams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.apache.avro.Conversions;
import org.apache.avro.LogicalTypes;
import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericFixed;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.generic.IndexedRecord;
import org.apache.avro.util.Utf8;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.Test;

class DmnAvroRecordCodecTest {

	@Test
	void decodesAvroDecimalLogicalTypesTemporalsAndCollectionsLosslessly() {
		Schema bytesDecimal = LogicalTypes.decimal(30, 8).addToSchema(Schema.create(Schema.Type.BYTES));
		Schema fixedDecimal = LogicalTypes.decimal(18, 4)
				.addToSchema(Schema.createFixed("FixedMoney", null, "io.finmsg.test", 12));
		Schema dateSchema = LogicalTypes.date().addToSchema(Schema.create(Schema.Type.INT));
		Schema timeMillisSchema = LogicalTypes.timeMillis().addToSchema(Schema.create(Schema.Type.INT));
		Schema timeMicrosSchema = LogicalTypes.timeMicros().addToSchema(Schema.create(Schema.Type.LONG));
		Schema tsMillisSchema = LogicalTypes.timestampMillis().addToSchema(Schema.create(Schema.Type.LONG));
		Schema tsMicrosSchema = LogicalTypes.timestampMicros().addToSchema(Schema.create(Schema.Type.LONG));
		Schema localTsMillisSchema = LogicalTypes.localTimestampMillis().addToSchema(Schema.create(Schema.Type.LONG));
		Schema localTsMicrosSchema = LogicalTypes.localTimestampMicros().addToSchema(Schema.create(Schema.Type.LONG));
		Schema tierEnum = Schema.createEnum("Tier", null, "io.finmsg.test", List.of("STANDARD", "VIP"));
		Schema nestedSchema = SchemaBuilder.record("Meta").namespace("io.finmsg.test").fields()
				.requiredString("country").optionalString("note").endRecord();

		Schema recordSchema = SchemaBuilder.record("PaymentEvent").namespace("io.finmsg.test").fields()
				.name("amountBytes").type(bytesDecimal).noDefault().name("feeFixed").type(fixedDecimal).noDefault()
				.name("tradeDate").type(dateSchema).noDefault().name("cutoffTimeMs").type(timeMillisSchema).noDefault()
				.name("cutoffTimeUs").type(timeMicrosSchema).noDefault().name("createdAtMs").type(tsMillisSchema)
				.noDefault().name("createdAtUs").type(tsMicrosSchema).noDefault().name("localAtMs")
				.type(localTsMillisSchema).noDefault().name("localAtUs").type(localTsMicrosSchema).noDefault()
				.name("tier").type(tierEnum).noDefault().name("meta").type(nestedSchema).noDefault().name("tags")
				.type(Schema.createArray(Schema.create(Schema.Type.STRING))).noDefault().name("attrs")
				.type(Schema.createMap(Schema.create(Schema.Type.LONG))).noDefault().requiredBoolean("vip")
				.requiredInt("count").optionalString("optionalField").endRecord();

		Conversions.DecimalConversion decimalConv = new Conversions.DecimalConversion();
		BigDecimal exactAmount = new BigDecimal("12345678901234567890.12345678");
		BigDecimal exactFee = new BigDecimal("42.0500");
		ByteBuffer amountBuf = decimalConv.toBytes(exactAmount, bytesDecimal, LogicalTypes.decimal(30, 8));
		GenericFixed feeFixedVal = decimalConv.toFixed(exactFee, fixedDecimal, LogicalTypes.decimal(18, 4));

		GenericRecord meta = new GenericData.Record(nestedSchema);
		meta.put("country", new Utf8("CH"));
		meta.put("note", null);

		LocalDate tradeDate = LocalDate.of(2026, 12, 20);
		LocalTime timeMs = LocalTime.of(9, 15, 30, 123_000_000);
		LocalTime timeUs = LocalTime.of(9, 15, 30, 123_456_000);
		Instant instantMs = Instant.parse("2026-12-20T09:15:30.123Z");
		Instant instantUs = Instant.parse("2026-12-20T09:15:30.123456Z");

		GenericRecord rec = new GenericData.Record(recordSchema);
		rec.put("amountBytes", amountBuf);
		rec.put("feeFixed", feeFixedVal);
		rec.put("tradeDate", (int) tradeDate.toEpochDay());
		rec.put("cutoffTimeMs", (int) (timeMs.toNanoOfDay() / 1_000_000L));
		rec.put("cutoffTimeUs", timeUs.toNanoOfDay() / 1_000L);
		rec.put("createdAtMs", instantMs.toEpochMilli());
		rec.put("createdAtUs", instantUs.getEpochSecond() * 1_000_000L + instantUs.getNano() / 1_000L);
		rec.put("localAtMs", instantMs.toEpochMilli());
		rec.put("localAtUs", instantUs.getEpochSecond() * 1_000_000L + instantUs.getNano() / 1_000L);
		rec.put("tier", new GenericData.EnumSymbol(tierEnum, "VIP"));
		rec.put("meta", meta);
		rec.put("tags", List.of(new Utf8("SWIFT"), new Utf8("SEPA")));
		rec.put("attrs", Map.of(new Utf8("hops"), 3L));
		rec.put("vip", true);
		rec.put("count", 7);
		rec.put("optionalField", null);

		Map<String, Object> decoded = DmnAvroRecordCodec.instance().decodeInputs(rec);

		assertThat(decoded.get("amountBytes")).isEqualTo(exactAmount);
		assertThat(decoded.get("feeFixed")).isEqualTo(exactFee);
		assertThat(decoded.get("tradeDate")).isEqualTo(tradeDate);
		assertThat(decoded.get("cutoffTimeMs")).isEqualTo(timeMs);
		assertThat(decoded.get("cutoffTimeUs")).isEqualTo(timeUs);
		assertThat(decoded.get("createdAtMs")).isEqualTo(instantMs.atOffset(ZoneOffset.UTC));
		assertThat(decoded.get("createdAtUs")).isEqualTo(instantUs.atOffset(ZoneOffset.UTC));
		assertThat(decoded.get("localAtMs")).isEqualTo(LocalDateTime.ofInstant(instantMs, ZoneOffset.UTC));
		assertThat(decoded.get("localAtUs")).isEqualTo(LocalDateTime.ofInstant(instantUs, ZoneOffset.UTC));
		assertThat(decoded.get("tier")).isEqualTo("VIP");
		assertThat(decoded.get("vip")).isEqualTo(Boolean.TRUE);
		assertThat(decoded.get("count")).isEqualTo(BigDecimal.valueOf(7));
		assertThat(decoded).containsKey("optionalField");
		assertThat(decoded.get("optionalField")).isNull();
		assertThat(decoded.get("tags")).isEqualTo(List.of("SWIFT", "SEPA"));
		assertThat(decoded.get("attrs")).isEqualTo(Map.of("hops", BigDecimal.valueOf(3)));
		@SuppressWarnings("unchecked")
		Map<String, Object> decodedMeta = (Map<String, Object>) decoded.get("meta");
		assertThat(decodedMeta).containsEntry("country", "CH").containsKey("note");
		assertThat(decodedMeta.get("note")).isNull();
	}

	@Test
	void rejectsNonFiniteDoubleWithFieldPath() {
		Schema schema = SchemaBuilder.record("BadMetric").namespace("io.finmsg.test").fields().requiredDouble("ratio")
				.endRecord();
		GenericRecord rec = new GenericData.Record(schema);
		rec.put("ratio", Double.NaN);

		assertThatThrownBy(() -> DmnAvroRecordCodec.instance().decodeInputs(rec))
				.isInstanceOf(DmnRecordCodecException.class).hasMessageContaining("Non-finite double")
				.extracting(ex -> ((DmnRecordCodecException) ex).fieldPath()).isEqualTo("ratio");
	}

	@Test
	void evaluatesAvroGenericRecordEndToEndInKafkaStreamsTopology() {
		String dsl = """
				model AvroPricing
				namespace "urn:finmsg:test:avro"
				input Amount: number
				input Vip: boolean
				decision Release: string
				  requires Amount, Vip
				  = if Vip and Amount >= 10000.005 then "PRIORITY_RELEASE" else "STANDARD"
				""";
		DmnCompilationResult compiled = new DmnCompiler()
				.compile(new DmnSource(DmnSourceId.of("memory:/avro.decision"), dsl.getBytes(StandardCharsets.UTF_8)));
		assertThat(compiled.isSuccess()).isTrue();

		var model = compiled.compiledModel().orElseThrow();
		DmnKafkaStreamsEvaluator evaluator = DmnKafkaStreamsEvaluator.forFunction("Release", "sha256:avro-test",
				"1.6.0", inputs -> model.evaluateDecision("Release", inputs));

		Schema decSchema = LogicalTypes.decimal(20, 4).addToSchema(Schema.create(Schema.Type.BYTES));
		Schema avroSchema = SchemaBuilder.record("Payment").namespace("io.finmsg.test").fields().name("Amount")
				.type(decSchema).noDefault().requiredBoolean("Vip").endRecord();

		Serde<IndexedRecord> avroSerde = inMemoryAvroSerde(avroSchema);
		Serde<DmnOutcomeEnvelope> outcomeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();

		StreamsBuilder builder = new StreamsBuilder();
		DmnKafkaStreamsTopology
				.enrich(builder.stream("payments.avro", Consumed.with(Serdes.String(), avroSerde)), evaluator,
						DmnAvroRecordCodec.instance(), DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE)
				.to("payments.out", Produced.with(Serdes.String(), outcomeSerde));

		Properties props = new Properties();
		props.put(StreamsConfig.APPLICATION_ID_CONFIG, "avro-dmn-test");
		props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
			TestInputTopic<String, IndexedRecord> in = driver.createInputTopic("payments.avro",
					Serdes.String().serializer(), avroSerde.serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic("payments.out",
					Serdes.String().deserializer(), outcomeSerde.deserializer());

			Conversions.DecimalConversion conv = new Conversions.DecimalConversion();
			GenericRecord rec = new GenericData.Record(avroSchema);
			rec.put("Amount", conv.toBytes(new BigDecimal("10000.0050"), decSchema, LogicalTypes.decimal(20, 4)));
			rec.put("Vip", true);

			in.pipeInput("tx-1", rec);
			TestRecord<String, DmnOutcomeEnvelope> result = out.readRecord();
			assertThat(result.value().isOk()).isTrue();
			assertThat(result.value().result()).isEqualTo("PRIORITY_RELEASE");
			assertThat(DmnOutcomeHeaders.readHeader(result.headers(), DmnOutcomeHeaders.OUTCOME_STATUS))
					.isEqualTo("OK");
		}
	}

	@Test
	void decodesPrimitivesMultiBranchUnionsAndRejectsInvalidInputs() {
		assertThatThrownBy(() -> DmnAvroRecordCodec.instance().decodeInputs(null))
				.isInstanceOf(DmnRecordCodecException.class);

		Schema multiUnion = Schema.createUnion(Schema.create(Schema.Type.NULL), Schema.create(Schema.Type.STRING),
				Schema.create(Schema.Type.INT), Schema.create(Schema.Type.BOOLEAN), Schema.create(Schema.Type.DOUBLE));
		Schema fixedRaw = Schema.createFixed("RawFixed", null, "io.finmsg.test", 3);
		Schema schema = SchemaBuilder.record("Primitives").namespace("io.finmsg.test").fields().requiredFloat("f")
				.requiredDouble("d").requiredBytes("b").name("fx").type(fixedRaw).noDefault().name("u1")
				.type(multiUnion).noDefault().name("u2").type(multiUnion).noDefault().endRecord();

		GenericRecord rec = new GenericData.Record(schema);
		rec.put("f", 1.5f);
		rec.put("d", 2.25d);
		rec.put("b", ByteBuffer.wrap(new byte[]{1, 2, 3}));
		rec.put("fx", new GenericData.Fixed(fixedRaw, new byte[]{4, 5, 6}));
		rec.put("u1", 42);
		rec.put("u2", "hello");

		Map<String, Object> decoded = DmnAvroRecordCodec.instance().decodeInputs(rec);
		assertThat(decoded.get("f")).isEqualTo(new BigDecimal("1.5"));
		assertThat(decoded.get("d")).isEqualTo(new BigDecimal("2.25"));
		assertThat(decoded.get("b")).isEqualTo("AQID");
		assertThat(decoded.get("fx")).isEqualTo("BAUG");
		assertThat(decoded.get("u1")).isEqualTo(BigDecimal.valueOf(42));
		assertThat(decoded.get("u2")).isEqualTo("hello");

		rec.put("f", Float.POSITIVE_INFINITY);
		assertThatThrownBy(() -> DmnAvroRecordCodec.instance().decodeInputs(rec))
				.isInstanceOf(DmnRecordCodecException.class).hasMessageContaining("Non-finite float");
	}

	private static Serde<IndexedRecord> inMemoryAvroSerde(Schema schema) {
		return Serdes.serdeFrom((topic, data) -> {
			if (data == null) {
				return null;
			}
			try {
				var baos = new java.io.ByteArrayOutputStream();
				var enc = org.apache.avro.io.EncoderFactory.get().binaryEncoder(baos, null);
				new org.apache.avro.generic.GenericDatumWriter<IndexedRecord>(schema).write(data, enc);
				enc.flush();
				return baos.toByteArray();
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}, (topic, bytes) -> {
			if (bytes == null) {
				return null;
			}
			try {
				var dec = org.apache.avro.io.DecoderFactory.get().binaryDecoder(bytes, null);
				return new org.apache.avro.generic.GenericDatumReader<IndexedRecord>(schema).read(null, dec);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		});
	}
}
