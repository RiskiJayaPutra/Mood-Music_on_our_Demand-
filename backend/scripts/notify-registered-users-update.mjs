#!/usr/bin/env node
/**
 * MOOD v4.1.0 Mandatory Update Rollout & User Notification Broadcaster
 *
 * Publishes the mandatory release policy to Cloud Firestore (`app_config/release`),
 * delivers per-user update notices (`users/{uid}/notifications/update_v4_1_0`) across
 * all registered Firebase Auth accounts, and optionally sends update emails via Resend
 * or exports registered user emails to CSV when explicitly requested.
 *
 * Security:
 * - Never hardcodes credentials. Reads `GOOGLE_APPLICATION_CREDENTIALS` or
 *   `FIREBASE_SERVICE_ACCOUNT_PATH` from the environment.
 * - Defaults to `--dry-run` so no writes or emails occur unless `--execute` is passed.
 */

import fs from "node:fs";
import path from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { initializeApp, applicationDefault, cert } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, FieldValue } from "firebase-admin/firestore";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const REPO_ROOT = path.resolve(__dirname, "..", "..");
const MANIFEST_PATH = path.join(REPO_ROOT, "release-manifest.json");
const NOTIFICATION_DOC_ID = "update_v4_1_0";
const FIRESTORE_BATCH_LIMIT = 400;
const RESEND_API_URL = "https://api.resend.com/emails";
const EMAIL_THROTTLE_MS = 220;

function parseArgs(argv) {
  const flags = {
    execute: false,
    dryRun: true,
    exportEmailsPath: null,
  };

  for (const arg of argv) {
    if (arg === "--execute") {
      flags.execute = true;
      flags.dryRun = false;
    } else if (arg === "--dry-run") {
      flags.execute = false;
      flags.dryRun = true;
    } else if (arg === "--export-emails") {
      flags.exportEmailsPath = path.resolve(process.cwd(), "registered-users-emails.csv");
    } else if (arg.startsWith("--export-emails=")) {
      const target = arg.slice("--export-emails=".length).trim();
      if (!target) {
        throw new Error("--export-emails= requires a non-empty file path.");
      }
      flags.exportEmailsPath = path.resolve(process.cwd(), target);
    } else if (arg === "--help" || arg === "-h") {
      printUsage();
      process.exit(0);
    } else {
      throw new Error(`Unknown argument: ${arg}`);
    }
  }

  return flags;
}

function printUsage() {
  console.log(`Usage:
  node backend/scripts/notify-registered-users-update.mjs [options]

Options:
  --dry-run                  Preview rollout and count registered users (default).
  --execute                  Write app_config/release, create per-user notifications,
                             and send Resend emails if RESEND_API_KEY + EMAIL_FROM are set.
  --export-emails[=FILE]     Export registered user emails to CSV (default: ./registered-users-emails.csv).
  --help, -h                 Show this help text.

Environment Variables:
  GOOGLE_APPLICATION_CREDENTIALS   Path to Firebase Admin service account JSON (standard ADC).
  FIREBASE_SERVICE_ACCOUNT_PATH    Alternative path to Firebase Admin service account JSON.
  RESEND_API_KEY                   Optional Resend API key to send update emails on --execute.
  EMAIL_FROM                       Optional sender address (e.g. "MOOD <updates@example.com>").
`);
}

function loadReleaseManifest() {
  if (!fs.existsSync(MANIFEST_PATH)) {
    throw new Error(`Release manifest not found at ${MANIFEST_PATH}`);
  }
  const raw = fs.readFileSync(MANIFEST_PATH, "utf8");
  const manifest = JSON.parse(raw);

  if (
    typeof manifest.versionCode !== "number" ||
    manifest.versionCode <= 0 ||
    typeof manifest.versionName !== "string" ||
    !manifest.versionName.trim() ||
    typeof manifest.downloadUrl !== "string" ||
    !manifest.downloadUrl.startsWith("https://")
  ) {
    throw new Error("release-manifest.json is missing required valid fields.");
  }

  return {
    versionCode: manifest.versionCode,
    versionName: manifest.versionName.trim(),
    minRequiredVersionCode:
      typeof manifest.minRequiredVersionCode === "number"
        ? manifest.minRequiredVersionCode
        : manifest.versionCode,
    mandatory: Boolean(manifest.mandatory ?? true),
    title: String(manifest.title ?? `Pembaruan Wajib MOOD v${manifest.versionName}`).trim(),
    message: String(manifest.message ?? "").trim(),
    releaseNotes: String(manifest.releaseNotes ?? "").trim(),
    downloadUrl: manifest.downloadUrl.trim(),
  };
}

