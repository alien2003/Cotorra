#!/usr/bin/env python3
"""Convert the PhysioNet sleep-accel (Walch et al. 2019) text files into the per-subject CSV input of
``algo-cli walch-sim``. CI only (job ``walch``); never run on the owner's computer.

Specification: ``docs/prereg/walch-protocol.md`` section 4 and ``docs/adr/0006-detector.md`` section 2. The output
format is documented in ``tools/train/README.md`` ("Converted file format"); keep the three in agreement.

Input (dataset page, "Data Description"; times are seconds since PSG start, negative = before it):
    motion/<id>_acceleration.txt       "t x y z"     acceleration in g
    heart_rate/<id>_heartrate.txt      "t,bpm"
    labels/<id>_labeled_sleep.txt      "t stage"     30-s epochs; 0 wake, 1 N1, 2 N2, 3 N3, 5 REM on the page;
                                                     the files also hold 4 (R&K N4) and -1 (unscored)
    steps/<id>_steps.txt               not used (10-min bins; no step-detector stream exists)

Output per subject into ``--out`` (default ``tools/train/out/walch/``, git-ignored):
    <id>.accel.csv    t_ms,ax,ay,az    t_ms = round(t_s * 1000); acceleration x 9.80665 -> m/s^2; sorted by time
                                       (stable); no resampling, no filtering
    <id>.hr.csv       t_ms,bpm         bpm as given; no interpolation, no range filter (the detector drops values
                                       outside 30..200); sorted by time (stable)
    <id>.labels.csv   t_s,code         as given, in file order; the stage mapping is applied in the analysis
plus ``manifest.csv`` (counts and the exclusion status per subject, no raw values).

The files are untrusted input: they are only parsed as numbers. A row is dropped when it has fewer than the expected
number of fields, a field is not a number, or a value is not finite (the PulseStages reader's rule: numbers only,
malformed rows dropped). Nothing in the input is executed. Run with ``python -I``.
"""

from __future__ import annotations

import argparse
import math
import os
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path

TRAIN_DIR = Path(__file__).resolve().parent
DEFAULT_RAW_DIR = TRAIN_DIR / "out" / "raw" / "sleep-accel" / "1.0.0"
DEFAULT_OUT_DIR = TRAIN_DIR / "out" / "walch"

# Standard gravity (m/s^2 per g). Assumes the dataset's g is standard gravity [hypothesis, protocol section 4].
STANDARD_GRAVITY = 9.80665
MS_PER_S = 1000
ACCEL_DECIMALS = 6
PSG_EPOCH_S = 30

ACCEL_HEADER = "t_ms,ax,ay,az"
HR_HEADER = "t_ms,bpm"
LABELS_HEADER = "t_s,code"
MANIFEST_HEADER = (
    "subject,status,accel_rows,accel_dropped,hr_rows,hr_dropped,label_rows,label_dropped,"
    "label_unscored,label_n4"
)

STATUS_OK = "ok"
STATUS_NO_LABELS = "excluded:labels-missing-or-unreadable"
STATUS_NO_MOTION = "excluded:motion-missing-or-unreadable"
STATUS_LABEL_GRID = "excluded:labels-not-30s-grid-from-0"

# Stage mapping of the analysis (protocol section 4): 0 W, 1 N1, 2 N2, 3 and 4 N3, 5 REM, anything else unscored.
STAGE_BY_CODE: dict[float, str] = {0.0: "W", 1.0: "N1", 2.0: "N2", 3.0: "N3", 4.0: "N3", 5.0: "REM"}
UNSCORED = "UNSCORED"
N4_CODE = 4.0

SUBJECT_FILES = {
    "labels": re.compile(r"^(\d{1,12})_labeled_sleep\.txt$"),
    "motion": re.compile(r"^(\d{1,12})_acceleration\.txt$"),
    "heart_rate": re.compile(r"^(\d{1,12})_heartrate\.txt$"),
}


