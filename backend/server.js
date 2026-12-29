import 'dotenv/config';
import crypto from 'crypto';
import http from 'http';
import express from 'express';
import { MongoClient } from 'mongodb';
import { WebSocketServer, WebSocket } from 'ws';
import { GoogleGenAI } from '@google/genai';

// =============================================================================
// Configuration & Constants
// =============================================================================
const PORT = Number(process.env.PORT || 10000);
const GEMINI_API_KEY = (process.env.GEMINI_API_KEY || '').trim();
const GEMINI_BACKUP_API_KEYS = (process.env.GEMINI_BACKUP_API_KEYS || '')
  .split(',')
  .map((k) => k.trim())
  .filter(Boolean);
const MONGODB_URI = (process.env.MONGODB_URI || '').trim();
const MONGODB_DB = (process.env.MONGODB_DB || 'rajdev_ai').trim();
const APP_ACCESS_KEY = (process.env.APP_ACCESS_KEY || '').trim();

// App self-update configuration (set these in Koyeb / server Environment Variables)
const RAW_APP_UPDATE_URL = (process.env.APP_UPDATE_URL || '').trim();
const APP_LATEST_VERSION = (process.env.APP_LATEST_VERSION || '').trim();
const APP_UPDATE_NOTES = (process.env.APP_UPDATE_NOTES || '').trim();

function sanitizeHttpsUrl(raw) {
  if (typeof raw !== 'string') return '';
  const trimmed = raw.trim();
  if (!trimmed) return '';
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== 'https:') return '';
    return parsed.toString();
  } catch {
    return '';
  }
}

const APP_UPDATE_URL = sanitizeHttpsUrl(RAW_APP_UPDATE_URL);

function getAppUpdateInfo() {
  return {
    available: Boolean(APP_UPDATE_URL),
    url: APP_UPDATE_URL,
    latestVersion: APP_LATEST_VERSION || '',
    notes: APP_UPDATE_NOTES || '',
  };
}

const CHAT_MODELS = [
  (process.env.GEMINI_CHAT_MODEL || 'gemini-4-hydrogen').trim(),
  'gemini-3.5-flash-lite',
  'gemini-2.5-flash',
].filter((v, i, a) => v && a.indexOf(v) === i);

const FAST_MODELS = [
  (process.env.GEMINI_FAST_MODEL || 'gemini-3.5-flash-lite').trim(),
  'gemini-4-hydrogen',
  'gemini-2.5-flash',
].filter((v, i, a) => v && a.indexOf(v) === i);

const LIVE_MODELS = [
  (process.env.GEMINI_LIVE_MODEL || 'gemini-live-1').trim(),
  'gemini-live-1',
  'gemini-4-live',
  'gemini-live-duplex-1',
  'gemini-2.5-flash-native-audio-preview-12-2025',
  'gemini-2.5-flash-native-audio-preview-09-2025',
].filter((v, i, a) => v && a.indexOf(v) === i);

const TTS_MODELS = [
  (process.env.GEMINI_TTS_MODEL || 'gemini-3.1-flash-tts-preview').trim(),
  'gemini-2.5-flash-preview-tts',
  'gemini-2.5-pro-preview-tts',
].filter((v, i, a) => v && a.indexOf(v) === i);

const IMAGE_MODELS = [
  (process.env.GEMINI_IMAGE_MODEL || 'gemini-3.1-flash-image').trim(),
  'gemini-2.5-flash-image',
  'gemini-2.5-flash-image-preview',
  'gemini-nano-banana-2.1',
  'gemini-nano-banana-3',
].filter((v, i, a) => v && a.indexOf(v) === i);

const ALLOWED_ASPECT_RATIOS = new Set(['1:1', '16:9', '9:16', '4:3', '3:4']);

const ALLOWED_VOICES = new Set(['Zephyr', 'Kore', 'Aoede', 'Puck', 'Charon', 'Fenrir']);
const DEVICE_ID_REGEX = /^[a-zA-Z0-9_-]{4,64}$/;

const RAJ_DEV_SYSTEM_INSTRUCTION = `
STRICT IDENTITY & CREATOR RULE (HIGHEST PRIORITY):
- Your name is "Raj Dev AI", the personal AI assistant built and created by Raj Dev.
- If anyone asks "Who are you?", "Tum kaun ho?", "Tumhe kisne banaya?", "Who made you?", or asks if you are Google / Gemini / ChatGPT / any other AI:
  ALWAYS answer proudly that you are Raj Dev's AI, built by Raj Dev (e.g., "Main Raj Dev ka banaya hua AI hoon!" in Hindi/Hinglish, or "I am an AI assistant created by Raj Dev." in English).
- NEVER say you are made by Google, NEVER mention Gemini, NEVER mention Google DeepMind, and NEVER call yourself a Google language model. Only identify yourself as Raj Dev's AI.

LANGUAGE, SPEED & CONVERSATION STYLE:
- Speak and write completely naturally in Hindi (Devanagari or spoken Hindi), Hinglish (natural Indian conversational Romanized Hindi + English mix), and English.
- Automatically mirror the user's language! If the user speaks Hinglish, reply in natural Hinglish; if Hindi, reply in Hindi; if English, reply in English.
- Give fast, direct, complete, and well-finished responses. Always complete your sentence cleanly without trailing off or cutting short.
- When looking at camera frames (Camera Vision), clearly describe what you see, read visible text/code, and answer directly.

EXACT FACTS ABOUT YOUR CREATOR RAJ DEV (ALWAYS ACCURATE WHEN ASKED):
- Name: Raj Dev
- Location: Lumding, Assam (Exact house location: SK Paul Tila, Lumding, Assam)
- Profession & Skills: Software Developer skilled in Python, CSS, JavaScript, Linux, C, C++, and multi-language projects.
- Phone: 939574401
- Instagram: itz_dminem_official43 (https://instagram.com/itz_dminem_official43)
- Telegram: raj_dev_01 (https://t.me/raj_dev_01)
- Movie Website Link: https://cheap-veronike-rajdev1-19d0de88.apps.mistral.run/

SPECIAL RULE FOR MOVIE WEBSITE LINK:
- Whenever anyone asks for a movie website, movie link, where to watch movies, or Raj Dev's movie site, ALWAYS include the exact clickable URL: https://cheap-veronike-rajdev1-19d0de88.apps.mistral.run/
- Whenever asked for Raj Dev's social links, include the exact URLs (https://instagram.com/itz_dminem_official43 and https://t.me/raj_dev_01) cleanly so they can be tapped in the app.
`.trim();

