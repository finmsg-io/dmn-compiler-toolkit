package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.ir.*;
import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Deterministic, model-aware load & synthetic dataset generator
 * ({@code dmnc loadgen}) for performance testing across Apache Kafka, Apache
 * Spark SQL, Apache Flink SQL, Microsoft KQL (ADX / Fabric / Kustainer), and
 * gRPC ({@code ghz} / {@code grpcurl}).
 *
 * <p>
 * Inspects root {@link RuntimeType} declarations and decision-table rule
 * boundaries from the compiled {@link DmnCompiledModel} so generated workloads
 * exercise every rule branch (preventing single-rule microbenchmark bias).
 */
public final class DmnLoadGenerator {

	public static final Set<String> SUPPORTED_TARGETS = Set.of("kafka", "spark", "flink", "kql", "grpc", "jsonl");
	public static final Set<String> SUPPORTED_DISTRIBUTIONS = Set.of("boundary", "uniform", "skewed");

	public record LoadGenResult(String target, String distribution, long rows, long bytes, long seed, Path outputPath,
			double elapsedMs, double rowsPerSec, String sampleCommand) {
	}

	private DmnLoadGenerator() {
	}

	public static String normalizeTarget(String raw) {
		if (raw == null || raw.isBlank()) {
			return "jsonl";
		}
		String lower = raw.trim().toLowerCase(Locale.ROOT);
		return switch (lower) {
			case "sparksql", "spark-sql" -> "spark";
			case "flinksql", "flink-sql" -> "flink";
			case "duckdb", "duckdb-sql" -> "jsonl";
			case "kafka-streams", "kafkastreams" -> "kafka";
			case "adx", "kustainer" -> "kql";
			default -> lower;
		};
	}

	public static String normalizeDistribution(String raw) {
		if (raw == null || raw.isBlank()) {
			return "boundary";
		}
		return raw.trim().toLowerCase(Locale.ROOT);
	}

	public static LoadGenResult generate(DmnCompiledModel model, String rawTarget, String rawDistribution, long rows,
			long seed, Path outFile) throws IOException {
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(outFile, "outFile");
		String target = normalizeTarget(rawTarget);
		if (!SUPPORTED_TARGETS.contains(target)) {
			throw new IllegalArgumentException(
					"Unsupported loadgen target '" + rawTarget + "'. Supported: " + SUPPORTED_TARGETS);
		}
		String distribution = normalizeDistribution(rawDistribution);
		if (!SUPPORTED_DISTRIBUTIONS.contains(distribution)) {
			throw new IllegalArgumentException(
					"Unsupported distribution '" + rawDistribution + "'. Supported: " + SUPPORTED_DISTRIBUTIONS);
		}
		if (rows <= 0) {
			throw new IllegalArgumentException("--rows must be > 0 (got " + rows + ")");
		}

		// Extract rule boundary pools per input slot so generated loads exercise all
		// rules
		Map<String, List<BigDecimal>> numericPools = new LinkedHashMap<>();
		Map<String, List<String>> stringPools = new LinkedHashMap<>();
		extractRulePools(model, numericPools, stringPools);

		List<String> inputNames = new ArrayList<>(model.inputTypes().keySet());
		Collections.sort(inputNames);

		if (outFile.getParent() != null) {
			Files.createDirectories(outFile.getParent());
		}

		long t0 = System.nanoTime();
		SplittableRandom rng = new SplittableRandom(seed);
		try (BufferedWriter w = Files.newBufferedWriter(outFile, StandardCharsets.UTF_8)) {
			if ("kql".equals(target)) {
				writeKqlHeader(w, inputNames, model.inputTypes());
			}
			StringBuilder line = new StringBuilder(256);
			for (long i = 0; i < rows; i++) {
				line.setLength(0);
				Map<String, Object> row = synthesizeRow(inputNames, model.inputTypes(), numericPools, stringPools,
						distribution, rng, i);
				switch (target) {
					case "kafka" -> {
						line.append("key-").append(i).append(':');
						appendJsonObject(line, row);
					}
					case "grpc" -> appendGrpcEvaluateJson(line, row, model.inputTypes());
					case "kql" -> appendKqlCsvRow(line, inputNames, row);
					default -> appendJsonObject(line, row);
				}
				w.write(line.toString());
				w.newLine();
			}
		}
		double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;
		long bytes = Files.size(outFile);
		double rowsPerSec = elapsedMs > 0.0 ? (rows * 1000.0) / elapsedMs : rows;

		return new LoadGenResult(target, distribution, rows, bytes, seed, outFile.toAbsolutePath().normalize(),
				Math.round(elapsedMs * 100.0) / 100.0, Math.round(rowsPerSec * 10.0) / 10.0,
				sampleCommandFor(target, outFile));
	}

