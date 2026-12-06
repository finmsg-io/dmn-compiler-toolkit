use super::typed::TKind;
use std::fmt::Write;

pub(super) fn generate_arrow_ffi(
    rec_field_names: &[Vec<(&str, String, TKind)>],
    rec_lt: &[bool],
    input_list: &[(&str, String, TKind)],
    inputs_need_lt: bool,
    decision_entries: &[(&str, String, TKind)],
    outputs_need_lt: bool,
) -> String {
    let mut out = String::new();
    out.push_str("\n#[allow(dead_code, unused_variables, unused_parens, clippy::all)]\npub mod arrow_ffi {\n");
    out.push_str("    use super::typed;\n");
    out.push_str(ARROW_FFI_RUNTIME);

    // Emit record reader helpers: read_rec{idx}
    for (idx, fields) in rec_field_names.iter().enumerate() {
        let lt = if rec_lt[idx] { "<'a>" } else { "" };
        writeln!(
            out,
            "    struct Rec{idx}Cols<'a> {{"
        )
        .unwrap();
        for (_, fname, fkind) in fields {
            writeln!(out, "        {fname}: {},", col_reader_type(*fkind)).unwrap();
        }
        out.push_str("        array: &'a ArrowArray,\n    }\n");

        writeln!(
            out,
            "    unsafe fn bind_rec{idx}<'a>(schema: &'a ArrowSchema, array: &'a ArrowArray) -> Result<Rec{idx}Cols<'a>, &'static str> {{\n        if !is_struct_format(schema) {{ return Err(\"expected Arrow struct for Rec{idx}\"); }}"
        )
        .unwrap();
        for &(raw_name, ref fname, fkind) in fields {
            writeln!(
                out,
                "        let {fname} = match find_child(schema, array, {raw_name:?}, {fname:?}) {{\n            Some((cs, ca)) => Some({}(cs, ca)?),\n            None => None,\n        }};",
                col_bind_fn(fkind)
            )
            .unwrap();
        }
        out.push_str("        Ok(Rec");
        write!(out, "{idx}Cols {{ ").unwrap();
        for (_, fname, _) in fields {
            write!(out, "{fname}, ").unwrap();
        }
        out.push_str("array })\n    }\n");

        writeln!(
            out,
            "    #[inline(always)]\n    unsafe fn read_rec{idx}<'a>(cols: &Rec{idx}Cols<'a>, row: usize) -> Option<typed::Rec{idx}{lt}> {{\n        if !is_valid(cols.array, row) {{ return None; }}\n        let idx = row + cols.array.offset as usize;\n        Some(typed::Rec{idx} {{"
        )
        .unwrap();
        for (_, fname, fkind) in fields {
            writeln!(
                out,
                "            {fname}: cols.{fname}.as_ref().and_then(|c| {}(c, idx)),",
                col_read_fn(*fkind)
            )
            .unwrap();
        }
        out.push_str("        })\n    }\n");
    }

    // Emit InputsCols binder and row reader
    let in_lt = if inputs_need_lt { "<'a>" } else { "" };
    out.push_str("    struct InputsCols<'a> {\n");
    for (_, fname, fkind) in input_list {
        writeln!(out, "        {fname}: {},", col_reader_type(*fkind)).unwrap();
    }
    out.push_str("        array: &'a ArrowArray,\n    }\n");

    out.push_str("    unsafe fn bind_inputs<'a>(schema: &'a ArrowSchema, array: &'a ArrowArray) -> Result<InputsCols<'a>, &'static str> {\n        if !is_struct_format(schema) { return Err(\"expected Arrow struct for Inputs\"); }\n");
    for &(raw_name, ref fname, fkind) in input_list {
        writeln!(
            out,
            "        let {fname} = match find_child(schema, array, {raw_name:?}, {fname:?}) {{\n            Some((cs, ca)) => Some({}(cs, ca)?),\n            None => None,\n        }};",
            col_bind_fn(fkind)
        )
        .unwrap();
    }
    out.push_str("        Ok(InputsCols { ");
    for (_, fname, _) in input_list {
        write!(out, "{fname}, ").unwrap();
    }
    out.push_str("array })\n    }\n");

    writeln!(
        out,
        "    #[inline(always)]\n    unsafe fn read_inputs<'a>(cols: &InputsCols<'a>, row: usize) -> typed::Inputs{in_lt} {{\n        let idx = row + cols.array.offset as usize;\n        typed::Inputs {{"
    )
    .unwrap();
    for (_, fname, fkind) in input_list {
        writeln!(
            out,
            "            {fname}: cols.{fname}.as_ref().and_then(|c| {}(c, idx)),",
            col_read_fn(*fkind)
        )
        .unwrap();
    }
    out.push_str("        }\n    }\n");

    // Emit output builders for scalar/record decision columns
    let _ = outputs_need_lt;
    out.push_str("    /// Zero-copy Apache Arrow C Data Interface evaluation.\n");
    out.push_str("    /// Reads a struct ArrowArray of Inputs directly from Arrow buffers without intermediate copies,\n");
    out.push_str("    /// evaluates every row via `typed::evaluate`, and writes a struct ArrowArray of Outputs.\n");
    out.push_str("    pub unsafe fn evaluate_struct(\n        in_schema: *const ArrowSchema,\n        in_array: *const ArrowArray,\n        out_schema: *mut ArrowSchema,\n        out_array: *mut ArrowArray,\n    ) -> Result<(), &'static str> {\n");
    out.push_str("        if in_schema.is_null() || in_array.is_null() || out_schema.is_null() || out_array.is_null() {\n            return Err(\"null Arrow C Data Interface pointer\");\n        }\n");
    out.push_str("        let in_s = unsafe { &*in_schema };\n        let in_a = unsafe { &*in_array };\n");
    out.push_str("        if in_a.length < 0 { return Err(\"negative Arrow array length\"); }\n");
    out.push_str("        let len = in_a.length as usize;\n");
    out.push_str("        let cols = unsafe { bind_inputs(in_s, in_a)? };\n");

    // Pre-allocate column builders for each decision
    for (idx, (_, _, dkind)) in decision_entries.iter().enumerate() {
        match dkind {
            TKind::Bool => writeln!(out, "        let mut col_{idx} = BoolBuilder::with_capacity(len);").unwrap(),
            TKind::Num => writeln!(out, "        let mut col_{idx} = Dec128Builder::with_capacity(len);").unwrap(),
            TKind::Str => writeln!(out, "        let mut col_{idx} = Utf8Builder::with_capacity(len);").unwrap(),
            TKind::Null => writeln!(out, "        let mut col_{idx} = NullBuilder::new(len);").unwrap(),
            TKind::Rec(_) => writeln!(out, "        let mut col_{idx} = NullBuilder::new(len);").unwrap(),
        }
    }

    out.push_str("        for row in 0..len {\n");
    out.push_str("            let inp = unsafe { read_inputs(&cols, row) };\n");
    out.push_str("            let res = typed::evaluate(&inp);\n");
    for (idx, (_, dname, dkind)) in decision_entries.iter().enumerate() {
        match dkind {
            TKind::Bool => writeln!(out, "            col_{idx}.push(res.{dname});").unwrap(),
            TKind::Num => writeln!(out, "            col_{idx}.push(res.{dname});").unwrap(),
            TKind::Str => writeln!(out, "            col_{idx}.push(res.{dname});").unwrap(),
            TKind::Null | TKind::Rec(_) => writeln!(out, "            let _ = &res.{dname};").unwrap(),
        }
    }
    out.push_str("        }\n");

    out.push_str("        let mut child_schemas = Vec::with_capacity(");
    write!(out, "{}", decision_entries.len()).unwrap();
    out.push_str(");\n        let mut child_arrays = Vec::with_capacity(");
    write!(out, "{}", decision_entries.len()).unwrap();
    out.push_str(");\n");
    for (idx, &(raw_name, _, _)) in decision_entries.iter().enumerate() {
        writeln!(out, "        let (s_{idx}, a_{idx}) = col_{idx}.finish({raw_name:?});").unwrap();
        writeln!(out, "        child_schemas.push(s_{idx});\n        child_arrays.push(a_{idx});").unwrap();
    }
    out.push_str("        let (root_s, root_a) = build_struct_output(\"outputs\", len, child_schemas, child_arrays);\n");
    out.push_str("        unsafe {\n            *out_schema = root_s;\n            *out_array = root_a;\n        }\n");
    out.push_str("        Ok(())\n    }\n");

    out.push_str("    /// C-ABI entrypoint returning 0 on success, -1 on error.\n");
    out.push_str("    pub unsafe extern \"C\" fn evaluate_struct_c(\n        in_schema: *const ArrowSchema,\n        in_array: *const ArrowArray,\n        out_schema: *mut ArrowSchema,\n        out_array: *mut ArrowArray,\n    ) -> i32 {\n");
    out.push_str("        match unsafe { evaluate_struct(in_schema, in_array, out_schema, out_array) } {\n            Ok(()) => 0,\n            Err(_) => -1,\n        }\n    }\n");

    out.push_str("}\n");
    out
}

