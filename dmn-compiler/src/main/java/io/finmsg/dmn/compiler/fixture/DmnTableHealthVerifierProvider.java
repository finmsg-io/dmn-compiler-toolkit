package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import java.util.Map;

/**
 * Service Provider Interface (SPI) for formal decision-table health
 * verification ({@code OR-03} / ADR-0030).
 *
 * <p>
 * Discovered via {@link java.util.ServiceLoader} by {@code dmn-lsp} so the
 * language server and {@code dmn-compiler} stay free of solver dependencies
 * unless {@code dmn-verifier-ortools} is on the classpath.
 */
public interface DmnTableHealthVerifierProvider {

	/** Provider identifier (e.g., {@code "cp-sat"}). */
	String providerId();

	/**
	 * Verifies decision-table health (completeness, overlap freedom, and
	 * dead/shadowed rules) for {@code decisionName} (or all decision tables in
	 * {@code compiled} when {@code decisionName} is {@code null} or blank) and
	 * returns a JSON-serializable map containing proofs, witnesses, and rendered
	 * {@code .decision} witness tests.
	 */
	Map<String, Object> proveTableHealth(DmnCompiledModel compiled, String decisionName);
}