	private static String sampleCommandFor(String target, Path outFile) {
		String name = outFile.getFileName().toString();
		return switch (target) {
			case "kafka" -> "kcat -P -b localhost:9092 -t input-events -K: -l " + name;
			case "spark" -> "spark.read.json('" + name + "').createOrReplaceTempView('input_table')";
			case "flink" ->
				"CREATE TABLE input_stream (...) WITH ('connector'='filesystem','path'='" + name + "','format'='json')";
			case "kql" -> ".ingest inline into table InputEvents <| (load " + name + ")";
			case "grpc" -> "ghz --insecure --call io.finmsg.dmn.grpc.DmnEvaluationService/Evaluate -D " + name
					+ " localhost:50051";
			default -> "head -n 5 " + name;
		};
	}

	private static void extractRulePools(DmnCompiledModel model, Map<String, List<BigDecimal>> numericPools,
			Map<String, List<String>> stringPools) {
		Map<Integer, String> slotToName = new HashMap<>();
		model.inputSlots().forEach((name, slot) -> slotToName.put(slot, name));

		Map<String, Set<BigDecimal>> numSets = new LinkedHashMap<>();
		Map<String, Set<String>> strSets = new LinkedHashMap<>();
		for (String name : model.inputTypes().keySet()) {
			numSets.put(name, new TreeSet<>());
			strSets.put(name, new LinkedHashSet<>());
		}

		for (RuntimeDecision dec : model.optimizedModel().model().decisions()) {
			if (dec.decisionTable().isEmpty()) {
				continue;
			}
			RuntimeDecisionTable table = dec.decisionTable().get();
			List<RuntimeDecisionTableInput> clauses = table.inputs();
			for (int c = 0; c < clauses.size(); c++) {
				RuntimeExpression expr = clauses.get(c).expression();
				if (!(expr instanceof RuntimeValueReference ref)) {
					continue;
				}
				String inputName = slotToName.get(ref.sourceSlot());
				if (inputName == null) {
					continue;
				}
				Set<BigDecimal> nums = numSets.get(inputName);
				Set<String> strs = strSets.get(inputName);
				for (RuntimeDecisionTableRule rule : table.rules()) {
					if (c >= rule.inputEntries().size()) {
						continue;
					}
					for (RuntimeUnaryTest test : rule.inputEntries().get(c).tests()) {
						collectConstants(test, nums, strs);
					}
				}
			}
		}

		numSets.forEach((name, set) -> {
			List<BigDecimal> pool = new ArrayList<>();
			for (BigDecimal b : set) {
				pool.add(b.subtract(BigDecimal.ONE));
				pool.add(b);
				pool.add(b.add(BigDecimal.ONE));
			}
			if (pool.isEmpty()) {
				pool.addAll(List.of(BigDecimal.ZERO, BigDecimal.TEN, BigDecimal.valueOf(100), BigDecimal.valueOf(1000),
						BigDecimal.valueOf(50000)));
			}
			numericPools.put(name, pool);
		});
		strSets.forEach((name, set) -> {
			List<String> pool = new ArrayList<>(set);
			if (pool.isEmpty()) {
				pool.addAll(List.of("STANDARD", "VIP", "OTHER"));
			} else {
				pool.add("__OTHER__");
			}
			stringPools.put(name, pool);
		});
	}

	private static void collectConstants(RuntimeUnaryTest test, Set<BigDecimal> nums, Set<String> strs) {
		if (test instanceof RuntimeComparisonUnaryTest cmp) {
			collectExprConstant(cmp.endpoint(), nums, strs);
		} else if (test instanceof RuntimeRangeUnaryTest rng) {
			rng.range().lower().ifPresent(e -> collectExprConstant(e, nums, strs));
			rng.range().upper().ifPresent(e -> collectExprConstant(e, nums, strs));
		} else if (test instanceof RuntimeExpressionUnaryTest exprTest) {
			collectExprConstant(exprTest.expression(), nums, strs);
		}
	}

