package io.finmsg.dmn.frontend.dsl;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class DmnDslCommentFormatterTest {

	@Test
	void preservesAllCommentsAcrossAllConstructsWithStrictIdempotence() {
		String source = """
				// C01: file header comment
				/* C02: block header comment */
				model "Commented Policy" // C03: trailing model comment
				namespace "urn:example:commented" // C04: trailing namespace
				id "commented-policy" // C05: trailing id

				// C06: import leading
				import Rates from "rates.decision" namespace "urn:example:rates" // C07: import trailing

				// C08: record leading
				type tApplicant { // C09: record open trailing
				  // C10: field leading
				  Age: number constraint >= 0 // C11: field trailing
				  Score: number
				  // C12: record block-end comment
				}

				// C13: collection leading
				type tScores list<number> // C14: collection trailing

				// C15: alias leading
				type tScore = number constraint [0 .. 1000] // C16: alias trailing

				// C17: input leading
				input Applicant: tApplicant // C18: input trailing

				// C19: bkm leading
				bkm Double(x: number): number // C20: bkm header trailing
				  // C21: bkm body leading
				  = x * 2 // C22: bkm trailing

				// C23: table decision leading
				decision RiskTier: string
				  requires Applicant
				  // C24: before table
				  table first { // C25: table open trailing
				    // C26: before when header
				    when Applicant.Score: number | Applicant.Age: number => result: string default "HIGH" // C27: when trailing
				    // C28: before rule 1
				    | >= 700 | >= 21 | => "LOW" // C29: rule 1 trailing
				    // C30: between rules
				    | - | - | => "HIGH" // C31: rule 2 trailing
				    // C32: table block-end comment
				  }

				// C33: expr decision leading
				decision Approved: boolean
				  requires RiskTier
				  // C34: before expr
				  = RiskTier /* C35: inline feel block */ != "HIGH" // C36: expr trailing

				// C37: test leading
				test "Happy path" { // C38: test open trailing
				  // C39: before given
				  given Applicant = { Age: 30, Score: 750 } // C40: given trailing
				  // C41: before expect
				  expect Approved = true // C42: expect trailing
				  // C43: test block-end comment
				}

				// C44: EOF trailing line comment
				/* C45: EOF trailing block comment */
				""";

		DmnDslReader reader = new DmnDslReader();
		String first = reader.format(source);
		String second = reader.format(first);

		// Strict idempotence
		assertEquals(first, second, "Formatter must be strictly idempotent: format(format(x)) == format(x)");

		// Semantic equivalence
		assertEquals(reader.read(source), reader.read(first), "Formatted DSL must lower to identical DMN Definitions");

		// Zero comment loss & zero duplication for all 45 comments
		for (int i = 1; i <= 45; i++) {
			String marker = String.format("C%02d:", i);
			int firstIdx = first.indexOf(marker);
			assertTrue(firstIdx >= 0, "Lost comment " + marker + " in:\n" + first);
			assertEquals(firstIdx, first.lastIndexOf(marker), "Duplicated comment " + marker + " in:\n" + first);
		}
	}

	@Test
	void preservesCommentsWhenTopLevelSectionsAreReorderedCanonically() {
		String source = """
				model Reordered
				namespace "urn:example:reordered"

				// Input comment
				input X: number

				// Type comment
				type tBox {
				  Value: number
				}

				// Decision comment
				decision Out: number
				  requires X
				  = Double(X)

				// BKM comment
				bkm Double(n: number): number
				  = n * 2
				""";
		DmnDslReader reader = new DmnDslReader();
		String first = reader.format(source);
		String second = reader.format(first);
		assertEquals(first, second);
		assertEquals(reader.read(source), reader.read(first));
		for (String comment : List.of("// Input comment", "// Type comment", "// Decision comment", "// BKM comment")) {
			assertTrue(first.contains(comment), "Missing " + comment + " in:\n" + first);
		}
		// Type comment moves with type before input
		assertTrue(first.indexOf("// Type comment") < first.indexOf("type tBox"));
		assertTrue(first.indexOf("type tBox") < first.indexOf("// Input comment"));
		assertTrue(first.indexOf("// Input comment") < first.indexOf("input X"));
	}
}
