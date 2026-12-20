package io.finmsg.dmn.generator.kql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.finmsg.dmn.ir.RuntimeConstant;
import io.finmsg.dmn.ir.RuntimeConstantKind;
import io.finmsg.dmn.ir.RuntimeType;
import io.finmsg.dmn.ir.RuntimeTypeKind;
import org.junit.jupiter.api.Test;

class KqlTypeMapperTest {

	private static RuntimeType type(RuntimeTypeKind kind) {
		return RuntimeType.scalar(kind);
	}

	@Test
	void mapsAllFeelTypesAndNullLiterals() {
		assertThat(KqlTypeMapper.toKqlType(type(RuntimeTypeKind.NUMBER))).isEqualTo("decimal");
		assertThat(KqlTypeMapper.toKqlType(type(RuntimeTypeKind.STRING))).isEqualTo("string");
		assertThat(KqlTypeMapper.toKqlType(type(RuntimeTypeKind.BOOLEAN))).isEqualTo("bool");
		assertThat(KqlTypeMapper.toKqlType(type(RuntimeTypeKind.DATE))).isEqualTo("datetime");
		assertThat(KqlTypeMapper.toKqlType(type(RuntimeTypeKind.DATE_TIME))).isEqualTo("datetime");
		assertThat(KqlTypeMapper.toKqlType(type(RuntimeTypeKind.DAYS_TIME_DURATION))).isEqualTo("timespan");
		assertThat(KqlTypeMapper.toKqlType(type(RuntimeTypeKind.CONTEXT))).isEqualTo("dynamic");
		assertThat(KqlTypeMapper.toKqlType(type(RuntimeTypeKind.LIST))).isEqualTo("dynamic");
		assertThat(KqlTypeMapper.toKqlType(null)).isEqualTo("dynamic");

		assertThat(KqlTypeMapper.nullLiteral(type(RuntimeTypeKind.NUMBER))).isEqualTo("decimal(null)");
		assertThat(KqlTypeMapper.nullLiteral(type(RuntimeTypeKind.BOOLEAN))).isEqualTo("bool(null)");
		assertThat(KqlTypeMapper.nullLiteral(type(RuntimeTypeKind.DATE))).isEqualTo("datetime(null)");
		assertThat(KqlTypeMapper.nullLiteral(type(RuntimeTypeKind.DAYS_TIME_DURATION))).isEqualTo("timespan(null)");
		assertThat(KqlTypeMapper.nullLiteral(type(RuntimeTypeKind.STRING))).isEqualTo("tostring(dynamic(null))");
		assertThat(KqlTypeMapper.nullLiteral(type(RuntimeTypeKind.CONTEXT))).isEqualTo("dynamic(null)");
	}

	@Test
	void quotesReservedWordsAndSpacedIdentifiers() {
		assertThat(KqlTypeMapper.quoteIdentifier("RiskScore")).isEqualTo("RiskScore");
		assertThat(KqlTypeMapper.quoteIdentifier("Risk Score")).isEqualTo("['Risk Score']");
		assertThat(KqlTypeMapper.quoteIdentifier("case")).isEqualTo("['case']");
		assertThat(KqlTypeMapper.quoteIdentifier("O'Brien")).isEqualTo("['O\\'Brien']");
		assertThatThrownBy(() -> KqlTypeMapper.quoteIdentifier(" ")).isInstanceOf(IllegalArgumentException.class);

		assertThat(KqlTypeMapper.sanitizeFunctionName("Loan Approval 1.6")).isEqualTo("Loan_Approval_1_6");
		assertThat(KqlTypeMapper.sanitizeFunctionName("123model")).isEqualTo("Dmn_123model");
		assertThat(KqlTypeMapper.sanitizeFunctionName("where")).isEqualTo("Dmn_where");
		assertThat(KqlTypeMapper.sanitizeFunctionName("")).isEqualTo("EvaluateDmnModel");
	}

	@Test
	void formatsConstantsWithoutFloatingPointLoss() {
		assertThat(KqlTypeMapper.formatConstant(new RuntimeConstant(RuntimeConstantKind.NUMBER,
				"12345678901234567890.123456789", type(RuntimeTypeKind.NUMBER))))
				.isEqualTo("decimal(12345678901234567890.123456789)");
		assertThat(KqlTypeMapper.formatConstant(
				new RuntimeConstant(RuntimeConstantKind.BOOLEAN, "true", type(RuntimeTypeKind.BOOLEAN))))
				.isEqualTo("true");
		assertThat(KqlTypeMapper.formatConstant(
				new RuntimeConstant(RuntimeConstantKind.STRING, "line1\n\"quoted\"", type(RuntimeTypeKind.STRING))))
				.isEqualTo("\"line1\\n\\\"quoted\\\"\"");
		assertThat(KqlTypeMapper.formatConstant(
				new RuntimeConstant(RuntimeConstantKind.DATE, "2026-12-20", type(RuntimeTypeKind.DATE))))
				.isEqualTo("datetime(2026-12-20)");
		assertThat(KqlTypeMapper.formatConstant(new RuntimeConstant(RuntimeConstantKind.DURATION, "P1DT2H3M4S",
				type(RuntimeTypeKind.DAYS_TIME_DURATION)))).isEqualTo("totimespan(\"1.02:03:04\")");
	}
}
