# Preserved public tunnel artifacts

The packaging pins remain unchanged:

- OpenAI runtime 0.0.21:
  `5f1d01a0ee50afd17608bef2a844f4bd6ff3eecf727c38994523a7c21e1cc9d1`
- Cloudflare 2026.10.7:
  `be226f356c308a3e66511650185cdc4008e92a81227d7c787a31cec062f29a02`

Both original binaries and their public notices are available in the coordinator's
canonical bundle directories. Full packaging hash checks pass. The adjacent
recovery receipts identify the original public artifacts, local rebuild hashes
and checked reconstruction. Notice manifests record the exact byte hashes.

Fresh local source builds differed from the published binaries. OpenAI differed
only in verified build-ID note bytes; Cloudflare required a checked binary delta
from the original RD artifact. This recovers the exact original artifacts and
does not establish source-build reproducibility. No hash gate was relaxed and
no private app data or credential assets were copied for artifact recovery.

Original public RD bundles remain under
`/mnt/downloads/dev/ai/control/.tmp/control-rd-834ad/build.XBw2BS/{openai,cloudflare}`.
Cloud bundles are `.tmp/openai-runtime-canonical` and `.tmp/cloudflared-canonical`.
Keep original bundles until final release and recovery qualification are complete.
These receipts alone are not a signed APK audit or a runtime acceptance result.
