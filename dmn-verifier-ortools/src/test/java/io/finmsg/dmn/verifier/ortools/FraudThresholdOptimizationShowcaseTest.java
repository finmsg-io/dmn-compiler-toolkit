package io.finmsg.dmn.verifier.ortools;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.InMemoryDmnModelResolver;
import io.finmsg.dmn.verifier.ortools.DmnFraudThresholdOptimizer.CalibrationResult;
import io.finmsg.dmn.verifier.ortools.DmnFraudThresholdOptimizer.Thresholds;
import io.finmsg.dmn.verifier.ortools.DmnFraudThresholdOptimizer.TransactionSample;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Applied OR-Tools CP-SAT showcase: optimizes DMN fraud-detection rule
 * thresholds over 200 labeled transactions to minimize false positives while
 * enforcing {@code >= 95%} fraud recall, then compiles the calibrated
 * {@code .decision} model, proves completeness &amp; liveness via
 * {@link DmnOrToolsVerifier}, and confirms 200/200 exact parity on
 * {@code DmnRuntime}.
 */
class FraudThresholdOptimizationShowcaseTest {

	private static List<TransactionSample> buildSyntheticFraudCorpus() {
		Random rng = new Random(20261221L);
		List<TransactionSample> samples = new ArrayList<>(200);

		// 160 legitimate transactions (some high-value corporate payments up to $8,500)
		for (int i = 0; i < 160; i++) {
			int amount = (i % 5 == 0) ? (3_000 + rng.nextInt(5_500)) : (50 + rng.nextInt(2_400));
			int velocity = 1 + rng.nextInt(7); // 1..7 tx/24h
			int score = 10 + rng.nextInt(58); // 10..67
			samples.add(new TransactionSample(amount, velocity, score, false));
		}

		// 40 true fraud transactions (distinct high-amount, card-testing velocity, or
		// high-risk-score rings)
		for (int i = 0; i < 40; i++) {
			int pattern = i % 3;
			int amount = (pattern == 0) ? (11_000 + rng.nextInt(15_000)) : (200 + rng.nextInt(2_000));
			int velocity = (pattern == 1) ? (12 + rng.nextInt(15)) : (1 + rng.nextInt(5));
			int score = (pattern == 2) ? (78 + rng.nextInt(22)) : (30 + rng.nextInt(35));
			samples.add(new TransactionSample(amount, velocity, score, true));
		}
		return samples;
	}

