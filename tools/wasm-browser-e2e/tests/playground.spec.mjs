import { test, expect } from "@playwright/test";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const smallWasmPath = path.resolve(
  __dirname,
  "../../../examples/wasm-browser-playground/wasm/small-traffic-violation.wasm"
);

test("Small, Medium, and Big DMN .wasm models execute in real Chromium", async ({ page }) => {
  const consoleErrors = [];
  page.on("pageerror", (err) => consoleErrors.push(err.message));

  await page.goto("/");

  // 1. Small: Traffic Violation auto-loads
  await expect(page.getByTestId("stat-status")).toContainText("Ready");
  await expect(page.getByTestId("stat-schema")).toContainText("2 inputs · 1 decisions");
  await expect(page.getByTestId("output-json")).toContainText('"Violation Points": 0');

  // Switch preset to Moderate speeding -> 5 points
  await page.getByTestId("preset-1").click();
  await expect(page.getByTestId("output-json")).toContainText('"Violation Points": 5');

  // Switch to Raw JSON tab, edit input, evaluate -> 10 points
  await page.getByTestId("tab-json").click();
  await page.getByTestId("json-input").fill(JSON.stringify({ Speed: 120, SpeedLimit: 65 }));
  await page.getByTestId("btn-eval").click();
  await expect(page.getByTestId("output-json")).toContainText('"Violation Points": 10');

  // Switch back to Form tab and verify synced value
  await page.getByTestId("tab-form").click();
  await expect(page.locator('[data-path="Speed"]')).toHaveValue("120");

  // 2. Medium: Abigone
  await page.getByTestId("model-medium-abigone").click();
  await expect(page.getByTestId("stat-schema")).toContainText("10 inputs · 21 decisions");
  await expect(page.getByTestId("output-json")).toContainText('"rootDecision": false');
  await page.getByTestId("preset-2").click();
  await expect(page.getByTestId("output-json")).toContainText('"rootDecision": true');

  // 3. Big: OMG Ch. 11 Loan Origination (nested records + DECIMAL128)
  await page.getByTestId("model-big-ch11-loan-origination").click();
  await expect(page.getByTestId("stat-schema")).toContainText("4 inputs · 11 decisions");
  await expect(page.getByTestId("output-json")).toContainText('"Routing": "ACCEPT"');
  await expect(page.getByTestId("output-json")).toContainText('"Eligibility": "ELIGIBLE"');
  await expect(page.getByTestId("output-json")).toContainText("1507.346223918779");

  // Switch to Bankrupt applicant preset -> DECLINE
  await page.getByTestId("preset-2").click();
  await expect(page.getByTestId("output-json")).toContainText('"Routing": "DECLINE"');

  // Run 1,000x browser benchmark
  await page.getByTestId("btn-bench").click();
  await expect(page.getByTestId("stat-bench")).toContainText("evals/s");

  // 4. Custom .wasm upload via file input (also verifies file:// fallback path)
  await page.getByTestId("wasm-file-input").setInputFiles(smallWasmPath);
  await expect(page.getByTestId("stat-schema")).toContainText("2 inputs · 1 decisions");
  await expect(page.getByTestId("output-json")).toContainText('"Violation Points"');

  expect(consoleErrors).toEqual([]);
});
