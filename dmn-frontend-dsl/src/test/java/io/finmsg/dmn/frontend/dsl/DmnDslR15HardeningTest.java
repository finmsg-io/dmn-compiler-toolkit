package io.finmsg.dmn.frontend.dsl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.finmsg.dmn.model.BuiltinType;
import io.finmsg.dmn.model.Definitions;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class DmnDslR15HardeningTest {

	private final DmnDslReader reader = new DmnDslReader();

	@Test
	void supportsFeelQuestionMarkUnaryTestsInTablesAndConstraints() {
		String src = """
				model UnaryTestModel
				namespace "urn:test:unary"

				type EuCode = string constraint starts with(?, "EU")
				input Code: EuCode

				decision Status: string
				  requires Code
				  table unique {
				    when Code: string => string
				    | string length(?) > 3 | => "LONG"
				    | - | => "SHORT"
				  }
				""";
		DslModel parsed = reader.parse(src);
		assertThat(parsed.types()).hasSize(1);
		assertThat(parsed.types().getFirst().constraint()).contains("starts with(?, \"EU\")");
		assertThat(parsed.decisions().getFirst().table()).isPresent();
		assertThat(parsed.decisions().getFirst().table().get().rules().getFirst().inputEntries().getFirst())
				.isEqualTo("string length(?) > 3");
		String formatted = reader.format(src);
		assertThat(reader.format(formatted)).isEqualTo(formatted);
	}

	@Test
	void stripsUtf8BomAndSupportsUnicodeIdentifiers() {
		String src = "\uFEFFmodel PrämienModell\nnamespace \"urn:test:unicode\"\n\ninput Prämie: number\ndecision Gesamt: number\n  requires Prämie\n  = Prämie * 1.19\n";
		byte[] bytes = src.getBytes(StandardCharsets.UTF_8);
		assertThat(DmnDslReader.isDslSource("memory:/model", bytes)).isTrue();
		DslModel parsed = reader.parse(src);
		assertThat(parsed.name()).isEqualTo("PrämienModell");
		assertThat(parsed.inputs().getFirst().name()).isEqualTo("Prämie");
	}

	@Test
	void formatsQuotedTableOutputColumnNameIdempotently() {
		String src = """
				model QuotedOut
				namespace "urn:test:quoted"

				input Score: number
				decision Tier: string
				  requires Score
				  table first {
				    when Score: number => "Risk Tier": string
				    | >= 700 | => "LOW"
				    | - | => "HIGH"
				  }
				""";
		String formatted = reader.format(src);
		assertThat(formatted).contains("\"Risk Tier\": string");
		assertThat(reader.format(formatted)).isEqualTo(formatted);
	}

	@Test
	void lowersBuiltinRangeAndRejectsUnknownImportAlias() {
		String validRange = """
				model RangeModel
				namespace "urn:test:range"

				input Window: range
				decision Out: range
				  requires Window
				  = Window
				""";
		Definitions defs = reader.read(validRange);
		assertThat(defs.getDrgElements(0).getInputData().getVariable().getType().getBuiltin())
				.isEqualTo(BuiltinType.BUILTIN_TYPE_RANGE);

		String unknownImport = """
				model BadImport
				namespace "urn:test:bad"

				input X: UnknownAlias.Foo
				decision Out: number
				  requires X
				  = 1
				""";
		assertThatThrownBy(() -> reader.read(unknownImport)).isInstanceOf(DmnDslParseException.class)
				.hasMessageContaining("DSL-UNKNOWN-IMPORT");
	}
}
