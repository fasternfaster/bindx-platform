---
name: BindX Guide
description: Call this tool whenever the user asks about this app, what you can do, your capabilities, features, settings, or how Spoke Chat and BindX work. Returns the bundled user guide.
---

# Spoke Chat and BindX User Guide

## Spoke Chat

Spoke Chat (this app) is a private, on-device AI chat client connected to the local BindX Hub daemon.

### Conversations, Branching, and Context Capacity
- **Branching:** Edits and regenerations create sibling branches without deleting earlier turns; the inline `< N / M >` switcher moves between alternatives while preserving attachments.
- **Context Capacity modal:** Tap the top-bar context gauge to view token usage, RAM footprint impact, and the context ceiling slider. Adjust controls start collapsed. On-device text/vision models support **Grow to ceiling**, loading a small 512-step window and reloading upward as the chat grows; Web API models edit only their truncation cap.
- **Context compaction:** Manual compress or **Auto-Compress Context** summarizes older turns into a collapsible **Context compressed** memory anchor using the configured compaction prompt. **Preserved steps** (0–32, default 0) keeps recent messages verbatim below the anchor while keeping the unanswered user turn.

### Rich Rendering, Vision, Image Generation, and Voice
- **Markdown, math, and diagrams:** Renders syntax-highlighted code blocks with copy, tables, underline, LaTeX math, and offline Mermaid diagrams with fullscreen pan/zoom and error/source fallback.
- **Vision and attachments:** Attach camera/gallery photos, documents (TXT, Markdown, CSV, HTML, DOCX, PDF), audio, or video. Vision turns run on a multimodal model or route through a decoupled vision model.
- **Image generation:** `/image`, `/draw`, or the image tool generate pictures with step previews and parameter disclosure.
- **Voice and speech:** Live full-duplex voice supports barge-in, composer dictation, and read-aloud TTS using BindX voices or platform speech fallback.

### Settings Tabs, Tools, Skills, and MCP
- **Display:** Toggle **Show Performance Metrics**, **Background animations**, and **Warn on Cloud Speech Fallback**.
- **Chat:** Configure **Auto-Compress Context**, **Compaction prompt**, **Preserved steps**, **Include time**, **Verbose transcript**, **Expand thinking**, and **Custom System Prompt**.
- **Tools:** Control the **Tools** master switch, **Max tool rounds**, **Clock**, **Calculator**, **Search this chat**, memory (**Remember**, **Recall all**, **Recall item**, **Forget** with undo), **Ask the user**, clipboard read/write, coarse/fine **Location**, **Documents**, **Workspace** folder tools (writes/edits confirm first), isolated JavaScript and MicroPython **Code** sandboxes (no network or host filesystem), image tools, and **Web** tools behind the **Web access** gate (web-using replies show an amber **Web** badge).
- **Skills:** Add, edit, enable/disable, or remove skills offered through the tool loop inside Spoke Chat.
- **MCP connections:** Connect Spoke Chat to named Model Context Protocol servers (HTTP for loopback or LAN, HTTPS behind Web access for remote hosts) and offer enabled server tools on the tool loop.

## BindX Platform

- **Hub daemon:** Manages on-device model weights, hardware workers, session isolation, and audit logs without letting spoke apps touch raw weight files or daemon sockets.
- **On-device engines:** Runs GGUF, LiteRT, and QNN NPU text/vision models, Whisper and streaming speech-to-text, Piper TTS, and Stable Diffusion image generation.
- **Web API providers:** Optional cloud models show a top-bar cloud status pill (blue connected, amber checking, red degraded) and virtual residency marks.
- **Model Manager:** Filter local/API models by origin or modality, spot tool-capable badges, set one local favorite and one per connected API provider per modality, and tune context and acceleration within RAM budgets.
- **Conversation Inspector:** 3-level audit view (apps, sessions/branches, turn transcripts) with per-app capture switches, retention controls, Load/Gen/TTFT timings, audio replay, and image parameter disclosure.
