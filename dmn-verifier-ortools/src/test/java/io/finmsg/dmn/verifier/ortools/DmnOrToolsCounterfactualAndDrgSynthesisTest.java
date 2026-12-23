package io.finmsg.dmn.verifier.ortools;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.InMemoryDmnModelResolver;
import io.finmsg.dmn.compiler.cli.DmnDslCli;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher.CounterfactualResult;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher.SolverStatus;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher.Status;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DmnOrToolsCounterfactualAndDrgSynthesisTest {

	private static final String THREE_FIELD_DSL = """
			model "ThreeFieldApproval"
			namespace "urn:finmsg:verifier:cf:three"

			input CreditScore: number
			input Income: number
			input HasCollateral: boolean
			input Country: string

			decision Approval: string
			  requires CreditScore, Income, HasCollateral, Country
			  table FIRST {
			    when CreditScore: number | Income: number | HasCollateral: boolean | Country: string => Approval: string
			    | >= 720 | >= 80000 | true | "US", "DE" | => "APPROVED"
			    | - | - | - | - | => "DECLINED"
			  }
			""";

	private static DmnCompiledModel compileDsl(String dsl) {
		DmnCompilationResult res = new DmnCompiler().compile(
				new DmnSource(DmnSourceId.of("memory:///cf_test.decision"), dsl.getBytes(StandardCharsets.UTF_8)),
				new InMemoryDmnModelResolver(List.of()), DmnCompilerOptions.optimized());
		assertThat(res.isSuccess()).as("Compilation failed: %s", res.diagnostics()).isTrue();
		return res.compiledModel().orElseThrow();
	}

	@Test
	void findsOptimalThreeFieldCounterfactualViaServiceLoaderWhereTwoFieldHeuristicCannot() {
		DmnSource src = new DmnSource(DmnSourceId.of("memory:///three.decision"),
				THREE_FIELD_DSL.getBytes(StandardCharsets.UTF_8));
		Map<String, Object> baseline = Map.of("CreditScore", new BigDecimal("600"), "Income", new BigDecimal("50000"),
				"HasCollateral", false, "Country", "US");

		// Requires changing 3 fields (CreditScore, Income, HasCollateral); Country is
		// already "US" and immutable.
		CounterfactualResult res = DmnCounterfactualSearcher.search(src, new InMemoryDmnModelResolver(List.of()),
				baseline, "Approval", "APPROVED", Set.of("Country"), 256, "cp-sat");

		assertThat(res.status()).isEqualTo(Status.COUNTERFACTUAL_FOUND);
		assertThat(res.solverStatus()).isEqualTo(SolverStatus.OPTIMAL);
		assertThat(res.changedFields()).hasSize(3);
		assertThat(res.counterfactualInputs().get("Country")).isEqualTo("US");
		assertThat((BigDecimal) res.counterfactualInputs().get("CreditScore")).isEqualByComparingTo("720");
		assertThat((BigDecimal) res.counterfactualInputs().get("Income")).isEqualByComparingTo("80000");
		assertThat(res.counterfactualInputs().get("HasCollateral")).isEqualTo(true);
		assertThat(res.explanation()).contains("CP-SAT optimal 3-field counterfactual");
	}

	@Test
	void provesInfeasibleWhenImmutableFieldBlocksDesiredOutcome() {
		DmnSource src = new DmnSource(DmnSourceId.of("memory:///three.decision"),
				THREE_FIELD_DSL.getBytes(StandardCharsets.UTF_8));
		Map<String, Object> baseline = Map.of("CreditScore", new BigDecimal("600"), "Income", new BigDecimal("50000"),
				"HasCollateral", false, "Country", "BR");

		CounterfactualResult res = DmnCounterfactualSearcher.search(src, new InMemoryDmnModelResolver(List.of()),
				baseline, "Approval", "APPROVED", Set.of("Country"), 256, "cp-sat");

		assertThat(res.status()).isEqualTo(Status.NOT_FOUND_WITHIN_BUDGET);
		assertThat(res.solverStatus()).isEqualTo(SolverStatus.INFEASIBLE);
		assertThat(res.explanation()).contains("CP-SAT proved no counterfactual exists");
	}

	@Test
	void neverModifiesNullOrMissingImmutableField() {
		DmnSource src = new DmnSource(DmnSourceId.of("memory:///three.decision"),
				THREE_FIELD_DSL.getBytes(StandardCharsets.UTF_8));
		Map<String, Object> baselineNullImmutable = new java.util.LinkedHashMap<>();
		baselineNullImmutable.put("CreditScore", new BigDecimal("600"));
		baselineNullImmutable.put("Income", new BigDecimal("50000"));
		baselineNullImmutable.put("HasCollateral", false);
		baselineNullImmutable.put("Country", null);

		CounterfactualResult res = DmnCounterfactualSearcher.search(src, new InMemoryDmnModelResolver(List.of()),
				baselineNullImmutable, "Approval", "APPROVED", Set.of("Country"), 256, "cp-sat");

		assertThat(res.status()).isEqualTo(Status.NOT_FOUND_WITHIN_BUDGET);
		assertThat(res.solverStatus()).isEqualTo(SolverStatus.UNSUPPORTED);
		assertThat(res.changedFields()).isEmpty();
		assertThat(res.counterfactualInputs()).isNull();
		assertThat(res.explanation()).contains("Immutable field 'Country'");
	}

	@Test
	void executesDmncCounterfactualCliWithSolverCpSat(@TempDir Path tempDir) throws Exception {
		Path modelFile = tempDir.resolve("three.decision");
		Files.writeString(modelFile, THREE_FIELD_DSL, StandardCharsets.UTF_8);

		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		DmnDslCli cli = new DmnDslCli(new PrintStream(outBuf, true, StandardCharsets.UTF_8),
				new PrintStream(errBuf, true, StandardCharsets.UTF_8));

		int exit = cli.run(new String[]{"counterfactual", modelFile.toString(), "--decision", "Approval", "--target",
				"\"APPROVED\"", "--input",
				"{\"CreditScore\":600,\"Income\":50000,\"HasCollateral\":false,\"Country\":\"US\"}", "--immutable",
				"Country", "--solver", "cp-sat", "--format", "json"});

		String stdout = outBuf.toString(StandardCharsets.UTF_8);
		assertThat(exit).as("stderr=%s stdout=%s", errBuf.toString(StandardCharsets.UTF_8), stdout).isEqualTo(0);
		assertThat(stdout).contains("\"solver\":\"cp-sat\"");
		assertThat(stdout).contains("\"status\":\"COUNTERFACTUAL_FOUND\"");
		assertThat(stdout).contains("\"solverStatus\":\"OPTIMAL\"");
	}

	@Test
	void synthesizes100PercentLiveRuleCoverageAcrossChainedDrgAndDetectsCrossDecisionDeadRule() {
		String chainedDrg = """
				model "ChainedLoanDrg"
				namespace "urn:finmsg:verifier:drg"

				input Score: number
				input Vip: boolean

				decision RiskBand: string
				  requires Score
				  table UNIQUE {
				    when Score: number => RiskBand: string
				    | < 500 => "HIGH"
				    | [500..750) => "MEDIUM"
				    | >= 750 => "LOW"
				  }

				decision FinalAction: string
				  requires RiskBand, Vip
				  table FIRST {
				    when RiskBand: string | Vip: boolean => FinalAction: string
				    | "LOW" | - | => "APPROVE"
				    | "MEDIUM" | true | => "APPROVE"
				    | "MEDIUM" | false | => "REVIEW"
				    | "HIGH" | - | => "DECLINE"
				    | "UNKNOWN_BAND" | - | => "IMPOSSIBLE_DRG_RULE"
				  }
				""";

		DmnCompiledModel compiled = compileDsl(chainedDrg);
		DmnOrToolsDrgWitnessSynthesizer synth = new DmnOrToolsDrgWitnessSynthesizer();
		DmnOrToolsDrgWitnessSynthesizer.DrgWitnessReport report = synth.synthesize(compiled);

		assertThat(report.unsupportedReasons()).isEmpty();
		assertThat(report.totalRules()).isEqualTo(8); // 3 in RiskBand + 5 in FinalAction
		assertThat(report.deadRules()).isEqualTo(1); // FinalAction#rule-5 ("UNKNOWN_BAND")
		assertThat(report.coveredRules()).isEqualTo(7);
		assertThat(report.liveRuleCoveragePercent()).isEqualTo(100.0);
		assertThat(report.deadRuleDescriptions()).containsExactly("FinalAction#rule-5 (provably unreachable in DRG)");

		// Verify every synthesized witness produces concrete runtime outputs
		assertThat(report.witnesses()).hasSize(7);
		for (var w : report.witnesses()) {
			assertThat(w.expectedOutputs().get("RiskBand")).isIn("HIGH", "MEDIUM", "LOW");
			assertThat(w.expectedOutputs().get("FinalAction")).isIn("APPROVE", "REVIEW", "DECLINE");
		}
	}
}
