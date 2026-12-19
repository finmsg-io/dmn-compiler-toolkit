# Chapter 8 — Package Layout [IMPLEMENTATION-ALIGNED]

<!-- generated-toc:start -->
## Table of contents

- [8.1 Generated model](#contents-section-1)
- [8.2 XML frontend](#contents-section-2)
- [8.3 FEEL parser](#contents-section-3)
- [8.4 Semantic analysis](#contents-section-4)
- [8.5 Public entry points](#contents-section-5)
- [8.6 Package rules](#contents-section-6)
<!-- generated-toc:end -->


<a id="contents-section-1"></a>
## 8.1 Generated model

```text
io.finmsg.dmn.model
```

Contains all Java classes generated from the protobuf schemas, including `Definitions`, `Feel`, `FeelText`, `FeelParsed`, `Expression`, and decision-table types.

<a id="contents-section-2"></a>
## 8.2 XML frontend

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Root["io.finmsg.dmn.frontend.xml"] --> C1["XmlCursor"]
    Root --> C2["XmlEmitter"]
    Root --> C3["XmlReader"]
    Root --> C4["XmlWriter"]
    Root --> DMN["dmn"]
    DMN --> D1["DmnXmlReader"]
    DMN --> D2["DmnWriter"]
    DMN --> D3["DmnVersionDetector"]
    DMN --> D4["reader"]
    DMN --> D5["writer"]
    Root --> EX["exception"]
    Root --> UT["util"]
    Root --> VTD["vtd"]
```

Individual DMN writers belong in:

```text
io.finmsg.dmn.frontend.xml.dmn.writer
```

<a id="contents-section-3"></a>
## 8.3 FEEL parser

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Root["io.finmsg.dmn.feel.parser"] --> C1["FeelParserFacade"]
    Root --> C2["FeelAstBuilder"]
    Root --> C3["DmnFeelParser"]
    Root --> C4["FeelDiagnostic"]
    Root --> C5["DmnFeelDiagnostic"]
    Root --> C6["DmnFeelParseResult"]
    Root --> C7["DmnFeelParseException"]
```

ANTLR-generated sources use the same parser package below `src/gen/java`.

<a id="contents-section-4"></a>
## 8.4 Semantic analysis

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Root["io.finmsg.dmn.semantic.analysis"] --> C1["DmnSemanticAnalyzer"]
    Root --> C2["DmnSemanticAnalysisResult"]
    Root --> C3["DmnSemanticDiagnostic"]
```

<a id="contents-section-5"></a>
## 8.5 Public entry points

High-level compiler facade, CLI, diff, and runtime entry points:

```text
io.finmsg.dmn.compiler.DmnCompiler
io.finmsg.dmn.compiler.DmnCompiledModel
io.finmsg.dmn.compiler.cli.DmnDslCli
io.finmsg.dmn.compiler.diff.DmnPolicyDiff
io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader
io.finmsg.dmn.runtime.DmnRuntime
io.finmsg.dmn.generator.java.DmnJavaGenerator
io.finmsg.dmn.generator.sparksql.DmnSparkSqlGenerator
io.finmsg.dmn.generator.flinksql.DmnFlinkSqlGenerator
io.finmsg.dmn.grpc.DmnGrpcGenerator
io.finmsg.dmn.lsp.DmnLspServerMain
io.finmsg.dmn.lsp.DmnMcpServer
```

Stage-level entry points remain available for direct pipeline integration:

```text
io.finmsg.dmn.frontend.xml.dmn.DmnXmlReader
io.finmsg.dmn.frontend.xml.dmn.DmnWriter
io.finmsg.dmn.frontend.dsl.DmnDslReader
io.finmsg.dmn.feel.parser.FeelParserFacade
io.finmsg.dmn.feel.parser.DmnFeelParser
io.finmsg.dmn.semantic.analysis.DmnSemanticAnalyzer
```

<a id="contents-section-6"></a>
## 8.6 Package rules

1. XML-specific code stays below `frontend.xml`.
2. Generated messages stay below `model`.
3. FEEL parsing stays below `feel.parser`.
4. Semantic passes stay below `semantic.analysis`.
5. Later stages must not import XML or ANTLR implementation types.
