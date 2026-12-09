# AI Image Gen (Android, on-device)

On-device Stable Diffusion 1.5 using Google MediaPipe Image Generator.
Modes: text only, or upload an image as a guide (edges, depth, face).

## 1. Foundation model (required)
1. Download an SD 1.5 model from Hugging Face.
2. Convert it with MediaPipe's `convert.py` (docs: ai.google.dev/edge/mediapipe).
3. Copy the output files to:
   `/sdcard/Android/data/com.example.aiimagegen/files/bins/`

## 2. Plugin models (only for the image modes)
Download from the "Plugin models" section of the MediaPipe Image Generator docs and copy to:
`/sdcard/Android/data/com.example.aiimagegen/files/plugins/`

| Mode  | Files needed |
|-------|--------------|
| Edges | `canny_edge_plugin.tflite` |
| Depth | `depth_model.tflite`, `depth_plugin.tflite` |
| Face  | `face_landmarker.task`, `face_landmark_plugin.tflite` |

Restart the app after adding plugin files. File names must match exactly.

## 3. Build
- Android Studio: open this folder, Run.
- Or upload the zip to GitHub with the unzip-and-build workflow.

## Requirements
Phone with 8 GB+ RAM and a GPU-capable chip. Slow on mid-range devices.