def stage_of(code: float) -> str:
    """Analysis stage of a PSG label code: W, N1, N2, N3 (codes 3 and 4), REM, or UNSCORED (-1, 6, anything else)."""
    return STAGE_BY_CODE.get(float(code), UNSCORED)


@dataclass
class Table:
    """Parsed numeric rows of one input file and the number of non-empty rows that were dropped."""

    rows: list[tuple[float, ...]] = field(default_factory=list)
    dropped: int = 0
    present: bool = False


def parse_rows(text: str, ncols: int) -> Table:
    """Parses [text] into rows of [ncols] finite floats. Fields are separated by whitespace and/or commas; extra
    fields after the first [ncols] are ignored; blank lines are skipped and not counted."""
    table = Table(present=True)
    for raw in text.splitlines():
        tokens = raw.replace(",", " ").split()
        if not tokens:
            continue
        if len(tokens) < ncols:
            table.dropped += 1
            continue
        try:
            values = tuple(float(tok) for tok in tokens[:ncols])
        except ValueError:
            table.dropped += 1
            continue
        if not all(math.isfinite(v) for v in values):
            table.dropped += 1
            continue
        table.rows.append(values)
    return table


def read_table(path: Path, ncols: int) -> Table:
    """Reads one input file; a missing file gives an empty table with ``present = False``."""
    if not path.is_file():
        return Table()
    # Undecodable bytes become replacement characters, so such rows fail to parse and are dropped.
    return parse_rows(path.read_bytes().decode("ascii", errors="replace"), ncols)


def to_ms(t_s: float) -> int:
    """Seconds since PSG start to whole milliseconds: Python ``round`` (ties to even), as the protocol writes it."""
    return round(t_s * MS_PER_S)


def fmt_number(v: float) -> str:
    """Shortest text that reads back as the same double; integral values without a decimal point."""
    if v.is_integer() and abs(v) < 1e15:
        return str(int(v))
    text = repr(v)
    if "e" in text or "E" in text:  # keep the CSV free of exponents (Kotlin parses either, people read this)
        text = f"{v:.17f}".rstrip("0").rstrip(".")
    return text


def fmt_accel(v_g: float) -> str:
    """Acceleration in g to m/s^2 with a fixed 6 decimals (1e-6 m/s^2, far below the detector's 1e-4 rounding)."""
    text = f"{v_g * STANDARD_GRAVITY:.{ACCEL_DECIMALS}f}"
    return "0." + "0" * ACCEL_DECIMALS if text == "-0." + "0" * ACCEL_DECIMALS else text


def accel_lines(table: Table) -> list[str]:
    """``t_ms,ax,ay,az`` lines, sorted by time (stable: equal times keep file order)."""
    rows = sorted(table.rows, key=lambda r: r[0])
    return [f"{to_ms(t)},{fmt_accel(x)},{fmt_accel(y)},{fmt_accel(z)}" for t, x, y, z in rows]


def hr_lines(table: Table) -> list[str]:
    """``t_ms,bpm`` lines, bpm as given, sorted by time (stable)."""
    rows = sorted(table.rows, key=lambda r: r[0])
    return [f"{to_ms(t)},{fmt_number(bpm)}" for t, bpm in rows]


def label_lines(table: Table) -> list[str]:
    """``t_s,code`` lines as given, in file order."""
    return [f"{fmt_number(t)},{fmt_number(code)}" for t, code in table.rows]


def label_grid_ok(table: Table) -> bool:
    """Protocol section 3: the label rows are exactly 30 s apart, starting at t = 0 (row i at 30 i s)."""
    if not table.rows:
        return False
    return all(t == float(PSG_EPOCH_S * i) for i, (t, _code) in enumerate(table.rows))


def write_csv(path: Path, header: str, lines: list[str]) -> None:
    """Writes ASCII, LF line endings, header first, atomically (``.part`` then rename)."""
    part = path.with_name(path.name + ".part")
    with open(part, "w", encoding="ascii", newline="\n") as fh:
        fh.write(header + "\n")
        for line in lines:
            fh.write(line + "\n")
    os.replace(part, path)


