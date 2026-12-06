package io.finmsg.dmn.compiler.cli;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.frontend.dsl.DmnDslReadOptions;
import io.finmsg.dmn.frontend.dsl.DmnDslReader;
import io.finmsg.dmn.frontend.dsl.DslModel;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

/**
 * Decision Scenario Synthesizer MVP ({@code R15-02} / {@code IDEA-005}):
 * analyzes {@code .decision} models (decision tables, declared inputs, record
 * types, and unary tests), synthesizes minimal concrete input witnesses for
 * reachable rules and boundaries, verifies exact oracle outputs against
 * {@link DmnCompiledModel}, and emits runnable {@code test "..."} blocks.
 */
public final class DmnScenarioSynthesizer {

	public record SynthesizedScenario(String name, String targetDecision, int ruleIndex, boolean ruleOutputMatched,
			Map<String, Object> inputs, Map<String, Object> expectedOutputs, String dslTestBlock) {
		public SynthesizedScenario {
			inputs = Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
			expectedOutputs = Collections.unmodifiableMap(new LinkedHashMap<>(expectedOutputs));
		}
	}

	public record SynthesisReport(String modelName, int totalRules, int reachableRules,
			List<SynthesizedScenario> scenarios, String renderedDslTests) {
		public SynthesisReport {
			scenarios = List.copyOf(scenarios);
		}
	}

	private final DmnDslReader dslReader = new DmnDslReader();
	private final DmnCompiler compiler = new DmnCompiler();

	public SynthesisReport synthesize(DmnSource dslSource, DmnModelResolver resolver) {
		Objects.requireNonNull(dslSource, "dslSource");
		Objects.requireNonNull(resolver, "resolver");

		String text = new String(dslSource.content(), StandardCharsets.UTF_8);
		DslModel parsed = dslReader.parse(text, DmnDslReadOptions.defaults());
		DmnCompilationResult compiled = compiler.compile(dslSource, resolver, DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			throw new IllegalStateException("DSL model failed to compile: " + compiled.diagnostics());
		}
		DmnCompiledModel model = compiled.compiledModel().orElseThrow();

		Map<String, DslModel.DslType> typesByName = new LinkedHashMap<>();
		for (DslModel.DslType t : parsed.types()) {
			typesByName.put(t.name(), t);
		}

		List<SynthesizedScenario> scenarios = new ArrayList<>();
		int totalRules = 0;
		int reachableRules = 0;

		for (DslModel.DslDecision dec : parsed.decisions()) {
			if (dec.table().isEmpty()) {
				continue;
			}
			DslModel.DslTable table = dec.table().get();
			// Collect literals seen in each input column so wildcard `-` witnesses avoid
			// shadowing by earlier rules in FIRST / UNIQUE tables.
			List<Set<String>> seenStringsPerCol = new ArrayList<>();
			for (int c = 0; c < table.inputs().size(); c++) {
				seenStringsPerCol.add(new LinkedHashSet<>());
			}

			for (int r = 0; r < table.rules().size(); r++) {
				totalRules++;
				DslModel.DslTableRule rule = table.rules().get(r);
				Map<String, Object> inputs = buildDefaultInputs(parsed, typesByName, 0);

				for (int c = 0; c < Math.min(table.inputs().size(), rule.inputEntries().size()); c++) {
					DslModel.DslTableInput col = table.inputs().get(c);
					String cell = rule.inputEntries().get(c).trim();
					String colType = resolveColumnType(col, parsed, typesByName);
					Object witness = synthesizeUnaryTestWitness(cell, colType, seenStringsPerCol.get(c));
					if (witness instanceof String s && !"-".equals(cell)) {
						seenStringsPerCol.get(c).add(s);
					}
					if (!"-".equals(cell) || witness != null) {
						assignInputExpression(inputs, col.expressionFeel().trim(), witness, parsed, typesByName);
					}
				}

				Map<String, Object> expectedOutputs = evaluateAllDecisions(model, parsed, inputs);
				boolean matched = checkRuleOutputMatch(rule, expectedOutputs.get(dec.name()));
				if (matched) {
					reachableRules++;
				}
				String name = "synth: " + dec.name() + " rule " + (r + 1);
				String dslBlock = renderTestBlock(name, inputs, expectedOutputs);
				scenarios.add(
						new SynthesizedScenario(name, dec.name(), r + 1, matched, inputs, expectedOutputs, dslBlock));
			}
		}

		// Fallback for models without decision tables: synthesize baseline + boundary
		// scenario
		if (scenarios.isEmpty() && !parsed.decisions().isEmpty()) {
			String primaryDecision = parsed.decisions().getLast().name();
			for (int variant = 0; variant < 2; variant++) {
				Map<String, Object> inputs = buildDefaultInputs(parsed, typesByName, variant);
				Map<String, Object> expectedOutputs = evaluateAllDecisions(model, parsed, inputs);
				String name = variant == 0 ? "synth: baseline valid inputs" : "synth: boundary variant";
				String dslBlock = renderTestBlock(name, inputs, expectedOutputs);
				scenarios.add(
						new SynthesizedScenario(name, primaryDecision, 0, true, inputs, expectedOutputs, dslBlock));
			}
		}

		StringBuilder allTests = new StringBuilder();
		for (int i = 0; i < scenarios.size(); i++) {
			if (i > 0) {
				allTests.append('\n');
			}
			allTests.append(scenarios.get(i).dslTestBlock());
		}

		return new SynthesisReport(parsed.name(), totalRules, reachableRules, scenarios, allTests.toString());
	}

