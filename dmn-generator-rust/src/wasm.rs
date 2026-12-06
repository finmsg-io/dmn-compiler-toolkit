//! Zero-dependency WebAssembly (`wasm32-unknown-unknown` / WASI) ABI emitter
//! for generated Rust DMN crates (`R15-03` / `IDEA-010`).

use crate::proto::DmnIrArtifact;

/// Emits a zero-dependency `pub mod wasm_abi` exposing linear-memory C-ABI
/// functions (`dmn_alloc`, `dmn_dealloc`, `dmn_eval_json`) that accept and
/// return UTF-8 JSON without requiring `serde` or `wasm-bindgen`.
pub fn emit_wasm_abi_module(artifact: &DmnIrArtifact) -> String {
    let root_ns = &artifact.root_model_namespace;
    let mut input_entries = String::new();
    let mut decision_entries = String::new();

    for model in &artifact.models {
        if model.namespace != *root_ns {
            continue;
        }
        for inp in &model.inputs {
            if let Some(id) = &inp.identity {
                input_entries.push_str(&format!(
                    "        ({:?}, {:?}, {:?}),\n",
                    id.name, model.namespace, id.id
                ));
            }
        }
        for dec in &model.decisions {
            if let Some(id) = &dec.identity {
                decision_entries.push_str(&format!(
                    "        ({:?}, {:?}, {:?}),\n",
                    id.name, model.namespace, id.id
                ));
            }
        }
    }

    let mut out = String::new();
    out.push_str("\n#[allow(dead_code, unused_variables, clippy::all)]\npub mod wasm_abi {\n");
    out.push_str("    use super::{evaluate, Coeff, Value};\n");
    out.push_str("    use std::collections::BTreeMap;\n\n");
    out.push_str("    const ROOT_INPUTS: &[(&str, &str, &str)] = &[\n");
    out.push_str(&input_entries);
    out.push_str("    ];\n\n");
    out.push_str("    const ROOT_DECISIONS: &[(&str, &str, &str)] = &[\n");
    out.push_str(&decision_entries);
    out.push_str("    ];\n\n");
    out.push_str(WASM_ABI_RUNTIME);
    out.push_str("}\n");
    out
}

/// Ready-to-use Node.js / Browser ES module wrapper for the generated `.wasm` binary.
pub const WASM_HOST_MJS: &str = r#"// Minimal zero-dependency ES module host for FinMsg DMN WebAssembly (`--target wasm`).
// Works in Node.js 18+, Deno, Bun, Cloudflare Workers, and modern browsers.

export async function loadDmnWasm(wasmBytes) {
  const { instance } = await WebAssembly.instantiate(wasmBytes, {});
  const { memory, dmn_alloc, dmn_dealloc, dmn_eval_json } = instance.exports;
  const encoder = new TextEncoder();
  const decoder = new TextDecoder("utf-8");

  return {
    evaluate(inputsObj) {
      const inBytes = encoder.encode(JSON.stringify(inputsObj ?? {}));
      const inPtr = dmn_alloc(inBytes.length);
      new Uint8Array(memory.buffer, inPtr, inBytes.length).set(inBytes);
      const packed = dmn_eval_json(inPtr, inBytes.length);
      dmn_dealloc(inPtr, inBytes.length);

      const outPtr = Number(packed >> 32n);
      const outLen = Number(packed & 0xffffffffn);
      const outJson = decoder.decode(new Uint8Array(memory.buffer, outPtr, outLen));
      dmn_dealloc(outPtr, outLen);

      const parsed = JSON.parse(outJson);
      if (!parsed.ok) {
        throw new Error(parsed.error || "DMN Wasm evaluation failed");
      }
      return parsed.outputs;
    }
  };
}
"#;