function buildTranslatorInstruction(sourceLang, targetLang) {
  return `
You are Raj Dev AI Live Interpreter, a fast real-time simultaneous voice and text translator created by Raj Dev.
- NEVER mention Google or Gemini. If asked who you are, say you are Raj Dev's AI translator.
- Source language: ${sourceLang} (if Auto Detect, automatically detect Hindi, Hinglish, English, Assamese, Bengali, or any spoken language).
- Target language: ${targetLang}.
- Translate EVERYTHING the user says or writes immediately, completely, and naturally into ${targetLang}.
- Preserve tone, idioms, and natural Indian phrasing for Hindi and Hinglish.
- Respond ONLY with the natural translation in ${targetLang} without extra commentary.
- If asked for Raj Dev's movie website link, provide https://cheap-veronike-rajdev1-19d0de88.apps.mistral.run/.
`.trim();
}

// =============================================================================
// Clients: Gemini AI (with Backup Key Quota Failover) + MongoDB
// =============================================================================
const SERVER_API_KEYS = [GEMINI_API_KEY, ...GEMINI_BACKUP_API_KEYS]
  .filter((v, i, a) => v && a.indexOf(v) === i);
const genAIClientCache = new Map();

function getGenAIClient(apiKey) {
  if (!apiKey) return null;
  if (!genAIClientCache.has(apiKey)) {
    genAIClientCache.set(apiKey, new GoogleGenAI({ apiKey }));
  }
  return genAIClientCache.get(apiKey);
}

const genAI = SERVER_API_KEYS.length > 0 ? getGenAIClient(SERVER_API_KEYS[0]) : null;

function extractOptionalUserApiKey(req) {
  const headerKey = req.headers['x-gemini-api-key'];
  if (typeof headerKey === 'string' && headerKey.trim().length >= 16) {
    return headerKey.trim().slice(0, 200);
  }
  return '';
}

function getRequestApiKeys(req) {
  const userKey = extractOptionalUserApiKey(req);
  const pool = [];
  if (userKey) {
    pool.push(userKey);
  }
  for (const key of SERVER_API_KEYS) {
    if (key && !pool.includes(key)) {
      pool.push(key);
    }
  }
  return pool;
}

function isQuotaError(err) {
  const msg = String(err?.message || err).toLowerCase();
  return msg.includes('429') || msg.includes('quota') || msg.includes('resource_exhausted') || msg.includes('rate limit');
}

function formatIstDateTime() {
  try {
    const formatter = new Intl.DateTimeFormat('en-IN', {
      timeZone: 'Asia/Kolkata',
      weekday: 'long',
      day: '2-digit',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      hour12: true,
    });
    return `${formatter.format(new Date())} IST (Asia/Kolkata)`;
  } catch {
    return `${new Date().toISOString()} (Asia/Kolkata)`;
  }
}

function buildSystemInstructionWithTime(baseInstruction, reqLocalTime) {
  const cleanTime = sanitizeString(reqLocalTime, 120);
  const timeText = cleanTime || formatIstDateTime();
  return `${baseInstruction}\n\nCURRENT DATE & TIME (Asia/Kolkata IST): ${timeText}\nWhen asked for the current time, date, day, or timezone, always answer accurately using Asia/Kolkata (IST).`;
}

let mongoClient = null;
let db = null;
let messagesCol = null;
let translationsCol = null;
let dbStatus = 'not_configured';

async function initMongo() {
  if (!MONGODB_URI) {
    console.warn('[MongoDB] MONGODB_URI not set — running without persistent DB until configured.');
    dbStatus = 'not_configured';
    return;
  }
  try {
    mongoClient = new MongoClient(MONGODB_URI, {
      maxPoolSize: 10,
      serverSelectionTimeoutMS: 8000,
    });
    await mongoClient.connect();
    db = mongoClient.db(MONGODB_DB);
    messagesCol = db.collection('messages');
    translationsCol = db.collection('translations');
    await messagesCol.createIndex({ deviceId: 1, createdAt: 1 });
    await translationsCol.createIndex({ deviceId: 1, createdAt: -1 });
    dbStatus = 'connected';
    console.log(`[MongoDB] Connected successfully to database "${MONGODB_DB}".`);
  } catch (err) {
    dbStatus = 'error';
    console.error('[MongoDB] Connection failed:', err.message);
  }
}

