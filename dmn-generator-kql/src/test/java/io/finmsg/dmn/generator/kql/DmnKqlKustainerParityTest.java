package io.finmsg.dmn.generator.kql;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.diff.SimpleJsonParser;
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
 * Live Microsoft KQL execution & {@link DmnRuntime} parity test using the
 * official Linux Kustainer emulator
 * ({@code mcr.microsoft.com/azuredataexplorer/kustainer-linux:latest}) over
 * plain HTTP {@code /v1/rest/mgmt} and {@code /v2/rest/query} (zero Azure SDK).
 *
 * <p>
 * Automatically skips when no Docker daemon is available; executes live on
 * Docker-enabled local machines and GitHub Actions Ubuntu CI runners.
 */
class DmnKqlKustainerParityTest {

	private static final String KUSTAINER_IMAGE = "mcr.microsoft.com/azuredataexplorer/kustainer-linux:latest";
	private static final String DATABASE = "NetDefaultDB";

	private static boolean isDockerAvailable() {
		try {
			return DockerClientFactory.instance().isDockerAvailable();
		} catch (Throwable t) {
			return false;
		}
	}

	@Test
	void executesTabularQueryAndStoredFunctionInKustainerWithExactDmnRuntimeParity() throws Exception {
		Assumptions.assumeTrue(isDockerAvailable(),
				"Docker daemon unavailable; skipping live Kustainer KQL parity test.");

		String dsl = """
				model "fraud_kql_parity"
				namespace "https://finmsg.io/dmn/kql/parity"

				input Amount: number
				input Country: string
				input IsVerified: boolean

				decision RiskScore: number
				  requires Amount, Country, IsVerified
				  table first {
				    when Amount: number | Country: string | IsVerified: boolean => number
				    | > 10000.50 | "HIGH_RISK" | false | => 95.25
				    | [5000..10000.50] | - | false | => 60.00
				    | - | - | true | => 10.00
				    | - | - | - | => 25.50
				  }

				decision Action: string
				  requires RiskScore
				  = if RiskScore >= 80 then "BLOCK" else if RiskScore >= 50 then "REVIEW" else "ALLOW"
				""";

		DmnSource src = new DmnSource(DmnSourceId.of("memory:///fraud_kql_parity.decision"),
				dsl.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult comp = new DmnCompiler().compile(src, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		assertThat(comp.isSuccess()).isTrue();
		DmnCompiledModel compiled = comp.compiledModel().orElseThrow();

		Map<Integer, String> slotNames = new LinkedHashMap<>();
		compiled.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
		compiled.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

		DmnKqlGenerator generator = new DmnKqlGenerator();
		DmnKqlGeneratorResult kqlResult = generator.generate(compiled.optimizedModel(),
				DmnKqlGeneratorOptions.tabularQuery("InputEvents", slotNames).withMetadata("fraud_kql_parity",
						"https://finmsg.io/dmn/kql/parity", "parity-check"));

		// Test rows exercising all 4 rules + boundary exactness
		record TestRow(String amount, String country, boolean verified) {
		}
		List<TestRow> rows = List.of(new TestRow("10000.51", "HIGH_RISK", false),
				new TestRow("10000.50", "HIGH_RISK", false), new TestRow("5000.00", "US", false),
				new TestRow("99999.99", "HIGH_RISK", true), new TestRow("120.75", "DE", false));

		// Compute DmnRuntime ground truth for every row
		DmnRuntime runtime = new DmnRuntime();
		int amountSlot = compiled.inputSlots().get("Amount");
		int countrySlot = compiled.inputSlots().get("Country");
		int verifiedSlot = compiled.inputSlots().get("IsVerified");
		int riskSlot = compiled.decisionSlots().get("RiskScore");
		int actionSlot = compiled.decisionSlots().get("Action");

		List<BigDecimal> expectedRisk = new java.util.ArrayList<>();
		List<String> expectedAction = new java.util.ArrayList<>();
		for (TestRow r : rows) {
			DmnEvaluationResult eval = runtime.evaluate(compiled.optimizedModel().model(), Map.of(amountSlot,
					new BigDecimal(r.amount()), countrySlot, r.country(), verifiedSlot, r.verified()));
			expectedRisk.add((BigDecimal) eval.slotValues().get(riskSlot));
			expectedAction.add((String) eval.slotValues().get(actionSlot));
		}

		try (GenericContainer<?> kustainer = new GenericContainer<>(KUSTAINER_IMAGE).withEnv("ACCEPT_EULA", "Y")
				.withExposedPorts(8080)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(90)))) {
			kustainer.start();

			String baseUrl = "http://" + kustainer.getHost() + ":" + kustainer.getMappedPort(8080);
			HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
			waitForDatabaseReady(http, baseUrl);

			StringBuilder datatable = new StringBuilder(
					"let InputEvents = datatable(Amount:decimal, Country:string, IsVerified:bool) [\n");
			for (int i = 0; i < rows.size(); i++) {
				TestRow r = rows.get(i);
				datatable.append("    decimal(").append(r.amount()).append("), \"").append(r.country()).append("\", ")
						.append(r.verified());
				if (i + 1 < rows.size()) {
					datatable.append(",");
				}
				datatable.append("\n");
			}
			datatable.append("];\n");

			// 1. Execute TABULAR_QUERY mode
			String fullTabular = datatable + kqlResult.tabularQuery();
			List<Map<String, Object>> tabularRows = executeKqlQuery(http, baseUrl, fullTabular);
			assertThat(tabularRows).hasSize(rows.size());
			for (int i = 0; i < rows.size(); i++) {
				BigDecimal actualRisk = new BigDecimal(String.valueOf(tabularRows.get(i).get("RiskScore")));
				String actualAction = String.valueOf(tabularRows.get(i).get("Action"));
				assertThat(actualRisk).isEqualByComparingTo(expectedRisk.get(i));
				assertThat(actualAction).isEqualTo(expectedAction.get(i));
			}

			// 2. Deploy and execute STORED_FUNCTION mode via /v1/rest/mgmt + /v2/rest/query
			executeKqlMgmt(http, baseUrl, kqlResult.storedFunctionDdl());
			String fnCall = datatable + "fraud_kql_parity(InputEvents)";
			List<Map<String, Object>> fnRows = executeKqlQuery(http, baseUrl, fnCall);
			assertThat(fnRows).hasSize(rows.size());
			for (int i = 0; i < rows.size(); i++) {
				BigDecimal actualRisk = new BigDecimal(String.valueOf(fnRows.get(i).get("RiskScore")));
				String actualAction = String.valueOf(fnRows.get(i).get("Action"));
				assertThat(actualRisk).isEqualByComparingTo(expectedRisk.get(i));
				assertThat(actualAction).isEqualTo(expectedAction.get(i));
			}
		}
	}

