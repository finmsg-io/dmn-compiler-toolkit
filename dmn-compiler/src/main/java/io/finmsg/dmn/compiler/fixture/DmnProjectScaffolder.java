package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.cli.DmnDslCli;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Project scaffolding ({@code dmnc init}) and environment health diagnostics
 * ({@code dmnc doctor}) ({@code R16-21}).
 */
public final class DmnProjectScaffolder {

	public static final Set<String> SUPPORTED_INIT_TARGETS = Set.of("dmnir", "kafka", "spark", "flink", "kql", "duckdb",
			"rust", "wasm");

	public record InitResult(Path rootDir, String target, List<String> createdFiles) {
		public InitResult(Path rootDir, List<String> createdFiles) {
			this(rootDir, "dmnir", createdFiles);
		}
	}

	public record DoctorCheck(String name, boolean ok, String detail) {
	}

	public record DoctorReport(boolean ok, String cliVersion, String javaVersion, List<DoctorCheck> checks) {
	}

	private DmnProjectScaffolder() {
	}

	public static InitResult init(Path targetDir, String projectName) throws IOException {
		return init(targetDir, projectName, "dmnir");
	}

	public static String normalizeInitTarget(String rawTarget) {
		if (rawTarget == null || rawTarget.isBlank()) {
			return "dmnir";
		}
		String lower = rawTarget.trim().toLowerCase(Locale.ROOT);
		return switch (lower) {
			case "sparksql", "spark-sql" -> "spark";
			case "flinksql", "flink-sql" -> "flink";
			case "duckdbsql", "duckdb-sql" -> "duckdb";
			case "kafka-streams", "kafkastreams" -> "kafka";
			case "wasm32", "webassembly" -> "wasm";
			default -> lower;
		};
	}

