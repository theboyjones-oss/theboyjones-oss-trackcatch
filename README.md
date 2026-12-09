# TrackCatch

Privacy policy: [PRIVACY.md](PRIVACY.md)

Native Android app (Kotlin, Android 10+) that identifies music playing on your phone and saves it to a YouTube Music playlist.

Tap **Catch Song** in the app or on the home-screen widget. TrackCatch then:

1. Listens for up to **30 seconds**, either to other apps' playback (AudioPlaybackCapture) or through the microphone.
2. Sends a 12-second clip for recognition **every 5 seconds**, and stops as soon as it gets a confident match.
3. Gets the title, artist and album, then finds the YouTube Music version of the song. It prefers the official audio track that YouTube Music plays, rather than live versions, covers or lyric videos.
4. Checks whether the song is already in your chosen playlist. It matches by exact video and also by same title and artist, so a different upload of the same song doesn't count as new.
5. Adds the song if it isn't there, then shows the result in the app, a notification and the widget, and records it in History.

---

## What's in the project

| Area | Status | Where |
|---|---|---|
| Big Catch Song button with 30 s countdown ring | Done | `MainActivity.kt`, `Ui.kt` |
| Home-screen widget: **Identify Song** (asks before saving, with a Save button on the notification) and **Catch Song**, or Stop while listening | Done | `CatchWidgetProvider.kt`, `CatchActivity.kt` |
| Playback capture through the MediaProjection consent screen | Done | `CatchActivity.kt`, `Audio.kt` |
| Microphone fallback, automatic when captured phone audio is silent | Done | `CatchService.kt` |
| Microphone-only mode | Done | Main screen, under "Listen via" |
| Foreground service with live countdown notification and a Stop button | Done | `CatchService.kt` |
| Recognition through your own backend, with no provider key in the APK | Done | `Audio.kt` (`Recognizer`), `backend/` |
| Google sign-in (Authorization Code + PKCE, with the client secret kept on the backend) | Done | `YouTube.kt` (`YouTubeAuth`), `backend/` |
| Sign-in tokens stored encrypted with an Android Keystore key | Done | `Core.kt` (`SecureStore`) |
| Pick one of your playlists, or create a new one | Done | `Screens.kt` (`PlaylistActivity`) |
| Duplicate protection | Done | `YouTubeApi.playlistContains` |
| Recognition history (last 300) | Done | `Core.kt` (`History`), `HistoryActivity` |
| Success and failure notifications, with "Open in YouTube Music" | Done | `CatchService.finishWith` |
| Dark black / deep green / bright green theme | Done | `res/values/styles.xml`, `Ui.kt` |
| Finds the best version of each song (prefers the "Artist - Topic" official audio) | Done | `YouTubeApi.findSong` |
| **Identify Song** button: identifies only, then asks "Save this song?" (dialog, result-card button, or notification action) | Done | `MainActivity.askSave`, `Save.kt` |

The app uses only the Android framework, with no AndroidX libraries, so the build is small and has few things that can break.

---

## Setup (one-off, about 20 minutes)

You need four things: a recognition account, a small backend that keeps secret keys off the phone, a Google Cloud project for YouTube sign-in, and the GitHub repo that builds the APK.

### 1. Recognition account (pick one)

**AudD (simplest, recommended)**
1. Sign up at https://dashboard.audd.io and copy your **API token**.
2. AudD is the simplest to set up.

**ACRCloud (alternative)**
1. Sign up at https://console.acrcloud.com.
2. Create an **Audio & Video Recognition** project with the *ACRCloud Music* bucket, using audio source "Recorded audio".
3. Copy the **Host** (e.g. `identify-eu-west-1.acrcloud.com`), the **Access Key** and the **Access Secret**.
4. ACRCloud often returns the YouTube video ID directly, which saves one of your daily YouTube searches on each catch.

Each catch makes up to 6 recognition requests, and fewer when it matches early. Check the provider's current pricing.

### 2. Backend (Supabase Edge Function)

The function is in `backend/supabase/functions/trackcatch/index.ts`. It:
- holds your recognition key as a server secret, and forwards audio clips to AudD or ACRCloud;
- holds your Google client secret, and handles Google sign-in and token refreshes for the app;
- provides the HTTPS redirect address Google requires, and sends you back into the app after sign-in.

**Option A: Supabase dashboard (no tools needed)**
1. In https://supabase.com/dashboard, open a project. Create a free one, e.g. `trackcatch`.
2. Go to **Edge Functions → Deploy a new function → Via Editor**.
3. Name it `trackcatch` and paste in the contents of `index.ts`.
4. Open the function's settings and turn **"Enforce JWT verification" OFF**. Google's redirect can't carry a Supabase login token.
5. Go to **Edge Functions → Secrets** and add:
   - `AUDD_API_TOKEN` = your AudD token
     *or, for ACRCloud:* `RECOGNITION_PROVIDER` = `acrcloud`, plus `ACR_HOST`, `ACR_ACCESS_KEY`, `ACR_ACCESS_SECRET`
   - `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET`, which you'll get in step 3
   - `TRACKCATCH_APP_KEY` = any long random phrase. This is optional but recommended, because it stops strangers using your quota.
6. Your backend URL is `https://<project-ref>.supabase.co/functions/v1/trackcatch`.
   Check it by opening `<backend URL>/health` with the app key, or use **Test backend** in the app.

**Option B: Supabase CLI**
```bash
cd backend
supabase login
supabase link --project-ref <project-ref>
supabase secrets set AUDD_API_TOKEN=xxxx TRACKCATCH_APP_KEY=some-long-phrase \
  GOOGLE_CLIENT_ID=xxxx.apps.googleusercontent.com GOOGLE_CLIENT_SECRET=xxxx
supabase functions deploy trackcatch --no-verify-jwt
```

