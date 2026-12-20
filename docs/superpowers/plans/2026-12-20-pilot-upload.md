---
title: ClawHark Pilot — Wi-Fi delivery
status: in progress
date: 2026-12-20
---
# ClawHark Pilot Wi-Fi delivery implementation plan

**Goal:** Deliver finished watch recordings to the owner's VPS without a phone or Google Drive.
**Architecture:** A separate, write-only HTTPS receiver stores files on a persistent volume. Only an explicitly configured Pilot build offers this destination. Use the existing recorder's finalized files, serialized transfer and manual rotation; keep the Play and mobile apps independent.
**Stack:** Kotlin, Android Keystore, HTTPS, Go standard library, Dokploy.
**Spec:** Direct Wi-Fi audio delivery only. Transcription, Hermes and playback are separate later stages.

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

- [ ] Test and implement the receiver in `receiver/`: signed PUT, size bound, private atomic storage, no read route. Run `go test -race ./...`.
- [ ] Test and implement the Pilot-only client, Wi-Fi policy and receipt checks. Connect to manual and routine uploads; update disclosure and destination controls. Build both APK variants.
- [ ] Deploy with a persistent volume and HTTPS, test synthetic transfer and replay. Enroll only the watch public key, then verify the effective production configuration.
- [ ] Verify on the physical watch after owner opt-in: a closed chunk arrives, local copy is removed only after confirmation, and the next chunk continues.

> [!WARNING]
> Updating an installed APK can interrupt recording. Disabling server delivery stops new transfers, not previously accepted files. Rollback: switch off delivery and stop the receiver without removing its volume.