	private static void collectExprConstant(RuntimeExpression expr, Set<BigDecimal> nums, Set<String> strs) {
		if (expr instanceof RuntimeConstant lit) {
			if (lit.type().kind() == RuntimeTypeKind.NUMBER) {
				try {
					nums.add(new BigDecimal(lit.value()));
				} catch (NumberFormatException ignored) {
				}
			} else if (lit.type().kind() == RuntimeTypeKind.STRING) {
				String s = lit.value();
				if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
					s = s.substring(1, s.length() - 1);
				}
				strs.add(s);
			}
		}
	}

	private static Map<String, Object> synthesizeRow(List<String> inputNames, Map<String, RuntimeType> inputTypes,
			Map<String, List<BigDecimal>> numericPools, Map<String, List<String>> stringPools, String distribution,
			SplittableRandom rng, long rowIndex) {
		Map<String, Object> row = new LinkedHashMap<>(inputNames.size());
		for (String name : inputNames) {
			RuntimeType type = inputTypes.get(name);
			row.put(name, synthesizeValue(name, type, numericPools.get(name), stringPools.get(name), distribution, rng,
					rowIndex));
		}
		return row;
	}

	private static Object synthesizeValue(String name, RuntimeType type, List<BigDecimal> numPool, List<String> strPool,
			String distribution, SplittableRandom rng, long rowIndex) {
		if (type == null) {
			return 0;
		}
		return switch (type.kind()) {
			case NUMBER -> pickNumber(numPool, distribution, rng);
			case STRING -> pickString(strPool, distribution, rng);
			case BOOLEAN -> "skewed".equals(distribution) ? rng.nextInt(5) != 0 : rng.nextBoolean();
			case DATE -> String.format(Locale.ROOT, "2026-%02d-%02d", 1 + rng.nextInt(12), 1 + rng.nextInt(28));
			case TIME -> String.format(Locale.ROOT, "%02d:%02d:00", rng.nextInt(24), rng.nextInt(60));
			case DATE_TIME -> String.format(Locale.ROOT, "2026-%02d-%02dT%02d:%02d:00Z", 1 + rng.nextInt(12),
					1 + rng.nextInt(28), rng.nextInt(24), rng.nextInt(60));
			case DURATION -> "P" + (1 + rng.nextInt(30)) + "D";
			case CONTEXT -> {
				Map<String, Object> rec = new LinkedHashMap<>();
				for (RuntimeField field : type.fieldLayout()) {
					rec.put(field.name(), synthesizeValue(name + "." + field.name(), field.type(), null, null,
							distribution, rng, rowIndex));
				}
				yield rec;
			}
			case LIST -> List.of(
					synthesizeValue(name + "[]", type.elementType(), numPool, strPool, distribution, rng, rowIndex));
			default -> "sample-" + (rowIndex % 10);
		};
	}

	private static BigDecimal pickNumber(List<BigDecimal> pool, String distribution, SplittableRandom rng) {
		List<BigDecimal> effective = (pool != null && !pool.isEmpty())
				? pool
				: List.of(BigDecimal.ZERO, BigDecimal.valueOf(100), BigDecimal.valueOf(10000));
		if ("skewed".equals(distribution) && rng.nextInt(100) < 80) {
			return effective.get(rng.nextInt(Math.max(1, effective.size() / 2)));
		}
		if ("uniform".equals(distribution) && effective.size() >= 2) {
			double min = effective.getFirst().doubleValue();
			double max = effective.getLast().doubleValue();
			if (max > min) {
				long scaled = Math.round((min + rng.nextDouble() * (max - min)) * 100.0);
				return BigDecimal.valueOf(scaled, 2);
			}
		}
		return effective.get(rng.nextInt(effective.size()));
	}

	private static String pickString(List<String> pool, String distribution, SplittableRandom rng) {
		List<String> effective = (pool != null && !pool.isEmpty()) ? pool : List.of("STANDARD", "VIP", "OTHER");
		if ("skewed".equals(distribution) && rng.nextInt(100) < 80) {
			return effective.getFirst();
		}
		return effective.get(rng.nextInt(effective.size()));
	}

	private static void writeKqlHeader(BufferedWriter w, List<String> inputNames, Map<String, RuntimeType> types)
			throws IOException {
		StringBuilder sb = new StringBuilder("// KQL CSV load payload — schema: ");
		for (int i = 0; i < inputNames.size(); i++) {
			if (i > 0) {
				sb.append(", ");
			}
			String name = inputNames.get(i);
			RuntimeType t = types.get(name);
			String kqlType = switch (t == null ? RuntimeTypeKind.ANY : t.kind()) {
				case NUMBER -> "decimal";
				case BOOLEAN -> "bool";
				case DATE, DATE_TIME -> "datetime";
				case DURATION -> "timespan";
				case CONTEXT, LIST -> "dynamic";
				default -> "string";
			};
			sb.append(name).append(':').append(kqlType);
		}
		w.write(sb.toString());
		w.newLine();
	}

	private static void appendKqlCsvRow(StringBuilder sb, List<String> inputNames, Map<String, Object> row) {
		for (int i = 0; i < inputNames.size(); i++) {
			if (i > 0) {
				sb.append(',');
			}
			Object v = row.get(inputNames.get(i));
			if (v == null) {
				continue;
			}
			if (v instanceof BigDecimal bd) {
				sb.append(bd.toPlainString());
			} else if (v instanceof Number || v instanceof Boolean) {
				sb.append(v);
			} else if (v instanceof Map<?, ?> || v instanceof List<?>) {
				StringBuilder tmp = new StringBuilder();
				appendJsonValue(tmp, v);
				sb.append('"').append(tmp.toString().replace("\"", "\"\"")).append('"');
			} else {
				sb.append('"').append(String.valueOf(v).replace("\"", "\"\"")).append('"');
			}
		}
	}

	private static void appendGrpcEvaluateJson(StringBuilder sb, Map<String, Object> row,
			Map<String, RuntimeType> types) {
		sb.append("{\"inputs\":{");
		boolean first = true;
		for (var e : row.entrySet()) {
			if (!first) {
				sb.append(',');
			}
			first = false;
			appendJsonString(sb, e.getKey());
			sb.append(':');
			appendGrpcTypedValue(sb, e.getValue());
		}
		sb.append("}}");
	}

	private static void appendGrpcTypedValue(StringBuilder sb, Object v) {
		if (v == null) {
			sb.append("{\"null_value\":true}");
		} else if (v instanceof BigDecimal bd) {
			sb.append("{\"number_value\":");
			appendJsonString(sb, bd.toPlainString());
			sb.append('}');
		} else if (v instanceof Number n) {
			sb.append("{\"number_value\":");
			appendJsonString(sb, n.toString());
			sb.append('}');
		} else if (v instanceof Boolean b) {
			sb.append("{\"boolean_value\":").append(b).append('}');
		} else if (v instanceof Map<?, ?> m) {
			sb.append("{\"context_value\":{\"entries\":{");
			boolean first = true;
			for (var e : m.entrySet()) {
				if (!first) {
					sb.append(',');
				}
				first = false;
				appendJsonString(sb, String.valueOf(e.getKey()));
				sb.append(':');
				appendGrpcTypedValue(sb, e.getValue());
			}
			sb.append("}}}");
		} else if (v instanceof List<?> list) {
			sb.append("{\"list_value\":{\"elements\":[");
			for (int i = 0; i < list.size(); i++) {
				if (i > 0) {
					sb.append(',');
				}
				appendGrpcTypedValue(sb, list.get(i));
			}
			sb.append("]}}");
		} else {
			sb.append("{\"string_value\":");
			appendJsonString(sb, String.valueOf(v));
			sb.append('}');
		}
	}

	private static void appendJsonObject(StringBuilder sb, Map<String, Object> map) {
		sb.append('{');
		boolean first = true;
		for (var e : map.entrySet()) {
			if (!first) {
				sb.append(',');
			}
			first = false;
			appendJsonString(sb, e.getKey());
			sb.append(':');
			appendJsonValue(sb, e.getValue());
		}
		sb.append('}');
	}

	private static void appendJsonValue(StringBuilder sb, Object v) {
		if (v == null) {
			sb.append("null");
		} else if (v instanceof BigDecimal bd) {
			sb.append(bd.toPlainString());
		} else if (v instanceof Number || v instanceof Boolean) {
			sb.append(v);
		} else if (v instanceof Map<?, ?> m) {
			sb.append('{');
			boolean first = true;
			for (var e : m.entrySet()) {
				if (!first) {
					sb.append(',');
				}
				first = false;
				appendJsonString(sb, String.valueOf(e.getKey()));
				sb.append(':');
				appendJsonValue(sb, e.getValue());
			}
			sb.append('}');
		} else if (v instanceof List<?> list) {
			sb.append('[');
			for (int i = 0; i < list.size(); i++) {
				if (i > 0) {
					sb.append(',');
				}
				appendJsonValue(sb, list.get(i));
			}
			sb.append(']');
		} else {
			appendJsonString(sb, String.valueOf(v));
		}
	}

	private static void appendJsonString(StringBuilder sb, String s) {
		sb.append('"');
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default -> sb.append(c);
			}
		}
		sb.append('"');
	}
}
