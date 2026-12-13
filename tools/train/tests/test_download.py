"""download.py on fakes only: no network, no dataset."""

import hashlib
import urllib.error
from pathlib import Path

import pytest

import download


def _sha(b: bytes) -> str:
    return hashlib.sha256(b).hexdigest()


def _no_sleep(_seconds: float) -> None:
    pass


def test_parse_sums_accepts_dataset_layout():
    text = (
        f"{'a' * 64} LICENSE.txt\n{'b' * 64}  labels/46343_labeled_sleep.txt\n\n"
        f"{'c' * 64} *motion/46343_acceleration.txt\n"
    )
    assert download.parse_sums(text) == {
        "LICENSE.txt": "a" * 64,
        "labels/46343_labeled_sleep.txt": "b" * 64,
        "motion/46343_acceleration.txt": "c" * 64,
    }


@pytest.mark.parametrize("bad", ["../evil.txt", "/etc/passwd", "a/../../b", "~/x", ".hidden"])
def test_parse_sums_rejects_unsafe_paths(bad):
    with pytest.raises(ValueError):
        download.parse_sums(f"{'a' * 64} {bad}\n")


def test_parse_sums_rejects_garbage_and_empty():
    with pytest.raises(ValueError):
        download.parse_sums("not a checksum line\n")
    with pytest.raises(ValueError):
        download.parse_sums(f"{'A' * 64} upper-case-digest.txt\n")
    with pytest.raises(ValueError):
        download.parse_sums("\n")


def test_dataset_is_sleep_accel_1_0_0_only():
    ds = download.SLEEP_ACCEL
    assert (ds.slug, ds.version) == ("sleep-accel", "1.0.0")
    assert ds.physionet_files_url == "https://physionet.org/files/sleep-accel/1.0.0/"
    assert ds.s3_files_url == "https://physionet-open.s3.amazonaws.com/sleep-accel/1.0.0/"
    assert "10.13026/hmhs-py35" in ds.citation
    assert "10.1093/sleep/zsz180" in ds.original_publication


class FakeHttp:
    """Serves {url: bytes or exception (or a list of them, one per call)}; records the calls."""

    def __init__(self, routes):
        self.routes = routes
        self.calls: list[str] = []

    def __call__(self, url, dest, timeout=60.0):
        self.calls.append(url)
        item = self.routes.get(url, urllib.error.URLError("no route"))
        if isinstance(item, list):
            item = item.pop(0) if len(item) > 1 else item[0]
        if isinstance(item, Exception):
            raise item
        if dest is None:
            return item
        Path(dest).write_bytes(item)
        return None


def test_download_one_from_mirror_verified(tmp_path, monkeypatch):
    ds = download.SLEEP_ACCEL
    body = b"0 0\n30 2\n"
    rel = "labels/1_labeled_sleep.txt"
    fake = FakeHttp({ds.s3_files_url + rel: body})
    monkeypatch.setattr(download, "http_get", fake)
    assert download.download_one(ds, tmp_path, rel, _sha(body), "s3", sleep=_no_sleep) == "downloaded"
    assert (tmp_path / rel).read_bytes() == body
    assert not (tmp_path / (rel + ".part")).exists()
    # Idempotent: a verified file is not fetched again.
    assert download.download_one(ds, tmp_path, rel, _sha(body), "s3", sleep=_no_sleep) == "skipped"
    assert len(fake.calls) == 1


def test_download_one_mirror_mismatch_falls_back_to_physionet(tmp_path, monkeypatch):
    ds = download.SLEEP_ACCEL
    good = b"good"
    rel = "LICENSE.txt"
    fake = FakeHttp({ds.s3_files_url + rel: b"tampered", ds.physionet_files_url + rel: good})
    monkeypatch.setattr(download, "http_get", fake)
    assert download.download_one(ds, tmp_path, rel, _sha(good), "s3", sleep=_no_sleep) == "downloaded"
    assert (tmp_path / rel).read_bytes() == good
    assert fake.calls == [ds.s3_files_url + rel, ds.physionet_files_url + rel]


