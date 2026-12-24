package io.finmsg.dmn.compiler.fixture;

import static org.junit.jupiter.api.Assertions.*;

import io.finmsg.dmn.compiler.cli.DmnDslCli;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies {@code dmnc loadgen} across Kafka, Spark, Flink, KQL, and gRPC
 * integration formats, including determinism and boundary-pool coverage.
 */
class DmnLoadGeneratorTest {

	private static final String MODEL = """
			model LoadPolicy
			namespace "urn:test:loadgen"

			input Amount: number
			input CustomerTier: string

			decision ApprovalAction: string
			  requires Amount, CustomerTier
			  table first {
			    when Amount: number | CustomerTier: string => result: string default "MANUAL_REVIEW"
			    | <= 10000 | "STANDARD" | => "AUTO_APPROVE"
			    | <= 50000 | "VIP" | => "AUTO_APPROVE"
			    | > 50000 | - | => "ESCALATE"
			  }
			""";

	@Test
	void generatesDeterministicPayloadsForAllIntegrations(@TempDir Path tmp) throws Exception {
		Path modelFile = tmp.resolve("load-policy.decision");
		Files.writeString(modelFile, MODEL, StandardCharsets.UTF_8);

		for (String target : List.of("kafka", "spark", "flink", "kql", "grpc")) {
			Path out1 = tmp.resolve("load-" + target + "-1.dat");
			Path out2 = tmp.resolve("load-" + target + "-2.dat");

			assertEquals(0, runCli("loadgen", modelFile.toString(), "--target", target, "--rows", "250", "--seed",
					"1234", "--distribution", "boundary", "--out", out1.toString(), "--format", "json"));
			assertEquals(0, runCli("loadgen", modelFile.toString(), "--target", target, "--rows", "250", "--seed",
					"1234", "--distribution", "boundary", "--out", out2.toString(), "--format", "json"));

			// Strict seed determinism
			assertArrayEquals(Files.readAllBytes(out1), Files.readAllBytes(out2),
					"Non-deterministic output for target=" + target);

			List<String> lines = Files.readAllLines(out1, StandardCharsets.UTF_8);
			if ("kql".equals(target)) {
				assertEquals(251, lines.size()); // 1 schema header + 250 CSV rows
				assertTrue(lines.getFirst().contains("Amount:decimal"));
				assertTrue(lines.getFirst().contains("CustomerTier:string"));
			} else {
				assertEquals(250, lines.size());
				if ("kafka".equals(target)) {
					assertTrue(lines.getFirst().startsWith("key-0:{"));
				} else if ("grpc".equals(target)) {
					assertTrue(lines.getFirst().contains("\"inputs\""));
					assertTrue(lines.getFirst().contains("\"number_value\""));
					assertTrue(lines.getFirst().contains("\"string_value\""));
				} else {
					assertTrue(lines.getFirst().startsWith("{"));
					assertTrue(lines.getFirst().contains("\"Amount\""));
				}
			}
		}
	}

	private static int runCli(String... args) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		return new DmnDslCli(new PrintStream(out, true, StandardCharsets.UTF_8),
				new PrintStream(err, true, StandardCharsets.UTF_8)).run(args);
	}
}
