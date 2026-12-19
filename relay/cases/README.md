# Shared cases

`relay-cases.json` says what a relay does, step by step, as data. Two things run it: this relay's own
tests (`test/cases.test.ts`), and the app's tests against the pretend relay its simulator uses. If
the two ever differ, one of them fails here.

A step is something one phone (`who`) does. Names like `a`, `inv`, `c` and `m1` stand for ids.

- `minute` or `day` moves the clock to that long after the case began. It stays there until moved.
- `connect` is short for: both phones register, `who` makes an invite, `with` joins it, `who` accepts.
- `status` is the answer's status, 200 unless given. `error` is the word that comes with a refusal.
- In a sync, `from` is the last number the phone has reached in each channel. `got` lists what came back
  as `"1 m1"`, or `"1 m1 mine"` for the phone's own message, which comes without its body.

`signatures.json` holds signed requests with fixed keys, from RFC 8032's test vectors, so the app and
the relay agree on what is signed, byte for byte.
