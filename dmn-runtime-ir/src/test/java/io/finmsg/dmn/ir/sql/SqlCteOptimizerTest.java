package io.finmsg.dmn.ir.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SqlCteOptimizerTest {

	@Test
	void hoistsRepeatedParenthesizedSubexpressionsAndRewritesSafely() {
		String shared = "(`Amount` - `DownPayment`) * `RateMultiplier`";
		String wrapped = "(" + shared + ")";
		Map<String, String> exprs = new LinkedHashMap<>();
		exprs.put("Tier",
				"CASE WHEN " + wrapped + " > 8000 THEN 'HIGH' WHEN " + wrapped + " > 5000 THEN 'MED' ELSE 'LOW' END");
		exprs.put("AuditNote", "CONCAT('expr=" + wrapped + ":', CAST(" + wrapped + " AS STRING))");

		SqlCteOptimizer.CseResult res = SqlCteOptimizer.extractCommonSubexpressions(exprs, 1);
		assertThat(res.hasHoisted()).isTrue();
		assertThat(res.hoistedColumns()).containsValue(wrapped);
		String hoistedCol = res.hoistedColumns().keySet().iterator().next();

		assertThat(res.rewrittenExpressions().get("Tier")).contains("`" + hoistedCol + "`").doesNotContain(wrapped);
		// String literal occurrence inside single quotes MUST NOT be rewritten!
		assertThat(res.rewrittenExpressions().get("AuditNote")).contains("'expr=" + wrapped + ":'")
				.contains("CAST(`" + hoistedCol + "` AS STRING)");
	}

	@Test
	void skipsSubqueriesLambdasTuplesAndUnguardedDivisionsDuringCse() {
		Map<String, String> exprs = new LinkedHashMap<>();
		exprs.put("Subquery", "(SELECT MAX(`x`) FROM `t`) + (SELECT MAX(`x`) FROM `t`)");
		exprs.put("LambdaBody",
				"TRANSFORM(`items`, `_for_0` -> ((`_for_0`.`rate` + `base_rate_offset`) * (`_for_0`.`rate` + `base_rate_offset`)))");
		exprs.put("InTuple",
				"CASE WHEN `k` IN (`col_alpha_1`, `col_beta_2`) THEN 1 WHEN `m` IN (`col_alpha_1`, `col_beta_2`) THEN 2 ELSE 0 END");
		exprs.put("GuardedDiv",
				"CASE WHEN `denom` = 0 THEN NULL ELSE (`Amount` - `DownPayment` / `denom`) + (`Amount` - `DownPayment` / `denom`) END");

		SqlCteOptimizer.CseResult res = SqlCteOptimizer.extractCommonSubexpressions(exprs, 2);
		assertThat(res.hasHoisted()).isFalse();
	}

	@Test
	void partitionsLargeLayerIntoBoundedJaninoCodegenStages() {
		List<String> items = List.of("a".repeat(6000), "b".repeat(7000), "c".repeat(5000), "d".repeat(4000));
		List<List<String>> stages = SqlCteOptimizer.partitionByCodegenBudget(items, String::length, 12_000);

		assertThat(stages).hasSize(3);
		assertThat(stages.get(0)).hasSize(1);
		assertThat(stages.get(1)).hasSize(2);
		assertThat(stages.get(2)).hasSize(1);

		assertThatThrownBy(() -> SqlCteOptimizer.partitionByCodegenBudget(items, String::length, 0))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
