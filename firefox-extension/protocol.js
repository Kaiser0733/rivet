// Rivet Firefox relay pairing helpers. Adapted from OpenCode Browse
// (anomalyco/browse, MIT) pairing.ts: Crockford XXXX-XXXX codes and
// token-bound HMAC proofs over fresh nonces and the relay endpoint.
(function (root) {
  "use strict";

  const PROTOCOL = 1;
  const CONTEXT = "rivet-firefox-pairing-v1";
  const CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
  const encoder = new TextEncoder();

  function normalizePairingCode(input) {
    if (typeof input !== "string") return "";
    const code = input.toUpperCase().replace(/[\s-]/g, "").replace(/[IL]/g, "1").replace(/O/g, "0");
    if (code.length !== 8) return "";
    for (const ch of code) if (!CROCKFORD.includes(ch)) return "";
    return code;
  }

  function formatPairingCode(input) {
    const code = normalizePairingCode(input);
    return code ? code.slice(0, 4) + "-" + code.slice(4) : "";
  }

  function base64url(bytes) {
    let binary = "";
    for (const byte of bytes) binary += String.fromCharCode(byte);
    return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
  }

  function fromBase64url(text) {
    const padded = text.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (text.length % 4)) % 4);
    const binary = atob(padded);
    const out = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
    return out;
  }

  function randomNonce() {
    const bytes = new Uint8Array(32);
    crypto.getRandomValues(bytes);
    return base64url(bytes);
  }

  async function sha256Bytes(bytes) {
    return new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  }

  async function keyFromToken(token) {
    return sha256Bytes(encoder.encode(token));
  }

  async function hmacSha256(keyBytes, message) {
    const key = await crypto.subtle.importKey("raw", keyBytes, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
    const msg = typeof message === "string" ? encoder.encode(message) : message;
    return new Uint8Array(await crypto.subtle.sign("HMAC", key, msg));
  }

  async function authProof(keyBytes, clientNonce, serverNonce) {
    return base64url(await hmacSha256(keyBytes, `${CONTEXT}|auth|${clientNonce}|${serverNonce}|/ws`));
  }

  async function pairedProof(keyBytes, clientNonce, serverNonce) {
    return base64url(await hmacSha256(keyBytes, `${CONTEXT}|paired|${clientNonce}|${serverNonce}`));
  }

  async function readyProof(keyBytes, clientNonce, serverNonce) {
    return base64url(await hmacSha256(keyBytes, `${CONTEXT}|ready|${clientNonce}|${serverNonce}`));
  }

  function sameSecret(expected, actual) {
    if (typeof expected !== "string" || typeof actual !== "string" || expected.length !== actual.length) return false;
    let diff = 0;
    for (let i = 0; i < expected.length; i++) diff |= expected.charCodeAt(i) ^ actual.charCodeAt(i);
    return diff === 0;
  }

  function relayPorts(preferred) {
    const ports = [];
    const add = (port) => {
      if (Number.isInteger(port) && port > 0 && port < 65536 && !ports.includes(port)) ports.push(port);
    };
    add(preferred);
    add(19988);
    for (let port = 19990; port <= 19997; port++) add(port);
    return ports;
  }

  const api = {
    PROTOCOL,
    CONTEXT,
    normalizePairingCode,
    formatPairingCode,
    base64url,
    fromBase64url,
    randomNonce,
    keyFromToken,
    authProof,
    pairedProof,
    readyProof,
    sameSecret,
    relayPorts,
  };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.RivetFirefoxProtocol = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
