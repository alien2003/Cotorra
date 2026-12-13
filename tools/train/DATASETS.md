# Datasets

Cotorra uses one open dataset, only for the pre-registered Walch run of the detector
(`docs/prereg/walch-protocol.md`). Raw and converted data are **never committed** and never uploaded as CI artifacts;
this repository contains only the scripts (`download.py`, `cotorra_walch.py`) and the facts below. Licence, access,
file formats and citations were checked on 2026-12-13 on the PhysioNet project page.

| Dataset | Version | Access | Licence | Used |
|---|---|---|---|---|
| PhysioNet sleep-accel (Walch et al.) | 1.0.0 (only version) | Open Access | ODC-By 1.0 | Walch run of the detector (31 subjects) |

## Motion and heart rate from a wrist-worn wearable and labeled sleep from polysomnography (sleep-accel)

- Page: <https://physionet.org/content/sleep-accel/1.0.0/> (DOI v1.0.0
  [10.13026/hmhs-py35](https://doi.org/10.13026/hmhs-py35), latest-version DOI
  [10.13026/50yh-tt09](https://doi.org/10.13026/50yh-tt09)).
- Access policy (page): "Anyone can access the files, as long as they conform to the terms of the specified license."
- Licence (page): **Open Data Commons Attribution License v1.0** (ODC-By 1.0),
  <https://physionet.org/content/sleep-accel/view-license/1.0.0/>; full text in `LICENSE.txt` of the download. Use,
  sharing and derived databases are allowed with attribution, so anything derived from the data (converted files,
  the selected detector parameters, the report `docs/research/walch-run.md`) cites the works below.
- Files: `https://physionet.org/files/sleep-accel/1.0.0/`, AWS open-data mirror
  `s3://physionet-open/sleep-accel/1.0.0/` (listed on the page), zip 550.1 MB, 2.2 GB uncompressed. The download
  contains `SHA256SUMS.txt`; `download.py` verifies every file against it (fetched from physionet.org).

**Citation of the dataset** (as requested by PhysioNet):

> Walch, O. (2019). Motion and heart rate from a wrist-worn wearable and labeled sleep from polysomnography (version
> 1.0.0). PhysioNet. RRID:SCR_007345. https://doi.org/10.13026/hmhs-py35

**Original publication:**

> Walch O, Huang Y, Forger D, Goldstein C. Sleep stage prediction with raw acceleration and photoplethysmography heart
> rate data derived from a consumer wearable device. SLEEP 42(12), 2019, zsz180. https://doi.org/10.1093/sleep/zsz180

**PhysioNet platform** (standard citation on every PhysioNet page):

> Pollard T, Moody BE, Lehman L, Gow B, Fernandes C, Xie C, Johnson A, Mark RG, Heldt T. PhysioNet as a global
> platform for biomedical research. Nature Health (2026). https://doi.org/10.1038/s44360-026-00096-z

### File formats (page, "Data Description")

| File | Content |
|---|---|
| `motion/<id>_acceleration.txt` | "date (in seconds since PSG start), x acceleration (in g), y acceleration, z acceleration", space separated |
| `heart_rate/<id>_heartrate.txt` | "date (in seconds since PSG start), heart rate (bpm)", comma separated |
| `labels/<id>_labeled_sleep.txt` | "date (in seconds since PSG start) stage (0-5, wake = 0, N1 = 1, N2 = 2, N3 = 3, REM = 5)", 30-s epochs |
| `steps/<id>_steps.txt` | "date (in seconds since PSG start), steps (total in bin from this timestamp to next timestamp)"; not used |

### Label codes

- The page defines 0 wake, 1 N1, 2 N2, 3 N3, 5 REM and does not define 4 **[verified, page 2026-12-13]**.
- The files also contain 4 (R&K stage 4, in 3 subjects) and -1 (unscored); the authors' code treats 6 as unscored
  too **[verified by PulseStages in the files and in github.com/ojwalch/sleep_classifiers; recorded in the
  protocol, section 2; not re-checked here because Cotorra does not read the data locally]**.
- Mapping (protocol section 4), applied in the analysis, not by the converter: 0 W, 1 N1, 2 N2, 3 and 4 N3, 5 REM,
  anything else unscored. See `README.md`, "Converted file format".

### Known properties (from the protocol, section 2)

Apple Watch PPG heart rate (about every 5 s at night) and raw tri-axial acceleration (about 50 Hz; 10 Hz for 5383425
and 8258170; about 33-66 Hz for a few others) with one in-lab PSG night for each of 31 subjects. Five short nights
(3.5-4.7 h); data cropped to the window of valid watch collection. Heart rate and steps extend back before PSG start.