	@Test
	void optimizesFraudThresholdsToMinimizeFalsePositivesAndSelfVerifiesOnDmnRuntime() {
		List<TransactionSample> corpus = buildSyntheticFraudCorpus();

		// Legacy overly aggressive hand-tuned thresholds: causes high false positives
		Thresholds legacy = new Thresholds(3_500, 6, 55);

		DmnFraudThresholdOptimizer optimizer = new DmnFraudThresholdOptimizer();
		// Minimize FP (weight 1) + FN (weight 5), with hard cap <= 2 missed frauds (>=
		// 95% recall)
		CalibrationResult res = optimizer.calibrate(corpus, legacy, 1, 5, 2, DmnVerifierOptions.defaults());

		System.out.printf(Locale.ROOT,
				"=== OR-Tools CP-SAT Fraud Threshold Calibration (%d tx, %d ms, optimal=%s) ===%n"
						+ "Legacy    thresholds (Amt>=%d, Vel>=%d, Score>=%d): FP=%d (FPR=%.2f%%), FN=%d (Recall=%.2f%%, Prec=%.2f%%)%n"
						+ "Optimized thresholds (Amt>=%d, Vel>=%d, Score>=%d): FP=%d (FPR=%.2f%%), FN=%d (Recall=%.2f%%, Prec=%.2f%%)%n",
				corpus.size(), res.solveTimeMs(), res.optimal(), legacy.amountThreshold(), legacy.velocityThreshold(),
				legacy.riskScoreThreshold(), res.baselineMetrics().falsePositives(),
				res.baselineMetrics().falsePositiveRate(), res.baselineMetrics().falseNegatives(),
				res.baselineMetrics().recall(), res.baselineMetrics().precision(),
				res.optimizedThresholds().amountThreshold(), res.optimizedThresholds().velocityThreshold(),
				res.optimizedThresholds().riskScoreThreshold(), res.optimizedMetrics().falsePositives(),
				res.optimizedMetrics().falsePositiveRate(), res.optimizedMetrics().falseNegatives(),
				res.optimizedMetrics().recall(), res.optimizedMetrics().precision());

		assertThat(res.optimal()).isTrue();
		// Massive reduction in false positives while maintaining >= 95% fraud recall
		assertThat(res.baselineMetrics().falsePositives()).isGreaterThan(50);
		assertThat(res.optimizedMetrics().falsePositives()).isZero();
		assertThat(res.optimizedMetrics().falsePositiveRate()).isEqualTo(0.0);
		assertThat(res.optimizedMetrics().recall()).isGreaterThanOrEqualTo(95.0);

		// Compile the calibrated .decision model and prove table health with
		// DmnOrToolsVerifier
		DmnCompilationResult comp = new DmnCompiler().compile(
				new DmnSource(DmnSourceId.of("memory:///calibrated_fraud.decision"),
						res.calibratedDsl().getBytes(StandardCharsets.UTF_8)),
				new InMemoryDmnModelResolver(List.of()), DmnCompilerOptions.optimized());
		assertThat(comp.isSuccess()).as("Compiled DSL diagnostics: %s", comp.diagnostics()).isTrue();
		DmnCompiledModel compiled = comp.compiledModel().orElseThrow();

		DmnTableHealthProof health = new DmnOrToolsVerifier().verifyModel(compiled).get("FraudAction");
		assertThat(health.isHealthy()).isTrue();
		assertThat(health.isComplete()).isTrue();
		assertThat(health.hasDeadRules()).isFalse();

		// Execute all 200 transactions through DmnRuntime and verify exact 200/200
		// confusion-matrix parity
		int runtimeFp = 0;
		int runtimeFn = 0;
		for (TransactionSample s : corpus) {
			Object action = compiled.evaluateDecision("FraudAction",
					Map.of("Amount", BigDecimal.valueOf(s.amount()), "Velocity24h", BigDecimal.valueOf(s.velocity24h()),
							"RiskScore", BigDecimal.valueOf(s.riskScore())));
			boolean flagged = "FLAG".equals(action);
			if (s.actualFraud() && !flagged) {
				runtimeFn++;
			} else if (!s.actualFraud() && flagged) {
				runtimeFp++;
			}
		}
		assertThat(runtimeFp).isEqualTo(res.optimizedMetrics().falsePositives());
		assertThat(runtimeFn).isEqualTo(res.optimizedMetrics().falseNegatives());
	}

	@Test
	void dynamicallyInvokesFraudCalibrationViaMcpServiceLoaderSpi() {
		var providers = java.util.ServiceLoader
				.load(io.finmsg.dmn.compiler.fixture.DmnThresholdCalibratorProvider.class).stream()
				.map(java.util.ServiceLoader.Provider::get).toList();
		assertThat(providers).isNotEmpty();

		List<Map<String, Object>> jsonSamples = buildSyntheticFraudCorpus().stream()
				.map(s -> Map.<String, Object>of("amount", s.amount(), "velocity24h", s.velocity24h(), "riskScore",
						s.riskScore(), "actualFraud", s.actualFraud()))
				.toList();

		Map<String, Object> response = providers.get(0)
				.calibrate(Map.of("samples", jsonSamples, "baseline",
						Map.of("amountThreshold", 3500, "velocityThreshold", 6, "riskScoreThreshold", 55),
						"falsePositiveWeight", 1, "falseNegativeWeight", 5, "maxAllowedFalseNegatives", 2));

		assertThat(response.get("ok")).isEqualTo(true);
		assertThat(response.get("optimal")).isEqualTo(true);
		assertThat(response.get("provider")).isEqualTo("cp-sat");
		assertThat(String.valueOf(response.get("calibratedDsl"))).contains("decision FraudAction: string");
	}
}
