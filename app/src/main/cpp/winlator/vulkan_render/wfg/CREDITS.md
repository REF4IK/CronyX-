# WFG attribution

WFG (WinNative/Winlator Frame Generator) was contributed by qwertypower (DEVAR Entertainment
LLC) and is distributed under the MIT license; see `LICENSE` in this directory.

Its Vulkan compute implementation uses Dense Inverse Search optical flow, based on the published
OF_DIS work by Till Kroeger and OpenCV's `DISOpticalFlow`, and Farneback polynomial-expansion flow,
based on OpenCV's `calcOpticalFlowFarneback`. The Vulkan implementation and hybrid estimator are
WFG contributions. OpenCV is Apache-2.0 licensed; its license is available at
https://github.com/opencv/opencv/blob/5.x/LICENSE.
