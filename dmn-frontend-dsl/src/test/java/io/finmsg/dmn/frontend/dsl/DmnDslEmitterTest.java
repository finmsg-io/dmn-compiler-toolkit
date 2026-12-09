package io.finmsg.dmn.frontend.dsl;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.model.*;
import org.junit.jupiter.api.Test;

class DmnDslEmitterTest {

	@Test
	void roundTripsCanonicalDefinitionsThroughDslEmitter() {
		String originalDsl = """
				model "Loan Policy"
				namespace "urn:example:loan-policy"
				id "loan-policy"

				type tApplicant {
				  Age: number constraint >= 0
				  Score: number
				}

				type tScores list<number>

				input Applicant: tApplicant
				input RequestedAmount: number

				bkm MonthlyPayment(principal: number, rate: number): number
				  = principal * rate / 12

				decision RiskTier: string
				  requires Applicant
				  table first {
				    when Applicant.Score: number | Applicant.Age: number => result: string default "HIGH"
				    | >= 700 | >= 21 | => "LOW"
				    | [600 .. 699] | >= 18 | => "MEDIUM"
				    | - | - | => "HIGH"
				  }

				decision Approved: boolean
				  requires RiskTier, RequestedAmount
				  uses MonthlyPayment
				  = RiskTier != "HIGH" and MonthlyPayment(RequestedAmount, 0.06) <= 2000
				""";

		DmnDslReader reader = new DmnDslReader();
		Definitions defs = reader.read(originalDsl);

		String emitted = DmnDslEmitter.emit(defs);
		Definitions reparsed = reader.read(emitted);

		assertThat(reparsed.getNode().getName()).isEqualTo("Loan Policy");
		assertThat(reparsed.getNamespace()).isEqualTo("urn:example:loan-policy");
		assertThat(reparsed.getItemDefinitionsCount()).isEqualTo(defs.getItemDefinitionsCount());
		assertThat(reparsed.getDrgElementsCount()).isEqualTo(defs.getDrgElementsCount());
		assertThat(reader.format(emitted)).isEqualTo(emitted);
	}

	@Test
	void emitsBoxedContextListRelationAndInvocationAsValidDsl() {
		Definitions defs = Definitions.newBuilder()
				.setNode(Node.newBuilder().setId("boxed-model").setName("BoxedModel")).setNamespace("urn:example:boxed")
				.addDrgElements(DrgElement.newBuilder()
						.setInputData(InputData.newBuilder().setNode(Node.newBuilder().setId("in_x").setName("X"))
								.setVariable(InformationItem.newBuilder().setNode(Node.newBuilder().setName("X"))
										.setType(TypeReference.newBuilder()
												.setBuiltin(BuiltinType.BUILTIN_TYPE_NUMBER)))))
				.addDrgElements(DrgElement.newBuilder().setDecision(Decision.newBuilder()
						.setNode(Node.newBuilder().setId("dec_ctx").setName("CtxDecision"))
						.setVariable(InformationItem.newBuilder().setNode(Node.newBuilder().setName("CtxDecision"))
								.setType(TypeReference.newBuilder().setBuiltin(BuiltinType.BUILTIN_TYPE_NUMBER)))
						.addInformationRequirements(InformationRequirement.newBuilder()
								.setInput(ElementReference.newBuilder().setHref("#in_x")))
						.setLogic(DecisionLogic.newBuilder()
								.setBoxedExpression(BoxedExpression.newBuilder()
										.setText(BoxedExpressionText.newBuilder().setContext(ContextText.newBuilder()
												.addEntries(ContextEntryText.newBuilder()
														.setVariable(InformationItem.newBuilder()
																.setNode(Node.newBuilder().setName("doubled")))
														.setExpression(ExpressionText.newBuilder()
																.setFeel(FeelText.newBuilder().setText("X * 2"))))
												.addEntries(ContextEntryText.newBuilder()
														.setExpression(ExpressionText.newBuilder().setFeel(
																FeelText.newBuilder().setText("doubled + 1"))))))))))
				.build();

		String emitted = DmnDslEmitter.emit(defs);
		assertThat(emitted).contains("model BoxedModel");
		assertThat(emitted).contains("= { doubled: X * 2, __result: doubled + 1 }.__result");

		DmnDslReader reader = new DmnDslReader();
		Definitions reparsed = reader.read(emitted);
		assertThat(reparsed.getDrgElementsCount()).isEqualTo(2);
	}
}
