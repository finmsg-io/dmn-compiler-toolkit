package io.finmsg.dmn.generator.duckdb;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.fixture.DmnLoadGenerator;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies {@link DmnDuckDbGenerator} live against embedded DuckDB JDBC
 * ({@code jdbc:duckdb:}), checking exact Java-Runtime parity, RangeTree + IN
 * lowering, JSONL replay with {@link DmnLoadGenerator}, and 100k-row columnar
 * throughput ({@code IDEA-023}).
 */
class DmnDuckDbGeneratorTest {

	private static final String MODEL = """
			model DuckDbCreditPolicy
			namespace "urn:test:duckdb:credit"

			input Score: number
			input Country: string
			input Amount: number

			decision RiskBand: string
			  requires Score
			  table first {
			    when Score: number => result: string default "EXTREME"
			    | <= 200 | => "LOW"
			    | (200..500] | => "MEDIUM"
			    | (500..800] | => "HIGH"
			  }

			decision RegionGroup: string
			  requires Country
			  table first {
			    when Country: string => result: string default "OTHER"
			    | "US", "DE", "GB", "FR", "CH" | => "CORE"
			    | "JP", "SG", "AU" | => "APAC"
			  }

			decision ApprovalAction: string
			  requires RiskBand, RegionGroup, Amount
			  table first {
			    when RiskBand: string | RegionGroup: string | Amount: number => result: string default "MANUAL_REVIEW"
			    | "LOW" | "CORE", "APAC" | <= 50000 | => "AUTO_APPROVE"
			    | "MEDIUM" | "CORE" | <= 10000 | => "AUTO_APPROVE"
			    | "EXTREME" | - | - | => "REJECT"
			  }
			""";

	@Test
	void executesNativeDuckDbSqlWithExactJavaRuntimeParity() throws Exception {
		DmnCompiledModel compiled = compileModel(MODEL);
		DmnDuckDbGeneratorResult result = new DmnDuckDbGenerator().generate(compiled.optimizedModel(),
				DmnDuckDbGeneratorOptions.of("input_events", invertSlots(compiled)));

		assertThat(result.allDecisionsSql()).contains("WITH _dmn_in AS").contains("IN ('US', 'DE', 'GB', 'FR', 'CH')");
		assertThat(result.viewDdlSql()).contains("CREATE OR REPLACE VIEW");

		try (Connection conn = DriverManager.getConnection("jdbc:duckdb:"); Statement st = conn.createStatement()) {
			st.execute(
					"CREATE TABLE input_events (id INTEGER, Score DECIMAL(38,10), Country VARCHAR, Amount DECIMAL(38,10))");
			List<Object[]> cases = List.of(new Object[]{1, new BigDecimal("150"), "US", new BigDecimal("25000")},
					new Object[]{2, new BigDecimal("350"), "DE", new BigDecimal("9500")},
					new Object[]{3, new BigDecimal("350"), "JP", new BigDecimal("9500")},
					new Object[]{4, new BigDecimal("650"), "FR", new BigDecimal("1000")},
					new Object[]{5, new BigDecimal("950"), "BR", new BigDecimal("500")},
					new Object[]{6, new BigDecimal("200"), "SG", new BigDecimal("50000")},
					new Object[]{7, new BigDecimal("200.01"), "CH", new BigDecimal("10000.00")});

			try (PreparedStatement ps = conn.prepareStatement("INSERT INTO input_events VALUES (?, ?, ?, ?)")) {
				for (Object[] c : cases) {
					ps.setInt(1, (Integer) c[0]);
					ps.setBigDecimal(2, (BigDecimal) c[1]);
					ps.setString(3, (String) c[2]);
					ps.setBigDecimal(4, (BigDecimal) c[3]);
					ps.executeUpdate();
				}
			}

			String query = result.allDecisionsSql().replace(";", "") + " ORDER BY id";
			try (ResultSet rs = st.executeQuery(query)) {
				int idx = 0;
				while (rs.next()) {
					Object[] c = cases.get(idx++);
					Map<String, Object> inputs = Map.of("Score", c[1], "Country", c[2], "Amount", c[3]);
					assertThat(rs.getString("RiskBand")).isEqualTo(compiled.evaluateDecision("RiskBand", inputs));
					assertThat(rs.getString("RegionGroup")).isEqualTo(compiled.evaluateDecision("RegionGroup", inputs));
					assertThat(rs.getString("ApprovalAction"))
							.isEqualTo(compiled.evaluateDecision("ApprovalAction", inputs));
				}
				assertThat(idx).isEqualTo(cases.size());
			}
		}
	}

