import { createHmac } from 'node:crypto';

const unavailable = () => Object.assign(new Error('The media relay is unavailable. Check the cloud relay configuration and try again.'), { status: 503 });

// Long-lived provider keys never leave the server. Clients receive expiring credentials only.
export function createIceProvider({
  turnUrl = process.env.TURN_URL, turnSecret = process.env.TURN_SECRET,
  cloudflareKeyId = process.env.CLOUDFLARE_TURN_KEY_ID,
  cloudflareApiToken = process.env.CLOUDFLARE_TURN_API_TOKEN,
  requireTurn = process.env.REQUIRE_TURN === 'true',
  forceRelay = process.env.FORCE_RELAY === 'true',
  now = Date.now, fetchImpl = fetch
} = {}) {
  if (Boolean(turnUrl) !== Boolean(turnSecret)) throw new Error('Set both TURN_URL and TURN_SECRET');
  if (Boolean(cloudflareKeyId) !== Boolean(cloudflareApiToken)) throw new Error('Set both Cloudflare TURN credentials');
  if (turnUrl && cloudflareKeyId) throw new Error('Configure one TURN provider, not both');
  if (turnUrl && !/^turns?:[^\s]+$/.test(turnUrl)) throw new Error('TURN_URL must use turn: or turns:');
  const configured = Boolean(turnUrl || cloudflareKeyId);
  if ((requireTurn || forceRelay) && !configured) throw new Error('A TURN provider is required for this deployment');
  const cache = new Map();
  const pending = new Map();

  function validate(payload) {
    if (!Array.isArray(payload?.iceServers) || payload.iceServers.length > 10) throw unavailable();
    let hasRelay = false;
    const servers = payload.iceServers.map(server => {
      const urls = typeof server.urls === 'string' ? [server.urls] : server.urls;
      if (!Array.isArray(urls) || urls.length === 0 || urls.length > 15 ||
          urls.some(url => typeof url !== 'string' || url.length > 1024 || !/^(stun|turn|turns):[^\s]+$/.test(url))) throw unavailable();
      const result = { urls };
      if (urls.some(url => /^turns?:/.test(url))) {
        if (typeof server.username !== 'string' || !server.username || server.username.length > 2048 ||
            typeof server.credential !== 'string' || !server.credential || server.credential.length > 2048) throw unavailable();
        result.username = server.username; result.credential = server.credential; hasRelay = true;
      }
      return result;
    });
    if (!hasRelay) throw unavailable();
    return servers;
  }

  async function cloudflare(deviceId) {
    for (const [key, entry] of cache) if (entry.until <= now()) cache.delete(key);
    if (cache.has(deviceId)) return cache.get(deviceId).servers;
    if (pending.has(deviceId)) return pending.get(deviceId);
    const task = (async () => {
      try {
        const response = await fetchImpl(`https://rtc.live.cloudflare.com/v1/turn/keys/${encodeURIComponent(cloudflareKeyId)}/credentials/generate-ice-servers`, {
          method: 'POST', redirect: 'error', signal: AbortSignal.timeout(8000),
          headers: { Authorization: `Bearer ${cloudflareApiToken}`, 'Content-Type': 'application/json' },
          body: JSON.stringify({ ttl: 3600 })
        });
        if (!response.ok) throw unavailable();
        const servers = validate(await response.json());
        // Refresh with 30 minutes remaining, longer than the maximum 10-minute session.
        cache.set(deviceId, { servers, until: now() + 1_800_000 });
        return servers;
      } catch { throw unavailable(); }
      finally { pending.delete(deviceId); }
    })();
    pending.set(deviceId, task);
    return task;
  }

  return {
    configured,
    forget(deviceId) { cache.delete(deviceId); },
    async get(deviceId) {
      let iceServers;
      if (cloudflareKeyId) iceServers = await cloudflare(deviceId);
      else {
        iceServers = [{ urls: ['stun:stun.l.google.com:19302'] }];
        if (turnUrl) {
          const username = `${Math.floor(now() / 1000) + 3600}:${deviceId}`;
          iceServers.push({ urls: [turnUrl], username,
            credential: createHmac('sha1', turnSecret).update(username).digest('base64') });
        }
      }
      return { iceServers, relayConfigured: configured, iceTransportPolicy: forceRelay ? 'relay' : 'all' };
    }
  };
}
