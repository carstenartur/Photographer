# Contributing to Photographer

Contributions are welcome. The canonical checkout-to-pull-request guide is [docs/developer/contributing.md](docs/developer/contributing.md); the [Developer Manual](docs/developer/index.md) defines the architecture, module ownership, testing and documentation boundaries.

## Before opening a pull request

- Keep the change focused and place it in the smallest owning module.
- Run the smallest relevant tests while developing.
- Run `bash scripts/verify-product.sh` for product changes.
- Run frontend tests, lint and build for frontend changes.
- Update canonical and module-local documentation when a public contract changes.
- Keep credentials and private Canon documentation out of contributions.
- Report vulnerabilities through [SECURITY.md](SECURITY.md), not a public issue.

## Camera and CR3 evidence

Hardware claims must state the exact camera model, firmware and connection mode. Tests without real hardware prove protocol and lifecycle behavior, not universal compatibility.

> [!NOTE]
> If you want to keep camera serial numbers, names or location data private, remove those fields from copies of your photos or RAW files before uploading them.

For changes to CR3/CRX behavior, describe the technical references and tests in the pull request. [Clean-room engineering record](docs/cleanroom/README.md)

## Licensing

By submitting a contribution for inclusion in Photographer, you license your work
in the contribution under the repository's [MIT License](LICENSE) and confirm that
you have the right to do so. If your employer or another party holds rights to
your work, obtain their permission before submitting it.

For any third-party material, identify its source and license in the pull request,
confirm that its terms permit inclusion and redistribution in Photographer, and
preserve the required copyright and license notices. The existing CR3 clean-room
and source-provenance requirements also apply.

Copyright remains with the existing holder(s); contributions grant license rights
only. No separate contributor license agreement (CLA) or Developer Certificate of
Origin (DCO) sign-off is required.

Please also follow the [Code of Conduct](CODE_OF_CONDUCT.md).
