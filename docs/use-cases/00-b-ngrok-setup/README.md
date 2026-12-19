# Use case 0 — device B sets up its connection to ngrok

Before publish, resolve, or lease switching can happen, device B makes itself
reachable at one stable rendezvous name. The directory and lease controller
runs on the phone at `127.0.0.1:8787`, but B sits behind NAT with no inbound
address. B dials out to ngrok, authenticates, and binds its stable ngrok
domain to the local directory port. This ngrok connection is the control plane
only: service data never passes through B or this domain.

## Step 1 — B dials out to ngrok

![Step 1: device B dials out to ngrok with its authtoken and requests the stable domain](step-01-b-dials-out.svg)

The directory listens locally on `127.0.0.1:8787`. B's ngrok tunnel client
opens an outbound session to ngrok, authenticates with the account authtoken,
and requests the stable domain forwarding to `127.0.0.1:8787`. The arrow is
single-headed: B dials ngrok; ngrok does not dial B. There is no port forward
and no inbound hole. If B is offline or the token is rejected, B retries with
backoff and the directory stays local-only.

## Step 2 — ngrok confirms the stable domain

![Step 2: ngrok confirms the stable domain is bound to B's session](step-02-ngrok-confirms.svg)

The confirmation returns over the session B opened. The stable domain now
routes to the directory on `:8787` through that held-open connection, and the
same address survives reconnects and network changes. Every later use case
assumes this stable control-plane name.
