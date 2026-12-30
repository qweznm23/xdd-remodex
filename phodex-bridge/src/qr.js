// FILE: qr.js
// Purpose: Prints the bridge pairing payload as both QR and a short terminal-friendly pairing code.
// Layer: CLI helper
// Exports: SHORT_PAIRING_CODE_ALPHABET, SHORT_PAIRING_CODE_LENGTH, createShortPairingCode, printQR
// Depends on: crypto, qrcode-terminal

const { randomBytes } = require("crypto");
const qrcode = require("qrcode-terminal");

const SHORT_PAIRING_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
const SHORT_PAIRING_CODE_LENGTH = 10;
// Generates a short-lived human-friendly pairing token for reconnect flows.
function createShortPairingCode({
  length = SHORT_PAIRING_CODE_LENGTH,
  randomBytesImpl = randomBytes,
} = {}) {
  const resolvedLength = Number.isInteger(length) && length > 0 ? length : SHORT_PAIRING_CODE_LENGTH;
  const bytes = randomBytesImpl(resolvedLength);
  let code = "";
  for (let index = 0; index < resolvedLength; index += 1) {
    code += SHORT_PAIRING_CODE_ALPHABET[bytes[index] % SHORT_PAIRING_CODE_ALPHABET.length];
  }
  return code;
}

function normalizePairingSession(pairingSessionOrPayload) {
  if (pairingSessionOrPayload?.pairingPayload) {
    return {
      pairingPayload: pairingSessionOrPayload.pairingPayload,
      pairingCode: typeof pairingSessionOrPayload.pairingCode === "string"
        ? pairingSessionOrPayload.pairingCode.trim()
        : "",
    };
  }

  return {
    pairingPayload: pairingSessionOrPayload,
    pairingCode: "",
  };
}

function printQR(pairingSessionOrPayload, options = {}) {
  const { pairingPayload, pairingCode } = normalizePairingSession(pairingSessionOrPayload);
  const payload = JSON.stringify(pairingPayload);
  const sessionId = typeof pairingPayload?.sessionId === "string" ? pairingPayload.sessionId.trim() : "";
  const sessionIdShort = sessionId.length > 12 ? `${sessionId.slice(0, 8)}…` : sessionId;
  const env = options.env || process.env;

  console.log("\nScan this QR with Remodex on your phone:\n");
  qrcode.generate(payload, { small: true });
  if (pairingCode) {
    console.log("Or choose Manual input in Remodex and enter the relay address and pairing code:");
    const relay = URL.canParse(pairingPayload.relay) ? new URL(pairingPayload.relay) : null;
    if (relay && ["ws:", "wss:"].includes(relay.protocol) && /^\/relay\/?$/.test(relay.pathname)) {
      console.log(`Relay: ${relay.origin}/relay`);
    } else {
      console.log("Relay: use the address configured in REMODEX_RELAY");
    }
    console.log("Pairing code:");
    console.log(pairingCode);
  }
  console.log(`\nSession ID: ${sessionIdShort || "(none)"}`);
  console.log(`Device ID: ${pairingPayload.macDeviceId}`);
  console.log(`Expires: ${new Date(pairingPayload.expiresAt).toISOString()}\n`);

  if (shouldPrintPairingJson({ env, explicitValue: options.printPairingJson })) {
    console.log("Pairing JSON debug output is disabled because the payload contains private relay metadata.\n");
  }
}

function shouldPrintPairingJson({ env = process.env, explicitValue } = {}) {
  if (typeof explicitValue === "boolean") {
    return explicitValue;
  }

  const rawValue = env?.REMODEX_PRINT_PAIRING_JSON || env?.PHODEX_PRINT_PAIRING_JSON || "";
  return ["1", "true", "yes", "on"].includes(String(rawValue).trim().toLowerCase());
}

module.exports = {
  SHORT_PAIRING_CODE_ALPHABET,
  SHORT_PAIRING_CODE_LENGTH,
  createShortPairingCode,
  printQR,
  shouldPrintPairingJson,
};