	public static InitResult init(Path targetDir, String projectName, String rawTarget) throws IOException {
		Objects.requireNonNull(targetDir, "targetDir");
		String target = normalizeInitTarget(rawTarget);
		if (!SUPPORTED_INIT_TARGETS.contains(target)) {
			throw new IllegalArgumentException("Unsupported --target '" + rawTarget
					+ "'. Supported targets: dmnir, kafka, spark, flink, kql, duckdb, rust, wasm");
		}
		String safeName = (projectName == null || projectName.isBlank()) ? "DecisionPolicy" : projectName.trim();
		Files.createDirectories(targetDir.resolve("model"));
		Files.createDirectories(targetDir.resolve("fixtures"));

		String v1 = """
				model "%s"
				namespace "urn:finmsg:%s:v1"
				id "%s_v1"

				input Amount: number
				input CustomerTier: string

				decision ApprovalAction: string
				  requires Amount, CustomerTier
				  table first {
				    when Amount: number | CustomerTier: string => result: string default "MANUAL_REVIEW"
				    | <= 10000 | "STANDARD" | => "AUTO_APPROVE"
				    | <= 50000 | "VIP" | => "AUTO_APPROVE"
				    | > 50000 | - | => "ESCALATE"
				    | - | - | => "MANUAL_REVIEW"
				  }

				test "Small standard auto-approves" {
				  given Amount = 5000
				  given CustomerTier = "STANDARD"
				  expect ApprovalAction = "AUTO_APPROVE"
				}
				""".formatted(safeName, safeName.toLowerCase(Locale.ROOT), safeName.toLowerCase(Locale.ROOT));

		String v2 = v1.replace(":v1", ":v2").replace("_v1", "_v2").replace("<= 10000", "<= 20000");

		String fixture = """
				{
				  "schemaVersion": "fixture/v1",
				  "description": "Starter regression fixture for %s",
				  "model": "model/policy-v1.decision",
				  "cases": [
				    {
				      "id": "standard-small",
				      "inputs": { "Amount": 5000, "CustomerTier": "STANDARD" },
				      "expected": { "ApprovalAction": "AUTO_APPROVE" }
				    },
				    {
				      "id": "standard-threshold",
				      "inputs": { "Amount": 15000, "CustomerTier": "STANDARD" },
				      "expected": { "ApprovalAction": "MANUAL_REVIEW" }
				    }
				  ]
				}
				""".formatted(safeName);

		String profileTarget = switch (target) {
			case "spark" -> "sparksql";
			case "flink" -> "flinksql";
			case "kafka" -> "java";
			default -> target;
		};
		String profileOut = switch (target) {
			case "kql" -> "build/policy-v1.kql";
			case "spark", "flink", "duckdb" -> "build/policy-v1.sql";
			default -> "build/policy-v1.dmnir";
		};

		String buildProfile = """
				{
				  "schemaVersion": "build-profile/v1",
				  "toolkitVersion": "%s",
				  "source": "model/policy-v1.decision",
				  "target": "%s",
				  "out": "%s",
				  "preflight": true,
				  "strict": true
				}
				""".formatted(DmnDslCli.CLI_VERSION, profileTarget, profileOut);

		String targetNextStep = switch (target) {
			case "kafka" -> """
					# Kafka Streams 4.x starter topology: kafka/DecisionEnrichmentTopology.java
					dmnc compile model/policy-v1.decision --out build/policy-v1.dmnir""";
			case "spark" -> """
					# Apache Spark SQL pure-CTE starter: spark/run-spark-sql.py
					dmnc compile model/policy-v1.decision --target sparksql --out build/policy-v1.sql""";
			case "flink" -> """
					# Apache Flink SQL pure-CTE starter: flink/run-flink-sql.sql
					dmnc compile model/policy-v1.decision --target flinksql --out build/policy-v1.sql""";
			case "kql" -> """
					# Microsoft KQL (ADX / Fabric / Sentinel) starter: kql/deploy-kql-function.kql
					dmnc compile model/policy-v1.decision --target kql --mode function --out build/policy-v1.kql""";
			case "duckdb" -> """
					# Embedded DuckDB SQL pure-CTE starter: duckdb/run-duckdb.sql
					dmnc compile model/policy-v1.decision --target duckdb --out build/policy-v1.sql""";
			case "rust" -> """
					# Standalone zero-crate Rust starter: rust/Cargo.toml + rust/src/main.rs
					dmnc compile model/policy-v1.decision --out build/policy-v1.dmnir
					dmn-rust-codegen build/policy-v1.dmnir --out rust/src/decision.rs""";
			case "wasm" -> """
					# WebAssembly (wasm32) starter: web/run-wasm.mjs
					dmnc compile model/policy-v1.decision --out build/policy-v1.dmnir
					dmn-rust-codegen build/policy-v1.dmnir --target wasm32 --out web/policy.wasm""";
			default -> "dmnc build --profile dmn-build.json";
		};

		String readme = """
				# %s (FinMsg DMN Toolkit %s — target: %s)

				```bash
				dmnc doctor .
				dmnc check model/policy-v1.decision --strict
				dmnc test model/policy-v1.decision
				dmnc diff model/policy-v1.decision model/policy-v2.decision --dataset fixtures/cases.fixture.json
				dmnc build --profile dmn-build.json
				%s
				```
				""".formatted(safeName, DmnDslCli.CLI_VERSION, target, targetNextStep);

		List<String> created = new ArrayList<>();
		writeIfAbsent(targetDir, "model/policy-v1.decision", v1, created);
		writeIfAbsent(targetDir, "model/policy-v2.decision", v2, created);
		writeIfAbsent(targetDir, "fixtures/cases.fixture.json", fixture, created);
		writeIfAbsent(targetDir, "dmn-build.json", buildProfile, created);
		writeIfAbsent(targetDir, "README.md", readme, created);
		scaffoldTargetFiles(targetDir, safeName, target, created);
		return new InitResult(targetDir.toAbsolutePath().normalize(), target, List.copyOf(created));
	}

