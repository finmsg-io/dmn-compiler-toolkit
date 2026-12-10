// Minimal zero-dependency ES module host for FinMsg DMN WebAssembly (`--target wasm`).
// Works in Node.js 18+, Deno, Bun, Cloudflare Workers, and modern browsers.

export async function loadDmnWasm(wasmBytesOrModule) {
  const instantiated = await WebAssembly.instantiate(wasmBytesOrModule, {});
  const instance = instantiated.instance ?? instantiated;
  const { memory, dmn_alloc, dmn_dealloc, dmn_eval_json, dmn_schema_json } = instance.exports;
  const encoder = new TextEncoder();
  const decoder = new TextDecoder("utf-8");
  let cachedSchema;

  function readPackedString(packed) {
    const outPtr = Number(packed >> 32n);
    const outLen = Number(packed & 0xffffffffn);
    try {
      return decoder.decode(new Uint8Array(memory.buffer, outPtr, outLen));
    } finally {
      dmn_dealloc(outPtr, outLen);
    }
  }

  return {
    instance,
    schema() {
      if (cachedSchema !== undefined) {
        return cachedSchema;
      }
      if (typeof dmn_schema_json !== "function") {
        cachedSchema = null;
        return null;
      }
      cachedSchema = JSON.parse(readPackedString(dmn_schema_json()));
      return cachedSchema;
    },
    evaluate(inputsObj) {
      const inBytes = encoder.encode(JSON.stringify(inputsObj ?? {}));
      const inPtr = dmn_alloc(inBytes.length);
      let packed;
      try {
        new Uint8Array(memory.buffer, inPtr, inBytes.length).set(inBytes);
        packed = dmn_eval_json(inPtr, inBytes.length);
      } finally {
        dmn_dealloc(inPtr, inBytes.length);
      }

      const outJson = readPackedString(packed);
      const parsed = JSON.parse(outJson);
      if (!parsed.ok) {
        throw new Error(parsed.error || "DMN Wasm evaluation failed");
      }
      return parsed.outputs;
    }
  };
}
