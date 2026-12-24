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
        'description: Open-source, multi-backend compiler for DMN 1.3 / 1.5 / 1.6 targeting Java, Rust, WebAssembly, Spark SQL, Flink SQL, DuckDB SQL, Microsoft KQL, Kafka Streams, and gRPC.',
        'hero:',
        '  title: DMN Compiler Toolkit',
        '  tagline: Compile DMN 1.3 / 1.5 / 1.6 XML and .decision DSL once into portable DMNIR v1.0 or native Java, Rust, WebAssembly, SQL, KQL, Kafka Streams, and gRPC targets.',
        '  image:',
        '    file: ../../assets/finmsg-logo.svg',
        '  actions:',
        '    - text: Quickstart',
        `      link: ${BASE_PATH}/getting-started/`,
        '      icon: right-arrow',
        '      variant: primary',
        '    - text: Try the Playground',
        `      link: ${BASE_PATH}/playground/`,
        '      icon: laptop',
        '      variant: secondary',
        '    - text: Evaluate the Toolkit',
        `      link: ${BASE_PATH}/architecture/toolkit-assets-and-differentiators/`,
        '      icon: open-book',
        '      variant: secondary',
        '---',
      ].join('\n');

      const assetCardsAndPersonas = [
        "import { CardGrid, LinkCard } from '@astrojs/starlight/components';",
        '',
        '## Key Assets',
        '',
        '<CardGrid>',
        `  <LinkCard title="Portable Artifacts (DMNIR v1.0)" description="Frozen Protobuf IR with bit-for-bit Java ↔ Rust SHA-256 parity and lossless DMN 1.3 / 1.5 / 1.6 XML export." href="${BASE_PATH}/dmnir/" />`,
        `  <LinkCard title="11 Execution Targets" description="Java, standalone Rust, WebAssembly, Spark SQL, Flink SQL, DuckDB SQL, Microsoft KQL, Kafka Streams 4.x, and gRPC." href="${BASE_PATH}/architecture/backend-parity-matrix/" />`,
        `  <LinkCard title="Authoring & Diff Workflow" description=".decision DSL with inline tests, policy replay diff, KQL reverse import, VS Code extension, and 17-tool MCP server." href="${BASE_PATH}/guides/decision-authoring-tutorial/" />`,
        `  <LinkCard title="Verification & Conformance" description="3,439-case OMG DMN TCK evidence and optional OR-Tools CP-SAT table proofs and counterfactual solving." href="${BASE_PATH}/tck-conformance/" />`,
        '</CardGrid>',
        '',
      ].join('\n');

      // Prepend the 4 Key Asset LinkCards before the compact Choose Your Path section
      outBody = outBody.replace(
        '## Choose Your Path',
        `${assetCardsAndPersonas}## Choose Your Path`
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
