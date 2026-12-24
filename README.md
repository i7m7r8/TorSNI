# TorSNI

FOSS Android VPN for internet freedom: **pure Tor + custom SNI + Tor bridges**.
InviZible Pro-style, no root, Kotlin + Compose Material 3, EN/BN.

## How custom SNI works in pure Tor (honest)

There is no extra proxy core. Custom SNI is real TLS SNI in the Tor
**bridge fronting transport**:

- **Snowflake**: `fronts=<your domain>` — the TLS ClientHello SNI is your
  chosen domain (CDN fronting). Built-in snowflake bridge included.
- **WebTunnel**: `sni-imitation=<your domain>` (lyrebird) sets wire TLS SNI
  while cert verifies against the real bridge host. Works only if the
  bridge server accepts foreign SNI (catch-all vhost) — own/self-hosted
  or SNI-tolerant bridges; random BridgeDB lines may reject it.
- **Meek/Snowflake front**: visible SNI/Host, must be a domain on the
  same CDN as the real endpoint, not arbitrary SNI spoofing.
- **obfs4 / vanilla bridges**: no TLS exists, so no SNI — the app labels
  them "no SNI" instead of faking it.

## Auto bridge fetch (no dead-end connect)

On connect and on custom-SNI save, bridges auto-fetch from the Tor
Project Moat circumvention API (`bridges.torproject.org/moat/circumvention/
settings`, country BD then auto, then `defaults`; transports webtunnel /
snowflake / obfs4). Fetched lines are cached AES-GCM encrypted
(AndroidKeyStore), refreshed when stale (6h), TCP-probed for reachability
ordering, and rotated automatically if Tor bootstrap fails on a plan.
The exact lines that bootstrap become the last-good cache.

Custom SNI + WebTunnel selected but no webtunnel bridge fetched/cached?
Connect does **not** block: it falls back to built-in Snowflake with
`fronts=<your SNI>`, labelled honestly in UI and log
("WebTunnel bridge unavailable → Snowflake front SNI=… (fallback)").
Fresh webtunnel/obfs4 lines beyond Moat settings require the CAPTCHA at
https://bridges.torproject.org or Telegram `@GetBridgesBot` — the app
links there and accepts pasted lines; it never fakes or auto-solves
CAPTCHA. Direct Moat HTTPS can itself be blocked on censored networks;
cache + built-in snowflake cover that case.

## Modes

- Tor direct · Tor + bridges (obfs4/snowflake/webtunnel/vanilla import)
- Tor + custom SNI front (profile: transport + custom SNI + bridge line)

Get bridges: https://bridges.torproject.org or Telegram `@GetBridgesBot`.

## Engine

- Latest stable Tor embedded via Guardian Project `tor-android`
  (pinned in `gradle/libs.versions.toml`), run with generated torrc.
- VpnService TUN -> hev-socks5-tunnel -> Tor SOCKS. DNS via mapdns
  fake-IP: domains resolved by Tor, no DNS leak, .onion works.
- Tor is TCP-only: UDP/QUIC dropped, never leaked direct.
- IPv6 captured + blackholed (leak block), per-app split tunnel,
  kill switch keeps TUN up if Tor dies. Strongest kill switch:
  Android always-on VPN + "block connections without VPN".
- Logs, traffic stats, auto-connect on boot.

## Honest limits

- Tor speed is typically 2-10 Mbps, latency high, bootstrap 30-90s+.
- Pluggable-transport bridges need the PT binary for your ABI; the log
  says exactly if one is missing. Vanilla bridges always work.
- tor-android has no x86 build by default; use arm64-v8a (most phones)
  or universal.
- A custom SNI front domain must be a domain the CDN/bridge actually
  fronts; random SNI values will not connect.
- Signing key is committed (public) so builds are installable/updatable;
  rotate to a private key before store/public-trust release.

## Build

CI builds all-arch + universal signed APKs on every push
(`.github/workflows/release.yml`, cache enabled). Local:
`bash tools/fetch-cores.sh && ./gradlew assembleRelease`

License: MIT (app code). Tor: BSD-3. hev-socks5-tunnel: MIT. IPtProxy transports: composite BSD-3/GPL-3.0/MIT notices apply.
