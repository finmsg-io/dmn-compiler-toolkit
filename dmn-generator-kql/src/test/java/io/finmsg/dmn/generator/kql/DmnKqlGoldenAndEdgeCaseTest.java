package io.finmsg.dmn.generator.kql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.fixture.DmnTargetPreflight;
import io.finmsg.dmn.ir.*;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Golden and edge-case verification for {@link DmnKqlGenerator}: BKMs,
 * {@code PRIORITY} and multi-output decision tables, ranges/unary tests, FEEL
 * built-ins, path expressions, and fail-fast unsupported-construct diagnostics.
 */
class DmnKqlGoldenAndEdgeCaseTest {

	private static DmnCompiledModel compileDsl(String dsl) {
		DmnSource src = new DmnSource(DmnSourceId.of("memory:///kql-golden.decision"),
				dsl.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult res = new DmnCompiler().compile(src, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		assertThat(res.isSuccess()).as("Compilation diagnostics: %s", res.diagnostics()).isTrue();
		return res.compiledModel().orElseThrow();
	}

	private static Map<Integer, String> slotNames(DmnCompiledModel model) {
		Map<Integer, String> map = new LinkedHashMap<>();
		model.inputSlots().forEach((name, slot) -> map.put(slot, name));
		model.decisionSlots().forEach((name, slot) -> map.put(slot, name));
		return map;
	}

	@Test
	void inlinesNonRecursiveBkmWithPositionalAndNamedArguments() {
		String dsl = """
				model "bkm_inline"
				namespace "https://finmsg.io/dmn/kql/bkm"

				input Principal: number
				input Rate: number

				bkm Fee(amount: number, pct: number): number = amount * pct / 100

				decision StandardFee: number
				  requires Principal, Rate, Fee
				  = Fee(Principal, Rate)

				decision NamedFee: number
				  requires Principal, Rate, Fee
				  = Fee(pct: Rate, amount: Principal)
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnKqlGeneratorResult result = new DmnKqlGenerator().generate(compiled.optimizedModel(),
				DmnKqlGeneratorOptions.tabularQuery("Transfers", slotNames(compiled)));

		String query = result.tabularQuery();
		assertThat(query).contains("| extend StandardFee = ").contains("((Principal) * (Rate))")
				.contains("decimal(100)").contains("| extend NamedFee = ");
	}

	@Test
	void emitsMultiOutputDecisionTableWithBagPackAndPathAccess() {
		String dsl = """
				model "multi_output"
				namespace "https://finmsg.io/dmn/kql/multi"

				input Amount: number
				input Tier: string

				decision Routing: Any
				  requires Amount, Tier
				  table first {
				    when Amount: number | Tier: string => channel: string | fee: number
				    | > 1000 | "VIP" | => "WIRE" | 0
				    | (0..1000] | not("BLOCKED") | => "ACH" | 2.50
				    | - | - | => "HOLD" | 10.00
				  }

				decision SelectedChannel: string
				  requires Routing
				  = Routing.channel
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnKqlGeneratorResult result = new DmnKqlGenerator().generate(compiled.optimizedModel(),
				DmnKqlGeneratorOptions.tabularQuery("Payments", slotNames(compiled)));

		String query = result.tabularQuery();
		assertThat(query).contains("bag_pack(\"channel\", \"WIRE\", \"fee\", decimal(0))")
				.contains("bag_pack(\"channel\", \"ACH\", \"fee\", decimal(2.50))")
				.contains("(((Amount) > (decimal(0))) and ((Amount) <= (decimal(1000))))")
				.contains("((Tier) == (\"VIP\"))").contains("not(((Tier) == (\"BLOCKED\")))")
				.contains("| extend SelectedChannel = (Routing)[\"channel\"]");
	}

	@Test
	void emitsComprehensiveMathStringAndListBuiltins() {
		String dsl = """
				model "builtin_suite"
				namespace "https://finmsg.io/dmn/kql/builtins-suite"

				input Text: string
				input X: number
				input Y: number

				decision Sub2: string
				  requires Text
				  = substring(Text, 2)

				decision Sub3: string
				  requires Text
				  = substring(Text, 1, 3)

				decision Before: string
				  requires Text
				  = substring before(Text, "-")

				decision After: string
				  requires Text
				  = substring after(Text, "-")

				decision Replaced: string
				  requires Text
				  = replace(Text, "-", "_")

				decision Parts: Any
				  requires Text
				  = split(Text, "-")

				decision RegexMatch: boolean
				  requires Text
				  = matches(Text, "^[A-Z]+")

				decision Lowered: string
				  requires Text
				  = lower case(Text)

				decision EndsOk: boolean
				  requires Text
				  = ends with(Text, "OK")

				decision ContainsKey: boolean
				  requires Text
				  = contains(Text, "FIN")

				decision MathOps: number
				  requires X, Y
				  = floor(X) + ceiling(Y) + round half up(X, 2) + modulo(X, Y) + sqrt(X) + exp(Y) + log(X)

				decision ParityOps: boolean
				  requires X, Y
				  = even(X) or odd(Y)

				decision ListOps: Any
				  requires X, Y
				  = reverse(distinct values(concatenate([X], [Y, X])))

				decision ListCount: number
				  requires ListOps
				  = count(ListOps)

				decision HasX: boolean
				  requires ListOps, X
				  = list contains(ListOps, X)

				decision Aggs: number
				  requires X, Y
				  = min(X, Y) + max(X, Y) + sum(X, Y)

				decision Casts: string
				  requires X
				  = string(number("42.5")) + " " + string(X)

				decision NegatedUnary: number
				  requires X
				  = -X
				""";

		DmnCompiledModel compiled = compileDsl(dsl);
		DmnKqlGeneratorResult result = new DmnKqlGenerator().generate(compiled.optimizedModel(),
				DmnKqlGeneratorOptions.tabularQuery("Input", slotNames(compiled)));

		String q = result.tabularQuery();
		assertThat(q).contains("substring(Text, toint(decimal(2)) - 1)")
				.contains("substring(Text, toint(decimal(1)) - 1, toint(decimal(3)))").contains("indexof(Text, \"-\")")
				.contains("replace_regex(Text, \"-\", \"_\")").contains("split(Text, \"-\")").contains("matches regex")
				.contains("tolower(Text)").contains("endswith_cs").contains("contains_cs").contains("floor(toreal(X))")
				.contains("ceiling(toreal(Y))").contains("round(X, toint(decimal(2)))").contains("((X) % (Y))")
				.contains("sqrt(toreal(X))").contains("exp(toreal(Y))").contains("log(toreal(X))")
				.contains("((toint(X) % 2) == 0)").contains("((toint(Y) % 2) != 0)")
				.contains("array_reverse(set_union(array_concat(pack_array(X), pack_array(Y, X)), dynamic([])))")
				.contains("todecimal(array_length(ListOps))").contains("set_has_element(ListOps, X)")
				.contains("min_of(X, Y)").contains("max_of(X, Y)").contains("todecimal(\"42.5\")").contains("(-(X))");
	}

	@Test
	void failsFastOnRecursiveBkmExternalJavaAndUnsupportedBuiltins() {
		RuntimeType num = RuntimeType.scalar(RuntimeTypeKind.NUMBER);
		RuntimeType fnType = new RuntimeType(RuntimeTypeKind.FUNCTION, null, List.of(), List.of(num), num);

		// 1. Self-recursive BKM in Runtime IR
		RuntimeInvocationExpression selfCall = new RuntimeInvocationExpression(Optional.empty(),
				Optional.of(new RuntimeValueReference(1, fnType)), List.of(),
				List.of(new RuntimeLocalReference(0, 0, num)), num);
		RuntimeFunctionDefinition recFn = new RuntimeFunctionDefinition(
				List.of(new RuntimeFunctionParameter("n", 0, num)), Optional.of(selfCall), false, fnType);
		RuntimeBkm recBkm = new RuntimeBkm(1, 1, fnType, List.of(), RuntimeFunctionKind.FEEL, Optional.of(recFn));
		RuntimeDecision callerDec = new RuntimeDecision(2, 2, num, List.of(),
				Optional.of(new RuntimeInvocationExpression(Optional.empty(),
						Optional.of(new RuntimeValueReference(1, fnType)), List.of(),
						List.of(new RuntimeValueReference(0, num)), num)));
		RuntimeModel recModel = new RuntimeModel(List.of(new RuntimeInput(0, 0, num)), List.of(callerDec),
				List.of(recBkm), List.of(1, 2), 3);

		RuntimeOptimizedModel optRec = new RuntimeOptimizedModel(recModel, List.of(), List.of(), List.of());
		assertThatThrownBy(() -> new DmnKqlGenerator().generate(optRec)).isInstanceOf(KqlGenerationException.class)
				.satisfies(ex -> assertThat(((KqlGenerationException) ex).code()).isEqualTo("KQL_RECURSIVE_BKM"));

		// Verify DmnTargetPreflight also flags the recursive BKM for target "kql"
		DmnCompiledModel compiledRec = new DmnCompiledModel("ns", "rec", optRec, Map.of("n", 0), Map.of("Result", 2),
				Map.of("n", num), Map.of("Result", num));
		DmnTargetPreflight.PreflightReport preflight = DmnTargetPreflight.check(compiledRec, "kql");
		assertThat(preflight.compatible()).isFalse();
		assertThat(preflight.warnings()).anyMatch(w -> "PREFLIGHT_RECURSIVE_BKM_UNSUPPORTED".equals(w.code()));

		// 2. External Java BKM
		RuntimeBkm javaBkm = new RuntimeBkm(1, 1, fnType, List.of(), RuntimeFunctionKind.JAVA, Optional.empty());
		RuntimeModel javaModel = new RuntimeModel(List.of(new RuntimeInput(0, 0, num)), List.of(callerDec),
				List.of(javaBkm), List.of(1, 2), 3);
		assertThatThrownBy(() -> new DmnKqlGenerator()
				.generate(new RuntimeOptimizedModel(javaModel, List.of(), List.of(), List.of())))
				.isInstanceOf(KqlGenerationException.class)
				.satisfies(ex -> assertThat(((KqlGenerationException) ex).code())
						.isEqualTo("KQL_EXTERNAL_JAVA_UNSUPPORTED"));

		// 3. Unsupported FEEL built-in
		RuntimeDecision badBuiltin = new RuntimeDecision(1, 1, num, List.of(),
				Optional.of(new RuntimeFunctionCall("pmt", List.of(new RuntimeValueReference(0, num)), num)));
		RuntimeModel badBuiltinModel = new RuntimeModel(List.of(new RuntimeInput(0, 0, num)), List.of(badBuiltin),
				List.of(), List.of(1), 2);
		assertThatThrownBy(() -> new DmnKqlGenerator()
				.generate(new RuntimeOptimizedModel(badBuiltinModel, List.of(), List.of(), List.of())))
				.isInstanceOf(KqlGenerationException.class)
				.satisfies(ex -> assertThat(((KqlGenerationException) ex).code()).isEqualTo("KQL_UNSUPPORTED_BUILTIN"));
	}
}