function initFirebaseAdmin() {
  const explicitPath =
    process.env.FIREBASE_SERVICE_ACCOUNT_PATH?.trim() ||
    process.env.GOOGLE_APPLICATION_CREDENTIALS?.trim();

  if (explicitPath) {
    const resolved = path.resolve(explicitPath);
    if (!fs.existsSync(resolved)) {
      throw new Error(`Service account JSON file not found: ${resolved}`);
    }
    const serviceAccount = JSON.parse(fs.readFileSync(resolved, "utf8"));
    return initializeApp({
      credential: cert(serviceAccount),
    });
  }

  return initializeApp({
    credential: applicationDefault(),
  });
}

async function listAllRegisteredUsers(auth) {
  const users = [];
  let nextPageToken;
  do {
    const page = await auth.listUsers(1000, nextPageToken);
    for (const userRecord of page.users) {
      users.push({
        uid: userRecord.uid,
        email: userRecord.email?.trim() || "",
        displayName: userRecord.displayName?.trim() || "",
        disabled: Boolean(userRecord.disabled),
        emailVerified: Boolean(userRecord.emailVerified),
      });
    }
    nextPageToken = page.pageToken;
  } while (nextPageToken);
  return users;
}

function escapeHtml(value) {
  return String(value)
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

function escapeCsvCell(value) {
  let str = String(value ?? "");
  if (/^[=+\-@\t\r]/.test(str)) {
    str = `'${str}`;
  }
  if (/[",\r\n]/.test(str)) {
    return `"${str.replaceAll('"', '""')}"`;
  }
  return str;
}

function exportEmailsCsv(targetPath, users) {
  const lines = ["uid,email,displayName,disabled"];
  let exported = 0;
  for (const user of users) {
    if (!user.email) continue;
    exported += 1;
    lines.push(
      [
        escapeCsvCell(user.uid),
        escapeCsvCell(user.email),
        escapeCsvCell(user.displayName),
        escapeCsvCell(user.disabled),
      ].join(",")
    );
  }
  fs.writeFileSync(targetPath, `${lines.join("\n")}\n`, "utf8");
  return exported;
}

function buildUpdateEmail(manifest, recipientName) {
  const greeting = recipientName ? `Halo ${recipientName},` : "Halo Pengguna MOOD,";
  const subject = `[Wajib Perbarui] ${manifest.title}`;

  const noteLines = manifest.releaseNotes
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean);

  const textBody = [
    greeting,
    "",
    manifest.message,
    "",
    `Pembaruan di MOOD v${manifest.versionName}:`,
    ...noteLines,
    "",
    `Unduh versi terbaru MOOD v${manifest.versionName} di sini:`,
    manifest.downloadUrl,
    "",
    "Catatan: Versi lama tidak lagi didukung. Segera perbarui aplikasi MOOD kamu agar pengalaman mendengarkan musik tetap lancar.",
    "",
    "Salam,",
    "Tim MOOD",
  ].join("\n");

  const htmlNotes = noteLines
    .map((line) => `<li style="margin:6px 0;color:#d4d8e1;">${escapeHtml(line.replace(/^[-*]\s*/, ""))}</li>`)
    .join("");

  const htmlBody = `<!doctype html>
<html lang="id">
  <body style="margin:0;padding:24px;background-color:#090a0d;color:#f5f7fa;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;">
    <div style="max-width:560px;margin:0 auto;background-color:#13161d;border:1px solid #2b3140;border-radius:16px;padding:28px;">
      <div style="display:inline-block;padding:5px 12px;border-radius:999px;border:1px solid #3c4456;background-color:#1b1f29;font-size:11px;font-weight:700;letter-spacing:1.2px;color:#f5f7fa;">
        PEMBARUAN WAJIB
      </div>
      <h1 style="margin:16px 0 8px;font-size:22px;line-height:1.3;color:#f5f7fa;">
        ${escapeHtml(manifest.title)}
      </h1>
      <p style="margin:0 0 14px;font-size:15px;line-height:1.6;color:#d4d8e1;">
        ${escapeHtml(greeting)}
      </p>
      <p style="margin:0 0 18px;font-size:15px;line-height:1.6;color:#a2aab8;">
        ${escapeHtml(manifest.message)}
      </p>
      <div style="background-color:#0d0f14;border:1px solid #2b3140;border-radius:12px;padding:16px;margin-bottom:22px;">
        <div style="font-size:13px;font-weight:700;color:#f5f7fa;margin-bottom:8px;">
          Yang Baru di MOOD v${escapeHtml(manifest.versionName)}
        </div>
        <ul style="margin:0;padding-left:18px;font-size:14px;line-height:1.5;">
          ${htmlNotes}
        </ul>
      </div>
      <a href="${escapeHtml(manifest.downloadUrl)}" style="display:inline-block;padding:14px 22px;background-color:#f5f7fa;color:#090a0d;text-decoration:none;font-weight:700;font-size:14px;border-radius:12px;">
        Unduh &amp; Perbarui ke v${escapeHtml(manifest.versionName)}
      </a>
      <p style="margin:20px 0 0;font-size:12px;line-height:1.5;color:#7f889a;">
        Tautan langsung: <a href="${escapeHtml(manifest.downloadUrl)}" style="color:#d4d8e1;">${escapeHtml(manifest.downloadUrl)}</a>
      </p>
    </div>
  </body>
</html>`;

  return { subject, textBody, htmlBody };
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function sendResendEmail({ apiKey, from, to, subject, text, html }) {
  const response = await fetch(RESEND_API_URL, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${apiKey}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      from,
      to: [to],
      subject,
      text,
      html,
    }),
  });
  if (!response.ok) {
    const bodyText = await response.text().catch(() => "");
    throw new Error(`Resend HTTP ${response.status}: ${bodyText.slice(0, 160)}`);
  }
}

