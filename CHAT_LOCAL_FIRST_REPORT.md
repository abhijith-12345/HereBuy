# HereBuy — Emerald Liquid Cinematic Launch Animation

Use Blender MCP to create, render and integrate a premium two-second 3D opening animation for the HereBuy Android application.

Replace the existing unsatisfactory launch animation completely.

## 1. Creative concept

Animation name: Emerald Liquid.

Create a cinematic brand reveal in which floating emerald liquid droplets merge into a single fluid mass, transform into the existing HereBuy house-and-leaf emblem, and solidify into a premium satin-finished 3D logo.

The animation must feel professionally art-directed, elegant, modern and visually satisfying.

Use Blender MCP to perform the actual scene creation, modelling, material setup, animation and rendering.

Do not simply generate a description or placeholder animation.

## 2. Inspect existing assets

Before creating the scene:

- Locate the existing HereBuy logo and wordmark assets.
- Inspect the current Android launch animation and playback implementation.
- Identify the existing launch background and destination screen.
- Preserve the original logo proportions, silhouette, typography and brand identity.
- Use an existing SVG or vector asset for geometry generation where available.
- If only raster artwork exists, reconstruct its silhouette accurately.

Do not redesign the HereBuy logo.

## 3. Visual direction

Use a premium CGI product-animation aesthetic.

The composition should contain:

- Three floating emerald liquid droplets.
- One smoothly merging fluid mass.
- A continuous liquid-to-logo transformation.
- A satin ceramic final emblem.
- The existing HereBuy wordmark.
- Soft studio lighting.
- A clean, minimally textured background.
- Subtle contact shadows and reflections.

Avoid:

- Cartoonish bouncing.
- Slime-like stretching.
- Random particle explosions.
- Water splashes.
- Excessive metallic reflections.
- Neon lighting.
- Camera shaking.
- Abrupt object replacement.
- Generic logo spinning.
- Excessive motion blur.

## 4. Brand palette

Use the current Vibrant Emerald design system:

- Primary emerald: #008F50
- Deep emerald: #005C36
- Vibrant accent: #16B364
- Liquid reflection tint: #8AF2BC
- Background: #F2F8F4
- White: #FFFFFF
- Dark typography: #102C20

The liquid must look rich and saturated, not pale pastel green.

The final logo must match the application's existing branding.

## 5. Blender scene organization

Create organized collections:

- BRAND_ASSETS
- LIQUID_DROPLETS
- FLUID_MORPH
- FINAL_LOGO
- WORDMARK
- LIGHTING
- CAMERA
- BACKGROUND

Use meaningful object names, material names, animation actions and timeline markers.

Keep the project editable and reusable.

Avoid destructive modelling operations where possible.

## 6. Liquid modelling and transformation

Use a controlled procedural fluid-like transformation rather than relying entirely on an unpredictable physical liquid simulation.

Preferred techniques:

- Metaballs for the initial droplet fusion.
- Geometry Nodes for controlled surface blending.
- Signed distance field or volume-based mesh blending where practical.
- Smooth remeshing and surface reconstruction.
- Shape keys for topology-compatible deformation stages.
- Animated displacement for subtle liquid ripples.

Choose the most reliable combination supported by the installed Blender version.

The initial droplets should have natural organic shapes and realistic surface tension.

During fusion:

- Droplets must stretch slightly towards each other.
- Their surfaces must connect smoothly.
- Visible intersections and disconnected seams must disappear.
- The merged surface should briefly oscillate before stabilizing.

For the logo transformation:

- Construct the target logo geometry first.
- Preserve the recognizable roof, house, doorway, window and leaf details from the original logo.
- Create a continuous transformation towards the target silhouette.
- Use controlled mesh deformation or volume blending.
- Maintain consistent material and lighting throughout.
- Avoid an obvious crossfade between unrelated objects.
- Prevent geometry flickering and sudden topology artifacts.

The final logo should have clean bevels, smooth normals and accurate proportions.

If a full Mantaflow simulation is unnecessarily expensive or produces unreliable results, use art-directed procedural deformation instead.

## 7. Animation timeline

Set the frame rate to 60 FPS.

Set the frame range to 1–120.

Total rendered duration: exactly 2 seconds.

### Phase A — Emerald origin

Frames 1–18
Duration: 0.00–0.30 seconds

- Begin with a clean studio background.
- Three emerald droplets appear near the central composition.
- Use different droplet sizes.
- Animate them moving towards a common centre.
- Apply subtle organic deformation during movement.
- Introduce soft reflections and realistic liquid highlights.
- Avoid abrupt visibility changes.

### Phase B — Liquid fusion

Frames 19–39
Duration: 0.30–0.65 seconds

- Merge the three droplets into a single organic liquid mass.
- Animate natural surface tension between approaching droplets.
- Create a brief, controlled surface ripple after fusion.
- Allow the merged mass to stabilize.
- Maintain a premium, slow-looking motion despite the short duration.

### Phase C — Logo formation

Frames 40–69
Duration: 0.65–1.15 seconds

- Begin stretching the merged liquid into the existing HereBuy logo silhouette.
- Form the house body.
- Extend the roof naturally from the upper liquid surface.
- Form the doorway and window details.
- Grow the leaf from the roof area.
- Gradually reduce surface turbulence.
- Ensure the transformation remains visually continuous.

The viewer should clearly see the liquid becoming the logo.

### Phase D — Solidification

