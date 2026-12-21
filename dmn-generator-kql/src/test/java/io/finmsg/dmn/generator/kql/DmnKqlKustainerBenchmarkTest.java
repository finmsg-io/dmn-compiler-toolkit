package io.finmsg.dmn.generator.kql;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.InMemoryDmnModelResolver;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * Benchmarks Microsoft KQL code generation, {@code SQL-OPT-02} binary
 * range-tree &amp; vectorized {@code in (...)} lowering, and (when Docker is
 * available, e.g. on GitHub Actions Linux runners) live Kusto Engine
 * ({@code kustainer-linux}) columnar throughput over {@code 100,000} rows.
 */
class DmnKqlKustainerBenchmarkTest {

	private static String build32RuleRangeDsl() {
		StringBuilder sb = new StringBuilder("""
				model "RangeTier32"
				namespace "urn:finmsg:kql:bench:range32"

				input Score: number
				input Country: string

				decision RiskBand: string
				  requires Score
				  table UNIQUE {
				    when Score: number => RiskBand: string
				    | <= 0 => "B00"
				""");
		for (int i = 1; i <= 30; i++) {
			int lo = (i - 1) * 10;
			int hi = i * 10;
			sb.append("    | (").append(lo).append("..").append(hi).append("] => \"B")
					.append(String.format(Locale.ROOT, "%02d", i)).append("\"\n");
		}
		sb.append("    | > 300 => \"B31\"\n  }\n\n");
		sb.append("""
				decision RegionGroup: string
				  requires Country
				  table FIRST {
				    when Country: string => RegionGroup: string
				    | "US", "CA", "MX", "GB", "DE", "FR", "NL", "CH" => "CORE"
				    | "JP", "SG", "AU", "NZ" => "APAC"
				    | - => "OTHER"
				  }
				""");
		return sb.toString();
	}

	@Test
	void verifiesKqlRangeTreeAndInSetLoweringAndMeasuresCodegenSpeed() {
		String dsl = build32RuleRangeDsl();
		DmnCompiler compiler = new DmnCompiler();
		DmnCompilationResult comp = compiler.compile(
				new DmnSource(DmnSourceId.of("urn:finmsg:kql:bench:range32"), dsl.getBytes(StandardCharsets.UTF_8)),
				new InMemoryDmnModelResolver(List.of()), DmnCompilerOptions.optimized());
		assertThat(comp.isSuccess()).isTrue();
		var opt = comp.optimizedRuntimeModel().orElseThrow();
		DmnKqlGenerator generator = new DmnKqlGenerator();
		DmnKqlGeneratorOptions opts = DmnKqlGeneratorOptions.tabularQuery("Events", Map.of());

		// Warmup + measure KQL codegen speed
		DmnKqlGeneratorResult res = null;
		for (int i = 0; i < 50; i++) {
			res = generator.generate(opt, opts);
		}
		int iters = 500;
		long t0 = System.nanoTime();
		for (int i = 0; i < iters; i++) {
			res = generator.generate(opt, opts);
		}
		long elapsedNs = System.nanoTime() - t0;

		String kql = res.kqlFiles().get("AllDecisions.kql");
		// Verify SQL-OPT-02 balanced binary range-tree lowering (iff(isnull(...)) on
		// 32-rule table)
		assertThat(kql).contains("iff(isnull(");
		// Verify KQL vectorized hash-set `in (...)` lowering with balanced parentheses
		assertThat(kql).contains(" in (\"US\", \"CA\", \"MX\", \"GB\", \"DE\", \"FR\", \"NL\", \"CH\"))");
		assertThat(kql).contains(" in (\"JP\", \"SG\", \"AU\", \"NZ\"))");
		assertThat(kql.chars().filter(c -> c == '(').count()).isEqualTo(kql.chars().filter(c -> c == ')').count());

		double usPerGen = (elapsedNs / 1e3) / iters;
		System.out.printf(Locale.ROOT, "=== SQL-OPT-03 KQL Codegen & Optimization Check ===%n"
				+ "32-rule RangeTree + 8-way in(...) KQL codegen: %.1f us/compile (%.0f compiles/s), KQL size=%d chars%n",
				usPerGen, iters / (elapsedNs / 1e9), kql.length());
	}

	@Test
	void measuresLiveKustainerColumnarThroughputWhenDockerAvailable() throws Exception {
		Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
				"Docker is not available locally; skipping live Kustainer throughput benchmark.");

