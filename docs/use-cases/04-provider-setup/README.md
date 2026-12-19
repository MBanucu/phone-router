# Use case 4 — provider setup steps

Every provider diagram follows the same repeat loop. What changes per
provider is only the program the publisher starts on device A, whether a
login or token is needed, the public address it gets, and how long the tunnel
lives. Provider policy lives once on device B: B arms the provider template,
the publisher on A starts it next to the origin service and registers the
resulting lease at B, B publishes the candidate to the resolver, and the
resolver probes the publisher through generation `n+1` before clients use the
public address. Data never flows through B or the ngrok control domain.

## Shared numbered steps in every provider diagram

1. **Repeat start** — the publisher starts endpoint lease gen `n+1` itself;
   no order from B comes first. On a retry, B has just requested another lease
   in step 3.2.
2. **Publisher starts the provider program on A** next to the origin service.
   The template is allowlisted with validated parameters; the publisher runs
   no shell and no arbitrary argv from B.
3. **The program dials out to the provider** — nobody dials into A. The
   program opens outbound connections to the provider and asks for a public
   address (or coordinates a tailnet address).
4. **The provider gives the address** — printed output for CLI providers, or a
   known address for Tailscale. The publisher relays it when registering the
   lease at B.
5. **Register at B, B publishes, resolver probes** — the publisher registers
   the new lease at B via ngrok (over the outbound control connection), B
   publishes the candidate to the resolver via ngrok, and the resolver probes
   the publisher through gen `n+1`. On failure: 3.1 the resolver requests
   another lease at B, 3.2 B requests another at the publisher — repeat start.
6. **Client connects** — the public (or tailnet) address reaches the program
   on A and the origin service. The green path is the data plane.

## Step 1 — Pinggy (HTTP + TCP, 60 min free, no account)

![Pinggy setup loop](step-01-pinggy.svg)

Plain `ssh` on A, no Pinggy program to install:
`ssh -p443 -R0:localhost:<port> free.pinggy.io`; for TCP use
`tcp@free.pinggy.io` instead. `-R0` lets Pinggy pick the public address.
Pinggy prints `https://…pinggy…` or a TCP `host:port`, and the free tunnel is
cut after 60 minutes, so the publisher starts a replacement gen `n+1` before
that and the loop runs again. Browsers may see a screening page. This is the
provider template armed for the phone's services today.

## Step 2 — Cloudflare Quick (HTTP, no account, no fixed lifetime)

![Cloudflare Quick setup loop](step-02-cloudflare-quick.svg)

`cloudflared` is Cloudflare's own program on A:
`cloudflared tunnel --url http://127.0.0.1:<port>`. It opens outbound
connections to Cloudflare's edge and registers a throwaway quick tunnel with
no account or login, printing a random
`https://<random>.trycloudflare.com`. The address is new at every start. In
tests the trycloudflare name did not resolve in DNS, so this lease is only
used once the resolver's probe through gen `n+1` proves the address answers;
otherwise 3.1/3.2 repeat the loop.

## Step 3 — localhost.run (HTTP, no account, no fixed lifetime)

![localhost.run setup loop](step-03-localhost-run.svg)

`ssh -R80:localhost:<port> nokey@localhost.run`. The user `nokey` means no
account and no key. ssh connects out to localhost.run and asks for a remote
forward of port 80 to the local port on A; localhost.run prints a random
`https://<random>.lhr.life`. There is no fixed lifetime, but the address
changes at every start and the tunnel dies when the ssh process dies; the
loop repeats and the publisher starts another.

## Step 4 — Serveo (HTTP, 10 min, browser interstitial)

![Serveo setup loop](step-04-serveo.svg)

`ssh -p443 -R80:localhost:<port> serveo.net`. ssh connects out on port 443
and asks for a remote forward of port 80; Serveo prints a random public
`https://<random>.serveo…` address. Tunnels last 10 minutes and browsers first
see a Serveo warning page (interstitial) they must click through, making Serveo
the weakest provider — useful as a last-resort failover while the publisher
keeps starting replacements through the loop.

## Step 5 — Tailscale serve (HTTP + TCP, tailnet only, no fixed lifetime)

![Tailscale serve setup loop](step-05-tailscale-serve.svg)

No new tunnel program: the publisher gives one command to the already
signed-in `tailscaled` on A:
`tailscale serve --http=<port> http://127.0.0.1:<port>` (TCP:
`--tcp=<port> tcp://localhost:<port>`), optionally with `--socket=<path>` for
a userspace/proot daemon. Tailscale coordinates with the tailnet; devices
connect over WireGuard directly or through a DERP relay, and nothing is
published to the public internet. The address is known in advance:
`https://<node>.<tailnet>.ts.net`. It is private instead of public and never
changes, so there is nothing to rotate; only clients in the same tailnet can
reach it.

## Step 6 — zrok (HTTP, account token needed, not on the phone)

![zrok setup loop](step-06-zrok.svg)

`zrok2 share public --headless http://127.0.0.1:<port>`. Once beforehand A
must be enabled with the account token (`zrok2 enable <token>`); unlike the
ssh providers zrok is not anonymous. `zrok2` connects out to the zrok service
(an OpenZiti overlay network) and prints the public share address
`https://<share-token>.shares.zrok.io`. It needs the `zrok2` binary and an
account token on A, which is why it is in the catalog but not used on the
phone.

## Step 7 — ngrok (external tunnel on A, account token, data counts quota)

![External ngrok setup loop](step-07-ngrok-external.svg)

Careful: the ngrok control domain in front of B is only for registering and
publishing. The tunnel set up here is a second, separate ngrok agent tunnel on
A. Its authtoken must be configured on A once beforehand; the publisher runs
`ngrok http <port>` (TCP: `ngrok tcp <port>`). The agent dials out and logs
in to ngrok's cloud, which prints a public
`https://<random>.ngrok-free.app` address (or a reserved domain on the
account). Unlike B's control domain, these data bytes count against the ngrok
quota, so keeping service data on other providers avoids burning it.
