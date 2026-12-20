package io.finmsg.dmn.ir.sql;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToIntFunction;

/**
 * Shared SQL CTE optimization utilities ({@code SQL-OPT-01}) used by
 * {@code dmn-generator-sparksql} and {@code dmn-generator-flinksql}:
 *
 * <ul>
 * <li><strong>Common Subexpression Elimination (CSE):</strong> hoists repeated
 * pure parenthesized subexpressions (e.g., repeated decision-table input
 * calculations or shared arithmetic guards) into a single pre-stage CTE column
 * so Catalyst / Calcite evaluates them once per row instead of once per
 * rule.</li>
 * <li><strong>64 KB Janino Whole-Stage CodeGen Stage Splitting:</strong>
 * partitions large topological CTE layers into bounded stages so each generated
 * projection stays comfortably below the 64 KB JVM method bytecode ceiling and
 * remains JIT-compiled.</li>
 * </ul>
 */
public final class SqlCteOptimizer {

	/**
	 * Conservative per-CTE SQL character budget (~12 KB SQL ≈ well below Janino's
	 * 64 KB JVM bytecode method limit).
	 */
	public static final int DEFAULT_JANINO_STAGE_CHAR_BUDGET = 12_000;

	/** Minimum subexpression length eligible for CSE hoisting. */
	public static final int DEFAULT_MIN_CSE_LENGTH = 24;

	/** Minimum occurrence count required before hoisting a subexpression. */
	public static final int DEFAULT_MIN_CSE_OCCURRENCES = 2;

	/** Maximum CSE columns hoisted per stage to keep CTE width compact. */
	public static final int MAX_HOISTED_PER_STAGE = 24;

	public record CseResult(Map<String, String> hoistedColumns, Map<String, String> rewrittenExpressions) {
		public CseResult {
			hoistedColumns = Map.copyOf(Objects.requireNonNull(hoistedColumns, "hoistedColumns"));
			rewrittenExpressions = Map.copyOf(Objects.requireNonNull(rewrittenExpressions, "rewrittenExpressions"));
		}

		public boolean hasHoisted() {
			return !hoistedColumns.isEmpty();
		}
	}

	private SqlCteOptimizer() {
	}

	/**
	 * Extracts repeated pure parenthesized SQL subexpressions across
	 * {@code namedExpressions} and rewrites occurrences to backtick-quoted
	 * {@code `__dmn_cse_<stage>_<idx>`} references.
	 */
	public static CseResult extractCommonSubexpressions(Map<String, String> namedExpressions, int stageId) {
		return extractCommonSubexpressions(namedExpressions, stageId, DEFAULT_MIN_CSE_LENGTH,
				DEFAULT_MIN_CSE_OCCURRENCES);
	}

	public static CseResult extractCommonSubexpressions(Map<String, String> namedExpressions, int stageId,
			int minLength, int minOccurrences) {
		Objects.requireNonNull(namedExpressions, "namedExpressions");
		if (namedExpressions.isEmpty()) {
			return new CseResult(Map.of(), Map.of());
		}

		// Count balanced parenthesized candidate subexpressions across all expressions
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (String sql : namedExpressions.values()) {
			if (sql == null || sql.length() < minLength) {
				continue;
			}
			scanParenthesizedCandidates(sql, minLength, counts);
		}

		// Select highest-savings candidates first (longest * count), skipping trivial
		// or unsafe ones
		List<String> candidates = counts.entrySet().stream().filter(e -> e.getValue() >= minOccurrences)
				.filter(e -> isSafeCseCandidate(e.getKey()))
				.sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(e -> e.getKey().length() * e.getValue())
						.reversed().thenComparing(Map.Entry::getKey))
				.map(Map.Entry::getKey).toList();

		if (candidates.isEmpty()) {
			return new CseResult(Map.of(), namedExpressions);
		}

		Map<String, String> rewritten = new LinkedHashMap<>(namedExpressions);
		Map<String, String> hoisted = new LinkedHashMap<>();
		int cseIdx = 0;

		for (String candidate : candidates) {
			if (cseIdx >= MAX_HOISTED_PER_STAGE) {
				break;
			}
			int remainingHits = countNonOverlappingOutsideQuotes(rewritten.values(), candidate);
			if (remainingHits < minOccurrences) {
				continue;
			}
			String colName = "__dmn_cse_" + stageId + "_" + cseIdx++;
			String ref = "`" + colName + "`";
			hoisted.put(colName, candidate);
			for (var entry : rewritten.entrySet()) {
				entry.setValue(replaceOutsideQuotes(entry.getValue(), candidate, ref));
			}
		}

