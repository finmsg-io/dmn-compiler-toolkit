import esbuild from "esbuild";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const distDir = path.join(__dirname, "dist");
const javaResourcePath = path.resolve(
  __dirname,
  "../../dmn-lsp/src/main/resources/io/finmsg/dmn/lsp/workbench.html"
);

fs.mkdirSync(distDir, { recursive: true });
fs.mkdirSync(path.dirname(javaResourcePath), { recursive: true });

const result = await esbuild.build({
  entryPoints: [path.join(__dirname, "src/app.js")],
  bundle: true,
  minify: true,
  format: "iife",
  platform: "browser",
  target: ["es2022"],
  write: false,
});

const jsBundle = result.outputFiles[0].text;
const template = fs.readFileSync(path.join(__dirname, "src/index.html"), "utf8");
const html = template.replace("<!--__APP_BUNDLE__-->", () => `<script>${jsBundle}</script>`);

fs.writeFileSync(path.join(distDir, "workbench.html"), html, "utf8");
fs.writeFileSync(javaResourcePath, html, "utf8");

console.log(
  `Bundled DMN Workbench MCP App (${Buffer.byteLength(html, "utf8").toLocaleString()} bytes) -> dist/workbench.html & dmn-lsp resource`
);
