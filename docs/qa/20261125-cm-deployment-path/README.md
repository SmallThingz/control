# CM discovery deployment handoff

Host-only investigation captured at source head `497a05761724c3f8c1feabbed25c3be61196a65e`. No local source mismatch was established. The bridge advertises `mcp_get(mode=active|inactive)` and queue options; the observed CM declaration exposes only `name?` and `show_tools?`. Generic `mcp` already carries `apps/request_enable`. This is deployment guidance, not live acceptance evidence.

**Ownership update:** Averroes (`6b05d435-ada0-83ec-8768-d50ac28c109f`) owns actual CM deployment after his QA flows. Root makes no CM calls. References to “Root/Averroes” in the preserved historical report are superseded by this assignment.

1. Identify CM's actual backend/tunnel and compatible deployed Android/native pair, with a current on-device authenticated Android pairing.
2. Inspect that backend's `tools/list`. Confirm `mcp_get.mode` is present before refreshing CM. If absent, correct backend deployment or endpoint association first.
3. Refresh the external definition through the applicable management flow. For direct custom connections, use ChatGPT Plugins → existing connection → Refresh. For legacy workspace apps, use Admin Console → workspace → Plugins → Manage Legacy Apps → CM → Action control → Refresh, then review changed actions. Public published plugins use continuous tool review instead.
4. Start a new conversation and verify exposed mode/queue metadata. Actual inactive discovery → request_enable → user/provider consent → active discovery/current route remains unverified. CM's connection category, endpoint identity and managing owner were not disclosed by available metadata.

See the [official custom-connection refresh workflow](https://developers.openai.com/plugins/deploy/connect-chatgpt#refresh-metadata), [workspace app controls](https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt), and [published-tool review](https://developers.openai.com/plugins/deploy/app-review#continuous-review-and-tool-updates). These were read on 2026-11-25; no refresh or deployment was executed.

The archives preserve exact original bytes with deterministic gzip timestamps:

| Archive | Uncompressed SHA-256 |
| --- | --- |
| [Deployment report](cm-deployment-review.json.gz) | `9ba15d4c17d5a53b8cd38cf327043ef5757158487a5ecf298e0f525830ab0487` |
| [Source bindings](cm-deployment-source-bindings.json.gz) | `e21d511ec0c86805b19e94ff8bb79be428abdff46c000a4dbc2fd113714bce00` |
| [Independent repository trace](cm-deployment-repo-review.json.gz) | `2c70260845082da5eb066247d3edc4336e096bdb9ed902cbe2f7391740f78e8a` |

The source-binding JSON retains original RAM paths as provenance; their payloads are the corresponding sibling archives above. [SHA256SUMS](SHA256SUMS) covers the archived files and this README. No connection secrets were found in these artifacts; tool parameter names and public documentation URLs are retained. Archiving checked hashes, gzip round trips and JSON parsing only. No extra tests, source patches, CM calls, device actions or deployments.
