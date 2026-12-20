import relay from "../src/index";

/**
 * The relay as it is, for measuring. Requests marked `x-measure: sign` also sign what Google asks of a
 * sender, with a throwaway key made for the run. That is the most work any request will have to do.
 */
export default {
  async fetch(request, env: Env & { MEASURE_KEY: string }, context) {
    if (request.headers.get("x-measure") === "sign") await signForGoogle(env.MEASURE_KEY);
    return relay.fetch(request, env, context);
  },
} satisfies ExportedHandler<Env & { MEASURE_KEY: string }>;

async function signForGoogle(pkcs8: string): Promise<string> {
  const encode = (text: string) => btoa(text).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
  const key = await crypto.subtle.importKey(
    "pkcs8",
    Uint8Array.from(atob(pkcs8), (c) => c.charCodeAt(0)),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const seconds = Math.floor(Date.now() / 1_000);
  const claims = {
    iss: "sender@example.iam.gserviceaccount.com",
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: "https://oauth2.googleapis.com/token",
    iat: seconds,
    exp: seconds + 3_600,
  };
  const text = `${encode(JSON.stringify({ alg: "RS256", typ: "JWT" }))}.${encode(JSON.stringify(claims))}`;
  const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(text));
  return `${text}.${encode(String.fromCharCode(...new Uint8Array(signature)))}`;
}
