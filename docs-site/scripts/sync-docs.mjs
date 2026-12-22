import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const SITE_ROOT = path.resolve(__dirname, '..');
const REPO_ROOT = path.resolve(SITE_ROOT, '..');
const SOURCE_DOCS = path.join(REPO_ROOT, 'docs');
const TARGET_DOCS = path.join(SITE_ROOT, 'src', 'content', 'docs');
const TARGET_ASSETS = path.join(SITE_ROOT, 'src', 'assets');
const TARGET_GENERATED = path.join(SITE_ROOT, 'src', 'generated');
const TARGET_PUBLIC = path.join(SITE_ROOT, 'public');
const BASE_PATH = '/dmn-compiler-toolkit';

const EXCLUDED_DIRS = new Set([
  'ideation',
  'data',
  'javascripts',
  'stylesheets',
  'assets',
  'reports',
  'examples',
  'improvements',
  'todos',
]);
const GITHUB_DOCS_BLOB_BASE = 'https://github.com/finmsg-io/dmn-compiler-toolkit/blob/main/docs';

function toSlugSegment(segment) {
  return segment
    .toLowerCase()
    .replace(/\s+/g, '-')
    .replace(/[^a-z0-9._-]/g, '-')
    .replace(/-+/g, '-')
    .replace(/^-|-$/g, '');
}

function toTargetRelPath(relPosix) {
  const parts = relPosix.split('/');
  return parts.map((part, idx) => {
    if (idx === parts.length - 1 && part.endsWith('.md')) {
      const stem = part.slice(0, -3);
      return `${toSlugSegment(stem)}.md`;
    }
    return toSlugSegment(part);
  }).join('/');
}

function toUrlPath(targetRelPosix) {
  const noExt = targetRelPosix.replace(/\.md$/, '');
  if (noExt === 'index') return `${BASE_PATH}/`;
  if (noExt.endsWith('/index')) return `${BASE_PATH}/${noExt.slice(0, -5)}`;
  return `${BASE_PATH}/${noExt}/`;
}

function copyDir(src, dst) {
  if (!fs.existsSync(src)) return;
  fs.mkdirSync(dst, { recursive: true });
  for (const entry of fs.readdirSync(src, { withFileTypes: true })) {
    const srcPath = path.join(src, entry.name);
    const dstPath = path.join(dst, entry.name);
    if (entry.isDirectory()) {
      copyDir(srcPath, dstPath);
    } else if (entry.isFile()) {
      fs.copyFileSync(srcPath, dstPath);
    }
  }
}

function walkMarkdown(dir, relPrefix = '', results = []) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const rel = relPrefix ? `${relPrefix}/${entry.name}` : entry.name;
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      if (EXCLUDED_DIRS.has(entry.name)) continue;
      walkMarkdown(full, rel, results);
    } else if (entry.isFile() && entry.name.endsWith('.md')) {
      results.push({ rel, full });
    }
  }
  return results;
}

function yamlEscape(value) {
  return JSON.stringify(String(value).trim());
}

