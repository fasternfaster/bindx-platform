# Sprint 20: Inspector UI Redesign (App Sessions Drill)

> [⬆ Back to Master Sprint Index](../SPRINTS.md)

*   **Status:** ![](https://img.shields.io/badge/-In%20Progress-dbab09) (opened 2026-10-06; design locked by Lev — docs only; no implementation in this commit)
*   **Target Requirements:** `SPOKE-03.1.2` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-03-1-2), `SPOKE-03.2.6` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2-6), `SPOKE-03.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-1), `SPOKE-03.1.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-1-1), `SPOKE-03.9` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-9)
*   **Effort Estimate:** TBD
*   **Note:** Next **active** sprint after Sprint 8 close. Sprint 19 (HTML/canvas `SPOKE-02.10` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-02-10)) stays **queued future**. Design approved by Lev with tweaks below; implementation not started.

### Design principles (locked)
*   **Drill:** one fixed header + one list per level. No collapse on the top (Apps) panel. No Card-in-Card nesting.
*   Navigation stays Apps → Sessions → Transcript; system Back / `BackHandler` walks the hierarchy (`SPOKE-03.1.2` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-03-1-2) docking).

### Tasks
1.  ![](https://img.shields.io/badge/-Future-6e7681) **Level 1 — App Sessions top panel (`SPOKE-03.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-1), `SPOKE-03.1.2` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-03-1-2)):**
    Rename Inspector top title to **App Sessions** (not "Conversation Inspector"). Full-size panel (not collapsible). Header ⋯ overflow: **Clear all**; **Sort by** latest | alphabetic | # messages | # tokens. Keep current app cards: icon, name, badges for sessions / messages / tokens.
2.  ![](https://img.shields.io/badge/-Future-6e7681) **Level 2 — Sessions drill (`SPOKE-03.1.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-1-1), `SPOKE-03.1.2` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-03-1-2)):**
    Fixed header: ← app name · session count · ⋯ (clear app, etc.). Keep current session card fields: title, **ID**, date, tokens, msg count, etc. — do **not** drop ID / date / tokens. Per-card ⋯: **Copy**, **Delete**, **Pin to top / Unpin** (replace or supplement inline copy/delete as fits; pin is new).
3.  ![](https://img.shields.io/badge/-Future-6e7681) **Level 3 — Transcript drill & chrome docking (`SPOKE-03.1.2` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-03-1-2), `SPOKE-03.2.6` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2-6)):**
    Fixed header: ← session title · msg count · copy · delete · filters drawer button. Only scroll surface = turns `LazyColumn`; ≤1 bubble surface nesting. Filters that do not fit → compact drawer including **Fmt/Raw** (no horizontal chip strip). Fixed dock for turn metrics / delete for the focused turn. Image media row: chevron / Info / copy / download (`SPOKE-03.9` parity).
4.  ![](https://img.shields.io/badge/-Future-6e7681) **Sticky hierarchy + system Back (`SPOKE-03.1.2` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-03-1-2)):**
    Headers stay fixed per level (no hide-on-scroll required for this redesign). Hook Android `BackHandler` so system back navigates Turn Audit → Sessions → App Sessions instead of exiting the dashboard.

### Exit Criteria
*   Apps level shows **App Sessions**, full-size, with Clear all + Sort-by overflow; app cards retain icon/name/session/message/token badges.
*   Sessions level keeps ID, date, tokens, msg count; per-card ⋯ offers Copy, Delete, Pin/Unpin.
*   Transcript level: fixed header + LazyColumn-only scroll; filters (incl. Fmt/Raw) in a compact drawer; fixed dock for focused-turn metrics/delete; media row chrome matches design.
*   No Card-in-Card nesting; one header + one list per drill level.
*   System back walks the Inspector hierarchy without leaving the Manager dashboard.

### Origin
*   Carried from `IN_PROGRESS` / `TODO` docking item (`SPOKE-03.1.2` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-03-1-2), `SPOKE-03.2.6` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2-6)). Lev-approved redesign (2026-10-06) expands Apps/Sessions chrome and transcript docking. Sprint 19 HTML/canvas remains queued.

---

## Document Citations & Reference Traceability

| Citation Key | Source Document | Primary Subject & Scope |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`../IN_PROGRESS.md`](../../IN_PROGRESS.md) | Active Sprint Status |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`../TRACE.md`](../TRACE.md) | Requirement Traceability (`SPOKE-03.1.2`, `SPOKE-03.2.6`) |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`../spec/SPEC_INSPECTOR.md`](../spec/SPEC_INSPECTOR.md) | Inspector UX — App Sessions drill redesign |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`../../TODO.md`](../../TODO.md) | Engineering Task Queue |