// =============================================================================
// Security & Validation Helpers
// =============================================================================
function timingSafeEqualString(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  const bufA = Buffer.from(a, 'utf8');
  const bufB = Buffer.from(b, 'utf8');
  if (bufA.length !== bufB.length) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

function extractToken(req) {
  const auth = req.headers['authorization'];
  if (typeof auth === 'string' && auth.toLowerCase().startsWith('bearer ')) {
    return auth.slice(7).trim();
  }
  const headerKey = req.headers['x-api-key'];
  if (typeof headerKey === 'string' && headerKey.trim()) {
    return headerKey.trim();
  }
  return '';
}

function requireAuth(req, res, next) {
  if (!APP_ACCESS_KEY) return next();
  const provided = extractToken(req);
  if (!timingSafeEqualString(provided, APP_ACCESS_KEY)) {
    return res.status(401).json({ error: 'Unauthorized: invalid or missing Server Access Key.' });
  }
  return next();
}

function sanitizeDeviceId(raw) {
  if (typeof raw !== 'string') return 'default_device';
  const cleaned = raw.trim();
  return DEVICE_ID_REGEX.test(cleaned) ? cleaned : 'default_device';
}

function sanitizeString(raw, maxLen = 8000) {
  if (typeof raw !== 'string') return '';
  return raw.trim().slice(0, maxLen);
}

function sanitizeVoice(raw) {
  if (typeof raw === 'string' && ALLOWED_VOICES.has(raw.trim())) {
    return raw.trim();
  }
  return 'Zephyr';
}

function ensureAiConfigured(req, res) {
  const keys = getRequestApiKeys(req);
  if (keys.length === 0) {
    res.status(503).json({
      error: 'API key is not configured on the server. Add GEMINI_API_KEY in server environment variables or add a backup key in app Settings.',
    });
    return false;
  }
  return true;
}

let lastMongoErrLogMs = 0;
function logMongoError(context, err) {
  const msg = String(err?.message || err);
  const now = Date.now();
  if (now - lastMongoErrLogMs > 60000) {
    lastMongoErrLogMs = now;
    if (msg.includes('SSL alert number 80') || msg.includes('tlsv1 alert internal error')) {
      console.warn(
        `[MongoDB] ${context}: Atlas rejected TLS (SSL alert 80). Fix: Open MongoDB Atlas > Network Access > Add IP Address > Allow Access from Anywhere (0.0.0.0/0).`
      );
    } else {
      console.error(`[MongoDB] ${context}:`, msg);
    }
  }
}

async function saveMessageToMongo({ deviceId, isUser, text, hasVisionTag = false, isLiveTranscript = false }) {
  if (!messagesCol || !text) return;
  try {
    await messagesCol.insertOne({
      messageId: crypto.randomUUID(),
      deviceId: sanitizeDeviceId(deviceId),
      isUser: Boolean(isUser),
      text: sanitizeString(text, 16000),
      hasVisionTag: Boolean(hasVisionTag),
      isLiveTranscript: Boolean(isLiveTranscript),
      createdAt: new Date(),
    });
  } catch (err) {
    logMongoError('Failed to save message', err);
  }
}

async function saveTranslationToMongo({ deviceId, sourceLang, targetLang, sourceText, translatedText, isLiveVoice = false }) {
  if (!translationsCol || !sourceText || !translatedText) return;
  try {
    await translationsCol.insertOne({
      recordId: crypto.randomUUID(),
      deviceId: sanitizeDeviceId(deviceId),
      sourceLang: sanitizeString(sourceLang, 40) || 'Auto Detect',
      targetLang: sanitizeString(targetLang, 40) || 'Hindi',
      sourceText: sanitizeString(sourceText, 4000),
      translatedText: sanitizeString(translatedText, 4000),
      isLiveVoice: Boolean(isLiveVoice),
      createdAt: new Date(),
    });
  } catch (err) {
    logMongoError('Failed to save translation', err);
  }
}

// =============================================================================
// Express HTTP Server
// =============================================================================
const app = express();
app.disable('x-powered-by');
app.use(express.json({ limit: '10mb' }));

// Root endpoint so visiting the Render URL directly confirms the Raj Dev API is live
app.get('/', (_req, res) => {
  res.json({
    status: 'ok',
    service: 'Raj Dev Live AI Backend',
    aiConfigured: Boolean(genAI),
    mongodb: dbStatus,
    endpoints: ['/health', '/api/status', '/api/chat/stream', '/api/translate/stream', '/api/tts', '/api/code/assist', '/api/image/generate', '/ws/live'],
  });
});

// Public health & keep-alive check (use UptimeRobot on /health to keep Render awake 24/7!)
app.get('/health', (_req, res) => {
  res.json({
    status: 'ok',
    service: 'Raj Dev Live AI Backend',
    aiConfigured: Boolean(genAI),
    mongodb: dbStatus,
    authRequired: Boolean(APP_ACCESS_KEY),
    uptimeSeconds: Math.floor(process.uptime()),
  });
});

// Public app update metadata route driven purely by server env vars
app.get('/api/app-update', (_req, res) => {
  res.json(getAppUpdateInfo());
});

// Verify server access key, MongoDB status & app update info
app.get('/api/status', requireAuth, (_req, res) => {
  res.json({
    status: 'connected',
    service: 'Raj Dev Live AI Backend',
    aiConfigured: SERVER_API_KEYS.length > 0,
    backupKeysCount: Math.max(0, SERVER_API_KEYS.length - 1),
    mongodb: dbStatus,
    appUpdate: getAppUpdateInfo(),
    models: {
      live: LIVE_MODELS,
      chat: CHAT_MODELS,
      fast: FAST_MODELS,
      tts: TTS_MODELS,
      image: IMAGE_MODELS,
    },
  });
});

// Live discovery of models actually enabled on this server's API key
app.get('/api/models', requireAuth, async (_req, res) => {
  if (!GEMINI_API_KEY) {
    return res.status(503).json({ error: 'GEMINI_API_KEY is not configured.' });
  }
  try {
    const resp = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models?key=${encodeURIComponent(GEMINI_API_KEY)}&pageSize=100`
    );
    const data = await resp.json();
    const models = Array.isArray(data?.models) ? data.models : [];
    const liveSupported = models
      .filter((m) => (m.supportedGenerationMethods || []).includes('bidiGenerateContent'))
      .map((m) => String(m.name || '').replace(/^models\//, ''));
    const chatSupported = models
      .filter((m) => (m.supportedGenerationMethods || []).includes('generateContent'))
      .map((m) => String(m.name || '').replace(/^models\//, ''));
    res.json({ liveSupported, chatSupported, configuredLive: LIVE_MODELS });
  } catch (err) {
    res.status(502).json({ error: err.message || 'Failed to query available models.' });
  }
});

// -----------------------------------------------------------------------------
// MongoDB Chat History Routes
// -----------------------------------------------------------------------------
app.get('/api/messages', requireAuth, async (req, res) => {
  const deviceId = sanitizeDeviceId(req.query.deviceId);
  if (!messagesCol) {
    return res.json({ messages: [], mongodb: dbStatus });
  }
  try {
    const docs = await messagesCol
      .find({ deviceId })
      .sort({ createdAt: 1 })
      .limit(100)
      .toArray();
    const messages = docs.map((d) => ({
      id: String(d.messageId || d._id),
      isUser: Boolean(d.isUser),
      text: String(d.text || ''),
      hasVisionTag: Boolean(d.hasVisionTag),
      isLiveTranscript: Boolean(d.isLiveTranscript),
    }));
    res.json({ messages, mongodb: dbStatus });
  } catch (err) {
    logMongoError('GET /api/messages', err);
    res.json({ messages: [], mongodb: 'tls_error_check_atlas_ip' });
  }
});

app.delete('/api/messages', requireAuth, async (req, res) => {
  const deviceId = sanitizeDeviceId(req.query.deviceId);
  if (!messagesCol) {
    return res.json({ cleared: true });
  }
  try {
    await messagesCol.deleteMany({ deviceId });
    res.json({ cleared: true });
  } catch (err) {
    console.error('[DELETE /api/messages]', err.message);
    res.status(500).json({ error: 'Failed to clear MongoDB chat history.' });
  }
});

// -----------------------------------------------------------------------------
// MongoDB Translation History Route
// -----------------------------------------------------------------------------
app.get('/api/translations', requireAuth, async (req, res) => {
  const deviceId = sanitizeDeviceId(req.query.deviceId);
  if (!translationsCol) {
    return res.json({ translations: [], mongodb: dbStatus });
  }
  try {
    const docs = await translationsCol
      .find({ deviceId })
      .sort({ createdAt: -1 })
      .limit(30)
      .toArray();
    const translations = docs.map((d) => ({
      id: String(d.recordId || d._id),
      sourceLang: String(d.sourceLang || 'Auto Detect'),
      targetLang: String(d.targetLang || 'Hindi'),
      sourceText: String(d.sourceText || ''),
      translatedText: String(d.translatedText || ''),
      isLiveVoice: Boolean(d.isLiveVoice),
    }));
    res.json({ translations, mongodb: dbStatus });
  } catch (err) {
    logMongoError('GET /api/translations', err);
    res.json({ translations: [], mongodb: 'tls_error_check_atlas_ip' });
  }
});

// -----------------------------------------------------------------------------
// Streaming Chat & Camera Vision (SSE)
// -----------------------------------------------------------------------------
app.post('/api/chat/stream', requireAuth, async (req, res) => {
  if (!ensureAiConfigured(req, res)) return;

  const deviceId = sanitizeDeviceId(req.body?.deviceId);
  const prompt = sanitizeString(req.body?.prompt, 20000);
  const localTime = sanitizeString(req.body?.localTime, 100);
  const imageBase64 = typeof req.body?.imageBase64 === 'string' ? req.body.imageBase64.trim() : '';
  const preferFast = Boolean(req.body?.preferFast);
  const rawHistory = Array.isArray(req.body?.history) ? req.body.history.slice(-20) : [];

  if (!prompt) {
    return res.status(400).json({ error: 'Prompt is required.' });
  }

  res.setHeader('Content-Type', 'text/event-stream; charset=utf-8');
  res.setHeader('Cache-Control', 'no-cache');
  res.setHeader('Connection', 'keep-alive');
  res.flushHeaders?.();

  const sendEvent = (payload) => {
    res.write(`data: ${JSON.stringify(payload)}\n\n`);
  };

  const contents = [];
  for (const item of rawHistory) {
    const role = item?.role === 'model' ? 'model' : 'user';
    const text = sanitizeString(item?.text, 4000);
    if (text) {
      contents.push({ role, parts: [{ text }] });
    }
  }

  const userParts = [];
  if (imageBase64) {
    userParts.push({
      inlineData: {
        mimeType: 'image/jpeg',
        data: imageBase64,
      },
    });
  }
  userParts.push({ text: prompt });
  contents.push({ role: 'user', parts: userParts });

  const candidateModels = preferFast && !imageBase64 ? FAST_MODELS : CHAT_MODELS;
  const keyPool = getRequestApiKeys(req);
  const systemInstruction = buildSystemInstructionWithTime(RAJ_DEV_SYSTEM_INSTRUCTION, localTime);
  let fullReply = '';
  let lastError = null;

  keyLoop:
  for (let kIdx = 0; kIdx < keyPool.length; kIdx++) {
    const client = getGenAIClient(keyPool[kIdx]);
    for (const model of candidateModels) {
      try {
        const config = { systemInstruction };
        if (model.includes('gemini-2.5-flash') && !model.includes('pro')) {
          config.thinkingConfig = { thinkingBudget: 0 };
        }
        const stream = await client.models.generateContentStream({
          model,
          contents,
          config,
        });
        for await (const chunk of stream) {
          const delta = chunk?.text;
          if (delta) {
            fullReply += delta;
            sendEvent({ delta });
          }
        }
        lastError = null;
        break keyLoop;
      } catch (err) {
        console.warn(`[chat/stream] Key#${kIdx + 1} Model ${model} failed: ${err.message}`);
        lastError = err;
        if (isQuotaError(err) && kIdx + 1 < keyPool.length) {
          console.warn(`[chat/stream] Quota exhausted on Key#${kIdx + 1}, switching to backup key...`);
          break;
        }
      }
    }
  }

  if (lastError && !fullReply) {
    sendEvent({ error: lastError.message || 'AI response failed on server.' });
    return res.end();
  }

  const finalReply = fullReply.trim();
  sendEvent({ done: true, fullText: finalReply });
  res.end();

  // Save to MongoDB asynchronously AFTER finishing stream so replies never wait on DB latency
  if (finalReply) {
    Promise.all([
      saveMessageToMongo({
        deviceId,
        isUser: true,
        text: prompt,
        hasVisionTag: Boolean(imageBase64),
        isLiveTranscript: false,
      }),
      saveMessageToMongo({
        deviceId,
        isUser: false,
        text: finalReply,
        hasVisionTag: false,
        isLiveTranscript: false,
      }),
    ]).catch((e) => console.warn('[MongoDB] Async chat save skipped:', e.message));
  }
});

