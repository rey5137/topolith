# Extraction report

report-version: 1

| Input | Value |
| --- | --- |
| module-id | payment |
| modules | 2 |
| apis | 0 |
| baselines | 1 |
| migrations | 0 |
| classes | 2 |
| skipped-classes | 0 |
| recorded-files | 0 |
| recorded-tests | 0 |

## Recording

| Field | Value |
| --- | --- |
| format-version | unknown |
| run-id | unknown |
| coverage | not\-requested |
| coverage-scope | unknown |
| status | unknown |
| policy | unknown |
| contexts | \[\] |
| audit | unknown |

## Findings


### BLOCKER

#### FROZEN_NON_API_REFERENCE

| Field | Value |
| --- | --- |
| severity | BLOCKER |
| evidence.from | example\.payment\.Payment |
| evidence.to | example\.user\.User |
| class | example\.payment\.Payment |
| class | example\.user\.User |
| message | example\.payment\.Payment \-&gt; example\.user\.User is a frozen non\-API dependency across the moved module boundary\. |
| fix | Replace the dependency with a contract in the target module's API package\. |


## Not visible to bytecode

- Reflection
- SpEL
- Spring Data derived and native queries
- String\-built SQL
- Physical naming strategies
- Calls through a dependency absent from the host class path
- Higher\-order calls outside Iterable\.forEach, Map\.forEach, Iterator\.forEachRemaining and java\.util\.stream
- Recorded calls measure eligible internal observations only; skipped modes, disabled observations and unexecuted code are unmeasured\. Absence of a finding does not prove absence of call cost\.
