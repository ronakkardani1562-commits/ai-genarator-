# AI Image Gen (Android, on-device)

On-device Stable Diffusion 1.5 using Google MediaPipe Image Generator.
Modes: text only, image-guided (edges, depth, face), and optional LoRA personalization.
Everything runs offline on the phone.

## 1. Foundation model (required)
1. Download `sd15-mediapipe.zip` from huggingface.co/cuesetac/sd15-mediapipe (Files tab, about 2 GB).
2. In the app tap **Import model** and pick the zip. The app unpacks it itself.
   (Needs about 4 GB free storage.)

## 2. Plugin models (only for the image modes)
Download from the "Plugin models" section of the MediaPipe Image Generator docs,
then tap **Import plugins** and select the files (names must match exactly):

| Mode  | Files needed |
|-------|--------------|
| Edges | `canny_edge_plugin.tflite` |
| Depth | `depth_model.tflite`, `depth_plugin.tflite` |
| Face  | `face_landmarker.task`, `face_landmark_plugin.tflite` |

## 3. LoRA personalization (optional)
A LoRA teaches the model one person, object or style. Only train on photos of a person
who has agreed to it.
1. Train a LoRA on a PC or Colab and convert it to the MediaPipe format, following
   "Customize with LoRA" in the MediaPipe Image Generator docs.
2. Tap **Import LoRA** and pick the converted weights file, then keep **Use LoRA** ticked.
3. Use the trigger word from your training in the prompt.

## 4. Build
- Android Studio: open this folder, Run.
- Or upload the zip to GitHub with the unzip-and-build workflow.

## Requirements
Phone with 8 GB+ RAM and a GPU-capable chip. Slow on mid-range devices.