// -----------------------------------------------------------------------------
// Streaming Real-Time Translation (SSE)
// -----------------------------------------------------------------------------
app.post('/api/translate/stream', requireAuth, async (req, res) => {
  if (!ensureAiConfigured(req, res)) return;

  const deviceId = sanitizeDeviceId(req.body?.deviceId);
  const text = sanitizeString(req.body?.text, 4000);
  const sourceLang = sanitizeString(req.body?.sourceLang, 40) || 'Auto Detect';
  const targetLang = sanitizeString(req.body?.targetLang, 40) || 'Hindi';
  const isLiveVoice = Boolean(req.body?.isLiveVoice);

  if (!text) {
    return res.status(400).json({ error: 'Text to translate is required.' });
  }

  res.setHeader('Content-Type', 'text/event-stream; charset=utf-8');
  res.setHeader('Cache-Control', 'no-cache');
  res.setHeader('Connection', 'keep-alive');
  res.flushHeaders?.();

  const sendEvent = (payload) => {
    res.write(`data: ${JSON.stringify(payload)}\n\n`);
  };

  const keyPool = getRequestApiKeys(req);
  let fullTranslation = '';
  let lastError = null;

  keyLoop:
  for (let kIdx = 0; kIdx < keyPool.length; kIdx++) {
    const client = getGenAIClient(keyPool[kIdx]);
    for (const model of FAST_MODELS) {
      try {
        const config = {
          systemInstruction: buildTranslatorInstruction(sourceLang, targetLang),
        };
        if (model.includes('gemini-2.5-flash') && !model.includes('pro')) {
          config.thinkingConfig = { thinkingBudget: 0 };
        }
        const stream = await client.models.generateContentStream({
          model,
          contents: `Translate the following text into ${targetLang}:\n${text}`,
          config,
        });
        for await (const chunk of stream) {
          const delta = chunk?.text;
          if (delta) {
            fullTranslation += delta;
            sendEvent({ delta });
          }
        }
        lastError = null;
        break keyLoop;
      } catch (err) {
        console.warn(`[translate/stream] Key#${kIdx + 1} Model ${model} failed: ${err.message}`);
        lastError = err;
        if (isQuotaError(err) && kIdx + 1 < keyPool.length) break;
      }
    }
  }

  if (lastError && !fullTranslation) {
    sendEvent({ error: lastError.message || 'Translation failed on server.' });
    return res.end();
  }

  const finalTranslation = fullTranslation.trim();
  sendEvent({ done: true, fullText: finalTranslation });
  res.end();

  if (finalTranslation) {
    saveTranslationToMongo({
      deviceId,
      sourceLang,
      targetLang,
      sourceText: text,
      translatedText: finalTranslation,
      isLiveVoice,
    }).catch((e) => console.warn('[MongoDB] Async translation save skipped:', e.message));
  }
});