		String dsl = build32RuleRangeDsl();
		DmnCompiler compiler = new DmnCompiler();
		DmnCompilationResult comp = compiler.compile(
				new DmnSource(DmnSourceId.of("urn:finmsg:kql:bench:range32"), dsl.getBytes(StandardCharsets.UTF_8)),
				new InMemoryDmnModelResolver(List.of()), DmnCompilerOptions.optimized());
		assertThat(comp.isSuccess()).isTrue();
		var model = comp.compiledModel().orElseThrow();
		int scoreSlot = model.inputSlots().get("Score");
		int countrySlot = model.inputSlots().get("Country");
		int bandSlot = model.decisionSlots().get("RiskBand");
		int regionSlot = model.decisionSlots().get("RegionGroup");

		DmnKqlGeneratorResult gen = new DmnKqlGenerator().generate(comp.optimizedRuntimeModel().orElseThrow(),
				DmnKqlGeneratorOptions.tabularQuery("InputEvents", Map.of(scoreSlot, "Score", countrySlot, "Country",
						bandSlot, "RiskBand", regionSlot, "RegionGroup")));
		String allKql = gen.tabularQuery().lines().dropWhile(line -> line.isBlank() || line.trim().startsWith("//"))
				.collect(java.util.stream.Collectors.joining("\n")).stripTrailing();

		int rows = Integer.getInteger("kql.bench.rows", 100_000);
		String benchQuery = "let Countries = dynamic([\"US\",\"DE\",\"JP\",\"BR\",\"GB\",\"FR\",\"AU\",\"IN\"]);\n"
				+ "let InputEvents = range i from 1 to " + rows + " step 1 "
				+ "| extend Score = todecimal((i * 17) % 320), " + "Country = tostring(Countries[toint(i % 8)]);\n"
				+ allKql + "\n| summarize total=count(), core=countif(RegionGroup == \"CORE\")";

		try (GenericContainer<?> kustainer = new GenericContainer<>(
				"mcr.microsoft.com/azuredataexplorer/kustainer-linux:latest").withEnv("ACCEPT_EULA", "Y")
				.withExposedPorts(8080)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(90)))) {
			kustainer.start();
			String baseUrl = "http://" + kustainer.getHost() + ":" + kustainer.getMappedPort(8080);
			HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

			// Wait for NetDefaultDB readiness
			boolean ready = false;
			boolean triedCreate = false;
			for (int attempt = 0; attempt < 30; attempt++) {
				try {
					HttpResponse<String> probe = postKql(http, baseUrl + "/v2/rest/query", "NetDefaultDB",
							"print ok=1");
					if (probe.statusCode() == 200) {
						ready = true;
						break;
					}
					if (!triedCreate && probe.body() != null && probe.body().contains("EntityNotFound")) {
						triedCreate = true;
						String createBody = "{\"csl\":\".create database NetDefaultDB volatile\"}";
						HttpRequest createReq = HttpRequest.newBuilder().uri(URI.create(baseUrl + "/v1/rest/mgmt"))
								.header("Content-Type", "application/json").timeout(Duration.ofSeconds(15))
								.POST(HttpRequest.BodyPublishers.ofString(createBody, StandardCharsets.UTF_8)).build();
						http.send(createReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
					}
				} catch (Exception ignored) {
					// Container HTTP stack still initializing
				}
				Thread.sleep(500);
			}
			assertThat(ready).isTrue();

			// Warmup + 3 measured iterations
			HttpResponse<String> warm = postKql(http, baseUrl + "/v2/rest/query", "NetDefaultDB", benchQuery);
			assertThat(warm.statusCode()).as("Kustainer warmup failed (query=%s): %s", benchQuery, warm.body())
					.isEqualTo(200);
			assertThat(warm.body()).contains(String.valueOf(rows));

			long bestNs = Long.MAX_VALUE;
			for (int m = 0; m < 3; m++) {
				long t0 = System.nanoTime();
				HttpResponse<String> r = postKql(http, baseUrl + "/v2/rest/query", "NetDefaultDB", benchQuery);
				long dt = System.nanoTime() - t0;
				assertThat(r.statusCode()).isEqualTo(200);
				bestNs = Math.min(bestNs, dt);
			}
			double rowsPerSec = rows / (bestNs / 1e9);
			System.out.printf(Locale.ROOT,
					"=== SQL-OPT-03 Live Kustainer KQL Throughput ===%n"
							+ "32-rule RangeTree + in(...) over %,d rows: %.1f ms (%,.0f rows/s, %.2f us/row)%n",
					rows, bestNs / 1e6, rowsPerSec, (bestNs / 1e3) / rows);
		}
	}

	private static HttpResponse<String> postKql(HttpClient http, String url, String db, String csl) throws Exception {
		String body = "{\"db\":" + KqlTypeMapper.stringLiteral(db) + ",\"csl\":" + KqlTypeMapper.stringLiteral(csl)
				+ "}";
		HttpRequest req = HttpRequest.newBuilder().uri(URI.create(url)).header("Content-Type", "application/json")
				.header("Accept", "application/json").timeout(Duration.ofSeconds(60))
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
		return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
	}
}
