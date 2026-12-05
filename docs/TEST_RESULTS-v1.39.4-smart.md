# moto-split v1.39.4 Smart Viewport test results

Date: 2026-12-05

## Changes

- Added “删除已保存配置” to the viewport configuration card.
- Deleting a non-active profile only removes that profile.
- Deleting the active profile refreshes Smart Viewport and falls back to the
  global default.
- The built-in global default remains protected and cannot be deleted.

## Data path

Smart Viewport renders the selected source crop into a 240x240 output bitmap:

- Single mode uses the selected 1:1 source region.
- Split mode combines the selected top and bottom 2:1 source regions.
- The renderer applies the circle or square mask and fills pixels outside the
  mask with black.

The encoder then sends that 240x240 result. It does not send a copy of the full
phone screen. In circular mode, the black pixels outside the circle are encoded
as efficiently as solid tiles, but the wire protocol still describes a complete
240x240 frame so the ESP32 can update changed tiles independently.

## Verification status

- Build: passed.
- Unit tests: 22 tests, 0 failures, 0 errors.
- Lint: passed with 0 errors and 26 warnings.
- APK v2 signature: verified.
- The delete entry and its confirmation flow were checked on the connected phone.
