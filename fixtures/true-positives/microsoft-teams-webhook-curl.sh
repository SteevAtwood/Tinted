#!/bin/sh
curl -sS -H 'Content-Type: application/json' \
  -d '{"text":"deploy finished"}' \
  https://tintedfake.webhook.office.com/webhookb2/tintfake-1a2b-3c4d-5e6f-tintedfake01@fake0001-1a2b-3c4d-5e6f-tintedfake02/IncomingWebhook/tintedfake0123456789tintedfake01/fake0002-1a2b-3c4d-5e6f-tintedfake03
