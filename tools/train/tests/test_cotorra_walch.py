"""cotorra_walch.py on tiny hand-made files written by the tests (no dataset)."""

from pathlib import Path

import pytest

import cotorra_walch as cw


def _write(root: Path, rel: str, text: str) -> None:
    path = root / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="ascii")


def _lines(path: Path) -> list[str]:
    return path.read_text(encoding="ascii").splitlines()


def _toy_dataset(root: Path) -> None:
    """Subject 101: clean. 202: label grid broken. 303: no motion. 404: motion and HR but no labels."""
    _write(root, "labels/101_labeled_sleep.txt", "0 0\n30 1\n60 2\n90 3\n120 4\n150 5\n180 -1\n210 6\n")
    _write(root, "motion/101_acceleration.txt",
           "0.04 0.0 0.0 1.0\n0.0 -1.0 0.5 0.0\n0.02 0.1 0.2 0.3\nbad row here x\n0.06 nan 0 0\n")
    _write(root, "heart_rate/101_heartrate.txt", "5.5,64\n0,61\n-600,70.5\n10,\n")
    _write(root, "steps/101_steps.txt", "0,12\n")
    _write(root, "labels/202_labeled_sleep.txt", "0 0\n30 2\n90 2\n")
    _write(root, "motion/202_acceleration.txt", "0 0 0 1\n")
    _write(root, "labels/303_labeled_sleep.txt", "0 0\n30 2\n")
    _write(root, "motion/404_acceleration.txt", "0 0 0 1\n")
    _write(root, "heart_rate/404_heartrate.txt", "0,60\n")


def test_one_g_is_standard_gravity_in_m_per_s2():
    # Protocol section 10, check 5: 1.0 g -> 9.80665 m/s^2.
    assert cw.fmt_accel(1.0) == "9.806650"
    assert cw.fmt_accel(-1.0) == "-9.806650"
    assert cw.fmt_accel(0.5) == "4.903325"
    assert cw.fmt_accel(-0.0) == "0.000000"
    assert cw.fmt_accel(-1e-9) == "0.000000"


@pytest.mark.parametrize(("t_s", "t_ms"), [(0.0, 0), (0.02, 20), (1.2345678, 1235), (-600.0, -600000),
                                           (29999.999, 29999999), (0.0004, 0)])
def test_time_to_ms(t_s, t_ms):
    assert cw.to_ms(t_s) == t_ms


@pytest.mark.parametrize(("code", "stage"), [
    (0, "W"), (1, "N1"), (2, "N2"), (3, "N3"), (4, "N3"), (5, "REM"),
    (-1, "UNSCORED"), (6, "UNSCORED"), (7, "UNSCORED"), (2.5, "UNSCORED"),
])
def test_stage_mapping(code, stage):
    assert cw.stage_of(code) == stage


def test_fmt_number_round_trips_without_exponent():
    for v in (0.0, 61.0, -600.0, 70.5, 1e-5, 123.456, -0.25):
        text = cw.fmt_number(v)
        assert "e" not in text.lower()
        assert float(text) == v
    assert cw.fmt_number(61.0) == "61"
    assert cw.fmt_number(70.5) == "70.5"


def test_parse_rows_drops_malformed_and_non_finite():
    table = cw.parse_rows("1 2 3 4\n\n1 2 3\n1 two 3 4\n1 2 3 inf\nnan 1 1 1\n5 6 7 8 9\n  9,8 7 , 6 \n", 4)
    assert table.rows == [(1.0, 2.0, 3.0, 4.0), (5.0, 6.0, 7.0, 8.0), (9.0, 8.0, 7.0, 6.0)]
    assert table.dropped == 4


def test_label_grid():
    assert cw.label_grid_ok(cw.parse_rows("0 0\n30 1\n60 2\n", 2))
    assert not cw.label_grid_ok(cw.parse_rows("30 0\n60 1\n", 2))  # does not start at 0
    assert not cw.label_grid_ok(cw.parse_rows("0 0\n30 1\n90 2\n", 2))  # gap
    assert not cw.label_grid_ok(cw.parse_rows("0 0\n30.5 1\n", 2))
    assert not cw.label_grid_ok(cw.parse_rows("", 2))


