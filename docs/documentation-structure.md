
# Documentation Structure

<!-- generated-toc:start -->
## Table of contents

- [Proposed structure](#contents-section-1)
- [Document authority](#contents-section-2)
- [Maintenance rules](#contents-section-3)
- [Architecture chapter classifications](#contents-section-4)
<!-- generated-toc:end -->

This page defines the proposed long-term organization of project documentation.
The goal is to make every document's authority and update cadence obvious.

<a id="contents-section-1"></a>
## Proposed structure

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    Root["docs/ — Canonical Documentation Root"]

    Root --> Entry
    Root --> Guides
    Root --> Arch
    Root --> Internal

    subgraph Entry["Top-Level Entry & Reference"]
        E1["index.md — Overview & asset entry"]
        E2["getting-started.md — First build & usage"]
        E3["tck-conformance.md — 8-backend TCK record"]
        E4["modules.md — Reactor & crate catalog"]
        E5["roadmap.md — Release history"]
        E6["glossary.md — Normative terminology"]
    end

    subgraph Guides["Role-Based Guides (docs/guides/)"]
        G1["modeler-guide.md & dsl.md"]
        G2["developer-guide.md & graalvm-native-guide.md"]
        G3["rust-generator-guide.md & webassembly-guide.md"]
        G4["flink-sql-developer-guide.md & sparksql-architecture.md"]
        G5["architect-guide.md & performance-and-benchmarks.md"]
        G6["lsp-and-vscode-guide.md & mcp-server-tutorial.md"]
    end

    subgraph Arch["Architecture (docs/architecture/)"]
        A1["architecture-spec.md — Normative spec"]
        A2["backend-parity-matrix.md — Compatibility matrix"]
        A3["chapters/ — Topic architecture chapters"]
        A4["adr/ — generall-adr.md & adr-NNNN-*.md"]
    end

    subgraph Internal["Contributor & Governance"]
        I1["dev/ — Delivery method & style"]
        I2["documentation-structure.md — Ownership rules"]
        I3["todos/ — Module TODO catalogs (repo-only)"]
    end
```

The filename `generall-adr.md` follows the requested repository convention. New ADR
files should retain four-digit identifiers and descriptive slugs (`adr-0026-title.md`, not `adr-26.md`) so names
sort correctly and existing references remain stable.

<a id="contents-section-2"></a>
## Document authority

| Question | Authoritative document |
| --- | --- |
| What is the system intended to be? | `architecture/architecture-spec.md` and accepted ADRs |
| What is implemented now? | Code, tests, then `index.md`/`modules.md` summaries |
| What is the delivery sequence? | `development-plan.md` |
| Which broad capabilities remain? | `roadmap.md` |
| What remains inside one module? | `todos/<module>.md` |
| Why was an architectural choice made? | `architecture/adr/adr-NNNN-title.md` |
| What does a project term mean? | `glossary.md` |

<a id="contents-section-3"></a>
## Maintenance rules

1. Do not use audits as TODO lists; copy still-valid actions into the module TODO.
2. Keep one active TODO file per module and delete completed entries rather than
   accumulating completion diaries.
3. Do not edit an accepted ADR to change its decision. Add a superseding ADR and
   cross-link both records.
4. Keep the roadmap compact. Put acceptance criteria and sequencing in the living plan.
5. Link documents through relative Markdown paths and validate them with `tools/verify_documentation.py` and the Astro Starlight build (`npm --prefix docs-site run build`).
6. Update implementation summaries in the same change that crosses a material
   capability boundary.

<a id="contents-section-4"></a>
## Architecture chapter classifications

Every architecture chapter carries exactly one classification in its title:

| Classification | Meaning |
| --- | --- |
| `NORMATIVE` | Intended rules or vocabulary; implementation should conform or record a contrary ADR |
| `IMPLEMENTATION-ALIGNED` | Describes the current implementation and must be updated with material code changes |
| `FUTURE` | Target or exploratory design that is not a statement of present capability |

An unaccepted proposal may append the review-state modifier `— UNREVIEWED` to its single
classification and must include a prominent notice stating that it is not authoritative.

Chapter 18 points to the canonical planning documents instead of duplicating their
checklists. Chapter 19 is explicitly future compiler-infrastructure design and names
the major facilities that do not yet exist. Chapter 20 links to canonical reference
documents. The glossary is maintained independently at `docs/glossary.md` and is
available globally through site navigation.

Accepted ADR decision bodies were not changed during this classification cleanup.

## Automated checks and their limits

`python tools/verify_documentation.py` checks the default reactor module order,
selected current-page certification wording, and the maintained Spark conformance
table against its designated retained ledger. It verifies the pinned revision,
optimized backend, complete 3,437-case inventory, unique keys, status totals and
all-native outcomes. It deliberately leaves dated historical metrics unchanged.

The same command checks local link/image targets, reference-style links and
fragments using the configured Markdown extensions. Its maintained scope is the
repository README, navigation-listed guidance and current Markdown references
reachable from those entry pages. This includes the development style/evidence
guides and ADR index. All navigation targets must exist.
Source paths and available line numbers identify failures.

Bodies under `dev/history/`, `improvements/` and individual ADRs are
explicit historical/proposal exceptions: they preserve dated examples or immutable
records. Their navigation targets remain checked. These exceptions do not exempt
all development documentation. An indexed current reference receives the same link
checks as a navigated page. Reachability starts at maintained entry pages; isolated
link cycles and links from historical bodies cannot qualify a current page.

Every Markdown page must be one of:

- maintained guidance in navigation or reachable from a maintained entry/index;
- a dated history record, individual ADR, or proposal/example under the explicit
  prefixes above (rationale: retain immutable decisions and dated evidence);
- working material explicitly excluded from the published documentation site.

Unclassified/orphan pages fail CI with their path and remediation choices. A
maintained link or navigation entry exposing an excluded page also fails. Remote
URLs are never fetched. These rules classify publication roles; they do not claim
to verify every historical assertion.

The root `TCK_SPARKSQL_STATUS.md` is now a compatibility pointer. Its dated journal
is preserved at [historical Spark checkpoints](dev/history/spark-sql-checkpoints-through-2026-10-26.md).
The [public TCK record](tck-conformance.md) owns current results and evidence.

Run `python -m unittest discover -s tools/tests -p test_documentation_links.py`
and `python -m unittest discover -s tools/tests -p test_verify_documentation.py`
for checker regression tests; use `npm --prefix docs-site run build` for Astro Starlight static site validation.
Existing CI and docs deployment run these checks automatically. The repository checker enforces publication
classification and link integrity independently; a successful site build cannot waive those rules.
These checks do not prove architectural correctness. Historical slice records remain preserved in Git history.
