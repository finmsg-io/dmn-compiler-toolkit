package io.finmsg.dmn.compiler.fixture;

import static org.junit.jupiter.api.Assertions.*;

import io.finmsg.dmn.compiler.cli.DmnDslCli;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies {@code DEVX-17} multi-target {@code dmnc init --target ...}
 * scaffolding across {@code kafka}, {@code spark}, {@code flink}, {@code kql},
 * {@code rust}, and {@code wasm}.
 */
class DmnProjectScaffolderTargetsTest {

	@Test
	void scaffoldsAllSupportedTargetsViaCli(@TempDir Path tmp) throws Exception {
		Map<String, String> expectedFileByTarget = Map.of("kafka", "kafka/DecisionEnrichmentTopology.java", "spark",
				"spark/run-spark-sql.py", "flink", "flink/run-flink-sql.sql", "kql", "kql/deploy-kql-function.kql",
				"duckdb", "duckdb/run-duckdb.sql", "rust", "rust/Cargo.toml", "wasm", "web/run-wasm.mjs");

		for (var entry : expectedFileByTarget.entrySet()) {
			String target = entry.getKey();
			Path dir = tmp.resolve("proj-" + target);
			ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
			ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
			DmnDslCli cli = new DmnDslCli(new PrintStream(outBuf, true, StandardCharsets.UTF_8),
					new PrintStream(errBuf, true, StandardCharsets.UTF_8));
			int code = cli.run(new String[]{"init", dir.toString(), "--name", "FraudPolicy", "--target", target,
					"--format", "json"});
			assertEquals(0, code, "dmnc init --target " + target + " failed: " + errBuf);
			String jsonOut = outBuf.toString(StandardCharsets.UTF_8);
			assertTrue(jsonOut.contains("\"target\":\"" + target + "\""), jsonOut);
			assertTrue(Files.isRegularFile(dir.resolve("model/policy-v1.decision")));
			assertTrue(Files.isRegularFile(dir.resolve("dmn-build.json")));
			assertTrue(Files.isRegularFile(dir.resolve(entry.getValue())),
					"Missing target starter file for " + target + ": " + entry.getValue());
		}
	}

	@Test
	void rejectsUnsupportedTargetWithUsageExitCode(@TempDir Path tmp) {
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		DmnDslCli cli = new DmnDslCli(new PrintStream(outBuf, true, StandardCharsets.UTF_8),
				new PrintStream(errBuf, true, StandardCharsets.UTF_8));
		int code = cli.run(new String[]{"init", tmp.resolve("bad").toString(), "--target", "cobol"});
		assertEquals(DmnDslCli.EXIT_USAGE, code);
	}
}
