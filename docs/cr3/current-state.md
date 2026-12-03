# CR3 Current State

This is the maintained implementation/research truth boundary. Module APIs and executable tests define behavior; the dated result documents linked below provide the evidence behind this summary.

## Verified foundation

- CR3 container parsing, CMP1/IAD1/CRX extraction and subband inventory work.
- Validated unfragmented sample tables support indexed primary selection and explicit secondary selection within the [recorded qualification scope](#verified-raw-sample-and-secondary-track-selection).
- The fixed lossless panel has manifest-bound external TIFF/PNG references.
- Geometry, alignment, optical-black, per-plane, boundary and tile/plane completion diagnostics exist through the shared reference testkit.
- RG4 and RG5 verify the complete native Bayer reconstruction for the measured V1 profiles.
- Lossless files have zero wavelet levels. Three-level C-RAW passes the inverse transform and full-sensor comparison.
- Research follows the auditable process in [Clean-room engineering](../cleanroom/README.md) and [Research](research.md).

## Durable entropy findings

- Optical-black regions remain the strongest physical falsification axis.
- MED is the best-supported predictor family.
- Pure N/W/NW swaps, tile-state continuation, cross-plane seeding and a general per-plane predictor split were rejected.
- D5 rejected replacing the residual mapping throughout the previous decoder. RG3 separately measured signed folding for two opening values.
- D6 rejected a universal `floor(log2(S+1)) ± 1` K bracket.
- D7 located D6's first difference at an identical `S=0` and divergent K state.
- D8 showed zero contraction is useful but insufficient.
- D9 found no common first non-zero decision cause.
- D10 found no transition class that predicted failure without contradicting complete-improvement fixtures.
- D11 established the exact public-primary-source base bracket: minimise `L(S,K)=(S>>K)+1+K` over a finite K domain and move K by at most one toward the optimum range.
- D12 showed the exact range is not sufficient when driven by the currently decoded symbol.
- D13 found no source-supported and causally representable `Sd`/`Kd` mapping in the fixed corpus.
- RG1 showed that correcting only the first-sample seed does not repair the stream: the first content-bearing residual is already interpreted incorrectly in most records.

## D13 topology boundary

Final verdict: **PRIMARY_SOURCE_OR_MAPPING_INSUFFICIENT**.

The deterministic fixed-panel inventory found:

- 11 fixtures and 88 records;
- 220,347,400 extracted payload bytes;
- all 88 records with `waveletLevels=0` and `subband=0`;
- 77 byte-contiguous record transitions, with no gaps or overlaps;
- one internally uniform topology per camera family;
- two geometry/topology variants across the whole panel.

The fixed panel proves a stable lossless two-tile/four-plane/single-subband organization and real payload continuity. It cannot expose a deeper wavelet parent, LL/HL/LH/HH identity, a causal `Sd` source or a `Kd` lifecycle. File order is not treated as proof of decoder-time causality.

The durable report is [D13 context and topology](../cr3-results/2026-07-20-D13-context-topology.md).

## RG1 LibRaw-guided first divergence

Final verdict: **OBSERVATION COMPLETE; SEMANTICS STILL INSUFFICIENT**.

RG1 connected the unchanged research symbol trace to the hash-bound LibRaw `RAW_LINEAR` mosaics. It used two explicitly labelled modes:

- `CONFIGURED_BASELINE` retains the historical first-pixel seed `0`;
- `REFERENCE_FIRST_SAMPLE_ORACLE` supplies only the correct first reference sample to neutralize the known DC/pedestal mismatch. This is a diagnostic oracle, not a decoder proposal.

Across the same 11 fixtures and 88 tile/plane streams:

- the configured baseline diverges at symbol 0 in 88/88 streams;
- the oracle-seeded matched prefix is 1–6 samples, median 1;
- 71/88 streams diverge at symbol 1;
- at every oracle-seeded first divergence, the candidate predictor agrees with the reference-derived MED predictor;
- the candidate decodes signed residual `0`, while the reference requires a non-zero positive or negative residual.

A scalar pedestal is therefore not the sole missing semantic. The passive reference tells us what the correct sensor value is, but not which private state transition or symbol grammar produced it. More fitted K/predictor formulas against the same files would not add causal evidence.

The durable report is [RG1 LibRaw-guided first divergence](../cr3-results/2026-07-23-RG1-libraw-guided-first-divergence.md).

## Measured stream prefix and C-RAW reference values

RG2 reproduced RG1 on 88 streams. Consuming the patent-derived conditional flag at offset zero shifted the residual reader by one bit and left all 88 first errors unchanged. Every payload had its first one at offset 10. Flipping bit zero made the external reference reject each of two controlled inputs. The meaning of the ten-zero prefix remains open.

LightCraft and DNGLab agreed on every Bayer value of the public EOS R and PowerShot G5 X Mark II C-RAW fixtures. RG2 recorded the unsupported status of the then-current decoder. The native RG5 results below supersede that status. See the [RG2 experiment](../cr3-results/2026-11-14-crx/README.md).

## First two native lossless samples

The RG3 research reader derives both values in a plane directly from the payload. It matched all 88 discovery streams and all 32 prospective streams from four cameras. Changing each of extractor-relative bits 18–31 on two cameras and swapping that range between them gave the exact predicted first values. The CMP1-declared origin in all 15 files is four bytes earlier, so the same physical bits are then 50–63. The fixed prefix conditions this result. Changes to earlier bits can also affect the first value. All four second-code remainder controls were rejected. See the [RG3 measurements](../cr3-results/2026-11-14-crx-opening/README.md).

## Verified native lossless import

`Cr3Decoder` reconstructs the full uncropped native Bayer mosaic from four-plane, 14-bit, encoding-type-0 lossless V1 files. Eleven original and four independent RAW files match their external reference at all 365,774,016 sites. The decoder uses the CMP1-declared byte origin and validates tile and plane extents. [RG4 measurements](../cr3-results/2026-11-14-crx-native/README.md)

## Verified native C-RAW import

Six two-tile, 14-bit, three-level C-RAW recordings match external reconstructions at all 146,467,152 sensor sites. Two project-owned PowerShot captures exercise signed low-frequency coefficients at the start of a tile plane. Two test files were selected and identified by SHA-256 before prospective validation. [RG5 measurements](../cr3-results/2026-11-14-crx-wavelet/README.md)

RG6 verifies the single-tile V1 C-RAW boundaries on an EOS RP crop capture.
It also verifies selected-track CMP1 dispatch on EOS R8 and EOS R5 Mark II lossless RAW.
The 26-file camera panel matches all 690,078,496 native Bayer values.
[RG6 measurements](../cr3-results/2026-11-22-crx-camera-coverage/README.md) · [Camera coverage](camera-coverage.md)

RG7 verifies single-tile CRX V2 with adaptive quantization on 14 C-RAW
recordings from nine models. All 369,019,808 Bayer values match the
DNGLab and LibRaw black-box references, including APS-C crop and the EOS
R50 electronic-shutter recording. [RG7 measurements](../cr3-results/2026-11-22-crx-adaptive/README.md)

## Verified RAW sample and secondary-track selection

[Issue #476](https://github.com/carstenartur/Photographer/issues/476) predeclared replacing the first-chunk/sample projection with validated track/sample addressing. [PR #477](https://github.com/carstenartur/Photographer/pull/477) integrated the selection APIs and adapters while retaining the existing CRX codec and default primary frame-zero behavior.

The reader resolves fixed or variable `stsz`, `stsc` runs and exactly one of `stco` or `co64`, validates addressed chunks against their media boxes and exposes optional `stts` timing. Synthetic controls exercise three distinct primary frames, a secondary frame, interleaving, nonzero stream origins, region reads and rejected malformed tables. [Table validation](format.md#tracks-and-sample-ranges) · [Frame workflows and limits](frame-workflows.md)

The registered CC0 Canon EOS R crop Dual Pixel RAW original, raw.pixls.us #4667, has one sample on each of zero-based tracks 2 and 4. The recorded run matched the predeclared encoded-sample and native-raster hashes for both tracks. A direct comparison with the registered LibRaw black-box sidecars found zero differing sites and zero maximum absolute error on each 4352 × 2850 mosaic: 24,806,400 sensor values in total. [Fixed inputs, provenance, hashes and replay command](../cr3-results/2026-12-01-raw-samples/README.md)

`EosRSecondaryReferenceTest` requires the original file through `-Draw4667`; `-Draw4667Sidecars=true` additionally enables the site-by-site comparison with its PGM sidecars. Those external-reference cases are conditional, separate from the self-contained synthetic tests. Camera-created RAW Burst rolls, per-frame CTMD association and optical/refocusing interpretation of the additional sensor remain unqualified. These follow-up questions do not reopen the completed addressing experiment.

## Experimental lossless CR3 writing

`Cr3Writer` and the ImageIO provider write native Bayer data according to the built-in EOS R, EOS RP, EOS M50 and PowerShot G5 X Mark II profiles. The profile supplies the full sensor dimensions, track layout and nominal calibration. Verification covers native-code round trips, DNGLab checksum comparisons and JPEG exports in LightCraft. The [format reference](format.md#lossless-writer-camera-profiles) gives the parameters and verification limits. The [ImageIO guide](imageio.md#write-a-lossless-cr3-using-a-camera-profile) shows the Java API.

## Stable product boundary

The verified product paths include the following functions.

- container/track parsing and embedded JPEG extraction remain supported;
- validated sample addressing, indexed primary reads, explicit secondary sensor reads and byte-exact encoded-sample export within the scope above;
- structured metadata remains supported;
- the standard ImageIO read develops RAW color on supported layouts, with explicit preview, thumbnail and metadata access;
- native V1 lossless and one- or two-tile three-level C-RAW decoding on the measured layouts;
- native V2 single-tile three-level adaptive C-RAW decoding on the measured layout;
- RAW processing and color rendering have separate quality criteria.

See [CR3 overview](index.md), [ImageIO](imageio.md) and [Decoder](decoder.md).

## Durable results

- [Reference comparison baseline](../cr3-results/reference-comparison.md)
- [Pipeline stage audit](../cr3-results/2026-07-03-cr3-pipeline-stage-audit.md)
- [D5 sign mapping](../cr3-results/2026-07-19-D5-sign-mapping-discriminator.md)
- [D6 K adaptation](../cr3-results/2026-07-20-D6-k-adaptation-discriminator.md)
- [D7 first divergence](../cr3-results/2026-07-20-D7-first-k-divergence.md)
- [D8 zero-contracted K](../cr3-results/2026-07-20-D8-zero-contracted-k.md)
- [D9 first non-zero K divergence](../cr3-results/2026-07-20-D9-first-nonzero-k-divergence.md)
- [D10 transition/outcome matrix](../cr3-results/2026-07-20-D10-k-transition-outcome-matrix.md)
- [D11 Canon K source audit](../cr3-results/2026-07-20-D11-canon-k-source-audit.md)
- [D12 exact K bracket](../cr3-results/2026-07-20-D12-exact-k-bracket.md)
- [D13 context and topology](../cr3-results/2026-07-20-D13-context-topology.md)
- [RG1 LibRaw-guided first divergence](../cr3-results/2026-07-23-RG1-libraw-guided-first-divergence.md)
- [Validated RAW sample addressing and EOS R secondary-track comparison](../cr3-results/2026-12-01-raw-samples/README.md)

The curated chronology is in [Results](reports/index.md).