def test_convert_clean_subject(tmp_path):
    raw, out = tmp_path / "raw", tmp_path / "out"
    _toy_dataset(raw)
    summaries = {s.subject: s for s in cw.convert_all(raw, out)}

    assert _lines(out / "101.accel.csv") == [
        "t_ms,ax,ay,az",
        "0,-9.806650,4.903325,0.000000",
        "20,0.980665,1.961330,2.941995",
        "40,0.000000,0.000000,9.806650",
    ]
    assert _lines(out / "101.hr.csv") == ["t_ms,bpm", "-600000,70.5", "0,61", "5500,64"]
    assert _lines(out / "101.labels.csv") == [
        "t_s,code", "0,0", "30,1", "60,2", "90,3", "120,4", "150,5", "180,-1", "210,6",
    ]
    s = summaries["101"]
    assert s.status == cw.STATUS_OK
    assert (s.accel_rows, s.accel_dropped) == (3, 2)
    assert (s.hr_rows, s.hr_dropped) == (3, 1)
    assert (s.label_rows, s.label_dropped, s.label_unscored, s.label_n4) == (8, 0, 2, 1)
    assert not (out / "101.steps.csv").exists()


def test_sort_is_stable_for_equal_times(tmp_path):
    raw, out = tmp_path / "raw", tmp_path / "out"
    _write(raw, "labels/1_labeled_sleep.txt", "0 2\n")
    _write(raw, "motion/1_acceleration.txt", "1 0 0 3\n1 0 0 1\n0 0 0 2\n1 0 0 2\n")
    cw.convert_all(raw, out)
    zs = [line.split(",")[3] for line in _lines(out / "1.accel.csv")[1:]]
    assert zs == ["19.613300", "29.419950", "9.806650", "19.613300"]


def test_exclusions_and_manifest(tmp_path):
    raw, out = tmp_path / "raw", tmp_path / "out"
    _toy_dataset(raw)
    summaries = {s.subject: s.status for s in cw.convert_all(raw, out)}
    assert summaries == {
        "101": cw.STATUS_OK,
        "202": cw.STATUS_LABEL_GRID,
        "303": cw.STATUS_NO_MOTION,
        "404": cw.STATUS_NO_LABELS,
    }
    manifest = _lines(out / "manifest.csv")
    assert manifest[0] == cw.MANIFEST_HEADER
    assert [row.split(",")[0] for row in manifest[1:]] == ["101", "202", "303", "404"]
    assert manifest[1] == "101,ok,3,2,3,1,8,0,2,1"
    # Files are written for whatever input exists; the manifest status decides the exclusion.
    assert (out / "202.labels.csv").exists() and (out / "202.accel.csv").exists()
    assert not (out / "303.accel.csv").exists() and not (out / "303.hr.csv").exists()
    assert not (out / "404.labels.csv").exists() and (out / "404.accel.csv").exists()


def test_subjects_sorted_numerically(tmp_path):
    raw = tmp_path / "raw"
    for sid in ("9618981", "46343", "759667"):
        _write(raw, f"labels/{sid}_labeled_sleep.txt", "0 0\n")
    _write(raw, "labels/notes.txt", "ignored\n")
    assert cw.list_subjects(raw) == ["46343", "759667", "9618981"]


def test_undecodable_bytes_drop_only_that_row(tmp_path):
    raw, out = tmp_path / "raw", tmp_path / "out"
    _write(raw, "labels/1_labeled_sleep.txt", "0 0\n")
    path = raw / "motion" / "1_acceleration.txt"
    path.parent.mkdir(parents=True)
    path.write_bytes(b"0 0 0 1\n0.02 0 \xff 1\n0.04 0 0 1\n")
    (s,) = cw.convert_all(raw, out)
    assert (s.accel_rows, s.accel_dropped) == (2, 1)


def test_output_is_deterministic_and_lf_only(tmp_path):
    raw = tmp_path / "raw"
    _toy_dataset(raw)
    cw.convert_all(raw, tmp_path / "a")
    cw.convert_all(raw, tmp_path / "b")
    names = sorted(p.name for p in (tmp_path / "a").iterdir())
    assert names == sorted(p.name for p in (tmp_path / "b").iterdir())
    assert not any(n.endswith(".part") for n in names)
    for name in names:
        data = (tmp_path / "a" / name).read_bytes()
        assert data == (tmp_path / "b" / name).read_bytes()
        assert b"\r" not in data
        assert data.endswith(b"\n")


def test_main(tmp_path, capsys):
    raw, out = tmp_path / "raw", tmp_path / "out"
    _toy_dataset(raw)
    assert cw.main(["--raw", str(raw), "--out", str(out)]) == 0
    assert "4 subjects" in capsys.readouterr().out
    assert cw.main(["--raw", str(tmp_path / "missing"), "--out", str(out)]) == 2
