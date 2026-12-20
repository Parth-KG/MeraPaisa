# Mera Paisa's relay

When two people connect in Mera Paisa, what they share travels through this small server. Each phone
seals its messages before they leave it, and only the other phone can open them. The relay numbers
the sealed messages, keeps them until the other phone has fetched them, and deletes them.

It runs on Cloudflare Workers with a D1 database, on the free plan. It has no dependencies of its own;
the packages in `package.json` build and test it. The Android app doesn't include this folder.

## What it can see

- A random-looking id for each phone, and which phones are connected to each other.
- When messages are sent, roughly how large each one is, and whether it is something a person just did.
- How to wake a phone, and the address a request comes from while it is being answered.

It never sees names, amounts, notes or currencies, how many entries someone has, or who disputed what.

## Waking a phone

A message for a phone that is asleep would wait there until that phone next looks. So the relay asks
Google's Firebase Cloud Messaging to wake it, after the sender has its answer. Google is given the id
that Firebase made for that copy of the app, and nothing else: no names, no amounts, not even that
something was recorded. The phone then fetches its messages from here and opens them itself.

Waking is never tried twice. Where it fails, or where no key is set up, phones find out when they next look.

## What it keeps, and for how long

| | Deleted |
|---|---|
| A message | once both phones have it, at the next daily cleanup, or after 30 days |
| A connection | when both phones have left it, or 30 days after one did |
| A QR or link | a day after it stops working, or 7 days after someone used it |
| A phone | when it asks, after 7 days with no connection, or after 180 days without a word |
| The pass Google gives for an hour of wake-ups | replaced by the next one |

Cloudflare can restore a database to any point in the last 7 days, so a sealed copy can exist for that
much longer.

## Routes

Everything is JSON over HTTPS. Ids are 22 characters of Base64url, made on the phones.

| | |
|---|---|
| `POST /v1/devices` | A phone gives its public key, and how to wake it |
| `PUT /v1/devices/me/push` | Changes how to wake it |
| `DELETE /v1/devices/me` | Leaves every connection and forgets the phone |
| `POST /v1/invites` | Makes a QR or link that works once, for up to a day |
| `GET /v1/invites/{id}` | What has become of it, for the two phones in it |
| `POST /v1/invites/{id}/join` | The other phone uses it |
| `POST /v1/invites/{id}/accept`, `decline`, `cancel` | Its maker answers |
| `POST /v1/channels/{id}/envelopes` | Sends sealed messages, and gets their numbers |
| `POST /v1/channels/{id}/leave` | Removes the connection |
| `POST /v1/sync` | Fetches what is new, and says what has arrived |

Every `/v1` request is signed. Three headers carry the phone's id (`mp-device`), the time in
milliseconds (`mp-time`) and an Ed25519 signature (`mp-signature`) over these five lines:

```
mp1
<method>
<path>
<time>
<SHA-256 of the body, in Base64url>
```

The time may be off by 5 minutes. Sending the same request twice does nothing the second time, so a
phone that lost an answer sends again. A refusal is a status and one word, such as
`{"error": "closed"}`. The limits are all in `src/limits.ts`.

## Working on it

```bash
npm install
npm test          # the routes and the cleanup, on a database on this computer
npm run check     # types
```

`cases/` holds what the app's tests check too, so the two can't drift apart.

Waking needs the key of a Google service account that may only send messages. It is a secret of the
worker's, `FCM_KEY`, the whole JSON file as Google gives it. It is never in this folder or in git.

There are two copies, each with a database of its own: `relay-dev` for test builds of the app, and
`relay` for the released one. `npm run measure` puts a measuring build on `relay-dev`, sends it about
2,000 requests, prints the CPU time they took, and puts the relay back. The free plan stops a request
at 10 ms.
