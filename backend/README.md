# Raj Dev Live AI — Render + MongoDB Backend

Host this backend on **Render.com** (or Railway / Fly.io / VPS) so your **Raj Dev** Android app stays live **24/7 permanently** with **zero Firebase App Check token errors** and **MongoDB** database storage.

## 1. Create a Free MongoDB Atlas Database
1. Go to https://cloud.mongodb.com and create a free M0 cluster.
2. Under **Database Access**, create a database user + password.
3. Under **Network Access**, add `0.0.0.0/0` so Render can connect.
4. Click **Connect -> Drivers -> Node.js** and copy your `MONGODB_URI` string.

## 2. Deploy to Render.com
1. Push this repo (or just the `backend/` folder) to GitHub.
2. On https://dashboard.render.com, click **New + -> Web Service** (or **Blueprint** using `backend/render.yaml`).
   - **Root Directory**: `backend`
   - **Build Command**: `npm install`
   - **Start Command**: `npm start`
3. Add these **Environment Variables** in Render:
   - `GEMINI_API_KEY`: Your Gemini API key from https://aistudio.google.com/apikey
   - `MONGODB_URI`: Your MongoDB Atlas connection string
   - `MONGODB_DB`: `rajdev_ai`
   - `APP_ACCESS_KEY`: Any strong secret password you choose (keeps your backend private)
4. Click **Deploy** and wait ~1 minute until you get your live URL (e.g., `https://rajdev-live-ai-backend.onrender.com`).

## 3. Keep Render Free Tier Awake 24/7 (Optional)
Create a free monitor on https://uptimerobot.com or https://cron-job.org to ping:
`https://YOUR-RENDER-APP.onrender.com/health` every 10 minutes.

## 4. Connect Your Raj Dev Android App
1. Open the **Raj Dev** app on your phone.
2. Go to the **Raj Dev** tab -> **CLOUD SERVER & MONGODB**.
3. Paste your Render URL (`https://YOUR-RENDER-APP.onrender.com`) and your `APP_ACCESS_KEY`.
4. Tap **Test & Save Connection**.
   - All Live Voice, Camera Vision, Translation, TTS, and Chat History now run 100% through your Render + MongoDB server!
