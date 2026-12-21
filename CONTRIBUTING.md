# Contributing to this Joyride fork

## Branches and review

- `main` is the release line; `develop` is the integration line. Do not push work directly to either protected branch.
- Branch `feature/*`, `bugfix/*`, and ordinary maintenance work from `develop`; open pull requests back into `develop`. A release candidate may use `release/*`; an urgent fix starts as `hotfix/*` from `main` and is also brought back to `develop` through review.
- All pull requests target `mariepop13/joyride`, never upstream. Fetching upstream changes is allowed; pushing to the original repository is not.
- Let GitHub enforce reviews and required checks. The person owning the fork performs merges; an assistant does not merge or bypass protection. Keep changes reviewable and prefer a merge commit for release integration. Use squash for a single logical change when the destination permits it and the owner chooses it.

## Commits

Use small, coherent commits with this English subject and exactly three English body bullets:

```text
🐛 fix(scope): describe the change

- Describe the first concrete change.
- Describe the other behavior preserved or improved.
- Describe the validation or remaining relevant detail.
```

Keep the PR title distinct from the individual commit subjects. Do not bundle unrelated files, secrets, a local SDK, or generated APKs into a commit.

## Validation

- `node --test tests/*.test.mjs` runs the Skydive runtime tests under Node 24. GitHub Actions publishes this as `Linux / Test`.
- For Android changes, also run `./gradlew testDebugUnitTest lintRelease` with JDK 21 and the Android SDK documented in the README. For device-specific behavior, run the documented instrumented tests on an explicitly selected test device.
- The Linux check does not replace Android validation. Report checks that could not run rather than claiming they passed.
