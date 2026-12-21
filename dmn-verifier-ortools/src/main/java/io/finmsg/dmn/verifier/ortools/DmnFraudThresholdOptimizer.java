package io.finmsg.dmn.verifier.ortools;

import com.google.ortools.sat.BoolVar;
import com.google.ortools.sat.CpModel;
import com.google.ortools.sat.CpSolver;
import com.google.ortools.sat.CpSolverStatus;
import com.google.ortools.sat.IntVar;
import com.google.ortools.sat.LinearExpr;
import com.google.ortools.sat.LinearExprBuilder;
import com.google.ortools.sat.Literal;
import java.util.List;
import java.util.Objects;

/**
 * Optimal CP-SAT fraud decision-table threshold calibrator (ADR-0030 applied
 * use case).
 *
 * <p>
 * Given a labeled historical transaction corpus, solves for integer decision
 * thresholds {@code (amountThreshold, velocityThreshold, riskScoreThreshold)}
 * that minimize weighted false positives + false negatives subject to an
 * explicit maximum missed-fraud (recall) constraint, and renders a
 * ready-to-compile {@code .decision} DMN model.
 */
public final class DmnFraudThresholdOptimizer {

	public record TransactionSample(int amount, int velocity24h, int riskScore, boolean actualFraud) {
	}

	public record Thresholds(int amountThreshold, int velocityThreshold, int riskScoreThreshold) {
	}

	public record ConfusionMetrics(int truePositives, int falsePositives, int trueNegatives, int falseNegatives) {
		public double falsePositiveRate() {
			int legit = falsePositives + trueNegatives;
			return legit == 0 ? 0.0 : (100.0 * falsePositives) / legit;
		}

		public double recall() {
			int fraud = truePositives + falseNegatives;
			return fraud == 0 ? 100.0 : (100.0 * truePositives) / fraud;
		}

		public double precision() {
			int flagged = truePositives + falsePositives;
			return flagged == 0 ? 100.0 : (100.0 * truePositives) / flagged;
		}
	}

	public record CalibrationResult(boolean optimal, Thresholds baselineThresholds, ConfusionMetrics baselineMetrics,
			Thresholds optimizedThresholds, ConfusionMetrics optimizedMetrics, String calibratedDsl, long solveTimeMs) {
	}

