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
      description: 'High-performance compiler infrastructure for DMN 1.3/1.5/1.6 — Java, Rust, WebAssembly, Spark SQL, Flink SQL, Microsoft KQL, Kafka Streams & gRPC.',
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
      components: {
        SocialIcons: './src/components/HeaderPrintActions.astro',
      },
      expressiveCode: {
        shiki: {
          langs: [decisionGrammar],
        },
      },
      head: [
        {
          tag: 'meta',
          attrs: { property: 'og:image', content: 'https://finmsg-io.github.io/dmn-compiler-toolkit/finmsg-logo.png' },
        },
        {
          tag: 'meta',
          attrs: { name: 'twitter:card', content: 'summary_large_image' },
        },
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

            function ensureLightbox() {
              let overlay = document.getElementById('mermaid-lightbox');
              if (overlay) return overlay;
              overlay = document.createElement('div');
              overlay.id = 'mermaid-lightbox';
              overlay.className = 'mermaid-lightbox not-content';
              overlay.setAttribute('role', 'dialog');
              overlay.setAttribute('aria-modal', 'true');
              overlay.setAttribute('aria-label', 'Enlarged diagram');
              overlay.innerHTML = \`
                <div class="mermaid-lb-dialog">
                  <div class="mermaid-lb-bar">
                    <span class="mermaid-lb-title">Diagram Preview</span>
                    <div class="mermaid-lb-controls">
                      <button type="button" class="mermaid-lb-btn" data-lb-action="out" title="Zoom out">−</button>
                      <span class="mermaid-lb-zoom" data-lb-zoom>100%</span>
                      <button type="button" class="mermaid-lb-btn" data-lb-action="in" title="Zoom in">+</button>
                      <button type="button" class="mermaid-lb-btn" data-lb-action="reset" title="Reset zoom">Reset</button>
                      <button type="button" class="mermaid-lb-btn mermaid-lb-close" data-lb-action="close" title="Close (Esc)">✕ Close</button>
                    </div>
                  </div>
                  <div class="mermaid-lb-stage">
                    <div class="mermaid-lb-canvas"></div>
                  </div>
                </div>
              \`;
              document.body.appendChild(overlay);

              let scale = 1;
              let baseWidth = 800;
              let currentSvg = null;
              const stage = overlay.querySelector('.mermaid-lb-stage');
              const canvas = overlay.querySelector('.mermaid-lb-canvas');
              const zoomLabel = overlay.querySelector('[data-lb-zoom]');

              function applyScale(next) {
                scale = Math.max(0.5, Math.min(3.5, Math.round(next * 100) / 100));
                if (currentSvg) {
                  currentSvg.setAttribute('width', String(Math.round(baseWidth * scale)));
                  currentSvg.removeAttribute('height');
                }
                zoomLabel.textContent = \`\${Math.round(scale * 100)}%\`;
              }

              function close() {
                overlay.classList.remove('open');
                document.body.style.overflow = '';
              }

              overlay.addEventListener('click', (e) => {
                if (e.target === overlay) close();
                const btn = e.target.closest('[data-lb-action]');
                if (!btn) return;
                const action = btn.getAttribute('data-lb-action');
                if (action === 'close') close();
                else if (action === 'in') applyScale(scale + 0.25);
                else if (action === 'out') applyScale(scale - 0.25);
                else if (action === 'reset') applyScale(1);
              });

              stage.addEventListener('wheel', (e) => {
                if (e.ctrlKey || e.metaKey) {
                  e.preventDefault();
                  applyScale(scale + (e.deltaY < 0 ? 0.15 : -0.15));
                }
              }, { passive: false });

              document.addEventListener('keydown', (e) => {
                if (e.key === 'Escape' && overlay.classList.contains('open')) close();
              });

              overlay._openWithSvg = (svgEl) => {
                if (!svgEl) return;
                const clone = svgEl.cloneNode(true);
                clone.removeAttribute('style');
                clone.style.display = 'block';
                clone.style.maxWidth = 'none';
                clone.style.height = 'auto';
                const vb = clone.getAttribute('viewBox');
                const stageW = Math.max(480, Math.min(window.innerWidth * 0.88, 1360));
                baseWidth = stageW;
                if (vb) {
                  const parts = vb.trim().split(/[\\s,]+/).map(Number);
                  if (parts.length === 4 && parts[2] > 0) {
                    baseWidth = Math.min(Math.max(parts[2] * 1.2, 680), stageW);
                  }
                }
                currentSvg = clone;
                canvas.innerHTML = '';
                canvas.appendChild(clone);
                applyScale(1);
                overlay.classList.add('open');
                document.body.style.overflow = 'hidden';
                stage.scrollLeft = 0;
                stage.scrollTop = 0;
              };

              return overlay;
            }

            async function renderAllMermaid(mermaid, containers, forceLight = false) {
              const isDark = !forceLight && document.documentElement.dataset.theme === 'dark';
              mermaid.initialize({
                startOnLoad: false,
                theme: isDark ? 'dark' : 'neutral',
                securityLevel: 'loose',
              });
              const lightbox = ensureLightbox();
              for (const wrapper of containers) {
                const source = wrapper.getAttribute('data-mermaid-source') || '';
                if (!source) continue;
                try {
                  const id = 'mermaid-' + Math.random().toString(36).slice(2, 10);
                  const { svg } = await mermaid.render(id, source);
                  wrapper.innerHTML = svg + '<button type="button" class="mermaid-zoom-trigger" aria-label="Enlarge diagram" title="Click to enlarge diagram">⤢ Enlarge</button>';
                  wrapper.onclick = () => {
                    const svgEl = wrapper.querySelector('svg');
                    lightbox._openWithSvg(svgEl);
                  };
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
              window.__dmnMermaidState = { mermaid, wrappers };
              new MutationObserver(() => {
                renderAllMermaid(mermaid, wrappers);
              }).observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
            }

            window.dmnPrintPage = async function () {
              const state = window.__dmnMermaidState;
              const wasDark = document.documentElement.dataset.theme === 'dark';
              if (state && wasDark && state.wrappers.length) {
                await renderAllMermaid(state.mermaid, state.wrappers, true);
                const restore = () => {
                  renderAllMermaid(state.mermaid, state.wrappers, false);
                  window.removeEventListener('afterprint', restore);
                };
                window.addEventListener('afterprint', restore);
              }
              window.print();
            };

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
            { label: 'Performance & Benchmarks', slug: 'guides/performance-and-benchmarks' },
            { label: 'Live WASM Playground', slug: 'playground' },
            { label: 'TCK Conformance', slug: 'tck-conformance' },
            { label: 'Compatibility Matrix', slug: 'architecture/backend-parity-matrix' },
            { label: 'Capability Maturity', slug: 'capabilities' },
          ],
        },
        {
          label: 'Business & Engineering Leadership',
          items: [
            { label: 'Business & IT Sponsors', slug: 'guides/business-value-and-sponsors' },
            { label: 'Engineering Managers', slug: 'guides/engineering-manager-guide' },
          ],
        },
        {
          label: 'User Guides',
          items: [
            { label: 'User Manual', slug: 'guides/user-manual' },
            { label: 'Authoring & Delivery Tutorial', slug: 'guides/decision-authoring-tutorial' },
            { label: 'DMN Modeler & Analyst Guide', slug: 'guides/modeler-guide' },
            { label: 'VS Code Plugin Tutorial', slug: 'guides/vscode-plugin-tutorial' },
            { label: 'Java Developer Guide', slug: 'guides/developer-guide' },
            { label: 'Apache Kafka Streams Guide', slug: 'guides/kafka-streams-developer-guide' },
            { label: 'Apache Spark SQL Guide', slug: 'guides/spark-sql-developer-guide' },
            { label: 'Apache Flink SQL Guide', slug: 'guides/flink-sql-developer-guide' },
            { label: 'Microsoft KQL Guide (ADX / Fabric / Sentinel)', slug: 'guides/kql-developer-guide' },
            { label: 'Standalone Rust Guide', slug: 'guides/rust-generator-guide' },
            { label: 'WebAssembly Browser Tutorial', slug: 'guides/wasm-browser-tutorial' },
          ],
        },
        {
          label: 'Authoring, CLI & AI Tools',
          items: [
            { label: 'Authoring DSL (.decision)', slug: 'dsl' },
            { label: 'Test Data Generation & Behavior Provocation', slug: 'guides/test-data-generation-guide' },
            { label: 'Formal Verification & Counterfactual Solving Guide (OR-Tools CP-SAT)', slug: 'guides/ortools-formal-verification-guide' },
            { label: 'GraalVM Native & dmnc CLI', slug: 'guides/graalvm-native-guide' },
            { label: 'LSP & VS Code Extension', slug: 'guides/lsp-and-vscode-guide' },
            { label: 'MCP Server & Workbench', slug: 'guides/mcp-server-tutorial' },
            { label: 'Codex Plain-MCP Setup', slug: 'guides/codex-mcp-setup' },
            { label: 'Decision DevX Contracts (v1)', slug: 'specs/decision-devx-contracts-v1' },
          ],
        },
        {
          label: 'Systems, Data & Streaming Reference',
          items: [
            { label: 'Portable DMNIR (v1.0)', slug: 'dmnir' },
            { label: 'WebAssembly (wasm32)', slug: 'guides/webassembly-guide' },
            { label: 'Spark SQL Architecture', slug: 'sparksql-architecture' },
          ],
        },
        {
          label: 'Architecture',
          items: [
            { label: 'Enterprise Architect Guide', slug: 'guides/architect-guide' },
            { label: 'Architecture Overview', slug: 'architecture' },
            { label: 'Architecture Specification', slug: 'architecture/architecture-spec' },
            { label: 'Toolkit Assets & Evidence', slug: 'architecture/toolkit-assets-and-differentiators' },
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
          label: 'References',
          items: [
            { label: 'Glossary', slug: 'glossary' },
            {
              label: 'OMG DMN Official Specification',
              link: 'https://www.omg.org/dmn/',
              attrs: { target: '_blank', rel: 'noopener noreferrer' },
            },
            {
              label: 'OMG DMN TCK Official Site & Results',
              link: 'https://dmn-tck.github.io/tck/',
              attrs: { target: '_blank', rel: 'noopener noreferrer' },
            },
            {
              label: 'OMG DMN TCK Repository (GitHub)',
              link: 'https://github.com/dmn-tck/tck',
              attrs: { target: '_blank', rel: 'noopener noreferrer' },
            },
            {
              label: 'Toolkit TCK Conformance Results (10 Backends)',
              link: '/dmn-compiler-toolkit/tck-conformance/',
            },
            {
              label: 'Interactive TCK Test Dashboard',
              link: '/dmn-compiler-toolkit/tck-dashboard.html',
              attrs: { target: '_blank', rel: 'noopener noreferrer' },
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
          ],
        },
      ],
    }),
  ],
});
