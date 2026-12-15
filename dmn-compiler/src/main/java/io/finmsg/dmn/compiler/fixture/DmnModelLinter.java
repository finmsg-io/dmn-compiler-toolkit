package io.finmsg.dmn.compiler.fixture;

import java.util.*;

/**
 * Decision model linter ({@code dmnc lint}, {@code R16-22}) that explicitly
 * separates <strong>proven</strong> structural findings
 * ({@link Category#PROVEN}) from <strong>heuristic</strong> authoring
 * recommendations ({@link Category#HEURISTIC}).
 */
public final class DmnModelLinter {

	public enum Category {
		PROVEN, HEURISTIC
	}

	public record LintFinding(String code, Category category, int line1, String decisionName, String message,
			String suggestion) {
	}

	public record LintReport(boolean cleanOfProvenFindings, int provenCount, int heuristicCount,
			List<LintFinding> findings) {
	}

	private DmnModelLinter() {
	}

	public static LintReport lintDsl(String dslText) {
		Objects.requireNonNull(dslText, "dslText");
		List<LintFinding> findings = new ArrayList<>();
		String[] lines = dslText.split("\\r?\\n", -1);

		String currentDecision = null;
		String currentHitPolicy = null;
		boolean inTable = false;
		boolean hasDefault = false;
		boolean hasCatchAll = false;
		int catchAllLine = -1;
		int testCount = 0;
		Map<String, Integer> seenPredicates = new LinkedHashMap<>();

		for (int i = 0; i < lines.length; i++) {
			String trimmed = lines[i].trim();
			int line1 = i + 1;

			if (trimmed.startsWith("test ")) {
				testCount++;
			}
			if (trimmed.startsWith("decision ")) {
				flushTableHeuristics(findings, currentDecision, inTable, hasDefault, hasCatchAll, line1);
				String rest = trimmed.substring("decision ".length()).trim();
				int colon = rest.indexOf(':');
				currentDecision = (colon > 0 ? rest.substring(0, colon) : rest.split("\\s+")[0]).trim();
				inTable = false;
				currentHitPolicy = null;
				hasDefault = false;
				hasCatchAll = false;
				catchAllLine = -1;
				seenPredicates.clear();
			} else if (currentDecision != null && trimmed.startsWith("table ")) {
				inTable = true;
				String hpPart = trimmed.substring("table ".length()).replace("{", "").trim().toLowerCase(Locale.ROOT);
				currentHitPolicy = hpPart;
				hasDefault = false;
				hasCatchAll = false;
				catchAllLine = -1;
				seenPredicates.clear();
			} else if (inTable && trimmed.startsWith("when ")) {
				if (trimmed.contains(" default ")) {
					hasDefault = true;
				}
			} else if (inTable && trimmed.startsWith("}")) {
				flushTableHeuristics(findings, currentDecision, true, hasDefault, hasCatchAll, line1);
				inTable = false;
			} else if (inTable && trimmed.startsWith("|")) {
				int arrow = trimmed.indexOf("=>");
				String predKey = (arrow > 0 ? trimmed.substring(0, arrow) : trimmed).replaceAll("\\s+", " ").trim();
				Integer prevLine = seenPredicates.putIfAbsent(predKey, line1);
				if (prevLine != null) {
					findings.add(new LintFinding("LINT_DUPLICATE_PREDICATE", Category.PROVEN, line1, currentDecision,
							"Duplicate rule predicate in decision '" + currentDecision + "' (identical to line "
									+ prevLine + ").",
							"Remove or narrow the duplicate rule row."));
				}
				if (catchAllLine > 0 && "first".equals(currentHitPolicy)) {
					findings.add(new LintFinding("LINT_SHADOWED_BY_CATCHALL", Category.PROVEN, line1, currentDecision,
							"Rule on line " + line1 + " is shadowed by catch-all row on line " + catchAllLine
									+ " under FIRST hit policy.",
							"Move the catch-all row to the bottom of the table."));
				}
				if (isCatchAllPredicate(predKey)) {
					hasCatchAll = true;
					if (catchAllLine < 0) {
						catchAllLine = line1;
					}
				}
			}
		}

		if (testCount == 0) {
			findings.add(new LintFinding("LINT_UNTESTED_MODEL", Category.HEURISTIC, 1, "<model>",
					"Model contains no inline test blocks.",
					"Add inline 'test \"...\" { given ... expect ... }' blocks or run 'dmnc synthesize'."));
		}

		int proven = (int) findings.stream().filter(f -> f.category() == Category.PROVEN).count();
		int heuristic = findings.size() - proven;
		return new LintReport(proven == 0, proven, heuristic, List.copyOf(findings));
	}

	private static void flushTableHeuristics(List<LintFinding> findings, String decision, boolean inTable,
			boolean hasDefault, boolean hasCatchAll, int line1) {
		if (inTable && decision != null && !hasDefault && !hasCatchAll) {
			findings.add(new LintFinding("LINT_NO_DEFAULT_WITHOUT_CATCHALL", Category.HEURISTIC, line1, decision,
					"Decision table '" + decision + "' has neither a default output nor a catch-all '-' row.",
					"Add a 'default <value>' clause or a fallback catch-all row if null outputs are unintended."));
		}
	}

	private static boolean isCatchAllPredicate(String predKey) {
		String[] cells = predKey.split("\\|");
		int nonEmpty = 0;
		for (String cell : cells) {
			String c = cell.trim();
			if (c.isEmpty()) {
				continue;
			}
			nonEmpty++;
			if (!"-".equals(c)) {
				return false;
			}
		}
		return nonEmpty > 0;
	}
}
