package io.finmsg.dmn.verifier.ortools;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.InMemoryDmnModelResolver;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DmnOrToolsVerifierTest {

	private final DmnOrToolsVerifier verifier = new DmnOrToolsVerifier();
	private final DmnRuntime runtime = new DmnRuntime();

	private static DmnCompiledModel compileDsl(String dsl) {
		DmnCompilationResult res = new DmnCompiler().compile(
				new DmnSource(DmnSourceId.of("memory:///verifier_test.decision"), dsl.getBytes(StandardCharsets.UTF_8)),
				new InMemoryDmnModelResolver(List.of()), DmnCompilerOptions.optimized());
		assertThat(res.isSuccess()).as("Compilation failed: %s", res.diagnostics()).isTrue();
		return res.compiledModel().orElseThrow();
	}

	private Object evaluateDecision(DmnCompiledModel compiled, String decisionName, Map<String, Object> witnessInputs) {
		Map<Integer, Object> slotInputs = new LinkedHashMap<>();
		for (var entry : witnessInputs.entrySet()) {
			Integer slot = compiled.inputSlots().get(entry.getKey());
			if (slot != null) {
				slotInputs.put(slot, entry.getValue());
			}
		}
		DmnEvaluationResult eval = runtime.evaluate(compiled.optimizedModel().model(), slotInputs);
		return eval.slotValues().get(compiled.decisionSlots().get(decisionName));
	}

	@Test
	void provesCompleteDisjointMultiColumnUniqueTableHealthy() {
		String dsl = """
				model "HealthyUnique"
				namespace "urn:finmsg:verifier:healthy"

				input Score: number
				input Vip: boolean
				input Country: string

				decision Tier: string
				  requires Score, Vip, Country
				  table UNIQUE {
				    when Score: number | Vip: boolean | Country: string => Tier: string
				    | < 500 | - | - | => "REJECT"
				    | >= 500 | true | - | => "PLATINUM"
				    | [500..750) | false | "US", "DE" | => "SILVER"
				    | [500..750) | false | not("US", "DE") | => "STANDARD"
				    | >= 750 | false | - | => "GOLD"
				  }
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		Map<String, DmnTableHealthProof> proofs = verifier.verifyModel(compiled);
		DmnTableHealthProof proof = proofs.get("Tier");

		assertThat(proof).isNotNull();
		assertThat(proof.isComplete()).isTrue();
		assertThat(proof.isDisjoint()).isTrue();
		assertThat(proof.hasDeadRules()).isFalse();
		assertThat(proof.isHealthy()).isTrue();
		assertThat(proof.gapWitnesses()).isEmpty();
		assertThat(proof.overlapWitnesses()).isEmpty();
		assertThat(proof.liveRuleWitnesses()).hasSize(5);

		// Self-verify every live-rule witness on DmnRuntime
		for (var entry : proof.liveRuleWitnesses().entrySet()) {
			Object out = evaluateDecision(compiled, "Tier", entry.getValue());
			assertThat(out).as("Live witness for rule %d: %s", entry.getKey(), entry.getValue()).isNotNull();
		}
	}

	@Test
	void detectsNumericAndOpenIntervalGapWithExactCounterexampleWitness() {
		String dsl = """
				model "DecimalGap"
				namespace "urn:finmsg:verifier:gap"

				input Rate: number

				decision Band: string
				  requires Rate
				  table UNIQUE {
				    when Rate: number => Band: string
				    | <= 0.1 => "LOW"
				    | >= 0.2 => "HIGH"
				  }
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnTableHealthProof proof = verifier.verifyModel(compiled).get("Band");

		assertThat(proof.completenessStatus()).isEqualTo(ProofStatus.COUNTEREXAMPLE_FOUND);
		assertThat(proof.isComplete()).isFalse();
		assertThat(proof.isDisjoint()).isTrue();
		assertThat(proof.gapWitnesses()).isNotEmpty();

		Map<String, Object> witness = proof.gapWitnesses().get(0);
		BigDecimal rate = (BigDecimal) witness.get("Rate");
		assertThat(rate).isGreaterThan(new BigDecimal("0.1")).isLessThan(new BigDecimal("0.2"));
		// Execute witness against DmnRuntime to prove no rule fires
		assertThat(evaluateDecision(compiled, "Band", witness)).isNull();
	}

	@Test
	void detectsBoundaryOverlapInUniqueTableAndReturnsExactCollidingWitness() {
		String dsl = """
				model "BoundaryOverlap"
				namespace "urn:finmsg:verifier:overlap"

				input Score: number

				decision Risk: string
				  requires Score
				  table UNIQUE {
				    when Score: number => Risk: string
				    | <= 200 => "LOW"
				    | [200..500] => "MEDIUM"
				    | > 500 => "HIGH"
				  }
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnTableHealthProof proof = verifier.verifyModel(compiled).get("Risk");

		assertThat(proof.isComplete()).isTrue();
		assertThat(proof.overlapStatus()).isEqualTo(ProofStatus.COUNTEREXAMPLE_FOUND);
		assertThat(proof.isHealthy()).isFalse();
		assertThat(proof.overlapWitnesses()).hasSize(1);

		OverlapWitness ow = proof.overlapWitnesses().get(0);
		assertThat(ow.ruleNumbers()).containsExactly(1, 2);
		assertThat((BigDecimal) ow.witnessInputs().get("Score")).isEqualByComparingTo("200");
	}

	@Test
	void distinguishesConsistentVsConflictingOverlapsForAnyHitPolicy() {
		String consistentAny = """
				model "ConsistentAny"
				namespace "urn:finmsg:verifier:any:ok"

				input Score: number
				input Flag: boolean

				decision Decision: string
				  requires Score, Flag
				  table ANY {
				    when Score: number | Flag: boolean => Decision: string
				    | >= 100 | - | => "APPROVE"
				    | - | true | => "APPROVE"
				    | < 100 | false | => "DECLINE"
				  }
				""";
		DmnTableHealthProof okProof = verifier.verifyModel(compileDsl(consistentAny)).get("Decision");
		assertThat(okProof.isComplete()).isTrue();
		assertThat(okProof.isDisjoint()).isTrue();
		assertThat(okProof.isHealthy()).isTrue();

		String conflictingAny = """
				model "ConflictingAny"
				namespace "urn:finmsg:verifier:any:bad"

				input Score: number
				input Flag: boolean

				decision Decision: string
				  requires Score, Flag
				  table ANY {
				    when Score: number | Flag: boolean => Decision: string
				    | >= 100 | - | => "APPROVE"
				    | - | true | => "REVIEW"
				    | < 100 | false | => "DECLINE"
				  }
				""";
		DmnTableHealthProof badProof = verifier.verifyModel(compileDsl(conflictingAny)).get("Decision");
		assertThat(badProof.overlapStatus()).isEqualTo(ProofStatus.COUNTEREXAMPLE_FOUND);
		assertThat(badProof.overlapWitnesses().get(0).ruleNumbers()).containsExactly(1, 2);
	}

	@Test
	void detectsShadowedRuleInFirstHitPolicyTable() {
		String dsl = """
				model "ShadowedRule"
				namespace "urn:finmsg:verifier:shadowed"

				input Score: number

				decision Band: string
				  requires Score
				  table FIRST {
				    when Score: number => Band: string
				    | <= 100 => "LOW"
				    | > 100 => "HIGH"
				    | [50..150] => "DEAD_RULE"
				  }
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnTableHealthProof proof = verifier.verifyModel(compiled).get("Band");

		assertThat(proof.isComplete()).isTrue();
		assertThat(proof.hasDeadRules()).isTrue();
		assertThat(proof.isHealthy()).isFalse();
		assertThat(proof.deadRules()).hasSize(1);
		DeadRuleFinding finding = proof.deadRules().get(0);
		assertThat(finding.ruleNumber()).isEqualTo(3);
		assertThat(finding.kind()).isEqualTo(DeadRuleFinding.Kind.SHADOWED);
		assertThat(finding.shadowedByRules()).containsExactly(1, 2);
	}

	@Test
	void reportsUnsupportedForDateInputColumnInsteadOfUnsoundProof() {
		String dsl = """
				model "UnsupportedDate"
				namespace "urn:finmsg:verifier:unsupported"

				input EventDate: date

				decision Check: string
				  requires EventDate
				  table FIRST {
				    when EventDate: date => Check: string
				    | - => "OK"
				  }
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnTableHealthProof proof = verifier.verifyModel(compiled).get("Check");

		assertThat(proof.completenessStatus()).isEqualTo(ProofStatus.UNSUPPORTED);
		assertThat(proof.overlapStatus()).isEqualTo(ProofStatus.UNSUPPORTED);
		assertThat(proof.unsupportedReasons()).isNotEmpty();
		assertThat(proof.isHealthy()).isFalse();
	}

	@Test
	void tableHealthSpiProviderRendersWitnessTestsForLspCodeLens() {
		String dsl = """
				model "GapAndOverlap"
				namespace "urn:finmsg:verifier:spi"

				input Score: number

				decision Risk: string
				  requires Score
				  table UNIQUE {
				    when Score: number => Risk: string
				    | <= 200 => "LOW"
				    | [200..400] => "MED"
				  }
				""";
		DmnCompiledModel compiled = compileDsl(dsl);
		var providers = java.util.ServiceLoader
				.load(io.finmsg.dmn.compiler.fixture.DmnTableHealthVerifierProvider.class).stream()
				.map(java.util.ServiceLoader.Provider::get).toList();
		assertThat(providers).isNotEmpty();

		Map<String, Object> res = providers.get(0).proveTableHealth(compiled, "Risk");
		assertThat(res.get("ok")).isEqualTo(true);
		assertThat(res.get("provider")).isEqualTo("cp-sat");
		assertThat(res.get("allHealthy")).isEqualTo(false);
		String rendered = String.valueOf(res.get("renderedWitnessTests"));
		assertThat(rendered).contains("test \"Risk gap_witness_1\"");
		assertThat(rendered).contains("test \"Risk overlap_rules_[1, 2]\"");
	}
}
