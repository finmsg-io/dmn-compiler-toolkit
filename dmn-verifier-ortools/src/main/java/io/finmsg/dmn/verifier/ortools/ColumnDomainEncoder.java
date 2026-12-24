package io.finmsg.dmn.verifier.ortools;

import io.finmsg.dmn.ir.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Exact coordinate-compression domain encoder for DMN decision-table input
 * columns (ADR-0030).
 *
 * <p>
 * Partitions each {@code NUMBER}, {@code BOOLEAN}, or {@code STRING} input
 * column into finite, mathematically exact atomic equivalence classes ("cells")
 * so CP-SAT proofs have zero discretization or overflow error.
 */
final class ColumnDomainEncoder {

	static final String OTHER_STRING_WITNESS = "__OTHER__";

	sealed interface Cell permits NumericPoint, NumericOpenInterval, BooleanCell, StringCell, OtherStringCell {
		Object witnessValue();
	}

	record NumericPoint(BigDecimal value) implements Cell {
		@Override
		public Object witnessValue() {
			return value;
		}
	}

	record NumericOpenInterval(BigDecimal lower, BigDecimal upper) implements Cell {
		@Override
		public Object witnessValue() {
			if (lower == null && upper == null) {
				return BigDecimal.ZERO;
			}
			if (lower == null) {
				return upper.subtract(BigDecimal.ONE);
			}
			if (upper == null) {
				return lower.add(BigDecimal.ONE);
			}
			// Exact midpoint between lower and upper (adds at most 1 decimal digit)
			BigDecimal sum = lower.add(upper);
			int scale = Math.max(lower.scale(), upper.scale()) + 1;
			return sum.divide(BigDecimal.TWO, scale, RoundingMode.HALF_UP).stripTrailingZeros();
		}
	}

	record BooleanCell(boolean value) implements Cell {
		@Override
		public Object witnessValue() {
			return value;
		}
	}

	record StringCell(String value) implements Cell {
		@Override
		public Object witnessValue() {
			return value;
		}
	}

	record OtherStringCell() implements Cell {
		@Override
		public Object witnessValue() {
			return OTHER_STRING_WITNESS;
		}
	}

	record EncodedColumn(String name, RuntimeTypeKind kind, List<Cell> allCells, long[] allowedCellIndices) {
	}

	record EncodingResult(EncodedColumn column, String unsupportedReason) {
		boolean isSupported() {
			return unsupportedReason == null;
		}
	}

	private ColumnDomainEncoder() {
	}

	static EncodingResult encodeColumn(String name, RuntimeDecisionTableInput input, List<RuntimeUnaryTests> colTests) {
		RuntimeTypeKind kind = input.type().kind();
		if (kind != RuntimeTypeKind.NUMBER && kind != RuntimeTypeKind.BOOLEAN && kind != RuntimeTypeKind.STRING) {
			return new EncodingResult(null,
					"Input column '" + name + "' has unsupported type for CP-SAT verification: " + kind);
		}

		// Validate all unary tests in this column (and allowedValues if present)
		List<RuntimeUnaryTests> allTests = new ArrayList<>(colTests);
		input.allowedValues().ifPresent(allTests::add);
		for (RuntimeUnaryTests ut : allTests) {
			String err = validateUnaryTests(name, kind, ut);
			if (err != null) {
				return new EncodingResult(null, err);
			}
		}

		List<Cell> cells = switch (kind) {
			case NUMBER -> buildNumericCells(allTests);
			case BOOLEAN -> List.of(new BooleanCell(false), new BooleanCell(true));
			case STRING -> buildStringCells(allTests);
			default -> throw new IllegalStateException();
		};

		long[] allowed;
		if (input.allowedValues().isPresent()) {
			allowed = matchingCells(cells, input.allowedValues().get());
		} else {
			allowed = new long[cells.size()];
			for (int i = 0; i < cells.size(); i++) {
				allowed[i] = i;
			}
		}

		return new EncodingResult(new EncodedColumn(name, kind, cells, allowed), null);
	}

	static long[] matchingCells(List<Cell> cells, RuntimeUnaryTests tests) {
		if (tests.wildcard()) {
			long[] all = new long[cells.size()];
			for (int i = 0; i < cells.size(); i++) {
				all[i] = i;
			}
			return all;
		}
		List<Integer> matched = new ArrayList<>();
		for (int i = 0; i < cells.size(); i++) {
			if (matchesUnaryTests(cells.get(i), tests)) {
				matched.add(i);
			}
		}
		long[] res = new long[matched.size()];
		for (int i = 0; i < matched.size(); i++) {
			res[i] = matched.get(i);
		}
		return res;
	}

