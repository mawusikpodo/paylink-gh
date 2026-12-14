# Cutting a release

A release is a `v*` tag on `main`. The tag starts `.github/workflows/release.yml`. That workflow
builds and tests everything again, scans, and runs the regression suite. If all of that passes, it
publishes a GitHub Release with the evidence attached. Nothing else creates a release. Background:
ADR 005 point 12.

## Before the tag

1. **Everything is on `main`, with CI green.**
2. **Release notes:** `docs/releases/<tag>.md` says what the release does for its users, what was
   measured, and its known limits. Copy the last one's shape. The workflow refuses a tag without
   it. Escaped defects and the list of evidence are added for you.
3. **UAT:** copy the last `docs/uat/<tag>.md`, and change the scenarios to what this release adds
   or changes. The person acting as the business user:
   1. starts the stack with `KEEP_RUNNING=1 regression/run.sh`;
   2. walks each scenario (in Postman, until the web app exists) and fills in the actual result and
      pass or fail;
   3. signs it off, naming the commit tested.

   A failed scenario stops the release, unless it is accepted in writing in the same file.
4. Merge the notes and the signed UAT through a PR, like any change.
5. **Dry run:** Actions → Release → Run workflow on `main`, version `v0.4.0`. It runs every job
   but publishes nothing. Its `release-preview` artifact holds the zips and `notes.md` exactly as
   the release would carry them: check them.

## The tag

```bash
git checkout main && git pull --ff-only
git tag -a v0.4.0 -m "PayLink GH v0.4.0"   # the commit the UAT names
git push origin v0.4.0
```

Then watch Actions → Release. It takes about 15 minutes. The jobs are:
- Build and test: `clean verify`, with every coverage floor;
- Scans: Trivy and gitleaks;
- Regression: the Newman suite;
- Publish the release.

The last job runs only when the other three pass, the tag is on `main`, and the notes exist.

## What the release carries

| File | What |
| --- | --- |
| `<tag>-test-reports.zip` | JUnit XML of every unit and integration test |
| `<tag>-coverage-report.zip` | JaCoCo HTML, XML and CSV per module, and the figures against each floor |
| `<tag>-scan-reports.zip` | Trivy and gitleaks reports |
| `<tag>-regression-report.zip` | Newman's report (`newman.txt`, `junit.xml`) and the services' logs |
| `<tag>-k6-<run>.zip` | The newest run in `load/results/` (k6 summary and ledger measurement) |
| `SHA256SUMS` | Checksums of the files above: `sha256sum -c SHA256SUMS` |

The notes add the release's **escaped defects**: issues labelled `found-after-merge` opened since
the previous tag, and whether each was fixed in it. `deploy/scripts/escaped-defects.sh <tag>` prints
the same table locally; its count goes into `docs/metrics.md`.

## When it fails

- **A test, scan or regression job fails:** no release is published. Fix it on `main` through a PR,
  then move the tag to the fixed commit (`git tag -d v0.4.0 && git push --delete origin v0.4.0`,
  then tag again). Moving a tag is safe only because nothing has been published from it. Never move
  the tag of a published release: cut the next patch version instead.
- **"not on main":** the tag points to a commit that isn't on `main`. Tag a commit of `main`.
- **"No docs/releases/<tag>.md":** merge the notes first, then tag again as above.
- **The release exists already:** the publish step fails rather than overwrite it. Delete the release
  on GitHub only if it was published by mistake, and say so in the next release's notes.

## Bugs found after merge

Label every bug issue whose cause was already merged `found-after-merge`, whoever finds it. Fix it
with a test that would have caught it, and note what found it (a test layer, a run, a user). The
release that follows counts it.