function extractTitle(content, fallbackRel) {
  const h1 = content.match(/^#\s+(.+)$/m);
  if (h1) {
    return h1[1].replace(/`([^`]+)`/g, '$1').replace(/\*+([^*]+)\*+/g, '$1').trim();
  }
  const stem = path.basename(fallbackRel, '.md');
  return stem.replace(/[-_]+/g, ' ').replace(/\b\w/g, (c) => c.toUpperCase());
}

function stripLeadingH1(content) {
  return content.replace(/^\s*#\s+.+\r?\n+/, '');
}

function stripGeneratedToc(content) {
  return content.replace(/<!--\s*generated-toc:start\s*-->[\s\S]*?<!--\s*generated-toc:end\s*-->\r?\n*/g, '');
}

function rewriteLinks(content, sourceRelPosix, fileMap) {
  const sourceDir = path.posix.dirname(sourceRelPosix);
  // Rewrite markdown links [text](target) outside fenced code blocks
  const lines = content.split(/\r?\n/);
  let inFence = false;
  const out = lines.map((line) => {
    if (/^\s*```/.test(line)) {
      inFence = !inFence;
      return line;
    }
    if (inFence) return line;
    return line.replace(/(!?\[[^\]]*\]\()([^)\s]+)([^)]*\))/g, (match, prefix, rawTarget, suffix) => {
      if (
        rawTarget.startsWith('http://') ||
        rawTarget.startsWith('https://') ||
        rawTarget.startsWith('mailto:') ||
        rawTarget.startsWith('#') ||
        rawTarget.startsWith('/')
      ) {
        return match;
      }
      const [rawPath, hashPart] = rawTarget.split('#');
      const decodedPath = decodeURIComponent(rawPath);
      const resolved = path.posix.normalize(sourceDir === '.' ? decodedPath : `${sourceDir}/${decodedPath}`);
      if (resolved.startsWith('..')) {
        return match;
      }
      if (resolved.startsWith('assets/') || resolved.startsWith('reports/')) {
        const suffixHash = hashPart ? `#${hashPart}` : '';
        return `${prefix}${BASE_PATH}/${resolved}${suffixHash}${suffix}`;
      }
      if (resolved.startsWith('improvements/') || resolved.startsWith('todos/')) {
        const suffixHash = hashPart ? `#${hashPart}` : '';
        return `${prefix}${GITHUB_DOCS_BLOB_BASE}/${resolved}${suffixHash}${suffix}`;
      }
      const mapped = fileMap.get(resolved);
      if (mapped) {
        const suffixHash = hashPart ? `#${hashPart}` : '';
        return `${prefix}${toUrlPath(mapped)}${suffixHash}${suffix}`;
      }
      return match;
    });
  });
  return out.join('\n');
}

function extractSidebarConfig() {
  const cfgPath = path.join(SITE_ROOT, 'astro.config.mjs');
  const text = fs.readFileSync(cfgPath, 'utf8');
  const startIdx = text.indexOf('sidebar:');
  if (startIdx < 0) return [];
  const arrayStart = text.indexOf('[', startIdx);
  if (arrayStart < 0) return [];
  let depth = 0;
  let inSingle = false;
  let inDouble = false;
  let inTemplate = false;
  let escaped = false;
  let arrayEnd = -1;
  for (let i = arrayStart; i < text.length; i++) {
    const ch = text[i];
    if (escaped) {
      escaped = false;
      continue;
    }
    if (ch === '\\') {
      escaped = true;
      continue;
    }
    if (!inDouble && !inTemplate && ch === "'") {
      inSingle = !inSingle;
      continue;
    }
    if (!inSingle && !inTemplate && ch === '"') {
      inDouble = !inDouble;
      continue;
    }
    if (!inSingle && !inDouble && ch === '`') {
      inTemplate = !inTemplate;
      continue;
    }
    if (inSingle || inDouble || inTemplate) continue;
    if (ch === '[') depth++;
    else if (ch === ']') {
      depth--;
      if (depth === 0) {
        arrayEnd = i;
        break;
      }
    }
  }
  if (arrayEnd < 0) return [];
  const literal = text.slice(arrayStart, arrayEnd + 1);
  // Safe evaluation of our own static sidebar array literal in astro.config.mjs
  return new Function(`return (${literal});`)();
}

function buildPrintManifest(slugTitles) {
  const pkgPath = path.join(SITE_ROOT, 'package.json');
  const pkg = JSON.parse(fs.readFileSync(pkgPath, 'utf8'));
  const sidebar = extractSidebarConfig();
  const allSlugs = Array.from(slugTitles.keys()).sort((a, b) => a.localeCompare(b));
  const seen = new Set();
  const excludedSlugs = new Set(['playground']);

  function collectItems(entries, out) {
    for (const entry of entries || []) {
      if (entry.slug) {
        const slug = String(entry.slug).replace(/^\/+|\/+$/g, '');
        if (!excludedSlugs.has(slug) && !seen.has(slug) && slugTitles.has(slug)) {
          seen.add(slug);
          out.push({
            slug,
            label: entry.label || slugTitles.get(slug),
            title: slugTitles.get(slug),
          });
        }
      } else if (entry.autogenerate && entry.autogenerate.directory) {
        const prefix = `${String(entry.autogenerate.directory).replace(/^\/+|\/+$/g, '')}/`;
        for (const slug of allSlugs) {
          if (slug.startsWith(prefix) && !excludedSlugs.has(slug) && !seen.has(slug)) {
            seen.add(slug);
            out.push({
              slug,
              label: slugTitles.get(slug),
              title: slugTitles.get(slug),
              subgroup: entry.label || '',
            });
          }
        }
      } else if (Array.isArray(entry.items)) {
        collectItems(entry.items, out);
      }
    }
  }

  const sections = [];
  for (const group of sidebar) {
    const items = [];
    collectItems(group.items || [group], items);
    if (items.length > 0) {
      sections.push({
        id: toSlugSegment(group.label || `section-${sections.length + 1}`),
        label: group.label || 'Documentation',
        items,
      });
    }
  }

  return {
    version: pkg.version || '1.7.0',
    generatedDate: new Date().toISOString().slice(0, 10),
    sections,
  };
}

