# Use case 3 — switching endpoint leases (one repeat loop)

The switch is make-before-break: generation `n` keeps serving while the
replacement is started and probed. Two lease boxes appear across the top
because two tunnel processes really run side by side on device A during the
switch. The same devices, names, and origin service stay in place; the client
notices nothing. Every control message travels via ngrok because B can dial
neither agent.

The whole switch is this loop; setup code is written once on B and the agents
remain thin loop executors:

1. Repeat start — the publisher starts endpoint lease gen `n+1` itself.
2. The publisher registers the new lease at B via ngrok; B publishes the
   candidate to the resolver via ngrok.
3. The resolver probes the publisher through gen `n+1`; on success data
   switches (step 4), on failure the red chain repeats from step 1.
4. Data uses gen `n+1`; gen `n` drains and retires.

## Step 1 — Publisher starts gen n+1

![Step 1: publisher starts endpoint lease generation n+1 itself while generation n keeps serving](step-01-publisher-starts-generation.svg)

The publisher starts endpoint lease gen `n+1` itself, alongside gen `n`, which
keeps serving throughout. No order from B comes first: triggers are the origin
service registering, gen `n`'s `rotateBy` deadline approaching, the tunnel
process dying, or B having requested another lease in step 3.2 of the previous
round. The publisher uses the provider template B armed in advance; B's policy
decides the provider, not the agent.

## Step 2 — Register at B, publish to the resolver

![Step 2: publisher registers gen n+1 at B via ngrok and B publishes it to the resolver via ngrok](step-02-register-and-publish.svg)

The publisher registers the new endpoint lease at device B down its own
outbound connection through ngrok. B records the candidate under its
generation (stale generations can never be re-published by fencing) and
publishes the new lease to the resolver agent through ngrok. Published here
means candidate for probing: client data does not use gen `n+1` yet.

## Step 3 — Resolver probes through gen n+1, or the red chain repeats

![Step 3: resolver probes the publisher through generation n+1; on failure the red arrows request another lease and loop back to step 1](step-03-probe-or-repeat-failure.svg)

The resolver agent probes the publisher agent through endpoint lease gen
`n+1` — the exact public address clients would use. The publisher does not
probe its own origin because that would not prove the public address works.

On failure the red chain runs single-headed: 3.1 the resolver requests another
lease at B via ngrok; 3.2 B requests another lease at the publisher via ngrok
and the loop goes back to step 1. The failed candidate is discarded, it never
carried data, and gen `n` never stopped serving, so the failed round is
invisible to clients.

## Step 4 — Data switches to gen n+1, old gen n drains and retires

![Step 4: green data path switches through generation n+1 while the faded dashed generation n path drains and retires](step-04-data-switches-old-retires.svg)

On probe success the resolver switches client data to gen `n+1` (green route,
same directory name). Connections already open on gen `n` finish there; the
old path drains (faded dashed arrows) and is retired last. B updates its
current generation to `n+1`, and the publisher retires the old tunnel process.

## Implementation status

Directory-owned lease setup/control is implemented in #331 (decision 0157):
`core.lease.LeaseController` owns the state machine, provider arming,
rotation scheduling, ACK drain/retire and fail-closed expiry/revoke/shutdown
on device B; the Go agent executes armed provider templates and commands.
Resolver probe reporting and the failure repeat chain are implemented in #338
(decision 0159): both resolver DNS/proxy probe the exact public lease before
use, discard failed candidates, repeat the directory lookup up to 3 attempts
with 2 s probes, keep an unexpired old generation while a replacement probe
fails, and fail closed when all probes fail.
