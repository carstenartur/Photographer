# CR3 Research Results

This is the curated entry point to durable CR3/CRX research evidence. Each result records fixed inputs, the changed variable or observation boundary, quantitative evidence, verdict and next step.

Generated and dated reports are evidence snapshots. The maintained interpretation of their current relevance is in [Current state](../current-state.md) and [Open hypotheses](../open-hypotheses.md).

| Date | Hypothesis / observation | Status | Durable report |
|---|---|---|---|
| 2026-06-14 | B1/B2/B3 predictor state | B1 PARTIAL; B2/B3 REJECTED | [Predictor state](../../cr3-results/2026-06-14-B1-predictor-state-isolation.md) |
| 2026-06-14 | B1/B4 predictor families | B1 narrowed; B4 REJECTED | [Predictor matrix](../../cr3-results/2026-06-14-predictor-evidence-matrix.md) |
| 2026-06-14 | External-reference baseline | COMPLETE | [Reference comparison](../../cr3-results/reference-comparison.md) |
| 2026-06-16 | Pedestal / DC hypothesis | SUPPORTED diagnostic result; not a blanket entropy fix | [Pedestal validation](../../cr3-results/2026-06-16-pedestal-hypothesis-validation.md) |
| 2026-07-03 | Pipeline audit | Stage 6 earliest verified semantic failure | [Stage audit](../../cr3-results/2026-07-03-cr3-pipeline-stage-audit.md) |
| 2026-07-19 | D5 sign mapping | REJECTED | [D5](../../cr3-results/2026-07-19-D5-sign-mapping-discriminator.md) |
| 2026-07-20 | D6 approximate K bracket | REJECTED | [D6](../../cr3-results/2026-07-20-D6-k-adaptation-discriminator.md) |
| 2026-07-20 | D7 first K/bit divergence | COMPLETE; zero-symbol cause | [D7](../../cr3-results/2026-07-20-D7-first-k-divergence.md) |
| 2026-07-20 | D8 zero-contracted K bracket | PARTIAL | [D8](../../cr3-results/2026-07-20-D8-zero-contracted-k.md) |
| 2026-07-20 | D9 first non-zero K divergence | COMPLETE; NO COMMON CAUSE | [D9](../../cr3-results/2026-07-20-D9-first-nonzero-k-divergence.md) |
| 2026-07-20 | D10 transition/outcome matrix | COMPLETE; NO PREDICTIVE CLASS | [D10](../../cr3-results/2026-07-20-D10-k-transition-outcome-matrix.md) |
| 2026-07-20 | D11 Canon K primary-source audit | COMPLETE; EXACT BASE CANDIDATE | [D11](../../cr3-results/2026-07-20-D11-canon-k-source-audit.md) |
| 2026-07-20 | D12 exact code-length K bracket | PARTIAL | [D12](../../cr3-results/2026-07-20-D12-exact-k-bracket.md) |
| 2026-07-20 | D13 tentative-symbol context and lossless topology | COMPLETE; PRIMARY SOURCE OR MAPPING INSUFFICIENT | [D13](../../cr3-results/2026-07-20-D13-context-topology.md) |
| 2026-07-23 | RG1 LibRaw-guided first reference divergence | COMPLETE observation; semantics still insufficient | [RG1](../../cr3-results/2026-07-23-RG1-libraw-guided-first-divergence.md) |
| 2026-11-14 | Conditional mode flag and two public C-RAW sensor references | Lossless mapping rejected on 88/88. C-RAW external rasters match at all 52,207,568 sites. | [RG2 results](../../cr3-results/2026-11-14-crx/README.md) |
| 2026-11-14 | First two native lossless Bayer values with a frozen reader | Both sites exact on 88 discovery and 32 held-out streams. First-site causal predictions confirmed in 30/30 cases. | [RG3 opening measurements](../../cr3-results/2026-11-14-crx-opening/README.md) |
| 2026-11-14 | Complete native lossless import | All 365,774,016 native values exact in the normal Java RAW import on 15 files | [RG4 full mosaics](../../cr3-results/2026-11-14-crx-native/README.md) |
| 2026-11-14 | Native three-level C-RAW decoding | Six reference rasters, 146,467,152 native samples | [RG5 full mosaics](../../cr3-results/2026-11-14-crx-wavelet/README.md) |
| 2026-11-22 | One-tile V1 C-RAW and wider camera panel | Single-tile RP crop verified. All 26 files match 690,078,496 native sensor values. | [RG6 camera and crop results](../../cr3-results/2026-11-22-crx-camera-coverage/README.md) |
| 2026-11-22 | Adaptive single-tile V2 C-RAW | 14 files from nine models match all 369,019,808 native values. | [RG7 adaptive C-RAW results](../../cr3-results/2026-11-22-crx-adaptive/README.md) |
| 2026-12-01 | Validated RAW sample addressing and explicit EOS R secondary-track selection ([#476](https://github.com/carstenartur/Photographer/issues/476)) | SUPPORTED for synthetic controls and both recorded EOS R extents. Encoded and native hashes match; zero differing sites across 24,806,400 sensor values. | [Fixed sample-addressing experiment](../../cr3-results/2026-12-01-raw-samples/README.md) |
| 2026-12-15 | RAW entropy throughput on the macro sweep and camera fixtures | Mixed results. Keep the existing codec. | [PERF1 measurements](../../cr3-results/2026-12-15-entropy-replay/README.md) |

## Current verdict

RG4 verifies complete lossless native Bayer reconstruction for the measured 14-bit four-plane V1 layout. RG5 verifies the full three-level C-RAW reconstruction on four public files and two project-owned PowerShot captures.
RG6 adds the one-tile V1 crop, selected-track version routing and a wider
V1 camera panel. RG7 verifies the measured adaptive V2 profile.

The [optical and detail replay study](../../cr3-results/2026-12-15-balanced-import/README.md) records PERF12 and PERF13. The scheduler reduced the optical stage cost in paired tests. The packaged CRX prefix experiment was inconclusive, so the existing detail decoder remains in use.

The [windowed import comparison](../../cr3-results/2026-12-15-windowed-import/README.md) records PERF7 through PERF11. It includes the costs of full-frame and sampled RGB16 imports, a direct comparison with LibRaw 0.22.3 and the memory limit for a 65-frame RAW merge.

The [profiled import comparison](../../cr3-results/2026-12-15-profiled-import/README.md) measures RGB16 and Bayer imports against LibRaw 0.22.3, checks all 999 native R5 Mark II mosaics and records the decisions for PERF3 through PERF6.

The [whole-row detail replay](../../cr3-results/2026-12-15-detail-rows/README.md) checks coefficient and bit-position agreement for V1 and V2 and measures sensor, RGB16 and fusion throughput.

The [sample-addressing experiment](../../cr3-results/2026-12-01-raw-samples/README.md) verifies the existing codec on both recorded RAW tracks of the registered EOS R original and adds synthetic multi-frame controls. Selection was integrated in [PR #477](https://github.com/carstenartur/Photographer/pull/477). Camera-created burst rolls, per-frame CTMD association and optical/refocusing interpretation remain unqualified. The dated result retains the original inputs and recorded outcomes; [Current state](../current-state.md#verified-raw-sample-and-secondary-track-selection) describes the maintained implementation boundary.

## Evidence classes

### Maintained current-state documents

These are updated when interpretation changes:

- [Current state](../current-state.md);
- [Open hypotheses](../open-hypotheses.md);
- this results index.

### Generated or dated evidence

Reports under `docs/cr3-results/` preserve inputs, metrics and verdict at a specific revision. They are not manually rewritten to match later conclusions.

Every committed result file has exactly one owner in the [generated-evidence manifest](../../cleanroom/generated-evidence.json). The [generated-evidence contract](../../cleanroom/generated-evidence.md) distinguishes currently managed deterministic outputs from historical generated or manual evidence without claiming false reproducibility.

Validate the complete inventory from a normal checkout:

```bash
python3 scripts/manage_cr3_generated_evidence.py --root . verify
```

Normal CI runs only read-only `verify` and `compare` operations. An intentional update requires an explicit entry, an isolated generator output directory and review of the resulting diff.

### Local fixture and diagnostic records

Module-local ledgers and fixture READMEs preserve detailed provenance. They remain local and are linked when needed rather than copied into the curated index.

## Adding a result

A new result is accepted into this index only when it has:

1. a pre-stated hypothesis or observation boundary;
2. fixed inputs and manifest/provenance identifiers;
3. machine-readable metrics;
4. a deterministic human-readable report;
5. an explicit verdict;
6. updated current-state/hypothesis entries when durable interpretation changes;
7. a local regeneration or verify command;
8. exactly one ownership entry in `docs/cleanroom/generated-evidence.json`.

See [Research process](../research.md), the [clean-room record](../../cleanroom/README.md) and the [generated-evidence contract](../../cleanroom/generated-evidence.md).

[LF1](../../cr3-results/2026-12-20-lensfun.md) compares local XML corrections with Lensfun at fixed image coordinates.
