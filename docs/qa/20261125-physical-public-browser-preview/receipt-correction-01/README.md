# Receipt-only correction RP-01 and RP-02

Parent6938 and original review remain retained. All Android sources are byte-identical. The actual review contains two findings; this narrow leaf correction handles both.

Require artifacts → armed → pre-create → post-create → visible; join fresh task and exact observed window geometry. Then require page-copy → page-ready → bitmap → overview-copy, ordered nonoverlapping page/preview/overview exports, all ended before case_result, and no later positive row. Scan all rows for negatives before validating progression, including envelope-less late failures.

Parse exact four-integer Rect syntax, positive area, Window-local containment within the bound reference and page-renderer dimension equality. Screen-origin bounds are used only for observed window dimensions, not as PixelCopy coordinates. Reject Boolean/float end counters and negative/noninteger final tasks.

18 new focused methods pass; their exact parent run fails22 assertions including subcases. The18 existing leaf methods pass with a source-shaped creation fixture and phase-addressed mutations. No guard/Android/old runtime suite rerun. No Android build, network or device. Source-only outer adapter remains separately blocked on actual future sealed artifacts, fresh admission and review.