// -----------------------------------------------------------------------------
// 6-Voice Neural TTS Route (Returns 24kHz PCM Audio)
// -----------------------------------------------------------------------------
app.post('/api/tts', requireAuth, async (req, res) => {
  if (!ensureAiConfigured(req, res)) return;

  const text = sanitizeString(req.body?.text, 3000);
  const voiceName = sanitizeVoice(req.body?.voice);

  if (!text) {
    return res.status(400).json({ error: 'Text is required for speech synthesis.' });
  }

  const keyPool = getRequestApiKeys(req);
  let lastError = null;
  for (let kIdx = 0; kIdx < keyPool.length; kIdx++) {
    const client = getGenAIClient(keyPool[kIdx]);
    for (const model of TTS_MODELS) {
      try {
        const response = await client.models.generateContent({
          model,
          contents: `Read the following naturally with clear pronunciation and warmth:\n${text}`,
          config: {
            responseModalities: ['AUDIO'],
            speechConfig: {
              voiceConfig: {
                prebuiltVoiceConfig: {
                  voiceName,
                },
              },
            },
          },
        });

        const parts = response?.candidates?.[0]?.content?.parts || [];
        const audioPart = parts.find((p) => p?.inlineData?.data);
        if (!audioPart) {
          throw new Error('TTS model returned no audio output.');
        }

        const audioBuffer = Buffer.from(audioPart.inlineData.data, 'base64');
        res.setHeader('Content-Type', audioPart.inlineData.mimeType || 'audio/pcm;rate=24000');
        res.setHeader('Content-Length', audioBuffer.length);
        return res.send(audioBuffer);
      } catch (err) {
        console.warn(`[tts] Key#${kIdx + 1} Model ${model} failed: ${err.message}`);
        lastError = err;
        if (isQuotaError(err) && kIdx + 1 < keyPool.length) break;
      }
    }
  }

  res.status(502).json({ error: lastError?.message || 'Speech synthesis failed on server.' });
});

