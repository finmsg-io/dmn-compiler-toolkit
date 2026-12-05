use super::*;
use std::collections::HashSet;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum TKind {
    Null,
    Bool,
    Num,
    Str,
    Rec(usize),
}

struct TypedExpr {
    kind: TKind,
    code: String,
}

fn sanitize_ident(raw: &str) -> String {
    let mut out = String::new();
    let mut prev_us = false;
    for ch in raw.chars() {
        if ch.is_ascii_alphanumeric() {
            if ch.is_ascii_uppercase() && !out.is_empty() && !prev_us && out.chars().last().is_some_and(|c| c.is_ascii_lowercase()) {
                out.push('_');
            }
            out.push(ch.to_ascii_lowercase());
            prev_us = false;
        } else if !out.is_empty() && !prev_us {
            out.push('_');
            prev_us = true;
        }
    }
    let trimmed = out.trim_end_matches('_').to_string();
    let base = if trimmed.is_empty() || trimmed.as_bytes()[0].is_ascii_digit() {
        format!("f_{trimmed}")
    } else {
        trimmed
    };
    match base.as_str() {
        "type" | "match" | "in" | "ref" | "self" | "mod" | "fn" | "let" | "if" | "else"
        | "for" | "while" | "loop" | "return" | "struct" | "enum" | "impl" | "pub" | "use"
        | "as" | "const" | "static" | "mut" | "move" | "where" | "trait" | "true" | "false"
        | "crate" | "super" | "extern" | "async" | "await" | "dyn" | "try" | "unsafe" | "break"
        | "continue" => {
            format!("r_{base}")
        }
        _ => base,
    }
}

fn unique_ident(raw: &str, used: &mut HashSet<String>) -> String {
    let base = sanitize_ident(raw);
    if used.insert(base.clone()) {
        return base;
    }
    let mut i = 2usize;
    loop {
        let cand = format!("{base}_{i}");
        if used.insert(cand.clone()) {
            return cand;
        }
        i += 1;
    }
}

fn type_to_kind(ty: Type) -> Option<TKind> {
    match ty {
        Type::Scalar(DmnIrScalarType::ScalarTypeNull) => Some(TKind::Null),
        Type::Scalar(DmnIrScalarType::ScalarTypeBoolean) => Some(TKind::Bool),
        Type::Scalar(DmnIrScalarType::ScalarTypeNumber) => Some(TKind::Num),
        Type::Scalar(DmnIrScalarType::ScalarTypeString) => Some(TKind::Str),
        Type::Record(idx) => Some(TKind::Rec(idx)),
        _ => None,
    }
}

fn rec_needs_lt(idx: usize, types: &Types<'_>, visiting: &mut HashSet<usize>) -> bool {
    if !visiting.insert(idx) {
        return false;
    }
    for &(_, ty) in &types.records[idx].fields {
        match type_to_kind(ty) {
            Some(TKind::Str) => return true,
            Some(TKind::Rec(child)) if rec_needs_lt(child, types, visiting) => return true,
            _ => {}
        }
    }
    false
}

fn rust_type(kind: TKind, rec_lt: &[bool]) -> String {
    match kind {
        TKind::Null => "Option<()>".into(),
        TKind::Bool => "Option<bool>".into(),
        TKind::Num => "Option<Dec>".into(),
        TKind::Str => "Option<&'a str>".into(),
        TKind::Rec(idx) => {
            if rec_lt[idx] {
                format!("Option<Rec{idx}<'a>>")
            } else {
                format!("Option<Rec{idx}>")
            }
        }
    }
}

fn parse_dec_lit(d: &DmnIrDecimal) -> Option<(i128, i32)> {
    let bytes = d.unscaled_value.as_bytes();
    if bytes.is_empty() {
        return None;
    }
    let (neg, digits) = if bytes[0] == b'-' {
        (true, &bytes[1..])
    } else {
        (false, bytes)
    };
    if digits.is_empty() || digits.len() > 36 {
        return None;
    }
    let mut acc: i128 = 0;
    for &b in digits {
        if !b.is_ascii_digit() {
            return None;
        }
        acc = acc.checked_mul(10)?.checked_add((b - b'0') as i128)?;
    }
    Some((if neg { -acc } else { acc }, d.scale?))
}

struct TypedEmitter<'a, 'model> {
    types: &'a Types<'model>,
    declarations: &'a BTreeMap<Key<'model>, Declaration<'model>>,
    bkms: &'a BTreeMap<Key<'model>, bkms::Bkm<'model>>,
    slots: &'a BTreeMap<Key<'model>, usize>,
    input_fields: &'a BTreeMap<Key<'model>, (String, TKind)>,
    rec_field_names: &'a [Vec<(&'model str, String, TKind)>],
    rec_lt: &'a [bool],
    locals: BTreeMap<String, (String, TKind)>,
    serial: usize,
    namespace: &'model str,
}

