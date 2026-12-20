interface Env {
  /**
   * The file Google gives for the account that sends wake-ups, whole. It is put here with
   * `wrangler secret put FCM_KEY`, and is nowhere in this folder. Without it nobody is woken.
   */
  FCM_KEY?: string;
}
