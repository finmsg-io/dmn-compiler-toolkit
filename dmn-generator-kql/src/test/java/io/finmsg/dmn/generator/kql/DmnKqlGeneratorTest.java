package io.finmsg.dmn.generator.kql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.cli.DmnDslCli;
import io.finmsg.dmn.compiler.fixture.DmnTargetPreflight;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DmnKqlGeneratorTest {

	private static DmnCompiledModel compileDsl(String dsl) {
		DmnSource src = new DmnSource(DmnSourceId.of("memory:///test.decision"), dsl.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult res = new DmnCompiler().compile(src, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		assertThat(res.isSuccess()).as("Compilation diagnostics: %s", res.diagnostics()).isTrue();
		return res.compiledModel().orElseThrow();
	}

	private static Map<Integer, String> slotNames(DmnCompiledModel model) {
		Map<Integer, String> map = new LinkedHashMap<>();
		model.inputSlots().forEach((name, slot) -> map.put(slot, name));
		model.decisionSlots().forEach((name, slot) -> map.put(slot, name));
		return map;
	}

	@Test
	void emitsTabularQueryAndStoredFunctionWithExactDecimals() {
		String dsl = """
				model "fraud_scoring"
				namespace "https://finmsg.io/dmn/kql/fraud"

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

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnKqlGeneratorOptions opts = DmnKqlGeneratorOptions.tabularQuery("PaymentEvents", slotNames(compiled))
				.withPassthroughColumns(List.of("EventId", "Timestamp"))
				.withMetadata("fraud_scoring", "https://finmsg.io/dmn/kql/fraud", "abcdef1234567890")
				.withFolderAndDocstring("dmn/fraud", "Fraud scoring policy");

		DmnKqlGeneratorResult result = new DmnKqlGenerator().generate(compiled.optimizedModel(), opts);

		assertThat(result.inputColumns()).containsEntry("Amount", "decimal").containsEntry("Country", "string")
				.containsEntry("IsVerified", "bool");
		assertThat(result.outputColumns()).containsEntry("RiskScore", "decimal").containsEntry("Action", "string");

		String query = result.primaryKql();
		assertThat(query).contains("// Model: fraud_scoring").contains("// DMNIR v1.0 SHA-256: abcdef1234567890")
				.contains("PaymentEvents").contains("| extend RiskScore = case(").contains("decimal(10000.50)")
				.contains("decimal(95.25)").contains("decimal(5000)").contains("| extend Action = iff(")
				.contains("| project EventId, Timestamp, RiskScore, Action").doesNotContain("real(");

		String ddl = result.storedFunctionDdl();
		assertThat(ddl)
				.contains(".create-or-alter function with (folder=\"dmn/fraud\", docstring=\"Fraud scoring policy\")")
				.contains(
						"fraud_scoring(T:(Amount:decimal, Country:string, IsVerified:bool, EventId:dynamic, Timestamp:dynamic))")
				.contains("| extend RiskScore = case(").contains("| extend Action = iff(");
	}

	@Test
	void emitsFeelThreeValuedLogicAndSafeDivision() {
		String dsl = """
				model "logic_and_math"
				namespace "https://finmsg.io/dmn/kql/logic"

				input A: boolean
				input B: boolean
				input Num: number
				input Den: number

				decision Both: boolean
				  requires A, B
				  = A and B

				decision Either: boolean
				  requires A, B
				  = A or B

				decision Inverted: boolean
				  requires A
				  = not(A)

				decision Ratio: number
				  requires Num, Den
				  = Num / Den

				decision InRange: boolean
				  requires Num
				  = Num between 10 and 20
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnKqlGeneratorResult result = new DmnKqlGenerator().generate(compiled.optimizedModel(),
				DmnKqlGeneratorOptions.tabularQuery("Events", slotNames(compiled)));

		String query = result.tabularQuery();
		assertThat(query)
				.contains("iff((A) == false or (B) == false, false, iff(isnull(A) or isnull(B), bool(null), true))");
		assertThat(query)
				.contains("iff((A) == true or (B) == true, true, iff(isnull(A) or isnull(B), bool(null), false))");
		assertThat(query).contains("iff(isnull(A), bool(null), not(A))");
		assertThat(query).contains("iff((Den) == decimal(0), decimal(null), (Num) / (Den))");
		assertThat(query).contains("((Num) >= (decimal(10)) and (Num) <= (decimal(20)))");
	}

	@Test
	void emitsCollectSumCountMinMaxAndListDecisionTables() {
		String dsl = """
				model "collect_tables"
				namespace "https://finmsg.io/dmn/kql/collect"

				input Score: number

				decision BonusSum: number
				  requires Score
				  table collect sum {
				    when Score: number => number
				    | >= 10 | => 5
				    | >= 20 | => 10
				  }

				decision MatchCount: number
				  requires Score
				  table collect count {
				    when Score: number => number
				    | >= 10 | => 1
				    | >= 20 | => 1
				  }

				decision MinTier: number
				  requires Score
				  table collect min {
				    when Score: number => number
				    | >= 10 | => 100
				    | >= 20 | => 50
				  }

				decision MaxTier: number
				  requires Score
				  table collect max {
				    when Score: number => number
				    | >= 10 | => 100
				    | >= 20 | => 200
				  }

				decision Tags: Any
				  requires Score
				  table collect {
				    when Score: number => string
				    | >= 10 | => "SILVER"
				    | >= 20 | => "GOLD"
				  }
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnKqlGeneratorResult result = new DmnKqlGenerator().generate(compiled.optimizedModel(),
				DmnKqlGeneratorOptions.tabularQuery("Scores", slotNames(compiled)));

		String query = result.tabularQuery();
		assertThat(query).contains("| extend BonusSum = (iff(").contains("decimal(0)) + iff(")
				.contains("| extend MatchCount = (iff(").contains("decimal(1), decimal(0))")
				.contains("| extend MinTier = min_of(").contains("| extend MaxTier = max_of(")
				.contains("| extend Tags = array_concat(").contains("pack_array(\"SILVER\")");
	}

	@Test
	void emitsBuiltinsStringsContextsAndSubsetFiltering() {
		String dsl = """
				model "builtins_and_ctx"
				namespace "https://finmsg.io/dmn/kql/builtins"

				input Name: string
				input Value: number

				decision Normalized: string
				  requires Name
				  = upper case(Name)

				decision NameLen: number
				  requires Normalized
				  = string length(Normalized)

				decision AbsVal: number
				  requires Value
				  = abs(Value)

				decision HasPrefix: boolean
				  requires Normalized
				  = starts with(Normalized, "FIN")

				decision Summary: Any
				  requires Normalized, NameLen
				  = { label: Normalized, length: NameLen }
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnKqlGeneratorResult full = new DmnKqlGenerator().generate(compiled.optimizedModel(),
				DmnKqlGeneratorOptions.tabularQuery("Logs", slotNames(compiled)));

		assertThat(full.tabularQuery()).contains("toupper(Name)").contains("todecimal(strlen(Normalized))")
				.contains("abs(Value)").contains("startswith_cs")
				.contains("bag_pack(\"label\", Normalized, \"length\", NameLen)");

		int absDecisionId = compiled.optimizedModel().model().decisions().stream()
				.filter(d -> "AbsVal".equals(slotNames(compiled).get(d.resultSlot()))).findFirst().orElseThrow().id();
		DmnKqlGeneratorResult subset = new DmnKqlGenerator().generate(compiled.optimizedModel(), DmnKqlGeneratorOptions
				.tabularQuery("Logs", slotNames(compiled)).withTargetDecisionIds(Set.of(absDecisionId)));
		assertThat(subset.outputColumns()).containsOnlyKeys("AbsVal");
		assertThat(subset.tabularQuery()).doesNotContain("Summary");
	}

	@Test
	void preflightSupportsKqlProfileAndCliCompilesToKql(@TempDir Path tempDir) throws Exception {
		String dsl = """
				model "sentinel_alert"
				namespace "https://finmsg.io/dmn/kql/sentinel"

				input FailedLogins: number
				input SourceIp: string

				decision Severity: string
				  requires FailedLogins
				  table first {
				    when FailedLogins: number => string
				    | >= 20 | => "High"
				    | >= 5 | => "Medium"
				    | - | => "Low"
				  }
				""";
		DmnCompiledModel compiled = compileDsl(dsl);
		DmnTargetPreflight.PreflightReport report = DmnTargetPreflight.check(compiled, "kql");
		assertThat(report.compatible()).isTrue();
		assertThat(report.target()).isEqualTo("kql");
		assertThat(report.warnings()).isEmpty();

		Path modelFile = tempDir.resolve("sentinel_alert.decision");
		Path kqlOut = tempDir.resolve("sentinel_alert.kql");
		Path fnOut = tempDir.resolve("sentinel_alert_fn.kql");
		Files.writeString(modelFile, dsl, StandardCharsets.UTF_8);

		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		DmnDslCli cli = new DmnDslCli(new PrintStream(outBuf, true, StandardCharsets.UTF_8),
				new PrintStream(errBuf, true, StandardCharsets.UTF_8));

		int rc1 = cli.run(new String[]{"compile", modelFile.toString(), "--target", "kql", "--input-table",
				"SigninLogs", "--out", kqlOut.toString(), "--format", "json"});
		assertThat(rc1).as("stderr: %s", errBuf.toString(StandardCharsets.UTF_8)).isEqualTo(0);
		assertThat(outBuf.toString(StandardCharsets.UTF_8)).contains("\"target\":\"kql\"");
		String generatedTabular = Files.readString(kqlOut, StandardCharsets.UTF_8);
		assertThat(generatedTabular).contains("SigninLogs").contains("| extend Severity = case(");

		outBuf.reset();
		int rc2 = cli.run(new String[]{"compile", modelFile.toString(), "--target", "kql", "--mode", "function",
				"--function-name", "ScoreSentinelAlert", "--out", fnOut.toString()});
		assertThat(rc2).isEqualTo(0);
		String generatedFn = Files.readString(fnOut, StandardCharsets.UTF_8);
		assertThat(generatedFn).contains(".create-or-alter function").contains("ScoreSentinelAlert(T:(");
	}

	@Test
	void validatesOptionsAndNullSafety() {
		assertThatThrownBy(() -> DmnKqlGeneratorOptions.tabularQuery(" ", Map.of()))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> DmnKqlGeneratorOptions.storedFunction(" ", Map.of()))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