	private static void waitForDatabaseReady(HttpClient http, String baseUrl) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
		String probeBody = "{\"db\":" + KqlTypeMapper.stringLiteral(DATABASE) + ",\"csl\":\"print ok=1\"}";
		String lastBody = "";
		int lastStatus = 0;
		boolean triedCreate = false;
		while (System.nanoTime() < deadline) {
			try {
				HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v2/rest/query"))
						.header("Content-Type", "application/json").timeout(Duration.ofSeconds(10))
						.POST(HttpRequest.BodyPublishers.ofString(probeBody, StandardCharsets.UTF_8)).build();
				HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
				lastStatus = resp.statusCode();
				lastBody = resp.body();
				if (lastStatus == 200) {
					return;
				}
				if (!triedCreate && lastBody.contains("EntityNotFound")) {
					triedCreate = true;
					String createBody = "{\"csl\":\".create database " + DATABASE + " volatile\"}";
					HttpRequest createReq = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/rest/mgmt"))
							.header("Content-Type", "application/json").timeout(Duration.ofSeconds(15))
							.POST(HttpRequest.BodyPublishers.ofString(createBody, StandardCharsets.UTF_8)).build();
					http.send(createReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
				}
			} catch (Exception ignored) {
				// Container HTTP stack still initializing
			}
			Thread.sleep(500);
		}
		throw new AssertionError(
				"Kustainer database '" + DATABASE + "' did not become ready (status=" + lastStatus + "): " + lastBody);
	}

	private static void executeKqlMgmt(HttpClient http, String baseUrl, String csl) throws Exception {
		String trimmed = csl.lines().dropWhile(line -> line.isBlank() || line.trim().startsWith("//"))
				.collect(java.util.stream.Collectors.joining("\n"));
		String body = "{\"db\":" + KqlTypeMapper.stringLiteral(DATABASE) + ",\"csl\":"
				+ KqlTypeMapper.stringLiteral(trimmed) + "}";
		HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/rest/mgmt"))
				.header("Content-Type", "application/json").timeout(Duration.ofSeconds(30))
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
		HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertThat(resp.statusCode()).as("Kustainer mgmt response for [%s]: %s", trimmed, resp.body()).isEqualTo(200);
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> executeKqlQuery(HttpClient http, String baseUrl, String csl)
			throws Exception {
		String body = "{\"db\":" + KqlTypeMapper.stringLiteral(DATABASE) + ",\"csl\":"
				+ KqlTypeMapper.stringLiteral(csl) + "}";
		HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v2/rest/query"))
				.header("Content-Type", "application/json").timeout(Duration.ofSeconds(30))
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
		HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertThat(resp.statusCode()).as("Kustainer query response for [%s]: %s", csl, resp.body()).isEqualTo(200);

		Object parsed = SimpleJsonParser.parse(resp.body());
		assertThat(parsed).isInstanceOf(List.class);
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
