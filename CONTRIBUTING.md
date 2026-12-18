# Contributing to cinevia

Open a pull request from your fork against `main`. Start with the [build guide](docs/build.md). Keep parsing, ranking and peer protocol changes in core. Put device integration in app. For a behavior change, add an offline regression test. Use synthetic metadata and original media. Keep private add-on addresses, hashes, screenshots of personal libraries and keys out of patches.

Run `./gradlew spotlessApply` before the checks. Use a short English imperative subject following [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/), for example `fix(player): restore the selected audio track`. Describe the TV model or emulator, API level and D-pad sequence for UI changes.

Discuss redistribution terms with the maintainer before contributing third-party material.

## Review

Discuss larger changes in an issue before implementation. Dmytro Yatkolenko reviews outside contributions and decides which changes to merge after the checks pass. Use the [private reporting instructions](SECURITY.md) for security issues. Follow the [community guidelines](CODE_OF_CONDUCT.md).

## Contribution terms

Read the [license](LICENSE) before opening a pull request. Submit only changes you have the right to contribute. You retain your copyright and allow the maintainer to adapt and publish accepted work in the official project under the same terms. Identify any third-party code or assets and include their licenses.
