use super::*;

impl ExpressionEmitter<'_, '_> {
    fn table_id(&mut self, id: &Option<String>) -> Check<()> {
        if let Some(id) = id {
            if !self.source_ids.insert(nonempty(id)?.to_owned()) {
                return Err("duplicate table ID");
            }
        }
        Ok(())
    }

    fn cell(
        &mut self,
        expression: Option<&DmnIrExpression>,
        ty: Type,
        cells: &mut Vec<Emitted>,
    ) -> Check<String> {
        let expression = expression.ok_or("missing table cell")?;
        let emitted = self.expression(expression)?;
        if (!self.types.extended && !matches!(emitted.ty, Type::Scalar(_)))
            || !assignable_ext(emitted.ty, ty, self.types.extended)
        {
            return Err("table cell type mismatch");
        }
        let value = emitted.value.clone();
        cells.push(emitted);
        Ok(value)
    }

    pub(super) fn table(&mut self, table: &DmnIrDecisionTable, ty: Type) -> Check<Emitted> {
        if !(1..=10).contains(&table.hit_policy) {
            return Err("unsupported table hit policy");
        }
        if (!self.types.extended && table.inputs.is_empty())
            || table.outputs.is_empty()
            || table.rules.is_empty()
        {
            return Err("table requires inputs outputs and rules");
        }
        self.table_id(&table.id)?;
        self.table_cell = !self.types.extended;
        let mut cells = Vec::new();
        let mut source = String::from("{ ");
        for (index, input) in table.inputs.iter().enumerate() {
            self.table_id(&input.id)?;
            let input_type =
                Type::Scalar(crate::types::scalar_type_ext(input.r#type, true, self.types.extended)?);
            let value = self.cell(input.expression.as_ref(), input_type, &mut cells)?;
            write!(source, "let t{index} = {value}; ").unwrap();
        }
        let is_multi_hit = (4..=6).contains(&table.hit_policy);
        let fields = if is_multi_hit {
            match ty {
                Type::Collection(col_index) => match self.types.collections[col_index] {
                    Type::Scalar(_) if table.outputs.len() == 1 => Vec::new(),
                    Type::Scalar(DmnIrScalarType::ScalarTypeNull) if self.types.extended => Vec::new(),
                    Type::Record(rec_index)
                        if table.outputs.len() > 1
                            && self.types.records[rec_index].fields.len()
                                == table.outputs.len() =>
                    {
                        self.types.records[rec_index].fields.clone()
                    }
                    _ => return Err("multi-hit table item shape mismatch"),
                },
                Type::Scalar(DmnIrScalarType::ScalarTypeNull) if self.types.extended => Vec::new(),
                _ => return Err("multi-hit table requires collection type"),
            }
        } else {
            match ty {
                Type::Scalar(_) if table.outputs.len() == 1 => Vec::new(),
                Type::Scalar(DmnIrScalarType::ScalarTypeNull) if self.types.extended => Vec::new(),
                Type::Record(index)
                    if table.outputs.len() > 1
                        && self.types.records[index].fields.len() == table.outputs.len() =>
                {
                    self.types.records[index].fields.clone()
                }
                _ => return Err("table result shape mismatch"),
            }
        };
        let mut defaults = Vec::new();
        let mut output_cells = Vec::new();
        for (index, output) in table.outputs.iter().enumerate() {
            self.table_id(&output.id)?;
            if let Some(name) = &output.name {
                nonempty(name)?;
            }
            let output_type =
                Type::Scalar(crate::types::scalar_type_ext(output.r#type, true, self.types.extended)?);
            let expected_scalar = if is_multi_hit {
                match ty {
                    Type::Collection(col_index) => self.types.collections[col_index],
                    _ => ty,
                }
            } else {
                ty
            };
            if fields.is_empty() {
                if !assignable_ext(output_type, expected_scalar, self.types.extended)
                    && !assignable_ext(expected_scalar, output_type, self.types.extended)
                {
                    return Err("table output type mismatch");
                }
            } else if output.name.as_deref() != Some(fields[index].0)
                || !assignable_ext(output_type, fields[index].1, self.types.extended)
            {
                return Err("table output fields mismatch");
            }
            defaults.push(if output.default_expression.is_some() {
                self.cell(
                    output.default_expression.as_ref(),
                    output_type,
                    &mut output_cells,
                )?
            } else {
                "Value::Null".into()
            });
        }
        let fast_first = table.hit_policy == 2 && fields.is_empty();
        let fast_unique = table.hit_policy == 1 && fields.is_empty();
        if fast_unique {
            source.push_str("let mut hit: Option<Value> = None; ");
        } else if !fast_first {
            source.push_str("let mut rows: Vec<Vec<Value>> = Vec::new(); ");
        }
        for (rule_idx, rule) in table.rules.iter().enumerate() {
            self.table_id(&rule.id)?;
            if rule.input_entries.len() != table.inputs.len()
                || rule.output_entries.len() != table.outputs.len()
            {
                return Err("table rule column count mismatch");
            }
            let mut tests = Vec::new();
            for (index, group) in rule.input_entries.iter().enumerate() {
                tests.push(self.tests(group, table.inputs[index].r#type, index, &mut cells)?);
            }
            let mut values = Vec::new();
            for (entry, output) in rule.output_entries.iter().zip(&table.outputs) {
                values.push(self.cell(
                    Some(entry),
                    Type::Scalar(crate::types::scalar_type_ext(output.r#type, true, self.types.extended)?),
                    &mut output_cells,
                )?);
            }
            let cond = if tests.is_empty() {
                "true".to_string()
            } else if tests.iter().all(|t| !t.contains('?')) {
                tests.join(" && ")
            } else {
                // Bitwise boolean conjunction evaluates all fallible columns like the Java adapter.
                tests.join(" & ")
            };
            if fast_first {
                if rule_idx == 0 {
                    write!(source, "if {cond} {{ {} }} ", values[0]).unwrap();
                } else {
                    write!(source, "else if {cond} {{ {} }} ", values[0]).unwrap();
                }
            } else if fast_unique {
                write!(
                    source,
                    "if {cond} {{ if hit.is_some() {{ return Err(\"UNIQUE table matched multiple rules\"); }} hit = Some({}); }} ",
                    values[0]
                )
                .unwrap();
            } else {
                // Bitwise boolean conjunction evaluates all columns like the Java adapter.
                write!(
                    source,
                    "if {cond} {{ rows.push(vec![{}]); }} ",
                    values.join(",")
                )
                .unwrap();
            }
        }
        if fast_first {
            write!(source, "else {{ {} }} }}", defaults[0]).unwrap();
        } else if fast_unique {
            write!(
                source,
                "match hit {{ Some(v) => v, None => {} }} }}",
                defaults[0]
            )
            .unwrap();
        } else {
            let names = table
                .outputs
                .iter()
                .map(|o| format!("{:?}", o.name.as_deref().unwrap_or("")))
                .collect::<Vec<_>>()
                .join(",");
            write!(
                source,
                "table_result(rows, {}, &[{names}], || Ok(vec![{}]))? }}",
                table.hit_policy,
                defaults.join(",")
            )
            .unwrap();
        }
        self.table_cell = false;
        cells.extend(output_cells.iter().cloned());
        let depth = cells.iter().map(|c| c.depth).max().unwrap_or(0);
        let bounds = if ty == DmnIrScalarType::ScalarTypeNumber {
            output_cells
                .iter()
                .filter_map(|c| c.bounds)
                .reduce(|a, b| a.join(b))
        } else {
            None
        };
        Ok(Emitted {
            ty,
            value: source,
            depth,
            bounds,
        })
    }

    fn tests(
        &mut self,
        group: &DmnIrUnaryTests,
        scalar: i32,
        index: usize,
        cells: &mut Vec<Emitted>,
    ) -> Check<String> {
        if group.wildcard {
            return if group.negated || !group.tests.is_empty() {
                Err("invalid wildcard test")
            } else {
                Ok("true".into())
            };
        }
        if group.tests.is_empty() {
            return Err("empty unary tests");
        }
        let mut alternatives = Vec::new();
        let ty = Type::Scalar(crate::types::scalar_type_ext(scalar, true, self.types.extended)?);
        let ordered = if self.types.extended {
            matches!(scalar, 1 | 3 | 4 | 5 | 6 | 7 | 8)
        } else {
            matches!(scalar, 3 | 4 | 5)
        };
        for test in &group.tests {
            use dmn_ir_unary_test::Test;
            let value = match test.test.as_ref().ok_or("missing unary test")? {
                Test::Comparison(comparison) => {
                    let op = comparison.operator;
                    if !(6..=11).contains(&op) {
                        return Err("unsupported test comparison");
                    }
                    let endpoint = comparison
                        .endpoint
                        .as_ref()
                        .ok_or("missing test endpoint")?;
                    if !self.types.extended && op >= 8 && (!ordered || endpoint.r#type != scalar) {
                        return Err("ordered test type mismatch");
                    }
                    if !self.types.extended
                        && op <= 7
                        && endpoint.r#type == 1
                        && !matches!(
                            &endpoint.node,
                            Some(Node::Literal(DmnIrLiteral {
                                value: Some(Value::NullValue(0))
                            }))
                        )
                    {
                        return Err("null test endpoint must be explicit");
                    }
                    let value = if self.types.extended {
                        let emitted = self.expression(endpoint)?;
                        let v = emitted.value.clone();
                        cells.push(emitted);
                        v
                    } else {
                        self.cell(Some(endpoint), ty, cells)?
                    };
                    if let Some(lit) = value
                        .strip_prefix("Value::Text(")
                        .and_then(|s| s.strip_suffix(".into())"))
                    {
                        if op == 6 {
                            format!("matches!(&t{index}, Value::Text(s) if s == {lit})")
                        } else if op == 7 {
                            format!("!matches!(&t{index}, Value::Text(s) if s == {lit})")
                        } else {
                            format!("table_compare(&t{index}, {value}, {op})")
                        }
                    } else {
                        match (op, value.as_str()) {
                            (6, "Value::Boolean(true)") => {
                                format!("matches!(t{index}, Value::Boolean(true))")
                            }
                            (6, "Value::Boolean(false)") => {
                                format!("matches!(t{index}, Value::Boolean(false))")
                            }
                            (7, "Value::Boolean(true)") => {
                                format!("!matches!(t{index}, Value::Boolean(true))")
                            }
                            (7, "Value::Boolean(false)") => {
                                format!("!matches!(t{index}, Value::Boolean(false))")
                            }
                            _ => format!("table_compare(&t{index}, {value}, {op})"),
                        }
                    }
                }
                Test::Range(range) => {
                    let lower = range.lower.as_ref().ok_or("missing range lower")?;
                    let upper = range.upper.as_ref().ok_or("missing range upper")?;
                    if !self.types.extended && (!ordered || lower.r#type != scalar || upper.r#type != scalar) {
                        return Err("ordered test type mismatch");
                    }
                    let lower = if self.types.extended {
                        let emitted = self.expression(lower)?;
                        let v = emitted.value.clone();
                        cells.push(emitted);
                        v
                    } else {
                        self.cell(Some(lower), ty, cells)?
                    };
                    let upper = if self.types.extended {
                        let emitted = self.expression(upper)?;
                        let v = emitted.value.clone();
                        cells.push(emitted);
                        v
                    } else {
                        self.cell(Some(upper), ty, cells)?
                    };
                    format!(
                        "table_range(&t{index}, {lower}, {upper}, {}, {})",
                        range.lower_inclusive, range.upper_inclusive
                    )
                }
            };
            alternatives.push(value);
        }
        let union = format!("({})", alternatives.join(" || "));
        Ok(if group.negated {
            format!("!{union}")
        } else {
            union
        })
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use prost::Message;

    #[test]
    fn rejects_malformed_tables_and_inactive_cells() {
        let valid =
            DmnIrArtifact::decode(include_bytes!("../tests/fixtures/tables-0.5.dmnir").as_slice())
                .unwrap();
        for (edit, expected) in [
            (
                (|t: &mut DmnIrDecisionTable| t.hit_policy = 0) as fn(&mut DmnIrDecisionTable),
                "unsupported table hit policy",
            ),
            (
                |t| t.inputs.clear(),
                "table requires inputs outputs and rules",
            ),
            (
                |t| t.rules[0].input_entries.clear(),
                "table rule column count mismatch",
            ),
            (
                |t| t.rules[0].output_entries.clear(),
                "table rule column count mismatch",
            ),
            (
                |t| {
                    t.rules[0].input_entries[0] = DmnIrUnaryTests {
                        wildcard: true,
                        negated: true,
                        tests: vec![],
                    }
                },
                "invalid wildcard test",
            ),
            (
                |t| t.rules[0].input_entries[0] = DmnIrUnaryTests::default(),
                "empty unary tests",
            ),
            (|t| t.inputs[0].expression = None, "missing table cell"),
            (|t| t.id = Some("tables".into()), "duplicate table ID"),
            (
                |t| t.outputs[0].name = Some(" ".into()),
                "blank declaration or reference",
            ),
            (|t| t.outputs[0].r#type = 4, "table output type mismatch"),
            (
                |t| t.rules[1].output_entries[0].r#type = 4,
                "literal type mismatch",
            ),
            (
                |t| {
                    t.outputs[0].default_expression.as_mut().unwrap().node =
                        Some(Node::Context(Box::new(DmnIrContextExpression::default())))
                },
                "contexts are unsupported in table cells",
            ),
            (
                |t| {
                    let endpoint = t.rules[0].output_entries[0].clone();
                    t.rules[1].output_entries[0].node =
                        Some(Node::Binary(Box::new(DmnIrBinaryExpression {
                            operator: 999,
                            left: Some(Box::new(endpoint.clone())),
                            right: Some(Box::new(endpoint)),
                        })));
                },
                "unsupported binary signature",
            ),
        ] {
            let mut artifact = valid.clone();
            let decision = artifact.models[0]
                .decisions
                .iter_mut()
                .find(|d| d.identity.as_ref().unwrap().id == "first")
                .unwrap();
            edit(decision.decision_table.as_mut().unwrap());
            assert!(crate::wire::verify(&artifact.encode_to_vec()).is_ok());
            assert_eq!(verify_and_generate(&artifact), Err(expected));
        }
        let mut both = valid.clone();
        let decision = both.models[0]
            .decisions
            .iter_mut()
            .find(|d| d.identity.as_ref().unwrap().id == "first")
            .unwrap();
        decision.expression =
            Some(decision.decision_table.as_ref().unwrap().rules[0].output_entries[0].clone());
        assert_eq!(
            verify_and_generate(&both),
            Err("decision requires exactly one logic body")
        );
        let mut old = valid;
        old.schema_version.as_mut().unwrap().minor = Some(4);
        old.semantics_version = "finmsg-dmnir-dates/0".into();
        old.required_capabilities.pop();
        assert_eq!(
            verify_and_generate(&old),
            Err("decision tables require profile 0.5")
        );
    }
}
