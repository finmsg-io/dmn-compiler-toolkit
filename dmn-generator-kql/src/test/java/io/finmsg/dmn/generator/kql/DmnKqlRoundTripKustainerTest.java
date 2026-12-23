package io.finmsg.dmn.generator.kql;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.diff.SimpleJsonParser;
import io.finmsg.dmn.compiler.importer.DmnKqlImporter;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * Verifies bi-directional KQL round-trip equivalence ({@code IDEA-029} Ph. 2):
 * {@code Original KQL} &rarr; {@link DmnKqlImporter} &rarr; {@code .decision}
 * &rarr; {@link DmnCompiler} &rarr; {@link DmnKqlGenerator} &rarr;
 * {@code Re-emitted KQL}.
 *
 * <p>
 * The structural &amp; {@link DmnRuntime} test always runs without Docker; the
 * live Kustainer equivalence check executes on Docker-enabled machines and
 * Linux CI runners.
 */
class DmnKqlRoundTripKustainerTest {

	private static final String KUSTAINER_IMAGE = "mcr.microsoft.com/azuredataexplorer/kustainer-linux:latest";
	private static final String DATABASE = "NetDefaultDB";

	private static final String ORIGINAL_SENTINEL_KQL = """
			let HighLimit = decimal(50000);
			InputEvents
			| extend RiskTier = case(
			    Amount > HighLimit and Country in ("KP", "IR", "SY"), "CRITICAL",
			    Velocity24h between (decimal(10) .. decimal(50)), "HIGH",
			    Amount <= decimal(1000), "LOW",
			    "MEDIUM"
			)
			| extend AlertFlag = iff(RiskTier in ("CRITICAL", "HIGH"), true, false)
			""";

	private static final String IMPORTABLE_KQL = """
			let HighLimit = 50000;
			datatable(Amount: decimal, Country: string, Velocity24h: decimal)
			| extend RiskTier = case(
			    Amount > HighLimit and Country in ("KP", "IR", "SY"), "CRITICAL",
			    Velocity24h between (10 .. 50), "HIGH",
			    Amount <= 1000, "LOW",
			    "MEDIUM"
			)
			| extend AlertFlag = iff(RiskTier in ("CRITICAL", "HIGH"), true, false)
			""";

	private static boolean isDockerAvailable() {
		try {
			return DockerClientFactory.instance().isDockerAvailable();
		} catch (Throwable t) {
			return false;
		}
	}

