// Runnable Node.js ESM example for a DMN model compiled with `dmn-generator-rust --target wasm`.
//
// Usage:
//   node examples/library-usage/wasm-node-example.mjs <path/to/dmn_wasm_host.mjs> <path/to/model.wasm>
import fs from "node:fs";
import path from "node:path";
import { pathToFileURL } from "node:url";

const [hostModulePath, wasmBinaryPath] = process.argv.slice(2);
if (!hostModulePath || !wasmBinaryPath) {
  console.error(
    "Usage: node wasm-node-example.mjs <path/to/dmn_wasm_host.mjs> <path/to/model.wasm>"
  );
  process.exit(2);
}

const { loadDmnWasm } = await import(pathToFileURL(path.resolve(hostModulePath)).href);
const wasmBytes = fs.readFileSync(path.resolve(wasmBinaryPath));
const engine = await loadDmnWasm(wasmBytes);

const sampleOrders = [
  { Order: { Amount: 500, Currency: "EUR", Country: "DE", Segment: "RETAIL" } },
  { Order: { Amount: 200000, Currency: "USD", Country: "US", Segment: "CORPORATE" } },
  { Order: { Amount: 6000000, Currency: "EUR", Country: "DE", Segment: "INSTITUTIONAL" } },
  { Order: { Amount: 5000, Currency: "JPY", Country: "JP", Segment: "CORPORATE" } },
];

for (const payload of sampleOrders) {
  const result = engine.evaluate(payload);
  console.log(JSON.stringify({ input: payload, output: result }));
}