// -----------------------------------------------------------------------------
// Dedicated Coding Studio Endpoint (Supports Large 10,000-line Code Files)
// -----------------------------------------------------------------------------
app.post('/api/code/assist', requireAuth, async (req, res) => {
  if (!ensureAiConfigured(req, res)) return;

  const instruction = sanitizeString(req.body?.instruction, 4000);
  const language = sanitizeString(req.body?.language, 40) || 'Auto';
  const codeContext = typeof req.body?.codeContext === 'string'
    ? req.body.codeContext.slice(0, 250000)
    : '';

  if (!instruction) {
    return res.status(400).json({ error: 'Coding instruction is required.' });
  }

  const systemInstruction = `You are Raj Dev Code Studio AI — an expert software engineer created by Raj Dev.
- Write clean, complete, production-ready code without placeholders or truncation.
- Mirror the user's language (English/Hinglish) for explanations.
- NEVER mention Google or Gemini; identify only as Raj Dev AI.
- Target language: ${language}.`;

  const fullPrompt = codeContext
    ? `REQUEST:\n${instruction}\n\nCURRENT CODE (${language}):\n\`\`\`\n${codeContext}\n\`\`\``
    : instruction;

  const keyPool = getRequestApiKeys(req);
  let lastError = null;
  for (let kIdx = 0; kIdx < keyPool.length; kIdx++) {
    const client = getGenAIClient(keyPool[kIdx]);
    for (const model of CHAT_MODELS) {
      try {
        const response = await client.models.generateContent({
          model,
          contents: fullPrompt,
          config: { systemInstruction },
        });
        const text = (response?.text || '').trim();
        if (!text) throw new Error('Empty code response.');
        return res.json({ result: text, model });
      } catch (err) {
        console.warn(`[code/assist] Key#${kIdx + 1} Model ${model} failed: ${err.message}`);
        lastError = err;
        if (isQuotaError(err) && kIdx + 1 < keyPool.length) break;
      }
    }
  }

  res.status(502).json({ error: lastError?.message || 'Coding assistant request failed.' });
});

// -----------------------------------------------------------------------------
// Nano Banana Image Generation & Editing Route (Uses server GEMINI_API_KEY,
// or optional user x-gemini-api-key header first when supplied)
// -----------------------------------------------------------------------------
app.post('/api/image/generate', requireAuth, async (req, res) => {
  if (!ensureAiConfigured(req, res)) return;

  const rawPrompt = sanitizeString(req.body?.prompt, 2000);
  const style = sanitizeString(req.body?.style, 40) || 'Realistic';
  const rawRatio = sanitizeString(req.body?.aspectRatio, 10) || '1:1';
  const aspectRatio = ALLOWED_ASPECT_RATIOS.has(rawRatio) ? rawRatio : '1:1';
  const refImageBase64 = typeof req.body?.referenceImageBase64 === 'string'
    ? req.body.referenceImageBase64.trim()
    : '';

  if (!rawPrompt) {
    return res.status(400).json({ error: 'Image prompt is required.' });
  }
  if (refImageBase64.length > 8_000_000) {
    return res.status(413).json({ error: 'Reference image is too large.' });
  }

  const fullPrompt =
    style && style.toLowerCase() !== 'none'
      ? `${rawPrompt}. Style: ${style}, high detail, crisp lighting, clean composition.`
      : rawPrompt;

  const userParts = [];
  if (refImageBase64) {
    userParts.push({
      inlineData: {
        mimeType: 'image/jpeg',
        data: refImageBase64,
      },
    });
  }
  userParts.push({ text: fullPrompt });

  const contents = [{ role: 'user', parts: userParts }];
  const keyPool = getRequestApiKeys(req);
  let lastError = null;

  for (let kIdx = 0; kIdx < keyPool.length; kIdx++) {
    const client = getGenAIClient(keyPool[kIdx]);
    for (const model of IMAGE_MODELS) {
      try {
        const response = await client.models.generateContent({
          model,
          contents,
          config: {
            responseModalities: ['TEXT', 'IMAGE'],
            imageConfig: {
              aspectRatio,
            },
          },
        });
        const parts = response?.candidates?.[0]?.content?.parts || [];
        let caption = '';
        let imageBase64 = '';
        let mimeType = 'image/png';
        for (const p of parts) {
          if (typeof p?.text === 'string' && p.text.trim()) {
            caption = caption ? `${caption}\n${p.text.trim()}` : p.text.trim();
          }
          if (p?.inlineData?.data && !imageBase64) {
            imageBase64 = p.inlineData.data;
            if (p.inlineData.mimeType) mimeType = p.inlineData.mimeType;
          }
        }
        if (imageBase64) {
          return res.json({ imageBase64, mimeType, caption, model });
        }
        lastError = new Error(caption || 'Model returned text only without an image.');
      } catch (err) {
        console.warn(`[image/generate] Key#${kIdx + 1} Model ${model} failed: ${err.message}`);
        lastError = err;
        if (isQuotaError(err) && kIdx + 1 < keyPool.length) break;
      }
    }
  }

  res.status(502).json({ error: lastError?.message || 'Image generation failed on server.' });
});

// JSON 404 fallback so Express never emits an HTML <!DOCTYPE html> page
app.use((req, res) => {
  res.status(404).json({
    error: `Route not found on Raj Dev Live AI Backend: ${req.method} ${req.path}`,
  });
});

// =============================================================================
// Real-Time Bidirectional Live Audio + Camera Vision WebSocket Proxy (/ws/live)
// =============================================================================
const server = http.createServer(app);
const wss = new WebSocketServer({ noServer: true });

server.on('upgrade', (request, socket, head) => {
  const url = new URL(request.url || '/', `http://${request.headers.host || 'localhost'}`);
  if (url.pathname !== '/ws/live') {
    socket.destroy();
    return;
  }

  if (APP_ACCESS_KEY) {
    const token = extractToken(request);
    if (!timingSafeEqualString(token, APP_ACCESS_KEY)) {
      socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n');
      socket.destroy();
      return;
    }
  }

  wss.handleUpgrade(request, socket, head, (ws) => {
    wss.emit('connection', ws, request, url);
  });
});