impl<'a, 'model> TypedEmitter<'a, 'model> {
    fn emit_expr(&mut self, expr: &'model DmnIrExpression, hint: Option<TKind>) -> Option<TypedExpr> {
        let declared_kind = if let Some(rec_ref) = &expr.record_type {
            let k = (rec_ref.model_namespace.as_str(), rec_ref.element_id.as_str());
            self.types.record_index_by_key(k).map(TKind::Rec)
        } else {
            DmnIrScalarType::try_from(expr.r#type)
                .ok()
                .filter(|s| *s != DmnIrScalarType::ScalarTypeNull)
                .and_then(|s| type_to_kind(Type::Scalar(s)))
        };
        let target_hint = declared_kind.or(hint);

        match expr.node.as_ref()? {
            Node::Literal(lit) => match lit.value.as_ref()? {
                dmn_ir_literal::Value::BooleanValue(b) => Some(TypedExpr {
                    kind: TKind::Bool,
                    code: format!("Some({b})"),
                }),
                dmn_ir_literal::Value::NumberValue(d) => {
                    let (m, s) = parse_dec_lit(d)?;
                    Some(TypedExpr {
                        kind: TKind::Num,
                        code: format!("Some(Dec::new({m}i128, {s}))"),
                    })
                }
                dmn_ir_literal::Value::StringValue(s) => Some(TypedExpr {
                    kind: TKind::Str,
                    code: format!("Some({s:?})"),
                }),
                dmn_ir_literal::Value::NullValue(_) => {
                    let kind = target_hint.unwrap_or(TKind::Null);
                    let code = match kind {
                        TKind::Null => "None::<()>".to_string(),
                        TKind::Bool => "None::<bool>".to_string(),
                        TKind::Num => "None::<Dec>".to_string(),
                        TKind::Str => "None::<&str>".to_string(),
                        TKind::Rec(idx) => {
                            if self.rec_lt[idx] {
                                format!("None::<Rec{idx}<'_>>")
                            } else {
                                format!("None::<Rec{idx}>")
                            }
                        }
                    };
                    Some(TypedExpr { kind, code })
                }
            _ => None,
            },
            Node::LocalReference(loc) => {
                let (name, kind) = self.locals.get(&loc.binding_id)?.clone();
                Some(TypedExpr { kind, code: name })
            }
            Node::GlobalReference(reference) => {
                let target = key(reference);
                if let Some((field_name, kind)) = self.input_fields.get(&target) {
                    Some(TypedExpr {
                        kind: *kind,
                        code: format!("inputs.{field_name}"),
                    })
                } else {
                    let decl = self.declarations.get(&target)?;
                    let kind = type_to_kind(decl.ty)?;
                    let slot = self.slots.get(&target)?;
                    Some(TypedExpr {
                        kind,
                        code: format!("v{slot}"),
                    })
                }
            }
            Node::FieldAccess(access) => {
                let source_expr = access.source.as_deref()?;
                if let Some(Node::ContextLiteral(ctx_lit)) = source_expr.node.as_ref() {
                    let outer = self.locals.clone();
                    let mut block = String::from("{ ");
                    let mut matched: Option<(usize, TKind)> = None;
                    for binding in &ctx_lit.entries {
                        if binding.closure.is_some() {
                            return None;
                        }
                        let id = binding.binding_id.as_str();
                        let variable = binding.variable.as_ref()?;
                        let val_expr = binding.value.as_ref()?;
                        let emitted = self.emit_expr(val_expr, None)?;
                        self.serial += 1;
                        let s = self.serial;
                        write!(block, "let l{s} = {}; ", emitted.code).unwrap();
                        if variable.name == access.field_name {
                            matched = Some((s, emitted.kind));
                        }
                        self.locals
                            .insert(id.to_owned(), (format!("l{s}"), emitted.kind));
                    }
                    self.locals = outer;
                    let (ms, mk) = matched?;
                    write!(block, "l{ms} }}").unwrap();
                    return Some(TypedExpr {
                        kind: mk,
                        code: block,
                    });
                }
                let src = self.emit_expr(source_expr, None)?;
                let TKind::Rec(rec_idx) = src.kind else {
                    return None;
                };
                let (_, fname, fkind) = self.rec_field_names[rec_idx]
                    .iter()
                    .find(|(orig, _, _)| *orig == access.field_name.as_str())?;
                Some(TypedExpr {
                    kind: *fkind,
                    code: format!("{}.and_then(|r| r.{fname})", src.code),
                })
            }
            Node::Unary(unary) => {
                let op = DmnIrUnaryOperator::try_from(unary.operator).ok()?;
                let inner = self.emit_expr(unary.operand.as_deref()?, None)?;
                match (op, inner.kind) {
                    (DmnIrUnaryOperator::UnaryOperatorNot, TKind::Bool) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("{}.map(|b| !b)", inner.code),
                    }),
                    (DmnIrUnaryOperator::UnaryOperatorNegate, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Num,
                        code: format!("{}.map(dec_neg)", inner.code),
                    }),
                    (DmnIrUnaryOperator::UnaryOperatorPositive, TKind::Num) => Some(inner),
            _ => None,
                }
            }
            Node::Binary(binary) => {
                let op = DmnIrBinaryOperator::try_from(binary.operator).ok()?;
                let left = self.emit_expr(binary.left.as_deref()?, None)?;
                let right = self.emit_expr(binary.right.as_deref()?, Some(left.kind))?;
                use DmnIrBinaryOperator::*;
                match (op, left.kind, right.kind) {
                    (BinaryOperatorAdd, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Num,
                        code: format!("dec_add_opt({}, {})", left.code, right.code),
                    }),
                    (BinaryOperatorSubtract, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Num,
                        code: format!("dec_sub_opt({}, {})", left.code, right.code),
                    }),
                    (BinaryOperatorMultiply, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Num,
                        code: format!("dec_mul_opt({}, {})", left.code, right.code),
                    }),
                    (BinaryOperatorDivide, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Num,
                        code: format!("dec_div_opt({}, {})", left.code, right.code),
                    }),
                    (BinaryOperatorPower, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Num,
                        code: format!("dec_pow_opt({}, {})", left.code, right.code),
                    }),
                    (BinaryOperatorEqual, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("dec_eq_opt({}, {})", left.code, right.code),
                    }),
                    (BinaryOperatorNotEqual, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("dec_eq_opt({}, {}).map(|b| !b)", left.code, right.code),
                    }),
                    (BinaryOperatorEqual, TKind::Str, TKind::Str)
                    | (BinaryOperatorEqual, TKind::Bool, TKind::Bool) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("Some({} == {})", left.code, right.code),
                    }),
                    (BinaryOperatorNotEqual, TKind::Str, TKind::Str)
                    | (BinaryOperatorNotEqual, TKind::Bool, TKind::Bool) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("Some({} != {})", left.code, right.code),
                    }),
                    (BinaryOperatorLess, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("dec_cmp_opt({}, {}).map(|o| o.is_lt())", left.code, right.code),
                    }),
                    (BinaryOperatorLessEqual, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("dec_cmp_opt({}, {}).map(|o| o.is_le())", left.code, right.code),
                    }),
                    (BinaryOperatorGreater, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("dec_cmp_opt({}, {}).map(|o| o.is_gt())", left.code, right.code),
                    }),
                    (BinaryOperatorGreaterEqual, TKind::Num, TKind::Num) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("dec_cmp_opt({}, {}).map(|o| o.is_ge())", left.code, right.code),
                    }),
                    (BinaryOperatorAnd, TKind::Bool, TKind::Bool) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("feel_and_b({}, {})", left.code, right.code),
                    }),
                    (BinaryOperatorOr, TKind::Bool, TKind::Bool) => Some(TypedExpr {
                        kind: TKind::Bool,
                        code: format!("feel_or_b({}, {})", left.code, right.code),
                    }),
            _ => None,
                }
            }
            Node::Conditional(cond) => {
                let c = self.emit_expr(cond.condition.as_deref()?, Some(TKind::Bool))?;
                if c.kind != TKind::Bool {
                    return None;
                }
                let t = self.emit_expr(cond.then_expression.as_deref()?, target_hint)?;
                let e_hint = if t.kind == TKind::Null {
                    target_hint
                } else {
                    Some(t.kind)
                };
                let e = self.emit_expr(cond.else_expression.as_deref()?, e_hint)?;
                let res_kind = if t.kind == e.kind {
                    t.kind
                } else if t.kind == TKind::Null {
                    e.kind
                } else if e.kind == TKind::Null {
                    t.kind
                } else {
                    return None;
                };
                Some(TypedExpr {
                    kind: res_kind,
                    code: format!("if {} == Some(true) {{ {} }} else {{ {} }}", c.code, t.code, e.code),
                })
            }
            Node::Context(ctx) => {
                let outer = self.locals.clone();
                let mut block = String::from("{ ");
                for binding in &ctx.bindings {
                    if binding.closure.is_some() {
                        self.locals = outer;
                        return None;
                    }
                    let val_expr = match binding.value.as_ref() {
                        Some(v) => v,
                        None => {
                            self.locals = outer;
                            return None;
                        }
                    };
                    let emitted = match self.emit_expr(val_expr, None) {
                        Some(e) => e,
                        None => {
                            self.locals = outer;
                            return None;
                        }
                    };
                    self.serial += 1;
                    let s = self.serial;
                    write!(block, "let l{s} = {}; ", emitted.code).unwrap();
                    self.locals
                        .insert(binding.binding_id.clone(), (format!("l{s}"), emitted.kind));
                }
                let res = ctx
                    .result
                    .as_deref()
                    .and_then(|r| self.emit_expr(r, target_hint));
                self.locals = outer;
                let res = res?;
                write!(block, "{} }}", res.code).unwrap();
                Some(TypedExpr {
                    kind: res.kind,
                    code: block,
                })
            }
            Node::BkmCall(call) => {
                let target_ref = call.target.as_ref()?;
                let target = key(target_ref);
                let bkm = self.bkms.get(&target)?;
                if call.arguments.len() != bkm.parameters.len() {
                    return None;
                }
                self.serial += 1;
                let ser = self.serial;
                let mut prefix = String::from("{ ");
                let mut bkm_locals = BTreeMap::new();
                for arg in &call.arguments {
                    if arg.parameter_position == 0 {
                        return None;
                    }
                    let pos = (arg.parameter_position - 1) as usize;
                    if pos >= bkm.parameters.len() {
                        return None;
                    }
                    let param_hint = type_to_kind(bkm.parameters[pos]);
                    let val = self.emit_expr(arg.expression.as_ref()?, param_hint)?;
                    write!(prefix, "let b{ser}_{pos} = {}; ", val.code).unwrap();
                    bkm_locals.insert(
                        bkm.source.parameters[pos].binding_id.clone(),
                        (format!("b{ser}_{pos}"), val.kind),
                    );
                }
                let outer_locals = std::mem::replace(&mut self.locals, bkm_locals);
                let outer_ns = std::mem::replace(&mut self.namespace, target.0);
                let ret_hint = type_to_kind(bkm.ty).or(target_hint);
                let body = self.emit_expr(bkm.source.body.as_ref()?, ret_hint);
                self.locals = outer_locals;
                self.namespace = outer_ns;
                let body = body?;
                write!(prefix, "{} }}", body.code).unwrap();
                Some(TypedExpr {
                    kind: body.kind,
                    code: prefix,
                })
            }
            Node::BuiltinCall(call) => {
                // Zero-allocation COLLECT SUM: sum(flatten([ if cond { [val] } else { [] }, ... ]))
                if call.operation == 26 && call.arguments.len() == 1 {
                    let arg0 = &call.arguments[0];
                    let list_items: Option<&[DmnIrExpression]> = match arg0.node.as_ref() {
                        Some(Node::List(list)) => Some(&list.elements),
                        Some(Node::BuiltinCall(inner))
                            if inner.operation == 46 && inner.arguments.len() == 1 =>
                        {
                            match inner.arguments[0].node.as_ref() {
                                Some(Node::List(list)) => Some(&list.elements),
                                _ => None,
                            }
                        }
                        _ => None,
                    };
                    if let Some(items) = list_items {
                        let mut code = String::from("{ let mut acc: Option<Dec> = None; ");
                        for item in items {
                            match item.node.as_ref()? {
                                Node::Conditional(cond) => {
                                    let c = self.emit_expr(cond.condition.as_deref()?, Some(TKind::Bool))?;
                                    if c.kind != TKind::Bool {
                                        return None;
                                    }
                                    let then_list = match cond.then_expression.as_deref()?.node.as_ref()? {
                                        Node::List(l) => &l.elements,
                                        _ => return None,
                                    };
                                    let else_list = match cond.else_expression.as_deref()?.node.as_ref()? {
                                        Node::List(l) => &l.elements,
                                        _ => return None,
                                    };
                                    write!(code, "if {} == Some(true) {{ ", c.code).unwrap();
                                    for el in then_list {
                                        let v = self.emit_expr(el, Some(TKind::Num))?;
                                        if v.kind != TKind::Num {
                                            return None;
                                        }
                                        write!(
                                            code,
                                            "if let Some(x) = {} {{ acc = Some(match acc {{ Some(a) => dec_add_opt(Some(a), Some(x)).unwrap_or(a), None => x }}); }} ",
                                            v.code
                                        )
                                        .unwrap();
                                    }
                                    code.push_str("} ");
                                    if !else_list.is_empty() {
                                        code.push_str("else { ");
                                        for el in else_list {
                                            let v = self.emit_expr(el, Some(TKind::Num))?;
                                            if v.kind != TKind::Num {
                                                return None;
                                            }
                                            write!(
                                                code,
                                                "if let Some(x) = {} {{ acc = Some(match acc {{ Some(a) => dec_add_opt(Some(a), Some(x)).unwrap_or(a), None => x }}); }} ",
                                                v.code
                                            )
                                            .unwrap();
                                        }
                                        code.push_str("} ");
                                    }
                                }
                                Node::List(l) => {
                                    for el in &l.elements {
                                        let v = self.emit_expr(el, Some(TKind::Num))?;
                                        if v.kind != TKind::Num {
                                            return None;
                                        }
                                        write!(
                                            code,
                                            "if let Some(x) = {} {{ acc = Some(match acc {{ Some(a) => dec_add_opt(Some(a), Some(x)).unwrap_or(a), None => x }}); }} ",
                                            v.code
                                        )
                                        .unwrap();
                                    }
                                }
                                _ => {
                                    let v = self.emit_expr(item, Some(TKind::Num))?;
                                    if v.kind != TKind::Num {
                                        return None;
                                    }
                                    write!(
                                        code,
                                        "if let Some(x) = {} {{ acc = Some(match acc {{ Some(a) => dec_add_opt(Some(a), Some(x)).unwrap_or(a), None => x }}); }} ",
                                        v.code
                                    )
                                    .unwrap();
                                }
                            }
                        }
                        code.push_str("acc }");
                        return Some(TypedExpr {
                            kind: TKind::Num,
                            code,
                        });
                    }
                }
                None
            }
            _ => None,
        }
    }

    fn emit_table(&mut self, table: &'model DmnIrDecisionTable, hint: Option<TKind>) -> Option<TypedExpr> {
        // Support single-output UNIQUE (1), FIRST (2), ANY (3) tables
        if !matches!(table.hit_policy, 1 | 2 | 3) || table.outputs.len() != 1 || table.rules.is_empty() {
            return None;
        }
        let out_kind = DmnIrScalarType::try_from(table.outputs[0].r#type)
            .ok()
            .and_then(|s| type_to_kind(Type::Scalar(s)))
            .or(hint)?;

        let mut src = String::from("{ ");
        let mut input_kinds = Vec::with_capacity(table.inputs.len());
        for (i, input) in table.inputs.iter().enumerate() {
            let in_hint = DmnIrScalarType::try_from(input.r#type)
                .ok()
                .and_then(|s| type_to_kind(Type::Scalar(s)));
            let emitted = self.emit_expr(input.expression.as_ref()?, in_hint)?;
            write!(src, "let t{i} = {}; ", emitted.code).unwrap();
            input_kinds.push(emitted.kind);
        }
        let default_code = if let Some(def) = &table.outputs[0].default_expression {
            self.emit_expr(def, Some(out_kind))?.code
        } else {
            "None".into()
        };

        for (r_idx, rule) in table.rules.iter().enumerate() {
            if rule.input_entries.len() != table.inputs.len() || rule.output_entries.len() != 1 {
                return None;
            }
            let mut conds = Vec::new();
            for (i, group) in rule.input_entries.iter().enumerate() {
                let c = self.emit_unary_tests(group, i, input_kinds[i])?;
                if c != "true" {
                    conds.push(c);
                }
            }
            let cond = if conds.is_empty() {
                "true".to_string()
            } else {
                conds.join(" && ")
            };
            let out_val = self.emit_expr(&rule.output_entries[0], Some(out_kind))?;
            if out_val.kind != out_kind {
                return None;
            }
            if r_idx == 0 {
                write!(src, "if {cond} {{ {} }} ", out_val.code).unwrap();
            } else {
                write!(src, "else if {cond} {{ {} }} ", out_val.code).unwrap();
            }
        }
        write!(src, "else {{ {default_code} }} }}").unwrap();
        Some(TypedExpr {
            kind: out_kind,
            code: src,
        })
    }

    fn emit_unary_tests(&mut self, group: &'model DmnIrUnaryTests, col: usize, kind: TKind) -> Option<String> {
        if group.wildcard {
            return Some("true".into());
        }
        if group.tests.is_empty() {
            return None;
        }
        let mut alts = Vec::new();
        for t in &group.tests {
            match t.test.as_ref()? {
                dmn_ir_unary_test::Test::Comparison(comp) => {
                    let op = comp.operator;
                    let ep = self.emit_expr(comp.endpoint.as_ref()?, Some(kind))?;
                    if ep.kind != kind {
                        return None;
                    }
                    let expr = match (op, kind) {
                        (6, TKind::Bool) | (6, TKind::Str) => format!("(t{col} == {})", ep.code),
                        (7, TKind::Bool) | (7, TKind::Str) => format!("(t{col} != {})", ep.code),
                        (6, TKind::Num) => format!("(dec_eq_opt(t{col}, {}) == Some(true))", ep.code),
                        (7, TKind::Num) => format!("(dec_eq_opt(t{col}, {}) != Some(true))", ep.code),
                        (8, TKind::Num) => format!("(dec_cmp_opt(t{col}, {}).is_some_and(|o| o.is_lt()))", ep.code),
                        (9, TKind::Num) => format!("(dec_cmp_opt(t{col}, {}).is_some_and(|o| o.is_le()))", ep.code),
                        (10, TKind::Num) => format!("(dec_cmp_opt(t{col}, {}).is_some_and(|o| o.is_gt()))", ep.code),
                        (11, TKind::Num) => format!("(dec_cmp_opt(t{col}, {}).is_some_and(|o| o.is_ge()))", ep.code),
                        _ => return None,
                    };
                    alts.push(expr);
                }
                dmn_ir_unary_test::Test::Range(range) => {
                    if kind != TKind::Num {
                        return None;
                    }
                    let lo = self.emit_expr(range.lower.as_ref()?, Some(TKind::Num))?;
                    let hi = self.emit_expr(range.upper.as_ref()?, Some(TKind::Num))?;
                    alts.push(format!(
                        "dec_in_range(t{col}, {}, {}, {}, {})",
                        lo.code, hi.code, range.lower_inclusive, range.upper_inclusive
                    ));
                }
            }
        }
        let joined = format!("({})", alts.join(" || "));
        Some(if group.negated {
            format!("!{joined}")
        } else {
            joined
        })
    }
}

pub(super) fn try_generate<'a>(
    artifact: &'a DmnIrArtifact,
    types: &Types<'a>,
    declarations: &BTreeMap<Key<'a>, Declaration<'a>>,
    bkms: &BTreeMap<Key<'a>, bkms::Bkm<'a>>,
    slots: &BTreeMap<Key<'a>, usize>,
) -> Option<String> {
    // Generate typed structs and functions when all records/inputs/decisions use supported types.

    let mut rec_lt = Vec::with_capacity(types.records.len());
    let mut rec_field_names: Vec<Vec<(&'a str, String, TKind)>> = Vec::with_capacity(types.records.len());
    for (idx, rec) in types.records.iter().enumerate() {
        let mut visiting = HashSet::new();
        rec_lt.push(rec_needs_lt(idx, types, &mut visiting));
        let mut used = HashSet::new();
        let mut fields = Vec::with_capacity(rec.fields.len());
        for &(fname, fty) in &rec.fields {
            let fkind = type_to_kind(fty)?;
            fields.push((fname, unique_ident(fname, &mut used), fkind));
        }
        rec_field_names.push(fields);
    }

    // Map input keys -> (sanitized field name, TKind)
    let mut input_name_lookup: BTreeMap<Key<'a>, &'a str> = BTreeMap::new();
    for model in &artifact.models {
        for input in &model.inputs {
            if let Some(id) = &input.identity {
                input_name_lookup.insert((model.namespace.as_str(), id.id.as_str()), id.name.as_str());
            }
        }
    }

    let mut used_in = HashSet::new();
    let mut input_fields = BTreeMap::new();
    let mut input_list = Vec::new();
    let mut inputs_need_lt = false;
    for (&k, decl) in declarations {
        if decl.decision.is_none() {
            let kind = type_to_kind(decl.ty)?;
            if kind == TKind::Str || matches!(kind, TKind::Rec(i) if rec_lt[i]) {
                inputs_need_lt = true;
            }
            let raw = input_name_lookup.get(&k).copied().unwrap_or(k.1);
            let ident = unique_ident(raw, &mut used_in);
            input_fields.insert(k, (ident.clone(), kind));
            input_list.push((ident, kind));
        }
    }

    // Emit each decision in topological order
    let mut used_out = HashSet::new();
    let mut decision_entries: Vec<(Key<'a>, usize, String, TKind, String, Vec<Key<'a>>)> = Vec::new();
    let mut outputs_need_lt = false;
    let mut serial = 0usize;
    for reference in &artifact.evaluation_order {
        let k = key(reference);
        let decl = declarations.get(&k)?;
        let dec = decl.decision?;
        let dkind = type_to_kind(decl.ty)?;
        if dkind == TKind::Str || matches!(dkind, TKind::Rec(i) if rec_lt[i]) {
            outputs_need_lt = true;
        }
        let raw_name = dec
            .identity
            .as_ref()
            .map(|i| i.name.as_str())
            .unwrap_or(k.1);
        let ident = unique_ident(raw_name, &mut used_out);
        let mut emitter = TypedEmitter {
            types,
            declarations,
            bkms,
            slots,
            input_fields: &input_fields,
            rec_field_names: &rec_field_names,
            rec_lt: &rec_lt,
            locals: BTreeMap::new(),
            serial,
            namespace: k.0,
        };
        let emitted = if let Some(table) = &dec.decision_table {
            emitter.emit_table(table, Some(dkind))?
        } else {
            emitter.emit_expr(dec.expression.as_ref()?, Some(dkind))?
        };
        serial = emitter.serial;
        if emitted.kind != dkind {
            return None;
        }
        let deps: Vec<Key<'a>> = dec.dependencies.iter().map(key).collect();
        decision_entries.push((k, slots[&k], ident, dkind, emitted.code, deps));
    }

    let mut out = String::new();
    out.push_str("\n#[allow(dead_code, unused_variables, unused_parens, clippy::all)]\npub mod typed {\n");
    out.push_str(TYPED_DEC_RUNTIME);

    // Emit Rec structs
    for (idx, fields) in rec_field_names.iter().enumerate() {
        let lt = if rec_lt[idx] { "<'a>" } else { "" };
        writeln!(out, "    #[derive(Clone, Copy, Debug, Default)]\n    pub struct Rec{idx}{lt} {{").unwrap();
        for &(_, ref fname, fkind) in fields {
            writeln!(out, "        pub {fname}: {},", rust_type(fkind, &rec_lt)).unwrap();
        }
        out.push_str("    }\n");
    }

    // Emit Inputs & Outputs structs
    let in_lt = if inputs_need_lt { "<'a>" } else { "" };
    writeln!(out, "    #[derive(Clone, Copy, Debug, Default)]\n    pub struct Inputs{in_lt} {{").unwrap();
    for (fname, fkind) in &input_list {
        writeln!(out, "        pub {fname}: {},", rust_type(*fkind, &rec_lt)).unwrap();
    }
    out.push_str("    }\n");

    let out_lt = if outputs_need_lt { "<'a>" } else { "" };
    writeln!(out, "    #[derive(Clone, Copy, Debug, Default)]\n    pub struct Outputs{out_lt} {{").unwrap();
    for (_, _, dname, dkind, _, _) in &decision_entries {
        writeln!(out, "        pub {dname}: {},", rust_type(*dkind, &rec_lt)).unwrap();
    }
    out.push_str("    }\n");

    // Emit full evaluate()
    let fn_lt = if inputs_need_lt || outputs_need_lt { "<'a>" } else { "" };
    writeln!(out, "    #[inline]\n    pub fn evaluate{fn_lt}(inputs: &Inputs{in_lt}) -> Outputs{out_lt} {{").unwrap();
    for (_, slot, _, _, code, _) in &decision_entries {
        writeln!(out, "        let v{slot} = {code};").unwrap();
    }
    out.push_str("        Outputs {\n");
    for (_, slot, dname, _, _, _) in &decision_entries {
        writeln!(out, "            {dname}: v{slot},").unwrap();
    }
    out.push_str("        }\n    }\n");

    // Emit demand-driven per-decision evaluators evaluate_<decision>()
    let dep_map: BTreeMap<Key<'a>, usize> = decision_entries
        .iter()
        .enumerate()
        .map(|(i, e)| (e.0, i))
        .collect();
    for (target_idx, (_, target_slot, target_name, target_kind, _, _)) in decision_entries.iter().enumerate() {
        let mut needed = HashSet::new();
        let mut stack = vec![target_idx];
        while let Some(cur) = stack.pop() {
            if needed.insert(cur) {
                for dep_k in &decision_entries[cur].5 {
                    if let Some(&dep_idx) = dep_map.get(dep_k) {
                        stack.push(dep_idx);
                    }
                }
            }
        }
        let ret_needs_lt = *target_kind == TKind::Str || matches!(*target_kind, TKind::Rec(i) if rec_lt[i]);
        let dfn_lt = if inputs_need_lt || ret_needs_lt { "<'a>" } else { "" };
        writeln!(
            out,
            "    #[inline]\n    pub fn evaluate_{target_name}{dfn_lt}(inputs: &Inputs{in_lt}) -> {} {{",
            rust_type(*target_kind, &rec_lt)
        )
        .unwrap();
        for (i, (_, slot, _, _, code, _)) in decision_entries.iter().enumerate() {
            if needed.contains(&i) {
                writeln!(out, "        let v{slot} = {code};").unwrap();
            }
        }
        writeln!(out, "        v{target_slot}\n    }}").unwrap();
    }

    out.push_str("}\n");
    Some(out)
}

const TYPED_DEC_RUNTIME: &str = r#"
    use std::cmp::Ordering;

    #[derive(Clone, Copy, Debug)]
    pub struct Dec {
        pub m: i128,
        pub s: i32,
    }

    impl Dec {
        #[inline(always)]
        pub const fn new(m: i128, s: i32) -> Self {
            Self { m, s }
        }
    }

    const POW10: [i128; 38] = [
        1, 10, 100, 1_000, 10_000, 100_000, 1_000_000, 10_000_000, 100_000_000,
        1_000_000_000, 10_000_000_000, 100_000_000_000, 1_000_000_000_000,
        10_000_000_000_000, 100_000_000_000_000, 1_000_000_000_000_000,
        10_000_000_000_000_000, 100_000_000_000_000_000, 1_000_000_000_000_000_000,
        10_000_000_000_000_000_000, 100_000_000_000_000_000_000,
        1_000_000_000_000_000_000_000, 10_000_000_000_000_000_000_000,
        100_000_000_000_000_000_000_000, 1_000_000_000_000_000_000_000_000,
        10_000_000_000_000_000_000_000_000, 100_000_000_000_000_000_000_000_000,
        1_000_000_000_000_000_000_000_000_000, 10_000_000_000_000_000_000_000_000_000,
        100_000_000_000_000_000_000_000_000_000, 1_000_000_000_000_000_000_000_000_000_000,
        10_000_000_000_000_000_000_000_000_000_000, 100_000_000_000_000_000_000_000_000_000_000,
        1_000_000_000_000_000_000_000_000_000_000_000,
        10_000_000_000_000_000_000_000_000_000_000_000,
        100_000_000_000_000_000_000_000_000_000_000_000,
        1_000_000_000_000_000_000_000_000_000_000_000_000,
        10_000_000_000_000_000_000_000_000_000_000_000_000,
    ];

    #[inline(always)]
    fn dec_neg(a: Dec) -> Dec {
        Dec { m: -a.m, s: a.s }
    }

    #[inline(always)]
    fn dec_cmp(a: Dec, b: Dec) -> Ordering {
        if a.s == b.s {
            return a.m.cmp(&b.m);
        }
        if a.m == 0 && b.m == 0 {
            return Ordering::Equal;
        }
        let s = a.s.max(b.s);
        let dl = (s - a.s) as usize;
        let dr = (s - b.s) as usize;
        if dl < POW10.len() && dr < POW10.len() {
            if let (Some(am), Some(bm)) = (a.m.checked_mul(POW10[dl]), b.m.checked_mul(POW10[dr])) {
                return am.cmp(&bm);
            }
        }
        // Fallback via f64 order when extreme scale difference
        let af = (a.m as f64) * 10f64.powi(-a.s);
        let bf = (b.m as f64) * 10f64.powi(-b.s);
        af.total_cmp(&bf)
    }

    #[inline(always)]
    fn dec_cmp_opt(a: Option<Dec>, b: Option<Dec>) -> Option<Ordering> {
        Some(dec_cmp(a?, b?))
    }

    #[inline(always)]
    fn dec_eq_opt(a: Option<Dec>, b: Option<Dec>) -> Option<bool> {
        match (a, b) {
            (None, None) => Some(true),
            (None, _) | (_, None) => Some(false),
            (Some(x), Some(y)) => Some(dec_cmp(x, y).is_eq()),
        }
    }

    #[inline(always)]
    fn dec_in_range(c: Option<Dec>, lo: Option<Dec>, hi: Option<Dec>, li: bool, hi_inc: bool) -> bool {
        let (Some(c), Some(lo), Some(hi)) = (c, lo, hi) else {
            return false;
        };
        let lo_ok = if li { dec_cmp(c, lo).is_ge() } else { dec_cmp(c, lo).is_gt() };
        let hi_ok = if hi_inc { dec_cmp(c, hi).is_le() } else { dec_cmp(c, hi).is_lt() };
        lo_ok && hi_ok
    }

    #[inline(always)]
    fn dec_add_opt(a: Option<Dec>, b: Option<Dec>) -> Option<Dec> {
        let (a, b) = (a?, b?);
        let s = a.s.max(b.s);
        let dl = (s - a.s) as usize;
        let dr = (s - b.s) as usize;
        if dl < POW10.len() && dr < POW10.len() {
            if let (Some(am), Some(bm)) = (a.m.checked_mul(POW10[dl]), b.m.checked_mul(POW10[dr])) {
                if let Some(sum) = am.checked_add(bm) {
                    return Some(Dec { m: sum, s });
                }
            }
        }
        None
    }

    #[inline(always)]
    fn dec_sub_opt(a: Option<Dec>, b: Option<Dec>) -> Option<Dec> {
        let (a, b) = (a?, b?);
        let s = a.s.max(b.s);
        let dl = (s - a.s) as usize;
        let dr = (s - b.s) as usize;
        if dl < POW10.len() && dr < POW10.len() {
            if let (Some(am), Some(bm)) = (a.m.checked_mul(POW10[dl]), b.m.checked_mul(POW10[dr])) {
                if let Some(diff) = am.checked_sub(bm) {
                    return Some(Dec { m: diff, s });
                }
            }
        }
        None
    }

    #[inline]
    fn mul_u128_wide(a: u128, b: u128) -> (u128, u128) {
        let a_lo = a as u64 as u128;
        let a_hi = (a >> 64) as u64 as u128;
        let b_lo = b as u64 as u128;
        let b_hi = (b >> 64) as u64 as u128;
        let ll = a_lo * b_lo;
        let lh = a_lo * b_hi;
        let hl = a_hi * b_lo;
        let hh = a_hi * b_hi;
        let mid = (ll >> 64) + (lh as u64 as u128) + (hl as u64 as u128);
        let lo = (ll & 0xFFFF_FFFF_FFFF_FFFF) | (mid << 64);
        let hi = hh + (lh >> 64) + (hl >> 64) + (mid >> 64);
        (hi, lo)
    }

    #[inline]
    fn div_u256_by_u64(hi: u128, lo: u128, d: u64) -> (u128, u128, u64) {
        let d128 = d as u128;
        let (q_hi, r_hi) = if hi < d128 {
            (0, hi)
        } else {
            let q = hi / d128;
            (q, hi - q * d128)
        };
        let lo_hi = (r_hi << 64) | (lo >> 64);
        let q_lo_hi = lo_hi / d128;
        let r_lo_hi = lo_hi - q_lo_hi * d128;
        let lo_lo = (r_lo_hi << 64) | (lo & 0xFFFF_FFFF_FFFF_FFFF);
        let q_lo_lo = lo_lo / d128;
        let rem = (lo_lo - q_lo_lo * d128) as u64;
        (q_hi, (q_lo_hi << 64) | q_lo_lo, rem)
    }

    #[inline]
    fn mul_u128_trim34(a: u128, a_scale: i32, b: u128, b_scale: i32) -> (u128, i32) {
        const TEN34: u128 = 10_000_000_000_000_000_000_000_000_000_000_000;
        let mut scale = a_scale + b_scale;
        if a == 0 || b == 0 {
            return (0, scale);
        }
        if let Some(p) = a.checked_mul(b) {
            if p < TEN34 {
                return (p, scale);
            }
        }
        let (mut hi, mut lo) = mul_u128_wide(a, b);
        let mut sticky = false;
        while hi >= 100_000_000_000_000 {
            let (nh, nl, rem) = div_u256_by_u64(hi, lo, 1_000_000_000_000_000_000);
            hi = nh;
            lo = nl;
            scale -= 18;
            sticky |= rem != 0;
        }
        while hi >= 100_000 {
            let (nh, nl, rem) = div_u256_by_u64(hi, lo, 1_000_000_000);
            hi = nh;
            lo = nl;
            scale -= 9;
            sticky |= rem != 0;
        }
        while hi > 0 {
            let (nh, nl, rem) = div_u256_by_u64(hi, lo, 10_000);
            hi = nh;
            lo = nl;
            scale -= 4;
            sticky |= rem != 0;
        }
        if lo >= TEN34 {
            let excess = (u128_digits(lo) - 34) as usize;
            let d = POW10[excess] as u128;
            let mut q = lo / d;
            let r = lo - q * d;
            let half = d >> 1;
            scale -= excess as i32;
            if r > half || (r == half && (sticky || (q & 1) == 1)) {
                q += 1;
                if q == TEN34 {
                    q /= 10;
                    scale -= 1;
                }
            }
            (q, scale)
        } else {
            (lo, scale)
        }
    }

    #[inline(always)]
    fn dec_mul_opt(a: Option<Dec>, b: Option<Dec>) -> Option<Dec> {
        let (a, b) = (a?, b?);
        if let Some(prod) = a.m.checked_mul(b.m) {
            return Some(Dec { m: prod, s: a.s + b.s });
        }
        let neg = (a.m < 0) ^ (b.m < 0);
        let (u, s) = mul_u128_trim34(a.m.unsigned_abs(), a.s, b.m.unsigned_abs(), b.s);
        Some(Dec { m: if neg && u != 0 { -(u as i128) } else { u as i128 }, s })
    }

    #[inline]
    fn u128_digits(v: u128) -> i32 {
        if v == 0 { return 1; }
        let mut lo = 0usize;
        let mut hi = POW10.len();
        while lo + 1 < hi {
            let mid = (lo + hi) / 2;
            if v >= POW10[mid] as u128 { lo = mid; } else { hi = mid; }
        }
        (lo + 1) as i32
    }

    #[inline]
    fn dec_div_opt(a: Option<Dec>, b: Option<Dec>) -> Option<Dec> {
        const PRECISION: usize = 34;
        const TEN34: u128 = 10_000_000_000_000_000_000_000_000_000_000_000;
        let (a, b) = (a?, b?);
        if b.m == 0 {
            return None;
        }
        let preferred_scale = a.s - b.s;
        if a.m == 0 {
            return Some(Dec { m: 0, s: preferred_scale });
        }
        let neg = (a.m < 0) ^ (b.m < 0);
        let mut rem = a.m.unsigned_abs();
        let mut div = b.m.unsigned_abs();
        let mut exponent = u128_digits(rem) - u128_digits(div);
        if exponent >= 0 {
            div = div.checked_mul(POW10[exponent as usize] as u128)?;
        } else {
            rem = rem.checked_mul(POW10[(-exponent) as usize] as u128)?;
        }
        if rem < div {
            rem = rem.checked_mul(10)?;
            exponent -= 1;
        }
        let mut m: u128 = rem / div;
        rem -= m * div;
        let mut dlen = 1usize;
        let fast_9 = div <= u128::MAX / 1_000_000_000;
        let fast_5 = div <= u128::MAX / 100_000;
        let fast_4 = div <= u128::MAX / 10_000;
        while dlen < PRECISION && rem != 0 {
            if fast_9 && dlen + 9 <= PRECISION {
                rem *= 1_000_000_000;
                let q = rem / div;
                rem -= q * div;
                m = m * 1_000_000_000 + q;
                dlen += 9;
            } else if fast_5 && dlen + 5 <= PRECISION {
                rem *= 100_000;
                let q = rem / div;
                rem -= q * div;
                m = m * 100_000 + q;
                dlen += 5;
            } else if fast_4 && dlen + 4 <= PRECISION {
                rem *= 10_000;
                let q = rem / div;
                rem -= q * div;
                m = m * 10_000 + q;
                dlen += 4;
            } else {
                rem *= 10;
                let q = rem / div;
                rem -= q * div;
                m = m * 10 + q;
                dlen += 1;
            }
        }
        let mut scale = preferred_scale + dlen as i32 - 1 - exponent;
        if rem != 0 {
            // Round half-to-even at 34 digits using exact remainder comparison
            let rem2 = rem.checked_mul(2);
            let round_up = match rem2 {
                Some(r2) => r2 > div || (r2 == div && (m & 1) == 1),
                None => true,
            };
            if round_up {
                m += 1;
                if m == TEN34 {
                    m /= 10;
                    scale -= 1;
                }
            }
        } else if preferred_scale > scale {
            let padding = ((preferred_scale - scale) as usize).min(PRECISION - dlen);
            if padding > 0 {
                m *= POW10[padding] as u128;
                scale += padding as i32;
            }
        }
        Some(Dec { m: if neg && m != 0 { -(m as i128) } else { m as i128 }, s: scale })
    }

    #[inline]
    fn dec_pow_opt(base: Option<Dec>, exp: Option<Dec>) -> Option<Dec> {
        let (base, exp) = (base?, exp?);
        let mut em = exp.m;
        let mut es = exp.s;
        while es > 0 && em % 10 == 0 {
            em /= 10;
            es -= 1;
        }
        if es != 0 {
            return None;
        }
        let e_i64 = i64::try_from(em).ok()?;
        if e_i64 == 0 {
            return Some(Dec::new(1, 0));
        }
        let (positive_exp, invert) = if e_i64 < 0 {
            (e_i64.unsigned_abs(), true)
        } else {
            (e_i64 as u64, false)
        };
        let mut base_u = base.m.unsigned_abs();
        let mut base_s = base.s;
        let mut acc_u: u128 = 1;
        let mut acc_s: i32 = 0;
        let mut e = positive_exp;
        let res_neg = base.m < 0 && (positive_exp % 2 == 1);
        while e > 0 {
            if e % 2 == 1 {
                (acc_u, acc_s) = mul_u128_trim34(acc_u, acc_s, base_u, base_s);
            }
            e /= 2;
            if e > 0 {
                (base_u, base_s) = mul_u128_trim34(base_u, base_s, base_u, base_s);
            }
        }
        let acc = Dec { m: if res_neg && acc_u != 0 { -(acc_u as i128) } else { acc_u as i128 }, s: acc_s };
        if invert {
            dec_div_opt(Some(Dec::new(1, 0)), Some(acc))
        } else {
            Some(acc)
        }
    }

    #[inline(always)]
    fn feel_and_b(a: Option<bool>, b: Option<bool>) -> Option<bool> {
        match (a, b) {
            (Some(false), _) | (_, Some(false)) => Some(false),
            (Some(true), Some(true)) => Some(true),
            _ => None,
        }
    }

    #[inline(always)]
    fn feel_or_b(a: Option<bool>, b: Option<bool>) -> Option<bool> {
        match (a, b) {
            (Some(true), _) | (_, Some(true)) => Some(true),
            (Some(false), Some(false)) => Some(false),
            _ => None,
        }
    }
"#;
