# How We Built a Lightweight, Zero-Lag AI Phone Agent That Runs on a 2018 Android Phone

Modern mobile AI apps routinely ship 120 MB binaries or download 2–4 GB quantized weights that turn mid-range phones into hand warmers. When building **Skyhand** (`io.skyhand.android`), we prioritized **raw runtime speed and universal compatibility back to Android 8.0 (API 26)** — keeping a generous 15 MB CI bloat guard so crisp assets never suffer while everyday commands stay instantaneous.

Here are the four engineering decisions that keep Skyhand fast and tiny (~2.4–2.9 MB with crisp high-res icons):

## 1. Split the Workload: <1 ms Pure-Kotlin Fast-Path vs. Remote Vision
90% of hands-free phone interactions—*"scroll down"*, *"a little more"*, *"open calculator"*, *"show numbers"*, *"click 3"*, *"set timer 5 minutes"*, *"flashlight on"*—don't need a 70-billion-parameter model. Skyhand matches these locally in **under 1 millisecond** with zero network calls. Only multi-step visual reasoning goes to your self-hosted Ollama server or cloud API key.

## 2. Programmatic Android Views Over Heavy UI Frameworks
Skyhand hosts three distinct `WindowManager` overlay surfaces (the floating Dynamic Island pill, a 60 FPS visual pointer/badge canvas, and a separate security approval modal) alongside a 4-tab settings hub. Using lightweight Android Views wrapped in a 320-line `UiKit` saved ~5 MB of runtime footprint and eliminated `Service`-hosted Compose lifecycle overhead.

## 3. Zero-Disk-Write GPU Row-Stride Packing
Android's `ImageReader` on Adreno and Mali GPUs frequently pads row strides (`rowStride > width * 4`). Naive `copyPixelsFromBuffer` calls crash on the final row, while saving PNGs to flash storage wears out storage and adds 80–150 ms of latency. Skyhand reuses pre-allocated `ByteArray` and `Bitmap` buffers on a dedicated `HandlerThread`, packs padded rows tightly in RAM, and hides its own overlay for 28 ms during explicit turn captures (`SEE-6`) without flickering background Live streams.

## 4. Idle Lock Release for All-Day Battery
Full-duplex voice requires a partial `WakeLock` and low-latency `WifiLock` while actively talking, but holding them all day drains battery. Skyhand monitors `StateFlow<EngineUiState>` and automatically releases both hardware locks after 3 minutes of idle time, re-acquiring them seamlessly on the next mic tap.
