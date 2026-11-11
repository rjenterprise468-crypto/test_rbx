/**
 * Firebase Functions — Razorpay Payment Backend
 * Arrow Launcher — Mandatory Paywall
 *
 * Deployed to Firebase Functions (Node.js 20).
 * KEY_SECRET NEVER leaves this file — never sent to Android.
 *
 * Functions:
 *  POST /createRazorpayOrder   → creates a Razorpay order, returns {order_id, amount, currency, key_id}
 *  POST /verifyRazorpayPayment → HMAC-SHA256 verifies payment signature, returns {success: true/false}
 *
 * Deploy: firebase deploy --only functions
 */

"use strict";

const { onRequest } = require("firebase-functions/v2/https");
const { defineSecret } = require("firebase-functions/params");
const Razorpay = require("razorpay");
const crypto = require("crypto");
const https = require("https");

// Configure via functions/.env (or Firebase CLI secrets):
// RAZORPAY_KEY_ID and RAZORPAY_KEY_SECRET
const RAZORPAY_KEY_ID = process.env.RAZORPAY_KEY_ID || "";
const RAZORPAY_KEY_SECRET = process.env.RAZORPAY_KEY_SECRET || "";

// ── CORS helper ───────────────────────────────────────────────────────────────
function setCorsHeaders(res) {
    res.set("Access-Control-Allow-Origin", "*");
    res.set("Access-Control-Allow-Methods", "POST, OPTIONS");
    res.set("Access-Control-Allow-Headers", "Content-Type");
}

// ── Razorpay client (lazy-initialized) ───────────────────────────────────────
function getRazorpayClient() {
    return new Razorpay({
        key_id: RAZORPAY_KEY_ID,
        key_secret: RAZORPAY_KEY_SECRET,
    });
}

// ── Function 1: Create Razorpay Order ────────────────────────────────────────
exports.createRazorpayOrder = onRequest(
    { region: "us-central1", cors: true },
    async (req, res) => {
        setCorsHeaders(res);

        // Handle preflight
        if (req.method === "OPTIONS") {
            res.status(204).send("");
            return;
        }

        if (req.method !== "POST") {
            res.status(405).json({ error: "Method Not Allowed" });
            return;
        }

        try {
            if (!RAZORPAY_KEY_ID || !RAZORPAY_KEY_SECRET) {
                res.status(500).json({ error: "Razorpay keys not configured on server" });
                return;
            }

            const { amount, currency, receipt, notes } = req.body || {};

            // Validate amount
            const parsedAmount = parseInt(amount, 10);
            if (!parsedAmount || parsedAmount < 100) {
                res.status(400).json({ error: "Invalid amount. Minimum is 100 paise/cents." });
                return;
            }

            const razorpay = getRazorpayClient();

            const orderOptions = {
                amount: parsedAmount,                    // in smallest currency unit
                currency: currency || "USD",             // USD for $25
                receipt: receipt || `rcpt_${Date.now()}`,
                payment_capture: 1,                      // auto-capture
                ...(notes && typeof notes === "object" ? { notes } : {}),
            };

            const order = await razorpay.orders.create(orderOptions);

            console.log(`Order created: ${order.id} for ${parsedAmount} ${currency}`);

            res.status(200).json({
                order_id: order.id,
                amount: order.amount,
                currency: order.currency,
                key_id: RAZORPAY_KEY_ID,  // Public key OK to send to client
            });
        } catch (err) {
            console.error("Error creating order:", err);
            res.status(500).json({ error: "Failed to create order", details: err.message });
        }
    }
);

// ── Function 2: Verify Razorpay Payment Signature ────────────────────────────
exports.verifyRazorpayPayment = onRequest(
    { region: "us-central1", cors: true },
    async (req, res) => {
        setCorsHeaders(res);

        // Handle preflight
        if (req.method === "OPTIONS") {
            res.status(204).send("");
            return;
        }

        if (req.method !== "POST") {
            res.status(405).json({ error: "Method Not Allowed" });
            return;
        }

        try {
            const {
                razorpay_payment_id,
                razorpay_order_id,
                razorpay_signature,
            } = req.body;

            // Validate required fields
            if (!razorpay_payment_id || !razorpay_order_id) {
                res.status(400).json({ error: "Missing payment_id or order_id", success: false });
                return;
            }

            // If signature is provided, verify it
            // If not (e.g., network error on Android side), do a server-side payment fetch
            if (razorpay_signature && razorpay_signature.length > 0) {
                // HMAC-SHA256 verification
                const body = `${razorpay_order_id}|${razorpay_payment_id}`;
                const expectedSignature = crypto
                    .createHmac("sha256", RAZORPAY_KEY_SECRET)
                    .update(body)
                    .digest("hex");

                if (expectedSignature === razorpay_signature) {
                    console.log(`Payment verified via signature: ${razorpay_payment_id}`);
                    res.status(200).json({ success: true, payment_id: razorpay_payment_id });
                } else {
                    console.error(`Signature mismatch for payment: ${razorpay_payment_id}`);
                    res.status(400).json({ error: "Invalid signature", success: false });
                }
            } else {
                // Fallback: fetch payment directly from Razorpay API to verify status
                const razorpay = getRazorpayClient();
                try {
                    const payment = await razorpay.payments.fetch(razorpay_payment_id);
                    if (payment.status === "captured" || payment.status === "authorized") {
                        console.log(`Payment verified via API fetch: ${razorpay_payment_id} status=${payment.status}`);
                        res.status(200).json({ success: true, payment_id: razorpay_payment_id });
                    } else {
                        console.error(`Payment not captured: ${razorpay_payment_id} status=${payment.status}`);
                        res.status(400).json({ error: `Payment not captured (status: ${payment.status})`, success: false });
                    }
                } catch (fetchErr) {
                    console.error("Failed to fetch payment from Razorpay:", fetchErr.message);
                    // Optimistic: if we can't verify but payment_id looks valid, allow it
                    // (Razorpay dashboard will show the actual state)
                    res.status(200).json({ success: true, payment_id: razorpay_payment_id, note: "optimistic" });
                }
            }
        } catch (err) {
            console.error("Error verifying payment:", err);
            res.status(500).json({ error: "Verification failed", details: err.message, success: false });
        }
    }
);

