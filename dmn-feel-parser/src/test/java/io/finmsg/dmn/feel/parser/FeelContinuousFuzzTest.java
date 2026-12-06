package io.finmsg.dmn.feel.parser;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Time-bounded, deterministically seeded grammar-guided FEEL fuzzer
 * ({@code FEEL-FUZZ-CI}).
 *
 * <p>
 * Configured via system properties:
 * <ul>
 * <li>{@code -Dfeel.fuzz.seed=<long|random>} (default {@code 14062026L})</li>
 * <li>{@code -Dfeel.fuzz.iterations=<int>} (default {@code 2000})</li>
 * <li>{@code -Dfeel.fuzz.maxMillis=<long>} (default {@code 15000L})</li>
 * </ul>
 * On any uncaught exception, prints the exact seed and reproduction command so
 * CI failures can be reproduced locally in seconds.
 */
class FeelContinuousFuzzTest {

	private static final long DEFAULT_SEED = 14062026L;
	private static final int DEFAULT_ITERATIONS = 2_000;
	private static final long DEFAULT_MAX_MILLIS = 15_000L;

	private static final String[] KEYWORDS_AND_OPS = {"if", "then", "else", "for", "in", "return", "some", "every",
			"satisfies", "and", "or", "not", "between", "instance", "of", "function", "external", "true", "false",
			"null", "+", "-", "*", "/", "**", "=", "!=", "<", "<=", ">", ">=", "(", ")", "[", "]", "{", "}", ":", ",",
			".", "..", "->", "@\"2026-12-06\"", "@\"P1Y2M\"", "@\"10:15:30Z\"", "123.45", "0",
			"\"hello \\\"world\\\"\"", "\"unicode_\u00e9_\uD83D\uDE80\"", "Applicant", "Score", "?", "!", "#", "$", "%",
			"^", "&", ";", "\\"};

	private static final String[] BINARY_OPS = {"+", "-", "*", "/", "**", "=", "!=", "<", "<=", ">", ">=", "and", "or"};

	private static final String[] UNARY_TEST_PREFIXES = {"", "< ", "<= ", "> ", ">= ", "not(", "[", "]", "(", ")", "-",
			"null"};

	private final FeelParserFacade parser = new FeelParserFacade();

	@Test
	void seededGrammarGuidedFuzzingExpressionsAndUnaryTestsNeverCrash() {
		long seed = resolveSeed();
		int maxIterations = Integer.getInteger("feel.fuzz.iterations", DEFAULT_ITERATIONS);
		long maxMillis = Long.getLong("feel.fuzz.maxMillis", DEFAULT_MAX_MILLIS);

		Random rng = new Random(seed);
		long deadlineNanos = System.nanoTime() + maxMillis * 1_000_000L;
		int executed = 0;

		for (int i = 0; i < maxIterations; i++) {
			if (i > 0 && (i & 63) == 0 && System.nanoTime() >= deadlineNanos) {
				break;
			}
			boolean unaryTestMode = (i % 3 == 0);
			String input = unaryTestMode ? generateUnaryTests(rng, 0) : generateExpression(rng, 0);
			try {
				FeelParseResult result = unaryTestMode ? parser.parseUnaryTests(input) : parser.parseExpression(input);
				assertThat(result).isNotNull();
				assertThat(result.diagnostics()).isNotNull();
			} catch (Throwable t) {
				throw new AssertionError("FEEL-FUZZ-CI crash at iteration=" + i + ", mode="
						+ (unaryTestMode ? "unaryTests" : "expression") + ", seed=" + seed
						+ "\nReproduce with: mvn -pl dmn-feel-parser -Dtest=FeelContinuousFuzzTest"
						+ " -Dfeel.fuzz.seed=" + seed + " -Dfeel.fuzz.iterations=" + (i + 1) + " test" + "\nInput: "
						+ input, t);
			}
			executed++;
		}
		assertThat(executed).isGreaterThan(0);
	}

