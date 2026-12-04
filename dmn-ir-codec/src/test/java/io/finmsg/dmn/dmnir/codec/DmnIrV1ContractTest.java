package io.finmsg.dmn.dmnir.codec;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Verifies ADR-0027 committed golden vectors (GV-01 through GV-06) directly in
 * {@code dmn-ir-codec}.
 */
class DmnIrV1ContractTest {
	private static byte[] resource(String name) throws Exception {
		try (InputStream in = DmnIrV1ContractTest.class.getResourceAsStream("/golden-vectors/" + name)) {
			assertNotNull(in, "Missing golden vector resource: " + name);
			return in.readAllBytes();
		}
	}

	@Test
	void acceptsV1AndRetainedLegacyV0WithExpectedSha256Digests() throws Exception {
		var reader = new DmnIrArtifactReader();
		String tsv = new String(resource("digests.tsv"), StandardCharsets.UTF_8);
		Map<String, String> expected = new LinkedHashMap<>();
		for (String line : tsv.split("\r?\n")) {
			if (line.isBlank() || line.startsWith("#") || line.startsWith("file\t")) {
				continue;
			}
			String[] parts = line.split("\t");
			expected.put(parts[0], parts[1]);
		}
		assertFalse(expected.isEmpty());
		for (var entry : expected.entrySet()) {
			var verified = reader.read(resource(entry.getKey()));
			assertEquals(entry.getValue(), verified.sha256(), entry.getKey());
			assertTrue(verified.sha256().matches("sha256:[0-9a-f]{64}"));
			if (entry.getKey().startsWith("gv-03-legacy-v0/")) {
				assertTrue(verified.isLegacyV0(), entry.getKey());
			} else {
				assertFalse(verified.isLegacyV0(), entry.getKey());
				assertEquals(1, verified.artifact().getSchemaVersion().getMajor());
				assertEquals(0, verified.artifact().getSchemaVersion().getMinor());
			}
		}
	}

	@Test
	void rejectsNegativeGoldenVectorsDeterministically() throws Exception {
		var reader = new DmnIrArtifactReader();
		assertEquals(DmnIrValidationException.Code.UNSUPPORTED_VERSION, assertThrows(DmnIrValidationException.class,
				() -> reader.read(resource("gv-04a-unsupported-minor-v1.99.dmnir"))).code());
		assertEquals(DmnIrValidationException.Code.UNSUPPORTED_CAPABILITY, assertThrows(DmnIrValidationException.class,
				() -> reader.read(resource("gv-04b-unknown-capability-v1.dmnir"))).code());
		assertEquals(DmnIrValidationException.Code.UNKNOWN_FIELD, assertThrows(DmnIrValidationException.class,
				() -> reader.read(resource("gv-05-unknown-wire-field-v1.dmnir"))).code());
		assertEquals(DmnIrValidationException.Code.UNSUPPORTED_VERSION, assertThrows(DmnIrValidationException.class,
				() -> reader.read(resource("gv-06-unsupported-major-v2.dmnir"))).code());
	}
}
