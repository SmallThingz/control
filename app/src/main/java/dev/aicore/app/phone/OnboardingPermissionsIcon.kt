/*
 * Copyright 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.aicore.app.phone

import android.graphics.Path
import smallthingz.ui.components.NativePathIconMask

// Material Rounded GppMaybe 1.7.8, from Reverb's onboarding BackgroundWarning glyph.
// Reverb a161b50b087ee0412d1eb310fb526bbb2f6153fd, nativeui/ReverbIconPaths.kt.
internal val onboardingPermissionsIcon: NativePathIconMask by lazy {
    NativePathIconMask(
            Path().apply {
                fillType = Path.FillType.WINDING
                moveTo(11.3000002f, 2.25999999f)
                rLineTo(-6.0f, 2.25f)
                cubicTo(4.51999998f, 4.80999994f, 4.0f, 5.55000019f, 4.0f, 6.38999987f)
                rLineTo(0.0f, 4.69999981f)
                rCubicTo(0.0f, 5.05000019f, 3.41000009f, 9.76000023f, 8.0f, 10.9099998f)
                rCubicTo(4.59000015f, -1.14999998f, 8.0f, -5.86000013f, 8.0f, -10.9099998f)
                rLineTo(0.0f, -4.69999981f)
                rCubicTo(0.0f, -0.829999983f, -0.519999981f, -1.58000004f, -1.29999995f, -1.87f)
                rLineTo(-6.0f, -2.25f)
                cubicTo(12.25f, 2.08999991f, 11.75f, 2.08999991f, 11.3000002f, 2.25999999f)
                close()
                moveTo(12.0f, 16.0f)
                lineTo(12.0f, 16.0f)
                rCubicTo(-0.550000012f, 0.0f, -1.0f, -0.449999988f, -1.0f, -1.0f)
                rLineTo(0.0f, 0.0f)
                rCubicTo(0.0f, -0.550000012f, 0.449999988f, -1.0f, 1.0f, -1.0f)
                rLineTo(0.0f, 0.0f)
                rCubicTo(0.550000012f, 0.0f, 1.0f, 0.449999988f, 1.0f, 1.0f)
                rLineTo(0.0f, 0.0f)
                cubicTo(13.0f, 15.5500002f, 12.5500002f, 16.0f, 12.0f, 16.0f)
                close()
                moveTo(12.0f, 12.0f)
                lineTo(12.0f, 12.0f)
                rCubicTo(-0.550000012f, 0.0f, -1.0f, -0.449999988f, -1.0f, -1.0f)
                lineTo(11.0f, 8.0f)
                rCubicTo(0.0f, -0.550000012f, 0.449999988f, -1.0f, 1.0f, -1.0f)
                rLineTo(0.0f, 0.0f)
                rCubicTo(0.550000012f, 0.0f, 1.0f, 0.449999988f, 1.0f, 1.0f)
                rLineTo(0.0f, 3.0f)
                cubicTo(13.0f, 11.5500002f, 12.5500002f, 12.0f, 12.0f, 12.0f)
                close()
            }
    )
}
