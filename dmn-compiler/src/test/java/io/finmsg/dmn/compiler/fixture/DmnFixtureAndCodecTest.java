package io.finmsg.dmn.compiler.fixture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.finmsg.dmn.compiler.diff.SimpleJsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DmnFixtureAndCodecTest {

	private static Path repoAsset(String name) {
		Path direct = Path.of("docs/assets", name);
		if (Files.exists(direct)) {
			return direct;
		}
		return Path.of("../docs/assets", name);
	}

	@Test
	@SuppressWarnings("unchecked")
	void exactValueCodecPassesAllGoldenVectors() throws Exception {
		Path vectorsPath = repoAsset("exact-value-codec-vectors-v1.json");
		assertThat(vectorsPath).exists();
		Map<String, Object> root = (Map<String, Object>) SimpleJsonParser
				.parse(Files.readString(vectorsPath, StandardCharsets.UTF_8));
		assertThat(root.get("schemaVersion")).isEqualTo("exact-value-codec-vectors/v1");

		List<Map<String, Object>> vectors = (List<Map<String, Object>>) root.get("vectors");
		assertThat(vectors).isNotEmpty();

		for (Map<String, Object> v : vectors) {
			String id = (String) v.get("id");
			Object decoded = DmnValueCodec.decode(v.get("json"), id);
			String expectedJavaType = (String) v.get("expectedJavaType");
			if ("Map".equals(expectedJavaType)) {
				assertThat(decoded).as("vector %s", id).isInstanceOf(Map.class);
				Map<String, Object> m = (Map<String, Object>) decoded;
				for (String k : (List<String>) v.get("expectedKeys")) {
					assertThat(m).as("vector %s key %s", id, k).containsKey(k);
				}
				for (String k : (List<String>) v.get("expectedAbsentKeys")) {
					assertThat(m).as("vector %s absent key %s", id, k).doesNotContainKey(k);
				}
			} else if ("List".equals(expectedJavaType)) {
				assertThat(decoded).as("vector %s", id).isInstanceOf(List.class);
			} else {
				assertThat(decoded.getClass().getSimpleName()).as("vector %s", id).isEqualTo(expectedJavaType);
			}

			if (v.containsKey("expectedCanonicalString")) {
				assertThat(DmnValueCodec.canonicalString(decoded)).as("vector %s canonical", id)
						.isEqualTo(v.get("expectedCanonicalString"));
			}
			String encoded = DmnValueCodec.encodeJson(decoded);
			assertThat(encoded).as("vector %s encoded", id).isEqualTo(v.get("expectedEncodedJson"));

			// Round-trip re-decode
			Object roundTripped = DmnValueCodec.decode(SimpleJsonParser.parse(encoded), id + ".roundtrip");
			assertThat(DmnValueCodec.encodeJson(roundTripped)).as("vector %s roundtrip", id).isEqualTo(encoded);
		}
	}

	@Test
	void fixtureLoaderParsesV1EnvelopeAndLegacyArray() {
		String v1 = """
				{
				  "schemaVersion": "fixture/v1",
				  "description": "Reviewed cases",
				  "model": "policy.decision",
				  "cases": [
				    {
				      "id": "case-1",
				      "inputs": {
				        "Amount": { "$dmnType": "decimal", "value": "1000.005" },
				        "TradeDate": { "$dmnType": "date", "value": "2026-12-14" },
				        "Notes": null
				      },
				      "expected": { "Approved": true },
				      "tags": ["smoke"]
				    }
				  ]
				}
				""";
		DmnFixture fixture = DmnFixtureLoader.parse(v1, "cases.fixture.json");
		assertThat(fixture.schemaVersion()).isEqualTo(DmnFixture.SCHEMA_V1);
		assertThat(fixture.legacyFormat()).isFalse();
		assertThat(fixture.cases()).hasSize(1);
		DmnFixture.FixtureCase fc = fixture.cases().getFirst();
		assertThat(fc.id()).isEqualTo("case-1");
		assertThat(fc.hasAssertions()).isTrue();
		assertThat(fc.inputs()).containsKey("Notes");
		assertThat(fc.inputs().get("Notes")).isNull();
		assertThat(DmnValueCodec.canonicalString(fc.inputs().get("Amount"))).isEqualTo("1000.005");

		String legacy = "[{\"id\":\"legacy-1\",\"inputs\":{\"X\":42}}]";
		DmnFixture legacyFixture = DmnFixtureLoader.parse(legacy, "legacy.json");
		assertThat(legacyFixture.legacyFormat()).isTrue();
		assertThat(legacyFixture.cases()).hasSize(1);
		assertThat(legacyFixture.cases().getFirst().hasAssertions()).isFalse();
	}

	@Test
	void fixtureLoaderRejectsMissingInputsAndMalformedRecordsWithPaths() {
		// Missing inputs must NEVER silently default to {}
		assertThatThrownBy(() -> DmnFixtureLoader.parse("[{\"id\":\"bad-1\"}]", "bad.json"))
				.isInstanceOf(DmnFixtureException.class).hasMessageContaining("file=bad.json")
				.hasMessageContaining("record=0").hasMessageContaining("field=$[0].inputs");

		// Non-object inputs
		assertThatThrownBy(() -> DmnFixtureLoader.parse(
				"{\"schemaVersion\":\"fixture/v1\",\"cases\":[{\"id\":\"bad-2\",\"inputs\":123}]}", "v1-bad.json"))
				.isInstanceOf(DmnFixtureException.class).hasMessageContaining("file=v1-bad.json")
				.hasMessageContaining("record=0").hasMessageContaining("field=$.cases[0].inputs");

		// Duplicate case IDs
		assertThatThrownBy(() -> DmnFixtureLoader
				.parse("[{\"id\":\"dup\",\"inputs\":{}},{\"id\":\"dup\",\"inputs\":{}}]", "dup.json"))
				.isInstanceOf(DmnFixtureException.class).hasMessageContaining("record=1")
				.hasMessageContaining("field=$[1].id");

		// Unsupported schemaVersion
		assertThatThrownBy(
				() -> DmnFixtureLoader.parse("{\"schemaVersion\":\"fixture/v99\",\"cases\":[]}", "future.json"))
				.isInstanceOf(DmnFixtureException.class).hasMessageContaining("field=$.schemaVersion");
	}
}
