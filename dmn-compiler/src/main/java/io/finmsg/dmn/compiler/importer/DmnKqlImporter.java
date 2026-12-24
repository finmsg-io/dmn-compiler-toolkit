package io.finmsg.dmn.compiler.importer;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic KQL-to-{@code .decision} reverse compiler ({@code IDEA-029}
 * MVP).
 *
 * <p>
 * Lifts the stateless row-level decision subset of Microsoft KQL
 * ({@code datatable}, {@code let}, {@code extend}, {@code where}, {@code case},
 * nested {@code iff}, {@code in} / {@code !in}, {@code between}, arithmetic and
 * boolean expressions) into canonical {@code .decision} DSL. Non-decision
 * stateful operators ({@code summarize}, {@code join}, {@code union},
 * {@code make-series}, {@code mv-expand}, {@code parse}, {@code extract}) are
 * isolated into {@link ImportResult#upstreamFeaturePrepKql()} with explicit
 * {@code KQL_FEATURE_PREP_SPLIT} warning diagnostics.
 */
public final class DmnKqlImporter {

	public record ImportDiagnostic(String severity, String code, int line, String message) {
	}

	public record ImportResult(boolean ok, String modelName, String dsl, String upstreamFeaturePrepKql,
			Map<String, String> inputs, List<String> decisions, List<ImportDiagnostic> diagnostics) {
	}

	private static final Set<String> STATEFUL_OPS = Set.of("summarize", "join", "union", "make-series", "mv-expand",
			"mv-apply", "parse", "parse-where", "scan", "serialize", "top-nested", "lookup");

	private static final Pattern LET_FUNCTION = Pattern.compile(
			"^let\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*\\(([^)]*)\\)\\s*\\{\\s*(.+?)\\s*\\}\\s*;?$", Pattern.DOTALL);
	private static final Pattern LET_SCALAR = Pattern.compile("^let\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(.+?)\\s*;?$",
			Pattern.DOTALL);
	private static final Pattern DATATABLE_HEADER = Pattern.compile("datatable\\s*\\(([^)]+)\\)",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern EXTEND_ASSIGN = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(.+)$",
			Pattern.DOTALL);
	private static final Pattern IDENTIFIER = Pattern.compile("\\b([A-Za-z_][A-Za-z0-9_]*)\\b");
	private static final Pattern IN_PRED = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)\\s+(!?in~?)\\s*\\(([^)]*)\\)$",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern BETWEEN_PRED = Pattern.compile(
			"^([A-Za-z_][A-Za-z0-9_]*)\\s+(!?between)\\s*\\(\\s*(.+?)\\s*\\.\\.\\s*(.+?)\\s*\\)$",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern CMP_PRED = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)\\s*(==|!=|<=|>=|<|>)\\s*(.+)$");

	private static final Set<String> KQL_KEYWORDS = Set.of("and", "or", "not", "true", "false", "null", "in", "between",
			"case", "iff", "iif", "isnull", "isnotnull", "isempty", "isnotempty", "decimal", "todecimal", "toint",
			"tolong", "toreal", "tostring", "tobool", "dynamic", "datetime", "timespan", "strlen", "tolower", "toupper",
			"abs", "floor", "ceiling", "round", "startswith", "endswith", "contains", "has", "if", "then", "else",
			"list");

	private DmnKqlImporter() {
	}

	public static ImportResult importKql(String kqlSource, String requestedModelName) {
		Objects.requireNonNull(kqlSource, "kqlSource");
		String modelName = sanitizeModelName(requestedModelName);
		List<ImportDiagnostic> diagnostics = new ArrayList<>();
		Map<String, String> declaredInputs = new LinkedHashMap<>();
		Map<String, String> letConstants = new LinkedHashMap<>();
		Map<String, BkmSpec> declaredBkms = new LinkedHashMap<>();
		List<String> upstreamLines = new ArrayList<>();
		List<DecisionSpec> decisions = new ArrayList<>();
		Set<String> producedDecisions = new LinkedHashSet<>();
		Map<String, String> decisionTypes = new LinkedHashMap<>();

		// Strip // line comments while preserving line numbers
		String[] rawLines = kqlSource.replace("\r\n", "\n").split("\n", -1);
		StringBuilder cleaned = new StringBuilder();
		for (String line : rawLines) {
			cleaned.append(stripLineComment(line)).append('\n');
		}

		// Extract datatable(...) schema if present anywhere
		Matcher dtMatcher = DATATABLE_HEADER.matcher(cleaned);
		if (dtMatcher.find()) {
			parseColumnSchema(dtMatcher.group(1), declaredInputs);
		}

		// Split top-level statements by ';' outside quotes/parens
		List<Statement> statements = splitStatements(cleaned.toString());
		for (Statement stmt : statements) {
			String text = stmt.text.trim();
			if (text.isEmpty()) {
				continue;
			}
			Matcher letFnMatcher = LET_FUNCTION.matcher(text);
			if (letFnMatcher.matches()) {
				String fnName = letFnMatcher.group(1);
				Map<String, String> params = new LinkedHashMap<>();
				parseColumnSchema(letFnMatcher.group(2), params);
				String bodyKql = substituteLets(letFnMatcher.group(3).trim(), letConstants);
				if (!bodyKql.contains("|")) {
					String feelBody = kqlExprToFeel(bodyKql);
					String retType = inferSingleExprType(feelBody);
					declaredBkms.put(fnName, new BkmSpec(fnName, params, retType, feelBody));
				} else {
					upstreamLines.add(text + ";");
				}
				continue;
			}
			Matcher letMatcher = LET_SCALAR.matcher(text);
			if (letMatcher.matches()) {
				String varName = letMatcher.group(1);
				String rhs = letMatcher.group(2).trim();
				if (rhs.contains("|") || rhs.toLowerCase(Locale.ROOT).startsWith("datatable")
						|| rhs.toLowerCase(Locale.ROOT).startsWith("range ")) {
					upstreamLines.add(text + ";");
				} else {
					letConstants.put(varName, rhs);
				}
				continue;
			}

			// Pipeline statement: split by top-level '|'
			List<PipeStage> stages = splitPipeStages(text, stmt.startLine);
			boolean hitStateful = false;
			int whereCounter = 0;
			for (int i = 0; i < stages.size(); i++) {
				PipeStage stage = stages.get(i);
				String s = stage.text.trim();
				if (s.isEmpty()) {
					continue;
				}
				if (i == 0) {
					// Table source (e.g. SecurityAlert, InputEvents, datatable(...))
					upstreamLines.add(s);
					continue;
				}
				String firstWord = firstToken(s).toLowerCase(Locale.ROOT);
				if (STATEFUL_OPS.contains(firstWord)) {
					hitStateful = true;
					upstreamLines.add("| " + s);
					diagnostics.add(new ImportDiagnostic("WARNING", "KQL_FEATURE_PREP_SPLIT", stage.line, "Operator '"
							+ firstWord
							+ "' is stateful/set-based and was isolated into upstreamFeaturePrepKql; downstream columns are exposed as DMN inputs."));
					continue;
				}
				if ("extend".equals(firstWord)) {
					String body = s.substring(firstWord.length()).trim();
					List<String> assignments = splitTopLevel(body, ',');
					for (String assign : assignments) {
						Matcher am = EXTEND_ASSIGN.matcher(assign.trim());
						if (!am.matches()) {
							diagnostics.add(new ImportDiagnostic("WARNING", "KQL_UNPARSED_EXTEND", stage.line,
									"Could not parse extend assignment: " + assign.trim()));
							continue;
						}
						String col = am.group(1);
						String expr = substituteLets(am.group(2).trim(), letConstants);
						DecisionSpec spec = liftExpressionToDecision(col, expr, declaredInputs, producedDecisions,
								declaredBkms);
						decisions.add(spec);
						producedDecisions.add(col);
						decisionTypes.put(col, spec.dmnType());
					}
				} else if ("where".equals(firstWord)) {
					String pred = substituteLets(s.substring(firstWord.length()).trim(), letConstants);
					whereCounter++;
					String decName = whereCounter == 1 ? "AlertTriggered" : "AlertTriggered" + whereCounter;
					String feel = kqlExprToFeel(pred);
					Set<String> usedBkms = extractUsedBkms(pred, declaredBkms.keySet());
					Set<String> refs = extractReferencedIdentifiers(pred, producedDecisions, declaredInputs,
							declaredBkms.keySet());
					decisions.add(new DecisionSpec(decName, "boolean", refs, usedBkms, null, feel));
					producedDecisions.add(decName);
					decisionTypes.put(decName, "boolean");
				} else if ("project".equals(firstWord) || "project-keep".equals(firstWord)
						|| "project-away".equals(firstWord)) {
					// Informational projection — no decision logic lost
				} else {
					if (hitStateful) {
						upstreamLines.add("| " + s);
					} else {
						diagnostics.add(new ImportDiagnostic("WARNING", "KQL_IGNORED_STAGE", stage.line,
								"Stage '" + firstWord + "' was skipped during stateless decision lifting."));
					}
				}
			}
		}

		if (decisions.isEmpty()) {
			diagnostics.add(new ImportDiagnostic("ERROR", "KQL_NO_DECISIONS_FOUND", 1,
					"No stateless extend/case/iff/where decision rules were found in the KQL input."));
			return new ImportResult(false, modelName, "", String.join("\n", upstreamLines), declaredInputs, List.of(),
					diagnostics);
		}

		String dsl = renderDsl(modelName, declaredInputs, decisionTypes, declaredBkms.values(), decisions);
		List<String> decNames = decisions.stream().map(DecisionSpec::name).toList();
		return new ImportResult(true, modelName, dsl, String.join("\n", upstreamLines),
				Collections.unmodifiableMap(declaredInputs), decNames, Collections.unmodifiableList(diagnostics));
	}

	private record Statement(int startLine, String text) {
	}

	private record PipeStage(int line, String text) {
	}

	private record TableBranch(String condition, String resultFeel) {
	}

	private record DecisionTableSpec(List<String> inputCols, List<TableRow> rows, String defaultValue) {
	}

	private record TableRow(List<String> cells, String outputFeel) {
	}

	private record BkmSpec(String name, Map<String, String> params, String returnType, String feelBody) {
	}

	private record DecisionSpec(String name, String dmnType, Set<String> requires, Set<String> uses,
			DecisionTableSpec table, String feelExpression) {
	}

	private static DecisionSpec liftExpressionToDecision(String colName, String expr, Map<String, String> inputs,
			Set<String> producedDecisions, Map<String, BkmSpec> declaredBkms) {
		Set<String> bkmNames = declaredBkms.keySet();
		List<TableBranch> branches = new ArrayList<>();
		String defaultVal = tryExtractCaseOrIffChain(expr, branches);
		Set<String> usedBkms = extractUsedBkms(expr, bkmNames);
		if (defaultVal != null && !branches.isEmpty()) {
			String outType = inferOutputType(branches, defaultVal);
			DecisionTableSpec table = tryBuildDecisionTable(branches, defaultVal, inputs, producedDecisions);
			if (table != null) {
				Set<String> reqs = new LinkedHashSet<>(table.inputCols());
				return new DecisionSpec(colName, outType, reqs, usedBkms, table, null);
			}
			// Fallback to clean FEEL if/then/else chain
			StringBuilder feel = new StringBuilder();
			for (TableBranch b : branches) {
				feel.append("if ").append(kqlExprToFeel(b.condition())).append(" then ").append(b.resultFeel())
						.append(" else ");
			}
			feel.append(kqlLiteralToFeel(defaultVal));
			Set<String> refs = extractReferencedIdentifiers(expr, producedDecisions, inputs, bkmNames);
			return new DecisionSpec(colName, outType, refs, usedBkms, null, feel.toString());
		}

		String feel = kqlExprToFeel(expr);
		String outType = inferSingleExprType(feel, declaredBkms);
		Set<String> refs = extractReferencedIdentifiers(expr, producedDecisions, inputs, bkmNames);
		return new DecisionSpec(colName, outType, refs, usedBkms, null, feel);
	}

	private static String tryExtractCaseOrIffChain(String expr, List<TableBranch> branches) {
		String trimmed = unwrapOuterParens(expr.trim());
		String lower = trimmed.toLowerCase(Locale.ROOT);
		if (lower.startsWith("case(") && trimmed.endsWith(")")) {
			String inner = trimmed.substring(5, trimmed.length() - 1);
			List<String> args = splitTopLevel(inner, ',');
			if (args.size() >= 3 && args.size() % 2 == 1) {
				for (int i = 0; i < args.size() - 1; i += 2) {
					branches.add(new TableBranch(args.get(i).trim(), kqlLiteralToFeel(args.get(i + 1).trim())));
				}
				return args.getLast().trim();
			}
		}
		if ((lower.startsWith("iff(") || lower.startsWith("iif(")) && trimmed.endsWith(")")) {
			String inner = trimmed.substring(4, trimmed.length() - 1);
			List<String> args = splitTopLevel(inner, ',');
			if (args.size() == 3) {
				branches.add(new TableBranch(args.get(0).trim(), kqlLiteralToFeel(args.get(1).trim())));
				String elsePart = args.get(2).trim();
				String nestedDefault = tryExtractCaseOrIffChain(elsePart, branches);
				return nestedDefault != null ? nestedDefault : elsePart;
			}
		}
		return null;
	}

	private static DecisionTableSpec tryBuildDecisionTable(List<TableBranch> branches, String defaultVal,
			Map<String, String> inputs, Set<String> producedDecisions) {
		List<Map<String, String>> rowPredicates = new ArrayList<>();
		LinkedHashSet<String> cols = new LinkedHashSet<>();

		for (TableBranch b : branches) {
			String cond = unwrapOuterParens(b.condition().trim());
			if ("true".equalsIgnoreCase(cond)) {
				rowPredicates.add(Map.of());
				continue;
			}
			List<String> conjuncts = splitTopLevelKeyword(cond, "and");
			Map<String, String> cellMap = new LinkedHashMap<>();
			for (String c : conjuncts) {
				String clause = unwrapOuterParens(c.trim());
				ParsedCell parsed = parseColumnUnaryTest(clause, inputs, producedDecisions);
				if (parsed == null || cellMap.containsKey(parsed.column())) {
					return null; // Complex predicate -> fall back to FEEL if/then/else
				}
				cols.add(parsed.column());
				cellMap.put(parsed.column(), parsed.unaryTest());
			}
			rowPredicates.add(cellMap);
		}
		if (cols.isEmpty()) {
			return null;
		}
		List<String> colList = new ArrayList<>(cols);
		List<TableRow> rows = new ArrayList<>();
		for (int i = 0; i < branches.size(); i++) {
			Map<String, String> map = rowPredicates.get(i);
			List<String> cells = new ArrayList<>(colList.size());
			for (String col : colList) {
				cells.add(map.getOrDefault(col, "-"));
			}
			rows.add(new TableRow(cells, branches.get(i).resultFeel()));
		}
		String defFeel = kqlLiteralToFeel(defaultVal);
		return new DecisionTableSpec(colList, rows, "null".equals(defFeel) ? null : defFeel);
	}

	private record ParsedCell(String column, String unaryTest) {
	}

	private static ParsedCell parseColumnUnaryTest(String clause, Map<String, String> inputs,
			Set<String> producedDecisions) {
		Matcher inM = IN_PRED.matcher(clause);
		if (inM.matches()) {
			String col = inM.group(1);
			boolean negated = inM.group(2).startsWith("!");
			List<String> items = splitTopLevel(inM.group(3), ',');
			List<String> feelItems = items.stream().map(s -> kqlLiteralToFeel(s.trim())).toList();
			inferInputTypeFromLiteral(col, feelItems.isEmpty() ? "" : feelItems.getFirst(), inputs, producedDecisions);
			String joined = String.join(", ", feelItems);
			return new ParsedCell(col, negated ? "not(" + joined + ")" : joined);
		}
		Matcher betM = BETWEEN_PRED.matcher(clause);
		if (betM.matches()) {
			String col = betM.group(1);
			boolean negated = betM.group(2).startsWith("!");
			String lo = kqlLiteralToFeel(betM.group(3).trim());
			String hi = kqlLiteralToFeel(betM.group(4).trim());
			inferInputTypeFromLiteral(col, lo, inputs, producedDecisions);
			String range = "[" + lo + ".." + hi + "]";
			return new ParsedCell(col, negated ? "not(" + range + ")" : range);
		}
		Matcher cmpM = CMP_PRED.matcher(clause);
		if (cmpM.matches()) {
			String col = cmpM.group(1);
			String op = cmpM.group(2);
			String rhs = kqlLiteralToFeel(cmpM.group(3).trim());
			if (!isSimpleLiteral(rhs)) {
				return null;
			}
			inferInputTypeFromLiteral(col, rhs, inputs, producedDecisions);
			String test = switch (op) {
				case "==" -> rhs;
				case "!=" -> "not(" + rhs + ")";
				default -> op + " " + rhs;
			};
			return new ParsedCell(col, test);
		}
		return null;
	}

	private static void inferInputTypeFromLiteral(String col, String feelLiteral, Map<String, String> inputs,
			Set<String> producedDecisions) {
		if (producedDecisions.contains(col) || inputs.containsKey(col)) {
			return;
		}
		if (feelLiteral.startsWith("\"")) {
			inputs.put(col, "string");
		} else if ("true".equals(feelLiteral) || "false".equals(feelLiteral)) {
			inputs.put(col, "boolean");
		} else {
			inputs.put(col, "number");
		}
	}

	private static boolean isSimpleLiteral(String feel) {
		if (feel.startsWith("\"") && feel.endsWith("\"")) {
			return true;
		}
		if ("true".equals(feel) || "false".equals(feel) || "null".equals(feel)) {
			return true;
		}
		return feel.matches("-?\\d+(\\.\\d+)?");
	}

	private static String kqlLiteralToFeel(String expr) {
		String s = unwrapOuterParens(expr.trim());
		if (s.equalsIgnoreCase("tostring(dynamic(null))") || s.equalsIgnoreCase("todecimal(dynamic(null))")
				|| s.equalsIgnoreCase("tobool(dynamic(null))") || s.equalsIgnoreCase("dynamic(null)")
				|| s.equalsIgnoreCase("null")) {
			return "null";
		}
		Matcher decM = Pattern
				.compile("^(?:decimal|todecimal|toint|tolong|toreal)\\((.+)\\)$", Pattern.CASE_INSENSITIVE).matcher(s);
		if (decM.matches()) {
			return unwrapOuterParens(decM.group(1).trim());
		}
		if (s.startsWith("'") && s.endsWith("'") && s.length() >= 2) {
			return "\"" + s.substring(1, s.length() - 1).replace("\"", "\\\"") + "\"";
		}
		if (s.startsWith("\"") && s.endsWith("\"")) {
			return s;
		}
		if (s.matches("-?\\d+(\\.\\d+)?") || s.equals("true") || s.equals("false")) {
			return s;
		}
		return kqlExprToFeel(s);
	}

	private static String kqlExprToFeel(String kql) {
		String s = kql.trim();
		s = s.replaceAll("(?i)tostring\\(dynamic\\(null\\)\\)", "null");
		s = s.replaceAll("(?i)todecimal\\(dynamic\\(null\\)\\)", "null");
		s = s.replaceAll("(?i)tobool\\(dynamic\\(null\\)\\)", "null");
		s = s.replaceAll("(?i)dynamic\\(null\\)", "null");
		s = s.replaceAll("(?i)\\bdecimal\\(([^()]+)\\)", "$1");
		s = s.replaceAll("(?i)\\btodecimal\\(([^()]+)\\)", "$1");
		s = s.replaceAll("(?i)\\bisnull\\(([^()]+)\\)", "($1 = null)");
		s = s.replaceAll("(?i)\\bisnotnull\\(([^()]+)\\)", "($1 != null)");
		// Single-quoted KQL strings -> double-quoted FEEL strings
		s = convertSingleQuotedStrings(s);
		// in / !in
		s = rewriteInExpressions(s);
		// between
		s = rewriteBetweenExpressions(s);
		// == -> =
		s = s.replace("==", "=");
		return s;
	}

	private static String rewriteInExpressions(String s) {
		Pattern p = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s+(!?in~?)\\s*\\(([^)]*)\\)", Pattern.CASE_INSENSITIVE);
		Matcher m = p.matcher(s);
		StringBuilder sb = new StringBuilder();
		while (m.find()) {
			String col = m.group(1);
			boolean neg = m.group(2).startsWith("!");
			String list = m.group(3).trim();
			String repl = (neg ? "not(" : "") + "list contains([" + list + "], " + col + ")" + (neg ? ")" : "");
			m.appendReplacement(sb, Matcher.quoteReplacement(repl));
		}
		m.appendTail(sb);
		return sb.toString();
	}

	private static String rewriteBetweenExpressions(String s) {
		Pattern p = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s+(!?between)\\s*\\(\\s*(.+?)\\s*\\.\\.\\s*(.+?)\\s*\\)",
				Pattern.CASE_INSENSITIVE);
		Matcher m = p.matcher(s);
		StringBuilder sb = new StringBuilder();
		while (m.find()) {
			String col = m.group(1);
			boolean neg = m.group(2).startsWith("!");
			String lo = m.group(3).trim();
			String hi = m.group(4).trim();
			String inner = "(" + col + " >= " + lo + " and " + col + " <= " + hi + ")";
			String repl = neg ? "not(" + inner + ")" : inner;
			m.appendReplacement(sb, Matcher.quoteReplacement(repl));
		}
		m.appendTail(sb);
		return sb.toString();
	}

	private static String renderDsl(String modelName, Map<String, String> inputs, Map<String, String> decisionTypes,
			Collection<BkmSpec> bkms, List<DecisionSpec> decisions) {
		StringBuilder sb = new StringBuilder();
		sb.append("model ").append(modelName).append('\n');
		sb.append("namespace \"urn:finmsg:imported:kql:").append(modelName.toLowerCase(Locale.ROOT)).append("\"\n\n");

		for (var e : inputs.entrySet()) {
			sb.append("input ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
		}
		if (!inputs.isEmpty()) {
			sb.append('\n');
		}

		for (BkmSpec bkm : bkms) {
			sb.append("bkm ").append(bkm.name()).append('(');
			int idx = 0;
			for (var p : bkm.params().entrySet()) {
				if (idx++ > 0) {
					sb.append(", ");
				}
				sb.append(p.getKey()).append(": ").append(p.getValue());
			}
			sb.append("): ").append(bkm.returnType()).append("\n  = ").append(bkm.feelBody()).append("\n\n");
		}

		for (DecisionSpec dec : decisions) {
			sb.append("decision ").append(dec.name()).append(": ").append(dec.dmnType()).append('\n');
			if (!dec.requires().isEmpty()) {
				sb.append("  requires ").append(String.join(", ", dec.requires())).append('\n');
			}
			if (!dec.uses().isEmpty()) {
				sb.append("  uses ").append(String.join(", ", dec.uses())).append('\n');
			}
			if (dec.table() != null) {
				DecisionTableSpec t = dec.table();
				sb.append("  table first {\n");
				sb.append("    when ");
				for (int i = 0; i < t.inputCols().size(); i++) {
					if (i > 0) {
						sb.append(" | ");
					}
					String col = t.inputCols().get(i);
					String colType = inputs.getOrDefault(col, decisionTypes.getOrDefault(col, "number"));
					sb.append(col).append(": ").append(colType);
				}
				sb.append(" => result: ").append(dec.dmnType());
				if (t.defaultValue() != null) {
					sb.append(" default ").append(t.defaultValue());
				}
				sb.append('\n');
				for (TableRow row : t.rows()) {
					sb.append("    | ").append(String.join(" | ", row.cells())).append(" | => ")
							.append(row.outputFeel()).append('\n');
				}
				sb.append("  }\n\n");
			} else {
				sb.append("  = ").append(dec.feelExpression()).append("\n\n");
			}
		}
		return sb.toString();
	}

	private static Set<String> extractUsedBkms(String kqlExpr, Set<String> bkmNames) {
		if (bkmNames.isEmpty()) {
			return Set.of();
		}
		String withoutStrings = stripQuotedStrings(kqlExpr);
		Matcher m = IDENTIFIER.matcher(withoutStrings);
		Set<String> used = new LinkedHashSet<>();
		while (m.find()) {
			String id = m.group(1);
			if (bkmNames.contains(id)) {
				used.add(id);
			}
		}
		return used;
	}

	private static Set<String> extractReferencedIdentifiers(String kqlExpr, Set<String> producedDecisions,
			Map<String, String> inputs, Set<String> bkmNames) {
		String withoutStrings = stripQuotedStrings(kqlExpr);
		Matcher m = IDENTIFIER.matcher(withoutStrings);
		Set<String> refs = new LinkedHashSet<>();
		while (m.find()) {
			String id = m.group(1);
			if (KQL_KEYWORDS.contains(id.toLowerCase(Locale.ROOT)) || bkmNames.contains(id)) {
				continue;
			}
			refs.add(id);
			if (!producedDecisions.contains(id) && !inputs.containsKey(id)) {
				inputs.put(id, "number");
			}
		}
		return refs;
	}

	private static String inferOutputType(List<TableBranch> branches, String defaultVal) {
		for (TableBranch b : branches) {
			String r = b.resultFeel();
			if (r.startsWith("\"")) {
				return "string";
			}
			if ("true".equals(r) || "false".equals(r)) {
				return "boolean";
			}
			if (r.matches("-?\\d+(\\.\\d+)?")) {
				return "number";
			}
		}
		String d = kqlLiteralToFeel(defaultVal);
		if (d.startsWith("\"")) {
			return "string";
		}
		if ("true".equals(d) || "false".equals(d)) {
			return "boolean";
		}
		return "number";
	}

	private static String inferSingleExprType(String feel) {
		return inferSingleExprType(feel, Map.of());
	}

	private static String inferSingleExprType(String feel, Map<String, BkmSpec> declaredBkms) {
		String trimmed = feel.trim();
		int parenIdx = trimmed.indexOf('(');
		if (parenIdx > 0 && trimmed.endsWith(")")) {
			String callee = trimmed.substring(0, parenIdx).trim();
			BkmSpec bkm = declaredBkms.get(callee);
			if (bkm != null) {
				return bkm.returnType();
			}
		}
		if (feel.contains("=") || feel.contains("<") || feel.contains(">") || feel.contains(" and ")
				|| feel.contains(" or ") || feel.startsWith("not(") || feel.contains("list contains(")) {
			return "boolean";
		}
		if (feel.startsWith("\"")) {
			return "string";
		}
		return "number";
	}

	private static void parseColumnSchema(String schemaText, Map<String, String> inputs) {
		for (String part : splitTopLevel(schemaText, ',')) {
			String[] kv = part.trim().split(":");
			if (kv.length == 2) {
				String name = kv[0].trim();
				String kqlType = kv[1].trim().toLowerCase(Locale.ROOT);
				String dmnType = switch (kqlType) {
					case "string" -> "string";
					case "bool", "boolean" -> "boolean";
					case "datetime" -> "date and time";
					case "timespan" -> "days and time duration";
					default -> "number";
				};
				inputs.put(name, dmnType);
			}
		}
	}

	private static String substituteLets(String expr, Map<String, String> letConstants) {
		String out = expr;
		for (var e : letConstants.entrySet()) {
			out = out.replaceAll("\\b" + Pattern.quote(e.getKey()) + "\\b", Matcher.quoteReplacement(e.getValue()));
		}
		return out;
	}

	private static String sanitizeModelName(String name) {
		if (name == null || name.isBlank()) {
			return "ImportedKqlPolicy";
		}
		String cleaned = name.replaceAll("[^A-Za-z0-9_]", "");
		if (cleaned.isEmpty() || !Character.isLetter(cleaned.charAt(0))) {
			return "ImportedKqlPolicy";
		}
		return cleaned;
	}

	private static String firstToken(String s) {
		int i = 0;
		while (i < s.length() && !Character.isWhitespace(s.charAt(i))) {
			i++;
		}
		return s.substring(0, i);
	}

	private static String unwrapOuterParens(String s) {
		String cur = s;
		while (cur.startsWith("(") && cur.endsWith(")")) {
			int depth = 0;
			boolean wrapsWhole = true;
			for (int i = 0; i < cur.length() - 1; i++) {
				char c = cur.charAt(i);
				if (c == '(') {
					depth++;
				} else if (c == ')') {
					depth--;
					if (depth == 0) {
						wrapsWhole = false;
						break;
					}
				}
			}
			if (wrapsWhole) {
				cur = cur.substring(1, cur.length() - 1).trim();
			} else {
				break;
			}
		}
		return cur;
	}

	private static String stripLineComment(String line) {
		boolean inDouble = false;
		boolean inSingle = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (c == '"' && !inSingle) {
				inDouble = !inDouble;
			} else if (c == '\'' && !inDouble) {
				inSingle = !inSingle;
			} else if (!inDouble && !inSingle && c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '/') {
				return line.substring(0, i);
			}
		}
		return line;
	}

	private static String stripQuotedStrings(String s) {
		StringBuilder sb = new StringBuilder(s.length());
		boolean inDouble = false;
		boolean inSingle = false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '"' && !inSingle) {
				inDouble = !inDouble;
				sb.append(' ');
			} else if (c == '\'' && !inDouble) {
				inSingle = !inSingle;
				sb.append(' ');
			} else if (!inDouble && !inSingle) {
				sb.append(c);
			}
		}
		return sb.toString();
	}

	private static String convertSingleQuotedStrings(String s) {
		StringBuilder sb = new StringBuilder(s.length());
		boolean inDouble = false;
		boolean inSingle = false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '"' && !inSingle) {
				inDouble = !inDouble;
				sb.append(c);
			} else if (c == '\'' && !inDouble) {
				inSingle = !inSingle;
				sb.append('"');
			} else {
				sb.append(c);
			}
		}
		return sb.toString();
	}

	private static List<Statement> splitStatements(String text) {
		List<Statement> out = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		int depth = 0;
		boolean inDouble = false;
		boolean inSingle = false;
		int line = 1;
		int stmtStartLine = 1;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\n') {
				line++;
			}
			if (c == '"' && !inSingle) {
				inDouble = !inDouble;
			} else if (c == '\'' && !inDouble) {
				inSingle = !inSingle;
			} else if (!inDouble && !inSingle) {
				if (c == '(' || c == '[' || c == '{') {
					depth++;
				} else if (c == ')' || c == ']' || c == '}') {
					depth = Math.max(0, depth - 1);
				} else if (c == ';' && depth == 0) {
					out.add(new Statement(stmtStartLine, cur.toString()));
					cur.setLength(0);
					stmtStartLine = line;
					continue;
				}
			}
			if (cur.isEmpty() && !Character.isWhitespace(c)) {
				stmtStartLine = line;
			}
			cur.append(c);
		}
		if (!cur.toString().isBlank()) {
			out.add(new Statement(stmtStartLine, cur.toString()));
		}
		return out;
	}

	private static List<PipeStage> splitPipeStages(String text, int startLine) {
		List<PipeStage> out = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		int depth = 0;
		boolean inDouble = false;
		boolean inSingle = false;
		int line = startLine;
		int stageLine = startLine;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\n') {
				line++;
			}
			if (c == '"' && !inSingle) {
				inDouble = !inDouble;
			} else if (c == '\'' && !inDouble) {
				inSingle = !inSingle;
			} else if (!inDouble && !inSingle) {
				if (c == '(' || c == '[' || c == '{') {
					depth++;
				} else if (c == ')' || c == ']' || c == '}') {
					depth = Math.max(0, depth - 1);
				} else if (c == '|' && depth == 0) {
					out.add(new PipeStage(stageLine, cur.toString()));
					cur.setLength(0);
					stageLine = line;
					continue;
				}
			}
			cur.append(c);
		}
		if (!cur.toString().isBlank()) {
			out.add(new PipeStage(stageLine, cur.toString()));
		}
		return out;
	}

	private static List<String> splitTopLevel(String text, char sep) {
		List<String> out = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		int depth = 0;
		boolean inDouble = false;
		boolean inSingle = false;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '"' && !inSingle) {
				inDouble = !inDouble;
			} else if (c == '\'' && !inDouble) {
				inSingle = !inSingle;
			} else if (!inDouble && !inSingle) {
				if (c == '(' || c == '[' || c == '{') {
					depth++;
				} else if (c == ')' || c == ']' || c == '}') {
					depth = Math.max(0, depth - 1);
				} else if (c == sep && depth == 0) {
					out.add(cur.toString());
					cur.setLength(0);
					continue;
				}
			}
			cur.append(c);
		}
		if (!cur.toString().isBlank()) {
			out.add(cur.toString());
		}
		return out;
	}

	private static List<String> splitTopLevelKeyword(String text, String keyword) {
		List<String> out = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		int depth = 0;
		boolean inDouble = false;
		boolean inSingle = false;
		int kwLen = keyword.length();
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '"' && !inSingle) {
				inDouble = !inDouble;
			} else if (c == '\'' && !inDouble) {
				inSingle = !inSingle;
			} else if (!inDouble && !inSingle) {
				if (c == '(' || c == '[' || c == '{') {
					depth++;
				} else if (c == ')' || c == ']' || c == '}') {
					depth = Math.max(0, depth - 1);
				} else if (depth == 0 && i + kwLen <= text.length() && text.regionMatches(true, i, keyword, 0, kwLen)
						&& (i == 0 || Character.isWhitespace(text.charAt(i - 1)))
						&& (i + kwLen == text.length() || Character.isWhitespace(text.charAt(i + kwLen)))) {
					out.add(cur.toString());
					cur.setLength(0);
					i += kwLen - 1;
					continue;
				}
			}
			cur.append(c);
		}
		if (!cur.toString().isBlank()) {
			out.add(cur.toString());
		}
		return out;
	}
}