	public CalibrationResult calibrate(List<TransactionSample> samples, Thresholds baseline, int falsePositiveWeight,
			int falseNegativeWeight, int maxAllowedFalseNegatives, DmnVerifierOptions options) {
		Objects.requireNonNull(samples, "samples");
		Objects.requireNonNull(baseline, "baseline");
		Objects.requireNonNull(options, "options");

		DmnOrToolsVerifier.ensureNativeLoaded();
		long t0 = System.nanoTime();

		ConfusionMetrics baseMetrics = evaluateThresholds(samples, baseline);

		CpModel model = new CpModel();
		IntVar tAmount = model.newIntVar(100, 50_000, "t_amount");
		IntVar tVelocity = model.newIntVar(1, 50, "t_velocity");
		IntVar tScore = model.newIntVar(1, 100, "t_score");

		LinearExprBuilder fpSum = LinearExpr.newBuilder();
		LinearExprBuilder fnSum = LinearExpr.newBuilder();
		LinearExprBuilder objective = LinearExpr.newBuilder();

		for (int i = 0; i < samples.size(); i++) {
			TransactionSample s = samples.get(i);
			BoolVar hitAmount = model.newBoolVar("ha_" + i);
			BoolVar hitVel = model.newBoolVar("hv_" + i);
			BoolVar hitScore = model.newBoolVar("hs_" + i);

			// hitAmount <=> (s.amount >= tAmount)
			model.addLessOrEqual(tAmount, s.amount()).onlyEnforceIf(hitAmount);
			model.addGreaterThan(tAmount, s.amount()).onlyEnforceIf(hitAmount.not());

			// hitVel <=> (s.velocity24h >= tVelocity)
			model.addLessOrEqual(tVelocity, s.velocity24h()).onlyEnforceIf(hitVel);
			model.addGreaterThan(tVelocity, s.velocity24h()).onlyEnforceIf(hitVel.not());

			// hitScore <=> (s.riskScore >= tScore)
			model.addLessOrEqual(tScore, s.riskScore()).onlyEnforceIf(hitScore);
			model.addGreaterThan(tScore, s.riskScore()).onlyEnforceIf(hitScore.not());

			// flagged <=> hitAmount OR hitVel OR hitScore
			BoolVar flagged = model.newBoolVar("flag_" + i);
			model.addBoolOr(new Literal[]{hitAmount, hitVel, hitScore}).onlyEnforceIf(flagged);
			model.addImplication(hitAmount, flagged);
			model.addImplication(hitVel, flagged);
			model.addImplication(hitScore, flagged);

			if (s.actualFraud()) {
				// False negative when flagged == 0
				fnSum.addTerm(flagged.not(), 1);
				objective.addTerm(flagged.not(), falseNegativeWeight);
			} else {
				// False positive when flagged == 1
				fpSum.addTerm(flagged, 1);
				objective.addTerm(flagged, falsePositiveWeight);
			}
		}

		// Hard regulatory recall bound: do not miss more than maxAllowedFalseNegatives
		model.addLessOrEqual(fnSum, maxAllowedFalseNegatives);
		model.minimize(objective);

		CpSolver solver = new CpSolver();
		solver.getParameters().setMaxTimeInSeconds(options.timeoutSeconds());
		solver.getParameters().setNumWorkers(1);
		solver.getParameters().setRandomSeed(options.randomSeed());

		CpSolverStatus status = solver.solve(model);
		long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;

		if (status != CpSolverStatus.OPTIMAL && status != CpSolverStatus.FEASIBLE) {
			throw new IllegalStateException("CP-SAT could not calibrate fraud thresholds: " + status);
		}

		Thresholds opt = new Thresholds((int) solver.value(tAmount), (int) solver.value(tVelocity),
				(int) solver.value(tScore));
		ConfusionMetrics optMetrics = evaluateThresholds(samples, opt);
		String dsl = renderCalibratedDsl(opt);
		return new CalibrationResult(status == CpSolverStatus.OPTIMAL, baseline, baseMetrics, opt, optMetrics, dsl,
				elapsedMs);
	}

	public static ConfusionMetrics evaluateThresholds(List<TransactionSample> samples, Thresholds t) {
		int tp = 0;
		int fp = 0;
		int tn = 0;
		int fn = 0;
		for (TransactionSample s : samples) {
			boolean flagged = s.amount() >= t.amountThreshold() || s.velocity24h() >= t.velocityThreshold()
					|| s.riskScore() >= t.riskScoreThreshold();
			if (s.actualFraud()) {
				if (flagged) {
					tp++;
				} else {
					fn++;
				}
			} else {
				if (flagged) {
					fp++;
				} else {
					tn++;
				}
			}
		}
		return new ConfusionMetrics(tp, fp, tn, fn);
	}

	public static String renderCalibratedDsl(Thresholds t) {
		return """
				model "CalibratedFraudDetection"
				namespace "urn:finmsg:fraud:calibrated"

				input Amount: number
				input Velocity24h: number
				input RiskScore: number

				decision FraudAction: string
				  requires Amount, Velocity24h, RiskScore
				  table FIRST {
				    when Amount: number | Velocity24h: number | RiskScore: number => FraudAction: string
				    | >= %d | - | - | => "FLAG"
				    | - | >= %d | - | => "FLAG"
				    | - | - | >= %d | => "FLAG"
				    | - | - | - | => "ALLOW"
				  }
				""".formatted(t.amountThreshold(), t.velocityThreshold(), t.riskScoreThreshold());
	}
}
