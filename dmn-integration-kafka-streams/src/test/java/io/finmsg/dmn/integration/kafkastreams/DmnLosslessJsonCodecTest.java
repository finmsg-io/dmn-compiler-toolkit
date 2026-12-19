package io.finmsg.dmn.integration.kafkastreams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import org.apache.kafka.common.serialization.Serde;
import org.junit.jupiter.api.Test;

class DmnLosslessJsonCodecTest {

	@Test
	@SuppressWarnings("unchecked")
	void conformsBitForBitToGoldenExactValueVectorsV1() throws Exception {
		Path vectorsPath = Path.of("..", "docs", "assets", "exact-value-codec-vectors-v1.json");
		assertThat(vectorsPath).exists();
		Map<String, Object> doc = DmnLosslessJsonCodec.decodeObject(Files.readString(vectorsPath));
		List<Map<String, Object>> vectors = (List<Map<String, Object>>) doc.get("vectors");
		assertThat(vectors).isNotEmpty();

		for (Map<String, Object> vector : vectors) {
			String id = (String) vector.get("id");
			Object decoded = vector.get("json");
			String expectedJavaType = (String) vector.get("expectedJavaType");
			String expectedEncodedJson = (String) vector.get("expectedEncodedJson");
			String expectedCanonical = (String) vector.get("expectedCanonicalString");

			switch (expectedJavaType) {
				case "BigDecimal" -> {
					assertThat(decoded).as(id).isInstanceOf(BigDecimal.class);
					assertThat(((BigDecimal) decoded).toPlainString()).as(id).isEqualTo(expectedCanonical);
				}
				case "Map" -> {
					assertThat(decoded).as(id).isInstanceOf(Map.class);
					Map<String, Object> m = (Map<String, Object>) decoded;
					for (String k : (List<String>) vector.get("expectedKeys")) {
						assertThat(m).as(id).containsKey(k);
					}
					for (String k : (List<String>) vector.get("expectedAbsentKeys")) {
						assertThat(m).as(id).doesNotContainKey(k);
					}
				}
				case "List" -> assertThat(decoded).as(id).isInstanceOf(List.class);
				case "LocalDate" -> {
					assertThat(decoded).as(id).isInstanceOf(LocalDate.class);
					assertThat(decoded.toString()).as(id).isEqualTo(expectedCanonical);
				}
				case "OffsetTime" -> {
					assertThat(decoded).as(id).isInstanceOf(OffsetTime.class);
					assertThat(DateTimeFormatter.ISO_OFFSET_TIME.format((OffsetTime) decoded)).as(id)
							.isEqualTo(expectedCanonical);
				}
				case "OffsetDateTime" -> {
					assertThat(decoded).as(id).isInstanceOf(OffsetDateTime.class);
					assertThat(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format((OffsetDateTime) decoded)).as(id)
							.isEqualTo(expectedCanonical);
				}
				case "Duration" -> {
					assertThat(decoded).as(id).isInstanceOf(Duration.class);
					assertThat(decoded.toString()).as(id).isEqualTo(expectedCanonical);
				}
				case "Period" -> {
					assertThat(decoded).as(id).isInstanceOf(Period.class);
					assertThat(decoded.toString()).as(id).isEqualTo(expectedCanonical);
				}
				default -> throw new AssertionError("Unhandled expectedJavaType: " + expectedJavaType);
			}

			String reEncoded = DmnLosslessJsonCodec.encode(decoded);
			assertThat(reEncoded).as("re-encoded JSON for " + id).isEqualTo(expectedEncodedJson);
		}
	}

	@Test
	void outcomeEnvelopeSerdeRoundTripsAndPreservesTombstones() {
		try (Serde<DmnOutcomeEnvelope> serde = DmnLosslessJsonSerde.outcomeEnvelopeSerde()) {
			assertThat(serde.serializer().serialize("t", null)).isNull();
			assertThat(serde.deserializer().deserialize("t", null)).isNull();

			DmnOutcomeEnvelope env = DmnOutcomeEnvelope.ok("sha256:abc123", "1.6.0", "Fee",
					new BigDecimal("12345678901234567890.000001"), null);
			byte[] bytes = serde.serializer().serialize("t", env);
			DmnOutcomeEnvelope decoded = serde.deserializer().deserialize("t", bytes);

			assertThat(decoded.contractVersion()).isEqualTo("dmn.outcome/1");
			assertThat(decoded.status()).isEqualTo(DmnOutcomeStatus.OK);
			assertThat(decoded.modelDigest()).isEqualTo("sha256:abc123");
			assertThat(decoded.modelVersion()).isEqualTo("1.6.0");
			assertThat(decoded.decisionName()).isEqualTo("Fee");
			assertThat(decoded.result()).isEqualTo(new BigDecimal("12345678901234567890.000001"));
			assertThat(decoded.error()).isNull();
		}
	}

	@Test
	void rejectsMalformedPayloadsWithFieldPaths() {
		assertThatThrownBy(() -> DmnLosslessJsonCodec.decodeObject("{not-json"))
				.isInstanceOf(DmnRecordCodecException.class);
		assertThatThrownBy(() -> DmnLosslessJsonCodec.decodeObject("[1, 2, 3]"))
				.isInstanceOf(DmnRecordCodecException.class).hasMessageContaining("top-level JSON object");
		assertThatThrownBy(() -> DmnLosslessJsonCodec
				.decodeObject("{\"Payment\":{\"Date\":{\"$dmnType\":\"date\",\"value\":\"not-a-date\"}}}"))
				.isInstanceOf(DmnRecordCodecException.class)
				.satisfies(ex -> assertThat(((DmnRecordCodecException) ex).fieldPath()).isEqualTo("Payment.Date"));
		assertThatThrownBy(() -> DmnLosslessJsonCodec
				.decodeObject("{\"x\":{\"$dmnType\":\"decimal\",\"value\":\"1.5\",\"extra\":true}}"))
				.isInstanceOf(DmnRecordCodecException.class)
				.satisfies(ex -> assertThat(((DmnRecordCodecException) ex).fieldPath()).isEqualTo("x"));
	}
}
