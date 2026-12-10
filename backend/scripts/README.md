# MOOD Mandatory Update Rollout Runbook

This directory contains the operator script for publishing a mandatory MOOD release (`v4.1.0`) to Cloud Firestore and notifying all registered Firebase Auth users.

## Prerequisites

- Node.js 18 or newer
- `firebase-admin` installed in your operator environment (e.g., `npm install firebase-admin`)
- Firebase CLI authenticated to the production MOOD project
- A Firebase Admin service account JSON file referenced via `GOOGLE_APPLICATION_CREDENTIALS` or `FIREBASE_SERVICE_ACCOUNT_PATH` (never commit this file to version control)

## 3-Step Operator Runbook

### Step 1: Deploy Firestore Security Rules

Deploy `firestore.rules` so signed-in clients can read `app_config/release` and their own `users/{uid}/notifications/{notificationId}` documents while all client writes to `app_config` and notification creation remain blocked:

```bash
firebase deploy --only firestore:rules
```

### Step 2: Preview the Rollout (`--dry-run`)

Verify the parsed `release-manifest.json` payload and count all registered Firebase Auth users without modifying Firestore or sending emails:

```bash
GOOGLE_APPLICATION_CREDENTIALS="/path/to/service-account.json" \
  node backend/scripts/notify-registered-users-update.mjs --dry-run
```

### Step 3: Execute Live Rollout (`--execute`)

Publish `app_config/release` (enforcing `minRequiredVersionCode: 13`, `mandatory: true`) and create `users/{uid}/notifications/update_v4_1_0` for every registered user:

```bash
GOOGLE_APPLICATION_CREDENTIALS="/path/to/service-account.json" \
  node backend/scripts/notify-registered-users-update.mjs --execute
```

## Optional Features

### Email Broadcast via Resend

To also send the Indonesian mandatory update announcement email to every active registered user with an email address, provide both `RESEND_API_KEY` and `EMAIL_FROM` when running `--execute`:

```bash
GOOGLE_APPLICATION_CREDENTIALS="/path/to/service-account.json" \
RESEND_API_KEY="re_your_api_key" \
EMAIL_FROM="MOOD <updates@yourdomain.com>" \
  node backend/scripts/notify-registered-users-update.mjs --execute
```

### Export Registered User Emails to CSV

Email export is disabled by default. To export `uid,email,displayName,disabled` to a local CSV file, pass `--export-emails` (or `--export-emails=/path/to/output.csv`):

```bash
GOOGLE_APPLICATION_CREDENTIALS="/path/to/service-account.json" \
  node backend/scripts/notify-registered-users-update.mjs --dry-run --export-emails
```

Delete exported CSV files after use and never commit them or service account credentials to Git.
