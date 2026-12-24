package io.finmsg.dmn.ir.spi;

import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import java.util.Map;

/**
 * Lightweight {@link java.util.ServiceLoader} SPI allowing optional backend
 * generator modules (such as {@code dmn-generator-kql}) to plug into
 * {@code dmnc compile --target <name>} without introducing circular Maven
 * dependencies on {@code dmn-compiler}.
 */
public interface DmnTargetArtifactProvider {

	/**
	 * Lower-case target identifier accepted by {@code dmnc compile --target ...}
	 * (for example, {@code "kql"}).
	 */
	String targetId();

	/**
	 * Default file extension for generated single-file output (e.g.
	 * {@code ".kql"}).
	 */
	String defaultFileExtension();

	/**
	 * Generates the primary UTF-8 target artifact text for the given optimized
	 * Runtime IR model.
	 *
	 * @param optimizedModel
	 *            compiled and optimized Runtime IR model
	 * @param slotNames
	 *            mapping from Runtime IR slot index to human-readable external name
	 * @param options
	 *            optional target-specific key/value parameters (e.g. {@code mode},
	 *            {@code inputTable}, {@code functionName}, {@code modelName},
	 *            {@code dmnirSha256})
	 * @return generated artifact text
	 */
	String generateArtifact(RuntimeOptimizedModel optimizedModel, Map<Integer, String> slotNames,
			Map<String, String> options);
}
