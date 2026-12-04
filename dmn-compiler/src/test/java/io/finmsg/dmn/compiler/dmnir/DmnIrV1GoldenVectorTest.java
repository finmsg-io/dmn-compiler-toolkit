package io.finmsg.dmn.compiler.dmnir;

import static org.junit.jupiter.api.Assertions.*;

import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.InMemoryDmnModelResolver;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.dmnir.codec.DmnIrCanonicalizer;
import io.finmsg.dmn.dmnir.codec.DmnIrValidationException;
import io.finmsg.dmn.dmnir.proto.v0.DmnIrArtifact;
import io.finmsg.dmn.dmnir.proto.v0.DmnIrSchemaVersion;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Verifies ADR-0027 golden test vectors (GV-01 through GV-06) and canonical
 * SHA-256 invariance across Java. Run with {@code -Ddmnir.golden.update=true}
 * to regenerate committed binary vectors and {@code digests.tsv}.
 */
class DmnIrV1GoldenVectorTest {
	private static final String DMN_NS = "https://www.omg.org/spec/DMN/20230324/MODEL/";
	private static final String FEEL_NS = "https://www.omg.org/spec/DMN/20230324/FEEL/";

	private static Path goldenDir() {
		Path fromCompiler = Path.of("../dmn-ir-codec/src/test/resources/golden-vectors").normalize();
		if (Files.isDirectory(fromCompiler)) {
			return fromCompiler;
		}
		return Path.of("dmn-ir-codec/src/test/resources/golden-vectors").normalize();
	}

	private static DmnSource dmn(String file, String namespace, String body) {
		String xml = """
				<definitions xmlns="%s" expressionLanguage="%s" id="def-%s" name="%s" namespace="%s">
				%s
				</definitions>
				""".formatted(DMN_NS, FEEL_NS, file.replace(".dmn", ""), file.replace(".dmn", ""), namespace, body);
		return new DmnSource(DmnSourceId.of("memory:/" + file), xml.getBytes(StandardCharsets.UTF_8));
	}

	private static DmnIrArtifactReader.VerifiedArtifact buildGv01() {
		var src = dmn("gv01.dmn", "urn:finmsg:gv01:scalar",
				"""
						<inputData id="amount" name="Amount"><variable id="amount-var" name="Amount" typeRef="number"/></inputData>
						<decision id="doubled" name="Doubled">
						  <variable id="doubled-var" name="Doubled" typeRef="number"/>
						  <informationRequirement><requiredInput href="#amount"/></informationRequirement>
						  <literalExpression><text>Amount * 2</text></literalExpression>
						</decision>
						""");
		return new DmnIrScalarProducer().produce(src);
	}

	private static DmnIrArtifactReader.VerifiedArtifact buildGv02() {
		var catalog = dmn("catalog.dmn", "urn:finmsg:gv02:catalog", """
				<itemDefinition id="tItem" name="tItem">
				  <itemComponent id="c-code" name="Code"><typeRef>string</typeRef></itemComponent>
				  <itemComponent id="c-date" name="AsOf"><typeRef>date</typeRef></itemComponent>
				  <itemComponent id="c-val" name="Value"><typeRef>number</typeRef></itemComponent>
				</itemDefinition>
				<itemDefinition id="tNums" name="tNums" isCollection="true"><typeRef>number</typeRef></itemDefinition>
				<businessKnowledgeModel id="bkm-add" name="AddBonus">
				  <variable name="AddBonus" typeRef="number"/>
				  <encapsulatedLogic kind="FEEL">
				    <formalParameter name="Base" typeRef="number"/>
				    <formalParameter name="Bonus" typeRef="number"/>
				    <literalExpression><text>Base + Bonus</text></literalExpression>
				  </encapsulatedLogic>
				</businessKnowledgeModel>
				""");
		var root = dmn("root.dmn", "urn:finmsg:gv02:root",
				"""
						<import name="cat" namespace="urn:finmsg:gv02:catalog" locationURI="catalog.dmn" importType="%s"/>
						<inputData id="rec" name="Rec"><variable name="Rec" typeRef="cat.tItem"/></inputData>
						<inputData id="scores" name="Scores"><variable name="Scores" typeRef="cat.tNums"/></inputData>
						<decision id="tier" name="Tier">
						  <variable name="Tier" typeRef="number"/>
						  <informationRequirement><requiredInput href="#rec"/></informationRequirement>
						  <decisionTable hitPolicy="FIRST">
						    <input label="Value"><inputExpression typeRef="number"><text>Rec.Value</text></inputExpression></input>
						    <output name="Tier" typeRef="number"/>
						    <rule id="r1"><inputEntry><text>&gt;= 100</text></inputEntry><outputEntry><text>20</text></outputEntry></rule>
						    <rule id="r2"><inputEntry><text>-</text></inputEntry><outputEntry><text>5</text></outputEntry></rule>
						  </decisionTable>
						</decision>
						<decision id="total" name="Total">
						  <variable name="Total" typeRef="number"/>
						  <informationRequirement><requiredInput href="#rec"/></informationRequirement>
						  <informationRequirement><requiredInput href="#scores"/></informationRequirement>
						  <informationRequirement><requiredDecision href="#tier"/></informationRequirement>
						  <knowledgeRequirement><requiredKnowledge href="urn:finmsg:gv02:catalog#bkm-add"/></knowledgeRequirement>
						  <context>
						    <contextEntry>
						      <variable name="Scale"/>
						      <functionDefinition kind="FEEL">
						        <formalParameter name="x" typeRef="number"/>
						        <literalExpression><text>x + 1</text></literalExpression>
						      </functionDefinition>
						    </contextEntry>
						    <contextEntry>
						      <literalExpression><text>if Rec.AsOf &gt;= date("2025-01-01") then cat.AddBonus(Scale(Rec.Value), Tier) + count(Scores[item &gt; 0]) else 0</text></literalExpression>
						    </contextEntry>
						  </context>
						</decision>
						"""
						.formatted(DMN_NS));
		return new DmnIrScalarProducer().produce(root, new InMemoryDmnModelResolver(List.of(catalog)));
	}

