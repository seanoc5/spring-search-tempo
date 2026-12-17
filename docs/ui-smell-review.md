# UI smell review and Tailwind migration plan

**Status:** proposal for review (issue #177, carve 1 of epic #176). No production code changes.
**Audience:** Sean (decides which carves get filed), then the workers who pick them up cold. Terms are defined at first use.
**Snapshot:** branch base `301e060` (master, 2026-12-16). Line numbers below are from that commit and will drift.

## 1. Summary

Spring Search Tempo has **113 Thymeleaf templates (19,303 lines)** on Bootstrap 5.3.8, Bootstrap Icons 1.11.3 and htmx 2.0.7, all delivered as Gradle webjars (JARs that serve static files). The OconEco UI policy (the shared rules for every OconEco app, in the `oconeco-ui` repo) wants Tailwind 4 plus the shared `oconeco-ui-lib` (Thymeleaf fragments such as `oconeco/table` and `oconeco/panel`).

The measured gap, in numbers:

| Smell | Count | Where |
|---|--:|---|
| Inline `<script>` blocks | 26 in 25 templates (1,658 script lines) | section 3.2 |
| Confirm dialogs (`hx-confirm` or `confirm()`) | 37 sites | section 3.3 |
| Lines carrying `title=` tooltips | 213 | policy bans them (use hover cards) |
| Bootstrap colour utilities (`bg-*`, `text-*`, `border-*` in the Bootstrap palette) | 1,246 | literal colours |
| Inline `style="..."` | 179 | |
| Inline `onclick=` | 63 | |
| Hand-rolled keyboard handlers | 11 sites in 6 templates | section 3.4 |
| Hand-rolled pagers (`ul.pagination`) | 7 sites in 4 templates (incl. the shared `fragments/utils`) | section 3.7 |
| Shared pager calls | 19 in 16 templates | |
| Templates fed JPA entities by controllers | 9 templates, 5 controllers | section 3.5 |
| `localStorage` uses in templates | 10 lines in 3 templates (plus `static/js/app.js`) | |
| Webjar tags (CDN-style delivery) | 6 (4 in layout, 2 in login) | section 3.6 |

The plan is **23 migration carves** (one worker PR each, section 6), asset pipeline first, then page groups ordered so each leaves the app working. The approach is **coexistence**: Tailwind (without its reset) runs next to Bootstrap in one layout until the last carve removes Bootstrap. A per-page two-layout approach does not work because htmx `hx-boost` (set on `body`) swaps only the body on navigation, so the head and its stylesheets from the first page persist.

## 2. Inventory (all 113 templates)

Reconciliation: `git ls-files 'src/main/resources/templates/**' | wc -l` = **113**, and the table rows below total 113. Every template appears exactly once, with the carve that will migrate it.

Column legend. Counts are `grep -c` line counts of the pattern in the template, so a line with two cards counts once; treat them as relative size, not exact component counts.
`card` = `class="card` · `tbl` = `<table` · `btn` = `btn btn-` · `badge` = `badge` · `form` = `<form` · `icon` = `bi bi-` (Bootstrap Icons) · `hx req` = `hx-get/post/put/delete/patch` · `poll` = `hx-trigger` containing `every` (polling).
Smell flags: **S** inline script, **C** confirm, **K** key handler, **T** `title=` (count), **Y** inline `style=` (count), **Pu** shared pager call, **Ph** hand-rolled pager, **O** sort-link or sort-header sites (count), **A** relative-time ("3 hours ago") text (count), **E** controller passes JPA entities to this template. A number after a flag is its count.

### 2.1 Totals by page type

| Page type | Templates | Lines |
|---|--:|--:|
| Index / table pages | 30 | 4,536 |
| Detail pages | 18 | 5,040 |
| Form pages | 24 | 2,517 |
| Dashboard, workspace and launcher pages | 6 | 1,895 |
| Search result pages | 5 | 1,667 |
| Fragments (not decorated by the layout) | 23 | 3,003 |
| Shell and error pages | 7 | 645 |
| **Total** | **113** | **19,303** |

### 2.2 Per-template inventory

#### Index / table pages (30 templates, 4,536 lines)

List pages and sub-listings. Policy wants every one of these as an `oconeco/table` page.

| Template | Lines | card | tbl | btn | badge | form | icon | hx req | poll | Smells | Carve |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|---|---|
| `admin/crawl-runs/list.html` | 201 | 0 | 1 | 4 | 3 | 2 | 5 | 0 | 0 | Pu2 E | P4 |
| `admin/email-contacts/list.html` | 134 | 0 | 1 | 4 | 0 | 2 | 3 | 0 | 0 | Pu1 O8 | P4 |
| `admin/folder-audit/hidden-gems.html` | 97 | 0 | 1 | 7 | 0 | 0 | 7 | 0 | 0 | E | P5 |
| `admin/folder-audit/list.html` | 107 | 0 | 1 | 4 | 3 | 0 | 6 | 0 | 0 | E | P5 |
| `admin/fsfile/metadata-duplicates.html` | 93 | 0 | 1 | 0 | 2 | 0 | 3 | 0 | 0 | T1 Pu1 E | P5 |
| `admin/job-lifecycle/list.html` | 112 | 0 | 1 | 1 | 4 | 0 | 7 | 0 | 0 | T1 E | P4 |
| `admin/orchestrator-runs/list.html` | 100 | 0 | 1 | 1 | 6 | 0 | 7 | 0 | 0 | E | P4 |
| `annotation/list.html` | 47 | 0 | 1 | 3 | 0 | 0 | 0 | 0 | 0 | C1 Pu1 O1 | P3 |
| `batch/list.html` | 454 | 12 | 2 | 8 | 19 | 2 | 16 | 5 | 3 | S1 C3 K1 T7 Y5 Pu1 | P13 |
| `contentChunk/list.html` | 87 | 0 | 1 | 4 | 4 | 0 | 8 | 0 | 0 | C1 T3 | P3 |
| `crawlConfig/files.html` | 246 | 0 | 1 | 1 | 12 | 14 | 3 | 8 | 0 | S1 T1 Y6 Pu1 O3 | P9 |
| `crawlConfig/folders.html` | 225 | 0 | 1 | 1 | 12 | 12 | 4 | 7 | 0 | S1 T1 Y5 Pu1 O3 | P9 |
| `crawlConfig/jobRuns.html` | 133 | 0 | 1 | 0 | 6 | 0 | 2 | 0 | 0 | T2 Y2 Pu1 O1 | P9 |
| `crawlConfig/list.html` | 373 | 0 | 0 | 29 | 0 | 4 | 12 | 2 | 0 | S1 K2 T2 Y1 | P9 |
| `crawlReview/files.html` | 131 | 8 | 1 | 1 | 3 | 0 | 2 | 0 | 0 | Y3 | P11 |
| `crawlReview/folders.html` | 197 | 12 | 1 | 10 | 9 | 0 | 6 | 0 | 0 | S1 T1 | P11 |
| `discovery/list.html` | 174 | 6 | 1 | 8 | 9 | 0 | 13 | 0 | 0 | C1 T2 | P12 |
| `discovery/rules.html` | 287 | 9 | 5 | 5 | 1 | 21 | 5 | 0 | 0 | C1 | P12 |
| `emailAccount/list.html` | 198 | 6 | 1 | 9 | 4 | 12 | 11 | 1 | 1 | T5 Y2 | P6 |
| `emailFolder/list.html` | 116 | 3 | 1 | 5 | 9 | 1 | 3 | 0 | 0 | Y1 | P6 |
| `emailMessage/list.html` | 108 | 0 | 1 | 4 | 5 | 0 | 6 | 0 | 0 | C1 T5 Pu2 O1 | P7 |
| `emailMirror/list.html` | 138 | 0 | 1 | 8 | 6 | 0 | 7 | 1 | 0 | C1 T5 | P8 |
| `emailTag/list.html` | 106 | 3 | 1 | 5 | 2 | 0 | 6 | 0 | 0 | C1 T3 Y1 | P7 |
| `emailTag/messages.html` | 87 | 0 | 1 | 3 | 3 | 0 | 5 | 0 | 0 | T4 Y1 Pu2 | P7 |
| `fSFile/duplicates.html` | 65 | 2 | 1 | 2 | 0 | 0 | 0 | 0 | 0 |  | P2 |
| `fSFile/list.html` | 92 | 0 | 1 | 3 | 1 | 3 | 0 | 0 | 0 | S1 C1 Pu1 O1 | P2 |
| `fSFolder/list.html` | 154 | 0 | 1 | 10 | 3 | 3 | 0 | 0 | 0 | S1 C1 T2 Y2 Pu1 O1 | P2 |
| `oneDriveAccount/list.html` | 142 | 3 | 1 | 4 | 5 | 0 | 8 | 1 | 1 | T3 Y2 | P8 |
| `springRole/list.html` | 54 | 0 | 1 | 3 | 1 | 0 | 0 | 0 | 0 | C1 Pu1 O1 | P1 |
| `springUser/list.html` | 78 | 1 | 1 | 4 | 2 | 0 | 5 | 0 | 0 | C1 T2 Y3 Pu1 | P1 |

#### Detail pages (18 templates, 5,040 lines)

One record (or one run, session or audit) with supporting panels.

| Template | Lines | card | tbl | btn | badge | form | icon | hx req | poll | Smells | Carve |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|---|---|
| `admin/folder-audit/browse.html` | 113 | 0 | 1 | 4 | 5 | 0 | 11 | 0 | 0 | T2 E | P5 |
| `admin/folder-audit/detail.html` | 193 | 2 | 1 | 4 | 5 | 4 | 8 | 0 | 0 | E | P5 |
| `admin/orchestrator-runs/detail.html` | 158 | 0 | 1 | 1 | 10 | 0 | 10 | 0 | 0 | T1 E | P4 |
| `batch/view.html` | 601 | 17 | 6 | 14 | 20 | 0 | 23 | 3 | 1 | S1 C5 T1 Y6 A2 | P13 |
| `contentChunk/view.html` | 311 | 25 | 1 | 3 | 8 | 0 | 22 | 0 | 0 | S2 Y2 | P3 |
| `crawlConfig/discoveryReview.html` | 164 | 3 | 1 | 9 | 6 | 10 | 0 | 0 | 0 |  | P10 |
| `crawlConfig/view.html` | 390 | 22 | 1 | 11 | 6 | 9 | 21 | 1 | 0 | S1 C3 T3 Y6 Pu1 | P10 |
| `crawlReview/folderDetail.html` | 333 | 28 | 2 | 3 | 8 | 0 | 16 | 0 | 0 | T3 | P11 |
| `discovery/classify.html` | 1051 | 16 | 2 | 42 | 15 | 15 | 17 | 2 | 0 | S1 T17 Y8 | P12 |
| `emailAccount/view.html` | 294 | 12 | 0 | 11 | 4 | 15 | 20 | 3 | 0 | C1 Y1 A1 | P6 |
| `emailMessage/view.html` | 220 | 12 | 0 | 6 | 6 | 0 | 13 | 0 | 0 | C1 T1 Y5 | P7 |
| `emailMirror/run.html` | 75 | 3 | 0 | 2 | 0 | 0 | 3 | 0 | 0 | C1 | P8 |
| `emailMirror/view.html` | 127 | 9 | 1 | 3 | 4 | 0 | 3 | 0 | 0 | C1 | P8 |
| `entity/detail.html` | 171 | 2 | 0 | 4 | 5 | 2 | 11 | 0 | 0 | T1 Y1 | P3 |
| `fSFile/view.html` | 339 | 31 | 0 | 3 | 19 | 2 | 0 | 1 | 0 | T2 Y1 Pu1 | P2 |
| `fSFolder/view.html` | 224 | 15 | 0 | 2 | 12 | 0 | 0 | 0 | 0 | T5 Y5 | P2 |
| `oneDriveAccount/view.html` | 179 | 15 | 3 | 6 | 3 | 0 | 7 | 1 | 1 | C2 Y2 | P8 |
| `profile/view.html` | 97 | 2 | 2 | 2 | 2 | 0 | 5 | 0 | 0 | Y4 | P1 |

#### Form pages (24 templates, 2,517 lines)

Create/edit pages and the crawl-config wizard. Field rows come from `fragments/forms :: inputRow` (152 call sites in 14 templates).

| Template | Lines | card | tbl | btn | badge | form | icon | hx req | poll | Smells | Carve |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|---|---|
| `annotation/add.html` | 24 | 0 | 0 | 2 | 0 | 0 | 0 | 0 | 0 |  | P3 |
| `annotation/edit.html` | 25 | 0 | 0 | 2 | 0 | 0 | 0 | 0 | 0 |  | P3 |
| `contentChunk/add.html` | 43 | 0 | 0 | 2 | 0 | 0 | 0 | 0 | 0 |  | P3 |
| `contentChunk/edit.html` | 47 | 0 | 0 | 3 | 0 | 0 | 0 | 0 | 0 |  | P3 |
| `crawlConfig/add.html` | 350 | 14 | 0 | 4 | 10 | 74 | 5 | 0 | 0 |  | P10 |
| `crawlConfig/edit.html` | 383 | 17 | 0 | 3 | 10 | 81 | 5 | 0 | 0 |  | P10 |
| `crawlConfig/wizard.html` | 120 | 6 | 0 | 3 | 1 | 10 | 0 | 0 | 0 | S1 | P10 |
| `emailAccount/add.html` | 179 | 9 | 0 | 3 | 0 | 23 | 5 | 1 | 0 |  | P6 |
| `emailAccount/edit.html` | 223 | 9 | 0 | 4 | 2 | 23 | 7 | 1 | 0 | T1 | P6 |
| `emailMessage/add.html` | 83 | 12 | 0 | 2 | 0 | 0 | 3 | 0 | 0 |  | P7 |
| `emailMessage/edit.html` | 122 | 18 | 0 | 2 | 0 | 0 | 3 | 0 | 0 |  | P7 |
| `emailMirror/add.html` | 154 | 9 | 0 | 2 | 0 | 15 | 4 | 2 | 0 |  | P8 |
| `emailMirror/edit.html` | 178 | 6 | 1 | 2 | 0 | 18 | 3 | 2 | 0 | S1 Y1 | P8 |
| `emailTag/add.html` | 98 | 0 | 0 | 2 | 1 | 5 | 2 | 0 | 0 | S1 Y2 | P7 |
| `emailTag/edit.html` | 98 | 0 | 0 | 2 | 1 | 5 | 2 | 0 | 0 | S1 Y2 | P7 |
| `fSFile/add.html` | 35 | 0 | 0 | 2 | 0 | 0 | 0 | 0 | 0 |  | P2 |
| `fSFile/edit.html` | 37 | 0 | 0 | 3 | 0 | 0 | 0 | 0 | 0 |  | P2 |
| `fSFolder/add.html` | 32 | 0 | 0 | 2 | 0 | 0 | 0 | 0 | 0 |  | P2 |
| `fSFolder/edit.html` | 34 | 0 | 0 | 3 | 0 | 0 | 0 | 0 | 0 |  | P2 |
| `profile/edit.html` | 93 | 2 | 0 | 3 | 0 | 10 | 3 | 0 | 0 |  | P1 |
| `springRole/add.html` | 24 | 0 | 0 | 2 | 0 | 0 | 0 | 0 | 0 |  | P1 |
| `springRole/edit.html` | 25 | 0 | 0 | 2 | 0 | 0 | 0 | 0 | 0 |  | P1 |
| `springUser/add.html` | 47 | 0 | 0 | 2 | 1 | 4 | 0 | 0 | 0 |  | P1 |
| `springUser/edit.html` | 63 | 0 | 0 | 3 | 1 | 5 | 1 | 1 | 0 |  | P1 |

#### Dashboard, workspace and launcher pages (6 templates, 1,895 lines)

Home, system, NLP status, hosts, concept hierarchy and the crawl-review launcher: mixed cards, forms, tables and polled widgets.

| Template | Lines | card | tbl | btn | badge | form | icon | hx req | poll | Smells | Carve |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|---|---|
| `conceptHierarchy/workspace.html` | 206 | 9 | 0 | 4 | 3 | 3 | 4 | 0 | 0 | Y2 | P3 |
| `crawlReview/list.html` | 178 | 12 | 0 | 3 | 0 | 8 | 7 | 0 | 0 | S1 | P11 |
| `home/index.html` | 880 | 28 | 2 | 5 | 38 | 5 | 33 | 1 | 0 | S1 T34 Y14 Ph4 O2 | P15 |
| `host/index.html` | 154 | 6 | 0 | 5 | 1 | 2 | 10 | 4 | 0 | S1 C2 | P11 |
| `nlp/status.html` | 257 | 12 | 1 | 3 | 16 | 2 | 4 | 0 | 0 | S1 Y3 | P15 |
| `system/index.html` | 220 | 8 | 2 | 0 | 4 | 0 | 3 | 1 | 2 | Y3 | P15 |

#### Search result pages (5 templates, 1,667 lines)

One template per search mode. Hits render as Bootstrap `list-group` rows inside cards, not tables.

| Template | Lines | card | tbl | btn | badge | form | icon | hx req | poll | Smells | Carve |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|---|---|
| `search/chunk-results.html` | 254 | 5 | 0 | 4 | 6 | 2 | 16 | 0 | 0 | S1 Y1 | P14 |
| `search/file-results.html` | 163 | 5 | 0 | 4 | 4 | 1 | 14 | 0 | 0 |  | P14 |
| `search/hybrid-results.html` | 314 | 5 | 0 | 2 | 16 | 3 | 11 | 0 | 0 | S1 Y6 | P14 |
| `search/results.html` | 718 | 8 | 0 | 34 | 13 | 7 | 40 | 0 | 0 | S1 K1 T1 Y5 | P14 |
| `search/semantic-results.html` | 218 | 5 | 0 | 2 | 4 | 1 | 10 | 0 | 0 | Y4 | P14 |

#### Fragments (not decorated by the layout) (23 templates, 3,003 lines)

Served by htmx or included by other templates. `fragments/utils`, `fragments/forms` and `fragments/jobIndicator` are shared helpers.

| Template | Lines | card | tbl | btn | badge | form | icon | hx req | poll | Smells | Carve |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|---|---|
| `batch/fragments/jobTypes.html` | 125 | 6 | 0 | 3 | 10 | 0 | 6 | 1 | 0 | T3 Y2 | P13 |
| `batch/fragments/opsSummary.html` | 80 | 2 | 0 | 2 | 0 | 0 | 2 | 0 | 0 |  | P13 |
| `batch/fragments/runningJobs.html` | 148 | 5 | 1 | 7 | 4 | 0 | 9 | 6 | 0 | C4 T5 Y2 | P13 |
| `crawlConfig/fragments/configTable.html` | 235 | 0 | 1 | 4 | 8 | 2 | 5 | 6 | 0 | T11 Y17 Ph1 O1 | P9 |
| `crawlConfig/fragments/enabledToggle.html` | 22 | 0 | 0 | 0 | 2 | 0 | 0 | 2 | 0 | T2 Y2 | P9 |
| `crawlConfig/fragments/inlineEdit.html` | 245 | 0 | 0 | 4 | 4 | 5 | 8 | 11 | 0 | S1 K5 T10 Y17 | P9 |
| `crawlConfig/fragments/validation.html` | 139 | 0 | 2 | 4 | 15 | 0 | 3 | 3 | 0 | C1 T3 Y1 | P9 |
| `discovery/fragments.html` | 300 | 2 | 1 | 26 | 9 | 2 | 7 | 0 | 0 | T30 Y6 | P12 |
| `emailAccount/syncEstimate.html` | 42 | 0 | 0 | 0 | 0 | 0 | 1 | 0 | 0 |  | P6 |
| `emailAccount/syncStatus.html` | 103 | 5 | 0 | 1 | 2 | 0 | 3 | 2 | 3 | Y1 | P6 |
| `emailAccount/validate.html` | 30 | 0 | 0 | 0 | 0 | 0 | 3 | 0 | 0 |  | P6 |
| `emailMirror/dryRun.html` | 61 | 0 | 1 | 0 | 0 | 0 | 3 | 0 | 0 |  | P8 |
| `emailMirror/folderMappings.html` | 80 | 0 | 1 | 0 | 0 | 3 | 2 | 0 | 0 | S1 Y1 | P8 |
| `emailMirror/runProgress.html` | 155 | 6 | 2 | 0 | 13 | 0 | 1 | 1 | 2 | T3 | P8 |
| `fSFile/smart-diff.html` | 160 | 3 | 2 | 4 | 15 | 0 | 0 | 0 | 0 | Y4 | P2 |
| `fragments/forms.html` | 61 | 0 | 0 | 0 | 0 | 13 | 0 | 0 | 0 |  | A7 |
| `fragments/jobIndicator.html` | 98 | 0 | 0 | 0 | 15 | 0 | 3 | 1 | 3 | T3 Y1 | A5 |
| `fragments/utils.html` | 31 | 0 | 0 | 1 | 0 | 2 | 0 | 0 | 0 |  | Z |
| `home/fragments/activityTable.html` | 160 | 0 | 1 | 2 | 0 | 4 | 8 | 0 | 0 | K1 T4 Y14 Ph1 O4 | P15 |
| `home/fragments/crawlConfigsTable.html` | 200 | 0 | 2 | 3 | 2 | 6 | 5 | 4 | 0 | K1 T9 Y26 O4 | P15 |
| `host/fragments.html` | 212 | 8 | 2 | 10 | 9 | 0 | 24 | 0 | 0 | C2 T4 | P11 |
| `springUser/fragments.html` | 107 | 0 | 0 | 6 | 0 | 10 | 5 | 6 | 0 |  | P1 |
| `system/fragments/liveMetrics.html` | 209 | 16 | 1 | 0 | 6 | 0 | 4 | 0 | 0 | Y9 | P15 |

#### Shell and error pages (7 templates, 645 lines)

The layout, login and error pages: what every other page sits in.

| Template | Lines | card | tbl | btn | badge | form | icon | hx req | poll | Smells | Carve |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|---|---|
| `error.html` | 13 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 |  | A5 |
| `error/400.html` | 29 | 0 | 0 | 2 | 0 | 0 | 0 | 0 | 0 |  | A5 |
| `error/404.html` | 21 | 0 | 0 | 2 | 0 | 0 | 0 | 0 | 0 |  | A5 |
| `error/409.html` | 25 | 0 | 0 | 2 | 0 | 0 | 1 | 0 | 0 |  | A5 |
| `error/500.html` | 25 | 0 | 0 | 2 | 0 | 0 | 1 | 0 | 0 |  | A5 |
| `layout.html` | 436 | 0 | 0 | 14 | 2 | 0 | 39 | 3 | 2 | S1 T4 Y2 | A5 |
| `login.html` | 96 | 3 | 0 | 1 | 0 | 7 | 6 | 0 | 0 | Y1 | A5 |

### 2.3 Bootstrap JavaScript API use (blocks removing the Bootstrap bundle)

Bootstrap's JS bundle is loaded in `layout.html:14`. These behaviours depend on it and need a replacement before the bundle can go (each is handled in the carve that owns the page; the layout-level ones in A5):

| Behaviour (`data-bs-*`) | Occurrences | Templates |
|---|--:|---|
| `dismiss="alert"` (closable flash messages) | 37 | 20 templates (5 of the 37 are in `layout.html`) |
| `toggle="collapse"` | 6 | `crawlConfig/view`, `admin/crawl-runs/list`, `home/fragments/crawlConfigsTable`, `contentChunk/view` (2), `discovery/list` |
| `toggle="tab"` | 7 | `home/index` (2), `crawlReview/folderDetail` (2), `contentChunk/view` (3) |
| `toggle="tooltip"` | 7 | `crawlConfig/list`, `crawlConfig/jobRuns`, `crawlConfig/fragments/configTable`, `batch/view` |
| `toggle="dropdown"` | 4 | `layout` (2), `crawlConfig/list`, `emailMessage/view` |
| Modals / offcanvas | 0 | none (good: no dialog migration needed) |
| `spinner-border` (CSS only) | 7 | CSS-only, replaced with a lib or Tailwind spinner |

Policy mapping: tooltips become `oconeco/hover-card` (no `title=`), alerts become the lib toast, tabs and collapse become the panel/`details` pattern, dropdowns become the lib `button` menu or the NavRegistry (the shared navigation registry behind the Ctrl-K palette).

## 3. Smells

Each entry: what is wrong, the count, file:line evidence, and the policy reference. Line numbers are from `301e060`.

### 3.1 Duplicated markup

- **Status badges.** 465 lines in 71 templates colour a badge with a Bootstrap `bg-success|danger|warning|info|secondary|primary` class, and 22 `th:switch` blocks map a status string to a colour by hand. There is no shared status-to-style helper. Policy: status pills and `Cell` helpers in the lib.
- **Page header + card + table scaffolding** is repeated in each of the 30 index pages (list pages); only the columns differ. Policy: one `oconeco/table` page driven by a `TableModel`.
- **Flash messages.** Dismissible alert markup is copied into 20 templates (37 `data-bs-dismiss="alert"` occurrences) instead of one fragment or the lib toast.
- **Form fields.** Good example: `fragments/forms :: inputRow` is used by 14 templates (152 call sites). It is the one place duplication was already removed; the lib's `oconeco/field` replaces it (carve A7).
- **Crawl-config sub-listings** (`crawlConfig/files`, `folders`, `jobRuns`, `fragments/configTable`) repeat the same table + pager + sort header.

### 3.2 Inline `<script>` (26 blocks, 25 templates, 1,658 lines)

Policy (UI-TPL-07): no inline scripts; initialise behaviour in `htmx.onLoad` from a static JS file. The blocks, biggest first (script lines): `discovery/classify.html` 338, `search/results.html` 272, `home/index.html` 229, `crawlConfig/list.html` 165, `batch/view.html` 76, `contentChunk/view.html` 59 (two blocks), `layout.html` 52, `crawlConfig/view.html` 46, `search/chunk-results.html` 40, `batch/list.html` 35, `fSFolder/list.html` 34, `emailMirror/folderMappings.html` 30.

Block locations (file:line of the opening tag): `search/hybrid-results.html:293`, `crawlConfig/list.html:206`, `crawlConfig/view.html:12`, `search/results.html:445`, `emailMirror/edit.html:136`, `search/chunk-results.html:213`, `layout.html:383`, `crawlConfig/wizard.html:88`, `fSFile/list.html:32`, `crawlConfig/folders.html:8`, `emailMirror/folderMappings.html:48`, `crawlConfig/files.html:8`, `emailTag/add.html:73`, `emailTag/edit.html:73`, `host/index.html:141`, `crawlReview/folders.html:174`, `fSFolder/list.html:47`, `contentChunk/view.html:146` and `:279`, `crawlConfig/fragments/inlineEdit.html:218`, `batch/list.html:417`, `discovery/classify.html:582`, `nlp/status.html:239`, `batch/view.html:523`, `home/index.html:620`, `crawlReview/list.html:155`.

Note: `emailTag/add.html:73` and `emailTag/edit.html:73` sit in a `layout:fragment="scripts"` slot. The layout has no matching `layout:fragment="scripts"` insertion point that I could find, so those two blocks are probably dead code. **Unverified**: I did not render the pages to confirm.

Related: 63 inline `onclick=` attributes and the script in `layout.html:383-410` (theme/sidebar state) are the same smell in attribute form.

### 3.3 `hx-confirm` and `confirm()` (37 sites)

Policy (UI-FRS-03): no `hx-confirm`. Use soft delete plus Undo toast, or the shared `<dialog>` confirm for destructive actions.

`batch/view.html` 74, 82, 91, 100, 109 · `batch/list.html` 41, 190, 361 · `batch/fragments/runningJobs.html` 31, 38, 103, 111 · `host/index.html` 25, 33 · `host/fragments.html` 53, 135 · `crawlConfig/view.html` 19, 321, 344 · `oneDriveAccount/view.html` 161, 168 · `emailMirror/run.html` 32 · `emailMirror/list.html` 113 · `emailMirror/view.html` 118 · `emailAccount/view.html` 251 · `emailMessage/list.html` 90 · `emailMessage/view.html` 28 · `emailTag/list.html` 74 · `springUser/list.html` 62 · `springRole/list.html` 42 · `fSFile/list.html` 80 · `fSFolder/list.html` 142 · `contentChunk/list.html` 74 · `annotation/list.html` 35 · `discovery/list.html` 158 · `discovery/rules.html` 271 · `crawlConfig/fragments/validation.html` 58.

Most are deletes (candidates for soft delete + Undo). Job stop/kill and host actions in `batch/*` and `host/*` are the real destructive cases that need the shared dialog.

### 3.4 Ad-hoc key handlers (11 sites in 6 templates)

Policy (UI-KEY-01): register shortcuts in the lib's `keymap.js`; no raw `keydown`.
`crawlConfig/list.html:102, 224` (search-as-you-type `keyup` trigger and a script that fires it; the lib's table-search replaces both) · `crawlConfig/fragments/inlineEdit.html` 36, 70, 117, 155, 201 (inline-edit fields: Enter/Esc) · `search/results.html:681` · `home/fragments/activityTable.html:32` · `home/fragments/crawlConfigsTable.html:42` · `batch/list.html:430`. Also `static/js/app.js` carries its own `ToastManager` and `GlobalLoadingOverlay`, which the lib's toast replaces.

### 3.5 Entities passed straight to templates (9 templates, 5 controllers)

Policy: view-model, not entity. Five admin controllers pass JPA entities (or repository results) to the model, and they also inject repositories directly, which breaks the Spring Modulith rule that the web layer talks to services:

| Controller | Repository refs | Templates affected |
|---|--:|---|
| `FolderAuditAdminController` | 17 | `admin/folder-audit/list`, `browse`, `detail`, `hidden-gems` |
| `CrawlRunMetricsAdminController` | 9 | `admin/crawl-runs/list` |
| `FsCrawlOrchestratorAdminController` | 8 | `admin/orchestrator-runs/list`, `detail` |
| `FSFileMetadataDuplicateAdminController` | 4 | `admin/fsfile/metadata-duplicates` |
| `JobLifecycleAdminController` | 3 | `admin/job-lifecycle/list` |

My first tally said six controllers; on re-check by template path only these five serve the nine templates. The remaining ~29 controllers were **not audited** line by line, only by the template-to-controller path above. Carves P4 and P5 must introduce view-model DTOs and service methods as part of the table migration, because `oconeco/table` needs a `TableModel`, not entities.

### 3.6 Webjar delivery and external tags

All assets are served from Gradle webjars, not a CDN, so there is no third-party network dependency, but the same smell (hard-coded versions in templates) applies:

- `layout.html:8` Bootstrap CSS 5.3.8 · `:9` Bootstrap Icons CSS 1.11.3 · `:14` Bootstrap bundle JS · `:15` htmx 2.0.7
- `login.html:8-9` Bootstrap CSS and icons (login does not use the layout)
- `build.gradle.kts:81-83` the three webjar dependencies.

### 3.7 Hand-rolled pagers and sort headers

- `fragments/utils.html:6` is the shared pager fragment (19 call sites in 16 templates). It is itself a hand-rolled `ul.pagination`; the lib's `oconeco/table` pager (with the Rows select and editable page box) replaces it, so fixing this one fragment (carve Z) and the table carve per page covers all callers.
- Hand-rolled outside the shared fragment: `crawlConfig/fragments/configTable.html:203`, `home/fragments/activityTable.html:139`, `home/index.html:401, 420, 520, 539`.
- **Sort headers** use hand-built links (`?sort=...`) at 31 sites, concentrated in `admin/email-contacts/list` (8), `home/fragments/crawlConfigsTable` (4), `home/fragments/activityTable` (4), `crawlConfig/files` and `folders` (3 each). There is **no `aria-sort`** anywhere (0 occurrences), which policy requires on every sortable column. `oconeco/table` supplies it.

### 3.8 Literal colours and inline styles

- 1,246 Bootstrap colour utilities (`bg-light`, `text-muted`, `text-success`, `border-*`, and so on). With the palette locked (`@theme { --color-*: initial; }`) none of these compile, so each must become a theme token. This is the single biggest mechanical rewrite, and is why most carves touch every line of their templates.
- 179 inline `style="..."` attributes; the heaviest are `home/fragments/crawlConfigsTable` (26), `crawlConfig/fragments/configTable` (17), `home/index` (14), `home/fragments/activityTable` (14).
- `static/css/app.css` (785 lines) is app CSS written against Bootstrap variables.

### 3.9 Card layouts where policy wants tables

- The five **search result pages** (`search/results`, `file-results`, `chunk-results`, `semantic-results`, `hybrid-results`) render hits as Bootstrap `list-group` rows inside cards. Policy §3 says searchable record lists are tables with a primary field, hover cards and a `Rows` pager.
- `batch/fragments/jobTypes.html` renders job types as a grid of cards grouped by category (Crawl, Processing, Sync).
- `crawlReview/list.html` is a launcher made of two upload-form cards; it is a form page, not a record list (I reclassified it from "index" to "dashboard/launcher").
- Index pages: **29 of 30 already use `<table`** (34 tables in all), so most index conversions are table-to-`oconeco/table`, not card-to-table. The exception is `crawlConfig/list.html`, which builds its table in a fragment.
- 45 further `<table` elements live in detail pages and fragments; each is a mini-table (`oconeco/mini-table`) candidate.

### 3.10 Other

- **`localStorage`**: `layout.html:394-409`, `search/results.html:411, 502, 512, 517`, `fSFolder/list.html:60, 67`, and `static/js/app.js`. Policy: panel and view state is stored server-side (`PanelState`, `user_view_prefs`).
- **No footer on working pages**: `layout.html:368` renders `admin-footer`.
- **Right-hand details panel**: `layout.html:301` (`admin-details`) with a toggle at `:325` is the app's own version of the lib's `oconeco/split`.

## 4. Replacing webjars with a Tailwind build

### 4.1 Today

`build.gradle.kts:81-83` pulls three webjars (`bootstrap` 5.3.8, `bootstrap-icons` 1.11.3, `htmx.org` 2.0.7). Spring serves them under `/webjars/...` and the templates hard-code the versions (`layout.html:8,9,14,15`, `login.html:8,9`). There is no front-end build step: `static/css/app.css` (785 lines) and `static/js/app.js` are served as written.

### 4.2 Target

Per `tailwind-4.md` in the shared UI reference: Tailwind v4 is configured in CSS, not in `tailwind.config.js`. One source file, for example `src/main/frontend/app.css`:

```css
@import "tailwindcss";
@import "../../../oconeco-ui/css/themes.css";   /* shared theme tokens (slate-indigo for this app) */
@source "../../../oconeco-ui/src/main/resources/templates";  /* scan the lib's fragments */
@theme { --color-*: initial; }                  /* lock the palette: literal colours cannot compile */
@theme inline { --color-surface: var(--surface); --color-ink: var(--ink); /* ...token map */ }
@layer base { * { border-color: var(--line); } }
```

The exact import paths depend on the lib layout and are **unverified** (I could read the policy and `oconeco-ui-lib.md` but not the lib's source tree). The A1 worker confirms them.

### 4.3 What the Gradle build gains

1. **A CSS build task** that runs the Tailwind CLI over `src/main/frontend/app.css` and writes `build/generated/tailwind/static/css/tailwind.css`, wired as an input of `processResources` so `bootRun`, `bootJar` and tests all see it. Two ways to run the CLI:
   - **Standalone CLI binary** (no Node). A small `Exec` task plus a download-and-checksum task (or a vendored binary under `tools/`). Fewer moving parts, matches a Kotlin-only team. **Recommended.**
   - **Node via the `com.github.node-gradle.node` plugin** and `npm`. More flexible if the lib ships JS that needs bundling, at the cost of Node in CI and every worker container.
2. **Task inputs/outputs declared** so Gradle skips the build when templates and CSS are unchanged (the build scans templates, so templates are inputs).
3. **A dev watch mode** (`tailwindcss --watch`), run by the operator in the `util` window, since workers must not leave background processes.
4. **The lib as a subproject**: the `oconeco-ui` git submodule plus `include(":oconeco-ui-lib")` in `settings.gradle.kts` and `implementation(project(":oconeco-ui-lib"))`. The lib's Spring Boot and Kotlin plugin versions must match this app's (Boot 3.5.7, Kotlin 1.9.25); a mismatch is a build failure, not a warning. **Unverified** against the lib's current `build.gradle.kts`.
5. **Dependency removals** at the end: `org.webjars:bootstrap` and `org.webjars.npm:bootstrap-icons`. htmx stays unless the lib bundles its own copy (**Decide D3**).
6. **CI**: the CI image needs the Tailwind binary (or Node). The first carve must prove `./gradlew test` is green in the swarm container before any page work depends on it.

### 4.4 Icons

Bootstrap Icons (`bi bi-*`) appear on every page (icon counts are in the inventory). The lib's `oconeco/entity-icons` and the policy's glyph rules use lucide-style SVG icons. Whether the lib ships an icon set that replaces `bi-*` one for one is **unverified**. Until it does, carve A1 keeps `bootstrap-icons` and removes it in Z (**Decide D2**).

### 4.5 Coexistence (why carves can ship one at a time)

Tailwind 4 normally includes a CSS reset (preflight) that would restyle every Bootstrap page. Import the layers without it (`@import "tailwindcss/theme"; @import "tailwindcss/utilities";`) so utilities are available beside Bootstrap with no global restyle. Migrated pages then use lib markup, unmigrated pages keep Bootstrap markup, and both render in the same `layout.html`. Whether this coexistence holds with the locked palette and Bootstrap's own `.card`/`.btn` class names is **unproven**; carve A1 starts with a render spike on three pages (one index, one form, one dashboard) and stops with a Decision if it fails.

## 5. Mapping to the OconEco shared pieces

(Policy §3 tables and filters, §5 table behaviour, §8 chrome. The markup for each piece is on corpusminder-spring `/admin/ui-kit`, which I could not read from here; the mapping uses the policy text and the lib doc.)

| This app today | Replaced by | Applies to |
|---|---|---|
| Page header + `card` + `<table>` + `fragments/utils` pager + sort links | `oconeco/table` page (title, filters panel, table-search, Rows pager, `aria-sort`, expand row, pop-out icon) | the 30 index pages and the 45 secondary tables as `oconeco/mini-table` |
| `fragments/utils :: searchFilter` and ad-hoc filter forms with a Filter button | `oconeco/filters :: panel` (apply on change, no Filter button) and `oconeco/table-search` | every list page with filters |
| Cards with a titled header | `oconeco/panel` (fold, resize, viewport-fit on by default) | detail pages, dashboards |
| Right-hand `admin-details` aside (`layout.html:301`) | `oconeco/split :: handle(id, pct)` saved in `PanelState.widthPct` | layout plus pages with a rail |
| `btn btn-*` (and per-row solid primary buttons) | `oconeco/button` | all pages |
| `inputRow` / `fieldErrors` / `globalErrors` in `fragments/forms` | `oconeco/field` | 14 form templates, carve A7 |
| Bootstrap alerts with `data-bs-dismiss` and `ToastManager` in `app.js` | lib toast and undo-toast | layout plus 20 templates |
| `hx-confirm` (37) | soft delete + Undo toast, or shared `<dialog>` for destructive stops | carves per page |
| Status badges (465 lines) | state pill (`<button aria-pressed>`) for two-state values, `badge-ok/warn/bad` tokens for status | 71 templates |
| Sidebar nav in `layout.html:96-270` | `oconeco/frame` plus the NavRegistry and Ctrl-K palette | carve A5 |
| Theme/sidebar state in `localStorage` | `PanelState` and `user_settings` (server-side) with `PanelStatesAdvice` | carves A3 and A5 |
| Ad-hoc `keydown` (11 sites) | `keymap.js` registrations | carves per page |
| Search hits as `list-group` | `oconeco/table` page with an engine chip (Keyword/Semantic) and side-by-side compare | the 5 search pages (P14) |
| `title=` (213 lines) | `oconeco/hover-card` | everywhere; mechanical |

Which pages become `ui/table` pages: the 30 index pages in carves P1, P2, P3 (list pages), P4, P5, P6, P7, P8, P9, P11 (list pages), P12, P13 and P15 (the activity and crawl-config tables on the home page); the five search pages in P14. Pages that stay non-table: the 24 forms (A7 and per-carve `field` swaps), the dashboards (`home`, `system`, `nlp`, `host`, `conceptHierarchy`, `crawlReview/list`) which become panel layouts with mini-tables.

Chrome replaced: `layout.html` sidebar, header, profile menu, footer and details aside (A5), `login.html`, `error.html` and `error/*`.

## 6. Proposed migration carves

Each carve is one worker PR. Order matters: A-carves first (assets, then shell), then P-carves, then Z. Risk uses the swarm rubric: a multi-file refactor is 🔴 high and needs an explicit `merge PR <N> red`, so most P-carves are 🔴; A1 and A2 touch the build only and are 🟡 or 🔴 depending on the diff.

### 6.1 Asset and shell carves (A)

| Carve | Scope | Depends on | Done-check |
|---|---|---|---|
| **A1** | Tailwind build in Gradle (section 4.3), `app.css` with tokens, no-preflight coexistence, render spike on 3 pages | none | `./gradlew test` and `bootJar` green; the generated `tailwind.css` is served; the 3 spike pages render unchanged (screenshots attached) |
| **A2** | Add `oconeco-ui` submodule and Gradle subproject; align plugin versions; mount the lib's templates and static resources | A1 | App boots; `oconeco/panel` renders on a scratch page; `ModularityTest` green |
| **A3** | Server-side state: `PanelState`, `user_view_prefs`, `user_settings` entities/tables and `PanelStatesAdvice` | A2 | Integration test saves and reloads a panel state; schema applied by `ddl-auto: update` plus `essential-postgres-features.sql` if needed |
| **A4** | Lib JS wiring: `keymap.js`, toast and undo-toast, `htmx.onLoad` init; delete `ToastManager` and `GlobalLoadingOverlay` from `app.js` | A2 | A toast and a keymap shortcut work on a scratch page; no inline script added |
| **A5** | Layout shell: `layout.html`, `login.html`, `error.html`, `error/*`, `fragments/jobIndicator` (8 templates, 743 lines). Frame, NavRegistry, Ctrl-K, theme, `split` details aside; localStorage removed; footer removed | A1-A4 | Every page still renders under the new shell (smoke test over the nav links); no `localStorage` in the layout |
| **A6** | Bootstrap-JS replacements as shared fragments: dismissible alert to toast, tooltip to hover-card, collapse/tab pattern, dropdown/menu | A4, A5 | Replacement fragments exist and are demonstrated on one page each; counts in section 2.3 are the checklist |
| **A7** | `fragments/forms` (`inputRow`, `fieldErrors`, `globalErrors`) re-implemented on `oconeco/field` with the same call signature (1 template, 61 lines) | A2 | The 14 form templates render unchanged through the new fragment; a form-binding test passes |

### 6.2 Page carves (P), by area

Counts are templates and template lines from the inventory (they sum to 113 with A5, A7 and Z). Each P carve: rewrite markup to lib fragments, replace literal colours with tokens, remove its inline scripts, `hx-confirm` and `title=`, introduce view-model DTOs where entities leak, and add or extend a render test per page.

| Carve | Area | Templates / lines | Notes and checks |
|---|---|--:|---|
| **P1** | `springRole`, `springUser`, `profile` | 9 / 588 | Smallest, simplest; proves the table and form pattern. Check: list pages render rows and the Rows pager; role/user CRUD tests green |
| **P2** | `fSFile`, `fSFolder` | 10 / 1,172 | Core data pages; 2 inline scripts, 2 confirms. Check: file/folder list, view and smart-diff pages render |
| **P3** | `contentChunk`, `annotation`, `entity`, `conceptHierarchy` | 9 / 961 | `contentChunk/view` has tabs and collapse (A6) |
| **P4** | `admin/job-lifecycle`, `admin/orchestrator-runs`, `admin/crawl-runs`, `admin/email-contacts` | 5 / 705 | Entity leaks (3 controllers): add view-models and services |
| **P5** | `admin/folder-audit`, `admin/fsfile` | 5 / 603 | Entity leaks (2 controllers) |
| **P6** | `emailAccount`, `emailFolder` | 8 / 1,185 | Includes htmx-polled sync fragments (`syncStatus`, `syncEstimate`) |
| **P7** | `emailMessage`, `emailTag` | 8 / 922 | Dead `scripts` slot in `emailTag/add` and `edit` |
| **P8** | `emailMirror`, `oneDriveAccount` | 10 / 1,289 | Progress fragments and polling |
| **P9** | `crawlConfig` list, files, folders, jobRuns and fragments | 8 / 1,618 | Hand-rolled pager and 11 `title=` in `configTable`; 4 inline scripts (list, files, folders, inline edit); five key handlers in `fragments/inlineEdit` |
| **P10** | `crawlConfig` view, wizard and the rest (not the list pages or fragments, which are P9) | 5 / 1,407 | 3 confirms in `view` |
| **P11** | `crawlReview`, `host` | 6 / 1,205 | Confirms in `host`; `crawlReview` upload launcher |
| **P12** | `discovery` | 4 / 1,812 | `classify.html` has a 338-line inline script: needs its own module in `static/js` |
| **P13** | `batch` | 5 / 1,408 | 12 confirms, polling fragments, a card grid (`jobTypes`) to convert |
| **P14** | `search/*` | 5 / 1,667 | Largest behaviour change: cards to table, engine chips, compare view; one 272-line inline script in `results` |
| **P15** | `home`, `system`, `nlp` | 6 / 1,926 | Dashboards; 4 hand-rolled pagers and 34 `title=` in `home/index` |

Splitting guidance: P9, P12, P13, P14 and P15 are the biggest (1,600 to 1,900 template lines). If a worker finds one too big for a PR, split it per page and say so in the PR; do not skip the render check.

### 6.3 Final carve

| Carve | Scope | Depends on | Done-check |
|---|---|---|---|
| **Z** | Delete `fragments/utils.html` (1 template, 31 lines; its pager has no callers left), remove the Bootstrap CSS/JS and Bootstrap Icons webjars and tags, delete Bootstrap-specific rules from `app.css`, remove no-preflight coexistence shim | all P carves | `grep -r 'bootstrap\|data-bs-\|bi bi-\|btn btn-' src/main` returns nothing; `./gradlew test` green; `bootJar` smaller |

### 6.4 Carve lists (every template, exactly once)

- **A5** (8 templates, 743 lines): `error.html`, `error/400.html`, `error/404.html`, `error/409.html`, `error/500.html`, `fragments/jobIndicator.html`, `layout.html`, `login.html`
- **A7** (1 templates, 61 lines): `fragments/forms.html`
- **P1** (9 templates, 588 lines): `profile/edit.html`, `profile/view.html`, `springRole/add.html`, `springRole/edit.html`, `springRole/list.html`, `springUser/add.html`, `springUser/edit.html`, `springUser/fragments.html`, `springUser/list.html`
- **P2** (10 templates, 1,172 lines): `fSFile/add.html`, `fSFile/duplicates.html`, `fSFile/edit.html`, `fSFile/list.html`, `fSFile/smart-diff.html`, `fSFile/view.html`, `fSFolder/add.html`, `fSFolder/edit.html`, `fSFolder/list.html`, `fSFolder/view.html`
- **P3** (9 templates, 961 lines): `annotation/add.html`, `annotation/edit.html`, `annotation/list.html`, `conceptHierarchy/workspace.html`, `contentChunk/add.html`, `contentChunk/edit.html`, `contentChunk/list.html`, `contentChunk/view.html`, `entity/detail.html`
- **P4** (5 templates, 705 lines): `admin/crawl-runs/list.html`, `admin/email-contacts/list.html`, `admin/job-lifecycle/list.html`, `admin/orchestrator-runs/detail.html`, `admin/orchestrator-runs/list.html`
- **P5** (5 templates, 603 lines): `admin/folder-audit/browse.html`, `admin/folder-audit/detail.html`, `admin/folder-audit/hidden-gems.html`, `admin/folder-audit/list.html`, `admin/fsfile/metadata-duplicates.html`
- **P6** (8 templates, 1,185 lines): `emailAccount/add.html`, `emailAccount/edit.html`, `emailAccount/list.html`, `emailAccount/syncEstimate.html`, `emailAccount/syncStatus.html`, `emailAccount/validate.html`, `emailAccount/view.html`, `emailFolder/list.html`
- **P7** (8 templates, 922 lines): `emailMessage/add.html`, `emailMessage/edit.html`, `emailMessage/list.html`, `emailMessage/view.html`, `emailTag/add.html`, `emailTag/edit.html`, `emailTag/list.html`, `emailTag/messages.html`
- **P8** (10 templates, 1,289 lines): `emailMirror/add.html`, `emailMirror/dryRun.html`, `emailMirror/edit.html`, `emailMirror/folderMappings.html`, `emailMirror/list.html`, `emailMirror/run.html`, `emailMirror/runProgress.html`, `emailMirror/view.html`, `oneDriveAccount/list.html`, `oneDriveAccount/view.html`
- **P9** (8 templates, 1,618 lines): `crawlConfig/files.html`, `crawlConfig/folders.html`, `crawlConfig/fragments/configTable.html`, `crawlConfig/fragments/enabledToggle.html`, `crawlConfig/fragments/inlineEdit.html`, `crawlConfig/fragments/validation.html`, `crawlConfig/jobRuns.html`, `crawlConfig/list.html`
- **P10** (5 templates, 1,407 lines): `crawlConfig/add.html`, `crawlConfig/discoveryReview.html`, `crawlConfig/edit.html`, `crawlConfig/view.html`, `crawlConfig/wizard.html`
- **P11** (6 templates, 1,205 lines): `crawlReview/files.html`, `crawlReview/folderDetail.html`, `crawlReview/folders.html`, `crawlReview/list.html`, `host/fragments.html`, `host/index.html`
- **P12** (4 templates, 1,812 lines): `discovery/classify.html`, `discovery/fragments.html`, `discovery/list.html`, `discovery/rules.html`
- **P13** (5 templates, 1,408 lines): `batch/fragments/jobTypes.html`, `batch/fragments/opsSummary.html`, `batch/fragments/runningJobs.html`, `batch/list.html`, `batch/view.html`
- **P14** (5 templates, 1,667 lines): `search/chunk-results.html`, `search/file-results.html`, `search/hybrid-results.html`, `search/results.html`, `search/semantic-results.html`
- **P15** (6 templates, 1,926 lines): `home/fragments/activityTable.html`, `home/fragments/crawlConfigsTable.html`, `home/index.html`, `nlp/status.html`, `system/fragments/liveMetrics.html`, `system/index.html`
- **Z** (1 templates, 31 lines): `fragments/utils.html`

## 7. Open decisions

**D1. Standalone Tailwind CLI or Node plugin for the build?**

| Option | Pros | Cons |
|---|---|---|
| A. Standalone CLI binary | No Node; small Gradle task; simple CI | Binary download and checksum to maintain; cannot bundle JS |
| B. `node-gradle` plugin | Familiar `npm` flow; can bundle lib JS | Node in CI and every worker container |

✅ Recommend A, unless the lib needs a JS bundle step (then B). Default if silent: A1's worker uses A.

**D2. Keep Bootstrap Icons until the end, or move to the lib's icons per carve?** Recommend keep until Z (one removal, no mixed icon sets per page). Default if silent: keep. Depends on whether the lib ships a matching icon set (unverified).

**D3. Keep the htmx webjar or take htmx from the lib?** Recommend keep the webjar (already pinned at 2.0.7). Default if silent: keep.

**D4. Order of page carves.** Recommend P1 first (smallest, proves the pattern), then the high-traffic data pages P2, P3, then the rest; P14 (search) last of the P carves because it changes behaviour the most. Default if silent: numeric order.

**D5. Who files the carves?** The issue says Sean reviews this plan before carves are filed. Default if silent: nothing is filed.

## 8. Findings

- Index pages are mostly tables already (29 of 30), so the migration is a fragment swap, not a layout redesign. The cost is the 1,246 colour utilities and 213 `title=` attributes, which touch almost every line.
- Five admin controllers inject repositories directly and pass entities to templates. This is both a UI-policy smell and a Modulith boundary violation. Fix inside P4 and P5.
- The shared pager (`fragments/utils`) is itself a hand-rolled Bootstrap pager used by 16 templates; it has no `aria-sort` or Rows select and is retired in Z.
- `emailTag/add.html:73` and `emailTag/edit.html:73` use a `scripts` layout slot that the layout appears not to render (unverified).
- No Bootstrap modals or offcanvas are used, so no dialog migration is needed beyond the shared confirm.

## 9. What this review did not cover

- About 29 controllers outside the five above were not read line by line; entity leakage there is unknown.
- Nothing was rendered. Counts come from `grep`; component counts are line counts, not DOM counts.
- The `/admin/ui-kit` markup and the lib's source tree were not readable from this worktree; lib paths and fragment signatures come from the policy and lib docs and must be re-checked in A1/A2.
- Whether the no-preflight coexistence works is untested (spike in A1).

## 10. Appendix: how the counts were produced

Run from the repo root. These reproduce the numbers above (the inventory used the same patterns):

```bash
git ls-files 'src/main/resources/templates/**' | wc -l            # 113
grep -rnE '<script(\s[^>]*)?>' src/main/resources/templates | grep -vc 'src='   # 26 inline script tags
grep -rnE 'hx-confirm|confirm\(' src/main/resources/templates | wc -l            # 37 (approx; see 3.3 list)
grep -rcE ' title="|th:title=' src/main/resources/templates                      # 213 total
grep -rn 'data-bs-' src/main/resources/templates | wc -l                         # Bootstrap JS API
grep -rc 'aria-sort' src/main/resources/templates | awk -F: '{s+=$2} END{print s}'   # 0
```

Page-type classification is by path and by content: forms are `*/add|edit|form|wizard`, fragments are anything under `fragments/` or served only by htmx, search pages are `search/*`, dashboards are the six named in 2.1, shell is layout/login/error. Carve membership is by directory (section 6.4).