async function publishAppConfigRelease(db, manifest) {
  await db
    .collection("app_config")
    .document("release")
    .set(
      {
        versionCode: manifest.versionCode,
        versionName: manifest.versionName,
        minRequiredVersionCode: manifest.minRequiredVersionCode,
        mandatory: manifest.mandatory,
        title: manifest.title,
        message: manifest.message,
        releaseNotes: manifest.releaseNotes,
        downloadUrl: manifest.downloadUrl,
        updatedAt: FieldValue.serverTimestamp(),
      },
      { merge: true }
    );
}

async function broadcastUserNotifications(db, users, manifest) {
  let written = 0;
  for (let i = 0; i < users.length; i += FIRESTORE_BATCH_LIMIT) {
    const chunk = users.slice(i, i + FIRESTORE_BATCH_LIMIT);
    const batch = db.batch();
    for (const user of chunk) {
      const ref = db
        .collection("users")
        .document(user.uid)
        .collection("notifications")
        .document(NOTIFICATION_DOC_ID);
      batch.set(
        ref,
        {
          id: NOTIFICATION_DOC_ID,
          type: "MANDATORY_UPDATE",
          versionCode: manifest.versionCode,
          versionName: manifest.versionName,
          minRequiredVersionCode: manifest.minRequiredVersionCode,
          mandatory: manifest.mandatory,
          title: manifest.title,
          message: manifest.message,
          releaseNotes: manifest.releaseNotes,
          downloadUrl: manifest.downloadUrl,
          read: false,
          createdAt: FieldValue.serverTimestamp(),
        },
        { merge: true }
      );
    }
    await batch.commit();
    written += chunk.length;
  }
  return written;
}

