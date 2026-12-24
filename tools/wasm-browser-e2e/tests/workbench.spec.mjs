import { test, expect } from "@playwright/test";

test("DMN Workbench MCP App UI renders cleanly with all 5 tabs and zero page errors", async ({ page }) => {
  const pageErrors = [];
  page.on("pageerror", (err) => pageErrors.push(err.message));

  await page.goto("/__workbench.html");
  await expect(page.locator("strong", { hasText: "DMN Workbench" })).toBeVisible();

  // Verify DRG viewer controls and source toggle
  await expect(page.locator("#drgWrap")).toBeVisible();
  await expect(page.locator("#decisionCode")).toBeVisible();
  await page.click("#btnToggleCode");
  await expect(page.locator("#decisionCodeWrap")).toBeHidden();
  await page.click("#btnToggleCode");
  await expect(page.locator("#decisionCodeWrap")).toBeVisible();

  // Verify all 5 interactive tabs switch cleanly
  const tabs = [
    ["#tabEval", "#panelEval"],
    ["#tabCheck", "#panelCheck"],
    ["#tabDiff", "#panelDiff"],
    ["#tabConvert", "#panelConvert"],
    ["#tabPreview", "#panelPreview"],
  ];
  for (const [tabSel, panelSel] of tabs) {
    await page.click(tabSel);
    await expect(page.locator(panelSel)).toBeVisible();
  }

  // Verify KQL / Spark SQL / Flink SQL target selector in the Preview tab
  const targetOptions = await page.locator("#previewTarget option").allTextContents();
  expect(targetOptions.some((t) => t.includes("Microsoft KQL"))).toBe(true);
  expect(targetOptions.some((t) => t.includes("Spark SQL"))).toBe(true);
  expect(targetOptions.some((t) => t.includes("Flink SQL"))).toBe(true);

  expect(pageErrors).toEqual([]);
});