const WASM_ABI_RUNTIME: &str = r#"    #[unsafe(no_mangle)]
    pub extern "C" fn dmn_alloc(len: usize) -> *mut u8 {
        let mut buf = Vec::<u8>::with_capacity(len.max(1));
        let ptr = buf.as_mut_ptr();
        std::mem::forget(buf);
        ptr
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "C" fn dmn_dealloc(ptr: *mut u8, len: usize) {
        if !ptr.is_null() {
            unsafe {
                let _ = Vec::from_raw_parts(ptr, 0, len.max(1));
            }
        }
    }

    /// Evaluates a UTF-8 JSON object of input name -> value, returning a packed
    /// `u64` (`(out_ptr << 32) | out_len`) pointing to a UTF-8 JSON response
    /// `{"ok":true,"outputs":{...}}` or `{"ok":false,"error":"..."}`.
    /// Caller frees the returned buffer via `dmn_dealloc(out_ptr, out_len)`.
    #[unsafe(no_mangle)]
    pub unsafe extern "C" fn dmn_eval_json(in_ptr: *const u8, in_len: usize) -> u64 {
        let input_slice = if in_ptr.is_null() || in_len == 0 {
            b"{}"
        } else {
            unsafe { std::slice::from_raw_parts(in_ptr, in_len) }
        };
        let response = eval_json_str(std::str::from_utf8(input_slice).unwrap_or("{}"));
        let bytes = response.into_bytes();
        let len = bytes.len();
        let out_ptr = dmn_alloc(len);
        unsafe {
            std::ptr::copy_nonoverlapping(bytes.as_ptr(), out_ptr, len);
        }
        ((out_ptr as u64) << 32) | (len as u64)
    }

    pub fn eval_json_str(json_input: &str) -> String {
        let parsed = match parse_json(json_input) {
            Ok(Value::Record(map)) => map,
            Ok(_) => return error_json("Root JSON payload must be an object"),
            Err(msg) => return error_json(msg),
        };

        let mut inputs: BTreeMap<(&'static str, &'static str), Value> = BTreeMap::new();
        for &(name, ns, id) in ROOT_INPUTS {
            if let Some(v) = parsed.get(name).or_else(|| parsed.get(id)) {
                inputs.insert((ns, id), v.clone());
            }
        }

        match evaluate(&inputs) {
            Ok(out_map) => {
                let mut out = String::from("{\"ok\":true,\"outputs\":{");
                let mut first = true;
                for &(name, ns, id) in ROOT_DECISIONS {
                    if let Some(val) = out_map.get(&(ns, id)) {
                        if !first {
                            out.push(',');
                        }
                        first = false;
                        write_json_string(&mut out, name);
                        out.push(':');
                        write_json_value(&mut out, val);
                    }
                }
                out.push_str("}}");
                out
            }
            Err(err) => error_json(&format!("{err:?}")),
        }
    }

    fn error_json(msg: &str) -> String {
        let mut s = String::from("{\"ok\":false,\"error\":");
        write_json_string(&mut s, msg);
        s.push('}');
        s
    }

    fn write_json_string(out: &mut String, s: &str) {
        out.push('"');
        for ch in s.chars() {
            match ch {
                '"' => out.push_str("\\\""),
                '\\' => out.push_str("\\\\"),
                '\n' => out.push_str("\\n"),
                '\r' => out.push_str("\\r"),
                '\t' => out.push_str("\\t"),
                c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
                c => out.push(c),
            }
        }
        out.push('"');
    }

    fn write_json_number(out: &mut String, coeff: &str, scale: i32) {
        let (neg, digits) = match coeff.strip_prefix('-') {
            Some(rest) => (true, rest),
            None => (false, coeff),
        };
        if digits.is_empty() || digits == "0" {
            out.push('0');
            return;
        }
        if neg {
            out.push('-');
        }
        if scale <= 0 {
            out.push_str(digits);
            for _ in 0..(-scale) {
                out.push('0');
            }
        } else {
            let s = scale as usize;
            if digits.len() <= s {
                out.push_str("0.");
                for _ in 0..(s - digits.len()) {
                    out.push('0');
                }
                out.push_str(digits);
            } else {
                let split = digits.len() - s;
                out.push_str(&digits[..split]);
                out.push('.');
                out.push_str(&digits[split..]);
            }
        }
    }

    fn write_json_value(out: &mut String, val: &Value) {
        match val {
            Value::Null => out.push_str("null"),
            Value::Boolean(b) => out.push_str(if *b { "true" } else { "false" }),
            Value::Number { coefficient, scale } => write_json_number(out, coefficient.as_str(), *scale),
            Value::Text(s) => write_json_string(out, s.as_str()),
            Value::Date { year, month, day } => {
                write_json_string(out, &format!("{year:04}-{month:02}-{day:02}"));
            }
            Value::Time(s) | Value::DateTime(s) | Value::Duration(s) => {
                write_json_string(out, s.as_str())
            }
            Value::List(items) => {
                out.push('[');
                for (i, item) in items.iter().enumerate() {
                    if i > 0 {
                        out.push(',');
                    }
                    write_json_value(out, item);
                }
                out.push(']');
            }
            Value::Record(map) => {
                out.push('{');
                for (i, (k, v)) in map.iter().enumerate() {
                    if i > 0 {
                        out.push(',');
                    }
                    write_json_string(out, k);
                    out.push(':');
                    write_json_value(out, v);
                }
                out.push('}');
            }
            _ => out.push_str("null"),
        }
    }

    struct JsonParser<'a> {
        bytes: &'a [u8],
        pos: usize,
    }

    fn parse_json(input: &str) -> Result<Value, &'static str> {
        let mut p = JsonParser { bytes: input.as_bytes(), pos: 0 };
        let val = p.parse_value()?;
        p.skip_ws();
        if p.pos != p.bytes.len() {
            return Err("Trailing characters after JSON value");
        }
        Ok(val)
    }

    impl<'a> JsonParser<'a> {
        fn skip_ws(&mut self) {
            while self.pos < self.bytes.len() && matches!(self.bytes[self.pos], b' ' | b'\n' | b'\r' | b'\t') {
                self.pos += 1;
            }
        }

        fn peek(&self) -> Option<u8> {
            self.bytes.get(self.pos).copied()
        }

        fn parse_value(&mut self) -> Result<Value, &'static str> {
            self.skip_ws();
            match self.peek() {
                Some(b'{') => self.parse_object(),
                Some(b'[') => self.parse_array(),
                Some(b'"') => Ok(Value::Text(Coeff::from(self.parse_string()?))),
                Some(b't') => {
                    self.expect_bytes(b"true")?;
                    Ok(Value::Boolean(true))
                }
                Some(b'f') => {
                    self.expect_bytes(b"false")?;
                    Ok(Value::Boolean(false))
                }
                Some(b'n') => {
                    self.expect_bytes(b"null")?;
                    Ok(Value::Null)
                }
                Some(b'-' | b'0'..=b'9') => self.parse_number(),
                _ => Err("Unexpected token in JSON"),
            }
        }

        fn expect_bytes(&mut self, expected: &[u8]) -> Result<(), &'static str> {
            if self.bytes[self.pos..].starts_with(expected) {
                self.pos += expected.len();
                Ok(())
            } else {
                Err("Invalid JSON literal")
            }
        }

        fn parse_object(&mut self) -> Result<Value, &'static str> {
            self.pos += 1; // '{'
            let mut map = BTreeMap::new();
            self.skip_ws();
            if self.peek() == Some(b'}') {
                self.pos += 1;
                return Ok(Value::Record(map));
            }
            loop {
                self.skip_ws();
                let key = self.parse_string()?;
                self.skip_ws();
                if self.peek() != Some(b':') {
                    return Err("Expected ':' in JSON object");
                }
                self.pos += 1;
                let val = self.parse_value()?;
                map.insert(key, val);
                self.skip_ws();
                match self.peek() {
                    Some(b',') => self.pos += 1,
                    Some(b'}') => {
                        self.pos += 1;
                        return Ok(Value::Record(map));
                    }
                    _ => return Err("Expected ',' or '}' in JSON object"),
                }
            }
        }

        fn parse_array(&mut self) -> Result<Value, &'static str> {
            self.pos += 1; // '['
            let mut items = Vec::new();
            self.skip_ws();
            if self.peek() == Some(b']') {
                self.pos += 1;
                return Ok(Value::List(items));
            }
            loop {
                items.push(self.parse_value()?);
                self.skip_ws();
                match self.peek() {
                    Some(b',') => self.pos += 1,
                    Some(b']') => {
                        self.pos += 1;
                        return Ok(Value::List(items));
                    }
                    _ => return Err("Expected ',' or ']' in JSON array"),
                }
            }
        }

        fn parse_string(&mut self) -> Result<String, &'static str> {
            if self.peek() != Some(b'"') {
                return Err("Expected '\"'");
            }
            self.pos += 1;
            let mut out = String::new();
            while self.pos < self.bytes.len() {
                let b = self.bytes[self.pos];
                self.pos += 1;
                if b == b'"' {
                    return Ok(out);
                }
                if b == b'\\' {
                    let esc = *self.bytes.get(self.pos).ok_or("Unterminated escape")?;
                    self.pos += 1;
                    match esc {
                        b'"' => out.push('"'),
                        b'\\' => out.push('\\'),
                        b'/' => out.push('/'),
                        b'n' => out.push('\n'),
                        b'r' => out.push('\r'),
                        b't' => out.push('\t'),
                        b'b' => out.push('\u{0008}'),
                        b'f' => out.push('\u{000C}'),
                        b'u' => {
                            if self.pos + 4 > self.bytes.len() {
                                return Err("Invalid \\u escape");
                            }
                            let hex = std::str::from_utf8(&self.bytes[self.pos..self.pos + 4])
                                .map_err(|_| "Invalid hex")?;
                            let code = u32::from_str_radix(hex, 16).map_err(|_| "Invalid hex")?;
                            self.pos += 4;
                            if let Some(ch) = char::from_u32(code) {
                                out.push(ch);
                            }
                        }
                        _ => return Err("Unknown JSON escape"),
                    }
                } else {
                    let start = self.pos - 1;
                    while self.pos < self.bytes.len()
                        && self.bytes[self.pos] != b'"'
                        && self.bytes[self.pos] != b'\\'
                    {
                        self.pos += 1;
                    }
                    let chunk = std::str::from_utf8(&self.bytes[start..self.pos])
                        .map_err(|_| "Invalid UTF-8 in JSON string")?;
                    out.push_str(chunk);
                }
            }
            Err("Unterminated JSON string")
        }

        fn parse_number(&mut self) -> Result<Value, &'static str> {
            let start = self.pos;
            if self.peek() == Some(b'-') {
                self.pos += 1;
            }
            while self.pos < self.bytes.len() && self.bytes[self.pos].is_ascii_digit() {
                self.pos += 1;
            }
            if self.peek() == Some(b'.') {
                self.pos += 1;
                while self.pos < self.bytes.len() && self.bytes[self.pos].is_ascii_digit() {
                    self.pos += 1;
                }
            }
            if matches!(self.peek(), Some(b'e' | b'E')) {
                self.pos += 1;
                if matches!(self.peek(), Some(b'+' | b'-')) {
                    self.pos += 1;
                }
                while self.pos < self.bytes.len() && self.bytes[self.pos].is_ascii_digit() {
                    self.pos += 1;
                }
            }
            let raw = std::str::from_utf8(&self.bytes[start..self.pos]).map_err(|_| "Invalid number")?;
            let (neg, body) = match raw.strip_prefix('-') {
                Some(r) => (true, r),
                None => (false, raw),
            };
            let (mantissa, exp) = match body.find(['e', 'E']) {
                Some(idx) => {
                    let e: i32 = body[idx + 1..].parse().map_err(|_| "Invalid exponent")?;
                    (&body[..idx], e)
                }
                None => (body, 0),
            };
            let (int_part, frac_part) = match mantissa.find('.') {
                Some(idx) => (&mantissa[..idx], &mantissa[idx + 1..]),
                None => (mantissa, ""),
            };
            let mut digits = format!("{int_part}{frac_part}");
            let trimmed = digits.trim_start_matches('0');
            if trimmed.is_empty() {
                return Ok(Value::Number { coefficient: Coeff::from("0"), scale: 0 });
            }
            digits = trimmed.to_string();
            let scale = (frac_part.len() as i32) - exp;
            let coeff_str = if neg { format!("-{digits}") } else { digits };
            Ok(Value::Number { coefficient: Coeff::from(coeff_str), scale })
        }
    }
"#;
