# Security

## Supported versions

Only the latest release is supported.

## Token default on the bridge

`WAKELARK_REQUIRE_TOKEN` is off on a fresh server. With it off and no `WAKELARK_TOKEN` set, a bridge that can be reached accepts any request from anyone who can reach it, and runs it in a Claude Code session that can use tools. Setting `WAKELARK_TOKEN` makes the bridge check it. With `WAKELARK_REQUIRE_TOKEN=on`, requests from the server's own machine (loopback or the bridge's own bind address) skip the token. Do not put a reverse proxy or `tailscale serve` on the same machine in front of the bridge with `WAKELARK_REQUIRE_TOKEN` on: every request then looks local and skips the token. `GET /apk` is served without a token in every case, so a first install and a bookmark work; the app build holds no secret.

The fix is to make a token for each phone (`python3 -m wakelark_bridge phone add <name>`, then enter it in the app's Settings, Assistant & server, API token) and set `WAKELARK_REQUIRE_TOKEN=on` in the server's `.env`. Keep the bridge on a private network such as Tailscale, never on a public address. Details: [server/README.md](server/README.md#security).

## Reporting a vulnerability

Report it privately with GitHub private vulnerability reporting (the Security tab of this repository, then "Report a vulnerability"). Please do not open a public issue for it.

This is a one-person project: I will reply when I can, and there is no guaranteed time for a reply or a fix.
