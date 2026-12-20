---
title: ClawHark Pilot — Wi-Fi delivery
status: implemented
date: 2026-12-20
---
# ClawHark Pilot Wi-Fi delivery implementation plan

**Goal:** Deliver finished watch recordings to the owner's VPS without a phone or Google Drive.
**Architecture:** A separate, write-only HTTPS receiver stores files on a persistent volume. Only an explicitly configured Pilot build offers this destination. Use the existing recorder's finalized files, serialized transfer and manual rotation; keep the Play and mobile apps independent.
**Stack:** Kotlin, Android Keystore, HTTPS, Go standard library, Dokploy.
**Spec:** Direct Wi-Fi audio delivery only. Transcription, Hermes and playback are separate later stages.

This describes the initial transport milestone. The [private speech memory extension](2026-12-20-private-memory.md) adds an authenticated worker and a separate, optional location switch.

## Global constraints

- No private keys in the repository, APK, device export, logs or deployment settings. Enroll the watch's public key out of band.
- Use only a verified Wi-Fi connection. No Drive or phone fallback for server uploads. Do not send health, location or diagnostic logs to the receiver.
- Require explicit opt-in on the watch, explaining the existing backlog and deletion after receipt. The default is unchanged.

## Review focus

| Case | Expected outcome |
|---|---|
| No Wi-Fi or server error | Retain and retry |
| Unregistered watch or tampered body | Reject before publication |
| Lost response | Repeating the same file returns a verified receipt |
| Same name, different content | No overwrite, no local deletion |
| Unconfigured build | No new network destination |

## Work

- [x] Test and implement the receiver in `receiver/`: signed PUT, size bound, private atomic storage, no read route. Run `go test -race ./...`.
- [x] Test and implement the Pilot-only client, Wi-Fi policy and receipt checks. Connect to manual and routine uploads; update disclosure and destination controls. Build both APK variants.
- [x] Deploy with a persistent volume and HTTPS, test synthetic transfer and replay. Enroll only the watch public key, then verify the effective production configuration.
- [x] Verify on the physical watch after owner opt-in: a closed chunk arrives, local copy is removed only after confirmation, and the next chunk continues.

> [!WARNING]
> Updating an installed APK can interrupt recording. Disabling server delivery stops new transfers, not previously accepted files. Rollback: switch off delivery and stop the receiver without removing its volume.

## Operator notes

1. Build the owner-specific watch package with `./gradlew :app:assemblePilot -PpilotHost=YOUR_HOSTNAME`. Pass a bare DNS name, not a URL. Install the signed Pilot build with the same signing key for every update. Keep the configured hostname on future updates. The standard debug and release builds have no destination.
2. Launch Pilot, then read **only the public key** using `adb -s SERIAL exec-out run-as ai.etti.clawhark.pilot cat files/pilot-public.txt`. Uninstalling or clearing app data requires fresh enrollment.
3. Build the Dockerfile with `receiver/` as context. Set `WATCH_PUBLIC_KEY` to the base64 public key and use a **persistent volume** at `/data`, writable by UID 10001. Keep one replica for this watch. Terminate HTTPS on port 443 and forward only to the private service on 8080. Allow PUT requests up to 64 MiB with a 4-minute body timeout.
4. Verify `GET /healthz` returns 204 and unsigned PUT returns 401. On the watch, enable VPS in the sync section only after reviewing the consent notice. The first request closes the active segment and queues pending recordings. Without a validated Wi-Fi connection the queue waits.
5. Check `/data/audio` from the storage host, never through a public file browser. Monitor disk space and arrange retention and backups separately. The receiver refuses writes when they would leave less than 2 GiB free. A same-name conflict returns 409 and retains the watch copy; resolve it manually without overwriting the first recording.
