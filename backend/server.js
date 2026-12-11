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
const MONGODB_URI = (process.env.MONGODB_URI || '').trim();
const MONGODB_DB = (process.env.MONGODB_DB || 'rajdev_ai').trim();
const APP_ACCESS_KEY = (process.env.APP_ACCESS_KEY || '').trim();

const CHAT_MODELS = [
  (process.env.GEMINI_CHAT_MODEL || 'gemini-4-hydrogen').trim(),
  (process.env.GEMINI_FAST_MODEL || 'gemini-3.5-flash-lite').trim(),
  'gemini-3.8-flash',
].filter((v, i, a) => v && a.indexOf(v) === i);

const FAST_MODELS = [
  (process.env.GEMINI_FAST_MODEL || 'gemini-3.5-flash-lite').trim(),
  (process.env.GEMINI_CHAT_MODEL || 'gemini-4-hydrogen').trim(),
  'gemini-3.8-flash',
].filter((v, i, a) => v && a.indexOf(v) === i);

const LIVE_MODELS = [
  (process.env.GEMINI_LIVE_MODEL || 'gemini-4-live').trim(),
  'gemini-3.8-live',
  'gemini-3.1-flash-live-preview',
].filter((v, i, a) => v && a.indexOf(v) === i);

const TTS_MODELS = [
  (process.env.GEMINI_TTS_MODEL || 'gemini-3.8-flash-lite-tts').trim(),
  'gemini-3.1-flash-tts-preview',
].filter((v, i, a) => v && a.indexOf(v) === i);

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
// Clients: Gemini AI + MongoDB
// =============================================================================
const genAI = GEMINI_API_KEY ? new GoogleGenAI({ apiKey: GEMINI_API_KEY }) : null;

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

function ensureAiConfigured(res) {
  if (!genAI) {
    res.status(503).json({
      error: 'GEMINI_API_KEY is not configured on this Render server. Add it in Render Environment Variables.',
    });
    return false;
  }
  return true;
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
    console.error('[MongoDB] Failed to save message:', err.message);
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
    console.error('[MongoDB] Failed to save translation:', err.message);
  }
}

// =============================================================================
// Express HTTP Server
// =============================================================================
const app = express();
app.disable('x-powered-by');
app.use(express.json({ limit: '10mb' }));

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

// Verify server access key & MongoDB status
app.get('/api/status', requireAuth, (_req, res) => {
  res.json({
    status: 'connected',
    service: 'Raj Dev Live AI Backend',
    aiConfigured: Boolean(genAI),
    mongodb: dbStatus,
  });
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
    console.error('[GET /api/messages]', err.message);
    res.status(500).json({ error: 'Failed to load chat history from MongoDB.' });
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
    console.error('[GET /api/translations]', err.message);
    res.status(500).json({ error: 'Failed to load translations from MongoDB.' });
  }
});

// -----------------------------------------------------------------------------
// Streaming Chat & Camera Vision (SSE)
// -----------------------------------------------------------------------------
app.post('/api/chat/stream', requireAuth, async (req, res) => {
  if (!ensureAiConfigured(res)) return;

  const deviceId = sanitizeDeviceId(req.body?.deviceId);
  const prompt = sanitizeString(req.body?.prompt, 8000);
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
  let fullReply = '';
  let lastError = null;

  for (const model of candidateModels) {
    try {
      const stream = await genAI.models.generateContentStream({
        model,
        contents,
        config: {
          systemInstruction: RAJ_DEV_SYSTEM_INSTRUCTION,
        },
      });

      for await (const chunk of stream) {
        const delta = chunk?.text;
        if (delta) {
          fullReply += delta;
          sendEvent({ delta });
        }
      }
      lastError = null;
      break;
    } catch (err) {
      console.warn(`[chat/stream] Model ${model} failed: ${err.message}`);
      lastError = err;
    }
  }

  if (lastError && !fullReply) {
    sendEvent({ error: lastError.message || 'AI response failed on server.' });
    return res.end();
  }

  if (fullReply.trim()) {
    await saveMessageToMongo({
      deviceId,
      isUser: true,
      text: prompt,
      hasVisionTag: Boolean(imageBase64),
      isLiveTranscript: false,
    });
    await saveMessageToMongo({
      deviceId,
      isUser: false,
      text: fullReply.trim(),
      hasVisionTag: false,
      isLiveTranscript: false,
    });
  }

  sendEvent({ done: true, fullText: fullReply.trim() });
  res.end();
});

// -----------------------------------------------------------------------------
// Streaming Real-Time Translation (SSE)
// -----------------------------------------------------------------------------
app.post('/api/translate/stream', requireAuth, async (req, res) => {
  if (!ensureAiConfigured(res)) return;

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

  let fullTranslation = '';
  let lastError = null;

  for (const model of FAST_MODELS) {
    try {
      const stream = await genAI.models.generateContentStream({
        model,
        contents: `Translate the following text into ${targetLang}:\n${text}`,
        config: {
          systemInstruction: buildTranslatorInstruction(sourceLang, targetLang),
        },
      });
      for await (const chunk of stream) {
        const delta = chunk?.text;
        if (delta) {
          fullTranslation += delta;
          sendEvent({ delta });
        }
      }
      lastError = null;
      break;
    } catch (err) {
      console.warn(`[translate/stream] Model ${model} failed: ${err.message}`);
      lastError = err;
    }
  }

  if (lastError && !fullTranslation) {
    sendEvent({ error: lastError.message || 'Translation failed on server.' });
    return res.end();
  }

  if (fullTranslation.trim()) {
    await saveTranslationToMongo({
      deviceId,
      sourceLang,
      targetLang,
      sourceText: text,
      translatedText: fullTranslation.trim(),
      isLiveVoice,
    });
  }

  sendEvent({ done: true, fullText: fullTranslation.trim() });
  res.end();
});