	private static void scaffoldTargetFiles(Path targetDir, String safeName, String target, List<String> created)
			throws IOException {
		switch (target) {
			case "kafka" -> {
				Files.createDirectories(targetDir.resolve("kafka"));
				writeIfAbsent(targetDir, "kafka/DecisionEnrichmentTopology.java",
						"""
								import io.finmsg.dmn.integration.kafkastreams.DmnKafkaStreams;
								import org.apache.kafka.streams.StreamsBuilder;

								/**
								 * Starter Apache Kafka Streams 4.x topology for %s.
								 * Add io.finmsg.dmn:dmn-integration-kafka-streams:%s to your pom.xml.
								 */
								public final class DecisionEnrichmentTopology {
									public static void wire(StreamsBuilder builder, io.finmsg.dmn.compiler.DmnCompiledModel model) {
										// Enrich incoming JSON/Protobuf events with zero external broker calls:
										// DmnKafkaStreams.enrich(builder.stream("input-events"), model).to("decision-outcomes");
									}
								}
								"""
								.formatted(safeName, DmnDslCli.CLI_VERSION),
						created);
			}
			case "spark" -> {
				Files.createDirectories(targetDir.resolve("spark"));
				writeIfAbsent(targetDir, "spark/run-spark-sql.py", """
						\"\"\"Starter PySpark runner for %s compiled with FinMsg DMN Toolkit %s.\"\"\"
						from pathlib import Path
						from pyspark.sql import SparkSession

						spark = SparkSession.builder.appName("%s").getOrCreate()
						rows = [(5000.0, "STANDARD"), (15000.0, "STANDARD"), (60000.0, "VIP")]
						spark.createDataFrame(rows, ["Amount", "CustomerTier"]).createOrReplaceTempView("input_table")

						sql_text = Path("build/policy-v1.sql").read_text(encoding="utf-8")
						spark.sql(sql_text).show(truncate=False)
						""".formatted(safeName, DmnDslCli.CLI_VERSION, safeName), created);
			}
			case "flink" -> {
				Files.createDirectories(targetDir.resolve("flink"));
				writeIfAbsent(targetDir, "flink/run-flink-sql.sql", """
						-- Starter Apache Flink SQL session script for %s (FinMsg DMN Toolkit %s)
						CREATE TEMPORARY TABLE input_stream (
						  Amount DECIMAL(18, 2),
						  CustomerTier STRING
						) WITH ('connector' = 'datagen', 'number-of-rows' = '10');

						-- Run the compiled pure-CTE query from build/policy-v1.sql against input_stream.
						""".formatted(safeName, DmnDslCli.CLI_VERSION), created);
			}
			case "kql" -> {
				Files.createDirectories(targetDir.resolve("kql"));
				writeIfAbsent(targetDir, "kql/deploy-kql-function.kql",
						"""
								// Starter Microsoft KQL (ADX / Fabric Eventhouse / Sentinel) script for %s
								// 1) Compile: dmnc compile model/policy-v1.decision --target kql --mode function --out build/policy-v1.kql
								// 2) Deploy build/policy-v1.kql via .create-or-alter function, then invoke:
								datatable(Amount: decimal, CustomerTier: string) [
								    decimal(5000),  "STANDARD",
								    decimal(15000), "STANDARD",
								    decimal(60000), "VIP"
								]
								// | invoke %s()
								"""
								.formatted(safeName, safeName),
						created);
			}
			case "duckdb" -> {
				Files.createDirectories(targetDir.resolve("duckdb"));
				writeIfAbsent(targetDir, "duckdb/run-duckdb.sql", """
						-- Starter DuckDB SQL script for %s (FinMsg DMN Toolkit %s)
						-- 1) Compile: dmnc compile model/policy-v1.decision --target duckdb --out build/policy-v1.sql
						-- 2) Run:     duckdb < duckdb/run-duckdb.sql
						CREATE OR REPLACE TEMP TABLE input_data AS
						SELECT * FROM (VALUES
						  (5000::DECIMAL(18,2),  'STANDARD'),
						  (15000::DECIMAL(18,2), 'STANDARD'),
						  (60000::DECIMAL(18,2), 'VIP')
						) AS t(Amount, CustomerTier);

						-- Evaluate the compiled pure-CTE SQL from build/policy-v1.sql against input_data
						-- (or replace input_data with read_json_auto('events.jsonl') / read_parquet('events.parquet')).
						""".formatted(safeName, DmnDslCli.CLI_VERSION), created);
			}
			case "rust" -> {
				Files.createDirectories(targetDir.resolve("rust/src"));
				writeIfAbsent(targetDir, "rust/Cargo.toml", """
						[package]
						name = "%s"
						version = "0.1.0"
						edition = "2024"

						[dependencies]
						# Zero runtime crate dependencies required for generated DMN Rust code!
						""".formatted(safeName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "-")), created);
				writeIfAbsent(targetDir, "rust/src/main.rs",
						"""
								// Generate src/decision.rs via: dmn-rust-codegen build/policy-v1.dmnir --out rust/src/decision.rs
								fn main() {
								    println!("DMN Rust starter ready for %s");
								}
								"""
								.formatted(safeName),
						created);
			}
			case "wasm" -> {
				Files.createDirectories(targetDir.resolve("web"));
				writeIfAbsent(targetDir, "web/run-wasm.mjs", """
						// Starter WebAssembly (wasm32) host runner for %s (wasm_abi v1)
						import fs from 'node:fs/promises';

						const wasmBytes = await fs.readFile(new URL('./policy.wasm', import.meta.url));
						console.log(`Loaded ${wasmBytes.byteLength} bytes of DMN WASM for %s`);
						""".formatted(safeName, safeName), created);
			}
			default -> {
				// Default dmnir target uses the standard starter files only.
			}
		}
	}

	public static DoctorReport doctor(Path workspaceDir) {
		List<DoctorCheck> checks = new ArrayList<>();
		String javaVer = System.getProperty("java.version", "unknown");
		int major = Runtime.version().feature();
		checks.add(new DoctorCheck("java-runtime", major >= 25,
				"Java " + javaVer + " (feature=" + major + ", required >= 25)"));
		checks.add(new DoctorCheck("cli-version", true, "dmnc " + DmnDslCli.CLI_VERSION));

		Path dir = workspaceDir == null
				? Path.of(".").toAbsolutePath().normalize()
				: workspaceDir.toAbsolutePath().normalize();
		boolean dirExists = Files.isDirectory(dir);
		checks.add(new DoctorCheck("workspace-dir", dirExists,
				dirExists ? "Workspace directory exists: " + dir : "Workspace directory not found: " + dir));

		Path profile = dir.resolve("dmn-build.json");
		if (Files.isRegularFile(profile)) {
			try {
				DmnBuildProfile.Profile parsed = DmnBuildProfile.load(profile);
				checks.add(new DoctorCheck("build-profile", true,
						"Valid build-profile/v1 (source=" + parsed.source() + ", target=" + parsed.target() + ")"));
			} catch (Exception ex) {
				checks.add(new DoctorCheck("build-profile", false, "Invalid dmn-build.json: " + ex.getMessage()));
			}
		} else {
			checks.add(new DoctorCheck("build-profile", true,
					"No dmn-build.json present (optional; run 'dmnc init' to create one)"));
		}

		boolean allOk = checks.stream().allMatch(DoctorCheck::ok);
		return new DoctorReport(allOk, DmnDslCli.CLI_VERSION, javaVer, List.copyOf(checks));
	}

	private static void writeIfAbsent(Path root, String rel, String content, List<String> created) throws IOException {
		Path p = root.resolve(rel);
		if (!Files.exists(p)) {
			Files.writeString(p, content, StandardCharsets.UTF_8);
			created.add(rel);
		}
	}
}
