# TrackCatch Privacy Policy

_Last updated: 3 December 2026_

TrackCatch is a personal Android app that identifies music playing on your phone and saves it to a YouTube Music playlist you choose. It is run by Gareth Jones for personal use and a small number of invited users.

## What TrackCatch accesses

- **Audio:** only after you tap **Catch Song**, for at most 30 seconds. TrackCatch listens to audio playing on your phone (with Android's on-screen permission) or through the microphone. Short clips are sent over an encrypted connection to the TrackCatch server, which forwards them to the music-recognition service (AudD or ACRCloud) to identify the song. Clips are not stored by TrackCatch.
- **Your Google / YouTube account:** when you choose to connect, TrackCatch requests permission to manage your YouTube account (`https://www.googleapis.com/auth/youtube`). It uses this only to list your playlists, create a playlist if you ask, check whether a song is already in the playlist you chose, and add identified songs to it. It does not read, change or delete anything else.

## What is stored, and where

- **On your phone:** your recognition history (song title, artist, album, time) and your settings. Your Google sign-in tokens are stored encrypted with a key held in Android's secure keystore.
- **On the TrackCatch server:** nothing about you is stored. The server only passes recognition requests and Google sign-in requests through, using the app's own API keys.
- TrackCatch has no advertising, analytics or tracking, and does not sell or share your data with anyone except as needed to identify songs (the recognition service) and to update your playlist (Google/YouTube).

## Google API Services

TrackCatch's use of information received from Google APIs adheres to the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), including the Limited Use requirements.

## Your choices

- Tap **Disconnect** in TrackCatch to remove your Google sign-in from the phone, and revoke access at any time at https://myaccount.google.com/permissions.
- Clear your history in TrackCatch → History → Clear history, or uninstall the app to remove everything it stored.

## Contact

theboyjones@gmail.com