Frames 70–93
Duration: 1.15–1.55 seconds

- Finish the transition into the final emblem.
- Gradually increase material roughness.
- Reduce liquid-like surface displacement.
- Stabilize the final geometry.
- Transition from glossy liquid to satin ceramic.
- Animate a subtle studio-light highlight across the emblem.
- Introduce a small controlled camera adjustment if beneficial.

Do not use artificial sparkles or lens flares.

### Phase E — Brand reveal

Frames 94–120
Duration: 1.55–2.00 seconds

- Reveal the existing HereBuy wordmark beneath the emblem.
- Use a subtle upward translation and opacity transition.
- Complete the wordmark reveal by approximately frame 105.
- Hold the finished composition until frame 120.
- Keep the final frame stable.
- Ensure the final background matches the application's destination screen.

Do not fade the entire composition to black.

## 8. Material configuration

Create a Principled BSDF material named Emerald_Liquid.

Suggested starting values:

- Base color: #008F50
- Metallic: 0.0–0.15
- Roughness: 0.10–0.16
- IOR: approximately 1.45
- Transmission Weight: 0.0–0.10
- Coat Weight: 0.35–0.50
- Coat Roughness: 0.08–0.15

Use soft reflections to create a convincing liquid surface.

Create a final material named Emerald_Satin.

Suggested starting values:

- Base color: existing logo emerald colors
- Metallic: 0.0–0.08
- Roughness: 0.28–0.38
- IOR: approximately 1.45
- Transmission Weight: 0.0
- Coat Weight: 0.10–0.20

Animate the relevant shader parameters during solidification.

These values are starting points. Refine them visually using test renders.

Do not make the liquid resemble chrome or transparent glass.

## 9. Lighting

Create a professional studio lighting setup.

Use:

- Large soft area light from the upper left.
- Secondary fill light from the right.
- Soft rim light behind the emblem.
- Neutral environment lighting.
- Subtle ambient shadows.

Use broad light sources to produce smooth highlights across the liquid.

Avoid harsh shadows, overexposure and excessive reflections.

Maintain consistent lighting during the transformation.

## 10. Camera and composition

Use a portrait 9:16 composition.

- Keep the animation centred horizontally.
- Use an orthographic or long-focal-length perspective camera.
- Maintain a premium product-photography appearance.
- Use minimal camera movement.
- Keep the emblem and wordmark inside the mobile-safe region.
- Avoid extreme close-ups.
- Preserve sufficient negative space.

The final emblem and wordmark should occupy approximately 35–45% of the screen width, adjusted according to the original logo proportions.

Ensure the animation looks correct on modern Android devices with taller display ratios.

## 11. Motion quality

Use carefully controlled animation curves.

- Smooth acceleration and deceleration.
- Continuous fluid deformation.
- Minimal overshoot.
- No abrupt stopping.
- No unnecessary bounce.
- No visible frame discontinuities.
- Stable final composition.

Prioritize visual continuity over physically accurate fluid simulation.

Inspect the complete animation at normal playback speed and frame by frame.

## 12. Rendering configuration

Master render:

- Resolution: 1080 × 1920
- Aspect ratio: 9:16
- Frame rate: 60 FPS
- Frames: 1–120
- Duration: exactly 2 seconds
- Audio: none

Prefer Blender Eevee for efficient rendering.

If Eevee cannot achieve satisfactory material quality, evaluate Cycles with GPU acceleration and denoising.

Use appropriate anti-aliasing, reflection settings and shadow quality for the installed Blender version.

Render test frames at:

- Frame 10
- Frame 30
- Frame 55
- Frame 80
- Frame 105
- Frame 120

Review the test renders before rendering the complete animation.

Use appropriate color management to preserve the application's emerald brand colors.

## 13. Export deliverables

Create:

- herebuy_emerald_liquid.blend
- herebuy_emerald_liquid_master.mp4
- herebuy_emerald_liquid_mobile.mp4
- herebuy_emerald_liquid_poster.png
- herebuy_emerald_liquid_final.png
- herebuy_emerald_liquid_storyboard.png

Retain the rendered PNG image sequence until the final video is verified.

# Mandatory Rendering Quality Update

Update the Emerald Liquid launch animation rendering and export requirements.

Both the master render and the final Android mobile asset must use native Full HD portrait resolution.

- Resolution: 1080 × 1920.
- Frame rate: 60 FPS.
- Duration: exactly 2 seconds.
- Total frames: 120.
- Render scale: 100%.
- Codec: H.264 High Profile.
- Pixel format: yuv420p.
- Encoding quality: CRF 16–18.
- Audio: none.

Do not downscale to 720p or upscale a lower-resolution render to 1080p.

Prioritize visual quality over aggressive file compression. A mobile asset size of approximately 2–5 MB is acceptable, but do not enforce a strict size limit at the expense of visual quality.

Preserve sharp logo edges, smooth liquid reflections, material details, gradients and typography.

Avoid compression artifacts, color banding, pixelation and excessive motion blur.

During Android playback:

- Preserve the original video aspect ratio.
- Never stretch the animation.
- Match the surrounding background on taller displays.
- Prevent unintended cropping of the logo and wordmark.
- Avoid unnecessary runtime downsampling.
- Maintain smooth 60 FPS playback on supported devices.

Verify the final exported video using FFprobe before integrating it into the application.

All other Emerald Liquid animation requirements remain unchanged.