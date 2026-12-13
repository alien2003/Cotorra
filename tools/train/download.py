#!/usr/bin/env python3
"""Download the PhysioNet sleep-accel dataset (Walch et al. 2019) for the pre-registered Walch run. CI only.

PhysioNet "Motion and heart rate from a wrist-worn wearable and labeled sleep from polysomnography", version 1.0.0
(the only version), Open Data Commons Attribution License v1.0. 31 subjects, about 2.2 GB uncompressed.

Adapted from the PulseStages download script (sleep-accel part only). The checksum list ``SHA256SUMS.txt`` is
always fetched from physionet.org (the publisher). The data files come from the official PhysioNet open-data mirror
on AWS S3 (``s3://physionet-open/sleep-accel/1.0.0/``, listed on the project page), because physionet.org throttles
bulk downloads; ``--source physionet`` fetches everything from physionet.org. Every file is verified against the
checksum list; a mirror file that does not match is re-fetched from physionet.org, and a file that still does not
match fails the run (exit code 1). Network errors are retried with a growing pause.

Files that already verify are skipped, so the script is idempotent and resumable. Downloaded data is untrusted: this
script only writes bytes to disk and hashes them; nothing is executed or parsed beyond the checksum list, whose paths
must be plain relative paths. Run it with ``python -I``.

Never run this on the owner's computer (CLAUDE.md, "Time budget"): it runs only in the CI job ``walch``.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import re
import sys
import time
import urllib.error
import urllib.request
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass
from pathlib import Path

TRAIN_DIR = Path(__file__).resolve().parent
# tools/**/out/ is git-ignored: raw data never reaches git.
DEFAULT_RAW_DIR = TRAIN_DIR / "out" / "raw"
USER_AGENT = "Cotorra-train-download/1.0 (+https://physionet.org/content/sleep-accel/)"
CHUNK = 1 << 20
DEFAULT_RETRIES = 4
DEFAULT_JOBS = 4
MAX_JOBS = 8  # be polite to the servers
SUMS_NAME = "SHA256SUMS.txt"


@dataclass(frozen=True)
class Dataset:
    slug: str
    version: str
    title: str
    landing_url: str
    license_name: str
    license_url: str
    citation: str
    original_publication: str
    physionet_files_url: str
    s3_files_url: str


SLEEP_ACCEL = Dataset(
    slug="sleep-accel",
    version="1.0.0",
    title="Motion and heart rate from a wrist-worn wearable and labeled sleep from polysomnography",
    landing_url="https://physionet.org/content/sleep-accel/1.0.0/",
    license_name="Open Data Commons Attribution License v1.0 (ODC-By 1.0)",
    license_url="https://physionet.org/content/sleep-accel/view-license/1.0.0/",
    citation=(
        "Walch, O. (2019). Motion and heart rate from a wrist-worn wearable and labeled sleep from "
        "polysomnography (version 1.0.0). PhysioNet. RRID:SCR_007345. https://doi.org/10.13026/hmhs-py35"
    ),
    original_publication=(
        "Olivia Walch, Yitong Huang, Daniel Forger, Cathy Goldstein. Sleep stage prediction with raw acceleration "
        "and photoplethysmography heart rate data derived from a consumer wearable device. SLEEP 42(12), 2019, "
        "zsz180. https://doi.org/10.1093/sleep/zsz180"
    ),
    physionet_files_url="https://physionet.org/files/sleep-accel/1.0.0/",
    s3_files_url="https://physionet-open.s3.amazonaws.com/sleep-accel/1.0.0/",
)

PHYSIONET_PLATFORM_CITATION = (
    "Pollard, T., Moody, B. E., Lehman, L., Gow, B., Fernandes, C., Xie, C., Johnson, A., Mark, R. G., & Heldt, T. "
    "(2026). PhysioNet as a global platform for biomedical research. Nature Health. "
    "https://doi.org/10.1038/s44360-026-00096-z"
)

# Only plain relative paths made of safe characters are accepted from the (untrusted) checksum list.
SAFE_PATH = re.compile(r"^(?!/)(?!.*\.\.)[A-Za-z0-9_][A-Za-z0-9_./-]*$")
SUMS_LINE = re.compile(r"^([0-9a-f]{64})\s+\*?(\S+)$")

NETWORK_ERRORS = (urllib.error.URLError, TimeoutError, OSError)


def log(msg: str) -> None:
    print(msg, flush=True)


def http_get(url: str, dest: Path | None, timeout: float = 60.0) -> bytes | None:
    """GET [url]; stream to [dest] if given (returns None), else return the body."""
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=timeout) as resp:  # noqa: S310 - fixed https URLs only
        if resp.status != 200:
            raise urllib.error.HTTPError(url, resp.status, "unexpected status", resp.headers, None)
        if dest is None:
            return resp.read()
        with open(dest, "wb") as fh:
            while True:
                buf = resp.read(CHUNK)
                if not buf:
                    break
                fh.write(buf)
    return None


def sha256_of(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        while True:
            buf = fh.read(CHUNK)
            if not buf:
                break
            h.update(buf)
    return h.hexdigest()


def parse_sums(text: str) -> dict[str, str]:
    """Parses a ``sha256sum`` listing into {relative path: hex digest}; rejects garbage and unsafe paths."""
    entries: dict[str, str] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line:
            continue
        m = SUMS_LINE.match(line)
        if not m:
            raise ValueError(f"unparseable {SUMS_NAME} line: {line!r}")
        digest, rel = m.group(1), m.group(2)
        if not SAFE_PATH.match(rel):
            raise ValueError(f"refusing unsafe path in {SUMS_NAME}: {rel!r}")
        entries[rel] = digest
    if not entries:
        raise ValueError(f"empty {SUMS_NAME}")
    return entries


def with_retries(action: Callable[[], bytes | None], retries: int, what: str,
                 sleep: Callable[[float], None] = time.sleep) -> bytes | None:
    """Runs [action] up to [retries] times on network errors, pausing 2, 4, 6, ... s in between."""
    last: Exception | None = None
    for attempt in range(1, retries + 1):
        try:
            return action()
        except NETWORK_ERRORS as exc:
            last = exc
            log(f"retry {attempt}/{retries} for {what}: {exc}")
            if attempt < retries:
                sleep(2.0 * attempt)
    assert last is not None
    raise last


def fetch_sums(ds: Dataset, out_dir: Path, retries: int = DEFAULT_RETRIES,
               sleep: Callable[[float], None] = time.sleep) -> dict[str, str]:
    """Fetches the checksum list from physionet.org (never from the mirror) and stores it next to the data."""
    url = ds.physionet_files_url + SUMS_NAME
    try:
        body = with_retries(lambda: http_get(url, None, timeout=120), retries, SUMS_NAME, sleep)
    except NETWORK_ERRORS as exc:
        raise SystemExit(f"ERROR: cannot fetch {SUMS_NAME} from physionet.org: {exc}") from exc
    assert body is not None
    entries = parse_sums(body.decode("ascii"))
    sums_path = out_dir / SUMS_NAME
    tmp = sums_path.with_name(SUMS_NAME + ".part")
    tmp.write_bytes(body)
    os.replace(tmp, sums_path)
    log(f"{SUMS_NAME} from physionet.org: {len(entries)} files listed")
    return entries


def download_one(ds: Dataset, out_dir: Path, rel: str, digest: str, source: str,
                 retries: int = DEFAULT_RETRIES, sleep: Callable[[float], None] = time.sleep) -> str:
    """Downloads one listed file into [out_dir]/[rel] and verifies it; returns "skipped" or "downloaded"."""
    dest = out_dir / rel
    if dest.exists() and sha256_of(dest) == digest:
        return "skipped"
    dest.parent.mkdir(parents=True, exist_ok=True)
    part = dest.with_name(dest.name + ".part")
    bases = [ds.s3_files_url, ds.physionet_files_url] if source == "s3" else [ds.physionet_files_url]
    last_err = "unknown"
    for base in bases:
        for attempt in range(1, retries + 1):
            try:
                http_get(base + rel, part, timeout=300)
                got = sha256_of(part)
                if got == digest:
                    os.replace(part, dest)
                    return "downloaded"
                last_err = f"checksum mismatch from {base} (got {got[:12]}..., want {digest[:12]}...)"
                break  # a wrong file does not get better by retrying the same source
            except NETWORK_ERRORS as exc:
                last_err = f"{base}: {exc}"
                if attempt < retries:
                    sleep(2.0 * attempt)
            finally:
                if part.exists():
                    part.unlink()
    raise RuntimeError(f"{rel}: {last_err}")


def run(args: argparse.Namespace) -> int:
    ds = SLEEP_ACCEL
    out_dir = Path(args.out).resolve() / ds.slug / ds.version
    out_dir.mkdir(parents=True, exist_ok=True)
    log(f"Dataset : {ds.title}")
    log(f"Version : {ds.version}  ({ds.landing_url})")
    log(f"Target  : {out_dir}")
    entries = fetch_sums(ds, out_dir, retries=args.retries)
    counts = {"skipped": 0, "downloaded": 0}
    failures: list[str] = []
    jobs = max(1, min(args.jobs, MAX_JOBS))
    with ThreadPoolExecutor(max_workers=jobs) as pool:
        futures = {
            pool.submit(download_one, ds, out_dir, rel, dig, args.source, args.retries): rel
            for rel, dig in sorted(entries.items())
        }
        for i, fut in enumerate(as_completed(futures), 1):
            rel = futures[fut]
            try:
                status = fut.result()
                counts[status] += 1
                if status == "downloaded" or args.verbose:
                    log(f"[{i:3d}/{len(entries)}] {status:10s} {rel}")
            except Exception as exc:  # noqa: BLE001 - report every failure, then exit non-zero
                failures.append(str(exc))
                log(f"[{i:3d}/{len(entries)}] FAILED     {exc}")
    log(f"Verified: {counts['skipped'] + counts['downloaded']}/{len(entries)} files "
        f"({counts['downloaded']} downloaded, {counts['skipped']} already present and verified)")
    log("")
    log(f"License : {ds.license_name}  ({ds.license_url}; full text in LICENSE.txt of the download)")
    log(f"Cite    : {ds.citation}")
    log(f"Paper   : {ds.original_publication}")
    log(f"PhysioNet: {PHYSIONET_PLATFORM_CITATION}")
    if failures:
        log(f"ERROR: {len(failures)} file(s) failed verification or download; the run stops.")
        return 1
    return 0


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--out", default=str(DEFAULT_RAW_DIR), help="raw data root (default: %(default)s)")
    p.add_argument("--source", choices=["s3", "physionet"], default="s3",
                   help="where to fetch files from; checksums always come from physionet.org (default: %(default)s)")
    p.add_argument("--jobs", type=int, default=DEFAULT_JOBS,
                   help=f"parallel downloads, at most {MAX_JOBS} (default: %(default)s)")
    p.add_argument("--retries", type=int, default=DEFAULT_RETRIES,
                   help="attempts per file and source on network errors (default: %(default)s)")
    p.add_argument("--verbose", action="store_true", help="also list skipped files")
    args = p.parse_args(argv)
    if args.retries < 1:
        p.error("--retries must be at least 1")
    return run(args)


if __name__ == "__main__":
    sys.exit(main())
