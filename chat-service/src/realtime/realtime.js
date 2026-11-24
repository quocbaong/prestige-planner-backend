const { Server } = require('socket.io');
const { createAdapter } = require('@socket.io/redis-adapter');
const Redis = require('ioredis');
const { randomUUID } = require('node:crypto');
const { redis: redisConfig } = require('../config/environment');
const { database } = require('../config/dependencies');
const { verifyToken } = require('../middleware/auth');
const { log } = require('../observability/logger');
const { participantsProjection } = require('../domain/conversationProjection');

let io;
let pub;
let sub;
let presence;
let timer;
const sockets = new Map();
const pendingPresence = new Set();
const instanceId = randomUUID();
const ttl = 60000;
const maxTimerDelay = 2147483647;
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

async function members(conversationId) {
  const result = await database.query('SELECT user_id FROM conversation_participants WHERE conversation_id=$1 AND left_at IS NULL', [conversationId]);
  return result.rows.map(row => row.user_id);
}
function emitToUser(userId, event, payload) {
  if (io) io.to(`user:${userId}`).emit(event, payload);
}
async function emitConversation(conversationId, event, payload, except) {
  if (!io) return;
  for (const userId of await members(conversationId)) {
    if (userId !== except) io.to(`user:${userId}`).emit(event, payload);
  }
}
async function emitToAiOwner(conversationId, event, payload) {
  if (!io) return;
  const result = await database.query(`SELECT c.ai_owner_id FROM conversations c
    JOIN conversation_participants p ON p.conversation_id=c.id AND p.user_id=c.ai_owner_id
    WHERE c.id=$1 AND c.type='AI_CHAT' AND p.left_at IS NULL`, [conversationId]);
  if (result.rows[0]) io.to(`user:${result.rows[0].ai_owner_id}`).emit(event, payload);
}
async function requestSync(conversationId) {
  await emitConversation(conversationId, 'sync:required', { conversationId });
}
async function emitConversationUpdated(conversationId) {
  if (!io) return;
  const result = await database.query(`SELECT c.id, c.type, c.kind, c.context_type, c.context_id,
    c.stage, c.handling_status, c.topic, c.title, c.vendor_id, c.organizer_id, c.last_message_seq, c.last_message_at,
    c.last_message_preview, c.created_at, p.user_id, p.last_read_seq, p.pinned_at, p.muted,
    ${participantsProjection},
    (SELECT count(*)::int FROM messages m WHERE m.conversation_id=c.id AND m.seq>p.last_read_seq AND m.sender_id<>p.user_id) AS unread_count
    FROM conversations c JOIN conversation_participants p ON p.conversation_id=c.id
    WHERE c.id=$1 AND p.left_at IS NULL`, [conversationId]);
  for (const row of result.rows) {
    const { user_id: userId, ...conversation } = row;
    io.to(`user:${userId}`).emit('conversation:updated', { conversation });
  }
}
async function emitPresence(userId, online, lastSeenAt) {
  const result = await database.query(`SELECT DISTINCT other.user_id FROM conversation_participants mine
    JOIN conversation_participants other ON other.conversation_id=mine.conversation_id
    WHERE mine.user_id=$1 AND mine.left_at IS NULL AND other.left_at IS NULL AND other.user_id<>$1`, [userId]);
  const count = await presence.zcount(`chat:presence:${userId}`, Date.now() + 1, '+inf');
  if ((count > 0) !== online) return;
  for (const row of result.rows) io.to(`user:${row.user_id}`).emit('user:presence', { userId, online, lastSeenAt });
}
function report(error) { log('error', 'realtime.error', { error: error.message }); }
function trackPresence(operation) {
  const task = operation.catch(report);
  pendingPresence.add(task);
  task.finally(() => pendingPresence.delete(task));
}
function ensureTokenValid(socket) {
  if (!socket.connected) return false;
  if (Date.now() < socket.data.exp * 1000) return true;
  socket.emit('auth:error', { code: 'TOKEN_EXPIRED' });
  socket.disconnect();
  return false;
}
function scheduleTokenExpiry(socket) {
  const remaining = socket.data.exp * 1000 - Date.now();
  if (remaining <= 0) { ensureTokenValid(socket); return; }
  socket.data.expiryTimer = setTimeout(() => {
    if (ensureTokenValid(socket)) scheduleTokenExpiry(socket);
  }, Math.min(remaining, maxTimerDelay));
  socket.data.expiryTimer.unref();
}
async function heartbeat(socket) {
  const key = `chat:presence:${socket.data.userId}`;
  const now = Date.now();
  return presence.eval(`redis.call('ZREMRANGEBYSCORE',KEYS[1],'-inf',ARGV[1]);
    local old=redis.call('ZCARD',KEYS[1]); redis.call('ZADD',KEYS[1],ARGV[2],ARGV[3]);
    redis.call('SADD',KEYS[2],ARGV[4]); return old`, 2, key, 'chat:presence:users', now, now + ttl,
  `${instanceId}:${socket.id}`, socket.data.userId);
}
async function disconnectPresence(socket) {
  const userId = socket.data.userId;
  const key = `chat:presence:${userId}`;
  const now = Date.now();
  const changed = await presence.eval(`redis.call('ZREM',KEYS[1],ARGV[1]); redis.call('ZREMRANGEBYSCORE',KEYS[1],'-inf',ARGV[2]);
    if redis.call('ZCARD',KEYS[1])==0 and redis.call('SREM',KEYS[2],ARGV[3])==1 then
      redis.call('SET',KEYS[3],ARGV[2]); return 1 end; return 0`,
  3, key, 'chat:presence:users', `chat:last-seen:${userId}`, `${instanceId}:${socket.id}`, now, userId);
  if (changed) await emitPresence(userId, false, new Date(now).toISOString());
}
async function sweepPresence() {
  for (const userId of await presence.smembers('chat:presence:users')) {
    const now = Date.now();
    const removed = await presence.eval(`redis.call('ZREMRANGEBYSCORE',KEYS[1],'-inf',ARGV[1]);
      if redis.call('ZCARD',KEYS[1])==0 and redis.call('SREM',KEYS[2],ARGV[2])==1 then
      redis.call('SET',KEYS[3],ARGV[1]); return 1 end; return 0`, 3,
    `chat:presence:${userId}`, 'chat:presence:users', `chat:last-seen:${userId}`, now, userId);
    if (removed) await emitPresence(userId, false, new Date(now).toISOString());
  }
}
async function sendPresenceSnapshot(socket) {
  const result = await database.query(`SELECT DISTINCT other.user_id FROM conversation_participants mine
    JOIN conversation_participants other ON other.conversation_id=mine.conversation_id
    WHERE mine.user_id=$1 AND mine.left_at IS NULL AND other.left_at IS NULL AND other.user_id<>$1`, [socket.data.userId]);
  for (const row of result.rows) {
    if (!ensureTokenValid(socket)) return;
    const now = Date.now();
    const [count, lastSeen] = await Promise.all([
      presence.zcount(`chat:presence:${row.user_id}`, now + 1, '+inf'),
      presence.get(`chat:last-seen:${row.user_id}`)
    ]);
    if (!ensureTokenValid(socket)) return;
    socket.emit('user:presence', { userId: row.user_id, online: count > 0,
      lastSeenAt: count > 0 || !lastSeen ? null : new Date(Number(lastSeen)).toISOString() });
  }
}
function refreshPresenceSnapshot(socket) {
  if (socket.data.presenceSnapshotPending || !ensureTokenValid(socket)) return;
  socket.data.presenceSnapshotPending = true;
  trackPresence(sendPresenceSnapshot(socket).finally(() => { socket.data.presenceSnapshotPending = false; }));
}
async function startRealtime(server) {
  pub = new Redis(redisConfig); sub = new Redis(redisConfig); presence = new Redis(redisConfig);
  for (const client of [pub, sub, presence]) client.on('error', report);
  await Promise.all([pub.connect(), sub.connect(), presence.connect()]);
  const origins = [process.env.GATEWAY_CORS_ALLOWED_ORIGINS || 'http://localhost:5173',
    process.env.CHAT_SOCKET_PROXY_ORIGINS || ''].flatMap(value => value.split(',').map(s => s.trim()).filter(Boolean));
  io = new Server(server, { path: '/api/v1/chat/socket', transports: ['websocket'], maxHttpBufferSize: 100000,
    allowRequest: (req, callback) => callback(null, !req.headers.origin || origins.includes(req.headers.origin)) });
  io.adapter(createAdapter(pub, sub));
  io.use(async (socket, next) => {
    try {
      const raw = socket.handshake.auth?.token || socket.handshake.headers?.authorization || socket.handshake.query?.token;
      if (typeof raw !== 'string') throw new Error('missing token');
      const token = raw.replace(/^Bearer\s+/i, '').trim();
      const payload = await verifyToken(token);
      if (payload.typ !== 'access' || !Number.isFinite(payload.exp) ||
          typeof payload.userId !== 'string' || !payload.userId || payload.userId.length > 64) throw new Error('invalid access token');
      socket.data.userId = payload.userId;
      socket.data.exp = payload.exp;
      return next();
    } catch (_) { return next(new Error('AUTHENTICATION_FAILED')); }
  });
  io.on('connection', socket => {
    const userId = socket.data.userId;
    sockets.set(socket.id, socket);
    socket.on('disconnect', () => {
      clearTimeout(socket.data.expiryTimer);
      sockets.delete(socket.id);
      trackPresence(disconnectPresence(socket));
    });
    if (!ensureTokenValid(socket)) return;
    scheduleTokenExpiry(socket);
    socket.join(`user:${userId}`);
    trackPresence(heartbeat(socket).then(previous => {
      if (previous === 0) return emitPresence(userId, true, null);
    }));
    refreshPresenceSnapshot(socket);
    socket.on('presence:ping', () => { if (ensureTokenValid(socket)) trackPresence(heartbeat(socket)); });
    for (const [event, isTyping] of [['typing:start', true], ['typing:stop', false]]) {
      socket.on(event, async data => {
        try {
          if (!ensureTokenValid(socket)) return;
          const id = data?.conversationId;
          if (typeof id !== 'string' || !uuid.test(id)) return;
          const participants = await members(id);
          if (!ensureTokenValid(socket)) return;
          if (!participants.includes(userId)) return;
          for (const recipient of participants) if (recipient !== userId) io.to(`user:${recipient}`).emit('typing', { conversationId: id, userId, isTyping });
        } catch (error) { report(error); }
      });
    }
  });
  timer = setInterval(() => {
    for (const socket of sockets.values()) {
      if (!ensureTokenValid(socket)) continue;
      trackPresence(heartbeat(socket));
      refreshPresenceSnapshot(socket);
    }
    trackPresence(sweepPresence());
  }, ttl / 3);
  timer.unref();
}
async function stopRealtime() {
  clearInterval(timer);
  if (io) await new Promise(resolve => io.close(resolve));
  while (pendingPresence.size) await Promise.all([...pendingPresence]);
  for (const client of [pub, sub, presence]) if (client) client.disconnect();
  io = null;
}
module.exports = { startRealtime, stopRealtime, emitToUser, emitConversation, emitToAiOwner, emitConversationUpdated, requestSync };
