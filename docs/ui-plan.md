# Interface plan

**For:** clerks, judges and lawyers in Delhi and Gurugram district courts, moving between many case files, often on a phone.
**Job of every screen:** say which case this is, what state it is in, and what to do next.

## Rules
- Government-service manners: plain, high contrast, large targets, skip link, text size, high contrast switch, Hindi-capable fonts.
- **Not an official site.** No State Emblem, tricolour, court seal or government name. A footer says so.

## Tokens
| Use | Colour | From |
|---|---|---|
| Ink navy, header and headings | `#16305c` | |
| Stamp blue, links and main buttons | `#1d4f91` | |
| Red tape, one accent | `#a8282b` | the tape that ties a court file |
| File buff, the case cover only | `#eee5cc` | a file jacket |
| Order green, the draft order only | `#e9f2e6` | the green sheet orders are written on |
| Work ground and paper | `#eef0f4`, `#ffffff` | |

**Type:** a serif (Cambria, Noto Serif) for what belongs to the court's paper: case titles and the draft order. A sans (Segoe UI,
Noto Sans, Nirmala UI) for everything a person operates. System fonts, so nothing is downloaded.

## Layout
```
[text size] [high contrast]
NyayaFlow न्यायफ़्लो                                  Synthetic cases only
Cases | Law library | Audit log                         name  Sign out
---------------------------------------------------------------------
Cases:   [Find a case ......] [Court v]
         Case number | Parties | Court | Papers confirmed      (stacks on a phone)

A case:  ||  DL-2026-005          (buff cover, red tape)      [OPEN]
         ||  रमेश चंद्र बनाम इमरान खान
         [ Papers ][ Checklist ][ Case desk ]                  (same on every case page)
```
Everything is left aligned. Square corners; 3px on controls.

**The one memorable thing** is the case cover. Everything else stays quiet.

## Checked against the usual defaults
The first idea was a generic portal: navy bars, white cards, a yellow focus ring. That could be any government site, so the case
cover, red tape and green order sheet were added from how an Indian court file actually looks. Buff is kept off the page
background, and there are no all-caps labels, gradients, shadows on every box or decorative numbering.