function main() {
  fs.rmSync(TARGET_DOCS, { recursive: true, force: true });
  fs.rmSync(TARGET_ASSETS, { recursive: true, force: true });
  fs.rmSync(TARGET_GENERATED, { recursive: true, force: true });
  fs.rmSync(TARGET_PUBLIC, { recursive: true, force: true });

  fs.mkdirSync(TARGET_DOCS, { recursive: true });
  fs.mkdirSync(TARGET_ASSETS, { recursive: true });
  fs.mkdirSync(TARGET_GENERATED, { recursive: true });
  fs.mkdirSync(TARGET_PUBLIC, { recursive: true });

  // Logo for Starlight config
  const logoSrc = path.join(SOURCE_DOCS, 'assets', 'finmsg-logo.svg');
  if (fs.existsSync(logoSrc)) {
    fs.copyFileSync(logoSrc, path.join(TARGET_ASSETS, 'finmsg-logo.svg'));
  }

  // Static public assets (WASM playground binaries, PDF reports, JSON evidence, logos)
  copyDir(path.join(SOURCE_DOCS, 'assets'), path.join(TARGET_PUBLIC, 'assets'));
  copyDir(path.join(SOURCE_DOCS, 'reports'), path.join(TARGET_PUBLIC, 'reports'));

  const files = walkMarkdown(SOURCE_DOCS);
  const fileMap = new Map();
  const slugTitles = new Map();
  for (const f of files) {
    fileMap.set(f.rel, toTargetRelPath(f.rel));
  }

  for (const f of files) {
    const targetRel = fileMap.get(f.rel);
    const targetFull = path.join(TARGET_DOCS, targetRel);
    fs.mkdirSync(path.dirname(targetFull), { recursive: true });

    let raw = fs.readFileSync(f.full, 'utf8');
    // Skip existing frontmatter if present
    let existingFm = '';
    const fmMatch = raw.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n/);
    if (fmMatch) {
      existingFm = fmMatch[1];
      raw = raw.slice(fmMatch[0].length);
    }

    const title = extractTitle(raw, f.rel);
    const slugKey = targetRel.replace(/\.(md|mdx)$/, '');
    slugTitles.set(slugKey, title);
    let body = stripLeadingH1(raw);
    body = stripGeneratedToc(body);
    body = rewriteLinks(body, f.rel, fileMap);

    // Ensure Live WASM Playground isolates itself from Starlight markdown CSS (.not-content)
    // and imports from BASE_PATH/assets/wasm/playground.mjs with content-hash cache busting
    if (f.rel === 'playground.md') {
      const pgPath = path.join(SOURCE_DOCS, 'assets', 'wasm', 'playground.mjs');
      const pgHash = fs.existsSync(pgPath)
        ? crypto.createHash('sha256').update(fs.readFileSync(pgPath)).digest('hex').slice(0, 8)
        : '1';
      body = body.replace(
        /<div id="dmn-wasm-playground"><\/div>/g,
        '<div id="dmn-wasm-playground" class="not-content"></div>'
      );
      body = body.replace(
        /from\s+["']\.\.\/assets\/wasm\/playground\.mjs["']/g,
        `from "${BASE_PATH}/assets/wasm/playground.mjs?v=${pgHash}"`
      );
    }

    let frontmatter;
    let outFull = targetFull;
    let outBody = body.trimStart();

    if (f.rel === 'index.md') {
      outFull = targetFull.replace(/\.md$/, '.mdx');
      frontmatter = [
        '---',
        `title: ${yamlEscape(title)}`,
        'description: Open-source, multi-backend compiler for DMN 1.3 / 1.5 / 1.6 targeting Java, Rust, WebAssembly, Spark SQL, Flink SQL, Microsoft KQL, DuckDB SQL, Kafka Streams, and gRPC.',
        'hero:',
        '  title: DMN Compiler Toolkit',
        '  tagline: Compile DMN 1.3 / 1.5 / 1.6 XML and .decision DSL once into verified Java, standalone Rust, WebAssembly, Spark SQL, Flink SQL, Microsoft KQL, DuckDB SQL, Kafka Streams, or gRPC — grounded in 3,439 / 3,439 official OMG TCK conformance.',
        '  image:',
        '    file: ../../assets/finmsg-logo.svg',
        '  actions:',
        '    - text: Get Started',
        `      link: ${BASE_PATH}/getting-started/`,
        '      icon: right-arrow',
        '      variant: primary',
        '    - text: Live WASM Playground',
        `      link: ${BASE_PATH}/playground/`,
        '      icon: laptop',
        '      variant: secondary',
        '    - text: TCK Conformance',
        `      link: ${BASE_PATH}/tck-conformance/`,
        '      icon: approve-check',
        '      variant: secondary',
        '    - text: Performance & Benchmarks',
        `      link: ${BASE_PATH}/guides/performance-and-benchmarks/`,
        '      icon: open-book',
        '      variant: secondary',
        '---',
      ].join('\n');

      const badgeAndAssetPanels = [
        "import { CardGrid, LinkCard } from '@astrojs/starlight/components';",
        '',
        '<div class="dmn-badge-strip not-content">',
        '  <a href="https://central.sonatype.com/artifact/io.finmsg.dmn/dmn-compiler" target="_blank" rel="noopener noreferrer"><img src="https://img.shields.io/maven-central/v/io.finmsg.dmn/dmn-compiler.svg?color=0284c7&label=Maven%20Central" alt="Maven Central" /></a>',
        `  <a href="${BASE_PATH}/tck-conformance/"><img src="https://img.shields.io/badge/OMG%20DMN%20TCK-Self--Verified%20100%25%20(11%20Backends)-16a34a" alt="OMG DMN TCK Self-Verified 100% across 11 backends" /></a>`,
        `  <a href="${BASE_PATH}/guides/performance-and-benchmarks/"><img src="https://img.shields.io/badge/Performance-69M%2B%20ops%2Fs%20Rust%20%7C%2013.7M%20Java-0ea5e9" alt="High Performance" /></a>`,
        `  <a href="${BASE_PATH}/guides/developer-guide/"><img src="https://img.shields.io/badge/Java-25%2B-f89820?logo=openjdk&logoColor=white" alt="Java 25+" /></a>`,
        `  <a href="${BASE_PATH}/guides/rust-generator-guide/"><img src="https://img.shields.io/badge/Rust-Zero--Crate%20%2B%20WASM-dea584?logo=rust&logoColor=black" alt="Rust and WebAssembly" /></a>`,
        `  <a href="${BASE_PATH}/guides/flink-sql-developer-guide/"><img src="https://img.shields.io/badge/Apache%20Flink%20SQL-100%25%20Native-e6526f?logo=apacheflink&logoColor=white" alt="Apache Flink SQL" /></a>`,
        `  <a href="${BASE_PATH}/guides/kafka-streams-developer-guide/"><img src="https://img.shields.io/badge/Apache%20Kafka%20Streams-4.x%20Lossless-231f20?logo=apachekafka&logoColor=white" alt="Apache Kafka Streams 4.x" /></a>`,
        `  <a href="${BASE_PATH}/guides/spark-sql-developer-guide/"><img src="https://img.shields.io/badge/Apache%20Spark%20SQL-100%25%20Native-e25a1c?logo=apachespark&logoColor=white" alt="Apache Spark SQL" /></a>`,
        `  <a href="${BASE_PATH}/guides/kql-developer-guide/"><img src="https://img.shields.io/badge/Microsoft%20KQL-100%25%20Native%20ADX%20%7C%20Fabric%20%7C%20Sentinel-0078d4?logo=microsoftazure&logoColor=white" alt="Microsoft KQL (ADX, Fabric, Sentinel)" /></a>`,
        `  <a href="${BASE_PATH}/guides/duckdb-sql-developer-guide/"><img src="https://img.shields.io/badge/DuckDB%20SQL-100%25%20Native-fff000?logo=duckdb&logoColor=black" alt="DuckDB SQL 100% Native" /></a>`,
        `  <a href="${BASE_PATH}/architecture/backend-parity-matrix/"><img src="https://img.shields.io/badge/gRPC-Generic%20%26%20Typed-244c5a?logo=grpc&logoColor=white" alt="gRPC" /></a>`,
        `  <a href="${BASE_PATH}/guides/ortools-formal-verification-guide/"><img src="https://img.shields.io/badge/OR--Tools%20CP--SAT-Proofs%20%26%20Counterfactuals-059669" alt="OR-Tools CP-SAT Formal Proofs and Counterfactuals" /></a>`,
        `  <a href="${BASE_PATH}/guides/mcp-server-tutorial/"><img src="https://img.shields.io/badge/MCP%20Server-17%20Tools%20%2B%20Workbench-7c3aed" alt="MCP Server 17 Tools and Workbench" /></a>`,
        '  <a href="https://github.com/finmsg-io/dmn-compiler-toolkit/blob/main/LICENSE" target="_blank" rel="noopener noreferrer"><img src="https://img.shields.io/badge/License-Apache%202.0-0284c7" alt="License: Apache 2.0" /></a>',
        '</div>',
        '',
        '## Key Assets',
        '',
        '<CardGrid>',
        `  <LinkCard title="TCK Compliance (11 Backends)" description="3,439 / 3,439 (100.00%) official OMG DMN TCK cases verified across all 11 backends (37,829 / 37,829 outcomes)." href="${BASE_PATH}/tck-conformance/" />`,
        `  <LinkCard title="Performance Benchmark Results" description="Verified cross-provider JMH, standalone Rust (68.99M–263.2M ops/s), Arrow FFI, Spark SQL, Flink SQL, and Kafka Streams benchmarks." href="${BASE_PATH}/guides/performance-and-benchmarks/" />`,
        `  <LinkCard title="WebAssembly Playground" description="Execute zero-dependency .wasm DMN models live in your browser with interactive inputs, benchmarks, and artifact downloads." href="${BASE_PATH}/playground/" />`,
        `  <LinkCard title="Compatibility Matrix" description="Exact backend capabilities, execution semantics, and parity boundaries across JVM, Rust, WASM, Spark, Flink, Microsoft KQL, DuckDB SQL, Kafka Streams, and gRPC." href="${BASE_PATH}/architecture/backend-parity-matrix/" />`,
        `  <LinkCard title="Formal Verification & Counterfactuals (OR-Tools CP-SAT)" description="Exact decision-table completeness/overlap/dead-rule proofs, L0+L1 optimal counterfactuals, 100%-coverage DRG witnesses, and dynamic fraud threshold calibration." href="${BASE_PATH}/guides/ortools-formal-verification-guide/" />`,
        `  <LinkCard title="Portable DMNIR v1.0" description="Frozen Protobuf intermediate representation with bit-for-bit Java ↔ Rust SHA-256 parity and lossless DMN 1.3 / 1.5 / 1.6 XML export." href="${BASE_PATH}/dmnir/" />`,
        `  <LinkCard title="Test Data & Performance Load Generator" description="Synthesize rule/boundary tests and generate deterministic load fixtures (dmnc loadgen) for Kafka, Spark, Flink, KQL, DuckDB, and gRPC." href="${BASE_PATH}/guides/test-data-generation-guide/" />`,
        `  <LinkCard title="Complete Printable Documentation (PDF)" description="Print or export the entire DMN Compiler Toolkit documentation handbook (7 sections, 106 chapters) with cover page, TOC, and section filters." href="${BASE_PATH}/print-all/" />`,
        '</CardGrid>',
        '',
        '## Choose Your Path',
        '',
        '<CardGrid>',
        `  <LinkCard title="Business & IT Sponsors" description="Evaluate commercial value, adoption risk, TCO advantages, and verified compliance evidence." href="${BASE_PATH}/guides/business-value-and-sponsors/" />`,
        `  <LinkCard title="Engineering Manager" description="Review capability maturity, CI/CD governance, policy replay diffs, and team delivery workflows." href="${BASE_PATH}/guides/engineering-manager-guide/" />`,
        `  <LinkCard title="DMN Modeler & Analyst" description="Author readable .decision models with inline tests, scenario synthesis, CP-SAT proofs, and VS Code support." href="${BASE_PATH}/guides/modeler-guide/" />`,
        `  <LinkCard title="Java & JVM Developer" description="Embed the compiler, interpreter, or generated Java classes; run dmnc on JVM or GraalVM Native." href="${BASE_PATH}/guides/developer-guide/" />`,
        `  <LinkCard title="Rust & WebAssembly Developer" description="Compile portable DMNIR v1.0 into zero-dependency Rust crates, Arrow FFI, or browser/edge .wasm." href="${BASE_PATH}/guides/rust-generator-guide/" />`,
        `  <LinkCard title="Data & Streaming Engineer" description="Run DMN in Apache Kafka Streams 4.x, or compile into pure-CTE Spark SQL, Flink SQL, Microsoft KQL, and DuckDB SQL with zero UDFs." href="${BASE_PATH}/guides/kafka-streams-developer-guide/" />`,
        `  <LinkCard title="DuckDB SQL & Local Analytics" description="Replay Parquet/JSONL datasets locally in embedded DuckDB at 3,439 / 3,439 native TCK lowering with zero cluster overhead." href="${BASE_PATH}/guides/duckdb-sql-developer-guide/" />`,
        `  <LinkCard title="Microsoft KQL & Sentinel Rule Auditing" description="Compile DMN to ADX/Fabric/Sentinel KQL and reverse-lift legacy KQL rules into .decision with CP-SAT proofs." href="${BASE_PATH}/guides/kql-developer-guide/" />`,
        `  <LinkCard title="Enterprise Architect" description="Review architecture specs, ADRs, trust boundaries, DMNIR contracts, and 11-backend conformance evidence." href="${BASE_PATH}/guides/architect-guide/" />`,
        `  <LinkCard title="IDE & AI Tooling Integrator" description="Connect VS Code (dmn-lsp) or agentic workflows via the workspace-sandboxed 17-tool MCP server and DMN Workbench." href="${BASE_PATH}/guides/mcp-server-tutorial/" />`,
        `  <LinkCard title="Decision Authoring & Delivery Tutorial" description="End-to-end walkthrough: scaffold, author in VS Code & Antigravity MCP, test, diff, compile DMNIR, and run in Java, Generated Java & gRPC." href="${BASE_PATH}/guides/decision-authoring-tutorial/" />`,
        `  <LinkCard title="Full Persona Routing Guide" description="Not sure where to start? Compare every role, key question, and recommended reading sequence in one table." href="${BASE_PATH}/choose-your-path/" />`,
        '</CardGrid>',
      ].join('\n');

      // Replace the plain-Markdown Choose Your Path table with badges, Key Assets panels, and persona LinkCards
      outBody = outBody.replace(
        /## Choose Your Path[\s\S]*?(?=\n---\n)/,
        badgeAndAssetPanels
      );
    } else if (f.rel === 'playground.md') {
      frontmatter = [
        '---',
        `title: ${yamlEscape(title)}`,
        'tableOfContents: false',
        '---',
      ].join('\n');
    } else if (existingFm) {
      frontmatter = `---\n${existingFm}\n---`;
    } else {
      frontmatter = `---\ntitle: ${yamlEscape(title)}\n---`;
    }

    fs.writeFileSync(outFull, `${frontmatter}\n\n${outBody}`, 'utf8');
  }

  const manifest = buildPrintManifest(slugTitles);
  fs.writeFileSync(
    path.join(TARGET_GENERATED, 'print-manifest.json'),
    `${JSON.stringify(manifest, null, 2)}\n`,
    'utf8'
  );
  const totalChapters = manifest.sections.reduce((acc, sec) => acc + sec.items.length, 0);
  console.log(
    `Synced ${files.length} Markdown docs, print manifest (${manifest.sections.length} sections, ${totalChapters} chapters), and static assets to docs-site/`
  );
}

main();
