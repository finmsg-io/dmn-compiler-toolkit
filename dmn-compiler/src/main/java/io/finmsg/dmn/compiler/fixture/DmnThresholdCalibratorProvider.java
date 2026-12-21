package io.finmsg.dmn.compiler.fixture;

import java.util.Map;

/**
 * Service Provider Interface (SPI) for dynamic CP-SAT DMN threshold calibration
 * (e.g., minimizing fraud false positives under a hard recall constraint via
 * {@code dmn_calibrate_thresholds} in the Antigravity MCP plugin).
 */
public interface DmnThresholdCalibratorProvider {

	/** Provider identifier (e.g., {@code "cp-sat"}). */
	String providerId();

	/**
	 * Calibrates numeric decision-table thresholds from a JSON-serializable request
	 * containing labeled {@code samples}, optional {@code baseline}, weights
	 * ({@code falsePositiveWeight}, {@code falseNegativeWeight}), and
	 * {@code maxAllowedFalseNegatives}.
	 */
	Map<String, Object> calibrate(Map<String, Object> request);
}
