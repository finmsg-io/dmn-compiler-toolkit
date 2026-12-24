# Microsoft Sentinel & Fabric RTI — DMN Alert Triage in Pure KQL

This example demonstrates compiling a DMN decision model ([sentinel-alert-triage.decision](sentinel-alert-triage.decision)) into **zero-UDF Microsoft KQL** for **Microsoft Sentinel**, **Microsoft Fabric Real-Time Intelligence (Eventhouse)**, and **Azure Data Explorer (ADX)**.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    DSL["sentinel-alert-triage.decision"] --> CLI["dmnc compile --target kql"]
    CLI --> Tab["SigninLogs Tabular Query\n(| extend RiskScore, Severity, EscalateToSoc)"]
    CLI --> Fn[".create-or-alter function\nSentinelAlertTriage(T:(...))"]
    Tab --> Sentinel["Microsoft Sentinel / Fabric RTI / ADX"]
    Fn --> Sentinel
```

## 1. Compile to Tabular KQL Query

```bash
dmnc compile examples/kql-sentinel-enrichment/sentinel-alert-triage.decision \
  --target kql \
  --input-table SigninLogs \
  --out build/sentinel-alert-triage.kql
```

## 2. Compile to Deployable Stored Function DDL

```bash
dmnc compile examples/kql-sentinel-enrichment/sentinel-alert-triage.decision \
  --target kql \
  --mode function \
  --function-name SentinelAlertTriage \
  --out build/sentinel-alert-triage-fn.kql
```

Deploy `build/sentinel-alert-triage-fn.kql` to your ADX / Fabric Eventhouse database and invoke it directly in scheduled Sentinel analytics rules or real-time dashboards:

```kql
SigninLogs
| where TimeGenerated > ago(15m)
| project UserPrincipalName, IPAddress, FailedLogins, ImpossibleTravel, RiskyCountry, MfaSatisfied
| invoke SentinelAlertTriage()
| where EscalateToSoc == true
```

## 3. Automated Verification

This example is compiled and verified automatically in Maven CI by `KqlSentinelExampleTest` in `dmn-generator-kql`.
