# Dream Body

A simple Android fitness log: food photo calorie estimates, daily metrics, exercise demos and a weight chart.

## Install

1. On your Android phone, open the [latest release](https://github.com/tanmaygarg1809/dream-body/releases/latest).
2. Download `dream-body.apk` and open it.
3. Allow installs from your browser if Android asks.

Needs Android 10 or newer.

## Health Connect (Android 14 or newer)

1. In Google Health (Fitbit) or FITTR HART (ring), turn on sharing to Health Connect.
2. In Dream Body, open Settings and tap **Connect and sync**.

Steps, sleep, heart rate and weight (all your history if you allow past data) then update when you open the app.

## Google AI

Create a key at <https://aistudio.google.com/apikey>, paste it into Settings and tap **Test key**.
It powers food estimates and the coach. Never commit the key here.

## Weekly email (one-time setup, about 5 minutes, easiest on a computer)

1. Go to <https://script.google.com>, create a new project and paste in [`email/Code.gs`](email/Code.gs).
2. In Project Settings, set the time zone, then add a script property `SECRET` with a long word you make up.
   Optionally add `GEMINI_KEY` for AI comments in the email.
3. In the editor, choose `createWeeklyTrigger`, press **Run** and approve the permissions.
4. Choose **Deploy > New deployment > Web app**. Execute as **Me**, access **Anyone**. Copy the URL.
5. In the app's Settings, enter your email, the URL and the same secret word, then send a test email.

"Anyone" lets the app reach the script, and the secret word stops other people using it.
Never commit the URL, secret or key here. The email arrives Sundays about 7pm, using data from your last app visit.

## Updating

Versions 1 to 3 used a different signing key each time. Copy your log from Settings, uninstall once, install the new APK and restore.

## Water widget

Open Settings and tap **Add water widget**, or long-press the home screen, choose Widgets and pick Dream Body. Tap **+** to log a 250 ml glass.
