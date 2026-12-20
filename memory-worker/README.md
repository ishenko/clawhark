---
title: ClawHark Pilot — private speech memory
date: 2026-12-20
tags: [pilot, hermes, privacy]
---

# ClawHark Pilot — private speech memory

> [!IMPORTANT]
> The private worker can read **every** accepted audio file, including the backlog. Do not configure it on a shared Hermes deployment. Record only where permitted and with appropriate consent. Voice matching is optional, not authentication.

## Data flow

```text
Watch → HTTPS receiver volume ← signed HTTPS pull from worker
                                          ↓
                             ASR + speaker segmentation
                                          ↓
                       SQLite + multilingual vector index
                                ↓                  ↓
                       local daily summary     Unix socket
                                └──────────────→ Hermes query
```

The audio receiver runs independently. Without WORKER_PUBLIC_KEY it exposes no read interface. The worker polls roughly 90 seconds after each cycle; a cycle can take longer than a minute. It does not send audio to hosted inference. A local isolated model prepares a rolling report for each day **with speech**. It is not a scheduled message to the owner. Time is the watch's wall clock, not the moment of delivery. Use one stable watch time zone. Speaker labels are clip-local, not identities. The voice activity detector filters silence, not all television, music or nearby voices.

## Installation contract

1. Build `receiver/Dockerfile` using `receiver/` as context. Keep the existing watch public key, HTTPS host, single replica and persistent volume. Generate a dedicated Ed25519 key on the worker host, owner 10001, mode 0600, as `/var/lib/clawhark-memory/worker.pem`. Pass **only** the base64 DER SubjectPublicKeyInfo as WORKER_PUBLIC_KEY. Synchronize clocks. The restricted POST route accepts signed timestamps, a 128-bit nonce and an exact filename or list; the replay cache lives in memory for the request window.
2. Build the worker in this directory: `docker build -t local/clawhark-memory:pilot .`. Mount a private directory `/var/lib/clawhark-memory` owned by UID 10001, mode 0700. Provision models separately under `/opt/clawhark-memory/models/`; no downloads at runtime.
3. On an internal-only Docker network named `clawhark-private`, run a local llama.cpp server named `clawhark-summary`, port 8080, 8192 context, request logging disabled. Do not publish the port. Use `launch.sh` with RECEIVER set to your HTTPS origin and BRIDGE set to a dedicated directory mounted as `/opt/data/clawhark` inside the owner's Hermes. Directory owner 10001:10000, mode 0770. Do not mount the worker state or signing key in Hermes.
4. Install `query.py` as `/opt/data/bin/clawhark-query.py` and `hermes/SKILL.md` as `/opt/data/skills/clawhark-memory/SKILL.md` inside Hermes. Check `hermes skills list` and run the client with `status`, then `search 'контрольная фраза'` and `report --day YYYY-MM-DD`. No Hermes conversation or outbound notifications are initiated by the worker. A configured Hermes model may receive retrieved excerpts when asked.
5. For optional self-enrollment, supply 20–30 seconds of clean solo speech of the consenting owner as `/state/owner.wav` in the worker. New clips only. Nearby voices, short turns and overlapping speech can lead to incorrect or missing matches. No voiceprint registry is built for other participants.

| Asset under models/ | Source |
|---|---|
| whisper/ | Systran/faster-whisper-small @ 536b0662742c02347bc0e980a01041f333bce120: config.json, tokenizer.json, vocabulary.txt, model.bin |
| semantic/ | sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2 @ e8f8c211226b894fcb81acc59f3b34ba3efd5f42: tokenizer.json, flattened onnx/model_quint8_avx2.onnx |
| seg.onnx | sherpa-onnx pyannote-segmentation-3-0 model.onnx |
| voice.onnx | sherpa-onnx 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx |
| summary.gguf | Qwen/Qwen2.5-3B-Instruct-GGUF @ 7dabda4d13d513e3e842b20f0d435c732f172cbe, Q4_K_M |

Check upstream model terms before distribution. Model files, personal records and private keys do not belong in this repository.

## Operation

- The location option is separate and off by default. While enabled the watch samples existing fixes, not live GPS. No result if unavailable, too old or too imprecise. Only explicit `--place` searches return approximate coordinates; there is no external geocoding.
- Before deleting records, stop processing and remove the source file plus its matching `.place` sidecar from the receiver. Otherwise reindexing can restore them. Remove the relevant clips, dependent segments, reports, optional owner sample, and any backups under the owner's retention policy. No automatic deletion on the servers.
- To disconnect: stop the worker and remove WORKER_PUBLIC_KEY from the receiver configuration, redeploy it, and remove the Hermes skill and client. Watch uploads continue independently.
- Checks: `python -m unittest -q` in the worker image, `go test -race ./...` in receiver, focused Pilot Gradle tests and private status counts. Never dump a real transcript to shared logs.