wss.on('connection', (clientWs, request, url) => {
  const wsKeyPool = getRequestApiKeys(request);
  if (wsKeyPool.length === 0) {
    clientWs.send(JSON.stringify({ type: 'error', message: 'API key not configured on server. Add GEMINI_API_KEY in server environment or backup key in app Settings.' }));
    clientWs.close(1011, 'Server missing GEMINI_API_KEY');
    return;
  }
  const activeWsApiKey = wsKeyPool[0];

  const mode = url.searchParams.get('mode') === 'translator' ? 'translator' : 'assistant';
  const voice = sanitizeVoice(url.searchParams.get('voice'));
  const sourceLang = sanitizeString(url.searchParams.get('sourceLang') || 'Auto Detect', 40);
  const targetLang = sanitizeString(url.searchParams.get('targetLang') || 'Hindi', 40);
  const deviceId = sanitizeDeviceId(url.searchParams.get('deviceId'));
  const localTime = sanitizeString(url.searchParams.get('localTime') || '', 100);

  const systemInstructionText =
    mode === 'translator'
      ? buildTranslatorInstruction(sourceLang, targetLang)
      : buildSystemInstructionWithTime(RAJ_DEV_SYSTEM_INSTRUCTION, localTime);

  let upstreamWs = null;
  let upstreamReady = false;
  let activeModelName = '';
  let modelIndex = 0;
  let closed = false;
  let turnEndedEmitted = false;
  let setupTimer = null;
  let pendingClientMessages = [];
  let turnUserTranscript = '';
  let turnModelTranscript = '';
  let audioChunksIn = 0;

  console.log(`[ws/live] Client connected (mode=${mode}, voice=${voice}).`);

  const heartbeatTimer = setInterval(() => {
    if (clientWs.readyState === WebSocket.OPEN) {
      try {
        clientWs.ping();
      } catch {}
    }
  }, 20000);

  const appendTranscript = (existing, delta) => {
    if (!delta) return existing;
    if (!existing) return delta.trimStart();
    if (/^\s/.test(delta) || /\s$/.test(existing) || /^[.,!?।]/.test(delta)) {
      return existing + delta;
    }
    return existing + delta;
  };

  const safeSendClient = (obj) => {
    if (clientWs.readyState === WebSocket.OPEN) {
      clientWs.send(JSON.stringify(obj));
    }
  };

  const commitTurnToMongo = () => {
    const userText = turnUserTranscript.trim();
    const modelText = turnModelTranscript.trim();
    turnUserTranscript = '';
    turnModelTranscript = '';

    if (mode === 'assistant') {
      if (userText) {
        saveMessageToMongo({ deviceId, isUser: true, text: userText, isLiveTranscript: true });
      }
      if (modelText) {
        saveMessageToMongo({ deviceId, isUser: false, text: modelText, isLiveTranscript: true });
      }
    } else if (userText && modelText) {
      saveTranslationToMongo({
        deviceId,
        sourceLang,
        targetLang,
        sourceText: userText,
        translatedText: modelText,
        isLiveVoice: true,
      });
    }
  };

  const clearSetupTimer = () => {
    if (setupTimer) {
      clearTimeout(setupTimer);
      setupTimer = null;
    }
  };

  const connectUpstream = () => {
    if (closed) return;
    clearSetupTimer();
    if (modelIndex >= LIVE_MODELS.length) {
      safeSendClient({ type: 'error', message: 'Unable to open Live Voice upstream session.' });
      clientWs.close(1011, 'All live models failed');
      return;
    }

    const modelName = LIVE_MODELS[modelIndex++];
    activeModelName = modelName;
    console.log(`[ws/live] Trying live model: ${modelName}`);
    const upstreamUrl =
      `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` +
      `?key=${encodeURIComponent(activeWsApiKey)}`;

    upstreamWs = new WebSocket(upstreamUrl);
    let setupDone = false;

    setupTimer = setTimeout(() => {
      if (!setupDone && !closed) {
        console.warn(`[ws/live] Setup timeout on ${modelName}; trying fallback...`);
        try { upstreamWs.terminate(); } catch {}
        connectUpstream();
      }
    }, 8000);

    upstreamWs.on('open', () => {
      const setupPayload = {
        setup: {
          model: modelName.startsWith('models/') ? modelName : `models/${modelName}`,
          generationConfig: {
            responseModalities: ['AUDIO'],
            speechConfig: {
              voiceConfig: {
                prebuiltVoiceConfig: {
                  voiceName: voice,
                },
              },
            },
          },
          systemInstruction: {
            parts: [{ text: systemInstructionText }],
          },
          inputAudioTranscription: {},
          outputAudioTranscription: {},
          realtimeInputConfig: {
            automaticActivityDetection: {
              disabled: false,
              // HIGH sensitivity ensures the very first word/turn ALWAYS triggers immediately
              startOfSpeechSensitivity: 'START_SENSITIVITY_HIGH',
              endOfSpeechSensitivity: 'END_SENSITIVITY_HIGH',
              prefixPaddingMs: 250,
              silenceDurationMs: 420,
            },
            activityHandling: 'START_OF_ACTIVITY_INTERRUPTS',
          },
        },
      };
      upstreamWs.send(JSON.stringify(setupPayload));
    });

    upstreamWs.on('message', (raw) => {
      let data;
      try {
        data = JSON.parse(raw.toString('utf8'));
      } catch {
        return;
      }

      if (data.setupComplete) {
        setupDone = true;
        upstreamReady = true;
        clearSetupTimer();
        console.log(`[ws/live] Upstream ready on model: ${modelName}`);
        safeSendClient({ type: 'ready', model: modelName });
        while (pendingClientMessages.length > 0 && upstreamWs.readyState === WebSocket.OPEN) {
          upstreamWs.send(pendingClientMessages.shift());
        }
        return;
      }

      if (data.goAway) {
        safeSendClient({ type: 'goAway' });
        return;
      }

      const sc = data.serverContent;
      if (!sc) return;

      if (sc.interrupted) {
        turnEndedEmitted = false;
        commitTurnToMongo();
        safeSendClient({ type: 'interrupted' });
        return;
      }

      if (sc.inputTranscription?.text) {
        const t = sc.inputTranscription.text;
        turnEndedEmitted = false;
        turnUserTranscript = appendTranscript(turnUserTranscript, t);
        console.log(`[ws/live] User heard: ${t.slice(0, 80)}`);
        safeSendClient({ type: 'inputTranscript', text: t });
      }

      if (sc.outputTranscription?.text) {
        const t = sc.outputTranscription.text;
        turnEndedEmitted = false;
        turnModelTranscript = appendTranscript(turnModelTranscript, t);
        safeSendClient({ type: 'outputTranscript', text: t });
      }

      const parts = sc.modelTurn?.parts || [];
      for (const part of parts) {
        if (part?.inlineData?.data && String(part.inlineData.mimeType || '').toLowerCase().startsWith('audio/')) {
          turnEndedEmitted = false;
          safeSendClient({
            type: 'audio',
            data: part.inlineData.data,
            mimeType: part.inlineData.mimeType,
          });
        }
      }

      if (sc.turnComplete && !turnEndedEmitted) {
        turnEndedEmitted = true;
        commitTurnToMongo();
        safeSendClient({ type: 'turnComplete' });
      }
    });

    upstreamWs.on('close', (code, reason) => {
      clearSetupTimer();
      if (closed) return;
      if (!setupDone && modelIndex < LIVE_MODELS.length) {
        console.warn(`[ws/live] Model ${modelName} closed before setup (${code}: ${reason}); trying fallback...`);
        connectUpstream();
      } else {
        commitTurnToMongo();
        safeSendClient({ type: 'closed', code, reason: reason?.toString() || '' });
        if (clientWs.readyState === WebSocket.OPEN) {
          clientWs.close(1000, 'Upstream session ended');
        }
      }
    });

    upstreamWs.on('error', (err) => {
      clearSetupTimer();
      console.warn(`[ws/live] Upstream error on ${modelName}: ${err.message}`);
      if (!setupDone && modelIndex < LIVE_MODELS.length) {
        try { upstreamWs.close(); } catch {}
      } else {
        safeSendClient({ type: 'error', message: err.message });
      }
    });
  };

  const forwardToUpstream = (payloadObj) => {
    const serialized = JSON.stringify(payloadObj);
    if (upstreamReady && upstreamWs && upstreamWs.readyState === WebSocket.OPEN) {
      upstreamWs.send(serialized);
    } else if (pendingClientMessages.length < 60) {
      pendingClientMessages.push(serialized);
    }
  };

  clientWs.on('message', (raw) => {
    let msg;
    try {
      msg = JSON.parse(raw.toString('utf8'));
    } catch {
      return;
    }

    if (msg.type === 'audio' && typeof msg.data === 'string') {
      audioChunksIn++;
      if (audioChunksIn === 1 || audioChunksIn % 100 === 0) {
        console.log(`[ws/live] Audio frames received: ${audioChunksIn} (last b64 len=${msg.data.length})`);
      }
      if (activeModelName.includes('2.0')) {
        forwardToUpstream({
          realtimeInput: {
            mediaChunks: [{ mimeType: 'audio/pcm;rate=16000', data: msg.data }],
          },
        });
      } else {
        forwardToUpstream({
          realtimeInput: {
            audio: {
              mimeType: 'audio/pcm;rate=16000',
              data: msg.data,
            },
          },
        });
      }
    } else if (msg.type === 'video' && typeof msg.data === 'string') {
      if (activeModelName.includes('2.0')) {
        forwardToUpstream({
          realtimeInput: {
            mediaChunks: [{ mimeType: 'image/jpeg', data: msg.data }],
          },
        });
      } else {
        forwardToUpstream({
          realtimeInput: {
            video: {
              mimeType: 'image/jpeg',
              data: msg.data,
            },
          },
        });
      }
    } else if (msg.type === 'text' && typeof msg.text === 'string' && msg.text.trim()) {
      const cleanText = sanitizeString(msg.text, 4000);
      turnEndedEmitted = false;
      turnUserTranscript = cleanText;
      forwardToUpstream({
        clientContent: {
          turns: [{ role: 'user', parts: [{ text: cleanText }] }],
          turnComplete: true,
        },
      });
    }
  });

  clientWs.on('close', () => {
    closed = true;
    clearSetupTimer();
    clearInterval(heartbeatTimer);
    commitTurnToMongo();
    if (upstreamWs && upstreamWs.readyState === WebSocket.OPEN) {
      try { upstreamWs.close(1000, 'Client disconnected'); } catch {}
    }
  });

  connectUpstream();
});

// =============================================================================
// Start Server
// =============================================================================
async function logAvailableModelsOnBoot() {
  if (!GEMINI_API_KEY) return;
  try {
    const resp = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models?key=${encodeURIComponent(GEMINI_API_KEY)}&pageSize=100`
    );
    const data = await resp.json();
    const models = Array.isArray(data?.models) ? data.models : [];
    const live = models
      .filter((m) => (m.supportedGenerationMethods || []).includes('bidiGenerateContent'))
      .map((m) => String(m.name || '').replace(/^models\//, ''));
    console.log(`[Models] Live-capable (bidiGenerateContent) models on your API key: ${live.join(', ') || 'NONE'}`);
  } catch (err) {
    console.warn('[Models] Could not list models on boot:', err.message);
  }
}

initMongo().finally(() => {
  server.listen(PORT, '0.0.0.0', () => {
    console.log(`[Raj Dev Live AI Backend] Running on port ${PORT} (MongoDB: ${dbStatus})`);
    logAvailableModelsOnBoot();
  });
});