def test_download_one_mismatch_everywhere_fails_and_leaves_nothing(tmp_path, monkeypatch):
    ds = download.SLEEP_ACCEL
    rel = "LICENSE.txt"
    fake = FakeHttp({ds.s3_files_url + rel: b"bad", ds.physionet_files_url + rel: b"bad"})
    monkeypatch.setattr(download, "http_get", fake)
    with pytest.raises(RuntimeError, match="checksum mismatch"):
        download.download_one(ds, tmp_path, rel, _sha(b"good"), "s3", sleep=_no_sleep)
    assert not (tmp_path / rel).exists()
    assert not (tmp_path / (rel + ".part")).exists()


def test_download_one_retries_network_errors(tmp_path, monkeypatch):
    ds = download.SLEEP_ACCEL
    good = b"payload"
    rel = "LICENSE.txt"
    flaky = [urllib.error.URLError("reset"), TimeoutError("slow"), good]
    fake = FakeHttp({ds.physionet_files_url + rel: flaky})
    monkeypatch.setattr(download, "http_get", fake)
    pauses: list[float] = []
    status = download.download_one(ds, tmp_path, rel, _sha(good), "physionet", retries=3, sleep=pauses.append)
    assert status == "downloaded"
    assert len(fake.calls) == 3
    assert pauses == [2.0, 4.0]


def test_download_one_gives_up_after_retries(tmp_path, monkeypatch):
    ds = download.SLEEP_ACCEL
    rel = "LICENSE.txt"
    fake = FakeHttp({})
    monkeypatch.setattr(download, "http_get", fake)
    with pytest.raises(RuntimeError, match="LICENSE.txt"):
        download.download_one(ds, tmp_path, rel, _sha(b"x"), "s3", retries=2, sleep=_no_sleep)
    assert len(fake.calls) == 4  # 2 attempts on the mirror, 2 on physionet.org


def test_fetch_sums_only_from_physionet_with_retries(tmp_path, monkeypatch):
    ds = download.SLEEP_ACCEL
    body = f"{'d' * 64} LICENSE.txt\n".encode("ascii")
    fake = FakeHttp({ds.physionet_files_url + "SHA256SUMS.txt": [urllib.error.URLError("down"), body]})
    monkeypatch.setattr(download, "http_get", fake)
    entries = download.fetch_sums(ds, tmp_path, retries=3, sleep=_no_sleep)
    assert entries == {"LICENSE.txt": "d" * 64}
    assert (tmp_path / "SHA256SUMS.txt").read_bytes() == body
    assert all(url.startswith("https://physionet.org/") for url in fake.calls)


def test_fetch_sums_unreachable_stops_the_run(tmp_path, monkeypatch):
    monkeypatch.setattr(download, "http_get", FakeHttp({}))
    with pytest.raises(SystemExit):
        download.fetch_sums(download.SLEEP_ACCEL, tmp_path, retries=2, sleep=_no_sleep)


def test_main_end_to_end_on_fakes(tmp_path, monkeypatch):
    ds = download.SLEEP_ACCEL
    files = {"LICENSE.txt": b"licence", "labels/7_labeled_sleep.txt": b"0 0\n"}
    sums = "".join(f"{_sha(b)}  {rel}\n" for rel, b in files.items()).encode("ascii")
    routes = {ds.physionet_files_url + "SHA256SUMS.txt": sums}
    routes.update({ds.s3_files_url + rel: b for rel, b in files.items()})
    monkeypatch.setattr(download, "http_get", FakeHttp(routes))
    assert download.main(["--out", str(tmp_path), "--jobs", "2"]) == 0
    root = tmp_path / "sleep-accel" / "1.0.0"
    for rel, b in files.items():
        assert (root / rel).read_bytes() == b


def test_main_fails_on_mismatch(tmp_path, monkeypatch):
    ds = download.SLEEP_ACCEL
    sums = f"{_sha(b'right')}  LICENSE.txt\n".encode("ascii")
    routes = {
        ds.physionet_files_url + "SHA256SUMS.txt": sums,
        ds.s3_files_url + "LICENSE.txt": b"wrong",
        ds.physionet_files_url + "LICENSE.txt": b"wrong",
    }
    monkeypatch.setattr(download, "http_get", FakeHttp(routes))
    assert download.main(["--out", str(tmp_path), "--retries", "1"]) == 1
