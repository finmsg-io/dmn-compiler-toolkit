import fs from 'node:fs';
import { defineConfig } from 'astro/config';
import starlight from '@astrojs/starlight';

const decisionGrammar = JSON.parse(
  fs.readFileSync(new URL('../editors/vscode/syntaxes/decision.tmLanguage.json', import.meta.url), 'utf8')
);
decisionGrammar.name = 'decision';
decisionGrammar.aliases = ['feel'];

export default defineConfig({
  site: 'https://finmsg-io.github.io',
  base: '/dmn-compiler-toolkit',
  integrations: [
    starlight({
      title: 'DMN Compiler Toolkit',
      description: 'High-performance compiler infrastructure for DMN 1.3/1.5/1.6 — Java, Rust, WebAssembly, Spark SQL, Flink SQL & gRPC.',
      logo: {
        src: './src/assets/finmsg-logo.svg',
        replacesTitle: false,
      },
      social: {
        github: 'https://github.com/finmsg-io/dmn-compiler-toolkit',
      },
      editLink: {
        baseUrl: 'https://github.com/finmsg-io/dmn-compiler-toolkit/edit/main/docs/',
      },
      customCss: ['./src/styles/custom.css'],
      expressiveCode: {
        shiki: {
          langs: [decisionGrammar],
        },
      },
      head: [
        {
          tag: 'script',
          attrs: { type: 'module' },
          content: `
            function extractMermaidSource(pre) {
              const lines = Array.from(pre.querySelectorAll('.ec-line'));
              if (lines.length) {
                return lines.map((line) => line.textContent ?? '').join('\\n').trim();
              }
              return (pre.textContent || '').trim();
            }

            async function renderAllMermaid(mermaid, containers) {
              const isDark = document.documentElement.dataset.theme === 'dark';
              mermaid.initialize({
                startOnLoad: false,
                theme: isDark ? 'dark' : 'neutral',
                securityLevel: 'loose',
              });
              for (const wrapper of containers) {
                const source = wrapper.getAttribute('data-mermaid-source') || '';
                if (!source) continue;
                try {
                  const id = 'mermaid-' + Math.random().toString(36).slice(2, 10);
                  const { svg } = await mermaid.render(id, source);
                  wrapper.innerHTML = svg;
                } catch (err) {
                  console.error('Mermaid render failed:', err);
                }
              }
            }

            async function initMermaid() {
              const blocks = Array.from(document.querySelectorAll('pre[data-language="mermaid"], pre > code.language-mermaid'));
              if (!blocks.length) return;
              const { default: mermaid } = await import('https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.esm.min.mjs');
              const wrappers = [];
              for (const node of blocks) {
                const pre = node.tagName === 'PRE' ? node : node.closest('pre');
                if (!pre) continue;
                const container = pre.closest('.expressive-code') || pre;
                const source = extractMermaidSource(pre);
                if (!source) continue;
                const wrapper = document.createElement('div');
                wrapper.className = 'mermaid-diagram';
                wrapper.setAttribute('data-mermaid-source', source);
                container.replaceWith(wrapper);
                wrappers.push(wrapper);
              }
              if (!wrappers.length) return;
              await renderAllMermaid(mermaid, wrappers);
              new MutationObserver(() => {
                renderAllMermaid(mermaid, wrappers);
              }).observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
            }

            if (document.readyState === 'loading') {
              document.addEventListener('DOMContentLoaded', initMermaid);
            } else {
              initMermaid();
            }
          `,
        },
      ],
      sidebar: [
        {
          label: 'Start Here',
          items: [
            { label: 'Overview', slug: 'index' },
            { label: 'Getting Started', slug: 'getting-started' },
            { label: 'Live WASM Playground', slug: 'playground' },
            { label: 'Capability Maturity', slug: 'capabilities' },
            { label: 'TCK Conformance', slug: 'tck-conformance' },
          ],
        },
        {
          label: 'Modelers & Analysts',
          items: [
            { label: 'DMN Modeler & Analyst Guide', slug: 'guides/modeler-guide' },
            { label: 'Authoring DSL (.decision)', slug: 'dsl' },
            { label: 'User Manual', slug: 'guides/user-manual' },
            { label: 'VS Code Plugin Tutorial', slug: 'guides/vscode-plugin-tutorial' },
          ],
        },
        {
          label: 'Java & JVM Developers',
          items: [
            { label: 'Java Developer Guide', slug: 'guides/developer-guide' },
            { label: 'GraalVM Native & dmnc CLI', slug: 'guides/graalvm-native-guide' },
            { label: 'LSP & VS Code Extension', slug: 'guides/lsp-and-vscode-guide' },
            { label: 'MCP Server & Workbench', slug: 'guides/mcp-server-tutorial' },
          ],
        },
        {
          label: 'Systems & Edge (Rust / WASM)',
          items: [
            { label: 'Standalone Rust Generator', slug: 'guides/rust-generator-guide' },
            { label: 'Portable DMNIR (v1.0)', slug: 'dmnir' },
            { label: 'WebAssembly (wasm32)', slug: 'guides/webassembly-guide' },
            { label: 'WebAssembly Browser Tutorial', slug: 'guides/wasm-browser-tutorial' },
          ],
        },
        {
          label: 'Data & Streaming (Spark / Flink)',
          items: [
            { label: 'Apache Flink SQL Guide', slug: 'guides/flink-sql-developer-guide' },
            { label: 'Spark SQL Architecture', slug: 'sparksql-architecture' },
            { label: 'Performance & Benchmarks', slug: 'guides/performance-and-benchmarks' },
          ],
        },
        {
          label: 'Architects & Reference',
          items: [
            { label: 'Enterprise Architect Guide', slug: 'guides/architect-guide' },
            { label: 'Architecture Overview', slug: 'architecture' },
            { label: 'Architecture Specification', slug: 'architecture/architecture-spec' },
            { label: 'Backend Capability Matrix', slug: 'architecture/backend-parity-matrix' },
            { label: 'Toolkit Assets & Evidence', slug: 'architecture/toolkit-assets-and-differentiators' },
            { label: 'Glossary', slug: 'glossary' },
            {
              label: 'Architecture Decisions (ADRs)',
              collapsed: true,
              autogenerate: { directory: 'architecture/adr' },
            },
            {
              label: 'Architecture Chapters',
              collapsed: true,
              autogenerate: { directory: 'architecture/chapters' },
            },
          ],
        },
        {
          label: 'Project & Development',
          collapsed: true,
          items: [
            { label: 'Maven Modules', slug: 'modules' },
            { label: 'Documentation Structure', slug: 'documentation-structure' },
            { label: 'Style Guide', slug: 'dev/style' },
            { label: 'Spec-Driven Development', slug: 'dev/evidence-backed-spec-driven-development' },
            { label: 'CI and Publishing', slug: 'ci-and-publishing' },
            { label: 'Roadmap', slug: 'roadmap' },
            {
              label: 'Proposals & Improvements',
              collapsed: true,
              autogenerate: { directory: 'improvements' },
            },
            {
              label: 'Module TODOs',
              collapsed: true,
              autogenerate: { directory: 'todos' },
            },
          ],
        },
      ],
    }),
  ],
});
