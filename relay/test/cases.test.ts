import { env } from "cloudflare:workers";
import { describe, expect, it } from "vitest";
import cases from "../cases/relay-cases.json";
import { cleanup } from "../src/cleanup";
import { DAY, MINUTE } from "../src/limits";
import { type Answer, connect, idOf, nameOf, Phone, rows, sealed, START } from "./phone";

interface Step {
  who?: string;
  do: string;
  minute?: number;
  day?: number;
  status?: number;
  error?: string;
  with?: string;
  invite?: string;
  seconds?: number;
  channel?: string;
  state?: string;
  joiner?: string;
  send?: string[];
  numbers?: number[];
  from?: Record<string, number>;
  channels?: Record<string, { last: number; closed?: boolean; got: string[] }>;
  gone?: string[];
}

interface Case {
  name: string;
  steps: Step[];
  left?: Record<string, number>;
}

describe("the shared cases", () => {
  it.each(cases as Case[])("$name", async ({ steps, left }) => {
    const phones = new Map<string, Phone>();
    let now = START;
    const phone = async (name: string) => {
      const known = phones.get(name) ?? (await Phone.make());
      phones.set(name, known);
      known.now = now;
      return known;
    };
    for (const [index, step] of steps.entries()) {
      now = step.day !== undefined ? START + step.day * DAY : step.minute !== undefined ? START + step.minute * MINUTE : now;
      const label = `step ${index + 1}, ${step.who ?? "the relay"}: ${step.do}`;
      if (step.do === "cleanup") {
        await cleanup(env, now);
        continue;
      }
      const who = await phone(step.who!);
      const answer = step.do === "connect" ? await connect(who, await phone(step.with!), step.channel!, step.invite) : await act(who, step);
      expect.soft(answer.status, label).toBe(step.status ?? 200);
      expect.soft(answer.body.error, label).toBe(step.error);
      if (answer.status === 200) await check(step, answer, label, phone);
    }
    for (const [table, count] of Object.entries(left ?? {})) expect.soft(await rows(table), table).toBe(count);
  });
});

function act(who: Phone, step: Step): Promise<Answer> {
  const invite = `/v1/invites/${idOf(step.invite ?? "")}`;
  switch (step.do) {
    case "register":
      return who.register();
    case "unregister":
      return who.send("DELETE", "/v1/devices/me");
    case "invite":
      return who.send("POST", "/v1/invites", { id: idOf(step.invite!), seconds: step.seconds });
    case "look":
      return who.send("GET", invite);
    case "join":
      return who.send("POST", `${invite}/join`, { channel: idOf(step.channel!), blob: sealed(step.invite!) });
    case "accept":
    case "decline":
    case "cancel":
      return who.send("POST", `${invite}/${step.do}`);
    case "post":
      return who.post(step.channel!, step.send!);
    case "sync":
      return who.sync(step.from!);
    case "leave":
      return who.send("POST", `/v1/channels/${idOf(step.channel!)}/leave`);
    default:
      throw new Error(`no such step: ${step.do}`);
  }
}

async function check(step: Step, { body }: Answer, label: string, phone: (name: string) => Promise<Phone>) {
  if (step.state) expect.soft(body.state, label).toBe(step.state);
  if (step.joiner) {
    expect.soft(body.joiner, label).toBe((await phone(step.joiner)).id);
    expect.soft(body.blob, label).toBe(sealed(step.invite!));
  }
  if (step.do === "look" && !step.joiner) expect.soft(body, label).toEqual({ state: step.state });
  if (step.channel && "channel" in body) expect.soft(nameOf(body.channel), label).toBe(step.channel);
  if (step.numbers) {
    const numbers = new Map(body.envelopes.map((e: { id: string; seq: number }) => [nameOf(e.id), e.seq]));
    expect.soft(step.send!.map((name) => numbers.get(name)), label).toEqual(step.numbers);
  }
  if (step.do !== "sync") return;
  const got = Object.entries(body.channels as Record<string, { last: number; closed: boolean; envelopes: any[] }>).map(
    ([id, { last, closed, envelopes }]) => {
      for (const e of envelopes) if ("body" in e) expect.soft(e.body, label).toBe(sealed(nameOf(e.id)));
      return [nameOf(id), { last, closed, got: envelopes.map((e) => `${e.seq} ${nameOf(e.id)}${"body" in e ? "" : " mine"}`) }];
    },
  );
  const wanted = Object.entries(step.channels!).map(([name, c]) => [name, { closed: false, ...c }]);
  expect.soft(Object.fromEntries(got), label).toEqual(Object.fromEntries(wanted));
  expect.soft(body.gone.map(nameOf), label).toEqual(step.gone ?? []);
  expect.soft(body.more, label).toBe(false);
}
