# Task Manager Design Specification

Design Read: Android system task manager and Gaming Mode controller for power users and mobile gamers, in an Industrial Instrument (Dark Utility) style, dial ENERGY 2 / RHYTHM 2 / MOTION 1.

## Dial Rationale

- **ENERGY 2 (Balanced):** Crisp matte dark surfaces with tactile keycap controls and an unmistakable hardware-style Gaming Mode switch, without decorative clutter.
- **RHYTHM 2 (Consistent with deliberate focal break):** One dominant Gaming Mode instrument deck at the top (combining the hardware toggle, real RAM meter, and preset controls), followed by compact filter controls and uniform scannable process rows.
- **MOTION 1 (Functional feedback only):** Instant tactile press/ripple states and direct hardware switch state transitions; zero idle loops or decorative animations.

## Verified Palette (WCAG AA Checked)

| Role | Hex | Usage & Measured Contrast |
|---|---|---|
| `BG` | `#0D1114` | Matte carbon screen background |
| `SURFACE` | `#151B20` | Instrument deck & process row cards |
| `SURFACE_RAISED` | `#1E272F` | Keycap buttons, selected rows, meter track |
| `SURFACE_GAMING` | `#241C11` | Gaming Mode active deck housing |
| `BORDER_SUBTLE` | `#2B353E` | Hairline 1dp card boundaries |
| `BORDER_CONTROL` | `#6E8090` | Interactive control outlines (`4.65:1` on BG, `4.26:1` on SURFACE, >=3:1 non-text) |
| `TEXT_PRIMARY` | `#EEF3F6` | Titles, app labels, numeric readouts (`16.96:1` on BG, `15.53:1` on SURFACE, `13.55:1` on SURFACE_RAISED) |
| `TEXT_SECONDARY` | `#9DB0BE` | Package names, telemetry labels (`8.48:1` on BG, `7.76:1` on SURFACE, `6.77:1` on SURFACE_RAISED) |
| `AMBER` | `#F7B03B` | One deliberate accent: Gaming Mode ON, freeze actions, selection (`10.14:1` on BG, `9.28:1` on SURFACE, `8.99:1` on SURFACE_GAMING, `8.10:1` on SURFACE_RAISED) |
| `RED` | `#F47078` | Semantic stop action only (`6.71:1` on BG, `6.15:1` on SURFACE, `5.36:1` on SURFACE_RAISED) |

## Typography & Hierarchy

- **UI / Headings / Controls:** `sans-serif-medium` for clean Android legibility across labels, controls, and app titles.
- **Telemetry / Numeric Readouts:** `monospace` reserved strictly for RAM figures, percentages, and counts so numbers align cleanly and carry an instrument voice.
- **Radii (R-11):** `14dp` Gaming Mode deck, `10dp` process rows & primary bottom CTA, `8dp` keycap controls & segmented filter, full pill (`15dp` on `30dp` height) solely on the hardware Gaming Mode switch track.