		return new CseResult(hoisted, rewritten);
	}

	/**
	 * Partitions a topological layer of decisions into consecutive bounded stages
	 * whose combined SQL character length stays within {@code maxCharsPerStage}
	 * (always placing at least one item per stage).
	 */
	public static <T> List<List<T>> partitionByCodegenBudget(List<T> layer, ToIntFunction<T> sqlLengthFn,
			int maxCharsPerStage) {
		Objects.requireNonNull(layer, "layer");
		Objects.requireNonNull(sqlLengthFn, "sqlLengthFn");
		if (maxCharsPerStage <= 0) {
			throw new IllegalArgumentException("maxCharsPerStage must be positive.");
		}
		if (layer.isEmpty()) {
			return List.of();
		}
		List<List<T>> stages = new ArrayList<>();
		List<T> current = new ArrayList<>();
		int currentChars = 0;
		for (T item : layer) {
			int len = Math.max(1, sqlLengthFn.applyAsInt(item));
			if (!current.isEmpty() && currentChars + len > maxCharsPerStage) {
				stages.add(List.copyOf(current));
				current = new ArrayList<>();
				currentChars = 0;
			}
			current.add(item);
			currentChars += len;
		}
		if (!current.isEmpty()) {
			stages.add(List.copyOf(current));
		}
		return List.copyOf(stages);
	}

	private static void scanParenthesizedCandidates(String sql, int minLength, Map<String, Integer> counts) {
		int n = sql.length();
		int[] stack = new int[Math.min(512, n)];
		int top = 0;
		int blockedScopeDepth = -1;
		boolean inSingle = false;
		boolean inBacktick = false;
		for (int i = 0; i < n; i++) {
			char c = sql.charAt(i);
			if (inSingle) {
				if (c == '\'') {
					if (i + 1 < n && sql.charAt(i + 1) == '\'') {
						i++;
					} else {
						inSingle = false;
					}
				}
				continue;
			}
			if (inBacktick) {
				if (c == '`') {
					inBacktick = false;
				}
				continue;
			}
			if (c == '\'') {
				inSingle = true;
			} else if (c == '`') {
				inBacktick = true;
			} else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '>') {
				// Inside a higher-order SQL lambda (e.g. TRANSFORM(arr, _for_0 -> ...)):
				// do not hoist anything from inside the lambda body, because it may reference
				// lambda-bound parameters that are not in scope in the outer CTE.
				if (blockedScopeDepth < 0 && top > 0) {
					blockedScopeDepth = top;
				}
				i++;
			} else if (c == '(') {
				boolean precededByIdent = i > 0 && isIdentChar(sql.charAt(i - 1));
				boolean precededByBlockedKeyword = isPrecededByBlockedKeyword(sql, i);
				boolean startsSubquery = startsWithSelectKeyword(sql, i + 1);
				if (startsSubquery && blockedScopeDepth < 0) {
					blockedScopeDepth = top + 1;
				}
				if (blockedScopeDepth < 0 && !precededByIdent && !precededByBlockedKeyword && top < stack.length) {
					stack[top++] = i;
				} else if (top < stack.length) {
					stack[top++] = -1;
				}
			} else if (c == ')') {
				if (top > 0) {
					int start = stack[--top];
					if (blockedScopeDepth >= 0 && top < blockedScopeDepth) {
						blockedScopeDepth = -1;
					} else if (blockedScopeDepth < 0 && start >= 0) {
						int len = i - start + 1;
						if (len >= minLength && len <= 512) {
							String sub = sql.substring(start, i + 1);
							counts.merge(sub, 1, Integer::sum);
						}
					}
				}
			}
		}
	}

	private static boolean isSafeCseCandidate(String expr) {
		// Reject expressions containing subqueries, lambdas, lambda-local identifiers,
		// top-level tuple commas, or non-deterministic calls.
		String upper = expr.toUpperCase(Locale.ROOT);
		if (upper.contains("SELECT ") || upper.contains(" FROM ") || upper.contains("UNNEST(") || upper.contains("->")
				|| upper.contains("CURRENT_TIMESTAMP") || upper.contains("CURRENT_DATE") || upper.contains("RAND(")
				|| upper.contains("LATERAL ") || upper.contains("__DMN_") || upper.contains("`_FOR_")
				|| upper.contains("`_SORT_") || upper.contains("`_FILT_") || upper.contains("`_QUANT_")
				|| upper.contains("`_ACC_")) {
			return false;
		}
		if (hasTopLevelComma(expr)) {
			return false;
		}
		// Never hoist potentially-throwing operations (division, modulo, log/sqrt,
		// element_at) out of a guard unless the candidate itself is a self-guarded CASE
		// expression.
		boolean selfGuardedCase = upper.startsWith("(CASE ") || upper.startsWith("(CASE\n");
		if (!selfGuardedCase && (upper.contains("/") || upper.contains(" MOD(") || upper.contains("ELEMENT_AT(")
				|| upper.contains("LN(") || upper.contains("LOG(") || upper.contains("SQRT("))) {
			return false;
		}
		// Must reference at least one column or operator (skip pure constant tuples)
		return expr.indexOf('`') >= 0;
	}

	private static boolean hasTopLevelComma(String expr) {
		int depth = 0;
		boolean inSingle = false;
		boolean inBacktick = false;
		int n = expr.length();
		for (int i = 0; i < n; i++) {
			char c = expr.charAt(i);
			if (inSingle) {
				if (c == '\'') {
					if (i + 1 < n && expr.charAt(i + 1) == '\'') {
						i++;
					} else {
						inSingle = false;
					}
				}
				continue;
			}
			if (inBacktick) {
				if (c == '`') {
					inBacktick = false;
				}
				continue;
			}
			if (c == '\'') {
				inSingle = true;
			} else if (c == '`') {
				inBacktick = true;
			} else if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
			} else if (c == ',' && depth == 1) {
				return true;
			}
		}
		return false;
	}

	private static boolean startsWithSelectKeyword(String sql, int fromIdx) {
		int n = sql.length();
		int i = fromIdx;
		while (i < n && Character.isWhitespace(sql.charAt(i))) {
			i++;
		}
		return i + 7 <= n && sql.regionMatches(true, i, "SELECT", 0, 6) && Character.isWhitespace(sql.charAt(i + 6));
	}

	private static boolean isPrecededByBlockedKeyword(String sql, int openParenIdx) {
		int end = openParenIdx - 1;
		while (end >= 0 && Character.isWhitespace(sql.charAt(end))) {
			end--;
		}
		if (end < 0 || !isIdentChar(sql.charAt(end))) {
			return false;
		}
		int start = end;
		while (start > 0 && isIdentChar(sql.charAt(start - 1))) {
			start--;
		}
		String kw = sql.substring(start, end + 1).toUpperCase(Locale.ROOT);
		return kw.equals("IN") || kw.equals("OVER") || kw.equals("AS") || kw.equals("VALUES") || kw.equals("EXISTS")
				|| kw.equals("UNNEST") || kw.equals("ARRAY") || kw.equals("STRUCT") || kw.equals("ROW")
				|| kw.equals("MAP") || kw.equals("CAST") || kw.equals("TRY_CAST");
	}

	private static int countNonOverlappingOutsideQuotes(Iterable<String> sqls, String target) {
		int total = 0;
		for (String sql : sqls) {
			if (sql == null) {
				continue;
			}
			total += countInSingleSql(sql, target);
		}
		return total;
	}

	private static int countInSingleSql(String sql, String target) {
		int count = 0;
		int n = sql.length();
		int tLen = target.length();
		boolean inSingle = false;
		boolean inBacktick = false;
		for (int i = 0; i <= n - tLen; i++) {
			char c = sql.charAt(i);
			if (inSingle) {
				if (c == '\'') {
					if (i + 1 < n && sql.charAt(i + 1) == '\'') {
						i++;
					} else {
						inSingle = false;
					}
				}
				continue;
			}
			if (inBacktick) {
				if (c == '`') {
					inBacktick = false;
				}
				continue;
			}
			if (c == '\'') {
				inSingle = true;
			} else if (c == '`') {
				inBacktick = true;
			} else if (c == target.charAt(0) && sql.regionMatches(i, target, 0, tLen)) {
				boolean precededByIdent = i > 0 && isIdentChar(sql.charAt(i - 1));
				if (!precededByIdent) {
					count++;
					i += tLen - 1;
				}
			}
		}
		return count;
	}

	private static String replaceOutsideQuotes(String sql, String target, String replacement) {
		if (sql == null || sql.length() < target.length()) {
			return sql;
		}
		StringBuilder sb = new StringBuilder(sql.length());
		int n = sql.length();
		int tLen = target.length();
		boolean inSingle = false;
		boolean inBacktick = false;
		int i = 0;
		while (i < n) {
			char c = sql.charAt(i);
			if (inSingle) {
				sb.append(c);
				if (c == '\'') {
					if (i + 1 < n && sql.charAt(i + 1) == '\'') {
						sb.append('\'');
						i += 2;
						continue;
					}
					inSingle = false;
				}
				i++;
				continue;
			}
			if (inBacktick) {
				sb.append(c);
				if (c == '`') {
					inBacktick = false;
				}
				i++;
				continue;
			}
			if (c == '\'') {
				inSingle = true;
				sb.append(c);
				i++;
			} else if (c == '`') {
				inBacktick = true;
				sb.append(c);
				i++;
			} else if (i <= n - tLen && c == target.charAt(0) && sql.regionMatches(i, target, 0, tLen)
					&& !(i > 0 && isIdentChar(sql.charAt(i - 1)))) {
				sb.append(replacement);
				i += tLen;
			} else {
				sb.append(c);
				i++;
			}
		}
		return sb.toString();
	}

	private static boolean isIdentChar(char c) {
		return Character.isLetterOrDigit(c) || c == '_' || c == '$';
	}
}
