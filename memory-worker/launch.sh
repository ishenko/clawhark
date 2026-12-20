#!/bin/sh
# Run as root on the private worker host after provisioning models and the SSH-independent signing key.
set -eu
: "${RECEIVER:?Set HTTPS receiver origin}"
: "${BRIDGE:?Set path of the dedicated directory mounted into Hermes}"
test -f /var/lib/clawhark-memory/worker.pem
test -d "$BRIDGE"
docker network inspect clawhark-private >/dev/null
docker create --name clawhark-memory --restart unless-stopped --network bridge \
  --user 10001:10000 --read-only --memory=4300m --cpus=4 --cap-drop=ALL --security-opt=no-new-privileges \
  --tmpfs /tmp:rw,noexec,size=128m --log-opt max-size=5m --log-opt max-file=2 \
  -e RECEIVER -v /var/lib/clawhark-memory:/state -v /opt/clawhark-memory/models:/models:ro \
  -v "$BRIDGE":/bridge local/clawhark-memory:pilot
docker network connect clawhark-private clawhark-memory
docker start clawhark-memory