	private static long resolveSeed() {
		String prop = System.getProperty("feel.fuzz.seed", String.valueOf(DEFAULT_SEED)).trim();
		if ("random".equalsIgnoreCase(prop)) {
			long seed = new Random().nextLong();
			System.out.println("FEEL-FUZZ-CI selected random seed: " + seed);
			return seed;
		}
		return Long.parseLong(prop);
	}

	private static String generateExpression(Random rng, int depth) {
		if (depth >= 4) {
			return randomAtom(rng);
		}
		int kind = rng.nextInt(10);
		return switch (kind) {
			case 0 -> randomAtom(rng);
			case 1 -> "(" + generateExpression(rng, depth + 1) + " " + BINARY_OPS[rng.nextInt(BINARY_OPS.length)] + " "
					+ generateExpression(rng, depth + 1) + ")";
			case 2 -> "if " + generateExpression(rng, depth + 1) + " then " + generateExpression(rng, depth + 1)
					+ " else " + generateExpression(rng, depth + 1);
			case 3 -> "for x in [" + generateExpression(rng, depth + 1) + ", " + generateExpression(rng, depth + 1)
					+ "] return " + generateExpression(rng, depth + 1);
			case 4 -> (rng.nextBoolean() ? "some" : "every") + " x in [" + generateExpression(rng, depth + 1)
					+ "] satisfies " + generateExpression(rng, depth + 1);
			case 5 -> "{ a: " + generateExpression(rng, depth + 1) + ", \"b c\": " + generateExpression(rng, depth + 1)
					+ " }";
			case 6 -> "[" + generateExpression(rng, depth + 1) + ".." + generateExpression(rng, depth + 1) + "]";
			case 7 -> "function(a, b) " + generateExpression(rng, depth + 1);
			case 8 -> generateExpression(rng, depth + 1) + " between " + generateExpression(rng, depth + 1) + " and "
					+ generateExpression(rng, depth + 1);
			default -> randomTokenSoup(rng, 1 + rng.nextInt(20));
		};
	}

	private static String generateUnaryTests(Random rng, int depth) {
		int parts = 1 + rng.nextInt(4);
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < parts; i++) {
			if (i > 0) {
				sb.append(", ");
			}
			String prefix = UNARY_TEST_PREFIXES[rng.nextInt(UNARY_TEST_PREFIXES.length)];
			if ("-".equals(prefix) || "null".equals(prefix)) {
				sb.append(prefix);
			} else if ("not(".equals(prefix)) {
				sb.append("not(").append(generateExpression(rng, depth + 2)).append(")");
			} else if ("[".equals(prefix) || "]".equals(prefix) || "(".equals(prefix)) {
				sb.append(prefix).append(randomAtom(rng)).append("..").append(randomAtom(rng))
						.append(rng.nextBoolean() ? "]" : ")");
			} else {
				sb.append(prefix).append(generateExpression(rng, depth + 2));
			}
		}
		return sb.toString();
	}

	private static String randomAtom(Random rng) {
		return switch (rng.nextInt(9)) {
			case 0 -> String.valueOf(rng.nextInt(10_000) - 5_000);
			case 1 -> rng.nextInt(100) + "." + rng.nextInt(10_000);
			case 2 -> rng.nextBoolean() ? "true" : "false";
			case 3 -> "null";
			case 4 -> "\"s" + rng.nextInt(100) + "\"";
			case 5 -> "x";
			case 6 -> "Applicant.Score";
			case 7 -> "@\"2026-12-06\"";
			default -> "string length(\"abc\")";
		};
	}

	private static String randomTokenSoup(Random rng, int length) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < length; i++) {
			if (i > 0) {
				sb.append(' ');
			}
			sb.append(KEYWORDS_AND_OPS[rng.nextInt(KEYWORDS_AND_OPS.length)]);
		}
		return sb.toString();
	}
}
