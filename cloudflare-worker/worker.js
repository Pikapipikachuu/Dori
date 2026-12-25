let cachedToken = null;
let cachedExpiry = 0;

function base64Url(input) {
  const bytes = input instanceof Uint8Array ? input : new TextEncoder().encode(input);
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function pemToArrayBuffer(pem) {
  const clean = String(pem || '').replace(/\\n/g, '\n').replace(/-----[^-]+-----/g, '').replace(/\s+/g, '');
  const bin = atob(clean);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return bytes.buffer;
}

function safeStr(val, maxLen = 240) {
  return String(val ?? '').slice(0, maxLen);
}

async function getAccessToken(env) {
  const nowSec = Math.floor(Date.now() / 1000);
  if (cachedToken && nowSec < cachedExpiry - 60) return cachedToken;

  const header = base64Url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
  const claim = base64Url(JSON.stringify({
    iss: env.FCM_CLIENT_EMAIL,
    scope: 'https://www.googleapis.com/auth/firebase.messaging',
    aud: 'https://oauth2.googleapis.com/token',
    exp: nowSec + 3600,
    iat: nowSec
  }));
  const unsigned = `${header}.${claim}`;
  const key = await crypto.subtle.importKey(
    'pkcs8',
    pemToArrayBuffer(env.FCM_PRIVATE_KEY),
    { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' },
    false,
    ['sign']
  );
  const sig = new Uint8Array(await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, new TextEncoder().encode(unsigned)));
  const jwt = `${unsigned}.${base64Url(sig)}`;

  const res = await fetch('https://oauth2.googleapis.com/token', {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: `grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=${jwt}`
  });
  const data = await res.json();
  if (!data.access_token) throw new Error('OAuth failed');
  cachedToken = data.access_token;
  cachedExpiry = nowSec + (data.expires_in || 3600);
  return cachedToken;
}

const CORS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Headers': 'Content-Type, X-Dori-Secret',
  'Access-Control-Allow-Methods': 'POST, OPTIONS'
};

export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') return new Response(null, { status: 204, headers: CORS });
    if (request.method !== 'POST') return new Response('Method Not Allowed', { status: 405, headers: CORS });
    if (!env.DORI_PUSH_SECRET || request.headers.get('X-Dori-Secret') !== env.DORI_PUSH_SECRET) {
      return new Response('Unauthorized', { status: 401, headers: CORS });
    }
    try {
      const payload = await request.json();
      const rawTokens = Array.isArray(payload.tokens)
        ? payload.tokens
        : (payload.token ? [payload.token] : []);
      const tokens = Array.from(new Set(
        rawTokens
          .filter((t) => typeof t === 'string')
          .map((t) => t.trim())
          .filter((t) => t.length > 20)
      ));
      if (!tokens.length) {
        return new Response(JSON.stringify({ ok: false, error: 'Missing token(s)' }), {
          status: 400,
          headers: { ...CORS, 'Content-Type': 'application/json' }
        });
      }

      const msgKind = safeStr(payload.kind || payload.type || 'dori_msg', 32);
      const isStealth = !(payload.stealthNotif === '0' || payload.stealthNotif === false || payload.stealthNotif === 0);
      const dataFields = {
        type: msgKind,
        kind: msgKind,
        roomId: safeStr(payload.roomId, 120),
        msgId: safeStr(payload.msgId, 120),
        senderUid: safeStr(payload.senderUid, 120),
        title: safeStr(payload.title, 120),
        body: safeStr(payload.body, 280),
        preview: safeStr(payload.preview || payload.body, 280),
        tag: safeStr(payload.tag, 80),
        noteId: safeStr(payload.noteId, 32),
        openScreen: safeStr(payload.openScreen || 'notes', 32),
        stealthNotif: isStealth ? '1' : '0'
      };

      const accessToken = await getAccessToken(env);
      const fcmUrl = `https://fcm.googleapis.com/v1/projects/${env.FCM_PROJECT_ID}/messages:send`;

      const results = await Promise.all(tokens.map(async (tok) => {
        const fcmRes = await fetch(fcmUrl, {
          method: 'POST',
          headers: {
            Authorization: `Bearer ${accessToken}`,
            'Content-Type': 'application/json'
          },
          body: JSON.stringify({
            message: {
              token: tok,
              android: { priority: 'HIGH', ttl: '86400s' },
              data: dataFields
            }
          })
        });
        const text = await fcmRes.text().catch(() => '');
        return { ok: fcmRes.ok, status: fcmRes.status, error: fcmRes.ok ? null : text.slice(0, 180) };
      }));

      const sent = results.filter((r) => r.ok).length;
      const failed = results.length - sent;
      const firstErr = results.find((r) => !r.ok)?.error || null;
      return new Response(
        JSON.stringify({ ok: sent > 0, sent, failed, error: sent > 0 ? null : firstErr }),
        {
          status: sent > 0 ? 200 : 502,
          headers: { ...CORS, 'Content-Type': 'application/json' }
        }
      );
    } catch (err) {
      return new Response(JSON.stringify({ ok: false, error: err.message }), {
        status: 500,
        headers: { ...CORS, 'Content-Type': 'application/json' }
      });
    }
  }
};
