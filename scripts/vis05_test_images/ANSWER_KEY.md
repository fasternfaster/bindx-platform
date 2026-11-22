# VIS-05.2 Test Image Pack & Answer Key

Use these 5 images to benchmark single-pass baseline downscaling vs. Sprint 38 Task 10 (`VIS-05.2` tiling / crop-zoom / OCR handoff).

## 1. `01_code_grid_4k.png` (4000×3000)
- **Purpose:** Quantifies exact-match OCR accuracy across 4 font sizes (`44px`, `28px`, `18px`, `13px`) in all 9 regions.
- **Prompt:** `Read every code in the CENTER and BOT-RIGHT cells, including the 13px line.`
- **Ground truth:**
  - **TOP-LEFT:** A1-44-K9X, B1-28-402, C1-18-Z8P, D1-13-Q7W9
  - **TOP-CENTER:** A2-44-M7Q, B2-28-881, C2-18-R4N, D2-13-T3V6
  - **TOP-RIGHT:** A3-44-P2L, B3-28-519, C3-18-H6J, D3-13-X8C4
  - **MID-LEFT:** A4-44-W5D, B4-28-730, C4-18-F2B, D4-13-N5K1
  - **CENTER:** A5-44-E8G, B5-28-645, C5-18-Y9M, D5-13-L2H7
  - **MID-RIGHT:** A6-44-C3T, B6-28-294, C6-18-U1V, D6-13-J6R3
  - **BOT-LEFT:** A7-44-V9S, B7-28-158, C7-18-G7K, D7-13-P4B2
  - **BOT-CENTER:** A8-44-R6N, B8-28-376, C8-18-D3X, D8-13-W9F5
  - **BOT-RIGHT:** A9-44-J4Y, B9-28-902, C9-18-T5Z, D9-13-M1Q8

## 2. `02_dense_receipt_4k.png` (3000×4000)
- **Purpose:** Tests dense line-item OCR and tiny `13px` footer verification codes.
- **Prompt:** `What is the TOTAL PAID, the last 4 digits of the card, and the VERIFICATION and SERIAL codes at the bottom?`
- **Ground truth:**
  - Total Paid: `$184.73` (Subtotal `$183.03`, Tax `$1.70`)
  - Card: `VISA **** 8821`
  - Verification: `AUTH-7749-K2M8`
  - Serial: `SN-904812-BX`
  - Warranty Ref: `WRT-2026-NV09`

## 3. `03_multicolumn_datasheet_4k.png` (3200×4200)
- **Purpose:** Tests multi-column layout reading order, table extraction, and `14px` footnotes.
- **Prompt:** `According to Note 3 at the bottom, what is the max I2C clock and recommended pull-up resistor? Also give the Deep Sleep Current Typ/Max.`
- **Ground truth:**
  - Note 3: Max I2C clock `3.4 MHz` in High-Speed mode; recommended external pull-up `1.2 kOhm`.
  - Deep Sleep Current: Typ `1.8 uA`, Max `4.0 uA`.

## 4. `04_wide_scene_small_sign_4k.png` (4000×2250)
- **Purpose:** Tests targeted `crop_zoom` on a small localized ROI (`x=3150..3470, y=720..940`) inside a wide 4K frame.
- **Prompt:** `What gate, access code, and hours are printed on the small white sign on the right building?`
- **Ground truth:**
  - Gate: `B-14`
  - Access Code: `583-917`
  - Hours: `06:30 - 21:45`
  - Ext: `4402`

## 5. `05_control_simple_shapes.png` (2000×1500)
- **Purpose:** Control check — verifies non-OCR prompts stay single-pass with **0** extra zoom/tile rounds.
- **Prompt:** `List the three shapes and their colors from left to right.`
- **Ground truth:** Red circle, blue square, green triangle.

## A/B Comparison Log Template (Spoke Chat + Conversation Inspector)

| Image | Mode | Exact Match? | `imageTokens` | `imageEncodeMs` | TTFT | Total Turn Latency |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `01_code_grid_4k.png` | Baseline (single-pass) | | | | | |
| `01_code_grid_4k.png` | Task 10 (`VIS-05.2`) | | | | | |
| `02_dense_receipt_4k.png` | Baseline (single-pass) | | | | | |
| `02_dense_receipt_4k.png` | Task 10 (`VIS-05.2`) | | | | | |
| `03_multicolumn_datasheet_4k.png` | Baseline (single-pass) | | | | | |
| `03_multicolumn_datasheet_4k.png` | Task 10 (`VIS-05.2`) | | | | | |
| `04_wide_scene_small_sign_4k.png` | Baseline (single-pass) | | | | | |
| `04_wide_scene_small_sign_4k.png` | Task 10 (`VIS-05.2`) | | | | | |
| `05_control_simple_shapes.png` | Baseline / Task 10 | | | | | |
