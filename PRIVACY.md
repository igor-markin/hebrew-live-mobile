# Privacy and data flow (Android)

## What runs where

Speech recognition and translation run on the phone. There is no cloud recognition or
translation, no account, no analytics and no crash reporting. The only network traffic is
downloading model files when you press their buttons: the translator's small Hebrew and the Russian models from
Mozilla's server (about 23 MB and 47 MB), the big Hebrew model from GitHub (igor-markin/tirgum-models, about 242 MB)
and the English/Russian recognizers from Hugging Face (about 670 MB and 71 MB). The app only shows text: it plays
nothing into a call and sends no voice anywhere.

## What the app keeps on the phone

| What | Where | When |
| --- | --- | --- |
| Transcripts, translations, timings, events (`*.jsonl`) | the app's own folder (`Android/data/com.markin.hebrewlive/files/sessions`) | every session |
| Raw audio of a session (`*.wav`) | the same folder | on by default, a switch in settings |
| Call recordings (Opus) | `Recordings/HebrewLive` in shared storage, or the app's folder if that fails | when recording is on |
| Downloaded models | `Android/data/com.markin.hebrewlive/files/bergamot` (translator), `files/models` (recognizer) | after download |

Call recordings in shared storage can be read by other apps that have access to your audio
files. These records can contain very sensitive conversations even though the app never
sends them anywhere.

Nothing is backed up by Android (`allowBackup=false`).

## Call log and contacts

With the call-log permission the app looks up the caller's name to label a call in its
history. It reads the log at the moment it shows the call; phone numbers are not stored by
the app.

## Sharing

The app sends nothing by itself. "Share text" and "Send journal" open Android's share sheet,
and only what you pick there leaves the phone.

## Deleting

Delete a call from the history in the app, or clear the app's storage in Android settings.
Uninstalling removes the app's folder; recordings in `Recordings/HebrewLive` stay until you
delete them.

## Recording calls is your responsibility

The law on recording calls differs by country. In Israel a participant may record a call
without telling the other side; elsewhere you may need consent.