	private static String validateUnaryTests(String colName, RuntimeTypeKind kind, RuntimeUnaryTests tests) {
		if (tests.wildcard()) {
			return null;
		}
		for (RuntimeUnaryTest ut : tests.tests()) {
			if (ut instanceof RuntimeComparisonUnaryTest cmp) {
				if (!isSupportedConstant(cmp.endpoint(), kind)) {
					return "Input column '" + colName + "' contains non-constant comparison unary test";
				}
			} else if (ut instanceof RuntimeRangeUnaryTest rt) {
				if (kind != RuntimeTypeKind.NUMBER) {
					return "Input column '" + colName + "' uses range unary test on non-numeric type " + kind;
				}
				RuntimeRangeExpression r = rt.range();
				if (r.lower().isPresent() && extractNumber(r.lower().get()).isEmpty()) {
					return "Input column '" + colName + "' contains non-constant range lower bound";
				}
				if (r.upper().isPresent() && extractNumber(r.upper().get()).isEmpty()) {
					return "Input column '" + colName + "' contains non-constant range upper bound";
				}
			} else if (ut instanceof RuntimeExpressionUnaryTest et) {
				if (!isSupportedConstant(et.expression(), kind)) {
					return "Input column '" + colName + "' contains non-constant expression unary test";
				}
			} else {
				return "Input column '" + colName + "' contains unsupported unary test: "
						+ ut.getClass().getSimpleName();
			}
		}
		return null;
	}

	private static List<Cell> buildNumericCells(List<RuntimeUnaryTests> allTests) {
		TreeSet<BigDecimal> breakpoints = new TreeSet<>(BigDecimal::compareTo);
		for (RuntimeUnaryTests uts : allTests) {
			if (uts.wildcard()) {
				continue;
			}
			for (RuntimeUnaryTest ut : uts.tests()) {
				if (ut instanceof RuntimeComparisonUnaryTest cmp) {
					extractNumber(cmp.endpoint()).ifPresent(breakpoints::add);
				} else if (ut instanceof RuntimeRangeUnaryTest rt) {
					rt.range().lower().flatMap(ColumnDomainEncoder::extractNumber).ifPresent(breakpoints::add);
					rt.range().upper().flatMap(ColumnDomainEncoder::extractNumber).ifPresent(breakpoints::add);
				} else if (ut instanceof RuntimeExpressionUnaryTest et) {
					extractNumber(et.expression()).ifPresent(breakpoints::add);
				}
			}
		}
		if (breakpoints.isEmpty()) {
			return List.of(new NumericOpenInterval(null, null));
		}
		List<BigDecimal> sorted = new ArrayList<>(breakpoints);
		List<Cell> cells = new ArrayList<>(2 * sorted.size() + 1);
		cells.add(new NumericOpenInterval(null, sorted.get(0)));
		for (int i = 0; i < sorted.size(); i++) {
			cells.add(new NumericPoint(sorted.get(i)));
			BigDecimal next = (i + 1 < sorted.size()) ? sorted.get(i + 1) : null;
			cells.add(new NumericOpenInterval(sorted.get(i), next));
		}
		return cells;
	}

	private static List<Cell> buildStringCells(List<RuntimeUnaryTests> allTests) {
		Set<String> values = new LinkedHashSet<>();
		for (RuntimeUnaryTests uts : allTests) {
			if (uts.wildcard()) {
				continue;
			}
			for (RuntimeUnaryTest ut : uts.tests()) {
				if (ut instanceof RuntimeComparisonUnaryTest cmp) {
					extractString(cmp.endpoint()).ifPresent(values::add);
				} else if (ut instanceof RuntimeExpressionUnaryTest et) {
					extractString(et.expression()).ifPresent(values::add);
				}
			}
		}
		List<Cell> cells = new ArrayList<>(values.size() + 1);
		for (String v : values) {
			cells.add(new StringCell(v));
		}
		cells.add(new OtherStringCell());
		return cells;
	}

	private static boolean matchesUnaryTests(Cell cell, RuntimeUnaryTests tests) {
		if (tests.wildcard()) {
			return true;
		}
		boolean any = false;
		for (RuntimeUnaryTest ut : tests.tests()) {
			if (matchesSingle(cell, ut)) {
				any = true;
				break;
			}
		}
		return tests.negated() ? !any : any;
	}

	private static boolean matchesSingle(Cell cell, RuntimeUnaryTest ut) {
		if (cell instanceof NumericPoint pt) {
			return matchesNumber(pt.value(), ut);
		}
		if (cell instanceof NumericOpenInterval iv) {
			return matchesOpenInterval(iv, ut);
		}
		if (cell instanceof BooleanCell bc) {
			return matchesBoolean(bc.value(), ut);
		}
		if (cell instanceof StringCell sc) {
			return matchesString(sc.value(), false, ut);
		}
		if (cell instanceof OtherStringCell) {
			return matchesString(OTHER_STRING_WITNESS, true, ut);
		}
		return false;
	}