@dataclass(frozen=True)
class SubjectSummary:
    """One ``manifest.csv`` row: counts only, no raw values."""

    subject: str
    status: str
    accel_rows: int
    accel_dropped: int
    hr_rows: int
    hr_dropped: int
    label_rows: int
    label_dropped: int
    label_unscored: int
    label_n4: int

    def csv(self) -> str:
        return ",".join(str(v) for v in (
            self.subject, self.status, self.accel_rows, self.accel_dropped, self.hr_rows, self.hr_dropped,
            self.label_rows, self.label_dropped, self.label_unscored, self.label_n4,
        ))


def list_subjects(raw: Path) -> list[str]:
    """Subject ids found in labels/, motion/ or heart_rate/, sorted numerically."""
    ids: set[str] = set()
    for folder, pattern in SUBJECT_FILES.items():
        directory = raw / folder
        if not directory.is_dir():
            continue
        for p in directory.iterdir():
            m = pattern.match(p.name)
            if m and p.is_file():
                ids.add(m.group(1))
    return sorted(ids, key=lambda s: (int(s), s))


def convert_subject(raw: Path, subject: str, out: Path) -> SubjectSummary:
    """Converts one subject. Each output file is written when its input has at least one valid row; the
    exclusion status (protocol section 3) is recorded in the summary, not by withholding files."""
    labels = read_table(raw / "labels" / f"{subject}_labeled_sleep.txt", 2)
    motion = read_table(raw / "motion" / f"{subject}_acceleration.txt", 4)
    hr = read_table(raw / "heart_rate" / f"{subject}_heartrate.txt", 2)
    if labels.rows:
        write_csv(out / f"{subject}.labels.csv", LABELS_HEADER, label_lines(labels))
    if motion.rows:
        write_csv(out / f"{subject}.accel.csv", ACCEL_HEADER, accel_lines(motion))
    if hr.rows:
        write_csv(out / f"{subject}.hr.csv", HR_HEADER, hr_lines(hr))
    if not labels.rows:
        status = STATUS_NO_LABELS
    elif not motion.rows:
        status = STATUS_NO_MOTION
    elif not label_grid_ok(labels):
        status = STATUS_LABEL_GRID
    else:
        status = STATUS_OK
    return SubjectSummary(
        subject=subject,
        status=status,
        accel_rows=len(motion.rows),
        accel_dropped=motion.dropped,
        hr_rows=len(hr.rows),
        hr_dropped=hr.dropped,
        label_rows=len(labels.rows),
        label_dropped=labels.dropped,
        label_unscored=sum(1 for _t, c in labels.rows if stage_of(c) == UNSCORED),
        label_n4=sum(1 for _t, c in labels.rows if c == N4_CODE),
    )


def convert_all(raw: Path, out: Path) -> list[SubjectSummary]:
    """Converts every subject under [raw] into [out] and writes ``manifest.csv``."""
    out.mkdir(parents=True, exist_ok=True)
    summaries = [convert_subject(raw, s, out) for s in list_subjects(raw)]
    write_csv(out / "manifest.csv", MANIFEST_HEADER, [s.csv() for s in summaries])
    return summaries


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--raw", default=str(DEFAULT_RAW_DIR),
                   help="verified sleep-accel 1.0.0 folder from download.py (default: %(default)s)")
    p.add_argument("--out", default=str(DEFAULT_OUT_DIR), help="output folder (default: %(default)s)")
    args = p.parse_args(argv)
    raw = Path(args.raw)
    if not (raw / "labels").is_dir():
        print(f"ERROR: no labels/ folder under {raw}", file=sys.stderr)
        return 2
    summaries = convert_all(raw, Path(args.out))
    ok = sum(1 for s in summaries if s.status == STATUS_OK)
    print(f"Converted {len(summaries)} subjects into {args.out} ({ok} ok, {len(summaries) - ok} excluded)")
    for s in summaries:
        if s.status != STATUS_OK:
            print(f"  {s.subject}: {s.status}")
    return 0 if summaries else 1


if __name__ == "__main__":
    sys.exit(main())
