---
title: ClawHark Pilot — private speech memory
date: 2026-12-20
status: implemented
---
# Private speech memory implementation plan

**Goal:** Index existing and future recordings, serve relevant excerpts to the owner's Hermes on request, and attach optional passive place context.

**Architecture:** Keep the watch upload contract. A private worker on the owner's second server pulls immutable recordings with signed requests and runs CPU inference. Hermes uses a bounded local query interface, not a feed of audio or instructions.

**Stack:** Go receiver, Python/SQLite, faster-whisper, ONNX, Wear OS.

## Constraints and review
- No external transcription APIs or logging of words, coordinates, keys or audio. Do not send test prompts to Hermes. Remote LLMs configured in Hermes may receive excerpts on user queries.
- Missing enrollment, invalid signatures or replay → deny. No public recording links.
- Crash or failed download → retry; publish a complete recording transactionally, deduplicate by recording identity. Retain the source by default.
- Silence → no invented conversation. Speaker labels are local to one recording; owner matching requires a separate voluntary voice sample.
- Missing, stale, imprecise or future position → absent. Never request an active fix or background location permission.

## Delivery
- [x] Test and deploy authenticated transfer, verify the existing volume, TLS and unsigned rejection.
- [x] Build a local CPU worker, test silence, speaker attribution, semantic lookup, daily reports and retries. Verify real processing using counts only.
- [x] Install the private Hermes search skill and validate from its runtime without broadcasting messages.
- [x] Add Pilot-only optional passive place samples and disclose usage. Verify release separation, watch recording and synchronization after update.
