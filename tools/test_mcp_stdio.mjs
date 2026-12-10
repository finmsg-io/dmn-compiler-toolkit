#!/usr/bin/env node
// Interactive/automated stdio JSON-RPC 2.0 smoke test for `dmn-lsp --mcp`.
// Exercises initialize, tools/list, resources/list (including timing), ui://dmn/workbench.html,
// prompts/list, dmn_check, dmn_drg_graph (.dmn XML), dmn_evaluate, dmn_convert_to_decision, and dmn_workbench.
import { spawn } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "..");

const targetDir = path.join(repoRoot, "dmn-lsp", "target");
const jars = fs
  .readdirSync(targetDir)
  .filter((f) => f.startsWith("dmn-lsp-") && f.endsWith("-server.jar"))
  .sort();
if (!jars.length) {
  console.error("Missing dmn-lsp-*-server.jar under dmn-lsp/target/");
  process.exit(1);
}
const jarPath = path.join(targetDir, jars[jars.length - 1]);
console.log(`Testing MCP server: ${path.relative(repoRoot, jarPath)}`);

const proc = spawn("java", ["-jar", jarPath, "--mcp", "--workspace", repoRoot], {
  stdio: ["pipe", "pipe", "pipe"],
});

const pending = new Map();
let buf = "";

proc.stdout.on("data", (chunk) => {
  buf += chunk.toString("utf8");
  const lines = buf.split("\n");
  buf = lines.pop();
  for (const line of lines) {
    if (!line.trim()) continue;
    const msg = JSON.parse(line);
    const waiter = pending.get(msg.id);
    if (waiter) {
      pending.delete(msg.id);
      waiter.resolve({ msg, ms: performance.now() - waiter.t0 });
    }
  }
});

let nextId = 1;
function rpc(method, params = {}) {
  const id = nextId++;
  const t0 = performance.now();
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject, t0 });
    proc.stdin.write(JSON.stringify({ jsonrpc: "2.0", id, method, params }) + "\n");
  });
}

function assert(cond, message) {
  if (!cond) {
    console.error(`FAIL: ${message}`);
    proc.kill();
    process.exit(1);
  }
}

try {
  const init = await rpc("initialize", {
    protocolVersion: "2025-03-26",
    clientInfo: { name: "mcp-stdio-smoke", version: "1.0" },
  });
  assert(init.msg.result?.protocolVersion === "2025-03-26", "initialize protocolVersion");
  proc.stdin.write(JSON.stringify({ jsonrpc: "2.0", method: "notifications/initialized" }) + "\n");
  console.log(`OK initialize (${init.ms.toFixed(1)} ms) -> ${init.msg.result.serverInfo.name} ${init.msg.result.serverInfo.version}`);

  const tools = await rpc("tools/list");
  const toolNames = tools.msg.result.tools.map((t) => t.name);
  assert(toolNames.includes("dmn_workbench"), "missing dmn_workbench tool");
  assert(toolNames.includes("dmn_convert_to_decision"), "missing dmn_convert_to_decision tool");
  assert(toolNames.includes("dmn_list_models"), "missing dmn_list_models tool");
  console.log(`OK tools/list (${tools.ms.toFixed(1)} ms) -> ${toolNames.length} tools: ${toolNames.join(", ")}`);

  const resources = await rpc("resources/list");
  const resList = resources.msg.result.resources;
  assert(resList[0]?.uri === "ui://dmn/workbench.html", "first resource should be ui://dmn/workbench.html");
  assert(resources.ms < 10000, `resources/list too slow: ${resources.ms.toFixed(1)} ms`);
  console.log(`OK resources/list (${resources.ms.toFixed(1)} ms) -> ${resList.length} resources`);

  const uiRes = await rpc("resources/read", { uri: "ui://dmn/workbench.html" });
  const uiEntry = uiRes.msg.result.contents[0];
  assert(uiEntry.mimeType === "text/html;profile=mcp-app", "unexpected UI mimeType");
  assert(uiEntry.text.includes("DMN Workbench"), "missing DMN Workbench HTML");
  console.log(`OK resources/read ui://dmn/workbench.html (${uiRes.ms.toFixed(1)} ms) -> ${uiEntry.text.length.toLocaleString()} chars`);

  const check = await rpc("tools/call", {
    name: "dmn_check",
    arguments: { path: "examples/pattern-catalog/tiered-fee-schedule.decision" },
  });
  assert(check.msg.result.structuredContent.ok === true, "dmn_check failed");
  console.log(`OK dmn_check tiered-fee-schedule.decision (${check.ms.toFixed(1)} ms)`);

  const drg = await rpc("tools/call", {
    name: "dmn_drg_graph",
    arguments: { path: "examples/benchmark-models/big-ch11-loan-origination.dmn" },
  });
  const drgData = drg.msg.result.structuredContent;
  assert(drgData.ok === true && drgData.nodes.length > 10, `dmn_drg_graph failed on .dmn XML: ${JSON.stringify(drgData)}`);
  console.log(`OK dmn_drg_graph big-ch11-loan-origination.dmn (${drg.ms.toFixed(1)} ms) -> ${drgData.nodes.length} nodes, ${drgData.edges.length} edges`);

  const ev = await rpc("tools/call", {
    name: "dmn_evaluate",
    arguments: {
      path: "examples/benchmark-models/small-traffic-violation.dmn",
      inputs: { Speed: 85, SpeedLimit: 50 },
    },
  });
  assert(ev.msg.result.structuredContent.results["Violation Points"] === 10, "dmn_evaluate unexpected output");
  console.log(`OK dmn_evaluate small-traffic-violation.dmn (${ev.ms.toFixed(1)} ms) -> Violation Points = 10`);

  const conv = await rpc("tools/call", {
    name: "dmn_convert_to_decision",
    arguments: { path: "examples/benchmark-models/small-traffic-violation.dmn" },
  });
  const convData = conv.msg.result.structuredContent;
  assert(convData.ok === true && convData.dsl.includes("decision"), "dmn_convert_to_decision failed");
  console.log(`OK dmn_convert_to_decision small-traffic-violation.dmn (${conv.ms.toFixed(1)} ms) -> ${convData.dsl.length} chars DSL`);

  const synth = await rpc("tools/call", {
    name: "dmn_synthesize_scenarios",
    arguments: { path: "examples/benchmark-models/small-traffic-violation.dmn" },
  });
  const synthData = synth.msg.result.structuredContent;
  assert(synthData.ok === true && synthData.scenarioCount > 0, `dmn_synthesize_scenarios failed on .dmn XML: ${JSON.stringify(synthData)}`);
  console.log(`OK dmn_synthesize_scenarios small-traffic-violation.dmn (${synth.ms.toFixed(1)} ms) -> ${synthData.scenarioCount} scenarios`);

  const wb = await rpc("tools/call", {
    name: "dmn_workbench",
    arguments: { path: "examples/benchmark-models/small-traffic-violation.dmn" },
  });
  const wbData = wb.msg.result.structuredContent;
  assert(wbData.ok === true && wbData.drg?.ok === true, "dmn_workbench failed");
  console.log(`OK dmn_workbench (${wb.ms.toFixed(1)} ms) -> ${wbData.models.length} workspace models`);

  console.log("ALL MCP STDIO CHECKS PASSED");
} finally {
  proc.stdin.end();
}
