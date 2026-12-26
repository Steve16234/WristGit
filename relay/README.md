# WristGit private GitHub relay

Optional self-hosted TLS CONNECT relay for WristGit. It exposes **only** `api.github.com:443` and `github.com:443`. WristGit authenticates to the relay with a deployment-specific token and pins the relay's certificate SHA-256 fingerprint. After CONNECT, GitHub's own TLS connection runs *inside* the tunnel; the relay does not terminate that TLS session and never sees the GitHub login token or API contents.

This is not a VPN, an open forward proxy, or a mirror. It requires a host with working Internet access, DNS, Docker Engine and the Compose plugin. The relay does not guarantee faster GitHub connections; measure from the watch.

## Install (Linux host)

1. Copy this `relay/` directory (source only) to a new, dedicated location. Do not use an existing service's Compose directory.
2. Run `./setup.sh` there once. This requires OpenSSL and creates a unique 256-bit relay token and self-signed TLS certificate (825-day validity). It refuses to replace an existing identity. Keep the generated `secrets/` directory private; never commit or share the token or certificate private key.
3. Check the intended TCP port is free (default **14312**):
   ```sh
   ss -ltn 'sport = :14312'
   docker compose -p wristgit-relay ps
   ```
   If occupied, set `WRISTGIT_RELAY_PORT=another-free-port` in this directory's `.env` (and use that new port below). Do not stop another process. The Compose project name is dedicated; ensure an existing same-name project is not someone's installation.
4. By default the container binds only to loopback (127.0.0.1). Only after the host owner authorizes the external port, set `WRISTGIT_RELAY_BIND=0.0.0.0` in this directory’s private `.env` (or bind to the host’s approved VPN/interface address for private access), then run:
   ```sh
   docker compose config --quiet
   docker compose up -d --build
   docker compose ps
   docker compose logs --tail=20 relay
   ```
   Docker publishes this port on the selected host interface; an explicit non-loopback bind may make it reachable externally. Docker may install its standard port-publishing/NAT rules. This project does not manually change firewall settings, the SSH daemon, reverse proxy or other containers. For remote access use an already-authorized reachable host and port; consult the host owner if additional network policy is needed.
5. Configure the watch's optional relay using the host address, external port, the exact contents of `secrets/token` and the exact lowercase 64-hex SHA-256 from `secrets/cert_sha256.txt`. The pin is the complete DER-encoded certificate fingerprint, not the public-key hash. Transfer the token privately; do not paste it into issues, chats, screenshots or command arguments. The watch must still verify GitHub's inner HTTPS certificate normally.

Example deployment check on the host (does not expose the token):
```sh
openssl s_client -connect 127.0.0.1:14312 </dev/null 2>/dev/null |
    openssl x509 -outform DER | openssl dgst -sha256 -r
```
Compare the result with `secrets/cert_sha256.txt`. Use the app to verify actual GitHub API access via the relay. If bound to a specific interface rather than loopback, use that interface address for the check.

## Limits and isolation

- TLS 1.2+, exact destination allowlist, port 443 only.
- 24 concurrent client sockets, bounded 8 KiB CONNECT headers, 10-second initial and upstream timeouts, 60-second directional idle timeout and 10-minute maximum tunnel lifetime.
- DNS results must all be public global addresses; the server dials the resolved address directly and does not re-resolve when connecting.
- Dedicated Docker Compose project, nonroot scratch image, no capabilities, no-new-privileges, read-only root files and secrets, CPU/memory/PID limits. Credentials, destination content and headers are never logged. It does not need a host mount beyond its own three secret files.
- Keep the secrets directory mode 0700. Its individual read-only files are readable only through that directory by the owner (and mounted in the dedicated container for nonroot use). Other root/daemon administrators can still access them; this is not a security boundary against the host administrator.

## Stop, update or rotate

From **this relay directory only**, stop and remove only this dedicated project:
```sh
docker compose down
```
This preserves the deployment credentials. Do not remove shared volumes, prune Docker globally or change unrelated services. For a routine source update, retain these secrets and rebuild with `docker compose up -d --build`; the client's pin is unchanged.

For a compromised token or certificate expiry, stop the relay, move its private secrets directory to a secure location outside the source tree, run `./setup.sh`, restart, and reconfigure all authorized watches with the new token and pin. Disable relay mode on the watch to go back to direct GitHub API access.

## Local tests

Run `cd server && go test ./...` with Go 1.23 or later. The Docker build also runs these tests; they do not require GitHub connectivity or deployment.