// -----------------------------------------------------------------------------
// 6-Voice Neural TTS Route (Returns 24kHz PCM Audio)
// -----------------------------------------------------------------------------
app.post('/api/tts', requireAuth, async (req, res) => {
  if (!ensureAiConfigured(res)) return;

  const text = sanitizeString(req.body?.text, 3000);
  const voiceName = sanitizeVoice(req.body?.voice);

  if (!text) {
    return res.status(400).json({ error: 'Text is required for speech synthesis.' });
  }

  let lastError = null;
  for (const model of TTS_MODELS) {
    try {
      const response = await genAI.models.generateContent({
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
      console.warn(`[tts] Model ${model} failed: ${err.message}`);
      lastError = err;
    }
  }

  res.status(502).json({ error: lastError?.message || 'Speech synthesis failed on server.' });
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

wss.on('connection', (clientWs, _request, url) => {
  if (!GEMINI_API_KEY) {
    clientWs.send(JSON.stringify({ type: 'error', message: 'GEMINI_API_KEY not configured on Render server.' }));
    clientWs.close(1011, 'Server missing GEMINI_API_KEY');
    return;
  }

  const mode = url.searchParams.get('mode') === 'translator' ? 'translator' : 'assistant';
  const voice = sanitizeVoice(url.searchParams.get('voice'));
  const sourceLang = sanitizeString(url.searchParams.get('sourceLang') || 'Auto Detect', 40);
  const targetLang = sanitizeString(url.searchParams.get('targetLang') || 'Hindi', 40);
  const deviceId = sanitizeDeviceId(url.searchParams.get('deviceId'));

  const systemInstructionText =
    mode === 'translator'
      ? buildTranslatorInstruction(sourceLang, targetLang)
      : RAJ_DEV_SYSTEM_INSTRUCTION;

  let upstreamWs = null;
  let upstreamReady = false;
  let modelIndex = 0;
  let closed = false;
  let pendingClientMessages = [];
  let turnUserTranscript = '';
  let turnModelTranscript = '';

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

  const connectUpstream = () => {
    if (closed) return;
    if (modelIndex >= LIVE_MODELS.length) {
      safeSendClient({ type: 'error', message: 'Unable to open Live Voice upstream session.' });
      clientWs.close(1011, 'All live models failed');
      return;
    }

    const modelName = LIVE_MODELS[modelIndex++];
    const upstreamUrl =
      `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` +
      `?key=${encodeURIComponent(GEMINI_API_KEY)}`;

    upstreamWs = new WebSocket(upstreamUrl);
    let setupDone = false;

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
              startOfSpeechSensitivity: 'START_SENSITIVITY_LOW',
              endOfSpeechSensitivity: 'END_SENSITIVITY_LOW',
              prefixPaddingMs: 100,
              silenceDurationMs: 550,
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
        commitTurnToMongo();
        safeSendClient({ type: 'interrupted' });
        return;
      }

      if (sc.inputTranscription?.text) {
        const t = sc.inputTranscription.text;
        turnUserTranscript = turnUserTranscript ? `${turnUserTranscript} ${t}` : t;
        safeSendClient({ type: 'inputTranscript', text: t });
      }

      if (sc.outputTranscription?.text) {
        const t = sc.outputTranscription.text;
        turnModelTranscript = turnModelTranscript ? `${turnModelTranscript} ${t}` : t;
        safeSendClient({ type: 'outputTranscript', text: t });
      }

      const parts = sc.modelTurn?.parts || [];
      for (const part of parts) {
        if (part?.inlineData?.data && String(part.inlineData.mimeType || '').toLowerCase().startsWith('audio/')) {
          safeSendClient({
            type: 'audio',
            data: part.inlineData.data,
            mimeType: part.inlineData.mimeType,
          });
        }
      }

      if (sc.turnComplete || sc.generationComplete) {
        commitTurnToMongo();
        safeSendClient({ type: 'turnComplete' });
      }
    });

    upstreamWs.on('close', (code, reason) => {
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
    } else if (pendingClientMessages.length < 30) {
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
      forwardToUpstream({
        realtimeInput: {
          audio: {
            mimeType: 'audio/pcm;rate=16000',
            data: msg.data,
          },
        },
      });
    } else if (msg.type === 'video' && typeof msg.data === 'string') {
      forwardToUpstream({
        realtimeInput: {
          video: {
            mimeType: 'image/jpeg',
            data: msg.data,
          },
        },
      });
    } else if (msg.type === 'text' && typeof msg.text === 'string' && msg.text.trim()) {
      const cleanText = sanitizeString(msg.text, 4000);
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
initMongo().finally(() => {
  server.listen(PORT, '0.0.0.0', () => {
    console.log(`[Raj Dev Live AI Backend] Running on port ${PORT} (MongoDB: ${dbStatus})`);
  });
});
