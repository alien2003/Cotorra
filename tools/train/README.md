# tools/train: Walch download and conversion (CI only)

Python 3.12 (from `/.mise.toml`), standard library only at run time; `pytest` for the tests
(`requirements.txt`). These scripts serve the pre-registered Walch run (`docs/prereg/walch-protocol.md`, sections 2-4)
of the detector in `docs/adr/0006-detector.md`. Dataset details, licence and citations: `DATASETS.md`.

**Never run the download or the conversion on the owner's computer** (CLAUDE.md, "Time budget": no dataset downloads
and no Walch run locally). They run only in the CI job `walch` (`.github/workflows/walch.yml`, `workflow_dispatch`,
never on push), after the protocol lock checks of protocol section 0. Raw and converted data stay in the git-ignored
`tools/train/out/` and are never committed and never uploaded as artifacts; only the aggregate report is.

| File | Purpose |
|---|---|
| `download.py` | sleep-accel 1.0.0: `SHA256SUMS.txt` from physionet.org, files from the official AWS open-data mirror (fallback physionet.org), every file verified; network errors retried; a checksum mismatch fails the run |
| `cotorra_walch.py` | converter: Walch text files -> per-subject CSV input of `algo-cli walch-sim` (format below) |
| `tests/` | pytest on tiny files written by the tests themselves; no network, no dataset |

## How CI runs it

```sh
python -m venv tools/train/.venv && . tools/train/.venv/bin/activate
pip install -r tools/train/requirements.txt
python -m pytest tools/train                                   # toy files only; allowed in any CI job
# job `walch` only, after the lock checks:
python -I tools/train/download.py --out tools/train/out/raw    # exit 1 on any checksum mismatch or failed file
python -I tools/train/cotorra_walch.py --raw tools/train/out/raw/sleep-accel/1.0.0 --out tools/train/out/walch
```

`python -I` (isolated mode) because the downloaded files are untrusted data; the scripts import only the standard
library. `download.py` is idempotent (files that already verify are skipped), so a cached download is re-verified,
not re-fetched. Options: `download.py --source physionet` (no mirror), `--jobs N` (at most 8), `--retries N`.

## Converted file format

Folder `tools/train/out/walch/` (default `--out`). All files are plain CSV: ASCII, LF line endings, comma separator,
no quoting, no spaces, **one header line** (exactly as shown), then data rows. Numbers are written without exponents;
every value parses with Kotlin `String.toLong()` / `String.toDouble()`. Subject ids are the dataset's numeric ids
(e.g. `46343`, `5383425`), kept as strings.

### `<id>.accel.csv`

```
t_ms,ax,ay,az
0,-9.806650,4.903325,0.000000
20,0.980665,1.961330,2.941995
```

- `t_ms` (Long): milliseconds since PSG start, `round(t_s * 1000)` with Python `round` (ties to even). May be negative
  (before PSG start).
- `ax, ay, az` (Double): acceleration in **m/s^2** = file value in g x 9.80665 (standard gravity; that the file's g is
  standard gravity is a hypothesis, protocol section 4), fixed 6 decimals; `-0.000000` is written as `0.000000`.
- Rows sorted by `t_ms` ascending; the sort is stable, so rows with equal source times keep their file order.
  Duplicate `t_ms` values may occur. No resampling, no filtering, no gap filling; the sample rate varies by subject
  (about 50 Hz, 10 Hz for two subjects, 33-66 Hz for a few).

### `<id>.hr.csv`

```
t_ms,bpm
-600000,70.5
0,61
```

- `t_ms` (Long): as above. `bpm` (Double): the file's value as given (integers written without a decimal point).
- No interpolation and no range filter: the detector drops values outside 30..200 and applies the causal
  sample-and-hold (hold 30 s for this interval-sampled source) and the 60-s median itself (ADR 0006 section 3.3).
- Rows sorted by `t_ms` ascending (stable). The file covers times long before PSG start (up to about a week).
- Missing when the subject has no valid heart-rate row; the runner then has no HR stream for that subject.

### `<id>.labels.csv`

```
t_s,code
0,0
30,2
```

- `t_s` (Double, integral in practice): seconds since PSG start of the 30-s PSG epoch start, as given.
- `code` (Double, integral in practice): the PSG label code as given, **not** mapped. In file order (not sorted).
- PSG epoch `i` covers `[30 i, 30 (i + 1))` s; the label rows of an included subject are exactly row `i` at
  `t_s = 30 i`.
- Stage mapping, to be applied by the analysis (protocol section 4; codes per the dataset page plus the codes found
  in the files):

  | code | stage |
  |---|---|
  | 0 | W (wake) |
  | 1 | N1 |
  | 2 | N2 |
  | 3 | N3 |
  | 4 | N3 (R&K stage 4, merged) |
  | 5 | REM |
  | -1, 6, anything else (incl. non-integers) | unscored |

### `manifest.csv`

One row per subject found in `labels/`, `motion/` or `heart_rate/`, sorted by numeric id. Counts only, no raw
values.

```
subject,status,accel_rows,accel_dropped,hr_rows,hr_dropped,label_rows,label_dropped,label_unscored,label_n4
46343,ok,1234567,0,4321,0,900,0,3,0
```

- `status`: `ok`, or the night-level exclusion of protocol section 3, checked in this order:
  `excluded:labels-missing-or-unreadable` (no valid label row), `excluded:motion-missing-or-unreadable` (no valid
  accelerometer row), `excluded:labels-not-30s-grid-from-0` (label row `i` is not at exactly `t_s = 30 i`).
  The runner simulates only `ok` subjects and lists the others with the reason.
- `*_rows`: valid rows written; `*_dropped`: non-empty source rows dropped (fewer fields than expected, a field that
  is not a number, or a non-finite value); `label_unscored`: label rows that map to unscored; `label_n4`: rows with
  code 4.
- A per-subject file is written whenever its source has at least one valid row, also for excluded subjects; the
  `status` column, not the presence of files, decides the exclusion. The steps files are not converted.

Parsing rule of the source files (from the PulseStages reader: numbers only, malformed rows dropped): fields split on
whitespace and/or commas, the first 2 (labels, HR) or 4 (motion) fields used, extra fields ignored, blank lines
skipped, undecodable bytes make their row malformed.
