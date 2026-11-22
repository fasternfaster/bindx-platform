#!/usr/bin/env python3
"""Generate sample high-resolution test images and an answer key for VIS-05.2 testing."""

from __future__ import annotations

from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

OUT_DIR = Path(__file__).resolve().parent / "vis05_test_images"

MONO_CANDIDATES = [
    r"C:\Windows\Fonts\consola.ttf",
    r"C:\Windows\Fonts\lucon.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf",
]
SANS_CANDIDATES = [
    r"C:\Windows\Fonts\arial.ttf",
    r"C:\Windows\Fonts\segoeui.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
]
SANS_BOLD_CANDIDATES = [
    r"C:\Windows\Fonts\arialbd.ttf",
    r"C:\Windows\Fonts\segoeuib.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
]


def load_font(candidates: list[str], size: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    for path in candidates:
        p = Path(path)
        if p.is_file():
            return ImageFont.truetype(str(p), size=size)
    return ImageFont.load_default()


def make_code_grid_4k(out_path: Path) -> list[tuple[str, list[str]]]:
    """4000x3000 3x3 grid with ground-truth codes at decreasing font sizes (44, 28, 18, 13 px)."""
    w, h = 4000, 3000
    img = Image.new("RGB", (w, h), (248, 249, 251))
    draw = ImageDraw.Draw(img)

    title_font = load_font(SANS_BOLD_CANDIDATES, 46)
    label_font = load_font(SANS_BOLD_CANDIDATES, 30)
    tiers = [
        (44, load_font(MONO_CANDIDATES, 44)),
        (28, load_font(MONO_CANDIDATES, 28)),
        (18, load_font(MONO_CANDIDATES, 18)),
        (13, load_font(MONO_CANDIDATES, 13)),
    ]

    draw.text((80, 48), "VIS-05.2 FINE-TEXT RESOLUTION GRID (4000x3000)", fill=(20, 24, 31), font=title_font)

    cells = [
        ("TOP-LEFT", ["A1-44-K9X", "B1-28-402", "C1-18-Z8P", "D1-13-Q7W9"]),
        ("TOP-CENTER", ["A2-44-M7Q", "B2-28-881", "C2-18-R4N", "D2-13-T3V6"]),
        ("TOP-RIGHT", ["A3-44-P2L", "B3-28-519", "C3-18-H6J", "D3-13-X8C4"]),
        ("MID-LEFT", ["A4-44-W5D", "B4-28-730", "C4-18-F2B", "D4-13-N5K1"]),
        ("CENTER", ["A5-44-E8G", "B5-28-645", "C5-18-Y9M", "D5-13-L2H7"]),
        ("MID-RIGHT", ["A6-44-C3T", "B6-28-294", "C6-18-U1V", "D6-13-J6R3"]),
        ("BOT-LEFT", ["A7-44-V9S", "B7-28-158", "C7-18-G7K", "D7-13-P4B2"]),
        ("BOT-CENTER", ["A8-44-R6N", "B8-28-376", "C8-18-D3X", "D8-13-W9F5"]),
        ("BOT-RIGHT", ["A9-44-J4Y", "B9-28-902", "C9-18-T5Z", "D9-13-M1Q8"]),
    ]

    margin_x, top_y = 80, 140
    grid_w = w - 2 * margin_x
    grid_h = h - top_y - 80
    cell_w = grid_w // 3
    cell_h = grid_h // 3

    for idx, (label, codes) in enumerate(cells):
        col = idx % 3
        row = idx // 3
        x0 = margin_x + col * cell_w
        y0 = top_y + row * cell_h
        x1 = x0 + cell_w - 24
        y1 = y0 + cell_h - 24
        draw.rectangle([x0, y0, x1, y1], fill=(255, 255, 255), outline=(180, 190, 205), width=3)
        draw.text((x0 + 36, y0 + 32), label, fill=(30, 90, 160), font=label_font)

        cur_y = y0 + 120
        for (px, font), code in zip(tiers, codes):
            draw.text((x0 + 36, cur_y), f"[{px}px] {code}", fill=(18, 22, 28), font=font)
            cur_y += px + 56

    img.save(out_path, format="PNG")
    return cells


def make_dense_receipt_4k(out_path: Path) -> None:
    """3000x4000 simulated receipt with 18 line items, exact total, and tiny 13px footer codes."""
    w, h = 3000, 4000
    img = Image.new("RGB", (w, h), (232, 234, 238))
    draw = ImageDraw.Draw(img)

    # Receipt paper centered
    rx0, ry0, rx1, ry1 = 650, 140, 2350, 3860
    draw.rectangle([rx0, ry0, rx1, ry1], fill=(252, 251, 247), outline=(190, 188, 182), width=4)

    hdr_font = load_font(SANS_BOLD_CANDIDATES, 46)
    sub_font = load_font(MONO_CANDIDATES, 26)
    item_font = load_font(MONO_CANDIDATES, 24)
    total_font = load_font(SANS_BOLD_CANDIDATES, 34)
    tiny_font = load_font(MONO_CANDIDATES, 13)

    cx = (rx0 + rx1) // 2
    y = ry0 + 90
    draw.text((cx - 320, y), "NORTHBRIDGE MARKET #418", fill=(20, 20, 20), font=hdr_font)
    y += 70
    draw.text((cx - 260, y), "442 CEDAR AVE, PORTLAND OR 97205", fill=(60, 60, 60), font=sub_font)
    y += 50
    draw.text((cx - 220, y), "DATE: 2026-11-22  14:38:19  REG: 04", fill=(60, 60, 60), font=sub_font)
    y += 70
    draw.line([(rx0 + 80, y), (rx1 - 80, y)], fill=(120, 120, 120), width=3)
    y += 45

    items = [
        ("SKU-1042 ORGANIC OAT MILK 64OZ", "2 x 4.49", "8.98"),
        ("SKU-2098 SOURDOUGH BOULE", "1 x 6.25", "6.25"),
        ("SKU-3310 HONEYCRISP APPLES 3LB", "1 x 7.49", "7.49"),
        ("SKU-4105 EXTRA VIRGIN OLIVE OIL", "1 x 18.99", "18.99"),
        ("SKU-4821 ESPRESSO BEANS 12OZ", "2 x 13.50", "27.00"),
        ("SKU-5019 AGED CHEDDAR BLOCK", "1 x 8.75", "8.75"),
        ("SKU-5590 SPARKLING WATER 12PK", "2 x 5.99", "11.98"),
        ("SKU-6120 WILD SALMON FILLET", "1 x 21.40", "21.40"),
        ("SKU-6784 BABY SPINACH CLAMSHELL", "1 x 4.29", "4.29"),
        ("SKU-7003 FREE RANGE EGGS 18CT", "1 x 6.99", "6.99"),
        ("SKU-7412 ALMOND BUTTER JAR", "1 x 11.49", "11.49"),
        ("SKU-7890 DARK CHOCOLATE 85%", "3 x 3.25", "9.75"),
        ("SKU-8155 GREEK YOGURT 32OZ", "1 x 5.89", "5.89"),
        ("SKU-8490 BASMATI RICE 5LB", "1 x 9.50", "9.50"),
        ("SKU-8821 ROASTED GARLIC HUMMUS", "1 x 4.79", "4.79"),
        ("SKU-9104 PAPER TOWELS 6-ROLL", "1 x 10.99", "10.99"),
        ("SKU-9340 GREEN TEA BAGS 40CT", "1 x 4.65", "4.65"),
        ("SKU-9712 SEA SALT CRACKERS", "1 x 3.85", "3.85"),
    ]
    # Sum = 183.03; Tax = 1.70 -> Total = 184.73 (keep exact!)
    for name, qty, price in items:
        draw.text((rx0 + 90, y), f"{name:<32} {qty:>8}", fill=(25, 25, 25), font=item_font)
        draw.text((rx1 - 240, y), f"${price:>6}", fill=(25, 25, 25), font=item_font)
        y += 115

    y += 30
    draw.line([(rx0 + 80, y), (rx1 - 80, y)], fill=(120, 120, 120), width=3)
    y += 55
    draw.text((rx0 + 90, y), "SUBTOTAL", fill=(25, 25, 25), font=sub_font)
    draw.text((rx1 - 260, y), "$183.03", fill=(25, 25, 25), font=sub_font)
    y += 55
    draw.text((rx0 + 90, y), "TAX (NON-FOOD)", fill=(25, 25, 25), font=sub_font)
    draw.text((rx1 - 260, y), "$1.70", fill=(25, 25, 25), font=sub_font)
    y += 70
    draw.text((rx0 + 90, y), "TOTAL PAID (VISA **** 8821)", fill=(10, 10, 10), font=total_font)
    draw.text((rx1 - 280, y), "$184.73", fill=(10, 10, 10), font=total_font)

    y += 160
    draw.line([(rx0 + 80, y), (rx1 - 80, y)], fill=(160, 160, 160), width=2)
    y += 45
    draw.text((rx0 + 90, y), "VERIFICATION: AUTH-7749-K2M8   SERIAL: SN-904812-BX", fill=(40, 40, 40), font=tiny_font)
    y += 32
    draw.text((rx0 + 90, y), "RETURN POLICY: 30 DAYS WITH RECEIPT. WARRANTY REF: WRT-2026-NV09", fill=(40, 40, 40), font=tiny_font)

    img.save(out_path, format="PNG")


def make_multicolumn_datasheet_4k(out_path: Path) -> None:
    """3200x4200 two-column hardware datasheet with table and 14px footnotes."""
    w, h = 3200, 4200
    img = Image.new("RGB", (w, h), (255, 255, 255))
    draw = ImageDraw.Draw(img)

    title_font = load_font(SANS_BOLD_CANDIDATES, 54)
    h2_font = load_font(SANS_BOLD_CANDIDATES, 32)
    body_font = load_font(SANS_CANDIDATES, 24)
    mono_font = load_font(MONO_CANDIDATES, 22)
    foot_font = load_font(SANS_CANDIDATES, 14)

    draw.rectangle([0, 0, w, 190], fill=(22, 42, 68))
    draw.text((100, 52), "BX-9400 NEURAL SENSOR MODULE — DATASHEET REV 2.4", fill=(255, 255, 255), font=title_font)
    draw.text((100, 128), "Ultra-Low-Power Edge Vision & I2C Telemetry Co-Processor", fill=(180, 210, 245), font=body_font)

    col1_x, col2_x = 100, 1660
    col_w = 1420

    # Left column: Overview & Pinout
    y = 260
    draw.text((col1_x, y), "1. ARCHITECTURAL OVERVIEW", fill=(22, 42, 68), font=h2_font)
    y += 58
    overview = [
        "The BX-9400 integrates a 16-bit neural DSP core with",
        "hardware JPEG decode and dual MIPI CSI-2 lanes.",
        "Operating supply spans 1.71V to 3.60V with integrated",
        "brown-out detection and programmable clock gating.",
        "Host control uses 7-bit I2C address 0x4C (default).",
    ]
    for line in overview:
        draw.text((col1_x, y), line, fill=(35, 35, 35), font=body_font)
        y += 42

    y += 60
    draw.text((col1_x, y), "2. PIN CONFIGURATION (QFN-16)", fill=(22, 42, 68), font=h2_font)
    y += 58
    pins = [
        ("PIN 1", "VDD_IO", "1.8V / 3.3V Digital I/O Supply"),
        ("PIN 2", "SDA", "I2C Bidirectional Data (Open-Drain)"),
        ("PIN 3", "SCL", "I2C Clock Input (Up to 3.4 MHz)"),
        ("PIN 4", "IRQ_N", "Active-Low Host Interrupt"),
        ("PIN 5", "XCLK", "24 MHz Reference Clock Input"),
        ("PIN 6", "RESET_N", "Active-Low Hardware Reset"),
        ("PIN 7", "VDD_CORE", "1.10V Core Regulator Output"),
        ("PIN 8", "GND", "Exposed Thermal Ground Pad"),
    ]
    for pin, sig, desc in pins:
        draw.rectangle([col1_x, y, col1_x + col_w, y + 54], outline=(210, 215, 222), width=2)
        draw.text((col1_x + 16, y + 14), f"{pin:<7} {sig:<10} {desc}", fill=(25, 25, 25), font=mono_font)
        y += 54

    # Right column: Electrical specs table
    y2 = 260
    draw.text((col2_x, y2), "3. ELECTRICAL CHARACTERISTICS", fill=(22, 42, 68), font=h2_font)
    y2 += 58
    specs = [
        ("Parameter", "Min", "Typ", "Max", "Unit"),
        ("Supply Voltage (VDD)", "1.71", "3.30", "3.60", "V"),
        ("Active Current @ 24MHz", "—", "14.2", "18.5", "mA"),
        ("Deep Sleep Current", "—", "1.8", "4.0", "uA"),
        ("ADC Resolution", "—", "12", "—", "bit"),
        ("Wake-up Latency", "—", "420", "650", "us"),
        ("Operating Temp", "-40", "+25", "+85", "C"),
        ("SPI Burst Rate", "—", "40", "50", "MHz"),
    ]
    for idx, (p, mn, tp, mx, un) in enumerate(specs):
        bg = (232, 238, 246) if idx == 0 else (255, 255, 255)
        draw.rectangle([col2_x, y2, col2_x + col_w, y2 + 64], fill=bg, outline=(195, 202, 212), width=2)
        f = h2_font if idx == 0 else mono_font
        draw.text((col2_x + 16, y2 + 16), f"{p:<24} {mn:>6} {tp:>6} {mx:>6} {un:>4}", fill=(20, 24, 30), font=f)
        y2 += 64

    # Tiny footnotes at bottom
    fy = 3820
    draw.line([(100, fy), (w - 100, fy)], fill=(180, 185, 192), width=2)
    fy += 28
    footnotes = [
        "Note 1: All typical values measured at VDD = 3.30V, TA = +25C unless otherwise specified.",
        "Note 2: Thermal pad (PIN 8) must be soldered to a solid ground plane with at least 4 thermal vias.",
        "Note 3: Max I2C clock is 3.4 MHz in High-Speed mode; recommended external pull-up is 1.2 kOhm.",
        "Note 4: Calibration certificate ID: CAL-BX94-0081-REV4. Do not exceed 3.80V absolute maximum rating.",
    ]
    for fn in footnotes:
        draw.text((100, fy), fn, fill=(55, 60, 68), font=foot_font)
        fy += 32

    img.save(out_path, format="PNG")


def make_wide_scene_small_sign_4k(out_path: Path) -> None:
    """4000x2250 wide scene with one small 320x220 sign in upper-right containing 15px text."""
    w, h = 4000, 2250
    img = Image.new("RGB", (w, h), (156, 198, 232))  # sky
    draw = ImageDraw.Draw(img)

    # Distant hills & ground
    draw.rectangle([0, 1300, w, h], fill=(92, 118, 86))
    draw.rectangle([0, 1520, w, 2000], fill=(78, 82, 88))  # road
    # Stylized buildings
    buildings = [
        (160, 680, 760, 1520, (128, 136, 148)),
        (820, 520, 1460, 1520, (108, 118, 130)),
        (1580, 760, 2360, 1520, (142, 148, 156)),
        (2520, 600, 3840, 1520, (118, 126, 138)),
    ]
    for bx0, by0, bx1, by1, col in buildings:
        draw.rectangle([bx0, by0, bx1, by1], fill=col, outline=(70, 76, 84), width=4)

    # Small localized sign in upper-right building facade (x=3150..3470, y=720..940)
    sx0, sy0, sx1, sy1 = 3150, 720, 3470, 940
    draw.rectangle([sx0, sy0, sx1, sy1], fill=(248, 246, 238), outline=(30, 45, 70), width=5)
    draw.rectangle([sx0, sy0, sx1, sy0 + 42], fill=(28, 62, 112))

    sign_hdr = load_font(SANS_BOLD_CANDIDATES, 18)
    sign_body = load_font(MONO_CANDIDATES, 15)
    draw.text((sx0 + 18, sy0 + 10), "FACILITY NOTICE", fill=(255, 255, 255), font=sign_hdr)
    draw.text((sx0 + 18, sy0 + 64), "GATE: B-14", fill=(20, 24, 30), font=sign_body)
    draw.text((sx0 + 18, sy0 + 104), "ACCESS CODE: 583-917", fill=(20, 24, 30), font=sign_body)
    draw.text((sx0 + 18, sy0 + 144), "HOURS: 06:30 - 21:45", fill=(20, 24, 30), font=sign_body)
    draw.text((sx0 + 18, sy0 + 184), "EXT: 4402", fill=(20, 24, 30), font=sign_body)

    img.save(out_path, format="PNG")


def make_control_simple_shapes(out_path: Path) -> None:
    """2000x1500 control image with three large shapes and zero fine text."""
    w, h = 2000, 1500
    img = Image.new("RGB", (w, h), (245, 246, 248))
    draw = ImageDraw.Draw(img)

    # Red circle
    draw.ellipse([180, 450, 680, 950], fill=(214, 54, 56))
    # Blue square
    draw.rectangle([760, 450, 1260, 950], fill=(42, 116, 212))
    # Green triangle
    draw.polygon([(1600, 450), (1340, 950), (1860, 950)], fill=(54, 168, 82))

    img.save(out_path, format="PNG")


def write_answer_key(out_dir: Path, grid_cells: list[tuple[str, list[str]]]) -> None:
    lines = [
        "# VIS-05.2 Test Image Pack & Answer Key",
        "",
        "Use these 5 images to benchmark single-pass baseline downscaling vs. Sprint 38 Task 10 (`VIS-05.2` tiling / crop-zoom / OCR handoff).",
        "",
        "## 1. `01_code_grid_4k.png` (4000×3000)",
        "- **Purpose:** Quantifies exact-match OCR accuracy across 4 font sizes (`44px`, `28px`, `18px`, `13px`) in all 9 regions.",
        "- **Prompt:** `Read every code in the CENTER and BOT-RIGHT cells, including the 13px line.`",
        "- **Ground truth:**",
    ]
    for label, codes in grid_cells:
        lines.append(f"  - **{label}:** " + ", ".join(codes))

    lines += [
        "",
        "## 2. `02_dense_receipt_4k.png` (3000×4000)",
        "- **Purpose:** Tests dense line-item OCR and tiny `13px` footer verification codes.",
        "- **Prompt:** `What is the TOTAL PAID, the last 4 digits of the card, and the VERIFICATION and SERIAL codes at the bottom?`",
        "- **Ground truth:**",
        "  - Total Paid: `$184.73` (Subtotal `$183.03`, Tax `$1.70`)",
        "  - Card: `VISA **** 8821`",
        "  - Verification: `AUTH-7749-K2M8`",
        "  - Serial: `SN-904812-BX`",
        "  - Warranty Ref: `WRT-2026-NV09`",
        "",
        "## 3. `03_multicolumn_datasheet_4k.png` (3200×4200)",
        "- **Purpose:** Tests multi-column layout reading order, table extraction, and `14px` footnotes.",
        "- **Prompt:** `According to Note 3 at the bottom, what is the max I2C clock and recommended pull-up resistor? Also give the Deep Sleep Current Typ/Max.`",
        "- **Ground truth:**",
        "  - Note 3: Max I2C clock `3.4 MHz` in High-Speed mode; recommended external pull-up `1.2 kOhm`.",
        "  - Deep Sleep Current: Typ `1.8 uA`, Max `4.0 uA`.",
        "",
        "## 4. `04_wide_scene_small_sign_4k.png` (4000×2250)",
        "- **Purpose:** Tests targeted `crop_zoom` on a small localized ROI (`x=3150..3470, y=720..940`) inside a wide 4K frame.",
        "- **Prompt:** `What gate, access code, and hours are printed on the small white sign on the right building?`",
        "- **Ground truth:**",
        "  - Gate: `B-14`",
        "  - Access Code: `583-917`",
        "  - Hours: `06:30 - 21:45`",
        "  - Ext: `4402`",
        "",
        "## 5. `05_control_simple_shapes.png` (2000×1500)",
        "- **Purpose:** Control check — verifies non-OCR prompts stay single-pass with **0** extra zoom/tile rounds.",
        "- **Prompt:** `List the three shapes and their colors from left to right.`",
        "- **Ground truth:** Red circle, blue square, green triangle.",
        "",
        "## A/B Comparison Log Template (Spoke Chat + Conversation Inspector)",
        "",
        "| Image | Mode | Exact Match? | `imageTokens` | `imageEncodeMs` | TTFT | Total Turn Latency |",
        "| :--- | :--- | :--- | :--- | :--- | :--- | :--- |",
        "| `01_code_grid_4k.png` | Baseline (single-pass) | | | | | |",
        "| `01_code_grid_4k.png` | Task 10 (`VIS-05.2`) | | | | | |",
        "| `02_dense_receipt_4k.png` | Baseline (single-pass) | | | | | |",
        "| `02_dense_receipt_4k.png` | Task 10 (`VIS-05.2`) | | | | | |",
        "| `03_multicolumn_datasheet_4k.png` | Baseline (single-pass) | | | | | |",
        "| `03_multicolumn_datasheet_4k.png` | Task 10 (`VIS-05.2`) | | | | | |",
        "| `04_wide_scene_small_sign_4k.png` | Baseline (single-pass) | | | | | |",
        "| `04_wide_scene_small_sign_4k.png` | Task 10 (`VIS-05.2`) | | | | | |",
        "| `05_control_simple_shapes.png` | Baseline / Task 10 | | | | | |",
        "",
    ]
    (out_dir / "ANSWER_KEY.md").write_text("\n".join(lines), encoding="utf-8")


def main() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    cells = make_code_grid_4k(OUT_DIR / "01_code_grid_4k.png")
    make_dense_receipt_4k(OUT_DIR / "02_dense_receipt_4k.png")
    make_multicolumn_datasheet_4k(OUT_DIR / "03_multicolumn_datasheet_4k.png")
    make_wide_scene_small_sign_4k(OUT_DIR / "04_wide_scene_small_sign_4k.png")
    make_control_simple_shapes(OUT_DIR / "05_control_simple_shapes.png")
    write_answer_key(OUT_DIR, cells)
    print(f"Generated VIS-05.2 test image pack in {OUT_DIR}")


if __name__ == "__main__":
    main()
