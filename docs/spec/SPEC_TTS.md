# Specification: Neural Speech Synthesis (TTS) & Text Normalization Pipeline (`TTS`)

## Architectural Mission & Linguistic Pipeline Topology

The BindX Text-to-Speech (TTS) pipeline transforms conversational markdown and LLM response streams into natural, artifact-free speech audio while operating completely on-device without internet access[cite: [2](#cite-2), [3](#cite-3)]. 

As multimodal runtimes scale across text, vision, audio, and diffusion, the speech synthesis domain is formally decoupled into this dedicated specification to govern:
1. **Neural Speech Synthesis Runtime ([`TTS-03`](#req-tts-03)):** On-device Piper ONNX inference, warm session management, Lane 2 POSIX pipe streaming, and raw PCM audio production.
2. **Streaming Memory Budget & Scheduling ([`TTS-04`](#req-tts-04)):** Dynamic proportional headroom calculations balancing concurrent LLM token generation with mid-generation sentence synthesis.
3. **Deterministic Engine Invariants ([`TTS-01`](#req-tts-01)):** Hardcoded tokenization safeguards that protect phonological integrity and prevent catastrophic pronunciation bugs.
4. **Contextual Pronunciation User Preferences ([`TTS-02`](#req-tts-02)):** Configurable settings flags that tailor speech output to distinct listener contexts (e.g. casual audio-reader, gaming chat, code auditing, or screen-reader accessibility).
5. **Spoke Playback & Fallback Orchestration ([`VOICE-01`](SPEC_VOICE.md#req-voice-01)):** Inter-sentence prosodic pacing, intra-sentence mixed script segmentation, and hardware AEC full-duplex VoIP barge-in playback.

```
Raw Response Tokens (TEXT_LLM / Markdown)
                    │
                    ▼
┌────────────────────────────────────────────────────────┐
│     TTS Text Normalization & Linguistic Tokenizer      │
├────────────────────────────────────────────────────────┤
│ 1. Structural Identifier Isolation (URL / Path / UUID)  │
│ 2. Unit & Metric Preemption (50mg / 50 mg + plurals)  │
│ 3. Repetitive Elongation Compression (soooo -> so)     │
│ 4. Short-Token Alphanumeric Immunity (3D, 4K, B2B)     │
│ 5. Hex & Hash Protection (#ff00aa, 0x7FFF)             │
│ 6. Phonotactic G2P / Syllable Evaluation (Zelensky)    │
│ 7. Unpronounceable Cluster Fallback (brfxxcc)          │
└───────────────────────────┬────────────────────────────┘
                            │
                            ▼
┌────────────────────────────────────────────────────────┐
│      Contextual Settings & Persona Profile Engine      │
│   (Casual / Social | Developer / Code | Accessibility) │
├────────────────────────────────────────────────────────┤
│ • leetspeak_decoding_mode (smart_verify / verbatim)    │
│ • identifier_casing_behavior (split_and_read / code)   │
│ • all_caps_acronym_strategy (phonetic / spell_unknown) │
│ • hashtag_and_mention_verbosity (strip / announce)     │
│ • masked_profanity_expansion (reconstruct / bleep)     │
│ • emoticon_and_ascii_speech (spoken_desc / literal)    │
│ • numeric_grouping_format (cardinal / paired / digits) │
└───────────────────────────┬────────────────────────────┘
                            │ Spoken Normalized Utterance
                            ▼
┌────────────────────────────────────────────────────────┐
│           G2P & Piper Neural Synthesis Core            │
│       (:inference_worker / libbindx_tts / ONNX)        │
│                                                        │
│ • Subword & Compound Decomposition (EnglishG2P)        │
│ • Prosodic Pause Injection (Commas 150ms, Periods 400ms)│
│ • Warm OrtSession Synthesis -> Raw 16 kHz Mono PCM     │
└───────────────────────────┬────────────────────────────┘
                            │ Lane 2 POSIX Pipe / AudioTrack
                            ▼
┌────────────────────────────────────────────────────────┐
│           Spoke Audio Playback & VoIP Barge-In         │
│   (MODE_IN_COMMUNICATION / Hardware AEC / Silero VAD)  │
└────────────────────────────────────────────────────────┘
```

## TTS-01 Deterministic Engine Invariants & Hardcoded Safeguards
###### req-tts-01
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-01) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Deterministic engine safeguards preventing nonsensical pronunciation bugs; hardcoded into tokenization & preprocessing with zero user toggle.
**Summary:** Out-of-Vocabulary (OOV) Non-Dictionary Token Invariants & Safeguards
Handling non-dictionary tokens (Out-of-Vocabulary / OOV words) requires a clean separation between **deterministic engine safeguards** (which prevent nonsensical pronunciation bugs) and **contextual user preferences** (which depend on whether the listener is an audio-reader user, a gamer, or a programmer debugging code).

These rules protect basic linguistic integrity and prevent catastrophic misinterpretations. They are hardcoded into the platform's tokenization and preprocessing pipeline (`SpeechTextSanitizer` / `EnglishG2P`), with no user toggle.

### Engine Invariants Hierarchy

| Priority | Rule Name | Trigger Condition | Engine Action | Examples |
| :---: | :--- | :--- | :--- | :--- |
| **1** | **Structural Identifier Isolation** | Token matches URL, email, file path, IP, or UUID regex. | Bypass dictionary & leetspeak engines entirely; pass to dedicated technical-token reader. | `foo_bar.png` $\to$ do not read as *"foo bar png"*, preserve technical reading. |
| **2** | **Unit & Metric Preemption** | Number with known unit suffix, glued or spaced (`50mg`, `50 mg`). | Quantity + unit with correct pluralization; never treat unit as leetspeak; disambiguate from alphanumeric coincidences (`TTS-01.4`). | `50mg` / `50 mg` $\to$ *"fifty milligrams"*; `1 km` $\to$ *"one kilometer"*. |
| **3** | **Repetitive Elongation Compression** | 3+ consecutive identical characters. | Strip down to 1 or 2 characters, check dictionary, and retain phonetic length if supported. | `soooo` $\to$ `so`, `hellllllp` $\to$ `help`. |
| **4** | **Short-Token Alphanumeric Immunity** | Mixed alphanumeric string with length $\le$ 3 characters (not on explicit slang whitelist). | Never attempt leetspeak decoding; pass directly to spelled/initialism engine. | `3D`, `4K`, `B2B`, `A1`, `F1` $\to$ read as individual letters and digits. |
| **5** | **Hex & Hash Protection** | Token starts with `#` followed by 3/6/8 hex digits, or prefixed with `0x`. | Bypass letter-substitution heuristics; treat as hexadecimal code. | `#ff00aa`, `0x7FFF` $\to$ read as raw characters/hex. |
| **6** | **G2P Fallback for Alphabetic OOVs** | Pure alphabetic token not in dictionary, but obeys standard phonotactic constraints (vowel-consonant distribution). | Route to Grapheme-to-Phoneme (G2P) neural/heuristic model instead of spelling out. | Proper names (`Zelensky`, `Krylov`, `Finnegan`) $\to$ pronounce phonetically, never spell out. |
| **7** | **Unpronounceable Cluster Fallback** | Pure alphabetic token with invalid phonotactics (e.g., 5+ consecutive consonants with no syllable core). | Force character-by-character spelling. | `brfxxcc`, `strxpt` $\to$ read individual letters. |
| **8** | **Currency vs Math Delimiter** | Currency symbol before a number, after matched-pair math delimiters are excluded. | Speak as currency amount; matched `$...$` / `$$...$$` LaTeX spans are ignored for currency. | `$5` $\to$ *"five dollars"*; `$x^2$` is math, not money. |

### Detailed Invariant Specifications

### TTS-01.1 Structural Identifier Isolation
###### req-tts-01-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-01-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Bypass dictionary & leetspeak engines for URLs, emails, file paths, IPs, UUIDs; route to technical token reader.
*   **Structural Identifier Isolation ([`TTS-01.1`](#req-tts-01-1)):** Tokens matching regular expressions for internet URLs (`https?://\S+`), email addresses (`[\w.-]+@[\w.-]+\.\w+`), POSIX/Windows file paths (`(/[a-zA-Z0-9._-]+)+` or `[A-Za-z]:\\[\w\\]+`), IPv4/IPv6 addresses, or UUIDs (`[0-9a-fA-F-]{36}`) are quarantined before semantic dictionary lookup. They bypass leetspeak decoders and are routed to a dedicated technical token tokenizer that enunciates technical structures cleanly (e.g. `foo_bar.png` is preserved for technical reading rather than collapsed into *"foo bar png"*).

### TTS-01.2 Unit & Metric Preemption
###### req-tts-01-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-01-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Glued or spaced number+unit with correct pluralization; disambiguate from alphanumeric coincidences (`TTS-01.4`). TTS humanization 2026-10-06. Verified 2026-11-03.
*   **Unit & Metric Preemption ([`TTS-01.2`](#req-tts-01-2)):** When a number is followed by a standardized scientific, SI, or computing unit suffix, with or without intervening whitespace (`50mg`, `50 mg`, `10km`, `10 km`), the tokenizer binds quantity + unit and expands to spoken form with correct singular/plural (`1 mg` $\to$ *"one milligram"*, `50mg` $\to$ *"fifty milligrams"*). Known unit suffixes include at least: `mm`, `cm`, `m`, `km`, `mg`, `g`, `kg`, `oz`, `lb`, `mph`, `kmh`, `ms`, `s`, `min`, `h`, `hz`, `khz`, `mhz`, `ghz`, `b`, `kb`, `mb`, `gb`, `tb`, `v`, `w`, `a`. Unit suffixes must never undergo leetspeak letter substitution. Disambiguate true quantities from alphanumeric coincidences (e.g. short mixed tokens like `3D` / `B2B` remain under [`TTS-01.4`](#req-tts-01-4) immunity rather than unit expansion). Prefer structured unit lexicons and regex binding over broad heuristics.

### TTS-01.3 Repetitive Elongation Compression
###### req-tts-01-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-01-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Strip 3+ identical consecutive characters down to 1-2 characters, check dictionary, retain phonetic length.
*   **Repetitive Elongation Compression ([`TTS-01.3`](#req-tts-01-3)):** Tokens containing 3 or more consecutive identical characters (`[a-zA-Z]\1{2,}`) represent emotional or informal character elongations. The preprocessor strips the repeated characters down to 1 or 2 characters and queries the root lexicon. If a valid word is identified (`soooo` $\to$ `so`, `hellllllp` $\to$ `help`, `coooool` $\to$ `cool`), the token is pronounced as the root word while retaining natural prosodic elongation if supported by the G2P phoneme duration model.

### TTS-01.4 Short-Token Alphanumeric Immunity
###### req-tts-01-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-01-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Mixed alphanumeric strings $\le 3$ characters (`3D`, `4K`, `B2B`) bypass leetspeak and route to spelled/initialism engine.
*   **Short-Token Alphanumeric Immunity ([`TTS-01.4`](#req-tts-01-4)):** Mixed alphanumeric strings of length $\le 3$ characters that are not present on an explicit slang dictionary whitelist are strictly immune to leetspeak expansion. Tokens such as `3D`, `4K`, `B2B`, `A1`, `F1`, `M1` must never be coerced into pseudo-words and are routed directly to the initialism/spelled engine as individual digits and characters.

### TTS-01.5 Hex & Hash Protection
###### req-tts-01-5
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-01-5) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Tokens starting with `#` + 3/6/8 hex digits or `0x` bypass letter substitution and read as raw characters/hex.
**Summary:** Hex & Hash Token Protection
*   **Hex & Hash Protection ([`TTS-01.5`](#req-tts-01-5)):** Tokens prefixed with `#` and containing 3, 6, or 8 hexadecimal digits (color hex codes like `#ff00aa`), or tokens prefixed with `0x` followed by hex digits (memory addresses like `0x7FFF`), bypass all leetspeak and natural language heuristics. They are identified as hexadecimal codes and spoken as individual characters or hex numbers.

### TTS-01.6 Phonotactic G2P Fallback for Alphabetic OOVs
###### req-tts-01-6
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-01-6) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Pure alphabetic OOV obeying phonotactic constraints (proper names) routed to G2P model instead of spelling out.
*   **Phonotactic G2P Fallback for Alphabetic OOVs ([`TTS-01.6`](#req-tts-01-6)):** When a pure alphabetic word is missing from the pronunciation dictionary (Out-of-Vocabulary), the tokenizer inspects its phonotactic structure. If the token possesses a valid vowel-to-consonant ratio and standard sonority sequencing (consonant onsets, syllable nucleus, consonant codas), the token is classified as an unfamiliar legitimate word or proper noun (e.g., `Zelensky`, `Krylov`, `Finnegan`). The engine routes the token to the G2P neural/heuristic prediction model, ensuring natural phonetic pronunciation without awkward letter-by-letter spelling.

### TTS-01.7 Unpronounceable Cluster Fallback Spell-Out
###### req-tts-01-7
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-01-7) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Pure alphabetic token with invalid phonotactics (5+ consecutive consonants) forced to character-by-character spelling.
*   **Unpronounceable Cluster Fallback Spell-Out ([`TTS-01.7`](#req-tts-01-7)):** Pure alphabetic tokens that violate basic phonotactic constraints (e.g. 5+ consecutive consonants with zero syllable core, such as `brfxxcc`, `strxpt`, `czrkqw`) cannot be resolved phonetically. The engine automatically forces character-by-character spelling, preventing garbled neural synthesizer chirps or unhandled exceptions.

### TTS-01.8 Currency Symbol Expansion vs Math Delimiters
###### req-tts-01-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-01-8) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `$5` -> "five dollars"; matched `$...$` / `$$...$$` ignored; same pattern for `€`/`£`/`¥`. 2026-10-06. Verified 2026-11-03.
*   **Currency Symbol Expansion vs Math Delimiters ([`TTS-01.8`](#req-tts-01-8)):** Currency prefixes before a numeric amount expand to spoken money (e.g. `$5` $\to$ *"five dollars"*, `$5.50` $\to$ *"five dollars and fifty cents"* as applicable). Because `$` is also a common LaTeX delimiter, the preprocessor must first identify matched math spans (`$...$`, `$$...$$`, and peer delimiters already covered by Spoke math parsing) and exclude those `$` characters from currency expansion. An unmatched `$` that is followed by a number is treated as currency. Apply the same matched-span-vs-amount pattern to other common money symbols (at least `€`, `£`, `¥`) where they likewise collide with notation or need amount expansion. Prefer deterministic regex / span matching over heuristics.

---

## TTS-02 Configurable Pronunciation Rules & User Settings Flags
###### req-tts-02
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-tts-02) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Configurable user preference settings flags and preset profiles (Casual/Social, Developer/Code, Screen Reader/Accessibility).
**Summary:** Contextual Pronunciation User Preferences & Presets
Different listening contexts require different handling. These rules are exposed as user preferences or preset profiles (e.g., *Casual Audio*, *Screen Reader / Accessibility*, *Developer / Technical*) in the Spoke and Manager runtime settings.

### Configurable Parameters

### TTS-02.1 Leetspeak Decoding Mode
###### req-tts-02-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-02-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `leetspeak_decoding_mode`: `smart_verify` (default), `aggressive`, `verbatim_spell`. Verified 2026-11-03.
**Summary:** Leetspeak Decoding Mode Settings Flag
Controls how the engine interprets alphanumeric substitutions within words (e.g. `n00b`, `1337`, `h4ck3r`):
*   **`"smart_verify"` (Recommended Default):** Substitutes numbers for letters (`0` $\to$ `o`, `3` $\to$ `e`, `7` $\to$ `t`), but *only* pronounces as a word if the resulting string matches a validated dictionary word. Otherwise, falls back to spelling.
*   **`"aggressive"`:** Applies phonotactic G2P to decoded strings even if they aren't standard dictionary words (useful for gaming chat and online slang).
*   **`"verbatim_spell"`:** Disables leetspeak mapping entirely and spells mixed strings as individual characters.

### TTS-02.2 Identifier Casing Behavior
###### req-tts-02-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-02-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `identifier_casing_behavior`: `split_and_read`, `verbatim_code` for camelCase and snake_case.
**Summary:** Identifier Casing Spoken Behavior Flag
Controls the vocalization of programming identifiers formatted in `camelCase`, `PascalCase`, `snake_case`, and `kebab-case`:
*   **`"split_and_read"`:** Splits `getUserProfile` or `get_user_profile` into *"get user profile"*. Ideal for casual readability, prose listening, and general documentation.
*   **`"verbatim_code"`:** Pronounces tokens as *"camelCase get user profile"* or explicitly reads *"get underscore user underscore profile"*. Essential for code auditing, programming, and technical debugging.

### TTS-02.3 All-Caps Acronym Strategy
###### req-tts-02-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-02-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `all_caps_acronym_strategy`: `pronounce_phonetic_fallback`, `always_spell_unknown`.
**Summary:** All-Caps Acronym Pronunciation Strategy Flag
Controls whether capitalized acronyms are pronounced phonetically or spelled out letter-by-letter:
*   **`"pronounce_phonetic_fallback"`:** If an unknown acronym contains valid syllable structures (e.g., `FOMO`, `BOGO`, `DOD`), pronounce it as a single word; spell out unpronounceable ones (`FBI`, `HTML`).
*   **`"always_spell_unknown"`:** Pronounce only whitelisted acronyms (e.g., `NASA`, `NATO`); spell out any acronym not explicitly present in the dictionary.

### TTS-02.4 Hashtag & Mention Verbosity
###### req-tts-02-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-02-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `hashtag_and_mention_verbosity`: `strip_symbols`, `announce_symbols`, `ignore_entirely`.
**Summary:** Hashtag and Mention Verbosity Flag
Controls the reading of social and chat symbols (`#tag`, `@user`):
*   **`"strip_symbols"`:** Reads `#ThrowbackThursday` as *"Throwback Thursday"*, dropping the `#` or `@` symbol.
*   **`"announce_symbols"`:** Reads *"hashtag Throwback Thursday"*, *"at user JohnDoe"*.
*   **`"ignore_entirely"`:** Skips hashtag blocks at the end of social posts.

### TTS-02.5 Masked Profanity Expansion
###### req-tts-02-5
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-02-5) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `masked_profanity_expansion`: `reconstruct`, `literal_spelling`, `bleep` / `mute`.
**Summary:** Masked Profanity Expansion Flag
Controls how censored and masked words are read:
*   **`"reconstruct"`:** Detects masked swear words (`f**k`, `sh*t`, `b!tch`) and reads the underlying word naturally.
*   **`"literal_spelling"`:** Reads the characters verbatim: *"f-asterisk-asterisk-k"*.
*   **`"bleep"` / `"mute"`:** Replaces token with a synthetic audio beep tone or drops audio output for that duration.

### TTS-02.6 Emoticon & ASCII Speech
###### req-tts-02-6
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-02-6) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `emoticon_and_ascii_speech`: `spoken_description`, `ignore`, `literal_character`.
**Summary:** Emoticon and ASCII Speech Flag
Controls the interpretation of textual emoticons and ASCII art:
*   **`"spoken_description"`:** Translates `:)`, `XD`, and `¯\_(ツ)_/¯` into spoken descriptions (*"smiling face"*, *"laughing"*, *"shrug"*).
*   **`"ignore"`:** Strips emoticons completely to prevent speech clutter.
*   **`"literal_character"`:** Reads *"colon close parenthesis"* (standard screen-reader default).

### TTS-02.7 Numeric Grouping Format
###### req-tts-02-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-02-7) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `numeric_grouping_format`: `cardinal`, `paired_digits` / `year`, `individual_digits`.
**Summary:** Numeric Grouping Spoken Format Flag
Controls the verbalization format for multi-digit numbers:
*   **`"cardinal"`:** Reads `2024` as *"two thousand twenty-four"*.
*   **`"paired_digits"` / `"year"`:** Reads as *"twenty twenty-four"*.
*   **`"individual_digits"`:** Reads as *"two zero two four"* (best for PINs, part numbers, and serial codes).

### TTS-02.8 Spoken Persona Presets Matrix
###### req-tts-02-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-02-8) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Preset profiles bundling settings flags for Casual/Social, Developer/Code, and Accessibility (Screen Reader).
To simplify user configuration, the platform groups individual flags into 3 canonical preset profiles:

| Setting Flag | Profile: Casual / Social | Profile: Developer / Code | Profile: Accessibility (Screen Reader) |
| :--- | :--- | :--- | :--- |
| `leetspeak_decoding_mode` | `smart_verify` | `verbatim_spell` | `verbatim_spell` |
| `identifier_casing_behavior` | `split_and_read` | `verbatim_code` | `verbatim_code` |
| `all_caps_acronym_strategy` | `pronounce_phonetic_fallback` | `always_spell_unknown` | `always_spell_unknown` |
| `hashtag_and_mention_verbosity` | `strip_symbols` | `announce_symbols` | `announce_symbols` |
| `masked_profanity_expansion` | `reconstruct` | `literal_spelling` | `literal_spelling` |
| `emoticon_and_ascii_speech` | `spoken_description` | `ignore` | `literal_character` |
| `numeric_grouping_format` | `cardinal` | `individual_digits` | `cardinal` |

### TTS-02.9 Rule Application Mode & Per-Class Enablement
###### req-tts-02-9
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-02-9) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Rule logic stays fixed and non-editable; only which classes run is selectable. `raw` is the default in measurement mode; it becomes the engine default for a model only once that model has a scorecard.
**Summary:** Rule Application Mode & Per-Class Enablement
*   **Rule Application Mode (`TTS-02.9`):** A speech pipeline runs in one of two modes:
    *   **`raw`:** the input string is handed to the engine untouched.
    *   **rule mode:** a selected subset of the [`TTS-01`](#req-tts-01), [`TTS-02`](#req-tts-02), and [`TTS-03.7`](#req-tts-03-7) classes is applied before handoff. The rule logic for each class is fixed; the mode decides only which classes are active.
*   **Resolution order (`AST-06.1`):** Engine Default (`raw`) → Model Default (per-class recommendations from the [`TTS-07`](#req-tts-07) benchmark, advisory and auto-applied when no user selection exists) → App Request → User Hub Override, where a locked selection keeps final say.
*   **Default rule set:** an engine without a scorecard keeps the full rule set, so current behaviour is unchanged. For a model with a scorecard, `raw` is the engine default and only its `rule_required` classes are auto-applied through the [`AST-02.2`](SPEC_AST.md#req-ast-02-2) recommendation field.
*   **Selection surface:** the Model Tuning sheet ([`ENG-16.3`](SPEC_ENG.md#req-eng-16-3)) exposes the rule list as per-class checkboxes grouped by class block. [`TTS-02.8`](#req-tts-02-8) stays the grouped shorthand for whole flag sets; measurement results do not rewrite that matrix.

---

## TTS-03 Neural Speech Synthesis Core Runtime
###### req-tts-03
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-03) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Production offline TTS[cite: [6](../TRACE.md#cite-6), [10](../TRACE.md#cite-10)]
**Cites:** [cite: [6](../TRACE.md#cite-6), [7](../TRACE.md#cite-7), [10](../TRACE.md#cite-10)]
**Summary:** Piper Neural Speech Synthesis
Offline neural speech synthesis in BindX operates as a pure transform engine ($\text{Text in} \rightarrow \text{PCM out}$) utilizing Piper ONNX models:

### TTS-03.1 Production Offline Synthesis
###### req-tts-03-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-03-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Real-time factor < 0.15 on ARM CPU
**Summary:** Production Offline Synthesis via OnnxRuntime & G2P
*   **Production Offline Synthesis ([`TTS-03.1`](#req-tts-03-1)):** Offline speech synthesis via `PiperTtsEngine` utilizing OnnxRuntime and raw G2P prosody. Operating as a pure neural transform engine ($\text{Text in} \rightarrow \text{PCM out}$), it streams synthesized raw 16 kHz PCM directly to the Lane 2 POSIX pipe. It contains zero Android audio APIs (`AudioTrack`, `AudioManager`). Automated regression tests (`TC-ENG-006`) execute in headless JVM / CI environments without hardware audio mocks. The engine runs in `:inference_worker` ([`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7)). That process split was phone-checked on SM-S938U on 2026-10-02.

### TTS-03.2 Warm `OrtSession` Residency Across Sentence Chunks
###### req-tts-03-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-03-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng), [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Eliminates ~1s inter-chunk pauses / Dynamic proportional headroom governor (Sprint 7 Step 7.7) preserves warm LLM+diffusion residency when candidate footprint fits permissible headroom.
*   **Warm `OrtSession` Residency Across Sentence Chunks ([`TTS-03.2`](#req-tts-03-2)):** Retains warm `OrtSession` state across consecutive sentence chunks of the same voice. Eliminates the ~1000ms model reload delay between sequential sentences, enabling smooth, streaming voice output without stutter.
*   **Audit Audio Hints ([`INSP-05.3`](SPEC_INSPECTOR.md#req-insp-05-3)):** Saves audit audio under `tts_audio/`. Audio file URIs and byte counts are stored as structured columns on the Room `InferenceAuditLog` entity (`audioUri`, `audioBytes`) rather than parsed from bracketed text strings in the conversational response transcript.

*   **Voice Opened by a Load ([`IPC-01.10`](SPEC_IPC.md#req-ipc-01-10)):** A speech-out load opens the named voice and holds its warm session, so the first spoken sentence of a conversation does not pay the voice load. Where a speaking GGUF must utter something to build its speech graph, the phrase is the runtime's own rather than the caller's, and the audio it produces is not retained.
*   **Dual-Stream Speech-Out Beside Text Generation ([`IPC-01.7`](SPEC_IPC.md#req-ipc-01-7)):** Measured on SM8750 (`LFM3-Audio-2B-Q4_K_M`, CPU KleidiAI + HTP depthformer, `4+4` threads, 2026-11-21): `speech_out` (`n_ctx=512`: `11.6 MiB` KV + `271.0 MiB` compute) runs concurrently with `chat` (`n_ctx=8192`: `176.6 MiB` KV + `286.0 MiB` compute; `VmHWM = 3.01 GiB`) with `0.0 ms` lock wait (down from `3,725 ms` before the lock split), `94` frames to `eos=1`, and `chat` token intervals of `63.28 ms` avg / `127.15 ms` max across `134` overlapping tokens (vs. `40.87 ms` solo avg and `8,190 ms` max stall before the lock split).

**Summary:** Restore RAM-Aware Modality Co-Residency

### TTS-03.4 Multi-Language Neural TTS & Script Model/Dictionary Support
###### req-tts-03-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-03-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Modular multi-language offline synthesis. Russian VITS planned via Sherpa-ONNX in EPIC_SPEECH_TEXT.md; non-Russian/non-Latin currently routes to platform TTS.
*   **Multi-Language Neural TTS & Script Model/Dictionary Support ([`TTS-03.4`](#req-tts-03-4)):** Extends on-device neural speech synthesis beyond English by supporting modular multi-language G2P dictionaries and language-specific Piper models/phoneme maps (e.g., Russian Cyrillic, CJK, Arabic). Enables dynamic dictionary switching or multi-model runtime dispatching so non-Latin scripts synthesize through local neural ONNX models without degrading to platform `TextToSpeech` fallback.
*   **Permission revoke / re-ask ([`SEC-07`](SPEC_SEC.md#req-sec-07)):** Switching from platform TTS onto a BindX Piper voice uses the SDK ask-again / had-granted-then-revoked path; apps degrade via the regular SDK callback only. See [`SPEC_SEC.md`](SPEC_SEC.md#req-sec-07).

### TTS-03.5 Markdown Table Text Speech Synthesis Support
###### req-tts-03-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-03-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng), [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Preserves text in table rows by stripping delimiter lines and converting pipe separators to prosody pauses. Phone verified (2026-10-05). / Preserves text in table rows; strips delimiters and joins cells with commas and period row endings. Phone verified (2026-10-05).
*   **Markdown Table Text Speech Synthesis Support ([`TTS-03.5`](#req-tts-03-5)):** Preserves text within markdown table rows during speech synthesis preprocessing. Replaces pipe delimiters with prosodic pause separators (commas and sentence periods) rather than discarding the table lines, preventing tabular information from being silently omitted.

*   **Markdown Table Row-by-Row Speech Formatting ([`TTS-03.5`](#req-tts-03-5)):** Preserves textual contents inside markdown tables during speech synthesis (`Option A`). Separator rows (`|---|---|`) and structural pipe characters are stripped, while cell contents within header and data rows are joined with natural comma prosody and terminated by period boundaries, reading table data row-by-row without losing tabular information.

### TTS-03.6 Alphanumeric Acronym & IP Address Normalization
###### req-tts-03-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-03-6) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng), [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Phone 2026-10-08: `192.168.1.1` spoken as "one nine two point one six eight point one point one." No comma between octets. / Phone 2026-10-08: `(555) 123-4567` and `192.168.1.1` both matched. Address is "one nine two point one six eight point one point one."
*   **Alphanumeric Acronym & IP Address Normalization ([`TTS-03.6`](#req-tts-03-6)):** Extends `EnglishG2P` acronym evaluation to recognize alphanumeric tokens (e.g. `IPv4`, `IPv6`, `MP3`, `4K`, `3D`) and spell them letter-by-letter without hardcoded dictionary entries. Speaks each IPv4 octet digit-by-digit and separates octets with the word "point" and no comma (`192.168.1.1` → "one nine two point one six eight point one point one.").

*   **Alphanumeric Acronym & IP Address Speech Normalization ([`TTS-03.6`](#req-tts-03-6)):** Generalizes acronym detection to treat mixed alphanumeric tokens (e.g. `IPv4`, `IPv6`, `MP3`, `4K`, `3D`) as acronyms with letter-by-letter and digit pronunciation without hardcoded dictionaries. Normalizes IPv4 address octets digit-by-digit with the word "point" and no comma between octets (e.g., `"one nine two point one six eight point one point one."`).

### TTS-03.7 Piper Verbalization Classes
###### req-tts-03-7
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-03-7) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Remaining NeMo / WeTextProcessing classes, adapted for Piper. Cardinals, decimals, scientific notation, percent, phone groups, and the IPv4 point line stay. No Python WFST runtime on device.
*   **Piper Verbalization Classes ([`TTS-03.7`](#req-tts-03-7)):** Extend `EnglishG2P` and `SpeechTextSanitizer` to the remaining NeMo / WeTextProcessing written-to-spoken classes: ordinal, date, time, fraction, range, roman, and the telephone, money, measure, and electronic forms not already spoken. Keep the classes already spoken: cardinals, decimals, scientific notation, percent, the current phone groups, and the IPv4 "point" line in [`TTS-03.6`](#req-tts-03-6). Adapt every new class to Piper. A long run of digit words takes a comma. Operators are spaced words (`minus`, `plus`, `times`). Raw `=`, `[`, `]`, `{`, `}`, `<`, and `>` are removed after they are translated. Do not embed the Python WFST runtimes. [`TTS-02.7`](#req-tts-02-7) stays the future user preference for grouping format.
*Piper sidecar requirement moved to [`SPEC_AST.md`](SPEC_AST.md) §2.2 ([`AST-02.2.1`](SPEC_AST.md#req-ast-02-2-1)).*

### TTS-03.8 Expanded Thinking Bubble Speech Synthesis Inclusion
###### req-tts-03-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-03-8) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Synthesizes thinking process before answer when manual speak is triggered on expanded thinking bubble. Phone verified (2026-10-04); note: pacing between sentences needs pause. 2026-10-09: a finished thinking block collapses to the faint chevron row, stays open while thinking runs, and a tap expands it. Read-aloud includes thinking only while that block is expanded. A leading Thinking Process line is hidden when the header already says that. JVM: `ThinkingDisclosureTest`. The collapse is not phone-checked.
*   **Expanded Thinking Bubble Speech Synthesis Inclusion ([`TTS-03.8`](#req-tts-03-8)):** The speaker and restart controls show on a reply bubble that already has speakable answer text, including while that reply is still generating. Copy, branch, and retry stay hidden until the turn finishes. A tap while that reply is still generating speaks the answer so far and each new sentence until the turn finishes. A tap on a finished reply speaks that reply. A text model whose catalog row carries TTS (LFM3-Audio, LFM3-Omni) is a speech-out choice, linked into the text card when it is the text engine, or selected on its own. While text and speech both run on that loaded model, speech uses a second llama context on the same weights and the two calls take turns at a sentence boundary. The chat KV is not cleared. When triggering manual speech synthesis via the chat message "Read aloud" speaker button, if the thinking bubble is expanded, sanitized thinking reasoning is synthesized and played before the assistant answer. After thinking finishes and the answer starts, that block collapses to the same faint chevron row as "Context compressed". It stays open while thinking is still running. A tap expands it, and collapsing it returns to that faint row. A leading "Thinking Process" line is hidden in the thinking body, and in the answer, when that header already says it.  **Auto-speak:** TTS Options & Rules has an Auto-Speak Output choice per voice: Off, Answer Only, or Thinking + Answer. Sentences are spoken as they stream, the thinking tail is spoken before the first answer sentence, and regenerate and edit-and-branch follow the same rule. **Mixed audio (LFM3-Audio, LFM3-Omni):** when Speech Out is linked to the text model, a Mixed Audio switch in the same dialog lets the model speak while it writes, so no separate TTS model is needed. Thinking stays text-only: mixed mode opens after `</think>` and the answer is spoken. The daemon streams the PCM to Spoke next to the text.Read-aloud includes thinking only while the block is expanded.

---

## TTS-04 Mid-Generation Streaming TTS Memory Budget Policy
###### req-tts-04
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-04) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Dynamic proportional headroom governor (`TargetHeadroom = max(TotalMem * 0.20, 600 MB)`): permits 2B–3B models to stream speech concurrently on capable devices.
**Summary:** Mid-Gen Streaming TTS Budget (`OVERLAP`/`SERIAL`/`DEGRADED`)
```
LLM tokens (hub TEXT_LLM)
        │
        ▼
InferenceCoordinator          ◄── UI keeps raw markdown in the node
        │ visible deltas
        ▼
StreamingSentenceBuffer       ◄── sentence segmentation lives on the spoke
        │ completed sentences
        ▼
StreamingTtsBudget.decide()   ◄── OVERLAP | SERIAL | DEGRADED
        │
        ├─ SERIAL / DEGRADED ──► wait for onComplete ──► AudioAssistant.speak(full)
        └─ OVERLAP ──► enqueue each sentence while TEXT_LLM still runs
                              │
                              ▼
                    AudioAssistant (single-flight + play queue)
                              │ sanitizeForSpeech (synth path only)
                              ▼
                    Hub Modality.TTS  (Piper)  ──► WAV ──► MediaPlayer
```

> **Diagram Alt-Text:**  
> Mid-generation streaming TTS architecture. LLM tokens stream to spoke sentence buffer, which evaluates memory budget. If budget permits (OVERLAP), completed sentences stream to Piper TTS while LLM continues generating. Under memory pressure (SERIAL/DEGRADED), TTS waits for full response completion.

### Budget Inputs & Headroom Thresholds

In the target architecture, budget decisions evaluate dynamic headroom against secondary synthesis requirements rather than rigid byte caps on primary models:

| Budget Parameter | Formula / Target Value | Meaning |
| :--- | :--- | :--- |
| `TargetHeadroom` | $\max(\text{TotalMem} \times 0.20, \; 600\text{ MB})$ | Dynamic safety buffer reserved for Android OS and background services. |
| `PermissibleFootprint` | $\text{AvailMem} - \text{TargetHeadroom}$ | Maximum allowable RAM for co-resident secondary inference pipelines. |
| `PIPER_FOOTPRINT_BYTES` | **80 MB** | Coexistence cost for Piper ONNX weights + runtime workspace buffers. |

### Decision Rules (Target Architecture)

1.  Override file / pref wins (`overlap` | `serial` | `degraded`).
2.  `lowMemory == true` -> **SERIAL** (logs low memory state).
3.  `availMem < TargetHeadroom` -> **DEGRADED** (sequential TTS, platform fallback on OOM).
4.  `PermissibleFootprint >= PIPER_FOOTPRINT_BYTES` -> **OVERLAP** (permits 2B–3B models to stream speech concurrently on 12–16 GB flagships whenever headroom is verified).
5.  Else -> **SERIAL** (safely serialized execution on RAM-constrained devices).

### Warm OrtSession & Prefetch Rules

1.  Keep Piper `OrtSession` warm across multi-chunk playback of the same voice.
2.  Prefetch: Synthesize chunk $N+1$ via background worker while chunk $N$ is playing in `MediaPlayer`.
3.  Unload Piper only: before a new LLM `loadModel`, on 60s idle timeout, on explicit cancellation, on OOM, or when the voice model ID changes.

### Spoke Override File

Force overlap mode for testing via ADB:
```bash
adb shell "mkdir -p /sdcard/Android/data/org.bindx.chat/files"
adb shell "echo overlap > /sdcard/Android/data/org.bindx.chat/files/tts_stream_mode"
# Options: auto | overlap | serial | degraded
```

### G2P Pause Timing (Intra-WAV)

`EnglishG2P` maps punctuation to prosody pad tokens: commas insert ~150-300ms pauses, periods insert ~400-600ms pauses. Inter-sentence dead air must not come from model reload.

---

## TTS-05 Standalone Text-to-Speech Normalization Library Architecture
###### req-tts-05
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-05) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** Unit / JVM
**Notes:** Evaluates extracting BindX offline speech sanitization, math/number expansion, and G2P preparation into a standalone open-source Android library.
**Summary:** Standalone Android Text Normalization Library Architecture
Evaluates modularizing BindX's comprehensive offline speech sanitization and linguistic normalization engine into an independent open-source Android/Kotlin library or standalone repository (`bindx-textnorm`):
*   **Android Ecosystem Gap:** Currently, zero lightweight, offline, pure-Kotlin/Java text normalization libraries exist for the Android ecosystem; existing solutions (e.g., NVIDIA NeMo text normalization, WeTextProcessing) require heavy Python runtimes, C++ FST compilers, or server dependencies.
*   **Decoupled Architecture:** Isolates `SpeechTextSanitizer`, `EnglishG2P`, number/currency/decimal expansion, scientific notation with positive/negative exponents, ASCII/LaTeX math symbol conversion, alphanumeric acronym spelling, IPv4/IPv6 address normalization, Markdown table row-by-row linearization, and mixed-script language segmentation from BindX IPC and UI dependencies.
*   **Clean API Surface:** Exposes zero-dependency Kotlin multiplatform / Android library interfaces (`TextNormalizer.normalize(text: String, config: NormalizationConfig): NormalizedSpeech`) suitable for standalone integration by third-party speech, accessibility, and voice assistant applications.

---

## TTS-06 Flow-Matching Neural Speech Synthesis (Phonon Class)
###### req-tts-06
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-06) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Second speech engine family beside Piper; perf target is fixed by the emulator spike, not asserted here.
**Summary:** Flow-Matching Neural Speech Synthesis
A flow-matching / autoregressive-predictor engine (Phonon, Pocket-TTS class) runs as a second offline transform engine beside Piper under the same process and lane contracts ($\text{Text in} \rightarrow \text{PCM out}$):
*   The engine is text-token driven (BPE or phoneme-token input); it inherits the [`TTS-01`](#req-tts-01), [`TTS-02`](#req-tts-02), and [`TTS-03.7`](#req-tts-03-7) text invariants at the text layer. Model-owned behaviour (G2P routing, prosody pad timing) is not asserted for a phoneme-free engine; `bleep` and `mute` are expressed at the playback layer.
*   Each engine declares its own sample rate and sample format through its sidecar; the platform 16 kHz reference is a playback-layer normalization target, not an engine constant.

### TTS-06.1 Multi-Graph Model Pack & Export Contract
###### req-tts-06-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-06-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Graph split follows the sherpa-style layout: `text_conditioner`, `lm_main`, `lm_flow`, `encoder`, `decoder`.
**Summary:** Multi-Graph Model Pack & Export Contract
*   **Multi-Graph Model Pack (`TTS-06.1`):** The model pack is described by the canonical `bindx.json` + `entry_points` contract ([`AST-01.5.1`](SPEC_AST.md#req-ast-01-5-1) through [`AST-01.5.3`](SPEC_AST.md#req-ast-01-5-3)) with one entry point per graph, plus the `vocab.json` and `token_scores.json` sidecars. The sampler loop runs in Kotlin over the single shared `libonnxruntime`, on the existing `OnnxEngine` path, so the engine stays headless in `:inference_worker` ([`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7)).

### TTS-06.2 State Residency Across Sentence Chunks
###### req-tts-06-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-06-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng), [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Flow-matching equivalent of warm `OrtSession` residency.
**Summary:** State Residency Across Sentence Chunks
*   **State Residency (`TTS-06.2`):** Predictor cache state and flow state stay warm across streamed sentence chunks, mirroring [`TTS-03.2`](#req-tts-03-2). No per-chunk reinitialization, and no inter-chunk pause caused by graph reload.

### TTS-06.3 Voice & Prompt Asset Contract
###### req-tts-06-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-06-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Apache 2.0 assets only (`phonon-31m-en`); CC BY-NC variants are excluded from the product.
**Summary:** Voice & Prompt Asset Contract
*   **Voice & Prompt Asset (`TTS-06.3`):** Each voice asset carries its own sidecar entry in the [`AST-02.2`](SPEC_AST.md#req-ast-02-2) matrix as a per-engine row, declaring sample rate, format, tokenizer vocabulary, and any speaker or reference-prompt requirement.

### TTS-06.4 Per-Engine Backend & Perf Target
###### req-tts-06-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-06-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng), [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Phonon 31M/40M Euler loop running in-worker on ARM CPU; 24 kHz continuous streaming. Phone verified on Galaxy S25.
**Summary:** Per-Engine Backend & Perf Target
*   **Per-Engine Backend & Perf Target (`TTS-06.4`):** Each engine family carries its own real-time factor target and its own footprint constant in the memory governor. The Piper target and `PIPER_FOOTPRINT_BYTES` are unchanged; a flow-matching family is admitted through `PermissibleFootprint` on its own constant, and must keep the [`TTS-04`](#req-tts-04) `DEGRADED` path reachable, which requires a CPU fallback.

---

## TTS-07 Speech Engine Linguistic Class Stress Benchmark
###### req-tts-07
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-07) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng), [`TC-ENG-013`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Measurement contract only — it records what an engine handles from raw text per linguistic class and asserts no speech behaviour of its own. The result decides whether a rule class is enabled per engine through [`TTS-02.9`](#req-tts-02-9).
**Summary:** Speech Engine Linguistic Class Stress Benchmark
*   **Measurement Contract (`TTS-07`):** Each engine is scored against a fixed golden class corpus in `raw` mode, so a class is credited to the model before any rule is credited or blamed. A scorecard cell `(engine, class)` resolves to `raw_ok`, `rule_required`, or `n_a`. The corpus is identical across engines, so cells stay comparable.

### TTS-07.1 Golden Class Corpus & Fixture Schema
###### req-tts-07-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-07-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** One JSON file per class block under the `:bindx-service` test resources (`src/test/resources/tts_stress/`).
**Summary:** Golden Class Corpus & Fixture Schema
*   **Fixture Schema (`TTS-07.1`):** one row per case, fields `id`, `class`, `input`, `rule`, `expected`, `profile`, `applies_to`, `listen_for`. `expected` is the single canonical reading; there is no second expectation field. `rule` names the rule class a row would need when its cell resolves to `rule_required`, and is `null` for raw-only rows.
*   **Determinism pins:** `profile` names one [`TTS-02.8`](#req-tts-02-8) profile on any row whose output depends on a preference flag, so a score does not drift with user settings. Homograph and abbreviation rows carry enough surrounding context in `input` to fix the reading; the harness does not guess word class.

### TTS-07.2 Canonical Normalization & Deterministic Scoring Layer
###### req-tts-07-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-07-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng), [`TC-ENG-013`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** One normalizer, applied at comparison time, so a row needs only one expectation.
**Summary:** Canonical Normalization & Deterministic Scoring Layer
*   **Shared Normalizer (`TTS-07.2`):** Unicode NFC, case folding, hyphenation, punctuation, and number-spelling tolerance. Both the text-layer output and the ASR transcript are normalized before comparison, so *"twenty-five"* and *"twenty five"* count as the same reading. Normalization semantics live here, not in the fixture rows.
*   **Two CI layers:** a golden text-layer diff for `applies_to: text-layer` rows, and an ASR round-trip word-error rate per class over the engine's PCM output through an offline STT engine. Both run headless in `:inference_worker` under the [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng) rules, with no Android audio APIs.

### TTS-07.3 Applicability Rules & Scorecard Cells
###### req-tts-07-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-07-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-013`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** A row that a phoneme-free engine cannot honour records `n_a`; it never fails the run.
**Summary:** Applicability Rules & Scorecard Cells
*   **Applicability (`TTS-07.3`):** `applies_to` is `text-layer`, `any-engine`, or `engine-owned`. Engine-owned rows — G2P routing, prosody pad timing, phoneme-level spelling — score `n_a` for a phoneme-free engine family under the [`TTS-06`](#req-tts-06) carve-out.
*   **Cell semantics:** `raw_ok` when every row in a class matches its normalized expectation in `raw` mode; `rule_required` when at least one row fails raw and names the rule class it needs; `n_a` when the class does not apply to that engine family.
*   **Carried forward:** run output stays test output. The surviving recommendation is the `benchmark_recommendations` field of the [`AST-02.2`](SPEC_AST.md#req-ast-02-2) matrix, keyed per model asset, advisory and auto-applied through the [`TTS-02.9`](#req-tts-02-9) resolution order.

### TTS-07.4 Naturalness & Prosody Review
###### req-tts-07-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-07-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Human listening notes against the `listen_for` field; not a CI gate and not a scorecard cell input.
**Summary:** Naturalness & Prosody Review
*   **Perceptual Layer (`TTS-07.4`):** Intonation, naturalness, and pause feel are judged by listening on the `listen_for` note of each row and recorded as Manual Test. Perceptual quality never enters the deterministic layers, and a deterministic pass does not imply a perceptual one.

---

## Cross-Domain References

### Spoke Playback Orchestration, Segmentation & Pacing ([`VOICE-01`](SPEC_VOICE.md#req-voice-01))

Speech output rendered by Spoke applications interacts tightly with conversational UI and VoIP audio streams:

*   **Streaming Synthesis Fallback Synchronization ([`VOICE-01`](SPEC_VOICE.md#req-voice-01)):** In `TtsPlayback`, chunked neural Piper synthesis streams into an ordered `PlaybackItem` event queue. When an on-device chunk fails (e.g. unsupported Cyrillic/multilingual script or null payload), the producer drains remaining text into a fallback event and enqueues it. The consumer completes playing any active `MediaPlayer`/`AudioTrack` WAV chunks before initiating platform `TextToSpeech` on the fallback text. Defensive mutual exclusion resets any active media player before platform speech begins, eliminating dual/overlapping playback and premature audio focus abandonment.
    *   *Natural Inter-Sentence Pacing:* Between consecutive spoken sentence items, `TtsPlayback` inserts a 250–350ms silence pause before dispatching the next `MediaPlayer` playback or platform speech utterance, preventing rushed, unnatural pacing.
*   **Intra-Sentence Mixed Script Segmentation ([`VOICE-04`](SPEC_VOICE.md#req-voice-04)):** Segments mixed-language sentences at script boundaries (e.g., Russian Cyrillic words within Latin English sentences) into script-homogeneous fragments via `SpeechTextSanitizer.segmentByScript` and `splitSentencesAndScripts`. Latin spans stream through Piper neural TTS while Cyrillic/non-Latin spans route directly to platform `TextToSpeech` with auto-detected locale (`Locale("ru")`, etc.) without skipping words, preserving natural 300ms inter-sentence pacing.
*   **Speech Sanitization, Normalization & Pacing ([`TTS-03.8`](#req-tts-03-8)):** `EnglishG2P` resolves English compound terms (e.g. `spacetime` -> `space-time`, `wormhole`, `timescale`) via recursive subword decomposition without hardcoded UI dictionaries. `SpeechTextSanitizer` expands decimals (e.g. `5.3` -> "five point three"), large numbers with commas or trailing zeros (e.g. `100,000,000,000,000` -> "one hundred trillion"), scientific notation with positive/negative exponents and ASCII/LaTeX multiplication (e.g. `5.3 x10^22` -> "five point three times ten to the twenty-two", `$10^{-35}$` / `10⁻³⁵` -> "ten to the negative thirty-five"), and Unicode superscripts (`⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻`). `TtsPlayback` inserts a natural 300ms pause (`INTER_SENTENCE_PAUSE_MS = 300L`) between consecutive sentence chunks and treats linebreaks as pause boundaries.
*   **Markdown Table Row-by-Row Speech Formatting ([`TTS-03.5`](#req-tts-03-5)):** Preserves textual contents inside markdown tables during speech synthesis (`Option A`). Separator rows (`|---|---|`) and structural pipe characters are stripped, while cell contents within header and data rows are joined with natural comma prosody and terminated by period boundaries, reading table data row-by-row without losing tabular information.
*   **Alphanumeric Acronym & IP Address Speech Normalization ([`TTS-03.6`](#req-tts-03-6)):** Generalizes acronym detection to treat mixed alphanumeric tokens (e.g. `IPv4`, `IPv6`, `MP3`, `4K`, `3D`) as acronyms with letter-by-letter and digit pronunciation without hardcoded dictionaries. Normalizes IPv4 address octets digit-by-digit with the word "point" and no comma between octets (e.g., `"one nine two point one six eight point one point one."`).
*   **Spoke Regenerate Active TTS Immediate Cancellation ([`VOICE-04.1`](SPEC_VOICE.md#req-voice-04-1)):** Immediately halts active TTS playback and purges in-flight synthesized sentence chunks via `audioAssistant.stopPlayback()` whenever turn regeneration is initiated or a new turn is submitted in Spoke Chat.

---

## Document Citations & Reference Traceability

| Citation Key | Source Document | Primary Subject & Scope |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`../../IN_PROGRESS.md`](../../IN_PROGRESS.md) | Active Sprint Status & Live Voice STT Architecture Pivot |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`SPEC_MAIN.md`](SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`SPEC_SEC.md`](SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`../TESTING.md`](../TESTING.md) | Automated Test Matrix & Verification Strategy |
| <a id="cite-5" name="cite-5"></a>**`[5]`** | [`../SPRINTS.md`](../SPRINTS.md) | Master Sprint Index & Epic Backlogs |
| <a id="cite-6" name="cite-6"></a>**`[6]`** | [`../DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| <a id="cite-7" name="cite-7"></a>**`[7]`** | [`../MODEL_GUIDE.md`](../MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| <a id="cite-8" name="cite-8"></a>**`[8]`** | [`SPEC_ENG.md#req-eng-07`](SPEC_ENG.md#req-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| <a id="cite-9" name="cite-9"></a>**`[9]`** | [`../DEVICE_DEPLOY.md#5-github-releases--distribution-workflows`](../DEVICE_DEPLOY.md#5-github-releases--distribution-workflows) | GitHub Releases Workflows & Release Distribution |
| <a id="cite-10" name="cite-10"></a>**`[10]`** | [`../ROADMAP.md`](../ROADMAP.md) | Engineering Backlog & Phased Milestone History |