	private static byte[] appendUnknownFieldTag99(byte[] validBytes) throws Exception {
		// Field 99, wire type 0 (varint) => tag = (99 << 3) | 0 = 792 => varint 0x98,
		// 0x06; value = 1 (0x01)
		ByteArrayOutputStream out = new ByteArrayOutputStream(validBytes.length + 3);
		out.write(validBytes);
		out.write(0x98);
		out.write(0x06);
		out.write(0x01);
		return out.toByteArray();
	}

	@Test
	void goldenVectorsMatchContractAndDigests() throws Exception {
		Path dir = goldenDir();
		boolean update = Boolean.getBoolean("dmnir.golden.update");

		var gv01 = buildGv01();
		var gv02 = buildGv02();

		assertEquals(1, gv01.artifact().getSchemaVersion().getMajor());
		assertEquals(0, gv01.artifact().getSchemaVersion().getMinor());
		assertEquals(DmnIrArtifactReader.V1_SEMANTICS_VERSION, gv01.artifact().getSemanticsVersion());
		assertEquals(List.of(DmnIrArtifactReader.V1_CAPABILITY), gv01.artifact().getRequiredCapabilitiesList());
		assertFalse(gv01.isLegacyV0());
		assertFalse(gv02.isLegacyV0());

		// GV-01 evaluation check
		var gv01Result = new DmnIrRuntimeAdapter().adapt(gv01).evaluate(
				Map.of(new DmnIrRuntimeAdapter.ElementId("urn:finmsg:gv01:scalar", "amount"), new BigDecimal("21.5")));
		assertEquals(0, new BigDecimal("43.0").compareTo(
				(BigDecimal) gv01Result.get(new DmnIrRuntimeAdapter.ElementId("urn:finmsg:gv01:scalar", "doubled"))));

		// GV-02 evaluation check: Rec.Value=120 -> Scale(120)=121, Tier=20 ->
		// AddBonus=141, count([10,-2,5]>0)=2 -> 143
		var gv02Result = new DmnIrRuntimeAdapter().adapt(gv02)
				.evaluate(Map.of(new DmnIrRuntimeAdapter.ElementId("urn:finmsg:gv02:root", "rec"),
						Map.of("Code", "A1", "AsOf", LocalDate.of(2026, 6, 15), "Value", new BigDecimal("120")),
						new DmnIrRuntimeAdapter.ElementId("urn:finmsg:gv02:root", "scores"),
						List.of(new BigDecimal("10"), new BigDecimal("-2"), new BigDecimal("5"))));
		assertEquals(0, new BigDecimal("143").compareTo(
				(BigDecimal) gv02Result.get(new DmnIrRuntimeAdapter.ElementId("urn:finmsg:gv02:root", "total"))));

		// GV-04a: v1.99
		byte[] gv04a = gv01.artifact().toBuilder()
				.setSchemaVersion(DmnIrSchemaVersion.newBuilder().setMajor(1).setMinor(99)).build().toByteArray();
		// GV-04b: unknown required_capabilities entry
		byte[] gv04b = gv01.artifact().toBuilder().addRequiredCapabilities("dmnir.v1.future").build().toByteArray();
		// GV-05: unknown wire field tag
		byte[] gv05 = appendUnknownFieldTag99(gv01.canonicalBytes());
		// GV-06: major = 2
		byte[] gv06 = gv01.artifact().toBuilder()
				.setSchemaVersion(DmnIrSchemaVersion.newBuilder().setMajor(2).setMinor(0)).build().toByteArray();

		var reader = new DmnIrArtifactReader();
		List<String> legacyFiles = List.of("gv-03-legacy-v0/0001-input-data-string.dmnir",
				"gv-03-legacy-v0/0014-loan-comparison.dmnir", "gv-03-legacy-v0/0087-chapter-11-example.dmnir",
				"gv-03-legacy-v0/closures-0.11.dmnir");

		if (update) {
			Files.createDirectories(dir);
			Files.write(dir.resolve("gv-01-minimal-scalar-v1.dmnir"), gv01.canonicalBytes());
			Files.write(dir.resolve("gv-02-multimodel-v1.dmnir"), gv02.canonicalBytes());
			Files.write(dir.resolve("gv-04a-unsupported-minor-v1.99.dmnir"), gv04a);
			Files.write(dir.resolve("gv-04b-unknown-capability-v1.dmnir"), gv04b);
			Files.write(dir.resolve("gv-05-unknown-wire-field-v1.dmnir"), gv05);
			Files.write(dir.resolve("gv-06-unsupported-major-v2.dmnir"), gv06);

			StringBuilder tsv = new StringBuilder();
			tsv.append("# ADR-0027 cross-language canonical-wire-bytes SHA-256 golden digests\n");
			tsv.append("file\tsha256\n");
			tsv.append("gv-01-minimal-scalar-v1.dmnir\t").append(gv01.sha256()).append('\n');
			tsv.append("gv-02-multimodel-v1.dmnir\t").append(gv02.sha256()).append('\n');
			for (String rel : legacyFiles) {
				var legacy = reader.read(Files.readAllBytes(dir.resolve(rel)));
				assertTrue(legacy.isLegacyV0(), rel);
				tsv.append(rel).append('\t').append(legacy.sha256()).append('\n');
			}
			Files.writeString(dir.resolve("digests.tsv"), tsv.toString(), StandardCharsets.UTF_8);
		}

		// Verify committed files and digests.tsv
		assertArrayEquals(Files.readAllBytes(dir.resolve("gv-01-minimal-scalar-v1.dmnir")), gv01.canonicalBytes());
		assertArrayEquals(Files.readAllBytes(dir.resolve("gv-02-multimodel-v1.dmnir")), gv02.canonicalBytes());

		Map<String, String> expectedDigests = new LinkedHashMap<>();
		for (String line : Files.readAllLines(dir.resolve("digests.tsv"), StandardCharsets.UTF_8)) {
			if (line.isBlank() || line.startsWith("#") || line.startsWith("file\t")) {
				continue;
			}
			String[] parts = line.split("\t");
			expectedDigests.put(parts[0], parts[1]);
		}
		assertEquals(6, expectedDigests.size());
		for (var entry : expectedDigests.entrySet()) {
			var verified = reader.read(Files.readAllBytes(dir.resolve(entry.getKey())));
			assertEquals(entry.getValue(), verified.sha256(), entry.getKey());
			assertNotNull(new DmnIrRuntimeAdapter().adapt(verified));
		}

		// Negative vectors (GV-04a, GV-04b, GV-05, GV-06)
		assertEquals(DmnIrValidationException.Code.UNSUPPORTED_VERSION,
				assertThrows(DmnIrValidationException.class,
						() -> reader.read(Files.readAllBytes(dir.resolve("gv-04a-unsupported-minor-v1.99.dmnir"))))
						.code());
		assertEquals(DmnIrValidationException.Code.UNSUPPORTED_CAPABILITY,
				assertThrows(DmnIrValidationException.class,
						() -> reader.read(Files.readAllBytes(dir.resolve("gv-04b-unknown-capability-v1.dmnir"))))
						.code());
		assertEquals(DmnIrValidationException.Code.UNKNOWN_FIELD,
				assertThrows(DmnIrValidationException.class,
						() -> reader.read(Files.readAllBytes(dir.resolve("gv-05-unknown-wire-field-v1.dmnir"))))
						.code());
		assertEquals(DmnIrValidationException.Code.UNSUPPORTED_VERSION, assertThrows(DmnIrValidationException.class,
				() -> reader.read(Files.readAllBytes(dir.resolve("gv-06-unsupported-major-v2.dmnir")))).code());

		// Canonicalization invariance: permuting models, inputs, decisions,
		// dependencies keeps identical bytes & SHA-256
		DmnIrArtifact.Builder permuted = gv02.artifact().toBuilder();
		var modelsReversed = new ArrayList<>(permuted.getModelsList());
		Collections.reverse(modelsReversed);
		permuted.clearModels().addAllModels(modelsReversed);
		for (int i = 0; i < permuted.getModelsCount(); i++) {
			var m = permuted.getModelsBuilder(i);
			var inputsRev = new ArrayList<>(m.getInputsList());
			Collections.reverse(inputsRev);
			m.clearInputs().addAllInputs(inputsRev);
			var decsRev = new ArrayList<>(m.getDecisionsList());
			Collections.reverse(decsRev);
			m.clearDecisions().addAllDecisions(decsRev);
			for (int j = 0; j < m.getDecisionsCount(); j++) {
				var depsRev = new ArrayList<>(m.getDecisions(j).getDependenciesList());
				Collections.reverse(depsRev);
				m.getDecisionsBuilder(j).clearDependencies().addAllDependencies(depsRev);
			}
		}
		var verifiedPermuted = reader.read(permuted.build().toByteArray());
		assertEquals(gv02.sha256(), verifiedPermuted.sha256());
		assertArrayEquals(gv02.canonicalBytes(), verifiedPermuted.canonicalBytes());
		assertEquals(gv02.sha256(), DmnIrCanonicalizer.sha256(permuted.build()));
	}
}