fn col_reader_type(kind: TKind) -> String {
    match kind {
        TKind::Null => "Option<NullCol>".into(),
        TKind::Bool => "Option<BoolCol<'a>>".into(),
        TKind::Num => "Option<NumCol<'a>>".into(),
        TKind::Str => "Option<StrCol<'a>>".into(),
        TKind::Rec(idx) => format!("Option<Rec{idx}Cols<'a>>"),
    }
}

fn col_bind_fn(kind: TKind) -> String {
    match kind {
        TKind::Null => "bind_null".into(),
        TKind::Bool => "bind_bool".into(),
        TKind::Num => "bind_num".into(),
        TKind::Str => "bind_str".into(),
        TKind::Rec(idx) => format!("bind_rec{idx}"),
    }
}

fn col_read_fn(kind: TKind) -> String {
    match kind {
        TKind::Null => "read_null".into(),
        TKind::Bool => "read_bool".into(),
        TKind::Num => "read_num".into(),
        TKind::Str => "read_str".into(),
        TKind::Rec(idx) => format!("read_rec{idx}"),
    }
}

const ARROW_FFI_RUNTIME: &str = r#"
    use std::ffi::{CStr, CString, c_char, c_void};

    pub const ARROW_FLAG_NULLABLE: i64 = 2;

    #[repr(C)]
    pub struct ArrowSchema {
        pub format: *const c_char,
        pub name: *const c_char,
        pub metadata: *const c_char,
        pub flags: i64,
        pub n_children: i64,
        pub children: *mut *mut ArrowSchema,
        pub dictionary: *mut ArrowSchema,
        pub release: Option<unsafe extern "C" fn(*mut ArrowSchema)>,
        pub private_data: *mut c_void,
    }

    #[repr(C)]
    pub struct ArrowArray {
        pub length: i64,
        pub null_count: i64,
        pub offset: i64,
        pub n_buffers: i64,
        pub n_children: i64,
        pub buffers: *mut *const c_void,
        pub children: *mut *mut ArrowArray,
        pub dictionary: *mut ArrowArray,
        pub release: Option<unsafe extern "C" fn(*mut ArrowArray)>,
        pub private_data: *mut c_void,
    }

    impl Default for ArrowSchema {
        fn default() -> Self {
            Self {
                format: std::ptr::null(),
                name: std::ptr::null(),
                metadata: std::ptr::null(),
                flags: 0,
                n_children: 0,
                children: std::ptr::null_mut(),
                dictionary: std::ptr::null_mut(),
                release: None,
                private_data: std::ptr::null_mut(),
            }
        }
    }

    impl Default for ArrowArray {
        fn default() -> Self {
            Self {
                length: 0,
                null_count: 0,
                offset: 0,
                n_buffers: 0,
                n_children: 0,
                buffers: std::ptr::null_mut(),
                children: std::ptr::null_mut(),
                dictionary: std::ptr::null_mut(),
                release: None,
                private_data: std::ptr::null_mut(),
            }
        }
    }

    #[inline(always)]
    unsafe fn cstr_opt<'a>(p: *const c_char) -> Option<&'a str> {
        if p.is_null() {
            None
        } else {
            unsafe { CStr::from_ptr(p).to_str().ok() }
        }
    }

    #[inline(always)]
    unsafe fn is_struct_format(schema: &ArrowSchema) -> bool {
        matches!(unsafe { cstr_opt(schema.format) }, Some("+s"))
    }

    #[inline(always)]
    unsafe fn is_valid(array: &ArrowArray, logical_idx: usize) -> bool {
        if array.null_count == 0 || array.n_buffers == 0 || array.buffers.is_null() {
            return true;
        }
        let validity = unsafe { *array.buffers };
        if validity.is_null() {
            return true;
        }
        let bit_idx = logical_idx + array.offset as usize;
        let byte = unsafe { *(validity as *const u8).add(bit_idx >> 3) };
        ((byte >> (bit_idx & 7)) & 1) != 0
    }

    unsafe fn find_child<'a>(
        schema: &'a ArrowSchema,
        array: &'a ArrowArray,
        raw_name: &str,
        ident_name: &str,
    ) -> Option<(&'a ArrowSchema, &'a ArrowArray)> {
        if schema.n_children <= 0 || schema.children.is_null() || array.children.is_null() {
            return None;
        }
        let n = (schema.n_children as usize).min(array.n_children.max(0) as usize);
        for i in 0..n {
            let cs_ptr = unsafe { *schema.children.add(i) };
            let ca_ptr = unsafe { *array.children.add(i) };
            if cs_ptr.is_null() || ca_ptr.is_null() {
                continue;
            }
            let cs = unsafe { &*cs_ptr };
            if let Some(name) = unsafe { cstr_opt(cs.name) } {
                if name == raw_name || name == ident_name {
                    return Some((cs, unsafe { &*ca_ptr }));
                }
            }
        }
        None
    }

    struct NullCol;
    unsafe fn bind_null(_s: &ArrowSchema, _a: &ArrowArray) -> Result<NullCol, &'static str> {
        Ok(NullCol)
    }
    #[inline(always)]
    unsafe fn read_null(_c: &NullCol, _idx: usize) -> Option<()> {
        None
    }

    struct BoolCol<'a> {
        array: &'a ArrowArray,
        values: *const u8,
    }
    unsafe fn bind_bool<'a>(schema: &'a ArrowSchema, array: &'a ArrowArray) -> Result<BoolCol<'a>, &'static str> {
        if unsafe { cstr_opt(schema.format) } != Some("b") || array.n_buffers < 2 || array.buffers.is_null() {
            return Err("expected Arrow boolean column (format 'b')");
        }
        let values = unsafe { *array.buffers.add(1) } as *const u8;
        if values.is_null() && array.length > 0 {
            return Err("null Arrow boolean value buffer");
        }
        Ok(BoolCol { array, values })
    }
    #[inline(always)]
    unsafe fn read_bool(col: &BoolCol<'_>, row: usize) -> Option<bool> {
        if !unsafe { is_valid(col.array, row) } {
            return None;
        }
        let bit_idx = row + col.array.offset as usize;
        let byte = unsafe { *col.values.add(bit_idx >> 3) };
        Some(((byte >> (bit_idx & 7)) & 1) != 0)
    }

    enum NumKind {
        Int64(*const i64),
        Int32(*const i32),
        Dec128(*const i128, i32),
    }
    struct NumCol<'a> {
        array: &'a ArrowArray,
        kind: NumKind,
    }
    unsafe fn bind_num<'a>(schema: &'a ArrowSchema, array: &'a ArrowArray) -> Result<NumCol<'a>, &'static str> {
        let fmt = unsafe { cstr_opt(schema.format) }.ok_or("missing Arrow numeric format")?;
        if array.n_buffers < 2 || array.buffers.is_null() {
            return Err("expected at least 2 buffers for Arrow numeric column");
        }
        let data = unsafe { *array.buffers.add(1) };
        if data.is_null() && array.length > 0 {
            return Err("null Arrow numeric data buffer");
        }
        let kind = if fmt == "l" {
            NumKind::Int64(data as *const i64)
        } else if fmt == "i" {
            NumKind::Int32(data as *const i32)
        } else if let Some(rest) = fmt.strip_prefix("d:") {
            let mut parts = rest.split(',');
            let _prec: i32 = parts.next().and_then(|p| p.parse().ok()).ok_or("invalid Arrow decimal precision")?;
            let scale: i32 = parts.next().and_then(|s| s.parse().ok()).ok_or("invalid Arrow decimal scale")?;
            NumKind::Dec128(data as *const i128, scale)
        } else {
            return Err("unsupported Arrow numeric format (expected 'l', 'i', or 'd:p,s')");
        };
        Ok(NumCol { array, kind })
    }
    #[inline(always)]
    unsafe fn read_num(col: &NumCol<'_>, row: usize) -> Option<typed::Dec> {
        if !unsafe { is_valid(col.array, row) } {
            return None;
        }
        let idx = row + col.array.offset as usize;
        match col.kind {
            NumKind::Int64(p) => Some(typed::Dec::new(unsafe { *p.add(idx) } as i128, 0)),
            NumKind::Int32(p) => Some(typed::Dec::new(unsafe { *p.add(idx) } as i128, 0)),
            NumKind::Dec128(p, s) => Some(typed::Dec::new(unsafe { *p.add(idx) }, s)),
        }
    }

    enum StrOffsets {
        I32(*const i32),
        I64(*const i64),
    }
    struct StrCol<'a> {
        array: &'a ArrowArray,
        offsets: StrOffsets,
        data: *const u8,
    }
    unsafe fn bind_str<'a>(schema: &'a ArrowSchema, array: &'a ArrowArray) -> Result<StrCol<'a>, &'static str> {
        let fmt = unsafe { cstr_opt(schema.format) }.ok_or("missing Arrow string format")?;
        if array.n_buffers < 3 || array.buffers.is_null() {
            return Err("expected at least 3 buffers for Arrow string column");
        }
        let offsets = match fmt {
            "u" => StrOffsets::I32(unsafe { *array.buffers.add(1) } as *const i32),
            "U" => StrOffsets::I64(unsafe { *array.buffers.add(1) } as *const i64),
            _ => return Err("unsupported Arrow string format (expected 'u' or 'U')"),
        };
        let data = unsafe { *array.buffers.add(2) } as *const u8;
        Ok(StrCol { array, offsets, data })
    }
    #[inline(always)]
    unsafe fn read_str<'a>(col: &StrCol<'a>, row: usize) -> Option<&'a str> {
        if !unsafe { is_valid(col.array, row) } {
            return None;
        }
        let idx = row + col.array.offset as usize;
        let (start, end) = match col.offsets {
            StrOffsets::I32(p) => (unsafe { *p.add(idx) } as usize, unsafe { *p.add(idx + 1) } as usize),
            StrOffsets::I64(p) => (unsafe { *p.add(idx) } as usize, unsafe { *p.add(idx + 1) } as usize),
        };
        if start == end {
            return Some("");
        }
        let slice = unsafe { std::slice::from_raw_parts(col.data.add(start), end - start) };
        std::str::from_utf8(slice).ok()
    }

    // ---- Owned Arrow C Data Interface output builders with spec-compliant release callbacks ----

    struct OwnedSchemaPrivate {
        _format: CString,
        _name: CString,
        children_boxes: Vec<Box<ArrowSchema>>,
        _children_ptrs: Vec<*mut ArrowSchema>,
    }

    unsafe extern "C" fn release_owned_schema(schema: *mut ArrowSchema) {
        if schema.is_null() {
            return;
        }
        let s = unsafe { &mut *schema };
        if s.release.is_none() {
            return;
        }
        s.release = None;
        if !s.private_data.is_null() {
            let mut priv_data = unsafe { Box::from_raw(s.private_data as *mut OwnedSchemaPrivate) };
            for child in &mut priv_data.children_boxes {
                if let Some(rel) = child.release {
                    unsafe { rel(child.as_mut() as *mut ArrowSchema) };
                }
            }
            s.private_data = std::ptr::null_mut();
        }
    }

    struct OwnedArrayPrivate {
        _buffers_owned: Vec<Vec<u8>>,
        _buffer_ptrs: Vec<*const c_void>,
        children_boxes: Vec<Box<ArrowArray>>,
        _children_ptrs: Vec<*mut ArrowArray>,
    }

    unsafe extern "C" fn release_owned_array(array: *mut ArrowArray) {
        if array.is_null() {
            return;
        }
        let a = unsafe { &mut *array };
        if a.release.is_none() {
            return;
        }
        a.release = None;
        if !a.private_data.is_null() {
            let mut priv_data = unsafe { Box::from_raw(a.private_data as *mut OwnedArrayPrivate) };
            for child in &mut priv_data.children_boxes {
                if let Some(rel) = child.release {
                    unsafe { rel(child.as_mut() as *mut ArrowArray) };
                }
            }
            a.private_data = std::ptr::null_mut();
        }
    }

    fn make_leaf_schema(format: &str, name: &str) -> ArrowSchema {
        let fmt_c = CString::new(format).unwrap();
        let name_c = CString::new(name).unwrap();
        let fmt_ptr = fmt_c.as_ptr();
        let name_ptr = name_c.as_ptr();
        let priv_box = Box::new(OwnedSchemaPrivate {
            _format: fmt_c,
            _name: name_c,
            children_boxes: Vec::new(),
            _children_ptrs: Vec::new(),
        });
        ArrowSchema {
            format: fmt_ptr,
            name: name_ptr,
            metadata: std::ptr::null(),
            flags: ARROW_FLAG_NULLABLE,
            n_children: 0,
            children: std::ptr::null_mut(),
            dictionary: std::ptr::null_mut(),
            release: Some(release_owned_schema),
            private_data: Box::into_raw(priv_box) as *mut c_void,
        }
    }

    fn make_leaf_array(length: usize, null_count: usize, buffers_owned: Vec<Vec<u8>>) -> ArrowArray {
        let mut buffer_ptrs: Vec<*const c_void> = buffers_owned
            .iter()
            .map(|b| if b.is_empty() { std::ptr::null() } else { b.as_ptr() as *const c_void })
            .collect();
        let n_buffers = buffer_ptrs.len() as i64;
        let buffers_ptr = buffer_ptrs.as_mut_ptr();
        let priv_box = Box::new(OwnedArrayPrivate {
            _buffers_owned: buffers_owned,
            _buffer_ptrs: buffer_ptrs,
            children_boxes: Vec::new(),
            _children_ptrs: Vec::new(),
        });
        ArrowArray {
            length: length as i64,
            null_count: null_count as i64,
            offset: 0,
            n_buffers,
            n_children: 0,
            buffers: buffers_ptr,
            children: std::ptr::null_mut(),
            dictionary: std::ptr::null_mut(),
            release: Some(release_owned_array),
            private_data: Box::into_raw(priv_box) as *mut c_void,
        }
    }

    fn build_struct_output(
        name: &str,
        length: usize,
        schemas: Vec<ArrowSchema>,
        arrays: Vec<ArrowArray>,
    ) -> (ArrowSchema, ArrowArray) {
        let fmt_c = CString::new("+s").unwrap();
        let name_c = CString::new(name).unwrap();
        let fmt_ptr = fmt_c.as_ptr();
        let name_ptr = name_c.as_ptr();
        let mut s_boxes: Vec<Box<ArrowSchema>> = schemas.into_iter().map(Box::new).collect();
        let mut s_ptrs: Vec<*mut ArrowSchema> = s_boxes.iter_mut().map(|b| b.as_mut() as *mut ArrowSchema).collect();
        let n_s = s_ptrs.len() as i64;
        let s_children_ptr = s_ptrs.as_mut_ptr();
        let s_priv = Box::new(OwnedSchemaPrivate {
            _format: fmt_c,
            _name: name_c,
            children_boxes: s_boxes,
            _children_ptrs: s_ptrs,
        });
        let root_s = ArrowSchema {
            format: fmt_ptr,
            name: name_ptr,
            metadata: std::ptr::null(),
            flags: ARROW_FLAG_NULLABLE,
            n_children: n_s,
            children: s_children_ptr,
            dictionary: std::ptr::null_mut(),
            release: Some(release_owned_schema),
            private_data: Box::into_raw(s_priv) as *mut c_void,
        };

        let mut a_boxes: Vec<Box<ArrowArray>> = arrays.into_iter().map(Box::new).collect();
        let mut a_ptrs: Vec<*mut ArrowArray> = a_boxes.iter_mut().map(|b| b.as_mut() as *mut ArrowArray).collect();
        let n_a = a_ptrs.len() as i64;
        let a_children_ptr = a_ptrs.as_mut_ptr();
        let mut buf_ptrs: Vec<*const c_void> = vec![std::ptr::null()];
        let buf_ptr = buf_ptrs.as_mut_ptr();
        let a_priv = Box::new(OwnedArrayPrivate {
            _buffers_owned: Vec::new(),
            _buffer_ptrs: buf_ptrs,
            children_boxes: a_boxes,
            _children_ptrs: a_ptrs,
        });
        let root_a = ArrowArray {
            length: length as i64,
            null_count: 0,
            offset: 0,
            n_buffers: 1,
            n_children: n_a,
            buffers: buf_ptr,
            children: a_children_ptr,
            dictionary: std::ptr::null_mut(),
            release: Some(release_owned_array),
            private_data: Box::into_raw(a_priv) as *mut c_void,
        };
        (root_s, root_a)
    }

    struct NullBuilder {
        len: usize,
    }
    impl NullBuilder {
        fn new(len: usize) -> Self { Self { len } }
        fn finish(self, name: &str) -> (ArrowSchema, ArrowArray) {
            (make_leaf_schema("n", name), make_leaf_array(self.len, self.len, Vec::new()))
        }
    }

    struct BoolBuilder {
        validity: Vec<u8>,
        values: Vec<u8>,
        len: usize,
        nulls: usize,
    }
    impl BoolBuilder {
        fn with_capacity(cap: usize) -> Self {
            let bytes = (cap + 7) >> 3;
            Self {
                validity: vec![0u8; bytes],
                values: vec![0u8; bytes],
                len: 0,
                nulls: 0,
            }
        }
        #[inline(always)]
        fn push(&mut self, v: Option<bool>) {
            let i = self.len;
            self.len += 1;
            match v {
                Some(b) => {
                    self.validity[i >> 3] |= 1u8 << (i & 7);
                    if b {
                        self.values[i >> 3] |= 1u8 << (i & 7);
                    }
                }
                None => self.nulls += 1,
            }
        }
        fn finish(self, name: &str) -> (ArrowSchema, ArrowArray) {
            let val_buf = if self.nulls == 0 { Vec::new() } else { self.validity };
            (make_leaf_schema("b", name), make_leaf_array(self.len, self.nulls, vec![val_buf, self.values]))
        }
    }

    struct Dec128Builder {
        validity: Vec<u8>,
        values: Vec<u8>,
        len: usize,
        nulls: usize,
    }
    impl Dec128Builder {
        const OUT_SCALE: i32 = 9;
        fn with_capacity(cap: usize) -> Self {
            Self {
                validity: vec![0u8; (cap + 7) >> 3],
                values: Vec::with_capacity(cap * 16),
                len: 0,
                nulls: 0,
            }
        }
        #[inline(always)]
        fn push(&mut self, v: Option<typed::Dec>) {
            let i = self.len;
            self.len += 1;
            match v.and_then(|d| rescale_i128(d, Self::OUT_SCALE)) {
                Some(scaled) => {
                    self.validity[i >> 3] |= 1u8 << (i & 7);
                    self.values.extend_from_slice(&scaled.to_ne_bytes());
                }
                None => {
                    self.nulls += 1;
                    self.values.extend_from_slice(&0i128.to_ne_bytes());
                }
            }
        }
        fn finish(self, name: &str) -> (ArrowSchema, ArrowArray) {
            let val_buf = if self.nulls == 0 { Vec::new() } else { self.validity };
            (make_leaf_schema("d:38,9", name), make_leaf_array(self.len, self.nulls, vec![val_buf, self.values]))
        }
    }

    #[inline(always)]
    fn rescale_i128(d: typed::Dec, target_scale: i32) -> Option<i128> {
        const P10: [i128; 38] = [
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
        if d.s == target_scale {
            Some(d.m)
        } else if d.s < target_scale {
            let diff = (target_scale - d.s) as usize;
            if diff < P10.len() {
                d.m.checked_mul(P10[diff])
            } else {
                None
            }
        } else {
            let diff = (d.s - target_scale) as usize;
            if diff < P10.len() {
                let div = P10[diff];
                let q = d.m / div;
                let r = d.m % div;
                let half = div >> 1;
                if r.abs() > half || (r.abs() == half && (q & 1) != 0) {
                    Some(if d.m >= 0 { q + 1 } else { q - 1 })
                } else {
                    Some(q)
                }
            } else {
                Some(0)
            }
        }
    }

    struct Utf8Builder {
        validity: Vec<u8>,
        offsets: Vec<u8>,
        data: Vec<u8>,
        len: usize,
        nulls: usize,
    }
    impl Utf8Builder {
        fn with_capacity(cap: usize) -> Self {
            let mut offsets = Vec::with_capacity((cap + 1) * 4);
            offsets.extend_from_slice(&0i32.to_ne_bytes());
            Self {
                validity: vec![0u8; (cap + 7) >> 3],
                offsets,
                data: Vec::with_capacity(cap * 12),
                len: 0,
                nulls: 0,
            }
        }
        #[inline(always)]
        fn push(&mut self, v: Option<&str>) {
            let i = self.len;
            self.len += 1;
            match v {
                Some(s) => {
                    self.validity[i >> 3] |= 1u8 << (i & 7);
                    self.data.extend_from_slice(s.as_bytes());
                }
                None => self.nulls += 1,
            }
            self.offsets.extend_from_slice(&(self.data.len() as i32).to_ne_bytes());
        }
        fn finish(self, name: &str) -> (ArrowSchema, ArrowArray) {
            let val_buf = if self.nulls == 0 { Vec::new() } else { self.validity };
            (make_leaf_schema("u", name), make_leaf_array(self.len, self.nulls, vec![val_buf, self.offsets, self.data]))
        }
    }
"#;