	private static Map<String, Object> evaluateAllDecisions(DmnCompiledModel model, DslModel parsed,
			Map<String, Object> inputs) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (DslModel.DslDecision d : parsed.decisions()) {
			out.put(d.name(), model.evaluateDecision(d.name(), inputs));
		}
		return out;
	}

	private static boolean checkRuleOutputMatch(DslModel.DslTableRule rule, Object actualDecisionOutput) {
		if (rule.outputEntries().isEmpty()) {
			return true;
		}
		String outExpr = rule.outputEntries().getFirst().trim();
		if (outExpr.startsWith("\"") && outExpr.endsWith("\"") && outExpr.length() >= 2) {
			String expectedStr = outExpr.substring(1, outExpr.length() - 1);
			return expectedStr.equals(actualDecisionOutput);
		}
		if ("true".equals(outExpr)) {
			return Boolean.TRUE.equals(actualDecisionOutput);
		}
		if ("false".equals(outExpr)) {
			return Boolean.FALSE.equals(actualDecisionOutput);
		}
		try {
			BigDecimal expectedNum = new BigDecimal(outExpr);
			return actualDecisionOutput instanceof BigDecimal actualBd && actualBd.compareTo(expectedNum) == 0;
		} catch (NumberFormatException ignored) {
			return actualDecisionOutput != null;
		}
	}

	private static Map<String, Object> buildDefaultInputs(DslModel parsed, Map<String, DslModel.DslType> typesByName,
			int variant) {
		Map<String, Object> inputs = new LinkedHashMap<>();
		for (DslModel.DslInput in : parsed.inputs()) {
			inputs.put(in.name(), defaultValueForType(in.typeRef(), typesByName, variant));
		}
		return inputs;
	}

	private static Object defaultValueForType(String typeRef, Map<String, DslModel.DslType> typesByName, int variant) {
		if (typeRef == null) {
			return BigDecimal.valueOf(variant == 0 ? 100 : 0);
		}
		DslModel.DslType declared = typesByName.get(typeRef);
		if (declared != null) {
			return switch (declared.kind()) {
				case RECORD -> {
					Map<String, Object> rec = new LinkedHashMap<>();
					for (DslModel.DslRecordField f : declared.fields()) {
						Object val = f.constraint().isPresent()
								? synthesizeUnaryTestWitness(f.constraint().get(), f.typeRef(), Set.of())
								: defaultValueForType(f.typeRef(), typesByName, variant);
						rec.put(f.name(), val != null ? val : defaultValueForType(f.typeRef(), typesByName, variant));
					}
					yield rec;
				}
				case COLLECTION ->
					List.of(defaultValueForType(declared.elementOrBaseType().orElse("number"), typesByName, variant));
				case ALIAS -> {
					String base = declared.elementOrBaseType().orElse("number");
					if (declared.constraint().isPresent()) {
						Object w = synthesizeUnaryTestWitness(declared.constraint().get(), base, Set.of());
						if (w != null) {
							yield w;
						}
					}
					yield defaultValueForType(base, typesByName, variant);
				}
			};
		}
		return switch (typeRef.trim()) {
			case "number" -> BigDecimal.valueOf(variant == 0 ? 100 : 0);
			case "string" -> variant == 0 ? "SAMPLE" : "ALT";
			case "boolean" -> variant == 0 ? Boolean.TRUE : Boolean.FALSE;
			case "date" -> variant == 0 ? LocalDate.of(2026, 6, 15) : LocalDate.of(2026, 7, 1);
			default -> BigDecimal.valueOf(variant == 0 ? 100 : 0);
		};
	}

	private static String resolveColumnType(DslModel.DslTableInput col, DslModel parsed,
			Map<String, DslModel.DslType> typesByName) {
		if (col.typeRef().isPresent() && !col.typeRef().get().isBlank()) {
			return col.typeRef().get().trim();
		}
		String expr = col.expressionFeel().trim();
		int dot = expr.indexOf('.');
		if (dot > 0) {
			String owner = expr.substring(0, dot);
			String field = expr.substring(dot + 1);
			for (DslModel.DslInput in : parsed.inputs()) {
				if (in.name().equals(owner)) {
					DslModel.DslType t = typesByName.get(in.typeRef());
					if (t != null) {
						for (DslModel.DslRecordField f : t.fields()) {
							if (f.name().equals(field)) {
								return f.typeRef();
							}
						}
					}
				}
			}
		}
		for (DslModel.DslInput in : parsed.inputs()) {
			if (in.name().equals(expr)) {
				return in.typeRef();
			}
		}
		return "number";
	}

	@SuppressWarnings("unchecked")
	private static void assignInputExpression(Map<String, Object> inputs, String expr, Object value, DslModel parsed,
			Map<String, DslModel.DslType> typesByName) {
		int dot = expr.indexOf('.');
		if (dot > 0) {
			String owner = expr.substring(0, dot);
			String field = expr.substring(dot + 1);
			if (inputs.containsKey(owner) && inputs.get(owner) instanceof Map<?, ?> existing) {
				Map<String, Object> mutable = new LinkedHashMap<>((Map<String, Object>) existing);
				mutable.put(field, value);
				inputs.put(owner, mutable);
			}
			return;
		}
		// Only assign if `expr` is a declared input (skip derived decision columns)
		for (DslModel.DslInput in : parsed.inputs()) {
			if (in.name().equals(expr)) {
				inputs.put(expr, value);
				return;
			}
		}
	}

	static Object synthesizeUnaryTestWitness(String rawCell, String typeRef, Set<String> avoidStrings) {
		String cell = rawCell == null ? "-" : rawCell.trim();
		if (cell.isEmpty() || "-".equals(cell)) {
			if ("string".equals(typeRef)) {
				String candidate = "OTHER";
				int idx = 1;
				while (avoidStrings.contains(candidate)) {
					candidate = "OTHER_" + (idx++);
				}
				return candidate;
			}
			return null;
		}

		// Handle `not(...)`
		if (cell.startsWith("not(") && cell.endsWith(")")) {
			String inner = cell.substring(4, cell.length() - 1).trim();
			if ("string".equals(typeRef)) {
				String candidate = "NOT_MATCHED";
				while (inner.contains("\"" + candidate + "\"") || avoidStrings.contains(candidate)) {
					candidate = candidate + "_X";
				}
				return candidate;
			}
			if ("boolean".equals(typeRef)) {
				return "true".equals(inner) ? Boolean.FALSE : Boolean.TRUE;
			}
			return BigDecimal.valueOf(-999999);
		}

		// Handle comma-separated disjunctions outside quotes/brackets: take first
		// branch
		String firstBranch = firstDisjunctionBranch(cell);

		// String literal
		if (firstBranch.startsWith("\"") && firstBranch.endsWith("\"") && firstBranch.length() >= 2) {
			return firstBranch.substring(1, firstBranch.length() - 1);
		}
		// Boolean / null
		if ("true".equals(firstBranch)) {
			return Boolean.TRUE;
		}
		if ("false".equals(firstBranch)) {
			return Boolean.FALSE;
		}
		if ("null".equals(firstBranch)) {
			return null;
		}

		// Interval `[A..B]`, `(A..B]`, `]A..B[`, etc.
		if ((firstBranch.startsWith("[") || firstBranch.startsWith("(") || firstBranch.startsWith("]"))
				&& (firstBranch.endsWith("]") || firstBranch.endsWith(")") || firstBranch.endsWith("["))
				&& firstBranch.contains("..")) {
			boolean lowerInclusive = firstBranch.startsWith("[");
			boolean upperInclusive = firstBranch.endsWith("]");
			String inner = firstBranch.substring(1, firstBranch.length() - 1);
			int dots = inner.indexOf("..");
			String loStr = inner.substring(0, dots).trim();
			String hiStr = inner.substring(dots + 2).trim();
			BigDecimal lo = parseNumberOrNull(loStr);
			BigDecimal hi = parseNumberOrNull(hiStr);
			if (lo != null && hi != null) {
				if (lowerInclusive) {
					return lo;
				}
				BigDecimal stepped = lo.add(BigDecimal.ONE);
				if (upperInclusive ? stepped.compareTo(hi) <= 0 : stepped.compareTo(hi) < 0) {
					return stepped;
				}
				return lo.add(hi).divide(BigDecimal.valueOf(2), 4, RoundingMode.HALF_EVEN).stripTrailingZeros();
			}
		}

		// Relational comparisons `>= N`, `> N`, `<= N`, `< N`
		if (firstBranch.startsWith(">=")) {
			BigDecimal n = parseNumberOrNull(firstBranch.substring(2).trim());
			if (n != null) {
				return n;
			}
		} else if (firstBranch.startsWith(">")) {
			BigDecimal n = parseNumberOrNull(firstBranch.substring(1).trim());
			if (n != null) {
				return n.add(BigDecimal.ONE);
			}
		} else if (firstBranch.startsWith("<=")) {
			BigDecimal n = parseNumberOrNull(firstBranch.substring(2).trim());
			if (n != null) {
				return n;
			}
		} else if (firstBranch.startsWith("<")) {
			BigDecimal n = parseNumberOrNull(firstBranch.substring(1).trim());
			if (n != null) {
				return n.subtract(BigDecimal.ONE);
			}
		}

		// Plain numeric literal
		BigDecimal num = parseNumberOrNull(firstBranch);
		if (num != null) {
			return num;
		}
		return null;
	}

	private static String firstDisjunctionBranch(String cell) {
		boolean inQuote = false;
		int depth = 0;
		for (int i = 0; i < cell.length(); i++) {
			char c = cell.charAt(i);
			if (c == '"' && (i == 0 || cell.charAt(i - 1) != '\\')) {
				inQuote = !inQuote;
			} else if (!inQuote) {
				if (c == '(' || c == '[') {
					depth++;
				} else if (c == ')' || c == ']') {
					depth = Math.max(0, depth - 1);
				} else if (c == ',' && depth == 0) {
					return cell.substring(0, i).trim();
				}
			}
		}
		return cell;
	}

	private static BigDecimal parseNumberOrNull(String s) {
		try {
			return new BigDecimal(s);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	static String renderTestBlock(String testName, Map<String, Object> inputs, Map<String, Object> expectedOutputs) {
		StringBuilder sb = new StringBuilder();
		sb.append("test \"").append(escapeString(testName)).append("\" {\n");
		for (var e : inputs.entrySet()) {
			sb.append("  given ").append(e.getKey()).append(" = ").append(toFeelLiteral(e.getValue())).append('\n');
		}
		for (var e : expectedOutputs.entrySet()) {
			sb.append("  expect ").append(e.getKey()).append(" = ").append(toFeelLiteral(e.getValue())).append('\n');
		}
		sb.append("}\n");
		return sb.toString();
	}

	@SuppressWarnings("unchecked")
	static String toFeelLiteral(Object value) {
		if (value == null) {
			return "null";
		}
		if (value instanceof Boolean b) {
			return b ? "true" : "false";
		}
		if (value instanceof BigDecimal bd) {
			BigDecimal stripped = bd.stripTrailingZeros();
			return stripped.scale() < 0 ? stripped.setScale(0).toPlainString() : stripped.toPlainString();
		}
		if (value instanceof Number n) {
			return n.toString();
		}
		if (value instanceof String s) {
			return "\"" + escapeString(s) + "\"";
		}
		if (value instanceof LocalDate d) {
			return "date(\"" + d + "\")";
		}
		if (value instanceof Map<?, ?> map) {
			StringBuilder sb = new StringBuilder("{ ");
			int i = 0;
			for (var entry : ((Map<String, Object>) map).entrySet()) {
				if (i++ > 0) {
					sb.append(", ");
				}
				sb.append(entry.getKey()).append(": ").append(toFeelLiteral(entry.getValue()));
			}
			sb.append(" }");
			return sb.toString();
		}
		if (value instanceof List<?> list) {
			StringBuilder sb = new StringBuilder("[");
			for (int i = 0; i < list.size(); i++) {
				if (i > 0) {
					sb.append(", ");
				}
				sb.append(toFeelLiteral(list.get(i)));
			}
			sb.append(']');
			return sb.toString();
		}
		return "\"" + escapeString(value.toString()) + "\"";
	}

	private static String escapeString(String s) {
		return s.replace("\\", "\\\\").replace("\"", "\\\"");
	}
}
