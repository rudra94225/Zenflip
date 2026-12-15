// ZenFlip v5.2.2 Server-Side Payment Verifier (Google Apps Script)
// Paste into https://script.google.com under your developer Gmail account (rudradev94225@gmail.com).
// Keeps `payment_receipts` 100% unreadable/unwritable to all app clients (`.read: false, .write: false`)
// and writes verified unlocks directly to `users/{ownerUid}/verified_support`.

const FIREBASE_DB_URL = "https://YOUR-PROJECT-default-rtdb.asia-southeast1.firebasedatabase.app";
const FIREBASE_DB_SECRET = "YOUR_FIREBASE_DATABASE_SECRET";

const SEARCH_QUERY = 'is:unread subject:"You received" "in your FamX account" "You have successfully received"';
const PROCESSED_LABEL = "ZenFlip_Verified";
const PENDING_WINDOW_MS = 30 * 60 * 1000;
const CLOCK_SKEW_GRACE_MS = 90 * 1000;

function computeHideDurationMillis(amountInr) {
  if (amountInr >= 90) return 548 * 24 * 60 * 60 * 1000;      // 1.5 years
  if (amountInr > 50) return 8 * 30 * 24 * 60 * 60 * 1000;    // 8 months
  return 5 * 30 * 24 * 60 * 60 * 1000;                        // 5 months
}

// Run THIS function once manually to approve both Gmail + Firebase permissions
function authorizeOnce() {
  GmailApp.getUserLabelByName(PROCESSED_LABEL) || GmailApp.createLabel(PROCESSED_LABEL);
  const pingUrl = FIREBASE_DB_URL + "/payment_receipts.json?shallow=true&auth=" + encodeURIComponent(FIREBASE_DB_SECRET);
  const res = UrlFetchApp.fetch(pingUrl, { method: "get", muteHttpExceptions: true });
  Logger.log("Authorization & Firebase connection OK. HTTP status: " + res.getResponseCode());
}

function fbGet(path) {
  const url = FIREBASE_DB_URL + "/" + path + ".json?auth=" + encodeURIComponent(FIREBASE_DB_SECRET);
  const res = UrlFetchApp.fetch(url, { method: "get", muteHttpExceptions: true });
  if (res.getResponseCode() < 200 || res.getResponseCode() >= 300) return null;
  const txt = res.getContentText();
  if (!txt || txt === "null") return null;
  return JSON.parse(txt);
}

function fbPut(path, obj) {
  const url = FIREBASE_DB_URL + "/" + path + ".json?auth=" + encodeURIComponent(FIREBASE_DB_SECRET);
  const res = UrlFetchApp.fetch(url, {
    method: "put",
    contentType: "application/json",
    payload: JSON.stringify(obj),
    muteHttpExceptions: true
  });
  return res.getResponseCode() >= 200 && res.getResponseCode() < 300;
}

function fbDelete(path) {
  const url = FIREBASE_DB_URL + "/" + path + ".json?auth=" + encodeURIComponent(FIREBASE_DB_SECRET);
  UrlFetchApp.fetch(url, { method: "delete", muteHttpExceptions: true });
}

function syncFamAppReceiptsToFirebase() {
  const label = GmailApp.getUserLabelByName(PROCESSED_LABEL) || GmailApp.createLabel(PROCESSED_LABEL);
  const threads = GmailApp.search(SEARCH_QUERY + ' -label:' + PROCESSED_LABEL, 0, 15);
  if (!threads.length) return;

  const pendingIntents = fbGet("pending_support_intents") || {};
  const nowMs = Date.now();

  for (const thread of threads) {
    const messages = thread.getMessages();
    for (const msg of messages) {
      if (!msg.isUnread()) continue;

      const subject = msg.getSubject() || "";
      const body = (msg.getPlainBody() || "").replace(/\s+/g, " ");
      if (!/you have successfully received/i.test(body)) continue;

      let amtMatch = subject.match(/You received\s*(?:₹|Rs\.?|INR)\s*([0-9]+)(?:\.[0-9]{1,2})?/i);
      if (!amtMatch) {
        amtMatch = body.match(/You have successfully received\s*(?:₹|Rs\.?|INR)\s*([0-9]+)(?:\.[0-9]{1,2})?/i);
      }
      if (!amtMatch) continue;

      const amountInr = parseInt(amtMatch[1], 10);
      if (isNaN(amountInr) || amountInr < 10) continue;

      const txMatch = body.match(/Transaction ID\s*:\s*([A-Z0-9]+)/i);
      const receiptKey = txMatch ? ("tx_" + txMatch[1].toUpperCase()) : ("gm_" + msg.getId());
      const receivedAtMillis = msg.getDate().getTime();

      // Deduplicate: skip if already recorded in admin-only payment_receipts
      const existing = fbGet("payment_receipts/" + encodeURIComponent(receiptKey));
      if (existing && existing.matchedUid) {
        msg.markRead();
        thread.addLabel(label);
        continue;
      }

      // Server-side match against active pending_support_intents (within 30m before payment)
      const refMatch = body.match(/\b(ZF[A-Z0-9]{4})\b/i);
      const emailRef = refMatch ? refMatch[1].toUpperCase() : "";

      let matchedRef = null;
      let matchedIntent = null;

      if (emailRef && pendingIntents[emailRef] && pendingIntents[emailRef].ownerUid) {
        matchedRef = emailRef;
        matchedIntent = pendingIntents[emailRef];
      } else {
        // Match most recent pending intent with identical amount created within the 30-min window
        let bestCreated = -1;
        for (const refCode in pendingIntents) {
          const item = pendingIntents[refCode];
          if (!item || !item.ownerUid) continue;
          const created = Number(item.createdAtMillis) || 0;
          const intentAmt = Number(item.amountInr) || 0;
          if (intentAmt !== amountInr) continue;
          if (receivedAtMillis < (created - CLOCK_SKEW_GRACE_MS)) continue;
          if ((receivedAtMillis - created) > PENDING_WINDOW_MS) continue;
          if (created > bestCreated) {
            bestCreated = created;
            matchedRef = refCode;
            matchedIntent = item;
          }
        }
      }

      let matchedUid = "";
      if (matchedIntent && matchedIntent.ownerUid) {
        matchedUid = String(matchedIntent.ownerUid);
        const verifiedUntilMillis = receivedAtMillis + computeHideDurationMillis(amountInr);
        const unlocked = fbPut("users/" + encodeURIComponent(matchedUid) + "/verified_support", {
          amountInr: amountInr,
          receivedAtMillis: receivedAtMillis,
          verifiedUntilMillis: verifiedUntilMillis,
          receiptId: receiptKey
        });
        if (unlocked && matchedRef) {
          fbDelete("pending_support_intents/" + encodeURIComponent(matchedRef));
          delete pendingIntents[matchedRef];
        }
      }

      // Record minimal non-PII receipt in admin-only payment_receipts
      const saved = fbPut("payment_receipts/" + encodeURIComponent(receiptKey), {
        amountInr: amountInr,
        receivedAtMillis: receivedAtMillis,
        matchedUid: matchedUid
      });

      if (saved) {
        msg.markRead();
        thread.addLabel(label);
      }
    }
  }

  // Prune stale (>2h old) pending intents
  for (const refCode in pendingIntents) {
    const item = pendingIntents[refCode];
    if (item && (nowMs - (Number(item.createdAtMillis) || 0)) > (2 * 60 * 60 * 1000)) {
      fbDelete("pending_support_intents/" + encodeURIComponent(refCode));
    }
  }
}
