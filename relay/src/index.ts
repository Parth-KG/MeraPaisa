import { authenticate } from "./auth";
import * as channels from "./channels";
import { cleanup } from "./cleanup";
import * as devices from "./devices";
import { isRandomId, json, readBody, Refusal } from "./http";
import * as invites from "./invites";
import { MAX_POST_REQUEST, MAX_REQUEST } from "./limits";
import type { Later } from "./wake";

const ABOUT =
  "Mera Paisa's relay is working.\n\n" +
  "It passes sealed messages between phones that are connected in Mera Paisa, and can't read them.\n";

/** One request, at [now]. What can wait until the phone has its answer goes to [later]. The tests give both. */
export async function handle(request: Request, env: Env, now: number, later: Later): Promise<Response> {
  try {
    return await route(request, env, now, later);
  } catch (error) {
    if (error instanceof Refusal) return json({ error: error.code, ...error.details }, error.status);
    // The database was busy, or the day's allowance is used up. Either way the phone tries later.
    return json({ error: "try_later" }, 503);
  }
}

async function route(request: Request, env: Env, now: number, later: Later): Promise<Response> {
  const { method } = request;
  const path = new URL(request.url).pathname;
  if (method === "GET" && path === "/") return new Response(ABOUT, { headers: { "content-type": "text/plain; charset=utf-8" } });

  const [, version, kind, id, action, extra] = path.split("/");
  if (version !== "v1" || extra !== undefined) throw new Refusal(404, "no_such_route");
  const what = [method, kind, id === undefined ? "" : kind === "devices" ? id : ":id", action].filter(Boolean).join(" ");
  const named = (): string => {
    if (!isRandomId(id)) throw new Refusal(404, "no_such_route");
    return id;
  };
  const posting = what === "POST channels :id envelopes";
  const body = await readBody(request, posting ? MAX_POST_REQUEST : MAX_REQUEST);
  const who = (channel: string | null = null) => authenticate(request, env, now, body, channel);

  switch (what) {
    case "POST devices":
      return json(await devices.register(request, env, now, body));
    case "PUT devices me push":
      return json(await devices.setPush(env, await who(), body));
    case "DELETE devices me":
      return json(await devices.unregister(env, await who(), now));
    case "POST invites":
      return json(await invites.create(env, await who(), now, body));
    case "GET invites :id":
      return json(await invites.look(env, await who(), now, named()));
    case "POST invites :id join":
      return json(await invites.join(env, await who(), now, named(), body, later));
    case "POST invites :id accept":
      return json(await invites.accept(env, await who(), now, named(), later));
    case "POST invites :id decline":
      return json(await invites.decline(env, await who(), now, named()));
    case "POST invites :id cancel":
      return json(await invites.cancel(env, await who(), now, named()));
    case "POST channels :id envelopes":
      return json(await channels.post(env, await who(named()), now, named(), body, later));
    case "POST channels :id leave":
      return json(await channels.leave(env, await who(named()), now, named()));
    case "POST sync":
      return json(await channels.sync(env, await who(), body));
    default:
      throw new Refusal(404, "no_such_route");
  }
}

export default {
  fetch: (request, env, context) => handle(request, env, Date.now(), (work) => context.waitUntil(work)),
  scheduled: (_event, env) => cleanup(env, Date.now()),
} satisfies ExportedHandler<Env>;