	private static boolean matchesNumber(BigDecimal x, RuntimeUnaryTest ut) {
		if (ut instanceof RuntimeComparisonUnaryTest cmp) {
			BigDecimal ep = extractNumber(cmp.endpoint()).orElseThrow();
			int c = x.compareTo(ep);
			return switch (cmp.operator()) {
				case EQUAL -> c == 0;
				case NOT_EQUAL -> c != 0;
				case LESS -> c < 0;
				case LESS_EQUAL -> c <= 0;
				case GREATER -> c > 0;
				case GREATER_EQUAL -> c >= 0;
			};
		}
		if (ut instanceof RuntimeRangeUnaryTest rt) {
			RuntimeRangeExpression r = rt.range();
			if (r.lower().isPresent()) {
				BigDecimal lo = extractNumber(r.lower().get()).orElseThrow();
				int c = x.compareTo(lo);
				if (r.lowerBoundary() == RuntimeRangeBoundary.CLOSED ? c < 0 : c <= 0) {
					return false;
				}
			}
			if (r.upper().isPresent()) {
				BigDecimal hi = extractNumber(r.upper().get()).orElseThrow();
				int c = x.compareTo(hi);
				if (r.upperBoundary() == RuntimeRangeBoundary.CLOSED ? c > 0 : c >= 0) {
					return false;
				}
			}
			return true;
		}
		if (ut instanceof RuntimeExpressionUnaryTest et) {
			BigDecimal ep = extractNumber(et.expression()).orElseThrow();
			return x.compareTo(ep) == 0;
		}
		return false;
	}

	private static boolean matchesOpenInterval(NumericOpenInterval iv, RuntimeUnaryTest ut) {
		// Because every endpoint in ut is a breakpoint, an open interval (lower, upper)
		// either lies completely inside or completely outside ut; testing its
		// representative interior point is exact!
		BigDecimal rep = (BigDecimal) iv.witnessValue();
		return matchesNumber(rep, ut);
	}

	private static boolean matchesBoolean(boolean b, RuntimeUnaryTest ut) {
		if (ut instanceof RuntimeComparisonUnaryTest cmp) {
			boolean ep = extractBoolean(cmp.endpoint()).orElseThrow();
			return switch (cmp.operator()) {
				case EQUAL -> b == ep;
				case NOT_EQUAL -> b != ep;
				default -> false;
			};
		}
		if (ut instanceof RuntimeExpressionUnaryTest et) {
			boolean ep = extractBoolean(et.expression()).orElseThrow();
			return b == ep;
		}
		return false;
	}

	private static boolean matchesString(String s, boolean isOther, RuntimeUnaryTest ut) {
		if (ut instanceof RuntimeComparisonUnaryTest cmp) {
			String ep = extractString(cmp.endpoint()).orElseThrow();
			boolean eq = !isOther && s.equals(ep);
			return switch (cmp.operator()) {
				case EQUAL -> eq;
				case NOT_EQUAL -> !eq;
				default -> false;
			};
		}
		if (ut instanceof RuntimeExpressionUnaryTest et) {
			String ep = extractString(et.expression()).orElseThrow();
			return !isOther && s.equals(ep);
		}
		return false;
	}

	private static boolean isSupportedConstant(RuntimeExpression expr, RuntimeTypeKind kind) {
		return switch (kind) {
			case NUMBER -> extractNumber(expr).isPresent();
			case BOOLEAN -> extractBoolean(expr).isPresent();
			case STRING -> extractString(expr).isPresent();
			default -> false;
		};
	}

	private static Optional<BigDecimal> extractNumber(RuntimeExpression expr) {
		if (expr instanceof RuntimeConstant c && c.kind() == RuntimeConstantKind.NUMBER) {
			try {
				return Optional.of(new BigDecimal(c.value()));
			} catch (NumberFormatException ex) {
				return Optional.empty();
			}
		}
		if (expr instanceof RuntimeUnaryExpression u && u.operator() == RuntimeUnaryOperator.NEGATE) {
			return extractNumber(u.operand()).map(BigDecimal::negate);
		}
		return Optional.empty();
	}

	private static Optional<Boolean> extractBoolean(RuntimeExpression expr) {
		if (expr instanceof RuntimeConstant c && c.kind() == RuntimeConstantKind.BOOLEAN) {
			return Optional.of(Boolean.parseBoolean(c.value()));
		}
		return Optional.empty();
	}

	private static Optional<String> extractString(RuntimeExpression expr) {
		if (expr instanceof RuntimeConstant c && c.kind() == RuntimeConstantKind.STRING) {
			return Optional.of(c.value());
		}
		return Optional.empty();
	}
}
