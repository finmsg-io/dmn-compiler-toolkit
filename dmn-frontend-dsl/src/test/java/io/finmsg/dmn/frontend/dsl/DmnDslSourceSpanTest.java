package io.finmsg.dmn.frontend.dsl;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class DmnDslSourceSpanTest {

	@Test
	void tracksExactSpansAndLspUtf16RangesAcrossNonBmpUnicode() {
		// 🚀 is U+1F680: 1 Unicode code point, 2 UTF-16 code units.
		String src = """
				model "Rocket 🚀 Model"
				namespace "urn:example:rocket"

				input "Label 🚀": string
				decision Out: string
				  requires "Label 🚀"
				  = "🚀" + "Label 🚀"
				""";
		var reader = new DmnDslReader();
		var result = reader.readWithSourceMap(src);
		var index = result.sourceMap().lineIndex();

		var input = result.ast().inputs().getFirst();
		assertEquals(4, input.span().startLine());
		assertEquals(1, input.span().startColumn());
		assertEquals("input \"Label 🚀\": string", src.substring(input.span().startOffset(), input.span().endOffset()));

		// On line 7: ` = "🚀" + "Label 🚀"`
		var feelMap = result.sourceMap().feelMap("drgElement[Out].logic.literalExpression").orElseThrow();
		int plusIndex = feelMap.normalizedFeel().indexOf('+');
		SourceSpan plusSpan = feelMap.mapFeelOffsetRange(index, plusIndex, plusIndex + 1);
		assertEquals(7, plusSpan.startLine());
		assertEquals("+", src.substring(plusSpan.startOffset(), plusSpan.endOffset()));

		SourceSpan.LspRange lsp = index.toLspRange(plusSpan);
		assertEquals(6, lsp.startLine()); // 0-based line 6 = 1-based line 7
		// Before '+' on line 7 is: ` = "🚀" ` -> 4 chars + '"' + 2 UTF-16 units for 🚀
		// + '"' + ' ' = 9 UTF-16 units
		assertEquals(9, lsp.startCharacter());
		assertEquals(10, lsp.endCharacter());
		// Code-point column is 1-based: 4 chars + '"' + 1 cp + '"' + ' ' = 8 code
		// points before '+' -> col 9
		assertEquals(9, plusSpan.startColumn());
	}

	@Test
	void mapsMultilineFeelExpressionBackToExactOriginalLines() {
		String src = """
				model Multiline
				namespace "urn:example:multiline"

				input Amount: number
				decision Score: number
				  requires Amount
				  = if Amount > 100
				    then Amount * 2
				    else Amount + 1
				""";
		var result = new DmnDslReader().readWithSourceMap(src);
		var feelMap = result.sourceMap().feelMap("drgElement[Score].logic.literalExpression").orElseThrow();
		assertEquals(3, feelMap.segments().size());

		int elseIdx = feelMap.normalizedFeel().indexOf("else");
		SourceSpan elseSpan = feelMap.mapFeelOffsetRange(result.sourceMap().lineIndex(), elseIdx, elseIdx + 4);
		assertEquals(9, elseSpan.startLine());
		assertEquals(5, elseSpan.startColumn());
		assertEquals("else", src.substring(elseSpan.startOffset(), elseSpan.endOffset()));
	}

	@Test
	void dslDiagnosticsCarryExactSourceSpans() {
		String src = """
				model BadRef
				namespace "urn:example:badref"

				decision Out: number
				  requires MissingInput
				  = 1
				""";
		DmnDslParseException ex = assertThrows(DmnDslParseException.class, () -> new DmnDslReader().read(src));
		DmnDslDiagnostic diag = ex.diagnostics().getFirst();
		assertEquals("DSL-UNKNOWN-REF", diag.code());
		assertEquals(5, diag.span().startLine());
		assertEquals(12, diag.span().startColumn());
		assertEquals("MissingInput", src.substring(diag.span().startOffset(), diag.span().endOffset()));
	}
}