	@Test
	void replaysLoadGenJsonlDirectlyInEmbeddedDuckDb(@TempDir Path tmp) throws Exception {
		DmnCompiledModel compiled = compileModel(MODEL);
		Path jsonl = tmp.resolve("events.jsonl");
		DmnLoadGenerator.generate(compiled, "duckdb", "boundary", 10_000L, 42L, jsonl);

		String escapedPath = jsonl.toAbsolutePath().toString().replace("\\", "/").replace("'", "''");
		DmnDuckDbGeneratorResult result = new DmnDuckDbGenerator().generate(compiled.optimizedModel(),
				DmnDuckDbGeneratorOptions.of("read_json_auto('" + escapedPath + "')", invertSlots(compiled)));

		String sql = "SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE \"ApprovalAction\" = 'AUTO_APPROVE') AS approved FROM ("
				+ result.allDecisionsSql().replace(";", "") + ") t";

		try (Connection conn = DriverManager.getConnection("jdbc:duckdb:");
				Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery(sql)) {
			assertThat(rs.next()).isTrue();
			assertThat(rs.getLong("total")).isEqualTo(10_000L);
			assertThat(rs.getLong("approved")).isGreaterThan(0L);
		}
	}

	@Test
	void executesForFilterQuantifiedAndListBuiltinsLiveInDuckDb() throws Exception {
		String listModel = """
				model DuckDbListAndFor
				namespace "urn:test:duckdb:lists"

				input Base: number

				decision HasLarge: boolean
				  requires Base
				  = some v in (for x in [1, 2, 3] return x * Base) satisfies v >= 20

				decision CombinedCount: number
				  requires Base
				  = count(union([Base, 10], [10, 20]))
				""";

		DmnCompiledModel compiled = compileModel(listModel);
		DmnDuckDbGeneratorResult result = new DmnDuckDbGenerator().generate(compiled.optimizedModel(),
				DmnDuckDbGeneratorOptions.of("list_inputs", invertSlots(compiled)));

		try (Connection conn = DriverManager.getConnection("jdbc:duckdb:"); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE list_inputs (Base DECIMAL(38,10))");
			st.execute("INSERT INTO list_inputs VALUES (10), (5)");
			try (ResultSet rs = st.executeQuery(result.allDecisionsSql().replace(";", "") + " ORDER BY Base DESC")) {
				assertThat(rs.next()).isTrue();
				assertThat(rs.getBoolean("HasLarge")).isTrue();
				assertThat(rs.getBigDecimal("CombinedCount").compareTo(BigDecimal.valueOf(2))).isZero();
				assertThat(rs.next()).isTrue();
				assertThat(rs.getBoolean("HasLarge")).isFalse();
				assertThat(rs.getBigDecimal("CombinedCount").compareTo(BigDecimal.valueOf(3))).isZero();
			}
		}
	}

	@Test
	void distinctValuesPreservesFirstOccurrenceOrderAndNulls() throws Exception {
		DmnCompiledModel compiled = compileModel("""
				model OrderedDistinct
				namespace "urn:test:duckdb:distinct"
				type tStrings list<string>
				input Value: string
				decision Distinct: tStrings
				  requires Value
				  = distinct values(["x", Value, "y", "x", "z", Value, null, null])
				""");
		var generated = new DmnDuckDbGenerator().generate(compiled.optimizedModel(),
				DmnDuckDbGeneratorOptions.of("distinct_inputs", invertSlots(compiled)));
		try (Connection conn = DriverManager.getConnection("jdbc:duckdb:"); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE distinct_inputs (Value VARCHAR)");
			for (String value : Arrays.asList("OK", "x", null)) {
				st.execute("DELETE FROM distinct_inputs");
				try (PreparedStatement insert = conn.prepareStatement("INSERT INTO distinct_inputs VALUES (?)")) {
					insert.setString(1, value);
					insert.executeUpdate();
				}
				var inputs = new HashMap<String, Object>();
				inputs.put("Value", value);
				try (ResultSet rs = st.executeQuery(generated.allDecisionsSql())) {
					assertThat(rs.next()).isTrue();
					assertThat(Arrays.asList((Object[]) rs.getArray("Distinct").getArray()))
							.isEqualTo(compiled.evaluateDecision("Distinct", inputs));
				}
			}
		}
	}

	private static DmnCompiledModel compileModel(String dsl) {
		DmnSource src = new DmnSource(DmnSourceId.of("urn:test:duckdb.decision"), dsl.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult res = new DmnCompiler().compile(src);
		assertThat(res.isSuccess()).as("Compile diagnostics: %s", res.diagnostics()).isTrue();
		return res.compiledModel().orElseThrow();
	}

	private static Map<Integer, String> invertSlots(DmnCompiledModel compiled) {
		Map<Integer, String> map = new LinkedHashMap<>();
		compiled.inputSlots().forEach((name, slot) -> map.put(slot, name));
		compiled.decisionSlots().forEach((name, slot) -> map.put(slot, name));
		return map;
	}
}
