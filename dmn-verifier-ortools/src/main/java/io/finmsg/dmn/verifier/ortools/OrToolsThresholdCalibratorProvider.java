package io.finmsg.dmn.verifier.ortools;

import io.finmsg.dmn.compiler.fixture.DmnThresholdCalibratorProvider;
import io.finmsg.dmn.verifier.ortools.DmnFraudThresholdOptimizer.CalibrationResult;
import io.finmsg.dmn.verifier.ortools.DmnFraudThresholdOptimizer.ConfusionMetrics;
import io.finmsg.dmn.verifier.ortools.DmnFraudThresholdOptimizer.Thresholds;
import io.finmsg.dmn.verifier.ortools.DmnFraudThresholdOptimizer.TransactionSample;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link java.util.ServiceLoader} provider exposing dynamic CP-SAT fraud
 * threshold calibration to {@code dmn-lsp --mcp}
 * ({@code dmn_calibrate_thresholds}).
 */
public final class OrToolsThresholdCalibratorProvider implements DmnThresholdCalibratorProvider {

	@Override
	public String providerId() {
		return "cp-sat";
	}

	@Override
	@SuppressWarnings("unchecked")
	public Map<String, Object> calibrate(Map<String, Object> request) {
		if (request == null || !(request.get("samples") instanceof List<?> rawSamples) || rawSamples.isEmpty()) {
			return Map.of("ok", false, "available", true, "provider", providerId(), "error",
					"Missing non-empty 'samples' array of {amount, velocity24h, riskScore, actualFraud}.");
		}
		List<TransactionSample> samples = new ArrayList<>(rawSamples.size());
		for (Object item : rawSamples) {
			if (!(item instanceof Map<?, ?> m)) {
				return Map.of("ok", false, "available", true, "provider", providerId(), "error",
						"Each sample must be a JSON object with amount, velocity24h, riskScore, actualFraud.");
			}
			int amount = toInt(m.get("amount"), 0);
			int vel = toInt(m.get("velocity24h"), 0);
			int score = toInt(m.get("riskScore"), 0);
			boolean fraud = Boolean.TRUE.equals(m.get("actualFraud"));
			samples.add(new TransactionSample(amount, vel, score, fraud));
		}

		Thresholds baseline = new Thresholds(3_500, 6, 55);
		if (request.get("baseline") instanceof Map<?, ?> b) {
			baseline = new Thresholds(toInt(b.get("amountThreshold"), 3_500), toInt(b.get("velocityThreshold"), 6),
					toInt(b.get("riskScoreThreshold"), 55));
		}
		int fpWeight = toInt(request.get("falsePositiveWeight"), 1);
		int fnWeight = toInt(request.get("falseNegativeWeight"), 5);
		int maxFn = toInt(request.get("maxAllowedFalseNegatives"), 0);

		CalibrationResult res = new DmnFraudThresholdOptimizer().calibrate(samples, baseline, fpWeight, fnWeight, maxFn,
				DmnVerifierOptions.defaults());

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("available", true);
		out.put("provider", providerId());
		out.put("optimal", res.optimal());
		out.put("sampleCount", samples.size());
		out.put("solveTimeMs", res.solveTimeMs());
		out.put("baselineThresholds", toThresholdMap(res.baselineThresholds()));
		out.put("baselineMetrics", toMetricsMap(res.baselineMetrics()));
		out.put("optimizedThresholds", toThresholdMap(res.optimizedThresholds()));
		out.put("optimizedMetrics", toMetricsMap(res.optimizedMetrics()));
		out.put("calibratedDsl", res.calibratedDsl());
		return out;
	}

	private static int toInt(Object val, int fallback) {
		if (val instanceof Number n) {
			return n.intValue();
		}
		if (val instanceof String s) {
			try {
				return Integer.parseInt(s.trim());
			} catch (NumberFormatException ignored) {
				return fallback;
			}
		}
		return fallback;
	}

	private static Map<String, Object> toThresholdMap(Thresholds t) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("amountThreshold", t.amountThreshold());
		m.put("velocityThreshold", t.velocityThreshold());
		m.put("riskScoreThreshold", t.riskScoreThreshold());
		return m;
	}

	private static Map<String, Object> toMetricsMap(ConfusionMetrics cm) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("truePositives", cm.truePositives());
		m.put("falsePositives", cm.falsePositives());
		m.put("trueNegatives", cm.trueNegatives());
		m.put("falseNegatives", cm.falseNegatives());
		m.put("falsePositiveRatePercent", Math.round(cm.falsePositiveRate() * 100.0) / 100.0);
		m.put("recallPercent", Math.round(cm.recall() * 100.0) / 100.0);
		m.put("precisionPercent", Math.round(cm.precision() * 100.0) / 100.0);
		return m;
	}
}