async function main() {
  const flags = parseArgs(process.argv.slice(2));
  const manifest = loadReleaseManifest();

  initFirebaseAdmin();
  const auth = getAuth();
  const db = getFirestore();

  console.log(`[MOOD Rollout] Mode: ${flags.execute ? "EXECUTE" : "DRY-RUN"}`);
  console.log(
    `[MOOD Rollout] Release: v${manifest.versionName} (versionCode=${manifest.versionCode}, minRequired=${manifest.minRequiredVersionCode}, mandatory=${manifest.mandatory})`
  );

  const users = await listAllRegisteredUsers(auth);
  const activeUsersWithEmail = users.filter((u) => !u.disabled && u.email.length > 0);
  const resendApiKey = process.env.RESEND_API_KEY?.trim() || "";
  const emailFrom = process.env.EMAIL_FROM?.trim() || "";
  const emailEnabled = Boolean(resendApiKey && emailFrom);

  console.log(`[MOOD Rollout] Registered Firebase Auth users: ${users.length}`);
  console.log(`[MOOD Rollout] Active users with email: ${activeUsersWithEmail.length}`);
  console.log(`[MOOD Rollout] Resend email broadcast configured: ${emailEnabled ? "yes" : "no"}`);

  if (flags.exportEmailsPath) {
    const exportedCount = exportEmailsCsv(flags.exportEmailsPath, users);
    console.log(`[MOOD Rollout] Exported ${exportedCount} user email(s) to ${flags.exportEmailsPath}`);
  }

  if (flags.dryRun) {
    const sampleEmail = buildUpdateEmail(manifest, "Pengguna MOOD");
    console.log("\n--- DRY-RUN PREVIEW (no Firestore writes or emails sent) ---");
    console.log("Firestore document app_config/release:");
    console.log(JSON.stringify(manifest, null, 2));
    console.log(`\nPer-user notification path: users/{uid}/notifications/${NOTIFICATION_DOC_ID}`);
    console.log(`Target user notification count: ${users.length}`);
    console.log(`\nEmail Subject Preview: ${sampleEmail.subject}`);
    console.log("Re-run with --execute to publish to Firestore and notify users.");
    return;
  }

  console.log("[MOOD Rollout] Writing Firestore app_config/release...");
  await publishAppConfigRelease(db, manifest);
  console.log("[MOOD Rollout] Published app_config/release.");

  console.log(
    `[MOOD Rollout] Writing ${users.length} notification document(s) to users/{uid}/notifications/${NOTIFICATION_DOC_ID}...`
  );
  const writtenCount = await broadcastUserNotifications(db, users, manifest);
  console.log(`[MOOD Rollout] Wrote ${writtenCount} user notification(s).`);

  if (emailEnabled) {
    console.log(
      `[MOOD Rollout] Sending mandatory update email via Resend to ${activeUsersWithEmail.length} active user(s)...`
    );
    let sent = 0;
    let failed = 0;
    for (const user of activeUsersWithEmail) {
      const { subject, textBody, htmlBody } = buildUpdateEmail(manifest, user.displayName);
      try {
        await sendResendEmail({
          apiKey: resendApiKey,
          from: emailFrom,
          to: user.email,
          subject,
          text: textBody,
          html: htmlBody,
        });
        sent += 1;
      } catch (err) {
        failed += 1;
        console.error(
          `[MOOD Rollout] Email delivery failed for uid=${user.uid}: ${err instanceof Error ? err.message : String(err)}`
        );
      }
      await sleep(EMAIL_THROTTLE_MS);
    }
    console.log(`[MOOD Rollout] Email broadcast finished: sent=${sent}, failed=${failed}`);
  } else {
    console.log(
      "[MOOD Rollout] Skipping email broadcast (set both RESEND_API_KEY and EMAIL_FROM to enable)."
    );
  }

  console.log("[MOOD Rollout] Completed successfully.");
}

main().catch((err) => {
  console.error(`[MOOD Rollout] Fatal error: ${err instanceof Error ? err.message : String(err)}`);
  process.exit(1);
});