	@Test
	void roundTripImportCompileReEmitProducesValidBalancedKqlWithExactRuntimeSemantics() {
		DmnKqlImporter.ImportResult imported = DmnKqlImporter.importKql(IMPORTABLE_KQL, "SentinelRoundTrip");
		assertThat(imported.ok()).as("Import diagnostics: %s", imported.diagnostics()).isTrue();

		DmnSource src = new DmnSource(DmnSourceId.of("memory:///sentinel-roundtrip.decision"),
				imported.dsl().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult comp = new DmnCompiler().compile(src, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		assertThat(comp.isSuccess()).as("Compile diagnostics: %s\nDSL:\n%s", comp.diagnostics(), imported.dsl())
				.isTrue();
		DmnCompiledModel compiled = comp.compiledModel().orElseThrow();

		Map<Integer, String> slotNames = new LinkedHashMap<>();
		compiled.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
		compiled.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

		DmnKqlGeneratorResult reEmitted = new DmnKqlGenerator().generate(compiled.optimizedModel(),
				DmnKqlGeneratorOptions.tabularQuery("InputEvents", slotNames));
		String query = reEmitted.tabularQuery();
		assertThat(query).contains("| extend RiskTier =").contains("| extend AlertFlag =");

		// Structural invariant: balanced parentheses outside string literals
		int depth = 0;
		boolean inQuotes = false;
		for (int i = 0; i < query.length(); i++) {
			char c = query.charAt(i);
			if (c == '"' && (i == 0 || query.charAt(i - 1) != '\\')) {
				inQuotes = !inQuotes;
			} else if (!inQuotes) {
				if (c == '(') {
					depth++;
				} else if (c == ')') {
					depth--;
					assertThat(depth).as("Unbalanced closing paren at index %d in:\n%s", i, query)
							.isGreaterThanOrEqualTo(0);
				}
			}
		}
		assertThat(depth).as("Unclosed parens in re-emitted KQL:\n%s", query).isZero();

		// DmnRuntime ground truth check
		DmnRuntime rt = new DmnRuntime();
		DmnEvaluationResult eval = rt.evaluate(compiled.optimizedModel().model(),
				Map.of(compiled.inputSlots().get("Amount"), new BigDecimal("75000"),
						compiled.inputSlots().get("Country"), "KP", compiled.inputSlots().get("Velocity24h"),
						BigDecimal.ONE));
		assertThat(eval.slotValues().get(compiled.decisionSlots().get("RiskTier"))).isEqualTo("CRITICAL");
		assertThat(eval.slotValues().get(compiled.decisionSlots().get("AlertFlag"))).isEqualTo(Boolean.TRUE);
	}

	@Test
	void originalKqlAndRoundTrippedKqlProduceIdenticalResultsInLiveKustainer() throws Exception {
		Assumptions.assumeTrue(isDockerAvailable(),
				"Docker daemon unavailable; skipping live Kustainer round-trip equivalence test.");

		DmnKqlImporter.ImportResult imported = DmnKqlImporter.importKql(IMPORTABLE_KQL, "SentinelRoundTrip");
		assertThat(imported.ok()).isTrue();

		DmnSource src = new DmnSource(DmnSourceId.of("memory:///sentinel-roundtrip.decision"),
				imported.dsl().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult comp = new DmnCompiler().compile(src, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		assertThat(comp.isSuccess()).isTrue();
		DmnCompiledModel compiled = comp.compiledModel().orElseThrow();

		Map<Integer, String> slotNames = new LinkedHashMap<>();
		compiled.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
		compiled.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

		DmnKqlGeneratorResult reEmitted = new DmnKqlGenerator().generate(compiled.optimizedModel(),
				DmnKqlGeneratorOptions.tabularQuery("InputEvents", slotNames));

		String datatable = """
				let InputEvents = datatable(Amount:decimal, Country:string, Velocity24h:decimal) [
				    decimal(75000), "KP", decimal(1),
				    decimal(2000), "US", decimal(25),
				    decimal(500), "DE", decimal(2),
				    decimal(15000), "FR", decimal(3),
				    decimal(60000), "US", decimal(5)
				];
				""";

		try (GenericContainer<?> kustainer = new GenericContainer<>(KUSTAINER_IMAGE).withEnv("ACCEPT_EULA", "Y")
				.withExposedPorts(8080)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(90)))) {
			kustainer.start();

			String baseUrl = "http://" + kustainer.getHost() + ":" + kustainer.getMappedPort(8080);
			HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
			waitForDatabaseReady(http, baseUrl);

			List<Map<String, Object>> originalRows = executeKqlQuery(http, baseUrl, datatable + ORIGINAL_SENTINEL_KQL);
			List<Map<String, Object>> roundTripRows = executeKqlQuery(http, baseUrl,
					datatable + reEmitted.tabularQuery());

			assertThat(roundTripRows).hasSameSizeAs(originalRows);
			for (int i = 0; i < originalRows.size(); i++) {
				assertThat(roundTripRows.get(i).get("RiskTier")).as("Row %d RiskTier mismatch", i)
						.isEqualTo(originalRows.get(i).get("RiskTier"));
				assertThat(roundTripRows.get(i).get("AlertFlag")).as("Row %d AlertFlag mismatch", i)
						.isEqualTo(originalRows.get(i).get("AlertFlag"));
			}
		}
	}

	private static void waitForDatabaseReady(HttpClient http, String baseUrl) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
		String probeBody = "{\"db\":" + KqlTypeMapper.stringLiteral(DATABASE) + ",\"csl\":\"print ok=1\"}";
		boolean triedCreate = false;
		while (System.nanoTime() < deadline) {
			try {
				HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v2/rest/query"))
						.header("Content-Type", "application/json").header("Accept", "application/json")
						.timeout(Duration.ofSeconds(10))
						.POST(HttpRequest.BodyPublishers.ofString(probeBody, StandardCharsets.UTF_8)).build();
				HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
				if (resp.statusCode() == 200) {
					return;
				}
				if (!triedCreate && resp.body().contains("EntityNotFound")) {
					triedCreate = true;
					String createBody = "{\"csl\":\".create database " + DATABASE + " volatile\"}";
					HttpRequest createReq = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/rest/mgmt"))
							.header("Content-Type", "application/json").header("Accept", "application/json")
							.timeout(Duration.ofSeconds(15))
							.POST(HttpRequest.BodyPublishers.ofString(createBody, StandardCharsets.UTF_8)).build();
					http.send(createReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
				}
			} catch (Exception ignored) {
			}
			Thread.sleep(500);
		}
		throw new AssertionError("Kustainer database '" + DATABASE + "' did not become ready in time");
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> executeKqlQuery(HttpClient http, String baseUrl, String csl)
			throws Exception {
		String body = "{\"db\":" + KqlTypeMapper.stringLiteral(DATABASE) + ",\"csl\":"
				+ KqlTypeMapper.stringLiteral(csl) + "}";
		HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v2/rest/query"))
				.header("Content-Type", "application/json").header("Accept", "application/json")
				.timeout(Duration.ofSeconds(30)).POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
				.build();
		HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertThat(resp.statusCode()).as("Kustainer query failed for [%s]: %s", csl, resp.body()).isEqualTo(200);

		Object parsed = SimpleJsonParser.parse(resp.body());
		for (Object frameObj : (List<Object>) parsed) {
			if (frameObj instanceof Map<?, ?> frame && "PrimaryResult".equals(frame.get("TableKind"))) {
				List<Map<String, Object>> cols = (List<Map<String, Object>>) frame.get("Columns");
				List<List<Object>> rawRows = (List<List<Object>>) frame.get("Rows");
				List<Map<String, Object>> result = new java.util.ArrayList<>();
				for (List<Object> row : rawRows) {
					Map<String, Object> rowMap = new LinkedHashMap<>();
					for (int c = 0; c < cols.size(); c++) {
						rowMap.put(String.valueOf(cols.get(c).get("ColumnName")), row.get(c));
					}
					result.add(rowMap);
				}
				return result;
			}
		}
		throw new AssertionError("No PrimaryResult frame returned by Kustainer: " + resp.body());
	}
}
