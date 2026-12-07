package io.finmsg.dmn.generator.flinksql;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.apache.flink.table.api.EnvironmentSettings;
import org.apache.flink.table.api.TableEnvironment;
import org.apache.flink.types.Row;
import org.apache.flink.util.CloseableIterator;
import org.junit.jupiter.api.Test;

/**
 * Smoke test verifying Apache Flink 2.2.1 Table API / SQL executes cleanly on
 * JDK 25.
 */
class FlinkSqlRuntimeSmokeTest {

	@Test
	void executesPureCteFlinkSqlOnJdk25() throws Exception {
		TableEnvironment env = TableEnvironment.create(EnvironmentSettings.inBatchMode());
		String sql = """
				WITH cte_0 AS (
				  SELECT CAST(200000 AS DECIMAL(38, 10)) AS `Amount`, 'CORPORATE' AS `Segment`
				),
				cte_1 AS (
				  SELECT
				    `Amount`,
				    `Segment`,
				    CASE
				      WHEN `Segment` = 'CORPORATE' AND `Amount` >= 100000 THEN CAST(15 AS DECIMAL(38, 10))
				      ELSE CAST(50 AS DECIMAL(38, 10))
				    END AS `FeeBps`
				  FROM cte_0
				)
				SELECT `FeeBps`, (`Amount` * `FeeBps` / CAST(10000 AS DECIMAL(38, 10))) AS `FinalFee`
				FROM cte_1
				""";
		List<Row> rows = new ArrayList<>();
		try (CloseableIterator<Row> it = env.executeSql(sql).collect()) {
			while (it.hasNext()) {
				rows.add(it.next());
			}
		}
		assertThat(rows).hasSize(1);
		assertThat((BigDecimal) rows.get(0).getField(0)).isEqualByComparingTo("15");
		assertThat((BigDecimal) rows.get(0).getField(1)).isEqualByComparingTo("300");
	}
}
