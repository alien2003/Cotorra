# ADR 0004: Languages and resource qualifiers

Date: 2026-12-13. Status: accepted. Facts and sources: `docs/research/platform-facts.md`, section 8.

## Decision
- `values/` — English, the default.
- `values-es/` — Spanish for every Spanish locale (es-ES, es-MX, es-US, es-419, ...). Neutral Latin American Spanish
  without voseo, so that nobody outside Argentina reads "elegí".
- `values-es-rAR/` — Rioplatense Spanish with voseo ("elegí", "tocá", "querés"), the second language of the product.
- Since API 24 Android resolves es-AR -> es-419 -> es and any other Spanish locale to `values-es`, so the three folders
  cover every Spanish device. The legacy `es-rAR` qualifier works on every API level of both apps.
- `localeFilters` keeps exactly en, es, es-rAR; `generateLocaleConfig` with `res/resources.properties`
  (`unqualifiedResLocale=en`) gives per-app language selection on the phone (and on Wear where the system offers it).
- A test (stage 3) checks the parity of string names and placeholders across the three folders.
- No Russian resources, no `README.ru.md`.

## Consequences
- Two Spanish string sets to maintain. Most strings are identical; only imperatives and second-person verbs differ.

## Alternatives
- Only `values-es-rAR`: other Spanish devices would fall back to English. Rejected.
- Only `values-es` with voseo: non-Argentine users would get voseo. Rejected.
- `values-b+es+419`: needs API 21+ BCP 47 qualifiers and still requires `values-es` as the generic fallback; no gain.
