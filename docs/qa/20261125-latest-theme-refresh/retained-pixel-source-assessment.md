# Permission-card five-pixel difference: concrete path, cause unresolved

No proven temporal rendering cause is present in the retained evidence. actual-result.json records five of782000 pixels differing by one RGB level (alpha255 unchanged), relative inclusive box[942,196,953,336], and the exact guard correctly held scroll1 BEFORE input. Those values do not establish unchanged app state, a visibility transition, animation, rounding or a compositor cause. The slot remains consumed; no tolerance, retry, dispatcher or source change is proposed.

Source was checked against the exact installed db2892 library file hashes in the producer's pinned source.json, not current main. Companion JSON binds all ten inspected library files, exact cc160 PhonePermissions source, the actual root receipt and its embedded comparison. Root receipt's90 descriptors were read as provenance, not fetched/rehashed from RD; no PNG decoding or device calls were performed here.

## Proven source path

- cc160 `app/src/main/java/dev/aicore/app/phone/PhonePermissions.kt:18–26` mounts `ReverbPermissionNotices` and binds permission facts. db2892 `src/main/kotlin/smallthingz/ui/reverb/ReverbPermissionNotices.kt:27–35` creates the Settings-warning recipe/group, nested group content and ScrollView. Lines59–70 bound its actual measured group to the viewport with16dp side inset. This establishes the permission notice's shared group rendering owner; the root image's visual edge classification is still root observation, not a per-pixel draw-call trace.
- `components/NativeGroupSurfaceRecipes.kt:16,44–70`: warning is the14dp rounded, outlined group; binding forwards surface preset and fill/border palette. `NativeForeground.kt:43–50` similarly forwards grain and palette without a separate drawing clock.
- `components/NativeGroupLayout.kt:31,47–48` enables ANTIALIAS/DITHER/FILTER flags for fill/border. Lines248–262 derive retained bounds and half-stroke inset from width/height/density/corner radius. `onDraw`265–270 paints rounded fill then shared grain. `draw`284–299 calls super first, then draws the outer border after content, using either fillBorder or an inset rounded stroke. Thus edge pixels are produced by these rounded paint operations; paint flags alone do NOT prove why two final screenshots differ.

## Animation is conditional, not a demonstrated explanation

`NativeGroupLayout.kt:178–184` constructs ViewColorTransition with the requested initial colors and immediately applies that palette before retargeting. Its `applyPalette`209–219 updates/invalidate only when the integer fill/border changes (plus divider propagation). `animation/view/ViewColorTransition.kt:34–54` returns for unchanged idle target, advances/schedules only running transitions, and snaps when not shown/attached. `animation/ColorTransition.kt:24–58` uses bounded Oklab interpolation over160000000ns scaled by animator duration; at completion it copies the exact integer target and clears running. It is not an indefinite approximate FloatAnimation convergence loop in this inspected direct path. Initial bind is not animated. ReverbPermissionNotices creates/binds its outer recipe at construction; its normal permission-fact bind does not itself retarget that outer group's palette.

A changed palette during the actual interval could activate this mechanism, but the receipt contains no target changes, animation running state, duration scale or frame-level paint samples. Therefore claiming Float animation caused the five samples would be unsupported.

## Grain is deterministic; one-time readiness is possible but unobserved

`graphics/NoiseDrawable.kt:20–33,74–80,109–139` uses a retained shader/paint, quantized intensity and owner coverage; `prepareGrain` leaves the exact fill visible while no shader is ready. `graphics/NoiseTexture.kt:20–89` generates one shared bitmap, posts ready invalidations and returns stable seed-specific repeating shaders. The ordinary draw does not reseed/randomize over time or move the shared matrix. `graphics/ViewGrain.kt:9–25` routes invalidation to the view and does not schedule a timed drawable task. Async texture readiness is a real source event, but no generation-completion time/readiness evidence joins it to these captures. It is not a diagnosis of this pair.

## Limit

The source establishes the fill/grain/rounded-border pipeline and its possible state-dependent updates. It does not recover the actual draw geometry/transform, paint values, frame lifecycle or device raster/compositor state at either capture. Five +/-1 final values at curved-edge-looking locations are insufficient to select among those mechanisms or prove harmlessness. No GPU/compositing/float-drift claim, performance inference or fix follows. Existing held input and preserved failure stay unchanged. No further review cycle or runtime action requested.
