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
      description: 'High-performance compiler infrastructure for DMN 1.3/1.5/1.6 — Java, Rust, WebAssembly, Spark SQL, Flink SQL, Microsoft KQL, DuckDB SQL, Kafka Streams & gRPC.',
      logo: {
        src: './src/assets/finmsg-logo.svg',
        replacesTitle: false,
      },
      social: [
        { icon: 'github', label: 'GitHub', href: 'https://github.com/finmsg-io/dmn-compiler-toolkit' },
      ],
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
          label: 'Start here',
          items: [
            { label: 'Overview', slug: 'index' },
            { label: 'Choose your path', slug: 'choose-your-path' },
            { label: 'Quickstart', slug: 'getting-started' },
            { label: 'Try the playground', slug: 'playground' },
          ],
        },
        {
          label: 'Evaluate the toolkit',
          items: [
            { label: 'Assets & evidence', slug: 'architecture/toolkit-assets-and-differentiators' },
            { label: 'Supported targets & compatibility', slug: 'architecture/backend-parity-matrix' },
            { label: 'Capability maturity', slug: 'capabilities' },
            { label: 'DMN conformance', slug: 'tck-conformance' },
            { label: 'Performance & methodology', slug: 'guides/performance-and-benchmarks' },
            { label: 'Business & IT sponsors', slug: 'guides/business-value-and-sponsors' },
            { label: 'Engineering managers', slug: 'guides/engineering-manager-guide' },
          ],
        },
        {
          label: 'Author & validate decisions',
          items: [
            { label: 'Authoring tutorial', slug: 'guides/decision-authoring-tutorial' },
            { label: 'Modeler & analyst guide', slug: 'guides/modeler-guide' },
            { label: '.decision language', slug: 'dsl' },
            { label: 'VS Code tutorial', slug: 'guides/vscode-plugin-tutorial' },
            { label: 'Test data & load generation', slug: 'guides/test-data-generation-guide' },
            { label: 'Table verification & counterfactuals', slug: 'guides/ortools-formal-verification-guide' },
            { label: 'Compare decision versions', link: '/guides/test-data-generation-guide/#7-comparing-decision-versions-and-ci-regression-gates' },
            { label: 'Import KQL rules', link: '/guides/kql-developer-guide/#7-importing-legacy-kql-rules' },
          ],
        },
        {
          label: 'Build & integrate',
          collapsed: true,
          items: [
            { label: 'CLI & native installation', slug: 'guides/graalvm-native-guide' },
            { label: 'Java', slug: 'guides/developer-guide' },
            { label: 'Rust & Arrow', slug: 'guides/rust-generator-guide' },
            {
              label: 'WebAssembly',
              collapsed: true,
              items: [
                { label: 'WebAssembly guide', slug: 'guides/webassembly-guide' },
                { label: 'Browser tutorial', slug: 'guides/wasm-browser-tutorial' },
              ],
            },
            { label: 'Spark SQL', slug: 'guides/spark-sql-developer-guide' },
            { label: 'Flink SQL', slug: 'guides/flink-sql-developer-guide' },
            { label: 'Microsoft KQL', slug: 'guides/kql-developer-guide' },
            { label: 'DuckDB SQL', slug: 'guides/duckdb-sql-developer-guide' },
            { label: 'Kafka Streams', slug: 'guides/kafka-streams-developer-guide' },
            { label: 'gRPC', link: '/architecture/backend-parity-matrix/' },
            { label: 'LSP & VS Code extension', slug: 'guides/lsp-and-vscode-guide' },
            {
              label: 'MCP & workbench',
              collapsed: true,
              items: [
                { label: 'MCP server & workbench', slug: 'guides/mcp-server-tutorial' },
                { label: 'Codex setup', slug: 'guides/codex-mcp-setup' },
              ],
            },
          ],
        },
        {
          label: 'Architecture & contracts',
          collapsed: true,
          items: [
            { label: 'Enterprise architect guide', slug: 'guides/architect-guide' },
            { label: 'Architecture overview', slug: 'architecture' },
            { label: 'Portable DMNIR (v1.0)', slug: 'dmnir' },
            { label: 'Deployment & security', slug: 'reference/deployment-and-security' },
            { label: 'Architecture specification', slug: 'architecture/architecture-spec' },
            { label: 'Interface contracts (DevX v1)', slug: 'specs/decision-devx-contracts-v1' },
            {
              label: 'Architecture decisions (ADRs)',
              collapsed: true,
              items: [{ autogenerate: { directory: 'architecture/adr' } }],
            },
            {
              label: 'Detailed chapters',
              collapsed: true,
              items: [{ autogenerate: { directory: 'architecture/chapters' } }],
            },
          ],
        },
        {
          label: 'Reference',
          collapsed: true,
          items: [
            { label: 'CLI commands', slug: 'reference/cli-commands' },
            { label: 'Diagnostics & result formats', slug: 'reference/diagnostics-and-results' },
            { label: 'End-to-end authoring & CLI manual', slug: 'guides/user-manual' },
            { label: 'Module catalogue', slug: 'modules' },
            { label: 'Glossary', slug: 'glossary' },
            { label: 'Standards & external resources', slug: 'standards-and-resources' },
          ],
        },
        {
          label: 'Project & contribution',
          collapsed: true,
          items: [
            { label: 'Roadmap', slug: 'roadmap' },
            { label: 'Build, CI & releases', slug: 'ci-and-publishing' },
            { label: 'Style guide', slug: 'dev/style' },
            { label: 'Spec-driven development', slug: 'dev/evidence-backed-spec-driven-development' },
            { label: 'Documentation maintenance', slug: 'documentation-structure' },
          ],
        },
      ],
    }),
  ],
});