### 3. Google Cloud (YouTube sign-in)

1. Go to https://console.cloud.google.com and create a project called **TrackCatch**.
2. Open **APIs & Services → Library**, search for **YouTube Data API v3** and click **Enable**.
3. Open **Google Auth Platform**. This is also labelled the "OAuth consent screen".
   - Click **Get started**. Enter the app name TrackCatch and your email, choose **External** as the audience, and finish.
   - Under **Data access → Add or remove scopes**, add `https://www.googleapis.com/auth/youtube` and save.
   - Under **Audience → Test users**, add the Gmail address of every person who'll use the app, including yourself. You can add up to 100.
4. Under **Clients → Create client**, choose **Web application**. It's deliberately not "Android", because your backend does the token exchange.
   - **Authorised redirect URI**: `https://<project-ref>.supabase.co/functions/v1/trackcatch/oauth-callback`. The app's Settings screen shows this so you can copy it.
   - Click **Create**, then copy the **Client ID** and **Client secret**.
5. Add both values to Supabase **Edge Functions → Secrets** as `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET`. The secret never goes in the app.

**Weekly sign-in:** while the app's status is "Testing", Google ends sign-ins after 7 days, so each user taps **Connect** again once a week. To stop that, go to **Audience** and click **Publish app**. You don't need Google's review for this. Users will then see "Google hasn't verified this app" when they sign in; they tap **Advanced → Go to TrackCatch**. Unverified apps are limited to 100 users.

**Daily allowance:** the YouTube API gives your Google project 10,000 units a day, plus about 100 searches a day. Each catch uses one search plus about 52 units, so the app can handle **about 100 saved songs a day across all users**. The allowance resets at 8am UK time. If you need more, you can request it under **APIs & Services → YouTube Data API v3 → Quotas**.

### 4. GitHub build### 4. GitHub build (same pattern as your other Android apps)

1. Create a new repo, e.g. `theboyjones-oss/trackcatch`, and upload this whole folder. Include the hidden `.github` folder.
2. Go to **Settings → Secrets and variables → Actions**.
   - **Secrets** tab: add `SIGNING_KEYSTORE_B64` and `SIGNING_PASSWORD`, using the values in the separate *TrackCatch signing secrets.txt* file. They make every build install over the previous one.
   - **Variables** tab (optional): add `TRACKCATCH_BACKEND_URL`. It's built in as the default, so you won't need to type it on the phone.
3. Every push to `main` builds the APK and publishes it as a release. The direct link to the latest APK is:
   `https://github.com/theboyjones-oss/trackcatch/releases/latest/download/TrackCatch.apk`

### 5. On the phone

1. Install the APK, then open TrackCatch → **Settings**. Check or enter the backend URL and the app key, then tap **Test backend**. It should say "Google sign-in ready".
2. On the main screen, tap **Connect** next to YouTube Music, choose your Google account and approve. You'll come back to the app automatically.
3. Choose an existing playlist, or create one ("Songs I've Discovered" is suggested). Playlists are shared between YouTube and YouTube Music.
4. If Google says your account needs a channel, open the YouTube app, tap your profile and choose **Create a channel**. Then try again.
5. Long-press the home screen → Widgets → **TrackCatch** to add the Catch Song widget.

---

## Updating

TrackCatch checks this repo's GitHub releases when you open it, at most every 6 hours. When a newer build exists, a banner offers **Install**. Settings also has **Check for updates**. The first time, Android asks you to allow installs from TrackCatch. After that, each update shows Android's normal "Update this app?" screen.

## Exporting to Spotify

Tap **Export playlist for Spotify** on the main screen. Spotify can't import files itself, so the export is made for free transfer sites such as https://www.tunemymusic.com or https://soundiiz.com:
- **Save CSV file** saves `Track name, Artist name, Album`. On the transfer site, choose *From file* as the source and Spotify as the destination.
- **Share as text** sends an "Artist - Title" list you can paste into the site's *text* import.

The export uses TrackCatch's own clean song details where it has them. For songs added some other way, it tidies the YouTube title, removing "(Official Video)" and similar.

## Using it, and Android's limits

- **Phone audio mode** shows Android's "start recording or casting?" consent screen on every catch. Android requires this and offers no "remember" option. If you're asked what to share, choose **Entire screen**. TrackCatch only records audio and never captures images.
- Some apps block playback capture. If they do, TrackCatch receives silence, so after about 3 seconds it **switches to the microphone automatically** and tells you. The microphone can't hear audio playing through headphones.
- **Microphone mode** skips the consent screen. It's best for music in the room, or when the phone speaker is playing.
- Tapping the button or widget again while listening stops the catch. The notification also has a Stop button.
- Audio is captured only after you tap, and stops on a match, a stop, or after 30 seconds. Clips go only to your backend and then to your recognition provider. Nothing is stored on the server.

## Project layout

```
app/src/main/java/com/trackcatch/app/
  MainActivity.kt         main screen
  CatchActivity.kt        invisible launcher: permissions + capture consent, starts the service
  CatchService.kt         30 s listen / identify / save loop, notifications
  Audio.kt                AudioRecord capture (playback or mic), 16 kHz WAV, Recognizer client
  YouTube.kt              Google sign-in + YouTube Data API (playlists, song search, duplicate check, add)
  Core.kt                 settings, encrypted token store, HTTP, history, live state
  Screens.kt              playlist picker, history, settings screens
  CatchWidgetProvider.kt  home-screen widget
  AuthCallbackActivity.kt receives the Google sign-in result
backend/supabase/functions/trackcatch/index.ts   recognition proxy + Google sign-in
.github/workflows/build-apk.yml                  CI build + signed release
```
